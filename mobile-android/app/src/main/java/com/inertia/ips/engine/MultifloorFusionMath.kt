package com.inertia.ips.engine

import com.inertia.ips.data.BuildingBundle
import com.inertia.ips.data.BuildingInfo
import com.inertia.ips.data.FloorInfo
import com.inertia.ips.data.Point2D
import com.inertia.ips.data.SpatialAnchor
import com.inertia.ips.data.WallPolygon
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

object OrientationMath {

    /**
     * Computes tilt-invariant horizontal building bearing [0, 360) and screen pitch [-90, 90]
     * directly from a row-major 3x3 Android rotation matrix (device -> ENU world),
     * avoiding Euler azimuth gimbal lock when the phone is held upright (~90 deg) in AR mode.
     */
    fun extractTiltInvariantHeadingDeg(
        rotMatrix: FloatArray,
        buildingRotationDeg: Double = 0.0,
    ): Pair<Double, Double> {
        if (rotMatrix.size < 9) return 0.0 to 0.0

        // Rear camera optical axis (-Z_device) projected onto horizontal (East, North)
        val camFwdE = -rotMatrix[2].toDouble()
        val camFwdN = -rotMatrix[5].toDouble()
        val camHorizLen = hypot(camFwdE, camFwdN)

        // Screen top (+Y_device) projected onto horizontal (East, North) for flat map-reading mode
        val topE = rotMatrix[1].toDouble()
        val topN = rotMatrix[4].toDouble()
        val topHorizLen = hypot(topE, topN)

        val (dirE, dirN) = when {
            camHorizLen >= 0.34 -> camFwdE to camFwdN
            topHorizLen >= 0.20 -> {
                if (rotMatrix[8] >= 0f) topE to topN else -topE to -topN
            }
            else -> camFwdE to camFwdN
        }

        val worldBearingDeg = if (hypot(dirE, dirN) > 1e-4) {
            ((atan2(dirE, dirN) * 180.0 / PI) + 360.0) % 360.0
        } else {
            0.0
        }

        val buildingBearingDeg = ((worldBearingDeg - buildingRotationDeg) % 360.0 + 360.0) % 360.0
        val screenPitchDeg = asin(rotMatrix[7].toDouble().coerceIn(-1.0, 1.0)) * 180.0 / PI
        return buildingBearingDeg to screenPitchDeg
    }

    fun shortestAngleDeltaDeg(fromDeg: Double, toDeg: Double): Double =
        ((toDeg - fromDeg + 540.0) % 360.0) - 180.0

    fun blendAngleDeg(baseDeg: Double, targetDeg: Double, alpha: Double): Double {
        val t = alpha.coerceIn(0.0, 1.0)
        return ((baseDeg + t * shortestAngleDeltaDeg(baseDeg, targetDeg)) % 360.0 + 360.0) % 360.0
    }
}

object WallGeometryMath {

    fun isPointBlocked(
        x: Double,
        y: Double,
        walls: List<WallPolygon>,
        extraClearanceM: Double = 0.0,
    ): Boolean {
        if (!x.isFinite() || !y.isFinite()) return true
        for (w in walls) {
            if (!w.strictAvoidance || w.points.size < 2) continue
            if (w.points.size >= 3 && pointInPolygon(x, y, w.points)) return true
            val minDist = (if (w.bufferM > 0.02) w.bufferM else 0.12) + extraClearanceM
            val edgeCount = if (w.points.size >= 3) w.points.size else 1
            for (i in 0 until edgeCount) {
                val a = w.points[i]
                val b = w.points[(i + 1) % w.points.size]
                if (pointToSegmentDistance(x, y, a.x, a.y, b.x, b.y) < minDist) {
                    return true
                }
            }
        }
        return false
    }

    fun intersectsAnyWall(
        x1: Double, y1: Double,
        x2: Double, y2: Double,
        walls: List<WallPolygon>,
    ): Boolean {
        for (w in walls) {
            if (!w.strictAvoidance || w.points.size < 2) continue
            val edgeCount = if (w.points.size >= 3) w.points.size else 1
            for (i in 0 until edgeCount) {
                val a = w.points[i]
                val b = w.points[(i + 1) % w.points.size]
                if (segmentsIntersect(x1, y1, x2, y2, a.x, a.y, b.x, b.y)) return true
            }
        }
        return false
    }

