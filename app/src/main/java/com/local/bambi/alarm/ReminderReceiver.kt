package com.local.bambi.alarm

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.local.bambi.BambiApp
import com.local.bambi.data.ScheduleStore
import com.local.bambi.notify.ReminderNotifier

/**
 * 闹钟到点：发提醒，然后把下一次排上（防止链条断掉）。
 */
class ReminderReceiver : BroadcastReceiver() {

    override fun onReceive(ctx: Context, intent: Intent) {
        val id = intent.getLongExtra(EXTRA_ID, -1L)
        if (id < 0) return

        val store = ScheduleStore(ctx)
        val r = store.all().firstOrNull { it.id == id } ?: return
        if (!r.enabled) return

        val app = ctx.applicationContext as? BambiApp
        // 用**上次实际听的那套课程**，不是当前选中的那套
        val plan = app?.duePlan()
        val day = runCatching { app?.dueDay() }.getOrNull() ?: 1
        val course = runCatching { app?.let { it.course(it.duePlan().id) } }.getOrNull()

        // 今天已经打卡了就别再催一次；整轮走完了也别按"DAY 最后一天"催 —— 文案本来就不对。
        val checkedToday = runCatching { course?.todayCheckedIn() == true }.getOrDefault(false)
        val roundDone = runCatching {
            val p = plan ?: return@runCatching false
            course?.isRoundComplete(p.availableDays.map { it.dayIndex }) == true
        }.getOrDefault(false)

        // 零课程（还没导入资源包）：不发「DAY N」这种没有意义的提醒，
        // 但仍然要往下走 —— 重排下一次闹钟，否则提醒链就断了。
        if (plan == null || plan.id.isBlank()) {
            AlarmScheduler.cancel(ctx, r)
            AlarmScheduler.schedule(ctx, r)
            markLastFired(ctx)
            return
        }

        if (!checkedToday) {
            if (roundDone) {
                ReminderNotifier.showRoundDone(ctx, plan?.name ?: "")
            } else {
                ReminderNotifier.show(
                    ctx = ctx,
                    planId = plan?.id ?: "",
                    planName = plan?.name ?: "",
                    dayIndex = day,
                )
            }
        }

        // 排下一次（今天跳过也照排，不然链条就断了）
        AlarmScheduler.cancel(ctx, r)
        AlarmScheduler.schedule(ctx, r)

        markLastFired(ctx)
    }

    companion object {
        const val EXTRA_ID = "reminderId"
        const val EXTRA_AT = "scheduledAt"
        private const val PREF = "alarm_diag"

        fun markLastFired(ctx: Context) {
            ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
                .edit()
                .putLong("lastFiredAt", System.currentTimeMillis())
                .putLong("lastFiredElapsed", android.os.SystemClock.elapsedRealtime())
                .apply()
        }

        fun lastFiredAt(ctx: Context): Long =
            ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
                .getLong("lastFiredAt", 0L)

        fun lastFiredElapsed(ctx: Context): Long =
            ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
                .getLong("lastFiredElapsed", 0L)
    }
}
