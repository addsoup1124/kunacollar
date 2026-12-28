package com.local.bambi.startup

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * 兼容豁免到期闹钟的接收器。
 *
 * 用户把 Bambi 的无障碍关掉、切去银行 App 之后，Bambi 进程常在后台被冻结；
 * 只靠进程里的 Handler 不会按时复查。这里被闹钟叫醒后立刻走一次看门狗检查：
 * 豁免已过期就恢复无障碍/提示；还没过期（时钟被调、闹钟提前）就再排一次。
 */
class AccessibilityExemptionReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent?) {
        val app = ctx.applicationContext
        runCatching { AccessibilityWatchdog.recheckNow(app) }
        if (AccessibilityCompatExemption.isActive(app)) {
            AccessibilityCompatExemption.scheduleWake(app, AccessibilityCompatExemption.until(app))
        }
    }
}
