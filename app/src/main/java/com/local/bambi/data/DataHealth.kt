package com.local.bambi.data

import android.content.Context
import android.util.Log
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * 数据层的「坏了但不再静默吞」记录中心。
 *
 * 读 JSON 失败时：
 *   1. 把原始字符串备份到 filesDir/data-recovery/ 下（只备份，不改用户原文件）；
 *   2. 记一条问题摘要，诊断报告会带出来；
 *   3. 调用方返回空对象/默认值继续运行，不崩。
 *
 * 之前 CourseRepository 解析失败直接 getOrElse { JSONObject() }，下一次写入
 * 就把损坏的原文覆盖成只剩新数据的对象，事后无法还原。现在原文先落盘。
 *
 * 只保存本次进程内的问题摘要（上限 20 条）；备份文件名由 store+key+内容 hash 决定，
 * 同一份坏数据重复读取不会反复写文件。
 */
object DataHealth {

    data class Issue(
        val at: Long,
        val store: String,
        val key: String,
        val error: String,
        val backup: String?,
    )

    private const val TAG = "DataHealth"
    private const val MAX_ISSUES = 20
    private val fmt: DateTimeFormatter =
        DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss", Locale.US).withZone(ZoneId.systemDefault())

    private val issues = ArrayList<Issue>()
    private val byFingerprint = HashMap<String, Issue>()

    /** 每次进程启动重置（只是一份运行期诊断，不落盘）。 */
    @Synchronized
    fun reset() {
        issues.clear()
        byFingerprint.clear()
    }

    /**
     * 记录一次 JSON 解析失败。原文先备份；返回的问题对象里带备份路径，找不到就是 null。
     * 允许在任意线程调用。
     */
    @Synchronized
    fun reportCorrupt(ctx: Context, store: String, key: String, raw: String, error: Throwable): Issue {
        val err = "${error.javaClass.simpleName}: ${error.message ?: ""}"
        val fp = "$store|$key|${raw.hashCode()}"
        byFingerprint[fp]?.let { return it }

        val backup = backup(ctx.applicationContext, store, key, raw, raw.hashCode())
        val issue = Issue(System.currentTimeMillis(), store, key, err, backup)
        byFingerprint[fp] = issue
        if (issues.size >= MAX_ISSUES) issues.removeAt(0)
        issues.add(issue)
        Log.w(TAG, "corrupt data store=$store key=$key error=$err backup=${backup ?: "<none>"}")
        return issue
    }

    /** 写入失败（commit() 返回 false）或其它数据层异常。 */
    @Synchronized
    fun reportWriteFailed(store: String, key: String, detail: String) {
        val fp = "write|$store|$key|$detail"
        if (byFingerprint.containsKey(fp)) return
        val issue = Issue(System.currentTimeMillis(), store, key, "写入失败: $detail", null)
        byFingerprint[fp] = issue
        if (issues.size >= MAX_ISSUES) issues.removeAt(0)
        issues.add(issue)
        Log.w(TAG, "write failed store=$store key=$key detail=$detail")
    }

    /** 读取持久化文件本身失败（I/O、权限等）；没有原文可备份，也要留痕。 */
    @Synchronized
    fun reportReadFailed(store: String, key: String, detail: String) {
        val fp = "read|$store|$key|$detail"
        if (byFingerprint.containsKey(fp)) return
        val issue = Issue(System.currentTimeMillis(), store, key, "读取失败: $detail", null)
        byFingerprint[fp] = issue
        if (issues.size >= MAX_ISSUES) issues.removeAt(0)
        issues.add(issue)
        Log.w(TAG, "read failed store=$store key=$key detail=$detail")
    }

    private fun backup(app: Context, store: String, key: String, raw: String, hash: Int): String? {
        return try {
            val dir = File(app.filesDir, "data-recovery").apply { mkdirs() }
            val safe = "${store}_${key}".replace(Regex("[^A-Za-z0-9_.-]"), "_").take(80)
            val f = File(dir, "${safe}_${Integer.toHexString(hash)}.corrupt")
            if (!f.isFile) f.writeText(raw, Charsets.UTF_8)
            f.absolutePath
        } catch (t: Throwable) {
            Log.w(TAG, "backup corrupt data failed: ${t.javaClass.simpleName}: ${t.message}")
            null
        }
    }

    /** 诊断报告里的「数据健康」段。ok 时也明确写出来，避免看不出到底查没查。 */
    @Synchronized
    fun summary(): String {
        if (issues.isEmpty()) return "ok（本次进程未发现 JSON 损坏或写入失败）"
        return buildString {
            appendLine("问题数=${issues.size}（原文已备份到 filesDir/data-recovery/，备份只在首次发现时写）")
            issues.forEach { i ->
                appendLine(
                    "time=${fmt.format(Instant.ofEpochMilli(i.at))} store=${i.store} key=${i.key} " +
                        "error=${i.error} backup=${i.backup ?: "<none>"}"
                )
            }
        }.trimEnd()
    }
}
