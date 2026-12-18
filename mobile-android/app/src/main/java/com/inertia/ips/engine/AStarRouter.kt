package com.inertia.ips.engine

import com.inertia.ips.data.BuildingBundle
import com.inertia.ips.data.NavNode
import com.inertia.ips.data.RouteInstruction
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.PriorityQueue
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.roundToInt

class AStarRouter {

    fun findNearestNode(bundle: BuildingBundle, floorCode: String, xM: Double, yM: Double): NavNode? {
        val floorId = bundle.floors.firstOrNull { it.levelCode == floorCode }?.id
        val candidates = if (floorId != null) {
            bundle.nodes.filter { it.floorId == floorId }.ifEmpty { bundle.nodes }
        } else {
            bundle.nodes
        }
        val floorWalls = if (floorId != null) {
            bundle.walls.filter { it.floorId == floorId && it.strictAvoidance }
        } else {
            emptyList()
        }
        if (floorWalls.isNotEmpty() && candidates.isNotEmpty()) {
            val clearSight = candidates.filter {
                !WallGeometryMath.isPointBlocked(it.xM, it.yM, floorWalls) &&
                    !WallGeometryMath.intersectsAnyWall(xM, yM, it.xM, it.yM, floorWalls)
            }
            if (clearSight.isNotEmpty()) {
                return clearSight.minByOrNull { hypot(it.xM - xM, it.yM - yM) }
            }
            val unblocked = candidates.filter { !WallGeometryMath.isPointBlocked(it.xM, it.yM, floorWalls) }
            if (unblocked.isNotEmpty()) {
                return unblocked.minByOrNull { hypot(it.xM - xM, it.yM - yM) }
            }
        }
        return candidates.minByOrNull { hypot(it.xM - xM, it.yM - yM) }
    }

    fun findShortestPath(
        bundle: BuildingBundle,
        startNodeId: String,
        targetNodeId: String,
    ): RouteInstruction {
        val nodeById = bundle.nodes.associateBy { it.id }
        val floorById = bundle.floors.associateBy { it.id }
        val start = nodeById[startNodeId]
        val goal = nodeById[targetNodeId]
        if (start == null || goal == null) {
            return RouteInstruction(
                primaryDistanceLabel = "--",
                primaryManeuver = "Sync building bundle",
                destinationName = "No active route",
                etaClock = "--:--",
                etaMinutes = "--",
                remainingDistanceLabel = "--",
                waypoints = emptyList(),
            )
        }

        val adj = HashMap<String, MutableList<Pair<String, Double>>>()
        for (edge in bundle.edges) {
            val a = nodeById[edge.fromNodeId] ?: continue
            val b = nodeById[edge.toNodeId] ?: continue
            val zDelta = kotlin.math.abs((floorById[a.floorId]?.elevationM ?: 0.0) - (floorById[b.floorId]?.elevationM ?: 0.0))
            val dist = hypot(a.xM - b.xM, a.yM - b.yM) + zDelta * 2.5
            val cost = (dist + b.baseCost) * edge.costWeight
            adj.getOrPut(a.id) { mutableListOf() }.add(b.id to cost)
            if (edge.bidirectional) {
                adj.getOrPut(b.id) { mutableListOf() }.add(a.id to cost)
            }
        }

        val gScore = HashMap<String, Double>().apply { put(start.id, 0.0) }
        val cameFrom = HashMap<String, String>()
        val open = PriorityQueue<Pair<String, Double>>(compareBy { it.second })
        open.add(start.id to heuristic(start, goal, floorById))

        while (open.isNotEmpty()) {
            val (currentId, _) = open.poll()!!
            if (currentId == goal.id) break
            val curG = gScore[currentId] ?: Double.POSITIVE_INFINITY
            for ((nextId, weight) in adj[currentId].orEmpty()) {
                val tentative = curG + weight
                if (tentative < (gScore[nextId] ?: Double.POSITIVE_INFINITY)) {
                    cameFrom[nextId] = currentId
                    gScore[nextId] = tentative
                    val nNode = nodeById[nextId] ?: continue
                    open.add(nextId to (tentative + heuristic(nNode, goal, floorById)))
                }
            }
        }

        val path = mutableListOf<NavNode>()
        var cursor: String? = goal.id
        while (cursor != null) {
            nodeById[cursor]?.let { path.add(it) }
            cursor = cameFrom[cursor]
        }
        path.reverse()

        if (path.isEmpty() || path.first().id != start.id) {
            return RouteInstruction(
                primaryDistanceLabel = "--",
                primaryManeuver = "Route unreachable",
                destinationName = goal.label,
                etaClock = "--:--",
                etaMinutes = "--",
                remainingDistanceLabel = "--",
                waypoints = emptyList(),
            )
        }

        val totalM = if (path.size >= 2) {
            path.zipWithNext().sumOf { (a, b) -> hypot(a.xM - b.xM, a.yM - b.yM) }.roundToInt().coerceAtLeast(1)
        } else {
            0
        }
        val firstLegM = if (path.size >= 2) {
            hypot(path[0].xM - path[1].xM, path[0].yM - path[1].yM).roundToInt().coerceAtLeast(1)
        } else {
            0
        }
        val maneuver = resolveManeuver(path, floorById)
        val etaMin = ((totalM / 64.0).roundToInt()).coerceAtLeast(1)
        val etaClock = LocalTime.now().plusMinutes(etaMin.toLong()).format(TIME_FMT)

        return RouteInstruction(
            primaryDistanceLabel = "$firstLegM m",
            primaryManeuver = maneuver,
            destinationName = goal.label,
            etaClock = etaClock,
            etaMinutes = "$etaMin min",
            remainingDistanceLabel = "$totalM m",
            waypoints = path,
        )
    }

