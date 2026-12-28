package com.local.bambi.map

import android.content.Context
import android.net.Uri
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import android.util.Log

data class OfflinePackData(
    val name: String,
    val places: List<PoiPlace>,
    val loadedAtMs: Long,
    val totalCount: Int = places.size,
) {
    val count: Int get() = places.size
}

/**
 * Offline public POI loader. A downloaded province pack stays on disk; this object
 * builds/uses SQLite+RTree and puts only the nearby 25km slice (max 1500 places)
 * into memory for map/task. No giant JSONObject tree is created.
 */
object OfflinePackStore {
    private const val NEARBY_RADIUS_M = 25_000.0
    private const val NEARBY_LIMIT = 1500
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _data = MutableStateFlow<OfflinePackData?>(null)
    val data: StateFlow<OfflinePackData?> = _data.asStateFlow()
    private val _status = MutableStateFlow<String?>(null)
    val status: StateFlow<String?> = _status.asStateFlow()
    private val _progress = MutableStateFlow<Float?>(null)
    val progress: StateFlow<Float?> = _progress.asStateFlow()
    private val _canCancel = MutableStateFlow(false)
    val canCancel: StateFlow<Boolean> = _canCancel.asStateFlow()
    private val _failed = MutableStateFlow(false)
    val failed: StateFlow<Boolean> = _failed.asStateFlow()
    private val _importError = MutableStateFlow<String?>(null)
    val importError: StateFlow<String?> = _importError.asStateFlow()
    private val _baseMap = MutableStateFlow<RealMap?>(null)
    val baseMap: StateFlow<RealMap?> = _baseMap.asStateFlow()
    private val _baseFile = MutableStateFlow<File?>(null)
    val baseFile: StateFlow<File?> = _baseFile.asStateFlow()
    private val _offlinePlaceLabels = MutableStateFlow<List<PlaceLabel>>(emptyList())
    val offlinePlaceLabels: StateFlow<List<PlaceLabel>> = _offlinePlaceLabels.asStateFlow()
    private var loading = false
    private var currentPack: File? = null
    private var queryJob: Job? = null
    private var downloadJob: Job? = null
    private var loadGeneration = 0L

    fun load(ctx: Context, lat: Double? = null, lon: Double? = null) {
        if (_data.value != null || loading) return
        if (lat == null || lon == null) return
        loading = true
        val app = ctx.applicationContext
        val generation = ++loadGeneration
        // A manually imported pack is the user's current selection and must survive process restarts.
        val imported = File(app.filesDir, "map/offline_packs").listFiles { f ->
            f.isFile && f.name.startsWith("imported_") && f.name.endsWith(".json")
        }?.maxByOrNull { it.lastModified() }
        if (imported != null) {
            downloadJob = scope.launch {
                try {
                    _status.value = "indexing"
                    val nearby = OfflinePackDb.queryNearby(app, imported, lat, lon, NEARBY_RADIUS_M, NEARBY_LIMIT)
                    val total = OfflinePackDb.totalCount(app, imported)
                    if (generation != loadGeneration) return@launch
                    currentPack = imported
                    _data.value = OfflinePackData(imported.nameWithoutExtension, nearby, System.currentTimeMillis(), total)
                    _baseMap.value = null; _baseFile.value = imported; _offlinePlaceLabels.value = OfflinePackDb.readPlaceLabels(imported)
                    _status.value = null
                } catch (_: CancellationException) {
                    if (generation == loadGeneration) _status.value = "cancelled"
                } catch (_: Throwable) {
                    if (generation == loadGeneration) _status.value = "failed"
                } finally {
                    if (generation == loadGeneration) { loading = false; _canCancel.value = false }
                }
            }
            return
        }
        downloadJob = scope.launch {
            try {
                _failed.value = false
                _progress.value = null
                _canCancel.value = true
                _status.value = "loading"
                val pack = StaticPackProvider.fetchIfConfigured(app, lat, lon) { p -> _progress.value = p }
                if (pack == null) {
                    // 没拿到包（未同意联网 / 下载失败 / 无清单）时必须退出 loading 状态，不能永远停在"加载中"。
                    _status.value = null
                    _progress.value = null
                    _failed.value = MapStore.hasNetworkConsent(app)
                    return@launch
                }
                if (generation != loadGeneration) return@launch
                currentPack = pack
                _status.value = "indexing"
                val nearby = OfflinePackDb.queryNearby(app, pack, lat, lon, NEARBY_RADIUS_M, NEARBY_LIMIT)
                val total = OfflinePackDb.totalCount(app, pack)
                _data.value = OfflinePackData(pack.nameWithoutExtension, nearby, System.currentTimeMillis(), total)
                _baseMap.value = null
                _baseFile.value = pack
                _offlinePlaceLabels.value = OfflinePackDb.readPlaceLabels(pack)
                _status.value = null
                _progress.value = null
            } catch (_: CancellationException) {
                if (generation == loadGeneration) { _status.value = "cancelled"; _progress.value = null }
            } catch (_: Throwable) {
                _status.value = "failed"
                _failed.value = true
                _progress.value = null
            } finally {
                if (generation == loadGeneration) { _canCancel.value = false; loading = false }
            }
        }
    }

