package com.local.bambi.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** DataHealth 的纯记录核心测试（JVM，不需要 Android Context）。 */
class DataHealthJournalTest {

    private fun journal(max: Int = 20, log: (String) -> Unit = {}): DataHealthJournal =
        DataHealthJournal(now = { 1_700_000_000_000L }, maxIssues = max, log = log)

    @Test
    fun emptySummaryIsOk() {
        assertEquals("ok（本次进程未发现 JSON 损坏或写入失败）", journal().summary())
    }

    @Test
    fun corruptBackupCalledOncePerFingerprint() {
        val j = journal()
        var calls = 0
        val backup: (String, String, String, Int) -> String? = { store, key, _, _ ->
            calls++
            "/fake/$store/$key.corrupt"
        }
        val e = IllegalArgumentException("bad json")
        j.reportCorrupt("course3", "done", "{bad", e, backup)
        j.reportCorrupt("course3", "done", "{bad", e, backup)
        assertEquals(1, calls)
        assertEquals(1, j.summary().lines().count { it.startsWith("time=") })
        assertTrue(j.summary().contains("store=course3"))
        assertTrue(j.summary().contains("error=IllegalArgumentException: bad json"))
        assertTrue(j.summary().contains("backup=/fake/course3/done.corrupt"))
    }

    @Test
    fun differentRawStringsAreSeparateIssues() {
        val j = journal()
        var calls = 0
        val backup: (String, String, String, Int) -> String? = { _, _, _, _ -> calls++; "/fake/x" }
        j.reportCorrupt("s", "k", "{one", IllegalStateException("one"), backup)
        j.reportCorrupt("s", "k", "{two", IllegalStateException("two"), backup)
        assertEquals(2, calls)
        assertTrue(j.summary().contains("问题数=2"))
    }

    @Test
    fun readAndWriteFailuresDedupe() {
        val j = journal()
        j.reportWriteFailed("lock", "active", "commit=false")
        j.reportWriteFailed("lock", "active", "commit=false")
        j.reportReadFailed("plan", "imported/a.json", "IOException: boom")
        j.reportReadFailed("plan", "imported/a.json", "IOException: boom")
        val lines = j.summary().lines().filter { it.startsWith("time=") }
        assertEquals(2, lines.size)
        assertTrue(lines.any { it.contains("写入失败: commit=false") && it.contains("backup=<none>") })
        assertTrue(lines.any { it.contains("读取失败: IOException: boom") && it.contains("backup=<none>") })
    }

    @Test
    fun maxIssuesEvictsOldest() {
        val j = journal(max = 2)
        j.reportReadFailed("s", "a", "first")
        j.reportReadFailed("s", "b", "second")
        j.reportReadFailed("s", "c", "third")
        val summary = j.summary()
        assertTrue(summary.contains("问题数=2"))
        assertTrue(summary.contains("key=c"))
        assertTrue(summary.contains("key=b"))
        assertFalse(summary.contains("key=a"))
    }

    @Test
    fun backupExceptionBecomesNoneAndDoesNotCrash() {
        val logs = ArrayList<String>()
        val j = journal(log = { logs.add(it) })
        j.reportCorrupt("s", "k", "{bad", RuntimeException("broken"), { _, _, _, _ ->
            throw IllegalStateException("disk full")
        })
        assertTrue(j.summary().contains("backup=<none>"))
        assertTrue(logs.any { it.contains("backup corrupt data failed: IllegalStateException: disk full") })
    }

    @Test
    fun recoveryFileNameSanitizesAndLimits() {
        val name = DataHealthJournal.recoveryFileName("wall pack", "imported/a b.json", 0x1f)
        assertEquals("wall_pack_imported_a_b.json_1f.corrupt", name)
        val long = DataHealthJournal.recoveryFileName("s", "x".repeat(200), 1)
        assertTrue(long.endsWith("_1.corrupt"))
        assertTrue(long.length <= 80 + "_1.corrupt".length)
        assertFalse(long.contains("/"))
    }
}
