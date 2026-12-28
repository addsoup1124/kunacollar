package com.local.bambi.map

import android.content.Context
import com.local.bambi.BuildConfig
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import kotlinx.coroutines.ensureActive

/**
 * Serverless static distribution client: fetch a manifest (HTTPS), choose a pack entry,
 * download it, verify size/SHA-256, atomically save under files/map/offline_packs/ and
 * return its JSON. Returns null when no manifest URL is configured, network consent is
 * missing, or anything fails; callers fall back to the bundled offline pack.
 *
 * 本地缓存优先：
 * - 已缓存的 manifest（同一 manifest URL）选出的省份包若大小/SHA-256 校验通过，直接复用，不联网；
 * - 任何网络请求（manifest / pack）之前都要求 MapStore.hasNetworkConsent（与 Overpass 共用同一授权，
 *   授权说明里写明 GitHub 静态仓库下载）；
 * - 下载到临时文件并校验通过后才替换旧包；失败保留可用的旧包；
 * - 已下载的省份包及其 SQLite 索引会保留（切换地区不删旧包），回到旧省份可直接复用；
 *   需要释放空间时由用户在离线面板手动「清除全部离线包」。
 * Production URL is a build-time env (BAMBI_MAP_PACK_URL); debug loopback http is allowed only for tests.
 */
object StaticPackProvider {
    // v3 manifests embed simplified province polygons (~470KB); keep headroom.
    private const val MAX_MANIFEST = 2 * 1024 * 1024
    // v3 packs include OSM base maps; largest province (Guangdong) is ~337MB.
    private const val MAX_PACK = 600 * 1024 * 1024
    /** 与手动导入共用同一个上限（见 OfflinePackStore.importPack）。 */
    const val MAX_PACK_BYTES: Long = 600L * 1024 * 1024
    private const val MANIFEST_URL_FILE = "manifest.url"

    private fun allowedUrl(url: URL): Boolean {
        if (url.protocol == "https") return true
        if (!BuildConfig.DEBUG || url.protocol != "http") return false
        val h = url.host.lowercase()
        return h == "127.0.0.1" || h == "localhost"
    }

