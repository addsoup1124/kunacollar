package com.local.bambi.perm

import android.app.AlarmManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.core.content.ContextCompat

/** 用到哪个功能，就按那一组权限去要 */
enum class PermNeed {
    /** 开提醒：通知 + 精确闹钟 + 电池白名单，缺一个闹钟就可能不响 */
    REMINDER,

    /** 地图定位 */
    LOCATION,

    /** 锁打卡拍照 */
    CAMERA,

    /**
     * 一把全要：打开 App / 点「一键补齐」时按顺序把缺的都弹一遍。
     *
     * 通知 / 蓝牙 / 定位是运行时权限，直接弹系统框；
     * 精确闹钟和电池白名单没有运行时弹窗，但系统给了"请求页"，同样是跳过去点一下允许 —— 
     * 不需要用户自己去设置里一层层翻。
     */
    ALL,

    /** 限制应用：无障碍（识别/拦截）+ 悬浮窗（后台弹出拦截页）+ 使用情况访问（前台识别兜底） */
    BLOCK_APPS,

    /** 锁定期：限制应用所需 + 修改系统声音（手机制服铃声） */
    LOCK_TERM,

    /** 手机制服：修改系统声音（切铃声）；壁纸本身不需要运行时权限 */
    UNIFORM,
}

/**
 * 权限状态查询与跳转 Intent。
 *
 * 之前这些只出现在设置页的"权限体检"清单里 —— 相当于把系统设置的活儿
 * 转嫁给用户，他得自己一条条点。现在改成在**触发点上自动按顺序要**：
 * 开提醒时、下载音频时，弹窗该弹的弹，跳转该跳的跳。
 */
object Permissions {

    fun notificationsGranted(ctx: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(
                ctx, android.Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED

    fun exactAlarmOk(ctx: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
        return ctx.getSystemService(AlarmManager::class.java)?.canScheduleExactAlarms() ?: true
    }

    fun batteryOk(ctx: Context): Boolean =
        ctx.getSystemService(PowerManager::class.java)
            ?.isIgnoringBatteryOptimizations(ctx.packageName) ?: true

    fun exactAlarmIntent(ctx: Context): Intent =
        Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM)
            .setData(Uri.fromParts("package", ctx.packageName, null))

    fun batteryIntent(ctx: Context): Intent =
        Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
            .setData(Uri.fromParts("package", ctx.packageName, null))

    fun appNotificationIntent(ctx: Context): Intent =
        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, ctx.packageName)

    // ---------------- 全控档要的两项特殊权限 ----------------
    //
    // 这两项没有运行时弹窗，只能跳到系统页点一下。但"跳过去"这一步可以由 App 做，
    // 不该让玩家自己去设置里一层层翻，所以也放进「一键补齐」的顺序里。

    /**
     * 「显示在其他应用的上层」。
     *
     * 「限制应用」的拦截页要从无障碍服务里弹出来，而无障碍服务在 Android 10+ 不算"前台"，
     * 后台启动 Activity 会被系统拦掉；持有这项权限是官方豁免项。小米还要另开
     * 「后台弹出界面」，见 [autostartHint]。
     */
    fun overlayOk(ctx: Context): Boolean =
        runCatching { Settings.canDrawOverlays(ctx) }.getOrDefault(false)

    fun overlayIntent(ctx: Context): Intent =
        Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION)
            .setData(Uri.fromParts("package", ctx.packageName, null))

    /** 「修改系统声音」：手机制服切系统铃声要用。 */
    fun writeSettingsOk(ctx: Context): Boolean =
        runCatching { Settings.System.canWrite(ctx) }.getOrDefault(false)

    fun writeSettingsIntent(ctx: Context): Intent =
        Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS)
            .setData(Uri.fromParts("package", ctx.packageName, null))

    /** 锁打卡「拍照验证」需要相机权限；未授权时只能从相册选 1 小时内的照片。 */
    fun cameraGranted(ctx: Context): Boolean =
        ContextCompat.checkSelfPermission(ctx, android.Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED

    /** 读取全部音频媒体：用来发现/清理旧版或早期英文包留下的 bambi-* 系统铃声。 */
    fun audioReadGranted(ctx: Context): Boolean {
        val perm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            android.Manifest.permission.READ_MEDIA_AUDIO
        } else {
            android.Manifest.permission.READ_EXTERNAL_STORAGE
        }
        return ContextCompat.checkSelfPermission(ctx, perm) == PackageManager.PERMISSION_GRANTED
    }
}
