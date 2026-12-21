package com.local.bambi.immersive

import android.content.Context
import android.os.Build

/**
 * 「人还在不在 bambi 里」的判定。
 *
 * 只用我们自己 Activity 的生命周期来算，不再根据“前台是哪个包名”猜：
 *   * 主界面 `MainActivity`（播放页 / 漩涡 / 计划页 / 设置页）在前台 → 在 bambi 里
 *   * 提醒页 `ReminderActivity` 在前台 → 也算在 bambi 里
 *   * 拦截页 `BlockedAppActivity` 在前台 → **不算**（玩家是去了别的 App 才被盖住的）
 *
 * 屏幕灭着一律不算离开（能听着睡）；蜂窝通话/响铃不算离开（[PhoneCall]）。
 * 这个判定只回答“人走没走”，后果（停播/作废/记账）由 [ImmersiveSession] 决定。
 */
object ForegroundTracker {

    /** 主界面（MainActivity：播放页 / 漩涡 / 计划页 / 设置页）是否在前台。 */
    @Volatile
    var mainVisible: Int = 0
        private set

    /** 提醒页（ReminderActivity）是否在前台。它算"还在 bambi 里"，不算离开。 */
    @Volatile
    var reminderVisible: Int = 0
        private set

    /**
     * 玩家还在不在 bambi 里。
     *
     * **拦截页不算**：`BlockedAppActivity` 是玩家已经去了被限制的 App 之后才盖上去的，
     * 那时人已经离开过了。这一条是“限制应用”和“离开判定”分开的关键。
     */
    val insideBambi: Boolean get() = mainVisible > 0 || reminderVisible > 0

    fun onMainStarted() { mainVisible += 1 }
    fun onMainStopped() { mainVisible = (mainVisible - 1).coerceAtLeast(0) }
    fun onReminderStarted() { reminderVisible += 1 }
    fun onReminderStopped() { reminderVisible = (reminderVisible - 1).coerceAtLeast(0) }

    /**
     * 屏幕是不是亮着、且已经解锁。
     *
     * 解锁状态只有 API 28（P）以上的 KeyguardManager.isDeviceLocked 才可靠；
     * minSdk 是 26，更低版本退化成只看"屏幕亮没亮"。
     */
    fun isScreenInteractiveUnlocked(ctx: Context): Boolean {
        val power = ctx.getSystemService(android.os.PowerManager::class.java)
        if (power?.isInteractive != true) return false

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val km = ctx.getSystemService(android.app.KeyguardManager::class.java)
                ?: return true
            return !km.isDeviceLocked
        }
        return true
    }

    /** 现在是不是细判定（无障碍服务可用）。 */
    fun hasFineGrained(): Boolean = BambiAccessibilityService.usable()

    /** 当前前台包名。细判定不可用时返回 null。 */
    fun currentForegroundPackage(): String? =
        if (hasFineGrained()) BambiAccessibilityService.lastPackage else null

    /**
     * 现在这一刻算不算"人已经离开了 bambi"。
     *
     * 只看一件事：**bambi 的主界面（或提醒页）还在不在前台**。
     * 回到桌面、打开任何别的 App、打开被限制 App 后被我们的拦截页盖住 —— 都算离开；
     * 拦截页不算"还在 bambi 里"，所以不会把判定遮蔽掉。
     *
     * 屏幕灭着一律不算离开（能听着睡），这条压过一切。
     */
    fun isAwayNow(ctx: Context): Boolean {
        if (!isScreenInteractiveUnlocked(ctx)) {
            // 顺手把残留的前台包名清掉，避免下次亮屏时读到过期的值
            BambiAccessibilityService.onScreenOff()
            return false
        }
        return !insideBambi
    }

    fun supportsLockState(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P
}
