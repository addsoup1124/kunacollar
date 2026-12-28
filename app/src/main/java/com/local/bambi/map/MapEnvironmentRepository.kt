package com.local.bambi.map

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.util.Locale

data class StoredEnvironmentLayer(
    val layer: EnvironmentLayer,
    val parsed: ParsedEnvironment,
    val fetchedAtMs: Long,
)

/** 附近环境层数据（建筑/POI/住宅/入口），独立于 12 km legacy 底图。 */
data class EnvironmentData(
    val buildings: List<BuildingPlace> = emptyList(),
    val pois: List<PoiPlace> = emptyList(),
    val residential: List<ResidentialArea> = emptyList(),
    val entrances: List<EntrancePlace> = emptyList(),
    val fetchedAtMs: Long = 0L,
    val loadedLayers: Set<EnvironmentLayer> = emptySet(),
    val errors: String? = null,
    val landuse: List<LanduseArea> = emptyList(),
    val placeLabels: List<PlaceLabel> = emptyList(),
)

/**
 * 地图 v2 附近环境层缓存：files/map/v2/environment/<layer>/<lat>_<lon>_r<radius>_q<queryVersion>.json。
 * 只存已移除贡献者字段的响应 JSON，并保留 schemaVersion/queryVersion/层/fetchedAt 信封；
 * 旧 files/map 目录下的 JSON（7.3.3 底图）仍由 MapStore 旧读取逻辑使用，不在此处改写。
 */
object MapEnvironmentCache {
    const val SCHEMA_VERSION = MapEnvironmentCacheCodec.SCHEMA_VERSION

    private fun root(ctx: Context): File = File(ctx.applicationContext.filesDir, "map/v2/environment")
    private fun layerDir(ctx: Context, layer: EnvironmentLayer) = File(root(ctx), layer.id)

    fun fileFor(ctx: Context, layer: EnvironmentLayer, lat: Double, lon: Double, radiusM: Int): File =
        File(layerDir(ctx, layer), "${MapKeys.key(lat, lon, radiusM)}.json")

    fun write(
        ctx: Context, layer: EnvironmentLayer, lat: Double, lon: Double, radiusM: Int,
        sanitizedJson: String, fetchedAtMs: Long,
    ): Boolean = runCatching {
        val dir = layerDir(ctx, layer).apply { mkdirs() }
        val docText = MapEnvironmentCacheCodec.encode(layer, lat, lon, radiusM, fetchedAtMs, sanitizedJson)
        val dest = fileFor(ctx, layer, lat, lon, radiusM)
        val tmp = File(dir, "${dest.name}.tmp")
        tmp.writeText(docText)
        // 校验可解析后才替换；写失败保留旧缓存。
        if (MapEnvironmentCacheCodec.decode(layer, tmp.readText()) == null) {
            tmp.delete(); return false
        }
        if (dest.exists()) dest.delete()
        val saved = tmp.renameTo(dest)
        if (saved) prune(ctx, layer)
        saved
    }.getOrDefault(false)

    /** 缓存卫生：每个层最多保留 32 份、超过 14 天的自动清理，避免长期使用堆积大量旧位置缓存。 */
    private const val MAX_CACHE_AGE_MS = 14L * 24 * 3600 * 1000
    private const val MAX_FILES_PER_LAYER = 32

    fun prune(ctx: Context, layer: EnvironmentLayer) {
        runCatching {
            val dir = layerDir(ctx, layer)
            val now = System.currentTimeMillis()
            val files = dir.listFiles { f -> f.isFile && f.name.endsWith(".json") }
                ?.sortedByDescending { it.lastModified() } ?: return
            files.forEachIndexed { idx, f ->
                if (idx >= MAX_FILES_PER_LAYER || now - f.lastModified() > MAX_CACHE_AGE_MS) f.delete()
            }
        }
    }

    fun read(ctx: Context, layer: EnvironmentLayer, lat: Double, lon: Double, radiusM: Int): StoredEnvironmentLayer? =
        runCatching {
            val file = fileFor(ctx, layer, lat, lon, radiusM)
            if (!file.isFile) return null
            val decoded = MapEnvironmentCacheCodec.decode(layer, file.readText()) ?: return null
            StoredEnvironmentLayer(layer, MapEnvironmentParser.parse(decoded.responseJson, decoded.fetchedAtMs), decoded.fetchedAtMs)
        }.getOrNull()

    fun clear(ctx: Context) {
        runCatching { root(ctx).deleteRecursively() }
    }
}

private object MapKeys {
    fun key(lat: Double, lon: Double, radiusM: Int): String =
        String.format(Locale.US, "%.4f_%.4f_r%d", lat, lon, radiusM).replace('-', 'm')
}

