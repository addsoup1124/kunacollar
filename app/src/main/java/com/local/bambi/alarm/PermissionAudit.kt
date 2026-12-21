package com.local.bambi.alarm

import com.local.bambi.R

import android.app.AlarmManager
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.core.content.ContextCompat

/**
 * 权限体检。闹钟在这几个权限上任何一项没给都可能"不响"，
 * 所以每一行都给一个能直接跳过去的 Intent。
 */
object PermissionAudit {

    data class Item(
        val title: String,
        val ok: Boolean,
        val detail: String,
        val actionLabel: String?,
        val intent: Intent?,
        /** 稳定的内部标识，用来记"用户拒绝过"。**不要**拿界面文案当主键。 */
        val refusedKey: String? = null,
        /** 界面分组：remind / control。只在设置页分组显示用，不影响判定。 */
        val group: String = "control",
    )

    /** 权限体检结果，按界面分组顺序返回（提醒所需 → 接管所需 → 锁打卡所需）。 */
    fun check(ctx: Context): List<Item> = buildList {
        addAll(
            listOf(notifications(ctx), exactAlarm(ctx), battery(ctx), fullScreen(ctx))
                .map { it.copy(group = "remind") },
        )
        addAll(
            listOf(dnd(ctx), writeSettings(ctx), accessibility(ctx), overlay(ctx), usageAccess(ctx))
                .map { it.copy(group = "control") },
        )
        addAll(
            listOf(camera(ctx))
                .map { it.copy(group = "lock") },
        )
    }

    // ---------------- 制服铃声需要的那两项 ----------------

    private const val SP = "perm_audit"

    /**
     * 「已经问过但被拒」记在这里。
     *
     * 为什么需要记：WRITE_SETTINGS 是特殊权限，跳设置页一次只能问一次；
     * 如果玩家明确拒绝过，就不该每次进设置页都弹一遍 —— 那是骚扰。
     * 记下来之后，体检面板上仍然显示"未授权"，但把「去开启」按钮收起来，
     * 只留一句说明。玩家想改自己去系统设置里解。
     */
    private fun refused(ctx: Context, key: String): Boolean =
        ctx.getSharedPreferences(SP, Context.MODE_PRIVATE).getBoolean(key, false)

    fun markRefused(ctx: Context, key: String) {
        ctx.getSharedPreferences(SP, Context.MODE_PRIVATE).edit().putBoolean(key, true).apply()
    }

    fun clearRefused(ctx: Context, key: String) {
        ctx.getSharedPreferences(SP, Context.MODE_PRIVATE).edit().remove(key).apply()
    }

