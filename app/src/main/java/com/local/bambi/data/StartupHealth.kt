package com.local.bambi.data

import android.util.Log
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * 启动健康：BambiApp.onCreate 的每一步不再直接 runCatching 吞掉异常，
 * 而是走 [step]——失败仍不崩（和原来一样继续启动），但会记下步骤名和异常原文，
 * 诊断报告的「启动健康」段可以看到。
 *
 * 这是纯运行期状态（不落盘）；每次进程启动 [begin] 一次。上限 30 条，
 * 防止某个步骤反复失败把内存刷大。
 */
object StartupHealth {

    data class Failure(val at: Long, val step: String, val error: String)

    private const val TAG = "StartupHealth"
    private const val MAX_FAILURES = 30
    private val fmt: DateTimeFormatter =
        DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss", Locale.US).withZone(ZoneId.systemDefault())

    private val failures = ArrayList<Failure>()
    private var stepCount = 0
    private var startedAt = 0L

    @Synchronized
    fun begin() {
        failures.clear()
        stepCount = 0
        startedAt = System.currentTimeMillis()
    }

    /**
     * 执行一个启动步骤。成功返回值；任何 Throwable 都被接住并记录，返回 null。
     * 记录失败本身不能再抛异常影响启动。
     */
    fun <T> step(name: String, block: () -> T): T? {
        synchronized(this) { stepCount++ }
        return try {
            block()
        } catch (t: Throwable) {
            try {
                synchronized(this) {
                    if (failures.size < MAX_FAILURES) {
                        failures.add(Failure(System.currentTimeMillis(), name, "${t.javaClass.simpleName}: ${t.message ?: ""}"))
                    }
                }
                Log.w(TAG, "startup step failed: $name", t)
            } catch (_: Throwable) {
                // 记录失败也不能影响启动
            }
            null
        }
    }

    @Synchronized
    fun summary(): String {
        val since = if (startedAt > 0) fmt.format(Instant.ofEpochMilli(startedAt)) else "?"
        if (failures.isEmpty()) return "steps=$stepCount startedAt=$since failed=0（全部成功）"
        val more = if (failures.size >= MAX_FAILURES) "（只显示前 $MAX_FAILURES 条）" else ""
        return buildString {
            appendLine("steps=$stepCount startedAt=$since failed=${failures.size}$more")
            failures.forEach { appendLine("FAIL step=${it.step} error=${it.error}") }
        }.trimEnd()
    }
}