    fun collidesSegmentWithWalls(
        x1: Double, y1: Double,
        x2: Double, y2: Double,
        walls: List<WallPolygon>,
    ): Boolean {
        if (intersectsAnyWall(x1, y1, x2, y2, walls)) return true
        if (isPointBlocked(x2, y2, walls)) return true
        val stepLen = hypot(x2 - x1, y2 - y1)
        if (stepLen > 0.35) {
            val midX = (x1 + x2) * 0.5
            val midY = (y1 + y2) * 0.5
            if (isPointBlocked(midX, midY, walls)) return true
        }
        return false
    }

    /**
     * Counts distinct architectural walls / partitions intersected by the radio ray
     * between (x1, y1) and (x2, y2) for the Motley-Keenan Multi-Wall RSSI propagation model.
     */
    fun countWallCrossings(
        x1: Double, y1: Double,
        x2: Double, y2: Double,
        walls: List<WallPolygon>,
    ): Int {
        var count = 0
        for (w in walls) {
            if (w.points.size < 2) continue
            val edgeCount = if (w.points.size >= 3) w.points.size else 1
            var hitThisWall = false
            for (i in 0 until edgeCount) {
                val a = w.points[i]
                val b = w.points[(i + 1) % w.points.size]
                if (segmentsIntersect(x1, y1, x2, y2, a.x, a.y, b.x, b.y)) {
                    hitThisWall = true
                    break
                }
            }
            if (hitThisWall) count++
        }
        return count
    }

    fun pointInPolygon(x: Double, y: Double, pts: List<Point2D>): Boolean {
        var inside = false
        var j = pts.lastIndex
        for (i in pts.indices) {
            val pi = pts[i]
            val pj = pts[j]
            val intersect = ((pi.y > y) != (pj.y > y)) &&
                (x < (pj.x - pi.x) * (y - pi.y) / ((pj.y - pi.y).takeIf { abs(it) > 1e-9 } ?: 1e-9) + pi.x)
            if (intersect) inside = !inside
            j = i
        }
        return inside
    }

    fun pointToSegmentDistance(
        px: Double, py: Double,
        ax: Double, ay: Double,
        bx: Double, by: Double,
    ): Double {
        val vx = bx - ax
        val vy = by - ay
        val lenSq = vx * vx + vy * vy
        if (lenSq <= 1e-9) return hypot(px - ax, py - ay)
        val t = (((px - ax) * vx + (py - ay) * vy) / lenSq).coerceIn(0.0, 1.0)
        return hypot(px - (ax + t * vx), py - (ay + t * vy))
    }

    fun segmentsIntersect(
        ax: Double, ay: Double, bx: Double, by: Double,
        cx: Double, cy: Double, dx: Double, dy: Double,
    ): Boolean {
        val eps = 1e-9
        fun ccw(p1x: Double, p1y: Double, p2x: Double, p2y: Double, p3x: Double, p3y: Double): Double =
            (p3y - p1y) * (p2x - p1x) - (p2y - p1y) * (p3x - p1x)

        fun onSegment(px: Double, py: Double, qx: Double, qy: Double, rx: Double, ry: Double): Boolean =
            rx in (min(px, qx) - eps)..(max(px, qx) + eps) &&
                ry in (min(py, qy) - eps)..(max(py, qy) + eps)

        val d1 = ccw(cx, cy, dx, dy, ax, ay)
        val d2 = ccw(cx, cy, dx, dy, bx, by)
        val d3 = ccw(ax, ay, bx, by, cx, cy)
        val d4 = ccw(ax, ay, bx, by, dx, dy)

        if (((d1 > eps && d2 < -eps) || (d1 < -eps && d2 > eps)) &&
            ((d3 > eps && d4 < -eps) || (d3 < -eps && d4 > eps))
        ) {
            return true
        }
        if (abs(d1) <= eps && onSegment(cx, cy, dx, dy, ax, ay)) return true
        if (abs(d2) <= eps && onSegment(cx, cy, dx, dy, bx, by)) return true
        if (abs(d3) <= eps && onSegment(ax, ay, bx, by, cx, cy)) return true
        if (abs(d4) <= eps && onSegment(ax, ay, bx, by, dx, dy)) return true
        return false
    }
}

data class BuildingWorldBounds(
    val minX: Double,
    val maxX: Double,
    val minY: Double,
    val maxY: Double,
    val centerX: Double,
    val centerY: Double,
)

object GeodeticMath {

