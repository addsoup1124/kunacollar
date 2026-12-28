package com.local.bambi.map

import org.json.JSONArray
import org.json.JSONObject
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * 从公开的 OpenStreetMap Overpass API 抓本地矢量地图。
 *
 * 为什么是运行时抓而不是打包：
 * 打包进去的只能是某一个地方的地图，别人装了就是错的。
 * 每个用户在自己手机上按自己的位置抓一次，存本地，之后完全离线。
 *
 * 抓的是公开数据（ODbL 授权，界面必须署名），不是私有服务。
 */
object MapFetcher {

    /** 多个公共镜像，一个不通换下一个 */
    private val ENDPOINTS = listOf(
        "https://overpass-api.de/api/interpreter",
        "https://overpass.kumi.systems/api/interpreter",
        "https://overpass.private.coffee/api/interpreter",
        "https://overpass.openstreetmap.ru/api/interpreter",
    )

    /** 展示给用户确认的镜像列表（与运行时故障转移顺序一致）。 */
    val endpoints: List<String> get() = ENDPOINTS

    private const val CONNECT_TIMEOUT = 20_000
    private const val READ_TIMEOUT = 120_000

    /** 只取点线面。楼太多太碎，先不要。 */
    fun buildQuery(lat: Double, lon: Double, r: Int): String = """
[out:json][timeout:90];
(
  way["highway"](around:$r,$lat,$lon);
  way["waterway"](around:$r,$lat,$lon);
  way["natural"="water"](around:$r,$lat,$lon);
  way["leisure"="park"](around:$r,$lat,$lon);
  way["landuse"~"grass|forest|recreation_ground|village_green"](around:$r,$lat,$lon);
  way["leisure"~"garden|pitch"](around:$r,$lat,$lon);
);
out geom;
""".trim()

    /** 道路等级 → 线宽（米）与绘制层级。层级越大越次要。 */
    private val ROAD_CLASS: Map<String, Pair<Float, Int>> = mapOf(
        "motorway" to (26f to 0), "motorway_link" to (14f to 0),
        "trunk" to (22f to 0), "trunk_link" to (12f to 0),
        "primary" to (18f to 1), "primary_link" to (10f to 1),
        "secondary" to (14f to 1), "secondary_link" to (9f to 1),
        "tertiary" to (11f to 2), "tertiary_link" to (7f to 2),
        "residential" to (8f to 3), "unclassified" to (7f to 3),
        "living_street" to (6f to 3), "service" to (5f to 4),
        "pedestrian" to (5f to 4),
        "footway" to (2f to 5), "path" to (2f to 5),
        "cycleway" to (2f to 5), "steps" to (2f to 5),
    )

    private fun round5(v: Double) = Math.round(v * 1e5) / 1e5

    /** 抓取并转成 App 用的紧凑格式。返回 null 表示所有镜像都不通。 */
    fun fetch(lat: Double, lon: Double, radiusM: Int): String? {
        val q = buildQuery(lat, lon, radiusM)
        var lastErr: String? = null
        for (ep in ENDPOINTS) {
            val raw = runCatching { post(ep, q) }.getOrElse {
                lastErr = it.message
                android.util.Log.w("MapFetcher", "endpoint $ep failed: ${it.message}")
                null
            } ?: continue
            val packed = runCatching { compact(raw, lat, lon, radiusM) }.onFailure {
                android.util.Log.w("MapFetcher", "compact failed for $ep: ${it.message}")
            }.getOrNull() ?: continue
            android.util.Log.i("MapFetcher", "base map ok from $ep raw=${raw.length} packed=${packed.length}")
            return packed
        }
        if (lastErr != null) throw IllegalStateException("在线底图失败：$lastErr")
        return null
    }

    private fun post(endpoint: String, query: String): String {
        val c = (URL(endpoint).openConnection() as HttpURLConnection).apply {
            connectTimeout = CONNECT_TIMEOUT
            readTimeout = READ_TIMEOUT
            requestMethod = "POST"
            doOutput = true
            setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            setRequestProperty("User-Agent", "bambi-reminder/2.0 (personal use)")
        }
        try {
            OutputStreamWriter(c.outputStream, Charsets.UTF_8).use {
                it.write("data=" + URLEncoder.encode(query, "UTF-8"))
            }
            val code = c.responseCode
            if (code !in 200..299) {
                error("地图服务返回 HTTP $code")
            }
            return c.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } finally {
            c.disconnect()
        }
    }

    /** Overpass 原始响应 → 我们自己的紧凑 JSON */
    fun compact(raw: String, lat: Double, lon: Double, radiusM: Int): String {
        val root = JSONObject(raw)
        val els = root.optJSONArray("elements") ?: JSONArray()

        val roads = JSONArray()
        val water = JSONArray()
        val green = JSONArray()

        for (i in 0 until els.length()) {
            val e = els.optJSONObject(i) ?: continue
            if (e.optString("type") != "way") continue
            val geom = e.optJSONArray("geometry") ?: continue
            if (geom.length() < 2) continue

            val pts = JSONArray()
            for (j in 0 until geom.length()) {
                val g = geom.optJSONObject(j) ?: continue
                if (!g.has("lat") || !g.has("lon")) continue
                val arr = JSONArray()
                arr.put(round5(g.getDouble("lat")))
                arr.put(round5(g.getDouble("lon")))
                pts.put(arr)
            }
            if (pts.length() < 2) continue

            val tags = e.optJSONObject("tags") ?: JSONObject()
            val highway = tags.optString("highway")
            when {
                highway.isNotEmpty() -> {
                    val cls = ROAD_CLASS[highway] ?: continue
                    val o = JSONObject()
                    o.put("w", cls.first.toDouble())
                    o.put("l", cls.second)
                    o.put("p", pts)
                    tags.optString("name").takeIf { it.isNotBlank() }?.let { o.put("n", it) }
                    tags.optString("ref").takeIf { it.isNotBlank() }?.let { o.put("r", it) }
                    if (tags.optString("bridge") in setOf("yes", "viaduct", "boardwalk")) o.put("b", true)
                    if (tags.optString("tunnel") in setOf("yes", "building_passage", "avalanche_protector")) o.put("t", true)
                    tags.optString("surface").takeIf { it.isNotBlank() }?.let { o.put("s", it) }
                    roads.put(o)
                }
                tags.optString("waterway").isNotEmpty() ||
                    tags.optString("natural") == "water" -> water.put(pts)

                tags.optString("leisure").let { it == "park" || it == "garden" || it == "pitch" } ||
                    tags.optString("landuse").let {
                        it == "grass" || it == "forest" ||
                            it == "recreation_ground" || it == "village_green"
                    } -> green.put(pts)
            }
        }

        val doc = JSONObject()
        doc.put("attribution", "© OpenStreetMap contributors (ODbL)")
        doc.put("center", JSONArray().put(lat).put(lon))
        doc.put("radiusM", radiusM)
        doc.put("roads", roads)
        doc.put("water", water)
        doc.put("green", green)
        return doc.toString()
    }
}
