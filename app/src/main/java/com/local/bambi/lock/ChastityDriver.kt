package com.local.bambi.lock

enum class DriverStatus { LOCKED, UNLOCKED, UNKNOWN }

/**
 * 锁驱动接口。
 *
 * 现在只有一个实现（SoftLockDriver，纯软件计时）。
 * 以后接实体锁，只要新写一个实现，上层的 ChastityEngine / UI 一行都不用改。
 */
interface ChastityDriver {

    val id: String

    /** 界面上的显示名，例如「软件锁」/「BLE 锁 (AA:BB:...)」 */
    val displayName: String

    suspend fun lock(): Boolean

    suspend fun unlock(): Boolean

    suspend fun status(): DriverStatus

    /** 电量。软件锁恒为 null。 */
    suspend fun battery(): Int?

    /** 这个驱动是否真的能控制物理状态 */
    val controlsHardware: Boolean get() = false
}

/**
 * BLE 智能锁的设备配置。
 *
 * 各品牌 GATT 的 service / characteristic UUID 和开锁指令都不一样，
 * 用 nRF Connect 抓一次包，把这里填上就行。模板可以导入导出。
 */
@androidx.annotation.Keep
data class DeviceProfile(
    val name: String = "",
    val mac: String = "",
    val serviceUuid: String = "",
    val commandCharUuid: String = "",
    val lockPayloadHex: String = "",
    val unlockPayloadHex: String = "",
    val statusCharUuid: String? = null,
    val batteryCharUuid: String? = null,
)
