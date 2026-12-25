package com.local.bambi.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File

/** 导入磁盘空间保护：累计计数、阈值、失败后临时文件清理与 PackBlobWriter 的整次导入回滚。 */
class ImportSpaceGuardTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val mib = 1024L * 1024L

    @Test
    fun guard_rejectsBelowMinimumAtStartAndBeforeNewFile() {
        val dir = tmp.newFolder("guard-threshold")
        var free = 31L * mib
        val guard = ImportSpaceGuard(freeBytes = { free })
        val startError = assertThrows(InsufficientSpaceException::class.java) { guard.start(dir) }
        assertEquals(31L * mib, startError.freeBytes)
        assertEquals(SecurityGuards.MIN_FREE_BYTES, startError.requiredBytes)

        free = 32L * mib // 恰好等于阈值允许
        guard.start(dir)
        guard.beforeNewFile(dir)
        guard.onBytesWritten(15L * mib, dir)

        free = 31L * mib
        assertThrows(InsufficientSpaceException::class.java) { guard.beforeNewFile(dir) }
    }

    @Test
    fun guard_accumulatesAcrossFilesAndChecksAt16MiB() {
        val dir = tmp.newFolder("guard-cumulative")
        var probes = 0
        val guard = ImportSpaceGuard(freeBytes = { probes++; 100L * mib })
        guard.start(dir) // 1
        // 三个文件各 6 MiB（各自都不到 16 MiB），合计 18 MiB 应在第 3 个文件写到 4 MiB 时周期检查一次。
        repeat(3) {
            guard.beforeNewFile(dir)
            repeat(6 * 16) { guard.onBytesWritten(64L * 1024L, dir) }
        }
        assertEquals(5, probes) // start 1 + beforeNewFile 3 + 周期检查 1
    }

    @Test
    fun guard_periodicCheckFailsAtCumulative16MiB_evenWhenNoSingleFileReachesIt() {
        val dir = tmp.newFolder("guard-periodic-fail")
        // 调用顺序：start → file0 before → file1 before → file2 before → 第 3 个文件累计到 16 MiB 的周期检查。
        val responses = ArrayDeque(listOf(100L * mib, 100L * mib, 100L * mib, 100L * mib, 31L * mib))
        var probes = 0
        val guard = ImportSpaceGuard(freeBytes = { probes++; responses.removeFirst() })
        guard.start(dir)
        repeat(2) { file ->
            guard.beforeNewFile(dir)
            repeat(6 * 16) { guard.onBytesWritten(64L * 1024L, dir) }
        }
        guard.beforeNewFile(dir)
        val error = assertThrows(InsufficientSpaceException::class.java) {
            repeat(6 * 16) { guard.onBytesWritten(64L * 1024L, dir) }
        }
        assertEquals(31L * mib, error.freeBytes)
        assertEquals(5, probes)
        assertTrue(responses.isEmpty())
    }

    @Test
    fun packBlobWriter_failureDeletesPartialTempFile() {
        val dir = tmp.newFolder("blobs-cleanup")
        var probes = 0
        val guard = ImportSpaceGuard(
            minFreeBytes = SecurityGuards.MIN_FREE_BYTES,
            checkStepBytes = 1L * mib,
            freeBytes = { if (++probes <= 2) 100L * mib else 31L * mib },
        )
        guard.start(dir)
        val written = mutableListOf<String>()
        val data = ByteArray((2 * mib).toInt()) { 7 }
        assertThrows(InsufficientSpaceException::class.java) {
            PackBlobWriter.writeBlobFrom("cleanup.mp3", 1, written, space = guard, destDir = dir) {
                ByteArrayInputStream(data)
            }
        }
        assertTrue("空间不足不能留下已写 blob 记录", written.isEmpty())
        val leftovers = dir.listFiles()?.map { it.name } ?: emptyList()
        assertTrue("失败必须删除 .tmp 临时文件，实际残留：$leftovers", leftovers.isEmpty())
    }

    @Test
    fun packBlobWriter_multipleSmallFilesCumulativelyCross16MiB_andRollBackCurrentOne() {
        val dir = tmp.newFolder("blobs-cumulative")
        // 可用空间随目录实际增长而下降：开始 46 MiB → 前两个 6 MiB 文件写入后剩 34 MiB（均 ≥32）；
        // 第三个文件写到累计 16 MiB 时剩 30 MiB（<32）→ 必须中止并删掉它的临时文件。
        val baseFree = 46L * mib
        val guard = ImportSpaceGuard(freeBytes = {
            baseFree - (dir.listFiles()?.sumOf { it.length() } ?: 0L)
        })
        guard.start(dir)
        val written = mutableListOf<String>()
        var failedAt = -1
        for (i in 0 until 3) {
            val data = ByteArray((6 * mib).toInt()) { ((it + i * 31) and 0xff).toByte() }
            try {
                val st = PackBlobWriter.writeBlobFrom("part$i.mp3", 1, written, space = guard, destDir = dir) {
                    ByteArrayInputStream(data)
                }
                assertNotNull(st)
                assertEquals(1, st!!.order)
                assertTrue(st.sizeBytes == 6L * mib)
            } catch (e: InsufficientSpaceException) {
                failedAt = i
                break
            }
        }
        assertEquals("第三个文件在累计写入跨过 16 MiB 时应触发空间保护", 2, failedAt)
        assertEquals(2, written.size)
        val leftovers = dir.listFiles()?.map { it.name }?.sorted() ?: emptyList()
        assertEquals("只应保留前两个成功 blob，不能残留 .tmp", 2, leftovers.size)
        assertFalse(leftovers.any { it.startsWith(".tmp-") })
        assertTrue(leftovers.all { it.endsWith(".mp3") })
    }
}
