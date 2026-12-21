package com.local.bambi.alarm

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import com.local.bambi.data.Reminder
import com.local.bambi.data.ScheduleStore
import com.local.bambi.notify.NotifyPrefs
import com.local.bambi.notify.NotifyStores
import java.util.Calendar

/**
 * 用 setAlarmClock 排提醒：免 Doze、状态栏显示闹钟图标，比 setExactAndAllowWhileIdle 更硬。
 */
object AlarmScheduler {

    private const val REQ_BASE = 20000

    /** 算出某个提醒下一次应该响的时刻 */
    fun nextTriggerAt(r: Reminder, from: Long = System.currentTimeMillis()): Long {
        val c = Calendar.getInstance().apply {
            timeInMillis = from
            set(Calendar.HOUR_OF_DAY, r.hour)
            set(Calendar.MINUTE, r.minute)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        // 今天已过 → 找下一个命中的星期
        if (c.timeInMillis <= from) c.add(Calendar.DAY_OF_YEAR, 1)

        if (r.weekdaysMask == 0b1111111) return c.timeInMillis

        // Calendar: SUNDAY=1..SATURDAY=7；我们的 mask: bit0=周一
        fun bitOf(cal: Calendar): Int = ((cal.get(Calendar.DAY_OF_WEEK) + 5) % 7)

        var guard = 0
        while ((r.weekdaysMask shr bitOf(c)) and 1 == 0 && guard < 8) {
            c.add(Calendar.DAY_OF_YEAR, 1)
            guard++
        }
        return c.timeInMillis
    }

    fun schedule(ctx: Context, r: Reminder) {
        val am = ctx.getSystemService(AlarmManager::class.java) ?: return
        val at = jittered(nextTriggerAt(r), r)
        val pi = fireIntent(ctx, r.id, at)
        try {
            am.setAlarmClock(AlarmManager.AlarmClockInfo(at, showIntent(ctx)), pi)
        } catch (e: SecurityException) {
            // 没有精确闹钟权限时退化，至少不会崩
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
        }
    }

    /**
     * 「随机」时机：在设定时间之后的窗口里挑一个点。
     *
     * 固定的时间可以预期，可预期就可以准备 —— 提前十五分钟躺好等着，
     * 那就又变回闹钟了。窗口内随机，才会在某一天被逮到。
     *
     * 随机量以提醒 id + 当天日期做种子，这样**同一个提醒在同一天内
     * 反复重排（开机、改时间、冷启动）算出来的时刻是同一个**，
     * 不会因为重排就把闹钟越推越远。
     */
    private fun jittered(base: Long, r: Reminder): Long {
        if (NotifyStores.timing != NotifyPrefs.Timing.JITTER) return base
        val day = base / 86_400_000L
        var z = r.id * 0x9E3779B9L + day
        z = (z xor (z ushr 30)) * -0x40a7b892e31b1a47L
        z = (z xor (z ushr 27)) * -0x6b2fb644ecceee15L
        z = z xor (z ushr 31)
        val offset = ((z ushr 1) % (90L * 60_000L))
        return base + offset
    }

    fun cancel(ctx: Context, r: Reminder) {
        val am = ctx.getSystemService(AlarmManager::class.java) ?: return
        am.cancel(fireIntent(ctx, r.id, 0L))
    }

    /** 全部重排（开机、改时间、装完更新后调用） */
    fun rescheduleAll(ctx: Context) {
        val store = ScheduleStore(ctx)
        store.all().forEach { r ->
            cancel(ctx, r)
            if (r.enabled) schedule(ctx, r)
        }
    }

    private fun fireIntent(ctx: Context, id: Long, at: Long): PendingIntent =
        PendingIntent.getBroadcast(
            ctx,
            (REQ_BASE + id).toInt(),
            Intent(ctx, ReminderReceiver::class.java)
                .putExtra(ReminderReceiver.EXTRA_ID, id)
                .putExtra(ReminderReceiver.EXTRA_AT, at),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

    private fun showIntent(ctx: Context): PendingIntent =
        PendingIntent.getActivity(
            ctx, 0,
            Intent(ctx, com.local.bambi.ui.MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

    /** 精确闹钟权限是否已授予（Android 12+） */
    fun canScheduleExact(ctx: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
        val am = ctx.getSystemService(AlarmManager::class.java) ?: return false
        return am.canScheduleExactAlarms()
    }
}
