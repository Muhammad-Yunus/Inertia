package com.inertia.ips.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONArray
import org.json.JSONObject

class BundleDatabase(context: Context) : SQLiteOpenHelper(context, DB_NAME, null, DB_VERSION) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS offline_bundles (
                building_id TEXT PRIMARY KEY,
                bundle_version INTEGER NOT NULL,
                payload_json TEXT NOT NULL,
                saved_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        db.execSQL("DROP TABLE IF EXISTS offline_bundles")
        onCreate(db)
    }

    fun saveBundleJson(buildingId: String, version: Int, rawJson: String) {
        val values = ContentValues().apply {
            put("building_id", buildingId)
            put("bundle_version", version)
            put("payload_json", rawJson)
            put("saved_at", System.currentTimeMillis())
        }
        writableDatabase.insertWithOnConflict(
            "offline_bundles",
            null,
            values,
            SQLiteDatabase.CONFLICT_REPLACE,
        )
    }

    fun loadBundle(buildingId: String): BuildingBundle? {
        readableDatabase.rawQuery(
            "SELECT payload_json FROM offline_bundles WHERE building_id = ? LIMIT 1",
            arrayOf(buildingId),
        ).use { cursor ->
            if (!cursor.moveToFirst()) return null
            return parseBundle(cursor.getString(0))
        }
    }

    companion object {
        private const val DB_NAME = "inertia_offline_bundle.db"
        private const val DB_VERSION = 1

        fun parseBundle(rawJson: String): BuildingBundle {
            val root = JSONObject(rawJson)
            val bObj = root.getJSONObject("building")
            val building = BuildingInfo(
                id = bObj.getString("id"),
                name = bObj.getString("name"),
                code = bObj.getString("code"),
                originLat = bObj.getDouble("originLat"),
                originLng = bObj.getDouble("originLng"),
                rotationDeg = bObj.optDouble("rotationDeg", 0.0),
            )

            val floorsArr = root.getJSONArray("floors")
            val floors = buildList {
                for (i in 0 until floorsArr.length()) {
                    val f = floorsArr.getJSONObject(i)
                    add(
                        FloorInfo(
                            id = f.getString("id"),
                            buildingId = f.getString("buildingId"),
                            levelCode = f.getString("levelCode"),
                            name = f.getString("name"),
                            elevationM = f.getDouble("elevationM"),
                            heightM = f.optDouble("heightM", 3.6),
                            baselinePressureHpa = f.optDouble("baselinePressureHpa", 1013.25),
                            cadWidthPx = f.optInt("cadWidthPx", 760),
                            cadHeightPx = f.optInt("cadHeightPx", 440),
                            helmertScale = f.optDouble("helmertScale", 0.1),
                            helmertRotationDeg = f.optDouble("helmertRotationDeg", 0.0),
                            helmertTx = f.optDouble("helmertTx", 0.0),
                            helmertTy = f.optDouble("helmertTy", 0.0),
                        )
                    )
                }
            }

            val wallsArr = root.optJSONArray("walls") ?: JSONArray()
            val walls = buildList {
                for (i in 0 until wallsArr.length()) {
                    val w = wallsArr.getJSONObject(i)
                    val ptsJson = w.getJSONArray("points")
                    val pts = buildList {
                        for (j in 0 until ptsJson.length()) {
                            val p = ptsJson.getJSONObject(j)
                            add(Point2D(p.getDouble("x"), p.getDouble("y")))
                        }
                    }
                    add(
                        WallPolygon(
                            id = w.getString("id"),
                            floorId = w.getString("floorId"),
                            label = w.optString("label", "Wall"),
                            points = pts,
                            bufferM = w.optDouble("bufferM", 0.35),
                            strictAvoidance = w.optBoolean("strictAvoidance", true),
                        )
                    )
                }
            }

            val nodesArr = root.optJSONArray("nodes") ?: JSONArray()
            val nodes = buildList {
                for (i in 0 until nodesArr.length()) {
                    val n = nodesArr.getJSONObject(i)
                    add(
                        NavNode(
                            id = n.getString("id"),
                            floorId = n.getString("floorId"),
                            code = n.getString("code"),
                            label = n.optString("label", n.getString("code")),
                            nodeType = n.optString("nodeType", "corridor"),
                            xM = n.getDouble("xM"),
                            yM = n.getDouble("yM"),
                            baseCost = n.optDouble("baseCost", 1.0),
                            connectorGroup = n.optString("connectorGroup", ""),
                        )
                    )
                }
            }

            val edgesArr = root.optJSONArray("edges") ?: JSONArray()
            val edges = buildList {
                for (i in 0 until edgesArr.length()) {
                    val e = edgesArr.getJSONObject(i)
                    add(
                        NavEdge(
                            id = e.getString("id"),
                            buildingId = e.getString("buildingId"),
                            fromNodeId = e.getString("fromNodeId"),
                            toNodeId = e.getString("toNodeId"),
                            edgeType = e.optString("edgeType", "walkway"),
                            costWeight = e.optDouble("costWeight", 1.0),
                            bidirectional = e.optBoolean("bidirectional", true),
                        )
                    )
                }
            }

            val anchorsArr = root.optJSONArray("anchors") ?: JSONArray()
            val anchors = buildList {
                for (i in 0 until anchorsArr.length()) {
                    val a = anchorsArr.getJSONObject(i)
                    add(
                        SpatialAnchor(
                            id = a.getString("id"),
                            floorId = a.getString("floorId"),
                            code = a.getString("code"),
                            label = a.optString("label", a.getString("code")),
                            anchorType = a.getString("anchorType"),
                            bssid = a.optString("bssid", ""),
                            txPowerDbm = a.optDouble("txPowerDbm", -56.0),
                            xM = a.getDouble("xM"),
                            yM = a.getDouble("yM"),
                            headingDeg = a.optDouble("headingDeg", 0.0),
                        )
                    )
                }
            }

            return BuildingBundle(
                bundleVersion = root.optInt("bundleVersion", 1),
                generatedAt = root.optString("generatedAt", ""),
                building = building,
                floors = floors,
                walls = walls,
                nodes = nodes,
                edges = edges,
                anchors = anchors,
            )
        }
    }
}
