package com.local.bambi.admin

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import com.local.bambi.net.SecurityGuards
import java.security.MessageDigest

/**
 * 项圈状态的“应用数据之外”备份镜像。
 *
 * 存在共享存储 MediaStore.Downloads/Bambi/bambi_collar_guard.txt：
 *  - 清应用数据（pm clear）通常不会删它（Android 14+ 可能清掉 OWNER_PACKAGE_NAME 导致查不到）；
 *  - 本文件在公共下载目录，用户/其它有权限者可改可删；校验码只用代码里的公开盐，不是防篡改签名；
 *  - [Collar.mergeSources] 只把本地 / 系统限制当可信来源：任一有记录就忽略本文件；
 *    可信来源全缺时也只允许恢复到 Counted(2)，绝不让它单独触发 FinalWear / Permanent。
 *
 * Android 10+ 才能无存储权限写入 MediaStore 共享集合；更老的系统退回只靠本地/缺失兜底。
 * 这里只是尽量保留历史记录的备份镜像，不承诺抵御故意清数据 / 删文件 / root / 恢复出厂。
 */
internal object CollarGuard {

    private const val TAG = "CollarGuard"
    private const val FILE_NAME = "bambi_collar_guard.txt"
    private val RELATIVE_DIR = "${Environment.DIRECTORY_DOWNLOADS}/Bambi/"
    private const val PREFIX = "bambi-v1"
    /** 新永久态写 closes=3/permanent=1；旧版的 closes=4/permanent=1 仍能解析迁移。 */
    private const val LEGACY_PERMANENT_CLOSE = 4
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
            // 只做有界读取：正常备份只有几十字节，超过 1 KiB 一律按无效备份处理（防止恶意大文件占满内存）。
            val text = ctx.contentResolver.openInputStream(uri)?.use { input ->
                SecurityGuards.readUtf8Limited(input, SecurityGuards.MAX_GUARD_BYTES)
            }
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
        val c = closes.coerceIn(0, LEGACY_PERMANENT_CLOSE)
        val p = permanent || c >= LEGACY_PERMANENT_CLOSE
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
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        val resolver = ctx.contentResolver
        // 仅匹配本应用在 Download/Bambi/ 下创建的备份，避免被公共下载目录其它同名文件污染。
        // Android 14+ pm clear 可能把 OWNER_PACKAGE_NAME 清成 NULL，此时查不到按缺失处理（安全降级）。
        val selection = "${MediaStore.Downloads.DISPLAY_NAME}=? AND " +
            "${MediaStore.Downloads.RELATIVE_PATH}=? AND " +
            "${MediaStore.Downloads.OWNER_PACKAGE_NAME}=?"
        val args = arrayOf(FILE_NAME, RELATIVE_DIR, ctx.packageName)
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
        val closes = parts[1].toIntOrNull()?.coerceIn(0, LEGACY_PERMANENT_CLOSE) ?: return null
        if (parts[2] != "0" && parts[2] != "1") return null
        val permanent = parts[2] == "1"
        if (parts[3] != mac(closes, permanent)) return null
        return State(closes, permanent || closes >= LEGACY_PERMANENT_CLOSE)
    }

    private fun mac(closes: Int, permanent: Boolean): String {
        val raw = MessageDigest.getInstance("SHA-256")
            .digest("$PREFIX:$closes:$permanent|$SALT".toByteArray(Charsets.UTF_8))
        return raw.joinToString("") { "%02x".format(it) }.take(16)
    }
}
