package com.local.bambi.admin

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import java.security.MessageDigest

/**
 * 项圈状态的“应用数据之外”备份。
 *
 * 存在共享存储 MediaStore.Downloads/Bambi/bambi_collar_guard.txt：
 *  - 清应用数据（pm clear）不会删它；
 *  - 用户手动删这个文件后，Collar 会按“已用过第一次豁免”兜底（closes>=1）；
 *  - 卸载是否保留取决于系统/ROM；就算被清掉，也只是回到上面的兜底，不会送一次免费豁免。
 *
 * Android 10+ 才能无存储权限写入 MediaStore 共享集合；更老的系统退回只靠本地/缺失兜底。
 * 这是防普通用户篡改，不是防 root / 改机 / 恢复出厂。
 */
internal object CollarGuard {

    private const val TAG = "CollarGuard"
    private const val FILE_NAME = "bambi_collar_guard.txt"
    private val RELATIVE_DIR = "${Environment.DIRECTORY_DOWNLOADS}/Bambi/"
    private const val PREFIX = "bambi-v1"
    private const val MAX_CLOSES = 4
    private const val SALT = "bambi-collar-guard-v1-2026-12-20"

    data class State(val closes: Int, val permanent: Boolean)

    @Volatile
    private var loaded = false

    @Volatile
    private var cache: State? = null

    /** null = 备份不存在或读不到（按缺失处理）。 */
    fun read(ctx: Context): State? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        if (loaded) return cache
        return try {
            val uri = findUri(ctx) ?: run {
                loaded = true
                cache = null
                return null
            }
            val text = ctx.contentResolver.openInputStream(uri)
                ?.bufferedReader(Charsets.UTF_8)
                ?.use { it.readText() }
            val parsed = parse(text)
            if (parsed == null) Log.w(TAG, "guard file unreadable/invalid")
            loaded = true
            cache = parsed
            parsed
        } catch (t: Throwable) {
            Log.w(TAG, "read guard failed: ${t.javaClass.simpleName}")
            loaded = true
            cache = null
            null
        }
    }

    fun write(ctx: Context, closes: Int, permanent: Boolean): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return false
        val c = closes.coerceIn(0, MAX_CLOSES)
        val p = permanent || c >= MAX_CLOSES
        val text = "$PREFIX:$c:${if (p) 1 else 0}:${mac(c, p)}"
        return try {
            val resolver = ctx.contentResolver
            var uri = findUri(ctx)
            var created = false
            if (uri == null) {
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, FILE_NAME)
                    put(MediaStore.Downloads.MIME_TYPE, "text/plain")
                    put(MediaStore.Downloads.RELATIVE_PATH, RELATIVE_DIR)
                    put(MediaStore.Downloads.IS_PENDING, 1)
                }
                uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                created = uri != null
            }
            if (uri == null) return false
            resolver.openOutputStream(uri, "wt")?.use { out ->
                out.write(text.toByteArray(Charsets.UTF_8))
                out.flush()
            } ?: return false
            if (created) {
                val done = ContentValues().apply {
                    put(MediaStore.Downloads.IS_PENDING, 0)
                }
                resolver.update(uri, done, null, null)
            }
            cache = State(c, p)
            loaded = true
            true
        } catch (t: Throwable) {
            Log.w(TAG, "write guard failed: ${t.javaClass.simpleName}")
            false
        }
    }

    private fun findUri(ctx: Context): Uri? {
        val resolver = ctx.contentResolver
        val selection = "${MediaStore.Downloads.DISPLAY_NAME}=?"
        val args = arrayOf(FILE_NAME)
        resolver.query(
            MediaStore.Downloads.EXTERNAL_CONTENT_URI,
            arrayOf(MediaStore.Downloads._ID),
            selection,
            args,
            null,
        )?.use { c ->
            if (c.moveToFirst()) {
                return Uri.withAppendedPath(
                    MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                    c.getLong(0).toString(),
                )
            }
        }
        return null
    }

    private fun parse(text: String?): State? {
        val parts = text?.trim()?.split(':') ?: return null
        if (parts.size != 4 || parts[0] != PREFIX) return null
        val closes = parts[1].toIntOrNull()?.coerceIn(0, MAX_CLOSES) ?: return null
        if (parts[2] != "0" && parts[2] != "1") return null
        val permanent = parts[2] == "1"
        if (parts[3] != mac(closes, permanent)) return null
        return State(closes, permanent || closes >= MAX_CLOSES)
    }

    private fun mac(closes: Int, permanent: Boolean): String {
        val raw = MessageDigest.getInstance("SHA-256")
            .digest("$PREFIX:$closes:$permanent|$SALT".toByteArray(Charsets.UTF_8))
        return raw.joinToString("") { "%02x".format(it) }.take(16)
    }
}