    /** 改系统铃声 / 通知音需要它。没给的话「手机制服」的铃声部分会静默失效。 */
    private fun writeSettings(ctx: Context): Item {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        // canWrite 才是关键；勿扰访问是另一回事（QuietHour 用），这里不能拿它凑数。
        val ok = runCatching { Settings.System.canWrite(ctx) }.getOrDefault(false)
        if (ok) {
            clearRefused(ctx, "writeSettings")
            return Item(com.local.bambi.i18n.L.s(R.string.pg_write_settings), true, com.local.bambi.i18n.L.s(R.string.pg_granted), null, null)
        }
        val denied = refused(ctx, "writeSettings")
        val intent = Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS)
            .setData(Uri.fromParts("package", ctx.packageName, null))
        return Item(
            com.local.bambi.i18n.L.s(R.string.pg_write_settings),
            false,
            if (denied) com.local.bambi.i18n.L.s(R.string.pg_ws_denied)
            else com.local.bambi.i18n.L.s(R.string.pg_ws_desc),
            if (denied) null else com.local.bambi.i18n.L.s(R.string.pg_enable),
            if (denied) null else intent,
            refusedKey = "writeSettings",
        )
    }

    /**
     * 「显示在其他应用的上层」。
     *
     * 拦截页需要从无障碍服务里启动 Activity，而无障碍服务在 Android 10+ 不算"前台"，
     * 后台启动会被系统拦掉；持有 SYSTEM_ALERT_WINDOW 是官方豁免项之一。
     * 没给的话拦截页弹不出来，只能把玩家退回桌面（同时发通知说明原因）。
     */
    private fun overlay(ctx: Context): Item {
        val ok = runCatching { Settings.canDrawOverlays(ctx) }.getOrDefault(false)
        if (ok) {
            clearRefused(ctx, "overlay")
            return Item(com.local.bambi.i18n.L.s(R.string.pg_overlay), true, com.local.bambi.i18n.L.s(R.string.pg_granted), null, null)
        }
        val denied = refused(ctx, "overlay")
        return Item(
            com.local.bambi.i18n.L.s(R.string.pg_overlay),
            false,
            if (denied) com.local.bambi.i18n.L.s(R.string.pg_ov_denied)
            else com.local.bambi.i18n.L.s(R.string.pg_ov_desc),
            if (denied) null else com.local.bambi.i18n.L.s(R.string.pg_enable),
            if (denied) null else Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.fromParts("package", ctx.packageName, null),
            ),
            refusedKey = "overlay",
        )
    }


    /** 无障碍是「限制应用」的唯一开关方式：系统不允许 App 自己开，只能把人送到详情页。 */
    private fun accessibility(ctx: Context): Item {
        val on = com.local.bambi.immersive.BambiAccessibilityService.enabled()
        val live = com.local.bambi.immersive.BambiAccessibilityService.usable()
        val ok = on && live
        return Item(
            com.local.bambi.i18n.L.s(R.string.pg_a11y), ok,
            if (ok) com.local.bambi.i18n.L.s(R.string.pg_granted)
            else com.local.bambi.i18n.L.s(R.string.pg_a11y_desc),
            if (ok) null else com.local.bambi.i18n.L.s(R.string.pg_enable),
            if (ok) null else com.local.bambi.immersive.BambiAccessibilityService.settingsIntent(ctx),
            refusedKey = "a11y",
        )
    }

    private fun usageAccess(ctx: Context): Item {
        val ok = com.local.bambi.immersive.UsageAccess.granted(ctx)
        return Item(
            com.local.bambi.i18n.L.s(R.string.pg_usage), ok,
            if (ok) com.local.bambi.i18n.L.s(R.string.pg_granted)
            else com.local.bambi.i18n.L.s(R.string.pg_usage_desc),
            if (ok) null else com.local.bambi.i18n.L.s(R.string.pg_enable),
            if (ok) null else com.local.bambi.immersive.UsageAccess.settingsIntent(),
        )
    }

    private fun notifications(ctx: Context): Item {
        val granted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(ctx, android.Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
        } else true

        val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, ctx.packageName)
        } else null

        return Item(
            com.local.bambi.i18n.L.s(R.string.pg_notif), granted,
            if (granted) com.local.bambi.i18n.L.s(R.string.pg_granted) else com.local.bambi.i18n.L.s(R.string.pg_notif_desc),
            if (granted) null else com.local.bambi.i18n.L.s(R.string.pg_enable), intent
        )
    }

    private fun exactAlarm(ctx: Context): Item {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            return Item(com.local.bambi.i18n.L.s(R.string.pg_alarm), true, com.local.bambi.i18n.L.s(R.string.pg_alarm_low), null, null)
        }
        val am = ctx.getSystemService(AlarmManager::class.java)
        val ok = am?.canScheduleExactAlarms() ?: false
        val intent = Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM)
            .setData(Uri.fromParts("package", ctx.packageName, null))
        return Item(
            com.local.bambi.i18n.L.s(R.string.pg_alarm), ok,
            if (ok) com.local.bambi.i18n.L.s(R.string.pg_granted) else com.local.bambi.i18n.L.s(R.string.pg_alarm_desc),
            if (ok) null else com.local.bambi.i18n.L.s(R.string.pg_allow), intent
        )
    }

    private fun battery(ctx: Context): Item {
        val pm = ctx.getSystemService(PowerManager::class.java)
        val ok = pm?.isIgnoringBatteryOptimizations(ctx.packageName) ?: false
        val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
            .setData(Uri.fromParts("package", ctx.packageName, null))
        return Item(
            com.local.bambi.i18n.L.s(R.string.pg_battery), ok,
            if (ok) com.local.bambi.i18n.L.s(R.string.pg_battery_ok) else com.local.bambi.i18n.L.s(R.string.pg_battery_desc),
            if (ok) null else com.local.bambi.i18n.L.s(R.string.pg_open_settings), intent
        )
    }

    /**
     * 「勿扰访问」。**支配档的「静音通知」就是靠它实现的**（`QuietHour` 会调
     * `setInterruptionFilter`，把手机切到优先级勿扰），所以它属于必需项。
     *
     * 这里以前删过一条，理由是"这个 App 从头到尾没调用过 setInterruptionFilter"——
     * 那是 QuietHour 还不存在时的结论，现在不成立了。没这个权限时开关点了完全没反应，
     * 而玩家不会知道差在这一项。
     *
     * manifest 里 `ACCESS_NOTIFICATION_POLICY` 是声明过的，所以系统那个「勿扰访问」
     * 列表里能看到本 App，跳过去不是死页面。
     */
    private fun dnd(ctx: Context): Item {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        val ok = runCatching { nm?.isNotificationPolicyAccessGranted == true }.getOrDefault(false)
        return Item(
            com.local.bambi.i18n.L.s(R.string.pg_dnd), ok,
            if (ok) com.local.bambi.i18n.L.s(R.string.pg_granted)
            else com.local.bambi.i18n.L.s(R.string.pg_dnd_desc),
            if (ok) null else com.local.bambi.i18n.L.s(R.string.pg_allow),
            if (ok) null else Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS),
            refusedKey = "dnd",
        )
    }

    private fun fullScreen(ctx: Context): Item {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            return Item(com.local.bambi.i18n.L.s(R.string.pg_fullscreen), true, com.local.bambi.i18n.L.s(R.string.pg_fs_low), null, null)
        }
        val nm = ctx.getSystemService(NotificationManager::class.java)
        val ok = nm?.canUseFullScreenIntent() ?: false
        val intent = Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT)
            .setData(Uri.fromParts("package", ctx.packageName, null))
        return Item(
            com.local.bambi.i18n.L.s(R.string.pg_fullscreen), ok,
            if (ok) com.local.bambi.i18n.L.s(R.string.pg_granted) else com.local.bambi.i18n.L.s(R.string.pg_fs_desc),
            if (ok) null else com.local.bambi.i18n.L.s(R.string.pg_allow), intent
        )
    }

    /**
     * 「锁打卡」拍照验证需要相机。未授权时锁打卡页仍可从相册选 1 小时内的照片。
     * 运行时权限：点击「允许」由界面直接弹系统授权框，不走 Intent。
     */
    private fun camera(ctx: Context): Item {
        val ok = com.local.bambi.perm.Permissions.cameraGranted(ctx)
        return Item(
            com.local.bambi.i18n.L.s(R.string.pg_camera), ok,
            if (ok) com.local.bambi.i18n.L.s(R.string.pg_granted)
            else com.local.bambi.i18n.L.s(R.string.pg_camera_desc),
            if (ok) null else com.local.bambi.i18n.L.s(R.string.pg_allow),
            null,
            refusedKey = "camera",
        )
    }

    /** 自启动管理各厂商实现不同，没有标准 Intent，只能提示用户去系统设置中开启 */
    fun autostartHint(): String =
        com.local.bambi.i18n.L.s(R.string.pg_vendor1) +
            com.local.bambi.i18n.L.s(R.string.pg_vendor2) +
            com.local.bambi.i18n.L.s(R.string.pg_vendor3)
}