/**
 * 附近环境层仓库：本地缓存优先；无缓存且未同意联网时不请求；
 * 各层独立失败，保留已成功层与旧缓存，不做无限重试。
 */
object MapEnvironmentStore {
    const val FETCH_RADIUS_M = 2_000
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _data = MutableStateFlow<EnvironmentData?>(null)
    val data: StateFlow<EnvironmentData?> = _data.asStateFlow()
    private val _loading = MutableStateFlow(false)
    val loading: StateFlow<Boolean> = _loading.asStateFlow()
    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()
    private var busy = false
    private var lastLat: Double? = null
    private var lastLon: Double? = null
    private var lastRadius = 0
    private var pending: Triple<Double, Double, Int>? = null

    fun ensureFor(ctx: Context, lat: Double, lon: Double, radiusM: Int = FETCH_RADIUS_M) {
        val app = ctx.applicationContext
        val oldLat = lastLat; val oldLon = lastLon
        if (busy) {
            // 上一轮还在跑：记住最新请求，结束后自动补跑，不再静默丢弃。
            pending = Triple(lat, lon, radiusM)
            return
        }
        if (_data.value != null && oldLat != null && oldLon != null &&
            lastRadius == radiusM &&
            SpatialMath.distanceM(GeoPoint(oldLat, oldLon), GeoPoint(lat, lon)) < radiusM * 0.3
        ) return
        busy = true
        scope.launch {
            _loading.value = true
            var errors: String? = null
            try {
                val buildings = ArrayList<BuildingPlace>()
                val pois = ArrayList<PoiPlace>()
                val residential = ArrayList<ResidentialArea>()
                val entrances = ArrayList<EntrancePlace>()
                val landuses = ArrayList<LanduseArea>()
                val placeLabels = ArrayList<PlaceLabel>()
                val loaded = HashSet<EnvironmentLayer>()
                var newest = 0L
                for (layer in EnvironmentLayer.values()) {
                // 与 MapKeys 的 4 位文件名量化一致；否则 GPS 末位抖动永远无法命中同一份环境层缓存。
                val qLat = String.format(Locale.US, "%.4f", lat).toDouble()
                val qLon = String.format(Locale.US, "%.4f", lon).toDouble()
                val cached = MapEnvironmentCache.read(app, layer, qLat, qLon, radiusM)
                    if (cached != null) {
                        buildings += cached.parsed.buildings; pois += cached.parsed.pois
                        residential += cached.parsed.residential; entrances += cached.parsed.entrances
                        landuses += cached.parsed.landuse
                        placeLabels += cached.parsed.placeLabels
                        loaded += layer; newest = maxOf(newest, cached.fetchedAtMs)
                        continue
                    }
                    if (!MapStore.hasNetworkConsent(app)) { errors = "未同意联网，仅显示已有缓存"; continue }
                    val result = MapEnvironmentFetcher.fetch(layer, qLat, qLon, radiusM)
                    if (result.isSuccess) {
                        val r = result.getOrThrow()
                        if (MapEnvironmentCache.write(app, layer, qLat, qLon, radiusM, r.sanitizedJson, System.currentTimeMillis())) {
                            buildings += r.parsed.buildings; pois += r.parsed.pois
                            residential += r.parsed.residential; entrances += r.parsed.entrances
                            landuses += r.parsed.landuse
                            placeLabels += r.parsed.placeLabels
                            loaded += layer
                            newest = maxOf(newest, System.currentTimeMillis())
                        } else { errors = "环境层缓存写入失败" }
                    } else {
                        errors = result.exceptionOrNull()?.message ?: "环境数据获取失败"
                    }
                }
                _data.value = EnvironmentData(buildings, pois.distinctBy { it.ref }, residential, entrances, newest, loaded, errors, landuses.distinctBy { it.ref }, placeLabels.distinctBy { it.ref })
                _error.value = errors
                if (loaded.isNotEmpty()) {
                    lastLat = String.format(Locale.US, "%.4f", lat).toDouble()
                    lastLon = String.format(Locale.US, "%.4f", lon).toDouble()
                    lastRadius = radiusM
                }
            } catch (t: Throwable) {
                _error.value = t.message ?: "环境数据加载失败"
            } finally {
                _loading.value = false
                busy = false
                val p = pending
                pending = null
                if (p != null) ensureFor(app, p.first, p.second, p.third)
            }
        }
    }

    fun reset() { _data.value = null; _error.value = null; lastLat = null; lastLon = null; lastRadius = 0; pending = null }
}
