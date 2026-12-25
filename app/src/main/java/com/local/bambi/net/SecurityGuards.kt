package com.local.bambi.net

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.security.SecureRandom

/**
 * 通用安全辅助函数（纯 JVM，无 Android 依赖，便于单元测试）。
 *
 * 这里只放本轮（PR #3 第 2/3/6 条）真正用到的工具：
 * 有界 UTF-8 读取与 6 位密码学随机码。HTTPS/重定向校验、文件名清洗属于暂缓项，不在本文件。
 */
internal object SecurityGuards {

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
}