    fun computeBuildingBounds(bundle: BuildingBundle): BuildingWorldBounds {
        var minX = Double.POSITIVE_INFINITY
        var maxX = Double.NEGATIVE_INFINITY
        var minY = Double.POSITIVE_INFINITY
        var maxY = Double.NEGATIVE_INFINITY

        fun expand(x: Double, y: Double) {
            if (x.isFinite() && y.isFinite()) {
                minX = min(minX, x)
                maxX = max(maxX, x)
                minY = min(minY, y)
                maxY = max(maxY, y)
            }
        }

        bundle.floors.forEach { f ->
            val rad = f.helmertRotationDeg * PI / 180.0
            val c = cos(rad)
            val s = sin(rad)
            val sc = if (f.helmertScale > 0.0) f.helmertScale else 0.1
            val cw = f.cadWidthPx.coerceAtLeast(100).toDouble()
            val ch = f.cadHeightPx.coerceAtLeast(100).toDouble()
            listOf(0.0 to 0.0, cw to 0.0, cw to ch, 0.0 to ch).forEach { (px, py) ->
                expand(sc * (px * c - py * s) + f.helmertTx, sc * (px * s + py * c) + f.helmertTy)
            }
        }
        bundle.walls.forEach { w -> w.points.forEach { expand(it.x, it.y) } }
        bundle.nodes.forEach { expand(it.xM, it.yM) }
        bundle.anchors.forEach { expand(it.xM, it.yM) }

        if (!minX.isFinite() || maxX <= minX || !minY.isFinite() || maxY <= minY) {
            minX = 0.0
            maxX = 76.0
            minY = 0.0
            maxY = 44.0
        }

        return BuildingWorldBounds(
            minX = minX,
            maxX = maxX,
            minY = minY,
            maxY = maxY,
            centerX = (minX + maxX) * 0.5,
            centerY = (minY + maxY) * 0.5,
        )
    }

    /**
     * Converts WGS-84 GPS (lat, lng) into local building metric coordinates (+X East, +Y South)
     * centered at (bounds.centerX, bounds.centerY) around building.originLat/originLng.
     */
    fun wgs84ToBuildingXY(
        lat: Double,
        lng: Double,
        building: BuildingInfo,
        bounds: BuildingWorldBounds,
    ): Point2D? {
        if (!lat.isFinite() || !lng.isFinite()) return null
        if (abs(building.originLat) < 1e-6 && abs(building.originLng) < 1e-6) return null

        val latRad = building.originLat * PI / 180.0
        val mPerDegLat = 111132.954 - 559.822 * cos(2.0 * latRad) + 1.175 * cos(4.0 * latRad)
        val mPerDegLng = 111412.84 * cos(latRad) - 93.5 * cos(3.0 * latRad)

        val dEast = (lng - building.originLng) * mPerDegLng
        val dNorth = (lat - building.originLat) * mPerDegLat
        val dSouth = -dNorth

        val rotRad = -building.rotationDeg * PI / 180.0
        val cosR = cos(rotRad)
        val sinR = sin(rotRad)

        val localX = bounds.centerX + (dEast * cosR - dSouth * sinR)
        val localY = bounds.centerY + (dEast * sinR + dSouth * cosR)
        return Point2D(localX, localY)
    }
}

object WifiFloorScorer {

    /**
     * Computes normalized [0.0, 1.0] floor affinity scores based on observed Wi-Fi BSSIDs
     * against registered Wi-Fi anchors per floor (case-insensitive BSSID comparison).
     */
    fun scoreFloors(
        wifiRssi: Map<String, Int>,
        anchors: List<SpatialAnchor>,
        floors: List<FloorInfo>,
    ): Map<String, Double> {
        if (wifiRssi.isEmpty() || floors.isEmpty()) return emptyMap()
        val upperRssi = wifiRssi.entries.associate { (k, v) -> k.uppercase() to v }
        val floorById = floors.associateBy { it.id }

        val floorScores = HashMap<String, MutableList<Double>>()
        for (anchor in anchors) {
            if (anchor.anchorType != "wifi" || anchor.bssid.isBlank()) continue
            val obs = upperRssi[anchor.bssid.uppercase()] ?: continue
            val floorCode = floorById[anchor.floorId]?.levelCode ?: continue
            val strongSignal = ((obs + 92.0) / 52.0).coerceIn(0.05, 1.0)
            val powerDiff = abs(obs - (anchor.txPowerDbm - 8.0))
            val fit = exp(-(powerDiff * powerDiff) / 288.0) * strongSignal
            floorScores.getOrPut(floorCode) { mutableListOf() }.add(fit)
        }

        return floorScores.mapValues { (_, list) ->
            val sorted = list.sortedDescending()
            val maxFit = sorted.firstOrNull() ?: 0.0
            val topAvg3 = sorted.take(3).sum() / 3.0
            (0.60 * maxFit + 0.40 * topAvg3).coerceIn(0.0, 1.0)
        }
    }
}

