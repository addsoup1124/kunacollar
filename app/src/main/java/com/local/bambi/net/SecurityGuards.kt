package com.local.bambi.net

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.net.URI
import java.security.SecureRandom
import java.util.Locale

/**
 * 通用安全辅助函数（纯 JVM，无 Android 依赖，便于单元测试）。
 *
 * 有界 UTF-8 读取、6 位密码学随机码、HTTPS 接口地址校验、文件名片段清洗。
 */
internal object SecurityGuards {

    data class ImageFormat(val extension: String, val mimeType: String)

    /** pack.json 清单读取上限：4 MiB（正常清单通常几 KB 至几百 KB）。 */
    const val MAX_MANIFEST_BYTES = 4 * 1024 * 1024

    /** AI 接口 HTTP 响应体读取上限：4 MiB（成功与错误响应共用）。 */
    const val MAX_API_RESPONSE_BYTES = 4 * 1024 * 1024

    /** CollarGuard 备份文件读取上限：1 KiB（实际文件只有几十字节，校验码 16 位十六进制）。 */
    const val MAX_GUARD_BYTES = 1024

    /**
     * 导入写盘期间要求保留的最小可用空间（周期检查阈值）。
     *
     * 注意：这是每累计写入 16 MiB 时以及每个新文件写入前检查一次的下限，
     * **不是**导入结束时的严格余量保证 —— 单次写入的最后一个缓冲区（64 KiB）或系统其它进程
     * 同时占用空间，都可能让最终余量低于这个值。
     */
    const val MIN_FREE_BYTES = 32L * 1024L * 1024L

    /** 整次导入累计写入多少字节触发一次空间检查（跨文件累计，不随文件重置）。 */
    const val SPACE_CHECK_STEP_BYTES = 16L * 1024L * 1024L

    /**
     * 有界读取 UTF-8 文本：最多接受 [maxBytes] 字节。
     *
     * 恰好 [maxBytes] 字节允许；多出 1 字节立即返回 null（不会把超大内容读入内存）。
     * 流由调用方负责关闭（本函数不关闭 [input]）。
     */
    fun readUtf8Limited(input: InputStream, maxBytes: Int): String? {
        require(maxBytes >= 0) { "maxBytes must be non-negative" }
        val out = ByteArrayOutputStream(minOf(maxBytes, 8 * 1024))
        val buf = ByteArray(8 * 1024)
        var total = 0
        while (true) {
            val allowed = minOf(buf.size, maxBytes - total)
            if (allowed == 0) {
                // 已读满上限：再探一个字节，EOF 才说明恰好等于上限。
                if (input.read() != -1) return null
                break
            }
            val n = input.read(buf, 0, allowed)
            if (n < 0) break
            if (n == 0) continue
            out.write(buf, 0, n)
            total += n
        }
        return out.toString(Charsets.UTF_8.name())
    }

    /** 使用密码学安全随机数生成 6 位数字码（100000..999999）。 */
    fun nextSixDigitCode(random: SecureRandom = SecureRandom()): String =
        (100000 + random.nextInt(900000)).toString()

    /**
     * 校验并规范化 OpenAI 兼容 chat/completions 接口地址。
     * 只接受不含 userInfo、query、fragment 且主机名明确的 https:// URL；不合法返回 null。
     */
    fun validateHttpsChatEndpoint(base: String): String? {
        val b = base.trim().trimEnd('/')
        if (b.isEmpty()) return null
        if ('?' in b || '#' in b) return null
        // java.net.URI 对全大写 scheme（HTTPS://）的 authority 解析不稳定；先按大小写不敏感归一化 scheme。
        val normalized = if (b.startsWith("https://", ignoreCase = true)) "https://" + b.substring("https://".length) else b
        val full = if (normalized.endsWith("/chat/completions")) normalized else "$normalized/chat/completions"
        val uri = runCatching { URI(full) }.getOrNull() ?: return null
        if (uri.scheme?.lowercase(Locale.US) != "https") return null
        if (uri.host.isNullOrBlank()) return null
        if (uri.rawUserInfo != null) return null
        if (uri.rawQuery != null || uri.rawFragment != null) return null
        return full
    }

    /** 清洗用于拼装本地文件名的标识片段（仅保留 ASCII 字母/数字/下划线/连字符，最长 64）。 */
    fun sanitizeFileNameSegment(raw: String, fallback: String = "item"): String {
        val cleaned = raw
            .replace(Regex("[^A-Za-z0-9_-]"), "_")
            .trim('_')
            .take(64)
        return cleaned.ifEmpty { fallback }
    }

    /** 根据文件头判断照片真实格式（不信任扩展名）。 */
    fun detectImageFormat(head: ByteArray): ImageFormat? {
        fun at(i: Int) = if (i < head.size) head[i].toInt() and 0xff else -1
        return when {
            at(0) == 0xFF && at(1) == 0xD8 && at(2) == 0xFF ->
                ImageFormat("jpg", "image/jpeg")
            at(0) == 0x89 && at(1) == 0x50 && at(2) == 0x4E && at(3) == 0x47 &&
                at(4) == 0x0D && at(5) == 0x0A && at(6) == 0x1A && at(7) == 0x0A ->
                ImageFormat("png", "image/png")
            at(0) == 'R'.code && at(1) == 'I'.code && at(2) == 'F'.code && at(3) == 'F'.code &&
                at(8) == 'W'.code && at(9) == 'E'.code && at(10) == 'B'.code && at(11) == 'P'.code ->
                ImageFormat("webp", "image/webp")
            (at(0) == 'G'.code && at(1) == 'I'.code && at(2) == 'F'.code && at(3) == '8'.code &&
                (at(4) == '7'.code || at(4) == '9'.code) && at(5) == 'a'.code) ->
                ImageFormat("gif", "image/gif")
            else -> null
        }
    }

    fun detectImageFormat(file: File): ImageFormat? = runCatching {
        file.inputStream().use { input ->
            val buf = ByteArray(12)
            val n = input.read(buf)
            if (n <= 0) null else detectImageFormat(buf.copyOf(n))
        }
    }.getOrNull()
}
