package com.local.bambi.net

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.URI
import java.security.SecureRandom
import java.util.Locale

/**
 * 通用安全辅助函数（纯 JVM，无 Android 依赖，便于单元测试）。
 */
internal object SecurityGuards {

    /** pack.json 清单读取上限：4 MiB（正常清单通常几 KB 至几百 KB）。 */
    const val MAX_MANIFEST_BYTES = 4 * 1024 * 1024

    /** AI 接口 HTTP 响应体读取上限：2 MiB。 */
    const val MAX_API_RESPONSE_BYTES = 2 * 1024 * 1024

    /** CollarGuard 备份文件读取上限：1 KiB。 */
    const val MAX_GUARD_BYTES = 1024

    /** 解压单个资源条目时保留的最小磁盘可用空间：32 MiB。 */
    const val MIN_FREE_BYTES = 32L * 1024L * 1024L

    /**
     * 有界读取 UTF-8 文本；若输入字节数超过 [maxBytes]，立刻停止读取并返回 null。
     * 防止高压缩比 pack.json 或异常 HTTP 响应触发 OOM。
     */
    fun readUtf8Limited(input: InputStream, maxBytes: Int): String? {
        require(maxBytes >= 0) { "maxBytes must be non-negative" }
        val out = ByteArrayOutputStream(minOf(maxBytes, 8 * 1024))
        val buf = ByteArray(8 * 1024)
        var total = 0
        while (true) {
            val remaining = maxBytes - total
            val toRead = if (remaining > 0) minOf(buf.size, remaining) else 1
            val n = input.read(buf, 0, toRead)
            if (n < 0) break
            if (n == 0) continue
            if (total + n > maxBytes) return null
            out.write(buf, 0, n)
            total += n
        }
        return out.toString(Charsets.UTF_8.name())
    }

    /**
     * 校验并规范化 OpenAI 兼容 chat/completions 接口地址。
     * 仅接受不含 userInfo、带明确主机名的 https:// URL；不合法返回 null。
     */
    fun validateHttpsChatEndpoint(base: String): String? {
        val b = base.trim().trimEnd('/')
        if (b.isEmpty()) return null
        val full = if (b.endsWith("/chat/completions")) b else "$b/chat/completions"
        val uri = runCatching { URI(full) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase(Locale.US) ?: return null
        if (scheme != "https") return null
        if (uri.host.isNullOrBlank()) return null
        if (uri.rawUserInfo != null) return null
        return full
    }

    /** 清洗用于拼装本地文件名的标识片段（仅保留 ASCII 字母/数字/下划线/连字符）。 */
    fun sanitizeFileNameSegment(raw: String, fallback: String = "item"): String {
        val cleaned = raw
            .replace(Regex("[^A-Za-z0-9_-]"), "_")
            .trim('_')
            .take(64)
        return cleaned.ifEmpty { fallback }
    }

    /** 使用密码学安全随机数生成 6 位数字码（100000..999999）。 */
    fun nextSixDigitCode(random: SecureRandom = SecureRandom()): String =
        (100000 + random.nextInt(900000)).toString()
}