data class BaroUpdateResult(
    val floorCode: String,
    val floorChanged: Boolean,
    val previousFloorCode: String,
    val smoothedBaroHpa: Double,
    val estimatedZM: Double,
    val verticalVelocityMps: Double,
    val source: String,
)

/**
 * Compensates daily weather barometric drift (including slow multi-hour weather fronts)
 * by tracking relative pressure delta from an anchored floor datum, computing continuous 3D Z
 * and vertical velocity, with hysteresis-guarded multi-floor switching.
 */
class BarometricAltitudeTracker {

    private var emaPressureHpa: Double? = null
    private var weatherOffsetHpa: Double = 0.0
    private var datumBaselineHpa: Double = 1013.25
    private var datumElevationM: Double = 0.0
    private var anchored: Boolean = false
    private var currentFloorCode: String = "GF"
    private var estimatedZM: Double = 0.0
    private var verticalVelocityMps: Double = 0.0
    private var lastSampleTimeMs: Long = 0L
    private var lastZM: Double = 0.0
    private var stationarySinceMs: Long = 0L
    private var candidateFloorCode: String? = null
    private var candidateHits: Int = 0

    val isAnchored: Boolean
        get() = anchored

    fun anchorKnownFloor(floor: FloorInfo, measuredBaroHpa: Double?) {
        currentFloorCode = floor.levelCode
        datumBaselineHpa = floor.baselinePressureHpa
        datumElevationM = floor.elevationM
        estimatedZM = floor.elevationM
        lastZM = floor.elevationM
        stationarySinceMs = 0L
        candidateFloorCode = null
        candidateHits = 0
        if (measuredBaroHpa != null && measuredBaroHpa.isFinite() && measuredBaroHpa in 850.0..1085.0) {
            emaPressureHpa = measuredBaroHpa
            weatherOffsetHpa = measuredBaroHpa - floor.baselinePressureHpa
            anchored = true
        }
    }

