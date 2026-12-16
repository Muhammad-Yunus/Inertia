package com.inertia.ips.engine

import com.inertia.ips.data.Point2D
import com.inertia.ips.data.SpatialAnchor
import com.inertia.ips.data.WallPolygon
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

data class Particle(
    var x: Double,
    var y: Double,
    var headingDeg: Double,
    var weight: Double,
)

class ParticleFilter(private val count: Int = 250) {

    private val rng = Random(System.currentTimeMillis())
    private var particles = MutableList(count) { Particle(34.6, 17.8, 142.4, 1.0 / count) }

    fun resetAroundPose(xM: Double, yM: Double, headingDeg: Double, spreadM: Double = 0.28) {
        particles = MutableList(count) {
            Particle(
                x = xM + gaussian() * spreadM,
                y = yM + gaussian() * spreadM,
                headingDeg = (headingDeg + gaussian() * 4.0 + 360.0) % 360.0,
                weight = 1.0 / count,
            )
        }
    }

    fun predictAndCull(
        stepLengthM: Double,
        headingDeg: Double,
        walls: List<WallPolygon>,
        wifiRssiObservations: Map<String, Int>,
        anchors: List<SpatialAnchor>,
    ): Triple<Point2D, Double, List<Point2D>> {
        var totalWeight = 0.0

        for (p in particles) {
            val noisyStep = (stepLengthM + gaussian() * 0.08).coerceAtLeast(0.05)
            val noisyHeading = (headingDeg + gaussian() * 3.5 + 360.0) % 360.0
            val rad = noisyHeading * PI / 180.0
            val nextX = p.x + noisyStep * sin(rad)
            val nextY = p.y - noisyStep * cos(rad)

            if (intersectsAnyWall(p.x, p.y, nextX, nextY, walls) || isInsideAnyWall(nextX, nextY, walls)) {
                p.weight *= 0.02
            } else {
                p.x = nextX
                p.y = nextY
                p.headingDeg = noisyHeading
                p.weight = maxOf(p.weight, 1e-4)
            }

            if (wifiRssiObservations.isNotEmpty()) {
                var likelihood = 1.0
                for (anchor in anchors) {
                    if (anchor.anchorType != "wifi" || anchor.bssid.isBlank()) continue
                    val observedRssi = wifiRssiObservations[anchor.bssid] ?: continue
                    val dist = hypot(p.x - anchor.xM, p.y - anchor.yM).coerceAtLeast(1.0)
                    val expectedRssi = anchor.txPowerDbm - 22.0 * kotlin.math.log10(dist)
                    val diff = observedRssi - expectedRssi
                    likelihood *= exp(-(diff * diff) / 72.0)
                }
                p.weight *= likelihood.coerceAtLeast(0.05)
            }

            totalWeight += p.weight
        }

        if (totalWeight <= 1e-9) {
            val meanX = particles.map { it.x }.average()
            val meanY = particles.map { it.y }.average()
            resetAroundPose(meanX, meanY, headingDeg, 0.9)
            return Triple(Point2D(meanX, meanY), 84.0, particles.map { Point2D(it.x, it.y) })
        }

        for (p in particles) {
            p.weight /= totalWeight
        }

        // Low-variance systematic resampling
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
            resampled.add(Particle(src.x, src.y, src.headingDeg, step))
        }
        particles = resampled

        val meanX = particles.sumOf { it.x } / count
        val meanY = particles.sumOf { it.y } / count
        val spread = sqrt(particles.sumOf { (it.x - meanX) * (it.x - meanX) + (it.y - meanY) * (it.y - meanY) } / count)
        val confidence = (100.0 - spread * 9.5).coerceIn(72.0, 99.6)

        return Triple(Point2D(meanX, meanY), confidence, particles.take(36).map { Point2D(it.x, it.y) })
    }

    private fun gaussian(): Double {
        val u1 = rng.nextDouble().coerceAtLeast(1e-6)
        val u2 = rng.nextDouble()
        return sqrt(-2.0 * kotlin.math.ln(u1)) * cos(2.0 * PI * u2)
    }

    private fun isInsideAnyWall(x: Double, y: Double, walls: List<WallPolygon>): Boolean {
        for (w in walls) {
            if (!w.strictAvoidance || w.points.size < 3) continue
            var inside = false
            var j = w.points.lastIndex
            for (i in w.points.indices) {
                val pi = w.points[i]
                val pj = w.points[j]
                val intersect = ((pi.y > y) != (pj.y > y)) &&
                    (x < (pj.x - pi.x) * (y - pi.y) / ((pj.y - pi.y).takeIf { kotlin.math.abs(it) > 1e-9 } ?: 1e-9) + pi.x)
                if (intersect) inside = !inside
                j = i
            }
            if (inside) return true
        }
        return false
    }

    private fun intersectsAnyWall(x1: Double, y1: Double, x2: Double, y2: Double, walls: List<WallPolygon>): Boolean {
        for (w in walls) {
            if (!w.strictAvoidance || w.points.size < 3) continue
            for (i in w.points.indices) {
                val a = w.points[i]
                val b = w.points[(i + 1) % w.points.size]
                if (segmentsIntersect(x1, y1, x2, y2, a.x, a.y, b.x, b.y)) return true
            }
        }
        return false
    }

    private fun segmentsIntersect(
        ax: Double, ay: Double, bx: Double, by: Double,
        cx: Double, cy: Double, dx: Double, dy: Double,
    ): Boolean {
        fun ccw(p1x: Double, p1y: Double, p2x: Double, p2y: Double, p3x: Double, p3y: Double): Double =
            (p3y - p1y) * (p2x - p1x) - (p2y - p1y) * (p3x - p1x)

        val d1 = ccw(cx, cy, dx, dy, ax, ay)
        val d2 = ccw(cx, cy, dx, dy, bx, by)
        val d3 = ccw(ax, ay, bx, by, cx, cy)
        val d4 = ccw(ax, ay, bx, by, dx, dy)
        return ((d1 > 0 && d2 < 0) || (d1 < 0 && d2 > 0)) && ((d3 > 0 && d4 < 0) || (d3 < 0 && d4 > 0))
    }
}
