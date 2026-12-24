package com.local.bambi.immersive

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build

/**
 * 锁定期「每日放行」结束时的唤醒闹钟。
 *
 * 以前 24h 到了全靠进程里还活着的无障碍/LimitWatchdog 发现；Bambi 被系统清掉后，
 * 用户不打开 Bambi 就能在放行窗口结束后继续用受限制 App。这里在 freeUntil 排一次性
 * 唤醒：进程被拉起后由 Receiver 确保 Held/无障碍/LimitWatchdog 已接管，不依赖用户先开 App。
 */
object LockTermAlarm {
    private const val REQ = 421338

    private fun intent(ctx: Context): Intent =
        Intent(ctx, LockTermReturnReceiver::class.java)
            .setAction("com.local.bambi.LOCK_TERM_REENGAGE")

    private fun pendingIntent(ctx: Context): PendingIntent =
        PendingIntent.getBroadcast(
            ctx,
            REQ,
            intent(ctx),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    /** 按当前 LockTerm 状态补排/取消：只有在放行窗口尚未结束时才需要定时唤醒。 */
    fun scheduleForState(ctx: Context) {
        val now = System.currentTimeMillis()
        val at = runCatching { LockTerm.freeUntilForDiag() }.getOrDefault(0L)
        if (!LockTerm.active || LockTerm.codeReady || at <= now) {
            cancel(ctx)
            return
        }
        schedule(ctx, at)
    }

    fun schedule(ctx: Context, at: Long) {
        if (at <= System.currentTimeMillis()) return
        val am = ctx.getSystemService(AlarmManager::class.java) ?: return
        val pi = pendingIntent(ctx)
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && am.canScheduleExactAlarms()) {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
            } else {
                // 沿用 Uniform 每日壁纸的做法：不依赖精确闹钟权限，Doze 下允许小延迟。
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
            }
        }
    }

    fun cancel(ctx: Context) {
        val am = ctx.getSystemService(AlarmManager::class.java) ?: return
        runCatching { am.cancel(pendingIntent(ctx)) }
    }
}
