package com.local.bambi.data

import android.content.Context
import android.util.Log
import java.io.File

/**
 * 数据层的「坏了但不再静默吞」记录中心（Android 适配层）。
 *
 * 读 JSON 失败时：
 *   1. 把原始字符串备份到 filesDir/data-recovery/ 下（只备份，不改用户原文件）；
 *   2. 记一条问题摘要，诊断报告会带出来；
 *   3. 调用方返回空对象/默认值继续运行，不崩。
 *
 * 之前 CourseRepository 解析失败直接 getOrElse { JSONObject() }，下一次写入
 * 就把损坏的原文覆盖成只剩新数据的对象，事后无法还原。现在原文先落盘。
 *
 * 记录逻辑（去重/上限/摘要/命名）在纯 JVM 类 [DataHealthJournal]；这里只做
 * Context 文件落盘与日志适配。
 */
object DataHealth {

    private const val TAG = "DataHealth"

    private val journal = DataHealthJournal(
        now = { System.currentTimeMillis() },
        maxIssues = DataHealthJournal.MAX_ISSUES,
        log = { msg -> Log.w(TAG, msg) },
    )

    /** 每次进程启动重置（只是一份运行期诊断，不落盘）。 */
    @Synchronized
    fun reset() {
        journal.reset()
    }

    /**
     * 记录一次 JSON 解析失败。原文先备份；允许在任意线程调用。
     * 同一 store/key/raw 重复上报只备份/记录一次。
     */
    @Synchronized
    fun reportCorrupt(ctx: Context, store: String, key: String, raw: String, error: Throwable) {
        val app = ctx.applicationContext
        journal.reportCorrupt(store, key, raw, error) { s, k, r, hash ->
            backup(app, s, k, r, hash)
        }
    }

    /** 写入失败（commit() 返回 false）或其它数据层异常。 */
    @Synchronized
    fun reportWriteFailed(store: String, key: String, detail: String) {
        journal.reportWriteFailed(store, key, detail)
    }

    /** 读取持久化文件本身失败（I/O、权限等）；没有原文可备份，也要留痕。 */
    @Synchronized
    fun reportReadFailed(store: String, key: String, detail: String) {
        journal.reportReadFailed(store, key, detail)
    }

    private fun backup(app: Context, store: String, key: String, raw: String, hash: String): String? {
        return try {
            val dir = File(app.filesDir, "data-recovery").apply { mkdirs() }
            val f = File(dir, DataHealthJournal.recoveryFileName(store, key, hash))
            if (!f.isFile) f.writeText(raw, Charsets.UTF_8)
            f.absolutePath
        } catch (t: Throwable) {
            Log.w(TAG, "backup corrupt data failed: ${t.javaClass.simpleName}: ${t.message}")
            null
        }
    }

    /** 诊断报告里的「数据健康」段。ok 时也明确写出来，避免看不出到底查没查。 */
    @Synchronized
    fun summary(): String = journal.summary()
}
