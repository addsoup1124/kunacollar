package com.local.bambi.net

import java.io.File
import java.io.IOException

/** 导入写盘期间可用空间低于保留下限；调用方负责中止导入、清理临时文件并回滚本次新写内容。 */
internal class InsufficientSpaceException(
    val freeBytes: Long,
    val requiredBytes: Long,
) : IOException("insufficient disk space: free=$freeBytes, required=$requiredBytes")

/**
 * 一次导入过程共享的磁盘空间守卫（纯 JVM，可注入可用空间探针方便单元测试）。
 *
 * 规则：
 *  1. 导入开始时检查一次；
 *  2. 每个新文件写入前检查一次；
 *  3. 写入字节数按**整次导入**累计，每满 [checkStepBytes] 检查一次（不会在每个文件开头清零，
 *     所以多个单独小于 16 MiB 的文件合计超过 16 MiB 时同样会触发）。
 *
 * 低于 [minFreeBytes] 抛 [InsufficientSpaceException]。这里的阈值是周期保护线，不是最终余量的严格保证。
 */
internal class ImportSpaceGuard(
    private val minFreeBytes: Long = SecurityGuards.MIN_FREE_BYTES,
    private val checkStepBytes: Long = SecurityGuards.SPACE_CHECK_STEP_BYTES,
    private val freeBytes: (File) -> Long = { it.usableSpace },
) {
    init {
        require(minFreeBytes >= 0L) { "minFreeBytes must be non-negative" }
        require(checkStepBytes > 0L) { "checkStepBytes must be positive" }
    }

    /** 自上次周期检查以来累计写入的字节数（跨文件保留）。 */
    private var writtenSinceCheck = 0L

    /** 导入开始时检查一次。 */
    fun start(dir: File) = ensureSpace(dir)

    /** 每个新文件写入前检查一次；不清零累计计数。 */
    fun beforeNewFile(dir: File) = ensureSpace(dir)

    /**
     * 报告本次写入的字节数。累计每满 [checkStepBytes] 检查一次可用空间。
     * @throws InsufficientSpaceException 可用空间低于 [minFreeBytes]
     */
    fun onBytesWritten(count: Long, dir: File) {
        if (count <= 0L) return
        writtenSinceCheck += count
        while (writtenSinceCheck >= checkStepBytes) {
            ensureSpace(dir)
            writtenSinceCheck -= checkStepBytes
        }
    }

    private fun ensureSpace(dir: File) {
        val free = freeBytes(dir)
        if (free < minFreeBytes) throw InsufficientSpaceException(free, minFreeBytes)
    }
}
