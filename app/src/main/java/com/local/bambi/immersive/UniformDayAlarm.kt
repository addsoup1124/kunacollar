package com.local.bambi.immersive

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import java.util.Calendar

/**
 * 手机制服「每日零点换壁纸」的一次性闹钟（从 Uniform.kt 拆出，行为不变）。
 *
 * 排「明天 00:00:05」的 AlarmManager 闹钟；不走精确闹钟，不必额外要权限（Doze 可能稍晚几分钟）。
 */
object UniformDayAlarm {

    private const val DAY_ALARM_REQ = 421337

    private fun dayAlarmIntent(ctx: Context): PendingIntent =
        PendingIntent.getBroadcast(
            ctx,
            DAY_ALARM_REQ,
            Intent(ctx, UniformDayReceiver::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    /** 下一次本地时间 00:00:05 的时间戳；now 可注入（JVM 测试用）。 */
    internal fun nextDayStartMs(now: Long = System.currentTimeMillis()): Long {
        val c = Calendar.getInstance().apply {
            timeInMillis = now
            add(Calendar.DAY_OF_YEAR, 1)
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 5)
            set(Calendar.MILLISECOND, 0)
        }
        return c.timeInMillis
    }

    /** 排「明天 00:00:05」的一次性闹钟。 */
    fun schedule(ctx: Context) {
        val am = ctx.getSystemService(AlarmManager::class.java) ?: return
        runCatching {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, nextDayStartMs(), dayAlarmIntent(ctx))
        }
    }

    fun cancel(ctx: Context) {
        val am = ctx.getSystemService(AlarmManager::class.java) ?: return
        runCatching { am.cancel(dayAlarmIntent(ctx)) }
    }

    /** 开机/改时间/装完更新后：还穿着就补排，不穿了就取消。 */
    fun reschedule(ctx: Context) {
        if (Uniform.uniformShouldBeOn(ctx)) schedule(ctx) else cancel(ctx)
    }
}
