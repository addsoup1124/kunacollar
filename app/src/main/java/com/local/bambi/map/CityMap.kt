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

data class MapRoad(
    val widthM: Float,
    val layer: Int,
    val pts: List<Pt>,
    val name: String? = null,
    val ref: String? = null,
    val bridge: Boolean = false,
    val tunnel: Boolean = false,
    val surface: String? = null,
)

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
                            name = o.optString("n").takeIf { it.isNotBlank() },
                            ref = o.optString("r").takeIf { it.isNotBlank() },
                            bridge = o.optBoolean("b", false),
                            tunnel = o.optBoolean("t", false),
                            surface = o.optString("s").takeIf { it.isNotBlank() },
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
    private const val REUSE_FACTOR = 0.8f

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
    private var lastRequestLat: Double? = null
    private var lastRequestLon: Double? = null
    private val tiles = LinkedHashMap<String, RealMap>()
    private val tileLock = Any()
    private var requestGeneration = 0L
    private var pendingLat: Double? = null
    private var pendingLon: Double? = null
    private var pendingRadius: Int? = null
    private var offlineBase: RealMap? = null
    private var offlineBaseFile: File? = null

    fun registerOfflineBase(map: RealMap?) { offlineBase = map }
    fun registerOfflineBaseFile(file: File?) { offlineBaseFile = file }

    /** Slice the huge offline base pack to the current viewport before drawing. */
    private fun sliceOfflineBase(lat: Double, lon: Double, radiusM: Int): RealMap? {
        val file = offlineBaseFile ?: return null
        val sliced = OfflinePackDb.readBaseSlice(file, lat, lon, radiusM) ?: return null
        return sliced.takeIf { it.roads.isNotEmpty() }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun init(ctx: Context) {
        app = ctx.applicationContext
        cacheDir().mkdirs()
    }

    private fun cacheDir() = File(app!!.filesDir, "map")

    private fun privacyPrefs(ctx: Context) =
        ctx.applicationContext.getSharedPreferences("bambi_map_privacy", Context.MODE_PRIVATE)

    fun hasNetworkConsent(ctx: Context): Boolean =
        privacyPrefs(ctx).getBoolean("network_consent_v1", false)

    /**
     * 缓存文件名自带中心和半径，找覆盖时不用解析 JSON 内容，
     * 只读文件名就够了 —— 否则每次定位都要把几个 MB 的 JSON 解一遍。
     */
    private fun keyOf(lat: Double, lon: Double, r: Int) =
        "%.4f_%.4f_r%d.json".format(lat, lon, r).replace('-', 'm')

    private fun findCovering(lat: Double, lon: Double): File? {
        val files = cacheDir().listFiles { f -> f.isFile && f.name.endsWith(".json") } ?: return null
        val candidates = ArrayList<Pair<File, Float>>()
        for (f in files) {
            val body = f.name.removeSuffix(".json")
            val seg = body.split("_")
            if (seg.size < 3) continue
            val clat = seg[0].replace('m', '-').toDoubleOrNull() ?: continue
            val clon = seg[1].replace('m', '-').toDoubleOrNull() ?: continue
            val r = seg[2].removePrefix("r").toIntOrNull() ?: continue
            if (haversine(lat, lon, clat, clon) < r * REUSE_FACTOR) candidates += f to r.toFloat()
        }
        // Prefer the largest cached area so panning around within it never triggers a refetch.
        return candidates.maxByOrNull { it.second }?.first
    }

    private data class CachedMeta(val file: File, val lat: Double, val lon: Double, val radius: Int)

    private fun scanCached(): List<CachedMeta> {
        val files = cacheDir().listFiles { f -> f.isFile && f.name.endsWith(".json") } ?: return emptyList()
        val out = ArrayList<CachedMeta>()
        for (f in files) {
            val seg = f.name.removeSuffix(".json").split("_")
            if (seg.size < 3) continue
            val clat = seg[0].replace('m', '-').toDoubleOrNull() ?: continue
            val clon = seg[1].replace('m', '-').toDoubleOrNull() ?: continue
            val r = seg[2].removePrefix("r").toIntOrNull() ?: continue
            out += CachedMeta(f, clat, clon, r)
        }
        return out
    }

    private fun tileCovered(tile: RealMap, lat: Double, lon: Double): Boolean =
        haversine(lat, lon, tile.centerLat, tile.centerLon) < tile.radiusM * REUSE_FACTOR

    private fun loadTile(meta: CachedMeta): RealMap? {
        tiles[meta.file.name]?.let { return it }
        val parsed = runCatching { RealMap.parse(meta.file.readText()) }.getOrNull()
        if (parsed == null || parsed.roads.isEmpty()) {
            meta.file.delete()
            return null
        }
        tiles[meta.file.name] = parsed
        return parsed
    }

    /** Merge all cached tiles near the requested viewport into one RealMap centered at (lat, lon). */
    private fun mergeCachedTiles(lat: Double, lon: Double, radiusM: Int): RealMap? =
        synchronized(tileLock) { mergeCachedTilesLocked(lat, lon, radiusM) }

    private fun mergeCachedTilesLocked(lat: Double, lon: Double, radiusM: Int): RealMap? {
        val mLon = RealMap.M_PER_DEG_LAT * cos(Math.toRadians(lat))
        val roads = ArrayList<MapRoad>()
        val water = ArrayList<List<Pt>>()
        val green = ArrayList<List<Pt>>()
        var covering = 0
        val metas = scanCached()
        // Keep in-memory tiles for files that still exist; parse newly seen caches once.
        val names = metas.map { it.file.name }.toHashSet()
        tiles.keys.retainAll(names)
        val selected = ArrayList<CachedMeta>()
        val roadKeys = HashSet<String>()
        val polyKeys = HashSet<String>()
        val cullRadius = (radiusM + 2500).toFloat()
        fun nearViewport(pts: List<Pt>): Boolean {
            var minX = Float.MAX_VALUE; var maxX = -Float.MAX_VALUE
            var minY = Float.MAX_VALUE; var maxY = -Float.MAX_VALUE
            for (p in pts) { if (p.x < minX) minX = p.x; if (p.x > maxX) maxX = p.x; if (p.y < minY) minY = p.y; if (p.y > maxY) maxY = p.y }
            return maxX >= -cullRadius && minX <= cullRadius && maxY >= -cullRadius && minY <= cullRadius
        }
        val nearby = metas.filter { haversine(lat, lon, it.lat, it.lon) <= it.radius + radiusM + 4000 }
            .sortedByDescending { it.radius }
        for (meta in nearby) {
            // A smaller tile fully inside an already selected larger tile only duplicates geometry.
            if (selected.any { haversine(meta.lat, meta.lon, it.lat, it.lon) < it.radius * 0.9 }) continue
            val tile = loadTile(meta) ?: continue
            selected += meta
            if (tileCovered(tile, lat, lon)) covering++
            val dx = ((tile.centerLon - lon) * mLon).toFloat()
            val dy = ((tile.centerLat - lat) * RealMap.M_PER_DEG_LAT).toFloat()
            val tileM = RealMap.M_PER_DEG_LAT * cos(Math.toRadians(tile.centerLat))
            // tile 坐标的经度方向比例是 tileM；本地坐标是 mLon，换算要乘 mLon / tileM。
            val xScale = (mLon / tileM).toFloat()
            fun shift(p: Pt) = Pt(dx + p.x * xScale, p.y + dy)
            for (r in tile.roads) {
                val pts = r.pts.map(::shift)
                if (pts.size < 2) continue
                if (!nearViewport(pts)) continue
                val a = pts.first(); val b = pts.last()
                val key = "${r.name}|${r.widthM}|${r.layer}|${pts.size}|${a.x.toInt()},${a.y.toInt()}|${b.x.toInt()},${b.y.toInt()}"
                if (roadKeys.add(key)) roads += r.copy(pts = pts)
            }
            fun addPolys(src: List<List<Pt>>, dst: ArrayList<List<Pt>>) {
                for (poly in src) {
                    if (poly.size < 3) continue
                    val pts = poly.map(::shift)
                    if (!nearViewport(pts)) continue
                    val a = pts.first(); val b = pts.last()
                    val key = "${pts.size}|${a.x.toInt()},${a.y.toInt()}|${b.x.toInt()},${b.y.toInt()}"
                    if (polyKeys.add(key)) dst += pts
                }
            }
            addPolys(tile.water, water)
            addPolys(tile.green, green)
        }
        if (covering == 0) return null
        fun distKey(r: MapRoad): Float = r.pts.firstOrNull()?.let { it.x * it.x + it.y * it.y } ?: Float.MAX_VALUE
        val limitedRoads = if (roads.size > 2500) roads.sortedBy(::distKey).take(2500) else roads
        return RealMap(
            centerLat = lat, centerLon = lon,
            radiusM = radiusM.coerceAtLeast(4000).toFloat(),
            attribution = "© OpenStreetMap contributors (ODbL)",
            roads = limitedRoads, water = water.take(800), green = green.take(800),
        )
    }

    fun ensureFor(ctx: Context, lat: Double, lon: Double, radiusM: Int = FETCH_RADIUS_M) {
        init(ctx)
        lastRequestLat = lat; lastRequestLon = lon
        if (_pendingConsent.value != null) return
        if (consentDeclined) return
        // Cheap main-thread check only: a ready merged map already covers this point.
        if (_status.value == MapStatus.READY && _map.value?.let { tileCovered(it, lat, lon) } == true) return
        if (busy) {
            // Remember only the newest viewport while the current request is in flight.
            pendingLat = lat; pendingLon = lon; pendingRadius = radiusM
            return
        }

        busy = true
        pendingLat = null; pendingLon = null; pendingRadius = null
        val generation = ++requestGeneration
        // All disk parsing, tile merging and network work stays off the UI thread.
        scope.launch {
            try {
                _status.value = MapStatus.LOADING
                val merged = runCatching { mergeCachedTiles(lat, lon, radiusM) }.onFailure {
                    android.util.Log.e("MapStore", "merge cached tiles failed", it)
                }.getOrNull()
                if (generation != requestGeneration) return@launch
                if (merged != null) {
                    _map.value = merged
                    _status.value = MapStatus.READY
                    _error.value = null
                    android.util.Log.i("MapStore", "merged cache tiles=${tiles.size} roads=${merged.roads.size} for $lat,$lon")
                    return@launch
                }
                if (!hasNetworkConsent(ctx)) {
                    val base = sliceOfflineBase(lat, lon, radiusM)
                    if (base != null) {
                        _map.value = base; _status.value = MapStatus.READY; _error.value = null
                        android.util.Log.i("MapStore", "using offline base map (no consent)")
                        return@launch
                    }
                    _pendingConsent.value = NetworkConsentRequest(lat, lon, radiusM)
                    _status.value = MapStatus.IDLE
                    _error.value = null
                    return@launch
                }
                _status.value = MapStatus.FETCHING
                _error.value = null
                val packed = MapFetcher.fetch(lat, lon, radiusM)
                    ?: throw IllegalStateException("地图服务连不上，稍后再试")
                val cacheFile = File(cacheDir(), keyOf(lat, lon, radiusM))
                cacheFile.writeText(packed)
                val parsed = RealMap.parse(packed)
                if (parsed.roads.isEmpty()) error("底图没有道路数据")
                synchronized(tileLock) { tiles[cacheFile.name] = parsed }
                val reqLat = lastRequestLat ?: lat
                val reqLon = lastRequestLon ?: lon
                val mergedNow = mergeCachedTiles(reqLat, reqLon, radiusM)
                if (mergedNow != null) {
                    _map.value = mergedNow
                    _status.value = MapStatus.READY
                    _error.value = null
                    android.util.Log.i("MapStore", "tile fetched $lat,$lon; merged tiles=${tiles.size} roads=${mergedNow.roads.size} for $reqLat,$reqLon")
                } else {
                    val old = _map.value
                    _status.value = if (old != null && tileCovered(old, reqLat, reqLon)) MapStatus.READY else MapStatus.IDLE
                    android.util.Log.i("MapStore", "tile cached $lat,$lon; current view still needs another tile")
                }
            } catch (e: Exception) {
                val base = sliceOfflineBase(lastRequestLat ?: lat, lastRequestLon ?: lon, radiusM)
                if (base != null) {
                    _map.value = base; _status.value = MapStatus.READY; _error.value = null
                    android.util.Log.i("MapStore", "using offline base map after online failure: ${e.message}")
                    return@launch
                }
                if (generation == requestGeneration) {
                    android.util.Log.e("MapStore", "base map load failed: ${e.message}", e)
                    _status.value = MapStatus.ERROR
                    _error.value = e.message ?: e.javaClass.simpleName
                } else {
                    android.util.Log.i("MapStore", "ignore stale request error: ${e.message}")
                }
            } finally {
                busy = false
                val pLat = pendingLat; val pLon = pendingLon; val pRadius = pendingRadius
                pendingLat = null; pendingLon = null; pendingRadius = null
                if (pLat != null && pLon != null && pRadius != null &&
                    _map.value?.let { tileCovered(it, pLat, pLon) } != true
                ) {
                    android.util.Log.i("MapStore", "serve pending viewport $pLat,$pLon")
                    ensureFor(ctx, pLat, pLon, pRadius)
                }
            }
        }
    }

    /** 用户明确同意联网后：记住选择并只用刚才展示的坐标/半径继续抓取。 */
    fun grantNetworkConsent(ctx: Context) {
        val pending = _pendingConsent.value ?: return
        consentDeclined = false
        privacyPrefs(ctx).edit().putBoolean("network_consent_v1", true).apply()
        _pendingConsent.value = null
        // 静态离线包下载与 Overpass 共用同一项联网授权：同意后补上这次因未授权而跳过的下载。
        OfflinePackStore.retry(ctx, pending.lat, pending.lon)
        ensureFor(ctx, pending.lat, pending.lon, pending.radiusM)
    }

    /** 用户取消/点外部关闭：清掉待发请求，不向任何镜像发送坐标；已有缓存仍可用。 */
    fun denyNetworkConsent(ctx: Context) {
        _pendingConsent.value = null
        consentDeclined = true
        _status.value = MapStatus.ERROR
        _error.value = ctx.getString(R.string.map_privacy_declined)
    }

    /** 用户点错误提示/重试时显式再次发起（会自动重新弹出确认框，不会静默联网）。 */
    fun requestNetworkAgain(ctx: Context, lat: Double, lon: Double, radiusM: Int = FETCH_RADIUS_M) {
        consentDeclined = false
        ensureFor(ctx, lat, lon, radiusM)
    }

    fun clearCache() {
        // 只清 files/map 根目录下的缓存文件；不能递归删掉 offline_packs/（离线省份包）与 v2/（环境层缓存）。
        cacheDir().listFiles()?.forEach { f -> if (f.isFile) runCatching { f.delete() } }
        MapEnvironmentStore.reset()
        _map.value = null
        loadedKey = null
        synchronized(tileLock) { tiles.clear() }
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
