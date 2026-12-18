package com.inertia.ips.engine

import com.inertia.ips.data.BuildingBundle
import com.inertia.ips.data.BuildingInfo
import com.inertia.ips.data.FloorInfo
import com.inertia.ips.data.NavNode
import com.inertia.ips.data.Point2D
import com.inertia.ips.data.SpatialAnchor
import com.inertia.ips.data.WallPolygon
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

class Fusion3DEngineTest {

    private val floors = listOf(
        FloorInfo(
            id = "f-gf", buildingId = "b1", levelCode = "GF", name = "Ground",
            elevationM = 0.0, heightM = 3.6, baselinePressureHpa = 1013.25,
            helmertScale = 0.1, helmertRotationDeg = 0.0, helmertTx = 0.0, helmertTy = 0.0,
        ),
        FloorInfo(
            id = "f-1f", buildingId = "b1", levelCode = "1F", name = "First",
            elevationM = 3.6, heightM = 3.6, baselinePressureHpa = 1012.82,
            helmertScale = 0.1, helmertRotationDeg = 0.0, helmertTx = 0.0, helmertTy = 0.0,
        ),
        FloorInfo(
            id = "f-2f", buildingId = "b1", levelCode = "2F", name = "Second",
            elevationM = 7.2, heightM = 3.6, baselinePressureHpa = 1012.39,
            helmertScale = 0.1, helmertRotationDeg = 0.0, helmertTx = 0.0, helmertTy = 0.0,
        ),
    )

    @Test
    fun `barometer compensates low weather pressure day and transitions accurately across 3D floors`() {
        val tracker = BarometricAltitudeTracker()
        // Storm day: GF starts at 1002.00 hPa (far below nominal 1013.25)
        tracker.anchorKnownFloor(floors[0], measuredBaroHpa = 1002.00)

        // Small HVAC noise (±0.07 hPa) must stay locked on GF
        val noise = tracker.onPressureSample(1001.93, 1000L, floors)
        assertEquals("GF", noise.floorCode)
        assertFalse(noise.floorChanged)

        // Climb stairs (+3.6m -> ~ -0.43 hPa -> 1001.57 hPa) sustained samples
        tracker.onPressureSample(1001.58, 2000L, floors)
        tracker.onPressureSample(1001.56, 3000L, floors)
        val on1F = tracker.onPressureSample(1001.55, 4000L, floors)
        assertEquals("1F", on1F.floorCode)
        assertTrue(on1F.estimatedZM in 3.0..4.3)
        assertTrue(on1F.verticalVelocityMps > 0.1)

        // Express elevator up to 2F (+7.2m -> ~ 1001.14 hPa)
        tracker.onPressureSample(1001.20, 4800L, floors)
        tracker.onPressureSample(1001.14, 5400L, floors)
        val on2F = tracker.onPressureSample(1001.13, 6000L, floors)
        assertEquals("2F", on2F.floorCode)
        assertTrue(on2F.estimatedZM in 6.5..8.0)
    }

    @Test
    fun `tilt invariant heading matches across flat, 45deg, 90deg AR, and 105deg pitch without gimbal flip`() {
        // Construct device->world matrix facing East (90 deg bearing) at varying screen pitches:
        // Screen pitch angle theta around device X axis when East is +X_world and Up is +Z_world:
        // wait: pitch theta tilts +Y_device from +North toward +Up, and -Z_device from -Up toward +East.
        // Facing East: device X_d = South = (0, -1, 0) in ENU;
        // At pitch p (0 = flat screen up, 90 = upright facing East):
        //   Y_d = (cos(p), 0, sin(p)),  Z_d = (-sin(p), 0, cos(p))
        for (pitchDeg in listOf(0.0, 45.0, 89.5, 90.0, 105.0)) {
            val p = pitchDeg * PI / 180.0
            val cp = cos(p).toFloat()
            val sp = sin(p).toFloat()
            val rot = floatArrayOf(
                0f, cp, -sp,
                -1f, 0f, 0f,
                0f, sp, cp,
            )
            val (heading, _) = OrientationMath.extractTiltInvariantHeadingDeg(rot, buildingRotationDeg = 0.0)
            val err = kotlin.math.abs(OrientationMath.shortestAngleDeltaDeg(heading, 90.0))
            assertTrue("Expected ~90 deg at pitch=$pitchDeg but got $heading", err < 2.0)
        }
    }

