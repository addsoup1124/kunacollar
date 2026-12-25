package com.local.bambi.map

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.cos

/** 平面坐标，单位米，+X 向东、+Y 向北，原点在地图中心 */
data class Pt(val x: Float, val y: Float)

data class MapRoad(val widthM: Float, val layer: Int, val pts: List<Pt>)

/**
 * **真实**矢量地图。
 *
 * 数据来自 OpenStreetMap（公开数据，ODbL 授权），由 MapFetcher 在用户手机上
 * 按他自己所在的位置抓取。只保留点线面：路是折线、水体/绿地是多边形。
 * 没有瓦片、没有卫星影像、没有第三方地图 SDK。
 *
 * 坐标系：经纬度按等距圆柱近似投影成米，原点取数据包中心。
 * 十几公里的尺度上误差可忽略，不值得为此引入真正的墨卡托。
 */
data class RealMap(
    val centerLat: Double,
    val centerLon: Double,
    val radiusM: Float,
    val attribution: String,
    val roads: List<MapRoad>,
    val water: List<List<Pt>>,
    val green: List<List<Pt>>,
    /** 开放河流/水渠折线（仅描边，不强行闭合填充）。 */
    val waterways: List<List<Pt>> = emptyList(),
) {
    /** 把经纬度投影到本图的米坐标系 */
    fun project(lat: Double, lon: Double): Pt {
        val mLon = M_PER_DEG_LAT * cos(Math.toRadians(centerLat))
        return Pt(
            ((lon - centerLon) * mLon).toFloat(),
            ((lat - centerLat) * M_PER_DEG_LAT).toFloat(),
        )
    }

    companion object {
        const val M_PER_DEG_LAT = 111_320.0

        fun parse(text: String): RealMap {
            val root = JSONObject(text)
            val c = root.getJSONArray("center")
            val centerLat = c.getDouble(0)
            val centerLon = c.getDouble(1)
            val mLon = M_PER_DEG_LAT * cos(Math.toRadians(centerLat))

            fun pt(a: JSONArray): Pt = Pt(
                ((a.getDouble(1) - centerLon) * mLon).toFloat(),
                ((a.getDouble(0) - centerLat) * M_PER_DEG_LAT).toFloat(),
            )

            fun line(a: JSONArray): List<Pt> =
                (0 until a.length()).map { pt(a.getJSONArray(it)) }

            val roads = ArrayList<MapRoad>()
            root.optJSONArray("roads")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val p = o.optJSONArray("p") ?: continue
                    if (p.length() < 2) continue
                    roads.add(
                        MapRoad(
                            widthM = o.optDouble("w", 6.0).toFloat(),
                            layer = o.optInt("l", 4),
                            pts = line(p),
                        )
                    )
                }
            }

            fun polys(key: String, minPts: Int = 3): List<List<Pt>> {
                val out = ArrayList<List<Pt>>()
                root.optJSONArray(key)?.let { arr ->
                    for (i in 0 until arr.length()) {
                        val p = arr.optJSONArray(i) ?: continue
                        if (p.length() >= minPts) out.add(line(p))
                    }
                }
                return out
            }

            return RealMap(
                centerLat = centerLat,
                centerLon = centerLon,
                radiusM = root.optDouble("radiusM", 12000.0).toFloat(),
                attribution = root.optString("attribution", "© OpenStreetMap contributors"),
                roads = roads,
                water = polys("water"),
                green = polys("green"),
                waterways = polys("waterways", minPts = 2),
            )
        }
    }
}

enum class MapStatus { IDLE, LOADING, FETCHING, READY, ERROR }

/**
 * 地图数据的取用。
 *
 *   先看本地有没有覆盖当前位置的缓存包 → 有就直接读（完全离线）
 *   没有 → 从公开的 Overpass 抓一份，存进 filesDir，以后再也不抓
 *
 * ⚠️ 地图数据**不能打进 APK**：打包进去的只可能是某一个地方，
 *    别人装了就是错的。必须每个用户按自己的位置抓。
 */
object MapStore {

    /** 一次抓多大范围。5 km 半径兼顾加载速度与户外任务覆盖范围（失败时会自动降级到 2.5 km）。 */
    const val FETCH_RADIUS_M = 5_000

    /** 缓存能复用多大范围（占半径的比例） */
    private const val REUSE_FACTOR = 0.5f

    private val _map = MutableStateFlow<RealMap?>(null)
    val map: StateFlow<RealMap?> = _map.asStateFlow()

    private val _status = MutableStateFlow(MapStatus.IDLE)
    val status: StateFlow<MapStatus> = _status.asStateFlow()

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()

    @Volatile
    private var app: Context? = null
    @Volatile
    private var busy = false
    private var loadedKey: String? = null
    private val cacheGeneration = AtomicInteger(0)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun init(ctx: Context) {
        app = ctx.applicationContext
        cacheDir()?.mkdirs()
    }