    private fun resolveManeuver(
        path: List<NavNode>,
        floorById: Map<String, com.inertia.ips.data.FloorInfo>,
    ): String {
        if (path.size < 2) return "Arrived at destination"
        val a = path[0]
        val b = path[1]
        if (a.floorId != b.floorId) {
            val targetFloor = floorById[b.floorId]?.levelCode ?: "next floor"
            val fromElev = floorById[a.floorId]?.elevationM ?: 0.0
            val toElev = floorById[b.floorId]?.elevationM ?: 0.0
            val dir = if (toElev > fromElev) "up to" else "down to"
            return if (a.nodeType == "elevator" || b.nodeType == "elevator") {
                "Take elevator $dir $targetFloor"
            } else {
                "Take stairs $dir $targetFloor"
            }
        }
        if (path.size == 2) return "Proceed straight"
        val c = path[2]
        if (b.floorId != c.floorId) {
            val targetFloor = floorById[c.floorId]?.levelCode ?: "next floor"
            return if (b.nodeType == "elevator" || c.nodeType == "elevator") {
                "Head to elevator for $targetFloor"
            } else {
                "Head to stairs for $targetFloor"
            }
        }
        val h1 = atan2(b.yM - a.yM, b.xM - a.xM)
        val h2 = atan2(c.yM - b.yM, c.xM - b.xM)
        var delta = (h2 - h1) * 180.0 / kotlin.math.PI
        while (delta > 180.0) delta -= 360.0
        while (delta < -180.0) delta += 360.0
        return when {
            delta > 28.0 -> "Turn right"
            delta < -28.0 -> "Turn left"
            else -> "Proceed straight"
        }
    }

    private fun heuristic(a: NavNode, b: NavNode, floorById: Map<String, com.inertia.ips.data.FloorInfo>): Double {
        val dz = kotlin.math.abs((floorById[a.floorId]?.elevationM ?: 0.0) - (floorById[b.floorId]?.elevationM ?: 0.0))
        return hypot(a.xM - b.xM, a.yM - b.yM) + dz * 2.0
    }

    companion object {
        private val TIME_FMT = DateTimeFormatter.ofPattern("HH:mm")
    }
}