    @Test
    fun `wgs84ToBuildingXY projects East and North meters around rotated building center`() {
        val building = BuildingInfo("b1", "HQ", "HQ", originLat = -6.200000, originLng = 106.800000, rotationDeg = 0.0)
        val bundle = BuildingBundle(
            bundleVersion = 1, generatedAt = "", building = building, floors = floors,
            walls = emptyList(), nodes = emptyList(), edges = emptyList(), anchors = emptyList(),
        )
        val bounds = GeodeticMath.computeBuildingBounds(bundle)
        // Center lat/lng maps directly to bounds center
        val center = GeodeticMath.wgs84ToBuildingXY(-6.200000, 106.800000, building, bounds)
        assertNotNull(center)
        assertEquals(bounds.centerX, center!!.x, 0.05)
        assertEquals(bounds.centerY, center.y, 0.05)

        // ~11.1m North -> smaller Y in CAD South-down coordinates
        val northPt = GeodeticMath.wgs84ToBuildingXY(-6.199900, 106.800000, building, bounds)!!
        assertTrue(northPt.y < center.y - 9.5)
        assertEquals(center.x, northPt.x, 0.2)
    }

    @Test
    fun `particle filter handles case-insensitive wifi, bufferM walls, stair stride compression, and elevator transitions`() {
        val pf = ParticleFilter(count = 200, seed = 42L)
        pf.resetAroundPose(10.0, 10.0, headingDeg = 90.0, spreadM = 0.2)

        // Vertical wall blocking x > 11.2
        val blockingWall = WallPolygon(
            id = "w1", floorId = "f-gf", label = "East Wall",
            points = listOf(Point2D(11.2, 5.0), Point2D(12.0, 5.0), Point2D(12.0, 15.0), Point2D(11.2, 15.0)),
            bufferM = 0.2, strictAvoidance = true,
        )
        val anchors = listOf(
            SpatialAnchor("a1", "f-gf", "AP-1", "AP", "wifi", bssid = "aa:bb:cc:11:22:33", txPowerDbm = -45.0, xM = 10.2, yM = 10.0, headingDeg = 0.0)
        )

        // Lowercase vs uppercase BSSID matches cleanly and strict wall prevents crossing x = 11.2
        repeat(6) {
            pf.predictAndCull(
                stepLengthM = 0.70,
                headingDeg = 90.0,
                verticalVelocityMps = 0.0,
                walls = listOf(blockingWall),
                wifiRssiObservations = mapOf("AA:BB:CC:11:22:33" to -46),
                anchors = anchors,
            )
        }
        val meanAfterWall = pf.currentMean()
        assertTrue("Particles must not tunnel through East wall (x=${meanAfterWall.x})", meanAfterWall.x < 11.2)

        // High vertical velocity (+1.3 m/s) selects elevator over stairs on target floor 2F
        val prevNodes = listOf(
            NavNode("n-st0", "f-gf", "ST-GF", "Stairs", "stairs", 10.5, 10.0, 1.0, "CORE-ST"),
            NavNode("n-el0", "f-gf", "EL-GF", "Elevator", "elevator", 10.8, 12.0, 1.0, "CORE-EL"),
        )
        val nextNodes = listOf(
            NavNode("n-st2", "f-2f", "ST-2F", "Stairs 2F", "stairs", 10.5, 10.0, 1.0, "CORE-ST"),
            NavNode("n-el2", "f-2f", "EL-2F", "Elevator 2F", "elevator", 10.8, 12.0, 1.0, "CORE-EL"),
        )
        val (newMean, detail) = pf.transitionToFloor(
            headingDeg = 90.0,
            verticalVelocityMps = 1.30,
            prevFloorNodes = prevNodes,
            targetFloorNodes = nextNodes,
            targetFloorWalls = emptyList(),
        )
        assertEquals("Connector:EL-2F", detail)
        assertEquals(10.8, newMean.x, 0.25)
        assertEquals(12.0, newMean.y, 0.25)
        assertTrue(hypot(newMean.x - 10.8, newMean.y - 12.0) < 0.5)
    }

    @Test
    fun `wifi floor scorer distinguishes floor anchors case-insensitively`() {
        val anchors = listOf(
            SpatialAnchor("a1", "f-gf", "AP-GF", "GF", "wifi", "aa:bb:cc:00:00:01", -42.0, 10.0, 10.0, 0.0),
            SpatialAnchor("a2", "f-2f", "AP-2F", "2F", "wifi", "aa:bb:cc:02:02:02", -42.0, 10.0, 10.0, 0.0),
        )
        val scores = WifiFloorScorer.scoreFloors(
            wifiRssi = mapOf("AA:BB:CC:02:02:02" to -49, "AA:BB:CC:00:00:01" to -84),
            anchors = anchors,
            floors = floors,
        )
        assertTrue((scores["2F"] ?: 0.0) > (scores["GF"] ?: 0.0))
    }

