package com.inertia.ips.engine

import com.inertia.ips.data.NavNode
import com.inertia.ips.data.Point2D
import com.inertia.ips.data.SpatialAnchor
import com.inertia.ips.data.WallPolygon
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

data class Particle(
    var x: Double,
    var y: Double,
    var headingDeg: Double,
    var weight: Double,
    var stepBias: Double = 1.0,
)

data class FilterStateSummary(
    val meanPoint: Point2D,
    val confidence: Double,
    val sampleParticles: List<Point2D>,
    val spreadM: Double,
)

class ParticleFilter(
    private val count: Int = 250,
    seed: Long = System.currentTimeMillis(),
) {

    private val rng = Random(seed)
    private var particles = MutableList(count) { Particle(34.6, 17.8, 142.4, 1.0 / count) }
    private var lastSafeMean: Point2D? = null

    fun currentMean(): Point2D {
        lastSafeMean?.let { return it }
        val total = particles.sumOf { it.weight }
        if (total <= 1e-9) {
            return Point2D(
                particles.sumOf { it.x } / count,
                particles.sumOf { it.y } / count,
            )
        }
        return Point2D(
            particles.sumOf { it.x * it.weight } / total,
            particles.sumOf { it.y * it.weight } / total,
        )
    }

    fun resetAroundPose(
        xM: Double,
        yM: Double,
        headingDeg: Double,
        spreadM: Double = 0.28,
        walls: List<WallPolygon> = emptyList(),
    ) {
        val safeX = if (xM.isFinite()) xM else 0.0
        val safeY = if (yM.isFinite()) yM else 0.0
        val safeH = if (headingDeg.isFinite()) ((headingDeg % 360.0) + 360.0) % 360.0 else 0.0
        lastSafeMean = Point2D(safeX, safeY)
        particles = MutableList(count) {
            var px = safeX
            var py = safeY
            if (walls.isEmpty()) {
                px = safeX + gaussian() * spreadM
                py = safeY + gaussian() * spreadM
            } else {
                for (attempt in 0 until 6) {
                    val scale = 1.0 / (1.0 + attempt * 0.4)
                    val candX = safeX + gaussian() * spreadM * scale
                    val candY = safeY + gaussian() * spreadM * scale
                    if (!WallGeometryMath.collidesSegmentWithWalls(safeX, safeY, candX, candY, walls)) {
                        px = candX
                        py = candY
                        break
                    }
                }
            }
            Particle(
                x = px,
                y = py,
                headingDeg = (safeH + gaussian() * 4.0 + 360.0) % 360.0,
                weight = 1.0 / count,
                stepBias = (1.0 + gaussian() * 0.06).coerceIn(0.84, 1.16),
            )
        }
    }

    /**
     * Step-driven PDR motion propagation + wall collision/sliding + Motley-Keenan Multi-Wall Wi-Fi fusion.
     */
    fun predictAndCull(
        stepLengthM: Double,
        headingDeg: Double,
        verticalVelocityMps: Double,
        walls: List<WallPolygon>,
        wifiRssiObservations: Map<String, Int>,
        anchors: List<SpatialAnchor>,
        gnssPoint: Point2D? = null,
        gnssAccuracyM: Double = 99.0,
        fallbackNodes: List<NavNode> = emptyList(),
    ): FilterStateSummary {
        val horizScale = if (abs(verticalVelocityMps) >= 0.18) {
            (1.0 - (abs(verticalVelocityMps) * 0.45)).coerceIn(0.55, 0.85)
        } else {
            1.0
        }
        val effectiveStepM = (stepLengthM * horizScale).coerceIn(0.28, 0.95)
        return advanceParticles(
            walls = walls,
            wifiRssiObservations = wifiRssiObservations,
            anchors = anchors,
            gnssPoint = gnssPoint,
            gnssAccuracyM = gnssAccuracyM,
            fallbackNodes = fallbackNodes,
            nominalHeadingDeg = headingDeg,
        ) { p ->
            val noisyStep = (effectiveStepM * p.stepBias + gaussian() * 0.07).coerceAtLeast(0.05)
            val noisyHeading = (headingDeg + gaussian() * 3.5 + 360.0) % 360.0
            val rad = noisyHeading * PI / 180.0
            Triple(noisyStep * sin(rad), -noisyStep * cos(rad), noisyHeading)
        }
    }

    /**
     * ARCore 6-DoF Visual-Inertial Odometry vector displacement fused strictly with CAD walls
     * and Multi-Wall Wi-Fi RSSI propagation.
     */
    fun predictVectorAndCull(
        dxM: Double,
        dyM: Double,
        headingDeg: Double,
        walls: List<WallPolygon>,
        wifiRssiObservations: Map<String, Int>,
        anchors: List<SpatialAnchor>,
        gnssPoint: Point2D? = null,
        gnssAccuracyM: Double = 99.0,
        fallbackNodes: List<NavNode> = emptyList(),
    ): FilterStateSummary {
        val vecLen = hypot(dxM, dyM)
        if (!vecLen.isFinite() || vecLen < 1e-4) {
            return summarizeParticles(walls)
        }
        val clampedDx = if (vecLen > 1.5) dxM * (1.5 / vecLen) else dxM
        val clampedDy = if (vecLen > 1.5) dyM * (1.5 / vecLen) else dyM
        val spreadNoise = (vecLen * 0.06).coerceIn(0.02, 0.08)

        return advanceParticles(
            walls = walls,
            wifiRssiObservations = wifiRssiObservations,
            anchors = anchors,
            gnssPoint = gnssPoint,
            gnssAccuracyM = gnssAccuracyM,
            fallbackNodes = fallbackNodes,
            nominalHeadingDeg = headingDeg,
        ) {
            Triple(
                clampedDx + gaussian() * spreadNoise,
                clampedDy + gaussian() * spreadNoise,
                headingDeg,
            )
        }
    }

    private inline fun advanceParticles(
        walls: List<WallPolygon>,
        wifiRssiObservations: Map<String, Int>,
        anchors: List<SpatialAnchor>,
        gnssPoint: Point2D?,
        gnssAccuracyM: Double,
        fallbackNodes: List<NavNode>,
        nominalHeadingDeg: Double,
        crossinline deltaProvider: (Particle) -> Triple<Double, Double, Double>,
    ): FilterStateSummary {
        val upperWifi = if (wifiRssiObservations.isNotEmpty()) {
            wifiRssiObservations.entries.associate { (k, v) -> k.uppercase() to v }
        } else {
            emptyMap()
        }

        var totalWeight = 0.0
        var blockedCount = 0

        for (p in particles) {
            val (dx, dy, nextHeading) = deltaProvider(p)
            val candX = p.x + dx
            val candY = p.y + dy

            if (!WallGeometryMath.collidesSegmentWithWalls(p.x, p.y, candX, candY, walls)) {
                p.x = candX
                p.y = candY
                p.headingDeg = nextHeading
                p.weight = maxOf(p.weight, 1e-4)
            } else {
                // Attempt corridor tangent slide (project along X, Y, or ±35 deg) before penalizing
                val slid = tryTangentSlide(p.x, p.y, dx, dy, walls)
                if (slid != null) {
                    p.x = slid.x
                    p.y = slid.y
                    p.headingDeg = nextHeading
                    p.weight = maxOf(p.weight * 0.72, 1e-4)
                } else {
                    blockedCount++
                    p.weight *= 0.02
                }
            }

            p.weight *= computeMeasurementLikelihood(p.x, p.y, walls, upperWifi, anchors, gnssPoint, gnssAccuracyM)
            totalWeight += p.weight
        }

        if (totalWeight <= 1e-9 || blockedCount >= (count * 0.92).toInt()) {
            val prev = lastSafeMean ?: currentMean()
            val rescuePt = findWalkableRescuePoint(prev, walls, upperWifi, anchors, fallbackNodes)
            resetAroundPose(rescuePt.x, rescuePt.y, nominalHeadingDeg, spreadM = 0.85, walls = walls)
            return summarizeParticles(walls, confidencePenalty = 10.0)
        }

        normalizeAndResample(totalWeight)
        return summarizeParticles(walls)
    }

    /**
     * Stationary measurement fusion (Wi-Fi RSSI + optional GNSS handover) without step motion.
     */
    fun assimilateMeasurements(
        headingDeg: Double,
        walls: List<WallPolygon>,
        wifiRssiObservations: Map<String, Int>,
        anchors: List<SpatialAnchor>,
        gnssPoint: Point2D? = null,
        gnssAccuracyM: Double = 99.0,
    ): FilterStateSummary {
        val upperWifi = if (wifiRssiObservations.isNotEmpty()) {
            wifiRssiObservations.entries.associate { (k, v) -> k.uppercase() to v }
        } else {
            emptyMap()
        }
        if (upperWifi.isEmpty() && (gnssPoint == null || gnssAccuracyM > 12.0)) {
            return summarizeParticles(walls)
        }

        if (gnssPoint != null && gnssAccuracyM <= 10.0) {
            val mean = lastSafeMean ?: currentMean()
            val distToGnss = hypot(mean.x - gnssPoint.x, mean.y - gnssPoint.y)
            if (distToGnss > maxOf(gnssAccuracyM * 1.25, 4.0) &&
                !WallGeometryMath.isPointBlocked(gnssPoint.x, gnssPoint.y, walls)
            ) {
                val injectCount = (count * 0.20).toInt().coerceAtLeast(10)
                val spread = (gnssAccuracyM * 0.45).coerceIn(0.6, 3.5)
                for (idx in 0 until injectCount) {
                    val candX = gnssPoint.x + gaussian() * spread
                    val candY = gnssPoint.y + gaussian() * spread
                    if (!WallGeometryMath.isPointBlocked(candX, candY, walls)) {
                        particles[idx].x = candX
                        particles[idx].y = candY
                        particles[idx].headingDeg = headingDeg
                        particles[idx].weight = 1.0 / count
                    }
                }
            }
        }

        var totalWeight = 0.0
        for (p in particles) {
            if (WallGeometryMath.isPointBlocked(p.x, p.y, walls)) {
                p.weight *= 0.03
            } else {
                val jx = p.x + gaussian() * 0.04
                val jy = p.y + gaussian() * 0.04
                if (!WallGeometryMath.collidesSegmentWithWalls(p.x, p.y, jx, jy, walls)) {
                    p.x = jx
                    p.y = jy
                }
            }
            p.weight *= computeMeasurementLikelihood(p.x, p.y, walls, upperWifi, anchors, gnssPoint, gnssAccuracyM)
            totalWeight += p.weight
        }

        if (totalWeight > 1e-9) {
            normalizeAndResample(totalWeight)
        }
        return summarizeParticles(walls)
    }

    /**
     * Projects particles onto a newly entered floor using vertical connector affinity
     * and validates every particle against the target floor's wall geometry.
     */
    fun transitionToFloor(
        headingDeg: Double,
        verticalVelocityMps: Double,
        prevFloorNodes: List<NavNode>,
        targetFloorNodes: List<NavNode>,
        targetFloorWalls: List<WallPolygon>,
    ): Pair<Point2D, String> {
        val mean = lastSafeMean ?: currentMean()
        val preferElevator = abs(verticalVelocityMps) >= 0.80
        val preferStairs = abs(verticalVelocityMps) in 0.14..0.79

        val prevConns = prevFloorNodes.filter { it.nodeType == "stairs" || it.nodeType == "elevator" }
        val prevConn = prevConns
            .filter {
                (preferElevator && it.nodeType == "elevator") ||
                    (preferStairs && it.nodeType == "stairs")
            }
            .ifEmpty { prevConns }
            .minByOrNull { hypot(it.xM - mean.x, it.yM - mean.y) }

        val targetConns = targetFloorNodes.filter { it.nodeType == "stairs" || it.nodeType == "elevator" }
        val bestConnector = targetConns.minByOrNull { cand ->
            var score = hypot(cand.xM - mean.x, cand.yM - mean.y)
            if (prevConn != null && prevConn.connectorGroup.isNotBlank() && cand.connectorGroup == prevConn.connectorGroup) {
                score -= 3.0
            }
            if (preferElevator) {
                score += if (cand.nodeType == "elevator") -6.5 else 4.0
            } else if (preferStairs) {
                score += if (cand.nodeType == "stairs") -4.0 else 2.5
            }
            score
        }

        if (bestConnector != null && hypot(bestConnector.xM - mean.x, bestConnector.yM - mean.y) <= 12.5) {
            resetAroundPose(bestConnector.xM, bestConnector.yM, headingDeg, spreadM = 0.55, walls = targetFloorWalls)
            lastSafeMean = Point2D(bestConnector.xM, bestConnector.yM)
            return Point2D(bestConnector.xM, bestConnector.yM) to "Connector:${bestConnector.code}"
        }

        var validCount = 0
        var totalW = 0.0
        for (p in particles) {
            if (WallGeometryMath.isPointBlocked(p.x, p.y, targetFloorWalls)) {
                p.weight *= 0.01
            } else {
                validCount++
                p.weight = maxOf(p.weight, 1e-4)
            }
            totalW += p.weight
        }
        if (validCount < (count * 0.25).toInt() || totalW <= 1e-9) {
            val rescueNode = targetFloorNodes
                .filter { !WallGeometryMath.isPointBlocked(it.xM, it.yM, targetFloorWalls) }
                .minByOrNull { hypot(it.xM - mean.x, it.yM - mean.y) }
            val rx = rescueNode?.xM ?: mean.x
            val ry = rescueNode?.yM ?: mean.y
            resetAroundPose(rx, ry, headingDeg, spreadM = 0.65, walls = targetFloorWalls)
            lastSafeMean = Point2D(rx, ry)
            return Point2D(rx, ry) to "NodeRescue"
        }
        normalizeAndResample(totalW)
        lastSafeMean = null
        val summary = summarizeParticles(targetFloorWalls)
        return summary.meanPoint to "Projected"
    }

    private fun tryTangentSlide(
        px: Double, py: Double,
        dx: Double, dy: Double,
        walls: List<WallPolygon>,
    ): Point2D? {
        val candidates = listOf(
            px + dx to py,
            px to py + dy,
            px + dx * 0.45 to py + dy * 0.45,
        )
        for ((cx, cy) in candidates) {
            if (hypot(cx - px, cy - py) > 0.05 && !WallGeometryMath.collidesSegmentWithWalls(px, py, cx, cy, walls)) {
                return Point2D(cx, cy)
            }
        }
        // Try +/-35 deg deflection along corridor wall
        val baseAngle = atan2(dy, dx)
        val stepLen = hypot(dx, dy) * 0.72
        for (offsetDeg in listOf(35.0, -35.0)) {
            val a = baseAngle + offsetDeg * PI / 180.0
            val cx = px + stepLen * cos(a)
            val cy = py + stepLen * sin(a)
            if (!WallGeometryMath.collidesSegmentWithWalls(px, py, cx, cy, walls)) {
                return Point2D(cx, cy)
            }
        }
        return null
    }

    private fun computeMeasurementLikelihood(
        x: Double,
        y: Double,
        walls: List<WallPolygon>,
        upperWifi: Map<String, Int>,
        anchors: List<SpatialAnchor>,
        gnssPoint: Point2D?,
        gnssAccuracyM: Double,
    ): Double {
        var likelihood = 1.0

        if (upperWifi.isNotEmpty()) {
            var matched = 0
            for (anchor in anchors) {
                if (anchor.anchorType != "wifi" || anchor.bssid.isBlank()) continue
                val observedRssi = upperWifi[anchor.bssid.uppercase()] ?: continue
                matched++
                val dist = hypot(x - anchor.xM, y - anchor.yM).coerceAtLeast(1.0)
                // Motley-Keenan Multi-Wall indoor attenuation: penalizes rays crossing concrete/drywall partitions
                val wallCrossings = WallGeometryMath.countWallCrossings(x, y, anchor.xM, anchor.yM, walls).coerceAtMost(4)
                val expectedRssi = anchor.txPowerDbm - 23.0 * log10(dist) - wallCrossings * 5.5
                val diff = observedRssi - expectedRssi
                likelihood *= exp(-(diff * diff) / 80.0).coerceAtLeast(0.05)
            }
            if (matched == 0) {
                likelihood *= 1.0
            }
        }

        if (gnssPoint != null && gnssAccuracyM <= 12.0) {
            val distGnss = hypot(x - gnssPoint.x, y - gnssPoint.y)
            val sigma = gnssAccuracyM.coerceIn(2.0, 10.0)
            likelihood *= exp(-(distGnss * distGnss) / (2.0 * sigma * sigma)).coerceAtLeast(0.04)
        }

        return likelihood.coerceAtLeast(1e-4)
    }

    private fun findWalkableRescuePoint(
        anchorPt: Point2D,
        walls: List<WallPolygon>,
        upperWifi: Map<String, Int>,
        anchors: List<SpatialAnchor>,
        fallbackNodes: List<NavNode>,
    ): Point2D {
        for (radius in listOf(0.5, 1.0, 1.8, 2.8)) {
            for (angleIdx in 0 until 8) {
                val rad = angleIdx * PI / 4.0
                val cx = anchorPt.x + radius * cos(rad)
                val cy = anchorPt.y + radius * sin(rad)
                if (!WallGeometryMath.isPointBlocked(cx, cy, walls) &&
                    !WallGeometryMath.intersectsAnyWall(anchorPt.x, anchorPt.y, cx, cy, walls)
                ) {
                    return Point2D(cx, cy)
                }
            }
        }
        val strongestWifi = if (upperWifi.isNotEmpty()) {
            anchors.filter { it.anchorType == "wifi" && upperWifi.containsKey(it.bssid.uppercase()) }
                .maxByOrNull { upperWifi[it.bssid.uppercase()] ?: -120 }
        } else {
            null
        }
        if (strongestWifi != null && !WallGeometryMath.isPointBlocked(strongestWifi.xM, strongestWifi.yM, walls)) {
            return Point2D(strongestWifi.xM, strongestWifi.yM)
        }
        val nearestNode = fallbackNodes
            .filter { !WallGeometryMath.isPointBlocked(it.xM, it.yM, walls) }
            .minByOrNull { hypot(it.xM - anchorPt.x, it.yM - anchorPt.y) }
        return if (nearestNode != null) Point2D(nearestNode.xM, nearestNode.yM) else anchorPt
    }

    private fun normalizeAndResample(totalWeight: Double) {
        for (p in particles) {
            p.weight /= totalWeight
        }
        val resampled = ArrayList<Particle>(count)
        val step = 1.0 / count
        var c = particles[0].weight
        var i = 0
        val r = rng.nextDouble() * step
        for (m in 0 until count) {
            val u = r + m * step
            while (u > c && i < count - 1) {
                i++
                c += particles[i].weight
            }
            val src = particles[i]
            resampled.add(Particle(src.x, src.y, src.headingDeg, step, src.stepBias))
        }
        particles = resampled
    }

    /**
     * Computes particle summary and guarantees the reported pose NEVER sits inside a wall/buffer
     * or teleports across a partition wall due to non-convex bimodal clusters around corners.
     */
    private fun summarizeParticles(
        walls: List<WallPolygon>,
        confidencePenalty: Double = 0.0,
    ): FilterStateSummary {
        val rawMeanX = particles.sumOf { it.x } / count
        val rawMeanY = particles.sumOf { it.y } / count
        val spread = sqrt(
            particles.sumOf { (it.x - rawMeanX) * (it.x - rawMeanX) + (it.y - rawMeanY) * (it.y - rawMeanY) } / count
        )

        val prev = lastSafeMean
        val blocked = WallGeometryMath.isPointBlocked(rawMeanX, rawMeanY, walls)
        val jumpsWall = prev != null && WallGeometryMath.intersectsAnyWall(prev.x, prev.y, rawMeanX, rawMeanY, walls)

        val safePoint = if (!blocked && !jumpsWall) {
            Point2D(rawMeanX, rawMeanY)
        } else {
            // Project to the densest unblocked cluster particle reachable without crossing a wall
            val reachableUnblocked = particles.filter { p ->
                !WallGeometryMath.isPointBlocked(p.x, p.y, walls) &&
                    (prev == null || !WallGeometryMath.intersectsAnyWall(prev.x, prev.y, p.x, p.y, walls))
            }
            val pool = reachableUnblocked.ifEmpty {
                particles.filter { !WallGeometryMath.isPointBlocked(it.x, it.y, walls) }
            }
            val chosen = if (pool.isNotEmpty()) {
                pool.minByOrNull { cand ->
                    val distMean = hypot(cand.x - rawMeanX, cand.y - rawMeanY)
                    val distPrev = if (prev != null) hypot(cand.x - prev.x, cand.y - prev.y) else 0.0
                    distMean + distPrev * 0.5
                }
            } else {
                null
            }
            if (chosen != null) Point2D(chosen.x, chosen.y) else (prev ?: Point2D(rawMeanX, rawMeanY))
        }

        lastSafeMean = safePoint
        val confidence = (100.0 - spread * 9.5 - confidencePenalty).coerceIn(68.0, 99.6)
        return FilterStateSummary(
            meanPoint = safePoint,
            confidence = confidence,
            sampleParticles = particles.take(36).map { Point2D(it.x, it.y) },
            spreadM = spread,
        )
    }

    private fun gaussian(): Double {
        val u1 = rng.nextDouble().coerceAtLeast(1e-6)
        val u2 = rng.nextDouble()
        return sqrt(-2.0 * ln(u1)) * cos(2.0 * PI * u2)
    }
}
