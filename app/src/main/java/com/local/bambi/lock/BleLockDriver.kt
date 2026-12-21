package com.local.bambi.lock

import android.content.Context

/**
 * 预留给后续的 BLE 实体锁。现在只有壳。
 *
 * 接硬件时要做的三件事：
 *   1. 用 nRF Connect 抓一次上锁/解锁指令，把 UUID 和指令字节填进 DeviceProfile
 *   2. 实现下面四个 suspend 方法（BluetoothGatt 读写特征值）
 *   3. 断连 30 秒自动重连 + 连续 3 次失败就通知用户手动处理
 *
 * ⚠️ 接实体锁之前请务必确认：**保留物理备用钥匙，App 永远不能是唯一开锁途径。**
 */
class BleLockDriver(
    private val ctx: Context,
    private val profile: DeviceProfile,
) : ChastityDriver {

    override val id: String = "ble:${profile.mac}"

    override val displayName: String =
        if (profile.name.isBlank()) "BLE 锁 (${profile.mac})" else "${profile.name} (${profile.mac})"

    override val controlsHardware: Boolean = true

    override suspend fun lock(): Boolean =
        TODO("等待 ${profile.name.ifBlank { "设备" }} 的 GATT 配置：serviceUuid / commandCharUuid / lockPayloadHex")

    override suspend fun unlock(): Boolean =
        TODO("等待 ${profile.name.ifBlank { "设备" }} 的 GATT 配置：unlockPayloadHex")

    override suspend fun status(): DriverStatus =
        TODO("等待 statusCharUuid")

    override suspend fun battery(): Int? =
        TODO("等待 batteryCharUuid")
}
