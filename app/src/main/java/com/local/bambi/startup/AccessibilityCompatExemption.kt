package com.local.bambi.startup

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import com.local.bambi.admin.DeviceOwner
import com.local.bambi.immersive.LockTerm

/**
 * 敏感应用兼容页的豁免窗口。
 *
 * 从兼容页跳到系统无障碍设置、由用户亲手关闭「Bambi」无障碍后，银行/支付 App
 * 才能正常打开。如果不豁免，项圈/锁定期下的看门狗会立刻把无障碍重新写回去。
 *
 * 普通情况给 3 分钟；佩戴项圈或处于锁定期（看门狗会自动恢复）时给 15 分钟，
 * 留足够时间让用户切去银行 App 操作。豁免只影响自动恢复，不影响用户手动开启。
 */
object AccessibilityCompatExemptionPolicy {
    const val BASE_MS = 3 * 60_000L
    const val PROTECTED_MS = 15 * 60_000L

    /** collarWorn 与 lockTermActive 任一为 true 就走长窗口。 */
    fun windowMs(collarWorn: Boolean, lockTermActive: Boolean): Long =
        if (collarWorn || lockTermActive) PROTECTED_MS else BASE_MS

    fun isActive(untilMs: Long, nowMs: Long): Boolean = untilMs > nowMs

    fun remainingMs(untilMs: Long, nowMs: Long): Long =
        (untilMs - nowMs).coerceAtLeast(0L)
}

object AccessibilityCompatExemption {
    private const val PREFS = "bambi_a11y_compat"
    private const val KEY_UNTIL = "exempt_until"
    private const val REQ_WAKE = 0x0A11

    /** 发一段豁免，返回新的截止时刻（毫秒）。重复发只会延长，不会缩短。 */
    fun grant(ctx: Context, now: Long = System.currentTimeMillis()): Long {
        val app = ctx.applicationContext
        val collarWorn = runCatching { DeviceOwner.isWearing(app) }.getOrDefault(false)
        val lockTermActive = runCatching { LockTerm.active }.getOrDefault(false)
        val window = AccessibilityCompatExemptionPolicy.windowMs(collarWorn, lockTermActive)
        val until = now + window
        val old = prefs(app).getLong(KEY_UNTIL, 0L)
        val target = maxOf(old, until)
        prefs(app).edit().putLong(KEY_UNTIL, target).apply()
        // 闹钟在豁免截止时叫醒进程复查（Handler 在进程被冻结/回收后不可靠）。
        scheduleWake(app, target)
        return target
    }

    /**
     * 用 AlarmManager 在豁免截止时刻叫醒一次：用户此时多半已切去银行/支付 App，
     * Bambi 进程可能在后台被冻结，单靠进程内的 Handler 不会按时恢复无障碍。
     * 没有精确闹钟权限时退回非精确的 setAndAllowWhileIdle（最多晚几分钟，但一定会来）。
     */
    fun scheduleWake(ctx: Context, untilMs: Long) {
        runCatching {
            val app = ctx.applicationContext
            val am = app.getSystemService(AlarmManager::class.java) ?: return
            val pi = PendingIntent.getBroadcast(
                app,
                REQ_WAKE,
                Intent(app, AccessibilityExemptionReceiver::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            val at = untilMs + 1_500L
            val exact = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || am.canScheduleExactAlarms()
            if (exact) {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
            } else {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
            }
        }
    }

    fun until(ctx: Context): Long =
        prefs(ctx.applicationContext).getLong(KEY_UNTIL, 0L)

    fun remainingMs(ctx: Context, now: Long = System.currentTimeMillis()): Long =
        AccessibilityCompatExemptionPolicy.remainingMs(until(ctx), now)

    fun isActive(ctx: Context, now: Long = System.currentTimeMillis()): Boolean =
        AccessibilityCompatExemptionPolicy.isActive(until(ctx), now)

    fun clear(ctx: Context) {
        prefs(ctx.applicationContext).edit().remove(KEY_UNTIL).apply()
    }

    private fun prefs(ctx: Context) =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
