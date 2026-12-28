package com.local.bambi.map

import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** 环境层查询类型；与 12 km 道路底图分开缓存/请求。 */
enum class EnvironmentLayer(val id: String, val queryVersion: Int) {
    BUILDINGS("buildings", 1),
    POI_SHOPS_FOOD_HEALTH("poi_shops_food_health", 2),
    POI_TRANSPORT_PUBLIC("poi_transport_public", 2),
    RESIDENTIAL("residential", 4),
    ENTRANCES("entrances", 1),
}

data class EnvironmentLayerResult(
    val layer: EnvironmentLayer,
    val parsed: ParsedEnvironment,
    val rawBytes: Int,
    /** 已移除 uid/user/changeset 的 Overpass 原始 JSON，供 v2 层缓存使用。 */
    val sanitizedJson: String,
)

/**
 * 分层 Overpass 查询；不修改现有 12 km 底图 MapFetcher。
 * 只请求需要的类别，显式 out meta geom；逐镜像尝试、每次只向一个镜像发送。
 */
object MapEnvironmentFetcher {
    private val ENDPOINTS = listOf(
        "https://overpass-api.de/api/interpreter",
        "https://overpass.kumi.systems/api/interpreter",
        "https://overpass.openstreetmap.ru/api/interpreter",
    )
    private const val CONNECT_TIMEOUT = 20_000
    private const val READ_TIMEOUT = 90_000
    /** 每层响应字节硬上限，防单次响应过大。 */
    const val MAX_RESPONSE_BYTES = 16 * 1024 * 1024

    fun buildQuery(layer: EnvironmentLayer, lat: Double, lon: Double, radiusM: Int): String {
        val around = "around:$radiusM,$lat,$lon"
        val body = when (layer) {
            EnvironmentLayer.BUILDINGS ->
                "way[\"building\"]($around); relation[\"building\"]($around);"
            EnvironmentLayer.POI_SHOPS_FOOD_HEALTH ->
                "nwr[\"shop\"]($around);" +
                    "nwr[\"amenity\"]($around);" +
                    "nwr[\"tourism\"]($around);" +
                    "nwr[\"office\"]($around);" +
                    "nwr[\"healthcare\"]($around);" +
                    "nwr[\"craft\"]($around);" +
                    "nwr[\"historic\"]($around);"
            EnvironmentLayer.POI_TRANSPORT_PUBLIC ->
                "nwr[\"railway\"~\"^(subway_entrance|station)$\"]($around);" +
                    "nwr[\"public_transport\"]($around);" +
                    "nwr[\"highway\"=\"bus_stop\"]($around);" +
                    "nwr[\"leisure\"]($around);"
            EnvironmentLayer.RESIDENTIAL ->
                "nwr[\"landuse\"]($around); nwr[\"natural\"]($around); nwr[\"leisure\"]($around); nwr[\"place\"]($around);"
            EnvironmentLayer.ENTRANCES ->
                "nwr[\"entrance\"]($around);"
        }
        return "[out:json][timeout:60];($body);out meta geom;"
    }

    private fun readLimited(c: HttpURLConnection, maxBytes: Int = MAX_RESPONSE_BYTES): String {
        val code = c.responseCode
        if (code !in 200..299) throw IllegalStateException("地图服务返回 HTTP $code")
        val input = c.inputStream
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        var total = 0
        input.use {
            while (true) {
                val n = it.read(buf); if (n < 0) break
                total += n
                if (total > maxBytes) throw IllegalStateException("环境地图响应过大（上限 ${maxBytes / (1024 * 1024)} MiB）")
                out.write(buf, 0, n)
            }
        }
        return out.toString(Charsets.UTF_8.name())
    }

    private fun post(endpoint: String, query: String): Pair<String, Int> {
        val c = (URL(endpoint).openConnection() as HttpURLConnection).apply {
            connectTimeout = CONNECT_TIMEOUT; readTimeout = READ_TIMEOUT; requestMethod = "POST"; doOutput = true
            setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            setRequestProperty("User-Agent", "bambi-reminder/2.0 (personal use)")
        }
        try {
            OutputStreamWriter(c.outputStream, Charsets.UTF_8).use { it.write("data=" + URLEncoder.encode(query, "UTF-8")) }
            val text = readLimited(c)
            return text to text.toByteArray(Charsets.UTF_8).size
        } finally { c.disconnect() }
    }

    /** 不把贡献者标识写入层缓存；对象 version/timestamp/tags/geometry 保留。 */
    internal fun sanitizeOverpassJson(raw: String): String {
        val root = org.json.JSONObject(raw)
        val els = root.optJSONArray("elements") ?: org.json.JSONArray()
        for (i in 0 until els.length()) {
            val e = els.optJSONObject(i) ?: continue
            e.remove("uid"); e.remove("user"); e.remove("changeset")
        }
        return root.toString()
    }

    suspend fun fetch(layer: EnvironmentLayer, lat: Double, lon: Double, radiusM: Int): Result<EnvironmentLayerResult> {
        val q = buildQuery(layer, lat, lon, radiusM)
        var last: Throwable? = null
        for (ep in ENDPOINTS) {
            try {
                val (raw, size) = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { post(ep, q) }
                val sanitized = sanitizeOverpassJson(raw)
                val parsed = MapEnvironmentParser.parse(sanitized, System.currentTimeMillis())
                android.util.Log.i("MapEnvFetcher", "$layer ok from $ep raw=${raw.length} labels=${parsed.placeLabels.size} pois=${parsed.pois.size}")
                return Result.success(EnvironmentLayerResult(layer, parsed, size, sanitized))
            } catch (t: Throwable) {
                last = t
                android.util.Log.w("MapEnvFetcher", "$layer endpoint $ep failed: ${t.message}")
            }
        }
        return Result.failure(last ?: IllegalStateException("地图服务连接失败"))
    }
}