    fun onPressureSample(
        rawBaroHpa: Double,
        timestampMs: Long,
        floors: List<FloorInfo>,
        wifiFloorScores: Map<String, Double> = emptyMap(),
    ): BaroUpdateResult {
        if (!rawBaroHpa.isFinite() || rawBaroHpa !in 850.0..1085.0 || floors.isEmpty()) {
            return BaroUpdateResult(
                floorCode = currentFloorCode,
                floorChanged = false,
                previousFloorCode = currentFloorCode,
                smoothedBaroHpa = emaPressureHpa ?: rawBaroHpa,
                estimatedZM = estimatedZM,
                verticalVelocityMps = verticalVelocityMps,
                source = "Hold",
            )
        }

        val currentFloor = floors.firstOrNull { it.levelCode == currentFloorCode } ?: floors.first()
        if (!anchored || emaPressureHpa == null) {
            emaPressureHpa = rawBaroHpa
            datumBaselineHpa = currentFloor.baselinePressureHpa
            datumElevationM = currentFloor.elevationM
            weatherOffsetHpa = rawBaroHpa - currentFloor.baselinePressureHpa
            anchored = true
            lastSampleTimeMs = timestampMs
            stationarySinceMs = timestampMs
            lastZM = currentFloor.elevationM
            estimatedZM = currentFloor.elevationM
            return BaroUpdateResult(
                floorCode = currentFloor.levelCode,
                floorChanged = false,
                previousFloorCode = currentFloor.levelCode,
                smoothedBaroHpa = rawBaroHpa,
                estimatedZM = estimatedZM,
                verticalVelocityMps = 0.0,
                source = "Baro-Init",
            )
        }

        val ema = emaPressureHpa!! * 0.50 + rawBaroHpa * 0.50
        emaPressureHpa = ema

        val correctedHpa = (ema - weatherOffsetHpa).coerceIn(850.0, 1085.0)
        val deltaZFromDatum = pressureToAltitudeDeltaM(correctedHpa, datumBaselineHpa)
        estimatedZM = datumElevationM + deltaZFromDatum

        if (lastSampleTimeMs > 0L && timestampMs > lastSampleTimeMs) {
            val dtSec = (timestampMs - lastSampleTimeMs) / 1000.0
            if (dtSec in 0.08..6.0) {
                val instVel = ((estimatedZM - lastZM) / dtSec).coerceIn(-6.0, 6.0)
                verticalVelocityMps = verticalVelocityMps * 0.60 + instVel * 0.40
                lastSampleTimeMs = timestampMs
                lastZM = estimatedZM
            } else if (dtSec > 6.0) {
                lastSampleTimeMs = timestampMs
                lastZM = estimatedZM
                verticalVelocityMps = 0.0
            }
        } else {
            lastSampleTimeMs = timestampMs
            lastZM = estimatedZM
        }

        // Slow weather front adaptation: if stationary vertically (< 0.08 m/s) for >12s near current floor,
        // and Wi-Fi doesn't disagree, gently absorb slow meteorological pressure drift (~0.015 gain).
        val topWifiFloor = wifiFloorScores.maxByOrNull { it.value }?.key
        val wifiDisagrees = topWifiFloor != null && topWifiFloor != currentFloor.levelCode &&
            ((wifiFloorScores[topWifiFloor] ?: 0.0) - (wifiFloorScores[currentFloor.levelCode] ?: 0.0)) > 0.20

        if (abs(verticalVelocityMps) < 0.08 && !wifiDisagrees && abs(estimatedZM - currentFloor.elevationM) < 1.35) {
            if (stationarySinceMs == 0L) {
                stationarySinceMs = timestampMs
            } else if (timestampMs - stationarySinceMs >= 12_000L) {
                val expectedOffset = ema - currentFloor.baselinePressureHpa
                weatherOffsetHpa = weatherOffsetHpa * 0.985 + expectedOffset * 0.015
            }
        } else {
            stationarySinceMs = 0L
        }

        val bestWifiFloor = wifiFloorScores.maxByOrNull { it.value }
        fun effectiveDistanceM(f: FloorInfo): Double {
            val elevDist = abs(estimatedZM - f.elevationM)
            val wifiScore = wifiFloorScores[f.levelCode] ?: 0.0
            val wifiBonus = if (bestWifiFloor != null && bestWifiFloor.key == f.levelCode && wifiScore >= 0.35) {
                wifiScore * 0.75
            } else {
                0.0
            }
            return (elevDist - wifiBonus).coerceAtLeast(0.0)
        }

        val currentEff = effectiveDistanceM(currentFloor)
        val bestFloor = floors.minByOrNull { effectiveDistanceM(it) } ?: currentFloor
        val bestEff = effectiveDistanceM(bestFloor)

        val minFloorGap = floors.sortedBy { it.elevationM }
            .zipWithNext { a, b -> abs(b.elevationM - a.elevationM) }
            .filter { it > 0.5 }
            .minOrNull() ?: 3.2
        val hysteresisThreshold = (minFloorGap * 0.24).coerceIn(0.48, 0.95)

        var changed = false
        val prevCode = currentFloorCode
        var src = if (abs(verticalVelocityMps) >= 0.20) "Baro-3D" else "Baro"

        if (bestFloor.levelCode != currentFloorCode && (currentEff - bestEff) >= hysteresisThreshold) {
            if (candidateFloorCode == bestFloor.levelCode) {
                candidateHits++
            } else {
                candidateFloorCode = bestFloor.levelCode
                candidateHits = 1
            }

            val expressElevatorConfirm = abs(verticalVelocityMps) >= 0.85 && abs(estimatedZM - bestFloor.elevationM) <= 1.25
            if (candidateHits >= 2 || expressElevatorConfirm) {
                currentFloorCode = bestFloor.levelCode
                candidateFloorCode = null
                candidateHits = 0
                stationarySinceMs = 0L
                changed = true
                src = when {
                    abs(verticalVelocityMps) >= 0.80 -> "Baro+Elevator"
                    (wifiFloorScores[bestFloor.levelCode] ?: 0.0) >= 0.35 -> "Baro+WiFi"
                    else -> "Baro+Connector"
                }
            }
        } else {
            candidateFloorCode = null
            candidateHits = 0
        }

        return BaroUpdateResult(
            floorCode = currentFloorCode,
            floorChanged = changed,
            previousFloorCode = prevCode,
            smoothedBaroHpa = ema,
            estimatedZM = estimatedZM,
            verticalVelocityMps = verticalVelocityMps,
            source = src,
        )
    }

    companion object {
        fun pressureToAltitudeDeltaM(pressureHpa: Double, refPressureHpa: Double): Double {
            if (pressureHpa <= 0.0 || refPressureHpa <= 0.0) return 0.0
            return 44330.0 * (1.0 - (pressureHpa / refPressureHpa).pow(0.190263))
        }
    }
}
