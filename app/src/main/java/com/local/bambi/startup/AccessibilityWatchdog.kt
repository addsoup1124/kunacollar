package com.local.bambi.startup

import com.local.bambi.BambiApp
import com.local.bambi.admin.DeviceOwner
import com.local.bambi.data.StartupHealth
import com.local.bambi.immersive.BambiAccessibilityService
import com.local.bambi.immersive.ImmersivePrefs
import com.local.bambi.immersive.LockTerm
import com.local.bambi.immersive.UsageAccess
import com.local.bambi.notify.ReminderNotifier
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 无障碍服务的常态化看门狗（从 BambiApp.onCreate 抽出，逻辑不变）。
 *
 *   * 项圈佩戴中 / 锁定期：授权过 WRITE_SECURE_SETTINGS 时自动恢复无障碍；
 *   * 其它情况/无权限：只提醒，不绕过系统权限。
 *
 * 延迟 6 秒再判：进程刚起来时服务可能还在重连，别误报。
 */
object AccessibilityWatchdog {

    fun start(app: BambiApp, scope: CoroutineScope) {
        scope.launch {
            delay(6_000)
            while (true) {
                var nextDelayMs = 60_000L
                try {
                    val ctx = app
                    try {
                        BambiAccessibilityService.refreshEnabled(ctx)
                    } catch (t: Throwable) {
                        StartupHealth.note("AccessibilityWatchdog.refreshEnabled", t)
                    }
                    val ownerOrTerm = DeviceOwner.isOwner(ctx) || LockTerm.active
                    val holdApps = ImmersivePrefs.full(ImmersivePrefs.holdApps)
                    val needsAttention = !BambiAccessibilityService.usable() &&
                        (ownerOrTerm || (holdApps && !UsageAccess.granted(ctx)))
                    if (needsAttention) {
                        val healed = if (ownerOrTerm) {
                            try {
                                BambiAccessibilityService.reenableWithGrantedPermission(ctx)
                            } catch (t: Throwable) {
                                StartupHealth.note("AccessibilityWatchdog.reenable", t)
                                false
                            }
                        } else {
                            false
                        }
                        // 自动恢复失败（没有 WRITE_SECURE_SETTINGS；老用户/尚未激活项圈）才继续通知。
                        // 用量访问在顶班时不报"完全不生效"，那是误报。
                        if (!healed && holdApps && !UsageAccess.granted(ctx)) {
                            ReminderNotifier.showA11yOff(app)
                        }
                    }
                    nextDelayMs = when {
                        ownerOrTerm && !BambiAccessibilityService.usable() -> 10_000L
                        ownerOrTerm -> 30_000L
                        else -> 60_000L
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (t: Throwable) {
                    // 单轮异常只记一笔，不让整个看门狗协程退出；按 60s 退避继续下一轮。
                    StartupHealth.note("AccessibilityWatchdog.round", t)
                    nextDelayMs = 60_000L
                }
                delay(nextDelayMs)
            }
        }
    }
}