    /** Import a user-selected offline pack JSON (no network/token required). */
    fun importPack(ctx: Context, uri: Uri, lat: Double?, lon: Double?) {
        if (lat == null || lon == null || loading) return
        loading = true
        val app = ctx.applicationContext
        scope.launch {
            val dir = File(app.filesDir, "map/offline_packs").apply { mkdirs() }
            val dest = File(dir, "imported_${System.currentTimeMillis()}.json")
            try {
                _status.value = "importing"
                _importError.value = null
                // Replacing an imported pack: drop the previous in-memory state immediately.
                _data.value = null
                _baseMap.value = null
                // 导入完成前不要发布半成品：baseFile / 标签等成功后再设置。
                _offlinePlaceLabels.value = emptyList()
                currentPack = null
                val ins = app.contentResolver.openInputStream(uri) ?: error("无法读取文件")
                var total = 0L
                ins.use { input ->
                    dest.outputStream().use { out ->
                        val buf = ByteArray(32 * 1024)
                        while (true) {
                            val n = input.read(buf); if (n < 0) break
                            total += n
                            if (total > StaticPackProvider.MAX_PACK_BYTES) error("离线包超过 600MB")
                            out.write(buf, 0, n)
                        }
                    }
                }
                if (total < 2L) error("文件为空")
                _status.value = "indexing"
                val nearby = OfflinePackDb.queryNearby(app, dest, lat, lon, NEARBY_RADIUS_M, NEARBY_LIMIT)
                val totalCount = OfflinePackDb.totalCount(app, dest)
                if (totalCount <= 0) error("empty offline pack")
                currentPack = dest
                _data.value = OfflinePackData("imported", nearby, System.currentTimeMillis(), totalCount)
                _baseMap.value = null
                _baseFile.value = dest
                _offlinePlaceLabels.value = emptyList()
                _status.value = "imported_ok"
                // 只清理旧的「手动导入」包；自动下载的省份包及其索引全部保留（出差回来可直接复用，不重新下）。
                dir.listFiles()?.forEach { f ->
                    val isOldImported = f.name.startsWith("imported_") &&
                        f.name != dest.name && f.name != dest.name + ".sqlite"
                    if (isOldImported) f.deleteRecursively()
                }
            } catch (t: Throwable) {
                Log.e("OfflinePackStore", "importPack failed", t)
                _importError.value = t.message ?: t.javaClass.simpleName
                dest.delete()
                _status.value = "import_failed"
            } finally {
                loading = false
            }
        }
    }

    /** Re-query only the current map viewport/nearby slice from the already opened local pack. */
    fun queryAround(ctx: Context, lat: Double, lon: Double, radiusM: Double) {
        val pack = currentPack ?: return
        if (loading) return
        queryJob?.cancel()
        val app = ctx.applicationContext
        queryJob = scope.launch {
            try {
                val nearby = OfflinePackDb.queryNearby(app, pack, lat, lon, radiusM.coerceIn(1200.0, 25_000.0), NEARBY_LIMIT)
                _data.value = OfflinePackData(pack.nameWithoutExtension, nearby, System.currentTimeMillis(), _data.value?.totalCount ?: nearby.size)
            } catch (_: Throwable) { /* keep previous slice if a transient read fails */ }
        }
    }

    fun cancelLoad() {
        loadGeneration++
        downloadJob?.cancel()
        downloadJob = null
        _canCancel.value = false
        _progress.value = null
        _status.value = "cancelled"
        loading = false
    }

    /** 已缓存离线包数量与占用（JSON + SQLite 索引），供离线面板显示；所有省份包都会保留。 */
    fun cachedPackSummary(ctx: Context): Pair<Int, Long> {
        val dir = File(ctx.applicationContext.filesDir, "map/offline_packs")
        val packs = dir.listFiles { f -> f.isFile && f.name.endsWith(".json") && f.name != "manifest.json" }
            ?: return 0 to 0L
        var bytes = 0L
        for (p in packs) {
            bytes += p.length()
            val idx = File(dir, p.name + ".sqlite")
            if (idx.isFile) bytes += idx.length()
        }
        return packs.size to bytes
    }

    /** Remove the current offline pack so the next load fetches fresh data. */
    fun clearOfflinePack(ctx: Context) {
        loadGeneration++
        downloadJob?.cancel()
        downloadJob = null
        loading = false
        currentPack = null
        _data.value = null
        _baseMap.value = null
        _baseFile.value = null
        _offlinePlaceLabels.value = emptyList()
        _status.value = null
        _progress.value = null
        _failed.value = false
        _canCancel.value = false
        val dir = File(ctx.applicationContext.filesDir, "map/offline_packs")
        dir.listFiles()?.forEach { f ->
            if (f.name != "manifest.json" && f.name != "manifest.json.tmp") f.deleteRecursively()
        }
    }

    fun retry(ctx: Context, lat: Double?, lon: Double?) {
        if (lat == null || lon == null) return
        downloadJob?.cancel()
        downloadJob = null
        loading = false
        _data.value = null
        _failed.value = false
        _status.value = null
        _progress.value = null
        load(ctx, lat, lon)
    }
}