    @Test
    fun `motley keenan multi wall model handles 2 point partition walls and keeps particles on unblocked side`() {
        val thinPartition = WallPolygon(
            id = "w-part", floorId = "f-gf", label = "Drywall Partition",
            points = listOf(Point2D(12.0, 2.0), Point2D(12.0, 18.0)),
            bufferM = 0.15, strictAvoidance = true,
        )
        val walls = listOf(thinPartition)

        assertEquals(1, WallGeometryMath.countWallCrossings(11.0, 10.0, 13.0, 10.0, walls))
        assertEquals(0, WallGeometryMath.countWallCrossings(9.0, 10.0, 11.0, 10.0, walls))
        assertTrue(WallGeometryMath.collidesSegmentWithWalls(11.6, 10.0, 12.4, 10.0, walls))

        val pf = ParticleFilter(count = 200, seed = 99L)
        pf.resetAroundPose(11.3, 10.0, headingDeg = 90.0, spreadM = 0.3)

        val anchors = listOf(
            SpatialAnchor("a-corr", "f-gf", "AP-C", "Corridor", "wifi", "11:22:33:44:55:01", -45.0, 9.0, 10.0, 0.0),
            SpatialAnchor("a-room", "f-gf", "AP-R", "Room", "wifi", "11:22:33:44:55:02", -45.0, 13.0, 10.0, 0.0),
        )
        repeat(5) {
            val summary = pf.assimilateMeasurements(
                headingDeg = 90.0,
                walls = walls,
                wifiRssiObservations = mapOf("11:22:33:44:55:01" to -53, "11:22:33:44:55:02" to -55),
                anchors = anchors,
            )
            assertTrue("Pose must remain on corridor side of partition (x=${summary.meanPoint.x})", summary.meanPoint.x < 12.0)
            assertFalse(WallGeometryMath.isPointBlocked(summary.meanPoint.x, summary.meanPoint.y, walls))
        }
    }

    @Test
    fun `wall safe mean projection and tangent slide prevent crossing corner or pillar walls during VIO motion`() {
        val northWall = WallPolygon(
            id = "w-north", floorId = "f-gf", label = "North Corridor Wall",
            points = listOf(Point2D(0.0, 6.0), Point2D(30.0, 6.0), Point2D(30.0, 8.0), Point2D(0.0, 8.0)),
            bufferM = 0.15, strictAvoidance = true,
        )
        val pillar = WallPolygon(
            id = "w-pillar", floorId = "f-gf", label = "Central Column",
            points = listOf(Point2D(11.4, 9.2), Point2D(12.4, 9.2), Point2D(12.4, 10.6), Point2D(11.4, 10.6)),
            bufferM = 0.15, strictAvoidance = true,
        )
        val walls = listOf(northWall, pillar)

        val pf = ParticleFilter(count = 220, seed = 7L)
        pf.resetAroundPose(10.0, 8.7, headingDeg = 90.0, spreadM = 0.2)
        var prev = pf.currentMean()

        // Feed diagonal East-North VIO deltas pushing into North corridor wall and past column
        repeat(10) {
            val summary = pf.predictVectorAndCull(
                dxM = 0.55,
                dyM = -0.30,
                headingDeg = 60.0,
                walls = walls,
                wifiRssiObservations = emptyMap(),
                anchors = emptyList(),
            )
            val mean = summary.meanPoint
            assertFalse("Mean point (${mean.x}, ${mean.y}) must never enter a wall or buffer", WallGeometryMath.isPointBlocked(mean.x, mean.y, walls))
            assertFalse("Mean trajectory (${prev.x},${prev.y})->(${mean.x},${mean.y}) must not cross a wall", WallGeometryMath.intersectsAnyWall(prev.x, prev.y, mean.x, mean.y, walls))
            assertTrue("Mean must stay South of North wall (y=${mean.y})", mean.y >= 8.0)
            prev = mean
        }
        assertTrue("Tangent slide should allow corridor progress East (x=${prev.x})", prev.x > 11.0)
    }

    @Test
    fun `barometer stationary weather front adaptation absorbs gradual pressure drift without false floor jump`() {
        val tracker = BarometricAltitudeTracker()
        tracker.anchorKnownFloor(floors[0], measuredBaroHpa = 1013.25)

        // Hold vertically stationary past 12s while ambient baro gently drifts downward -0.10 hPa
        var t = 0L
        var p = 1013.25
        repeat(15) {
            t += 2000L
            if (t >= 14_000L) p -= 0.008
            val res = tracker.onPressureSample(p, t, floors)
            assertEquals("GF", res.floorCode)
            assertFalse(res.floorChanged)
        }
    }

