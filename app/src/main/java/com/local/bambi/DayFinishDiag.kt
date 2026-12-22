package com.local.bambi

import android.content.Context
import com.local.bambi.player.PlayLog
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 「听完一天」收尾（打卡 / 解锁 / 期推进）过程中最近一次错误，给诊断报告用。
 *
 * 以前 onDayFinished 整块包在一个 runCatching 里：中间任何一步抛异常都会静默跳过
 * 后面的 Held.release()，表现就是“已经打卡成功、手机还锁着”。把错误留下来，
 * 下次可导出诊断直接看到原因（7.2.21）。
 */
object DayFinishDiag {

    private const val SP = "bambi_day_finish"
    private val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", Locale.US)

    fun error(ctx: Context, stage: String, t: Throwable) {
        error(ctx, stage, "${t.javaClass.simpleName}: ${t.message ?: ""}")
    }

    fun error(ctx: Context, stage: String, detail: String) {
        runCatching {
            val line = "time=${fmt.format(Date())} stage=$stage ${detail.take(800)}"
            ctx.applicationContext
                .getSharedPreferences(SP, Context.MODE_PRIVATE)
                .edit().putString("last_error", line).apply()
            runCatching { PlayLog.log(ctx.applicationContext, "day-finish error stage=$stage ${detail.take(300)}") }
        }
    }

    fun lastError(ctx: Context): String? = runCatching {
        ctx.applicationContext.getSharedPreferences(SP, Context.MODE_PRIVATE).getString("last_error", null)
    }.getOrNull()
}
