package com.local.bambi

import android.content.Context
import android.os.Build
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 全局崩溃捕获。写到两个地方：
 *   1. getExternalFilesDir()/last-crash.txt   —— 文件管理器 / 数据线能直接拷出来
 *   2. SharedPreferences("crash")              —— App 里「提醒 → 诊断」能直接看到
 *
 * 目的很单纯：没有连接调试设备的时候，也能拿到崩溃堆栈。
 */
object CrashLogger {

    private const val PREF = "crash"
    private const val KEY_TEXT = "lastCrash"
    private const val KEY_AT = "lastCrashAt"

    fun install(ctx: Context) {
        val app = ctx.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            runCatching { record(app, thread, throwable) }
            previous?.uncaughtException(thread, throwable)
        }
    }

    private fun record(ctx: Context, thread: Thread, t: Throwable) {
        val sw = StringWriter()
        val pw = PrintWriter(sw)
        pw.println("time    : " + SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date()))
        pw.println("thread  : ${thread.name}")
        pw.println("version : ${versionName(ctx)}")
        pw.println("device  : ${Build.MANUFACTURER} ${Build.MODEL} / Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
        pw.println("abi     : ${Build.SUPPORTED_ABIS.joinToString()}")
        pw.println("----")
        t.printStackTrace(pw)
        pw.flush()
        val text = sw.toString()

        runCatching {
            val f = File(ctx.getExternalFilesDir(null), "last-crash.txt")
            f.parentFile?.mkdirs()
            f.writeText(text)
        }
        runCatching {
            ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
                .putString(KEY_TEXT, text)
                .putLong(KEY_AT, System.currentTimeMillis())
                .apply()
        }
    }

    fun last(ctx: Context): String? =
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).getString(KEY_TEXT, null)

    fun lastAt(ctx: Context): Long =
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).getLong(KEY_AT, 0L)

    fun clear(ctx: Context) {
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().clear().apply()
        runCatching { File(ctx.getExternalFilesDir(null), "last-crash.txt").delete() }
    }

    fun filePath(ctx: Context): String =
        File(ctx.getExternalFilesDir(null), "last-crash.txt").absolutePath

    private fun versionName(ctx: Context): String = runCatching {
        val pm = ctx.packageManager
        @Suppress("DEPRECATION")
        pm.getPackageInfo(ctx.packageName, 0).versionName ?: "?"
    }.getOrDefault("?")
}