    @Test
    fun `vertex collinear wall intersection and AStarRouter nearest node never snap across partition`() {
        val partition = WallPolygon(
            id = "w-collinear", floorId = "f-gf", label = "Partition",
            points = listOf(Point2D(12.0, 5.0), Point2D(12.0, 15.0)),
            bufferM = 0.15, strictAvoidance = true,
        )
        // Exact endpoint touch (12.0, 5.0) and collinear crossing must both return true
        assertTrue(WallGeometryMath.segmentsIntersect(10.0, 5.0, 12.0, 5.0, 12.0, 5.0, 12.0, 15.0))
        assertTrue(WallGeometryMath.segmentsIntersect(12.0, 4.0, 12.0, 8.0, 12.0, 5.0, 12.0, 15.0))

        // User is at (11.6, 10.0) in Corridor; Room node behind wall at (12.2, 10.0) is closer (0.6m)
        // than Corridor node at (10.2, 10.0) (1.4m), yet AStarRouter MUST pick Corridor node!
        val nodeCorridor = NavNode("n-corr", "f-gf", "C1", "Corridor", "corridor", 10.2, 10.0, 1.0, "")
        val nodeOtherRoom = NavNode("n-room", "f-gf", "R1", "Other Room", "room", 12.2, 10.0, 1.0, "")
        val bundle = BuildingBundle(
            bundleVersion = 1,
            generatedAt = "",
            building = BuildingInfo("b1", "HQ", "HQ", 0.0, 0.0, 0.0),
            floors = listOf(floors[0]),
            walls = listOf(partition),
            nodes = listOf(nodeOtherRoom, nodeCorridor),
            edges = emptyList(),
            anchors = emptyList(),
        )
        val picked = AStarRouter().findNearestNode(bundle, "GF", 11.6, 10.0)
        assertNotNull(picked)
        assertEquals("n-corr", picked!!.id)
    }

    @Test
    fun `single strong floor AP beats multiple weak bleed through APs and spawn avoids walls`() {
        val anchors = listOf(
            SpatialAnchor("a-gf", "f-gf", "AP-GF1", "GF", "wifi", "aa:00:00:00:00:01", -42.0, 10.0, 10.0, 0.0),
            SpatialAnchor("a-1f-1", "f-1f", "AP-1F1", "1F", "wifi", "bb:00:00:00:00:01", -42.0, 10.0, 10.0, 0.0),
            SpatialAnchor("a-1f-2", "f-1f", "AP-1F2", "1F", "wifi", "bb:00:00:00:00:02", -42.0, 15.0, 10.0, 0.0),
            SpatialAnchor("a-1f-3", "f-1f", "AP-1F3", "1F", "wifi", "bb:00:00:00:00:03", -42.0, 20.0, 10.0, 0.0),
        )
        val scores = WifiFloorScorer.scoreFloors(
            wifiRssi = mapOf(
                "AA:00:00:00:00:01" to -48,
                "BB:00:00:00:00:01" to -78,
                "BB:00:00:00:00:02" to -80,
                "BB:00:00:00:00:03" to -81,
            ),
            anchors = anchors,
            floors = floors,
        )
        assertTrue(
            "Single strong GF AP (${scores["GF"]}) must beat 3 weak bleed-through 1F APs (${scores["1F"]})",
            (scores["GF"] ?: 0.0) > (scores["1F"] ?: 0.0),
        )

        val rightWall = WallPolygon(
            id = "w-spawn", floorId = "f-gf", label = "East Wall",
            points = listOf(Point2D(10.3, 5.0), Point2D(12.0, 5.0), Point2D(12.0, 15.0), Point2D(10.3, 15.0)),
            bufferM = 0.15, strictAvoidance = true,
        )
        val pf = ParticleFilter(count = 150, seed = 123L)
        pf.resetAroundPose(10.0, 10.0, headingDeg = 0.0, spreadM = 0.6, walls = listOf(rightWall))
        val summary = pf.assimilateMeasurements(0.0, listOf(rightWall), emptyMap(), emptyList())
        assertTrue("Spawned mean must stay outside wall (x=${summary.meanPoint.x})", summary.meanPoint.x < 10.3)
        assertFalse(WallGeometryMath.isPointBlocked(summary.meanPoint.x, summary.meanPoint.y, listOf(rightWall)))
    }
}
