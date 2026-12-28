package com.local.bambi.perm

import android.content.Context
import com.local.bambi.immersive.BambiAccessibilityService
import com.local.bambi.immersive.Coyote
import com.local.bambi.immersive.UsageAccess
import com.local.bambi.map.LocationSource

/**
 * 功能开关前的权限门控（Android 层）。
 *
 * 规则：缺权限时**不把功能开关置为已开启**，而是拉起该功能需要的第一项系统设置页；
 * 若当前是设备所有者且已有 WRITE_SECURE_SETTINGS，无障碍先尝试自动写回（与看门狗同口径）。
 * 其余高级权限（悬浮窗/修改系统声音/使用情况/勿扰）普通 App 无法自授，一律引导到系统页由用户决定。
 */
object FeaturePermissionGate {

    fun snapshot(ctx: Context): PermissionSnapshot {
        runCatching { BambiAccessibilityService.refreshEnabled(ctx) }
        val nm = ctx.getSystemService(android.app.NotificationManager::class.java)
        return PermissionSnapshot(
            notificationsGranted = Permissions.notificationsGranted(ctx),
            bluetoothMissing = android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S &&
                !Coyote.hasPermissions(ctx),
            locationGranted = LocationSource.anyPermission(ctx),
            exactAlarmOk = Permissions.exactAlarmOk(ctx),
            batteryOk = Permissions.batteryOk(ctx),
            overlayOk = Permissions.overlayOk(ctx),
            writeSettingsOk = Permissions.writeSettingsOk(ctx),
            dndAccessOk = nm?.isNotificationPolicyAccessGranted == true,
            usageAccessOk = UsageAccess.granted(ctx),
            cameraGranted = Permissions.cameraGranted(ctx),
            audioReadGranted = Permissions.audioReadGranted(ctx),
            accessibilityOk = BambiAccessibilityService.usable() || BambiAccessibilityService.enabled(),
        )
    }

    /**
     * 返回 true 表示权限已齐全，可以打开功能；false 表示已调用 [onNeedPermission] 去拉起流程，
     * 调用方应保持功能关闭。
     */
    fun ensureOrRequest(ctx: Context, need: PermNeed, onNeedPermission: (PermNeed) -> Unit): Boolean {
        if (need == PermNeed.BLOCK_APPS || need == PermNeed.LOCK_TERM) {
            // 佩戴/高权限身份：无障碍已被授予写 Secure 设置时先尝试自动写回，减少用户操作。
            // 但敏感应用兼容页给出的豁免期内不能自动写回——用户正要去用银行/支付 App。
            if (!BambiAccessibilityService.usable() && !BambiAccessibilityService.enabled() &&
                BambiAccessibilityService.hasWriteSecurePermission(ctx) &&
                !com.local.bambi.startup.AccessibilityCompatExemption.isActive(ctx)
            ) {
                runCatching { BambiAccessibilityService.reenableWithGrantedPermission(ctx) }
            }
        }
        if (PermissionFlowPlanner.ready(need, snapshot(ctx))) return true
        onNeedPermission(need)
        return false
    }
}
