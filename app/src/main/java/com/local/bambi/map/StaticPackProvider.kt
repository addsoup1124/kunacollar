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
 * return its JSON. Returns null when no manifest URL is configured or anything fails;
 * callers fall back to the bundled offline pack. Production URL is a build-time env
 * (BAMBI_MAP_PACK_URL); debug loopback http is allowed only for tests.
 */
object StaticPackProvider {
    // v3 manifests embed simplified province polygons (~470KB); keep headroom.
    private const val MAX_MANIFEST = 2 * 1024 * 1024
    // v3 packs include OSM base maps; largest province (Guangdong) is ~337MB.
    private const val MAX_PACK = 600 * 1024 * 1024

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

    suspend fun fetchIfConfigured(ctx: Context, lat: Double?, lon: Double?, onProgress: ((Float?) -> Unit)? = null): File? {
        val manifestUrl = BuildConfig.MAP_PACK_MANIFEST_URL
        if (manifestUrl.isBlank()) return null
        return runCatching {
            val dir = File(ctx.applicationContext.filesDir, "map/offline_packs").apply { mkdirs() }
            val manifestUrlObj = URL(manifestUrl)
            val manifestText = try {
                val b = get(manifestUrlObj, MAX_MANIFEST)
                val tmp = File(dir, "manifest.json.tmp"); tmp.writeBytes(b)
                val dest = File(dir, "manifest.json"); if (dest.exists()) dest.delete()
                if (tmp.renameTo(dest)) String(b, Charsets.UTF_8) else String(b, Charsets.UTF_8)
            } catch (_: Throwable) {
                File(dir, "manifest.json").takeIf { it.isFile }?.readText(Charsets.UTF_8) ?: throw IllegalStateException("no manifest")
            }
            val manifest = JSONObject(manifestText)
            val packs = manifest.optJSONArray("packs") ?: return@runCatching null
            // Choose the province polygon containing this location locally. No location is sent to the host.
            val entry = selectEntry(packs, lat, lon) ?: return@runCatching null
            android.util.Log.i("StaticPackProvider", "manifestUrl=$manifestUrl packs=${packs.length()} selected id=${entry.optString("id")} file=${entry.optString("file")} size=${entry.optString("sizeBytes")}")
            val file = entry.optString("file")
            val releasePrefix = "https://github.com/addsoup1124/kunacollar-map-data/releases/download/"
            val isReleaseUrl = file.startsWith(releasePrefix)
            if (!isReleaseUrl && (file.isBlank() || file.contains('/') || file.contains('\\') || file.contains(".."))) return@runCatching null
            val packUrl = if (isReleaseUrl) URL(file) else URL(manifestUrlObj, file)
            val destName = if (isReleaseUrl) file.substringAfterLast('/') else file
            if (destName.isBlank() || destName.contains("..")) return@runCatching null
            val dest = File(dir, destName)
            val expectSize = entry.optString("sizeBytes").toLongOrNull()
            val expectSha = entry.optString("sha256").lowercase()
            // A different manifest version can reuse the same file name (e.g. cn_zhejiang.json).
            // Drop a stale file whose size does not match this entry so it is never mistaken for success.
            if (dest.isFile && expectSize != null && expectSize > 0 && dest.length() != expectSize) dest.delete()
            try {
                val tmp = File(dir, "$destName.tmp")
                var bytesLen = -1L
                var lastErr: Throwable? = null
                for (attempt in 1..3) {
                    try {
                        tmp.delete()
                        bytesLen = getToFile(packUrl, tmp, MAX_PACK, onProgress)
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
                if (expectSha.length == 64) {
                    val md = MessageDigest.getInstance("SHA-256")
                    tmp.inputStream().use { ins -> val buf = ByteArray(64 * 1024); while (true) { val n = ins.read(buf); if (n < 0) break; md.update(buf, 0, n) } }
                    val actual = md.digest().joinToString("") { "%02x".format(it) }
                    if (actual != expectSha) error("sha256 mismatch")
                }
                if (dest.exists()) dest.delete()
                if (!tmp.renameTo(dest)) { tmp.delete(); error("save failed") }
                android.util.Log.i("StaticPackProvider", "pack downloaded ok ${dest.name} bytes=$bytesLen")
                // Keep only the pack for the current location; old province packs just waste space.
                dir.listFiles()?.forEach { f ->
                    val n = f.name
                    if (n != dest.name && n != "manifest.json" && n != "manifest.json.tmp" &&
                        n.endsWith(".json") && n.contains("cn_")
                    ) f.delete()
                }
                dest
            } catch (t: Throwable) {
                android.util.Log.w("StaticPackProvider", "pack download failed for $destName: ${t.message}")
                File(dir, "$destName.tmp").delete()
                val validExisting = dest.isFile && (expectSha.length != 64 || sha256Of(dest) == expectSha)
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
