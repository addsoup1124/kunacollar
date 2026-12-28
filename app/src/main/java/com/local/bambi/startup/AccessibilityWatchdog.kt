package com.local.bambi.startup

import android.content.Context
import android.database.ContentObserver
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import com.local.bambi.BambiApp
import com.local.bambi.admin.DeviceOwner
import com.local.bambi.data.StartupHealth
import com.local.bambi.immersive.BambiAccessibilityService
import com.local.bambi.immersive.ImmersivePrefs
import com.local.bambi.immersive.LockTerm
import com.local.bambi.immersive.UsageAccess
import com.local.bambi.notify.ReminderNotifier
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 无障碍服务的常态化看门狗（从 BambiApp.onCreate 抽出）。
 *
 * 省电改造（2026-12-28）：不再每 10/30/60 秒轮询系统设置。
 *   - 用户开关无障碍时，系统会改 `ENABLED_ACCESSIBILITY_SERVICES`；
 *     这里用 ContentObserver 监听这个设置项，变了才检查/自动恢复；
 *   - 只在项圈佩戴中 / 锁定期、且授权过 WRITE_SECURE_SETTINGS 时自动恢复；
 *   - 另留 5 分钟一次的兜底检查（覆盖服务被杀但设置没变的情况）；
 *   - 兼容页跳去关闭无障碍期间，[AccessibilityCompatExemption] 生效时不自动恢复，
 *     到豁免截止时再排一次检查。
 */
object AccessibilityWatchdog {

    /** 仅作服务被系统杀掉等“设置没变化”场景的兜底，不再承担主要发现职责。 */
    private const val HEALTH_CHECK_MS = 5 * 60_000L
    private const val STARTUP_DELAY_MS = 6_000L
    private const val SETTINGS_DEBOUNCE_MS = 1_200L

    private val handler = Handler(Looper.getMainLooper())
    private var appCtx: Context? = null
    private var observer: ContentObserver? = null
    private var started = false

    private val checkRunnable = Runnable {
        appCtx?.let { ctx ->
            runCatching { evaluate(ctx) }.onFailure {
                StartupHealth.note("AccessibilityWatchdog.evaluate", it)
            }
        }
    }

    fun start(app: BambiApp, scope: CoroutineScope) {
        appCtx = app.applicationContext
        if (!started) {
            started = true
            runCatching {
                val obs = object : ContentObserver(handler) {
                    override fun onChange(selfChange: Boolean, uri: Uri?) {
                        // 系统在用户点开关时会连续改几个 Secure 项，去抖后再查一次。
                        scheduleCheck(SETTINGS_DEBOUNCE_MS)
                    }
                }
                app.contentResolver.registerContentObserver(
                    Settings.Secure.getUriFor(Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES),
                    false,
                    obs,
                )
                // 有的 ROM 总开关只改 ACCESSIBILITY_ENABLED 而不同时重写服务列表，两个都监听。
                app.contentResolver.registerContentObserver(
                    Settings.Secure.getUriFor(Settings.Secure.ACCESSIBILITY_ENABLED),
                    false,
                    obs,
                )
                observer = obs
            }.onFailure {
                StartupHealth.note("AccessibilityWatchdog.observer", it)
            }
        }
        handler.removeCallbacks(checkRunnable)
        handler.postDelayed(checkRunnable, STARTUP_DELAY_MS)
        scope.launch {
            try {
                while (true) {
                    delay(HEALTH_CHECK_MS)
                    handler.removeCallbacks(checkRunnable)
                    handler.post(checkRunnable)
                }
            } catch (e: CancellationException) {
                throw e
            }
        }
    }

    /**
     * 用户从「敏感应用兼容」页跳去系统无障碍设置前调用：发豁免并安排到点复查。
     * 即使 App 之后被切到后台，豁免也按墙上时间生效。
     */
    fun grantCompatExemption(ctx: Context) {
        val until = AccessibilityCompatExemption.grant(ctx)
        val delayMs = (until - System.currentTimeMillis()).coerceAtLeast(0L) + SETTINGS_DEBOUNCE_MS
        scheduleCheck(delayMs)
    }

    private fun scheduleCheck(delayMs: Long) {
        handler.removeCallbacks(checkRunnable)
        handler.postDelayed(checkRunnable, delayMs.coerceAtLeast(0L))
    }

    private fun evaluate(ctx: Context) {
        // 豁免期：不自动恢复、也不发“无障碍已关闭”的提醒；到截止时再复查。
        val now = System.currentTimeMillis()
        val until = AccessibilityCompatExemption.until(ctx)
        if (AccessibilityCompatExemptionPolicy.isActive(until, now)) {
            scheduleCheck(until - now + SETTINGS_DEBOUNCE_MS)
            return
        }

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
                ReminderNotifier.showA11yOff(ctx)
            }
        }
    }

    /** 闹钟/外部触发的一次立即检查（不依赖 start() 是否已调用）。 */
    fun recheckNow(ctx: Context) {
        val app = ctx.applicationContext
        appCtx = app
        runCatching { evaluate(app) }.onFailure {
            StartupHealth.note("AccessibilityWatchdog.recheckNow", it)
        }
    }
}
