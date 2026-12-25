package com.local.bambi.startup

import android.content.Context
import com.local.bambi.BambiApp
import com.local.bambi.admin.DeviceOwner
import com.local.bambi.alarm.PermissionAudit
import com.local.bambi.data.StartupHealth
import com.local.bambi.immersive.ImmersivePrefs
import com.local.bambi.immersive.LockTerm
import com.local.bambi.notify.ReminderNotifier
import com.local.bambi.perm.PermissionHealPolicy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 权限兜底的后台检查：只在需要保持的状态（项圈佩戴/锁定期，或限制应用开启）检查；
 * 只对未明确拒绝、且有系统设置入口的缺失项发静默频道通知，用户点通知直达对应设置页。
 * 不在未真机验证前用 DPM 自动补授；无障碍自动恢复仍由 [AccessibilityWatchdog] 独立闭环。
 */
object PermissionWatchdog {

    private const val PREFS = "perm_heal"
    private const val KEY_LAST_AT = "lastNotifiedAt"
    private const val KEY_LAST_KEYS = "lastKeys"

    fun start(app: BambiApp, scope: CoroutineScope) {
        scope.launch {
            delay(20_000)
            while (true) {
                try {
                    withContext(Dispatchers.IO) { tick(app, System.currentTimeMillis()) }
                } catch (e: CancellationException) {
                    throw e
                } catch (t: Throwable) {
                    StartupHealth.note("PermissionWatchdog.tick", t)
                }
                delay(10 * 60_000L)
            }
        }
    }

    /** 一轮检查（internal 供诊断/测试调用；仍依赖 Android 的 PermissionAudit）。 */
    internal fun tick(ctx: Context, nowMs: Long) {
        val ownerOrTerm = DeviceOwner.isOwner(ctx) || LockTerm.active
        val holdAppsOn = ImmersivePrefs.full(ImmersivePrefs.holdApps)
        if (!PermissionHealPolicy.shouldCheck(ownerOrTerm, holdAppsOn)) return
        val missing = PermissionAudit.check(ctx).filter { item ->
            !item.ok && item.refusedKey != "a11y" && PermissionHealPolicy.isNotifiable(
                group = item.group,
                refused = item.refusedKey != null && item.intent == null,
                hasSettingsIntent = item.intent != null,
                ownerOrTerm = ownerOrTerm,
                holdAppsOn = holdAppsOn,
            )
        }
        if (missing.isEmpty()) return
        val keys = missing.map { it.refusedKey ?: it.title }.toSet()
        val sp = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val lastAt = sp.getLong(KEY_LAST_AT, 0L)
        val lastKeys = sp.getStringSet(KEY_LAST_KEYS, emptySet())?.toSet() ?: emptySet()
        if (!PermissionHealPolicy.shouldNotify(nowMs, lastAt, keys, lastKeys)) return
        val names = missing.take(5).map { it.title }
        ReminderNotifier.showPermissionsNeeded(ctx, names, missing.firstNotNullOfOrNull { it.intent })
        sp.edit().putLong(KEY_LAST_AT, nowMs).putStringSet(KEY_LAST_KEYS, keys).apply()
    }
}
