package com.local.bambi.alarm

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * 开机 / 应用被替换后重排全部闹钟。
 * 闹钟是"一次性"的，不重排就会永久丢失。
 */
class BootReceiver : BroadcastReceiver() {

    override fun onReceive(ctx: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED,
            "android.intent.action.QUICKBOOT_POWERON",
            -> {
                runCatching { AlarmScheduler.rescheduleAll(ctx) }
                // 播放中途进程被杀时，勿扰（静音通知）会留在系统里。
                // 开机/更新后顺手复位一次，免得用户以为手机坏了。
                runCatching { com.local.bambi.immersive.QuietHour.forceReset(ctx) }
                // 手机制服铃声音频行可能随系统更新/清理丢失：开机后显式自愈一次
                // （仍穿着且片段缺失时重建；已脱下但还原挂起时在权限允许后重新写回目标）。
                runCatching { com.local.bambi.immersive.Uniform.healPendingSound(ctx) }
                // 手机制服：还穿着就补排明天零点的「换今日壁纸」闹钟；已脱就取消。
                runCatching { com.local.bambi.immersive.UniformDayAlarm.reschedule(ctx) }
                // 项圈佩戴中 / 锁定期：系统开机或覆盖安装后可能清掉无障碍开关；
                // 如果激活时已授过 WRITE_SECURE_SETTINGS，顺手把它拉回来。
                runCatching {
                    if (com.local.bambi.admin.DeviceOwner.isOwner(ctx) ||
                        com.local.bambi.immersive.LockTerm.active
                    ) {
                        if (com.local.bambi.startup.AccessibilityCompatExemption.isActive(ctx)) {
                            // 还在兼容豁免期：不恢复无障碍，但要补排到期闹钟（开机后旧闹钟失效）。
                            com.local.bambi.startup.AccessibilityCompatExemption.scheduleWake(
                                ctx,
                                com.local.bambi.startup.AccessibilityCompatExemption.until(ctx),
                            )
                        } else {
                            com.local.bambi.immersive.BambiAccessibilityService
                                .reenableWithGrantedPermission(ctx)
                        }
                    }
                }
            }
        }
    }
}
