package com.local.bambi.net

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 资源包导入的持久化诊断（音频包 / 壁纸包）。
 *
 * 7.2.3 的诊断导出只有激活失败原文和日志尾巴，导入失败只说一句「导入失败」，
 * 没有文件类型、大小、阶段、异常原文，用户反馈「导入失败」时拿不到可排查的数据。
 * 这里把最近一次失败（含异常摘要）和最近几轮导入流水写到
 * `getExternalFilesDir()/import-log.txt`，并入诊断报告。
 *
 * 只记录导入本身的元数据与错误原文，不记录文件内容，也不碰其它用户数据。
 */
object ImportDiag {

    private const val TAG = "ImportDiag"
    private const val PREFS = "bambi_import_diag"
    private const val KEY_LAST = "last_fail"
    private const val KEY_LAST_AT = "last_fail_at"
    private const val KEY_LAST_KIND = "last_fail_kind"
    private const val KEY_LAST_NAME = "last_fail_name"
    private const val KEY_LAST_STAGE = "last_fail_stage"
    private const val LOG_FILE = "import-log.txt"
    private const val LOG_KEEP_CHARS = 64 * 1024
    private const val LOG_MAX_LINE = 4000

    private val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)

    private fun app(ctx: Context): Context = ctx.applicationContext

    private fun stamp(now: Long = System.currentTimeMillis()): String =
        runCatching { fmt.format(Date(now)) }.getOrDefault(now.toString())

    /** 记一次成功；只写流水，不动「最近一次失败」。 */
    fun succeeded(ctx: Context, kind: String, name: String, detail: String = "") {
        runCatching {
            val a = app(ctx)
            append(a, "${stamp()} OK kind=$kind name=${clean(name)} $detail".take(LOG_MAX_LINE))
        }
    }

    /** 记一次失败；同时落「最近一次失败」供诊断报告一眼看到。 */
    fun failed(
        ctx: Context,
        kind: String,
        name: String,
        stage: String,
        error: String,
        throwable: Throwable? = null,
    ) {
        runCatching {
            val a = app(ctx)
            val now = System.currentTimeMillis()
            val stack = throwable?.let { t ->
                val sw = java.io.StringWriter()
                t.printStackTrace(java.io.PrintWriter(sw))
                sw.toString().take(LOG_MAX_LINE)
            }.orEmpty()
            val head = "kind=$kind stage=$stage name=${clean(name)} error=${clean(error)}"
            a.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString(KEY_LAST, head.take(6000) + if (stack.isNotBlank()) "\n$stack" else "")
                .putLong(KEY_LAST_AT, now)
                .putString(KEY_LAST_KIND, kind)
                .putString(KEY_LAST_NAME, clean(name))
                .putString(KEY_LAST_STAGE, stage)
                .apply()
            val text = buildString {
                append("${stamp(now)} FAIL kind=$kind stage=$stage name=${clean(name)} ")
                append("error=${clean(error)}")
                if (stack.isNotBlank()) append("\n").append(stack)
            }
            append(a, text.take(LOG_MAX_LINE))
        }
    }

    data class LastFailure(
        val at: Long,
        val raw: String,
        val kind: String,
        val name: String,
        val stage: String,
    )

    fun lastFailure(ctx: Context): LastFailure? = runCatching {
        val sp = app(ctx).getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val raw = sp.getString(KEY_LAST, null) ?: return@runCatching null
        LastFailure(
            at = sp.getLong(KEY_LAST_AT, 0L),
            raw = raw,
            kind = sp.getString(KEY_LAST_KIND, "") ?: "",
            name = sp.getString(KEY_LAST_NAME, "") ?: "",
            stage = sp.getString(KEY_LAST_STAGE, "") ?: "",
        )
    }.getOrNull()

    /** 诊断报告里一眼可见的「最近一次导入失败」块。 */
    fun summary(ctx: Context): String {
        val f = lastFailure(ctx) ?: return "<none>"
        return "time=${if (f.at > 0) stamp(f.at) else "?"}\n" +
            "kind=${f.kind}\n" +
            "source=$f.name\n" +
            "stage=${f.stage}\n" +
            f.raw.take(6000)
    }

    fun logTail(ctx: Context, maxChars: Int = 6000): String = runCatching {
        val f = File(app(ctx).getExternalFilesDir(null), LOG_FILE)
        if (!f.isFile) return@runCatching "<none>"
        val text = f.readText(Charsets.UTF_8)
        if (text.length > maxChars) text.takeLast(maxChars) else text
    }.getOrElse { "read failed: ${it.javaClass.simpleName}" }

    private fun clean(s: String): String = s.replace('\n', ' ').replace('\r', ' ').take(240)

    @Synchronized
    private fun append(ctx: Context, line: String) {
        runCatching {
            val dir = ctx.getExternalFilesDir(null) ?: return@runCatching
            dir.mkdirs()
            val f = File(dir, LOG_FILE)
            val old = if (f.isFile) f.readText(Charsets.UTF_8) else ""
            val base = if (old.isEmpty() || old.endsWith("\n")) old else old + "\n"
            val merged = base + line + "\n"
            f.writeText(
                if (merged.length > LOG_KEEP_CHARS) merged.takeLast(LOG_KEEP_CHARS) else merged,
                Charsets.UTF_8,
            )
        }
    }
}
