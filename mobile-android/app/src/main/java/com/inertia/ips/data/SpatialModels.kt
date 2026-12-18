package com.inertia.ips.data

data class Point2D(val x: Double, val y: Double)

data class BuildingInfo(
    val id: String,
    val name: String,
    val code: String,
    val originLat: Double,
    val originLng: Double,
    val rotationDeg: Double,
)

data class FloorInfo(
    val id: String,
    val buildingId: String,
    val levelCode: String,
    val name: String,
    val elevationM: Double,
    val heightM: Double,
    val baselinePressureHpa: Double,
    val cadWidthPx: Int = 760,
    val cadHeightPx: Int = 440,
    val helmertScale: Double,
    val helmertRotationDeg: Double,
    val helmertTx: Double,
    val helmertTy: Double,
)

data class WallPolygon(
    val id: String,
    val floorId: String,
    val label: String,
    val points: List<Point2D>,
    val bufferM: Double,
    val strictAvoidance: Boolean,
)

data class NavNode(
    val id: String,
    val floorId: String,
    val code: String,
    val label: String,
    val nodeType: String,
    val xM: Double,
    val yM: Double,
    val baseCost: Double,
    val connectorGroup: String,
)

data class NavEdge(
    val id: String,
    val buildingId: String,
    val fromNodeId: String,
    val toNodeId: String,
    val edgeType: String,
    val costWeight: Double,
    val bidirectional: Boolean,
)

data class SpatialAnchor(
    val id: String,
    val floorId: String,
    val code: String,
    val label: String,
    val anchorType: String,
    val bssid: String,
    val txPowerDbm: Double,
    val xM: Double,
    val yM: Double,
    val headingDeg: Double,
)

data class BuildingBundle(
    val bundleVersion: Int,
    val generatedAt: String,
    val building: BuildingInfo,
    val floors: List<FloorInfo>,
    val walls: List<WallPolygon>,
    val nodes: List<NavNode>,
    val edges: List<NavEdge>,
    val anchors: List<SpatialAnchor>,
)

data class PoseEstimate(
    val floorCode: String = "GF",
    val xM: Double = 0.0,
    val yM: Double = 0.0,
    val zM: Double = 0.0,
    val verticalVelocityMps: Double = 0.0,
    val headingDeg: Double = 0.0,
    val pitchDeg: Double = 0.0,
    val accuracyM: Double = 0.0,
    val particleConfidence: Double = 0.0,
    val weinbergK: Double = 0.48,
    val stepLengthM: Double = 0.68,
    val baroHpa: Double = 1013.25,
    val imuAccelRms: Double = 0.0,
    val wifiApCount: Int = 0,
    val gnssState: String = "Indoor Standby",
    val mode: String = "PDR+PF",
    val floorSource: String = "Init",
    val particles: List<Point2D> = emptyList(),
    val wifiRssi: Map<String, Int> = emptyMap(),
)

data class RouteInstruction(
    val primaryDistanceLabel: String,
    val primaryManeuver: String,
    val destinationName: String,
    val etaClock: String,
    val etaMinutes: String,
    val remainingDistanceLabel: String,
    val waypoints: List<NavNode>,
)
