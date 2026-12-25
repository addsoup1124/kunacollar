package com.local.bambi.map

import android.content.Context
import com.local.bambi.R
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

            fun polys(key: String): List<List<Pt>> {
                val out = ArrayList<List<Pt>>()
                root.optJSONArray(key)?.let { arr ->
                    for (i in 0 until arr.length()) {
                        val p = arr.optJSONArray(i) ?: continue
                        if (p.length() >= 3) out.add(line(p))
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

    /** 一次抓多大范围。12 km 半径约 800 KB / 十几秒，够日常活动。 */
    const val FETCH_RADIUS_M = 12_000

    /** 缓存能复用多大范围（占半径的比例） */
    private const val REUSE_FACTOR = 0.6f

    private val _map = MutableStateFlow<RealMap?>(null)
    val map: StateFlow<RealMap?> = _map.asStateFlow()

    private val _status = MutableStateFlow(MapStatus.IDLE)
    val status: StateFlow<MapStatus> = _status.asStateFlow()

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()

    /** 首次联网拉取地图前等待用户确认的请求（含实际坐标/半径）。 */
    data class NetworkConsentRequest(val lat: Double, val lon: Double, val radiusM: Int)

    private val _pendingConsent = MutableStateFlow<NetworkConsentRequest?>(null)
    val pendingConsent: StateFlow<NetworkConsentRequest?> = _pendingConsent.asStateFlow()

    private var app: Context? = null
    private var busy = false
    /** 用户刚在本轮明确点了「暂不联网」：自动定位更新不得再次弹窗/发请求，只有显式重试才重新询问。 */
    private var consentDeclined = false
    private var loadedKey: String? = null

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun init(ctx: Context) {
        app = ctx.applicationContext
        cacheDir().mkdirs()
    }

    private fun cacheDir() = File(app!!.filesDir, "map")

    private fun privacyPrefs(ctx: Context) =
        ctx.applicationContext.getSharedPreferences("bambi_map_privacy", Context.MODE_PRIVATE)

    private fun hasNetworkConsent(ctx: Context): Boolean =
        privacyPrefs(ctx).getBoolean("network_consent_v1", false)

    /**
     * 缓存文件名自带中心和半径，找覆盖时不用解析 JSON 内容，
     * 只读文件名就够了 —— 否则每次定位都要把几个 MB 的 JSON 解一遍。
     */
    private fun keyOf(lat: Double, lon: Double, r: Int) =
        "%.4f_%.4f_r%d.json".format(lat, lon, r).replace('-', 'm')

    private fun findCovering(lat: Double, lon: Double): File? {
        val files = cacheDir().listFiles { f -> f.isFile && f.name.endsWith(".json") } ?: return null
        for (f in files) {
            val body = f.name.removeSuffix(".json")
            val seg = body.split("_")
            if (seg.size < 3) continue
            val clat = seg[0].replace('m', '-').toDoubleOrNull() ?: continue
            val clon = seg[1].replace('m', '-').toDoubleOrNull() ?: continue
            val r = seg[2].removePrefix("r").toIntOrNull() ?: continue
            if (haversine(lat, lon, clat, clon) < r * REUSE_FACTOR) return f
        }
        return null
    }

    fun ensureFor(ctx: Context, lat: Double, lon: Double) {
        init(ctx)
        if (busy) return
        if (_pendingConsent.value != null) return
        if (consentDeclined) return
        if (_status.value == MapStatus.READY && _map.value != null &&
            haversine(lat, lon, _map.value!!.centerLat, _map.value!!.centerLon) <
            _map.value!!.radiusM * REUSE_FACTOR
        ) return

        busy = true
        scope.launch {
            try {
                _status.value = MapStatus.LOADING
                val cached = findCovering(lat, lon)
                if (cached != null) {
                    _map.value = RealMap.parse(cached.readText())
                    loadedKey = cached.name
                    _status.value = MapStatus.READY
                    _error.value = null
                    return@launch
                }

                // 没有本地缓存且从未同意过联网：只停在待确认状态，绝不先向任何镜像发请求。
                if (!hasNetworkConsent(ctx)) {
                    _pendingConsent.value = NetworkConsentRequest(lat, lon, FETCH_RADIUS_M)
                    _status.value = MapStatus.IDLE
                    _error.value = null
                    return@launch
                }

                _status.value = MapStatus.FETCHING
                _error.value = null
                val packed = MapFetcher.fetch(lat, lon, FETCH_RADIUS_M)
                    ?: throw IllegalStateException("地图服务连不上，稍后再试")
                File(cacheDir(), keyOf(lat, lon, FETCH_RADIUS_M)).writeText(packed)
                _map.value = RealMap.parse(packed)
                _status.value = MapStatus.READY
            } catch (e: Exception) {
                _status.value = MapStatus.ERROR
                _error.value = e.message ?: e.javaClass.simpleName
            } finally {
                busy = false
            }
        }
    }

    /** 用户明确同意联网后：记住选择并只用刚才展示的坐标/半径继续抓取。 */
    fun grantNetworkConsent(ctx: Context) {
        val pending = _pendingConsent.value ?: return
        consentDeclined = false
        privacyPrefs(ctx).edit().putBoolean("network_consent_v1", true).apply()
        _pendingConsent.value = null
        ensureFor(ctx, pending.lat, pending.lon)
    }

    /** 用户取消/点外部关闭：清掉待发请求，不向任何镜像发送坐标；已有缓存仍可用。 */
    fun denyNetworkConsent(ctx: Context) {
        _pendingConsent.value = null
        consentDeclined = true
        _status.value = MapStatus.ERROR
        _error.value = ctx.getString(R.string.map_privacy_declined)
    }

    /** 用户点错误提示/重试时显式再次发起（会自动重新弹出确认框，不会静默联网）。 */
    fun requestNetworkAgain(ctx: Context, lat: Double, lon: Double) {
        consentDeclined = false
        ensureFor(ctx, lat, lon)
    }

    fun clearCache() {
        cacheDir().listFiles()?.forEach { runCatching { it.delete() } }
        _map.value = null
        loadedKey = null
        _status.value = MapStatus.IDLE
    }

    fun cachedBytes(): Long =
        cacheDir().listFiles()?.filter { it.isFile }?.sumOf { it.length() } ?: 0L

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