    private suspend fun get(url: URL, maxBytes: Int, onProgress: ((Float?) -> Unit)? = null): ByteArray {
        if (!allowedUrl(url)) throw IllegalStateException("unsupported pack URL")
        val c = (url.openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000; readTimeout = 60_000; requestMethod = "GET"
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "bambi-reminder/2.0 (personal use)")
        }
        try {
            val code = c.responseCode
            if (code !in 200..299) error("HTTP $code")
            val totalLen = c.contentLengthLong
            val out = java.io.ByteArrayOutputStream()
            c.inputStream.use { input ->
                val buf = ByteArray(16 * 1024); var total = 0
                while (true) {
                    kotlinx.coroutines.currentCoroutineContext().ensureActive()
                    val n = input.read(buf); if (n < 0) break
                    total += n; if (total > maxBytes) error("pack too large")
                    out.write(buf, 0, n)
                    onProgress?.invoke(if (totalLen > 0) (total.toFloat() / totalLen).coerceIn(0f, 1f) else null)
                }
            }
            return out.toByteArray()
        } finally { c.disconnect() }
    }

    /** Prefer the province polygon containing the user; bbox is only a fallback for old manifests. */
    private fun selectEntry(packs: org.json.JSONArray, lat: Double?, lon: Double?): JSONObject? =
        PackBoundary.selectEntry(packs, lat, lon)

    private suspend fun getToFile(url: URL, dest: File, maxBytes: Int, onProgress: ((Float?) -> Unit)?): Long {
        if (!allowedUrl(url)) throw IllegalStateException("unsupported pack URL")
        val c = (url.openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000; readTimeout = 60_000; requestMethod = "GET"
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "bambi-reminder/2.0 (personal use)")
        }
        try {
            val code = c.responseCode
            if (code !in 200..299) error("HTTP $code")
            val totalLen = c.contentLengthLong
            var total = 0L
            c.inputStream.use { input ->
                java.io.FileOutputStream(dest).use { out ->
                    val buf = ByteArray(16 * 1024)
                    while (true) {
                        kotlinx.coroutines.currentCoroutineContext().ensureActive()
                        val n = input.read(buf); if (n < 0) break
                        total += n; if (total > maxBytes) error("pack too large")
                        out.write(buf, 0, n)
                        onProgress?.invoke(if (totalLen > 0) (total.toFloat() / totalLen).coerceIn(0f, 1f) else null)
                    }
                }
            }
            return total
        } finally { c.disconnect() }
    }

    private data class PackTarget(
        val dest: File,
        val packUrl: URL,
        val expectSize: Long?,
        val expectSha: String,
    )

    /** 清单 + 位置 → 目标省份包文件名 / 下载地址 / 期望大小与哈希。 */
    private fun targetFor(
        manifest: JSONObject,
        manifestUrlObj: URL,
        dir: File,
        lat: Double?,
        lon: Double?,
    ): PackTarget? {
        val packs = manifest.optJSONArray("packs") ?: return null
        // Choose the province polygon containing this location locally. No location is sent to the host.
        val entry = selectEntry(packs, lat, lon) ?: return null
        val file = entry.optString("file")
        val releasePrefix = "https://github.com/addsoup1124/kunacollar-map-data/releases/download/"
        val isReleaseUrl = file.startsWith(releasePrefix)
        if (!isReleaseUrl && (file.isBlank() || file.contains('/') || file.contains('\\') || file.contains(".."))) return null
        val packUrl = if (isReleaseUrl) URL(file) else URL(manifestUrlObj, file)
        val destName = if (isReleaseUrl) file.substringAfterLast('/') else file
        if (destName.isBlank() || destName.contains("..")) return null
        return PackTarget(
            dest = File(dir, destName),
            packUrl = packUrl,
            expectSize = entry.optString("sizeBytes").toLongOrNull(),
            expectSha = entry.optString("sha256").lowercase(),
        )
    }

    private fun validPack(file: File, expectSize: Long?, expectSha: String): Boolean {
        if (!file.isFile) return false
        if (expectSize != null && expectSize > 0 && file.length() != expectSize) return false
        if (expectSha.length == 64 && sha256Of(file) != expectSha) return false
        return true
    }

    /**
     * 仅读本地缓存清单（必须与当前 manifest URL 对应），按位置选出的省份包文件名；不发网络、不校验文件。
     * 用于运行期间判断用户是否已经跨到另一个省份，需要切换活动包。
     */
    fun selectedPackName(ctx: Context, lat: Double?, lon: Double?): String? {
        if (lat == null || lon == null) return null
        val manifestUrl = BuildConfig.MAP_PACK_MANIFEST_URL
        if (manifestUrl.isBlank()) return null
        return runCatching {
            val dir = File(ctx.applicationContext.filesDir, "map/offline_packs")
            val cachedUrl = File(dir, MANIFEST_URL_FILE).takeIf { it.isFile }?.readText(Charsets.UTF_8)?.trim()
            if (cachedUrl != manifestUrl) return@runCatching null
            val manifest = JSONObject(File(dir, "manifest.json").readText(Charsets.UTF_8))
            targetFor(manifest, URL(manifestUrl), dir, lat, lon)?.dest?.name
        }.getOrNull()
    }

    suspend fun fetchIfConfigured(ctx: Context, lat: Double?, lon: Double?, onProgress: ((Float?) -> Unit)? = null): File? {
        val manifestUrl = BuildConfig.MAP_PACK_MANIFEST_URL
        if (manifestUrl.isBlank()) return null
        return runCatching {
            val dir = File(ctx.applicationContext.filesDir, "map/offline_packs").apply { mkdirs() }
            val manifestUrlObj = URL(manifestUrl)
            val manifestFile = File(dir, "manifest.json")
            val cachedManifest = runCatching { JSONObject(manifestFile.readText(Charsets.UTF_8)) }.getOrNull()
            val cachedUrl = File(dir, MANIFEST_URL_FILE).takeIf { it.isFile }?.readText(Charsets.UTF_8)?.trim()

            // 1) 本地已有校验通过的包，且清单来自同一个 manifest URL：直接复用，不联网、不重新下载。
            if (cachedManifest != null && cachedUrl == manifestUrl) {
                val cachedTarget = targetFor(cachedManifest, manifestUrlObj, dir, lat, lon)
                if (cachedTarget != null && validPack(cachedTarget.dest, cachedTarget.expectSize, cachedTarget.expectSha)) {
                    android.util.Log.i("StaticPackProvider", "reuse cached pack ${cachedTarget.dest.name}")
                    return@runCatching cachedTarget.dest
                }
            }

            // 2) 任何网络请求（清单或数据包）之前必须先获得地图联网同意。
            if (!MapStore.hasNetworkConsent(ctx)) return@runCatching null

            // 3) 刷新清单；网络失败时退回已有缓存清单（允许继续用本地包或尝试旧地址）。
            val manifestText = try {
                val b = get(manifestUrlObj, MAX_MANIFEST)
                runCatching {
                    manifestFile.writeBytes(b)
                    File(dir, MANIFEST_URL_FILE).writeText(manifestUrl)
                }
                String(b, Charsets.UTF_8)
            } catch (t: Throwable) {
                if (t is kotlinx.coroutines.CancellationException) throw t
                manifestFile.takeIf { it.isFile }?.readText(Charsets.UTF_8) ?: throw IllegalStateException("no manifest")
            }
            val manifest = JSONObject(manifestText)
            val target = targetFor(manifest, manifestUrlObj, dir, lat, lon) ?: return@runCatching null
            val dest = target.dest
            val expectSize = target.expectSize
            val expectSha = target.expectSha
            android.util.Log.i(
                "StaticPackProvider",
                "manifestUrl=$manifestUrl selected file=${dest.name} size=${expectSize ?: "?"}",
            )
            // 缓存清单被刷新后目标可能已经校验通过（例如刚刚校验失败但本次成功返回）。
            if (validPack(dest, expectSize, expectSha)) {
                return@runCatching dest
            }
            try {
                val tmp = File(dir, "${dest.name}.tmp")
                var bytesLen = -1L
                var lastErr: Throwable? = null
                for (attempt in 1..3) {
                    try {
                        tmp.delete()
                        bytesLen = getToFile(target.packUrl, tmp, MAX_PACK, onProgress)
                        break
                    } catch (t: kotlinx.coroutines.CancellationException) {
                        throw t
                    } catch (t: Throwable) {
                        lastErr = t
                        tmp.delete()
                        android.util.Log.w("StaticPackProvider", "download attempt $attempt failed: ${t.message}")
                        if (attempt < 3) kotlinx.coroutines.delay(1500L)
                    }
                }
                if (bytesLen < 0) throw (lastErr ?: IllegalStateException("pack download failed"))
                if (expectSize != null && expectSize > 0 && expectSize != bytesLen) error("size mismatch")
                if (expectSha.length == 64 && sha256Of(tmp) != expectSha) error("sha256 mismatch")
                if (dest.exists()) dest.delete()
                if (!tmp.renameTo(dest)) { tmp.delete(); error("save failed") }
                android.util.Log.i("StaticPackProvider", "pack downloaded ok ${dest.name} bytes=$bytesLen")
                dest
            } catch (t: Throwable) {
                if (t is kotlinx.coroutines.CancellationException) throw t
                android.util.Log.w("StaticPackProvider", "pack download failed for ${dest.name}: ${t.message}")
                File(dir, "${dest.name}.tmp").delete()
                val validExisting = validPack(dest, expectSize, expectSha)
                if (validExisting) dest else { if (dest.isFile) dest.delete(); throw IllegalStateException("pack download failed") }
            }
        }.getOrNull()
    }

    private fun sha256Of(f: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { ins ->
            val buf = ByteArray(64 * 1024)
            while (true) { val n = ins.read(buf); if (n < 0) break; md.update(buf, 0, n) }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }
}
