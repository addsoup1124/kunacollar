package com.local.bambi.data

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.security.MessageDigest
import java.util.Locale

/**
 * DataHealth 的纯记录核心（不依赖 Android / Context）。
 *
 * 负责：问题条目、去重指纹、上限淘汰、诊断摘要、备份文件名；
 * 真正的原文落盘由调用方通过 [reportCorrupt] 的 backup 回调完成。
 * 这样 JVM 测试可以直接注入假的备份/时钟/日志，验证去重和条数上限。
 */
internal class DataHealthJournal(
    private val now: () -> Long = { System.currentTimeMillis() },
    private val maxIssues: Int = MAX_ISSUES,
    private val log: (String) -> Unit = {},
) {
    data class Issue(
        val at: Long,
        val store: String,
        val key: String,
        val error: String,
        val backup: String?,
    )

    private val fmt: DateTimeFormatter =
        DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss", Locale.US).withZone(ZoneId.systemDefault())

    private val issues = ArrayList<Issue>()
    /** 与 issues 顺序一一对应的去重指纹，淘汰时同步移除 byFingerprint 里的旧键。 */
    private val fingerprints = ArrayList<String>()
    private val byFingerprint = HashMap<String, Issue>()

    @Synchronized
    fun reset() {
        issues.clear()
        fingerprints.clear()
        byFingerprint.clear()
    }

    /** 记录一次 JSON 解析失败；同一个 store/key/raw 只备份一次并返回已有条目。 */
    @Synchronized
    fun reportCorrupt(
        store: String,
        key: String,
        raw: String,
        error: Throwable,
        backup: (store: String, key: String, raw: String, hash: String) -> String?,
    ): Issue {
        val err = errorText(error)
        val hash = sha256(raw)
        val fp = "$store|$key|$hash"
        byFingerprint[fp]?.let { return it }

        val backupPath = try {
            backup(store, key, raw, hash)
        } catch (t: Throwable) {
            log("backup corrupt data failed: ${t.javaClass.simpleName}: ${t.message}")
            null
        }
        val issue = Issue(now(), store, key, err, backupPath)
        add(fp, issue)
        log("corrupt data store=$store key=$key error=$err backup=${backupPath ?: "<none>"}")
        return issue
    }

    @Synchronized
    fun reportWriteFailed(store: String, key: String, detail: String) {
        val fp = "write|$store|$key|$detail"
        if (byFingerprint.containsKey(fp)) return
        val issue = Issue(now(), store, key, "写入失败: $detail", null)
        add(fp, issue)
        log("write failed store=$store key=$key detail=$detail")
    }

    @Synchronized
    fun reportReadFailed(store: String, key: String, detail: String) {
        val fp = "read|$store|$key|$detail"
        if (byFingerprint.containsKey(fp)) return
        val issue = Issue(now(), store, key, "读取失败: $detail", null)
        add(fp, issue)
        log("read failed store=$store key=$key detail=$detail")
    }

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

    private fun add(fp: String, issue: Issue) {
        byFingerprint[fp] = issue
        if (issues.size >= maxIssues) {
            issues.removeAt(0)
            fingerprints.removeAt(0).let { byFingerprint.remove(it) }
        }
        issues.add(issue)
        fingerprints.add(fp)
    }

    companion object {
        const val MAX_ISSUES = 20

        fun errorText(error: Throwable): String =
            "${error.javaClass.simpleName}: ${error.message ?: ""}"

        /** 备份文件名：只留安全字符、限长，再拼完整 SHA-256（避免 32 位哈希碰撞覆盖不同原文）。 */
        fun recoveryFileName(store: String, key: String, hash: String): String {
            val safe = "${store}_${key}".replace(Regex("[^A-Za-z0-9_.-]"), "_").take(80)
            return "${safe}_${hash.lowercase(Locale.US)}.corrupt"
        }

        fun sha256(raw: String): String =
            MessageDigest.getInstance("SHA-256")
                .digest(raw.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }
    }
}