    private fun cacheDir(): File? = app?.let { File(it.filesDir, "map") }

    /**
     * 缓存文件名自带中心和半径，找覆盖时不用解析 JSON 内容，
     * 只读文件名就够了 —— 否则每次定位都要把几个 MB 的 JSON 解一遍。
     * 强制使用 [Locale.US]，避免欧洲小数点语言生成 `,` 导致解析失效。
     */
    internal fun keyOf(lat: Double, lon: Double, r: Int): String =
        "%.4f_%.4f_r%d.json".format(Locale.US, lat, lon, r).replace('-', 'm')

    internal fun parseKey(name: String): Triple<Double, Double, Int>? {
        val body = name.removeSuffix(".json")
        val seg = body.split("_")
        if (seg.size < 3) return null
        val clat = seg[0].replace('m', '-').toDoubleOrNull() ?: return null
        val clon = seg[1].replace('m', '-').toDoubleOrNull() ?: return null
        val r = seg[2].removePrefix("r").toIntOrNull() ?: return null
        if (!clat.isFinite() || !clon.isFinite() || r <= 0) return null
        return Triple(clat, clon, r)
    }

    private fun findCovering(lat: Double, lon: Double): File? {
        val dir = cacheDir() ?: return null
        val files = dir.listFiles { f -> f.isFile && f.name.endsWith(".json") } ?: return null
        for (f in files) {
            val (clat, clon, r) = parseKey(f.name) ?: continue
            if (haversine(lat, lon, clat, clon) < r * REUSE_FACTOR) return f
        }
        return null
    }

    fun ensureFor(ctx: Context, lat: Double, lon: Double) {
        init(ctx)
        if (!MapFetcher.isValidCoord(lat, lon)) {
            _status.value = MapStatus.ERROR
            _error.value = "无效定位坐标"
            return
        }
        if (busy) return
        val current = _map.value
        if (_status.value == MapStatus.READY && current != null &&
            haversine(lat, lon, current.centerLat, current.centerLon) <
            current.radiusM * REUSE_FACTOR
        ) return

        busy = true
        val gen = cacheGeneration.get()
        scope.launch {
            try {
                _status.value = MapStatus.LOADING
                val cached = findCovering(lat, lon)
                if (cached != null) {
                    val parsed = runCatching { RealMap.parse(cached.readText()) }.getOrNull()
                    if (parsed != null && (parsed.roads.isNotEmpty() || parsed.water.isNotEmpty() ||
                            parsed.waterways.isNotEmpty() || parsed.green.isNotEmpty())
                    ) {
                        if (cacheGeneration.get() != gen) return@launch
                        _map.value = parsed
                        loadedKey = cached.name
                        _status.value = MapStatus.READY
                        _error.value = null
                        return@launch
                    } else {
                        // 损坏或空白的旧缓存直接删掉，回退重新抓取，避免永久卡在空白/报错状态
                        runCatching { cached.delete() }
                    }
                }

                _status.value = MapStatus.FETCHING
                _error.value = null
                val packed = MapFetcher.fetch(lat, lon, FETCH_RADIUS_M) { msg ->
                    runCatching { android.util.Log.i("BambiMap", msg) }
                } ?: throw IllegalStateException("地图服务连不上，稍后再试")
                val parsed = RealMap.parse(packed)
                if (cacheGeneration.get() != gen) return@launch
                val dir = cacheDir() ?: return@launch
                dir.mkdirs()
                val name = keyOf(lat, lon, FETCH_RADIUS_M)
                val target = File(dir, name)
                val tmp = File(dir, "$name.tmp")
                tmp.writeText(packed)
                if (!tmp.renameTo(target)) {
                    target.writeText(packed)
                    runCatching { tmp.delete() }
                }
                loadedKey = name
                _map.value = parsed
                _status.value = MapStatus.READY
            } catch (e: Exception) {
                if (cacheGeneration.get() == gen) {
                    _status.value = MapStatus.ERROR
                    _error.value = e.message ?: e.javaClass.simpleName
                }
            } finally {
                busy = false
            }
        }
    }

    fun clearCache() {
        cacheGeneration.incrementAndGet()
        cacheDir()?.listFiles()?.forEach { runCatching { it.delete() } }
        _map.value = null
        loadedKey = null
        _status.value = MapStatus.IDLE
        _error.value = null
    }

    fun cachedBytes(): Long =
        cacheDir()?.listFiles()?.filter { it.isFile }?.sumOf { it.length() } ?: 0L

    private fun haversine(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val r = 6_371_000.0
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val a = Math.sin(dLat / 2) * Math.sin(dLat / 2) +
            cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) *
            Math.sin(dLon / 2) * Math.sin(dLon / 2)
        return r * 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a))
    }
}
