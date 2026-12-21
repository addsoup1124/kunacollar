package com.local.bambi.admin

import android.app.admin.DeviceAdminReceiver

/**
 * 设备管理员 / 设备所有者接收器。
 *
 * 只用于「防卸载」开关：设备所有者身份由外部（本机无线 ADB 或电脑 ADB）通过
 * `dpm set-device-owner --user 0 com.local.bambi/com.local.bambi.admin.BambiDeviceAdminReceiver`
 * 授予；授予后在 [DeviceOwner] 里调 `setUninstallBlocked`。
 */
class BambiDeviceAdminReceiver : DeviceAdminReceiver()
