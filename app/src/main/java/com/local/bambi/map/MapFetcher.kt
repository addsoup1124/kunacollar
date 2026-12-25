package com.local.bambi.map

import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale
import java.util.zip.GZIPInputStream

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

    /** 多个公共镜像，一个不通快速换下一个（实测优先把响应稳定的放前面） */
    private val ENDPOINTS = listOf(
        "https://z.overpass-api.de/api/interpreter",
        "https://maps.mail.ru/osm/tools/overpass/api/interpreter",
        "https://overpass-api.de/api/interpreter",
        "https://lz4.overpass-api.de/api/interpreter",
        "https://overpass.kumi.systems/api/interpreter",
    )

    private const val CONNECT_TIMEOUT = 10_000
    private const val READ_TIMEOUT = 18_000
    /** Overpass 单次响应读取上限：24 MiB（避免超大城市响应把内存打爆）。 */
    private const val MAX_RESPONSE_BYTES = 24 * 1024 * 1024
    /** 首轮失败时自动降级到更小半径的轻量查询，提升高密度城市成功率。 */
    private const val FALLBACK_RADIUS_M = 2_500

    /** 校验经纬度是否为有限且合法的 WGS-84 坐标。 */
    internal fun isValidCoord(lat: Double, lon: Double): Boolean =
        lat.isFinite() && lon.isFinite() && lat in -90.0..90.0 && lon in -180.0..180.0

    /**
     * 生成 Overpass 查询。
     * 默认 [light] = true：仅拉取主干/住宅道路与水体/公园，避免 service/footway/碎绿地打爆公共 Overpass。
     */
    fun buildQuery(lat: Double, lon: Double, r: Int, light: Boolean = true): String {
        val hw = if (light) {
            """way["highway"~"motorway|trunk|primary|secondary|tertiary|residential|unclassified|living_street"](around:$r,$lat,$lon);"""
        } else {
            """way["highway"~"motorway|trunk|primary|secondary|tertiary|residential|unclassified|living_street|service|pedestrian|footway|cycleway|path"](around:$r,$lat,$lon);"""
        }
        val extra = if (light) {
            ""
        } else {
            """
  way["landuse"~"grass|forest|recreation_ground|village_green"](around:$r,$lat,$lon);
  way["leisure"~"garden|pitch"](around:$r,$lat,$lon);"""
        }
        return """
[out:json][timeout:20];
(
  $hw
  way["waterway"](around:$r,$lat,$lon);
  way["natural"="water"](around:$r,$lat,$lon);
  way["leisure"="park"](around:$r,$lat,$lon);$extra
);
out geom qt;
""".trim()
    }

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

    /** 最近一次成功请求的响应编码（诊断用，无隐私数据）。 */
    @Volatile
    private var lastEncoding: String = "plain"

    /** 抓取并转成 App 用的紧凑格式；首轮失败时自动降级到更小半径。 */
    fun fetch(
        lat: Double,
        lon: Double,
        radiusM: Int,
        onAttempt: ((String) -> Unit)? = null,
    ): String? {
        if (!isValidCoord(lat, lon) || radiusM <= 0) {
            throw IllegalArgumentException("无效的地图坐标或半径")
        }
        val plans = buildList {
            add(radiusM to true)
            if (radiusM > FALLBACK_RADIUS_M) add(FALLBACK_RADIUS_M to true)
        }
        var lastErr: String? = null
        for ((r, light) in plans) {
            val q = buildQuery(lat, lon, r, light = light)
            for (ep in ENDPOINTS) {
                val host = runCatching { URL(ep).host }.getOrDefault(ep)
                val t0 = System.currentTimeMillis()
                val raw = runCatching { post(ep, q) }.getOrElse {
                    lastErr = it.message
                    onAttempt?.invoke("fail host=$host r=$r ms=${System.currentTimeMillis() - t0} err=${it.javaClass.simpleName}:${it.message?.take(80)}")
                    null
                } ?: continue
                val packed = runCatching { compact(raw, lat, lon, r) }.getOrElse {
                    lastErr = it.message
                    onAttempt?.invoke("compact_fail host=$host r=$r bytes=${raw.length} err=${it.message?.take(80)}")
                    null
                } ?: continue
                onAttempt?.invoke("ok host=$host r=$r enc=$lastEncoding rawBytes=${raw.length} packedBytes=${packed.length} ms=${System.currentTimeMillis() - t0}")
                return packed
            }
        }
        if (lastErr != null) throw IllegalStateException(lastErr)
        return null
    }

    private fun post(endpoint: String, query: String): String {
        val c = (URL(endpoint).openConnection() as HttpURLConnection).apply {
            connectTimeout = CONNECT_TIMEOUT
            readTimeout = READ_TIMEOUT
            instanceFollowRedirects = false
            requestMethod = "POST"
            doOutput = true
            setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            setRequestProperty("Accept-Encoding", "gzip")
            setRequestProperty("User-Agent", "bambi-reminder/2.0 (personal use)")
        }
        try {
            OutputStreamWriter(c.outputStream, Charsets.UTF_8).use {
                it.write("data=" + URLEncoder.encode(query, "UTF-8"))
            }
            val code = c.responseCode
            if (code in 300..399) {
                error("地图服务返回重定向（HTTP $code）")
            }
            if (code !in 200..299) {
                error("地图服务返回 HTTP $code")
            }
            return c.inputStream.use { raw ->
                val enc = c.contentEncoding
                lastEncoding = if (enc.isNullOrBlank()) "plain" else enc.lowercase(Locale.US)
                // 显式设置 Accept-Encoding: gzip 后 HttpURLConnection 不会自动解压；
                // 解压后仍走有界 readUtf8Limited，防止高压缩比 gzip 炸弹 OOM。
                openDecodedStream(raw, enc).use { decoded ->
                    readUtf8Limited(decoded, MAX_RESPONSE_BYTES)
                        ?: error("地图数据超过大小上限")
                }
            }
        } finally {
            c.disconnect()
        }
    }

    internal fun openDecodedStream(raw: InputStream, contentEncoding: String?): InputStream {
        val enc = contentEncoding?.lowercase(Locale.US).orEmpty()
        return if (enc.contains("gzip")) GZIPInputStream(raw) else raw
    }

    internal fun readUtf8Limited(input: InputStream, maxBytes: Int): String? {
        val out = ByteArrayOutputStream(minOf(maxBytes, 8 * 1024))
        val buf = ByteArray(8 * 1024)
        var total = 0
        while (true) {
            val remaining = maxBytes - total
            val toRead = if (remaining > 0) minOf(buf.size, remaining) else 1
            val n = input.read(buf, 0, toRead)
            if (n < 0) break
            if (n == 0) continue
            if (total + n > maxBytes) return null
            out.write(buf, 0, n)
            total += n
        }
        return out.toString(Charsets.UTF_8.name())
    }

    /** Overpass 原始响应 → 我们自己的紧凑 JSON */
    fun compact(raw: String, lat: Double, lon: Double, radiusM: Int): String {
        val root = JSONObject(raw)
        val remark = root.optString("remark").trim()
        val els = root.optJSONArray("elements") ?: JSONArray()
        if (els.length() == 0 && remark.isNotEmpty()) {
            throw IllegalStateException("地图服务报错：${remark.take(120)}")
        }

        val roads = JSONArray()
        val water = JSONArray()
        val waterways = JSONArray()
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
                    roads.put(o)
                }
                tags.optString("natural") == "water" -> water.put(pts)
                // waterway 通常是开放折线（河流/水渠中心线），单独存，避免渲染时被强行闭合填充成块。
                tags.optString("waterway").isNotEmpty() -> waterways.put(pts)

                tags.optString("leisure").let { it == "park" || it == "garden" || it == "pitch" } ||
                    tags.optString("landuse").let {
                        it == "grass" || it == "forest" ||
                            it == "recreation_ground" || it == "village_green"
                    } -> green.put(pts)
            }
        }

        if (roads.length() == 0 && water.length() == 0 && waterways.length() == 0 && green.length() == 0) {
            throw IllegalStateException("地图数据为空，请稍后重试")
        }

        val doc = JSONObject()
        doc.put("attribution", "© OpenStreetMap contributors (ODbL)")
        doc.put("center", JSONArray().put(lat).put(lon))
        doc.put("radiusM", radiusM)
        doc.put("roads", roads)
        doc.put("water", water)
        doc.put("waterways", waterways)
        doc.put("green", green)
        return doc.toString()
    }
}
