package com.local.bambi.immersive

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** 每日放行 24h 到点的唤醒：即使 Bambi 之前没被打开，也要重新接管受限制 App。 */
class LockTermReturnReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent?) {
        if (intent?.action != "com.local.bambi.LOCK_TERM_REENGAGE") return
        val app = ctx.applicationContext
        val pending = goAsync()
        Thread {
            try {
                runCatching {
                    if (LockTerm.active && !LockTerm.codeReady && !LockTerm.inFreeWindow()) {
                        // 锁定期内整期扣住；补起执行通道，不能等用户先打开 Bambi。
                        Held.holdForTerm(app)
                        LimitWatchdog.start(app)
                        if (!com.local.bambi.startup.AccessibilityCompatExemption.isActive(app)) {
                            BambiAccessibilityService.reenableWithGrantedPermission(app)
                        } else {
                            // 豁免期还没过：到期闹钟可能被清掉，这里补排一次。
                            com.local.bambi.startup.AccessibilityCompatExemption.scheduleWake(
                                app,
                                com.local.bambi.startup.AccessibilityCompatExemption.until(app),
                            )
                        }
                        android.util.Log.i("LockTerm", "daily release window expired; enforcement re-engaged")
                    }
                }
                // 仍在窗口内（闹钟提前/时间变动）或已到点：按当前状态补排或取消。
                runCatching { LockTermAlarm.scheduleForState(app) }
            } finally {
                runCatching { pending.finish() }
            }
        }.start()
    }
}
