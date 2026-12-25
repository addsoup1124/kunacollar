package com.local.bambi.perm

/**
 * 「一次只弹/跳一个」的权限补齐流程（纯逻辑，JVM 可测）。
 *
 * MainActivity 只负责三件事：把系统里的当前权限状态读成 [PermissionSnapshot]、
 * 按 [PermissionStep] 发起对应的系统弹窗/跳转、在回调里再调 [next]。
 * 提示顺序与「同一轮已问过的不再重复弹」的规则都在这里，Android 层不再内嵌这一长串 if。
 */

/** 权限流程的下一步；[DONE] 表示这一轮已结束/没有待办。 */
enum class PermissionStep {
    NOTIFICATIONS,
    BLUETOOTH,
    LOCATION,
    EXACT_ALARM,
    BATTERY,
    OVERLAY,
    WRITE_SETTINGS,
    DND_ACCESS,
    USAGE_ACCESS,
    CAMERA,
    AUDIO_READ,
    ACCESSIBILITY,
    DONE,
}

/**
 * 当前各项权限的授予状态（由 Android 层读取）。
 *
 * `bluetoothMissing` 已包含系统版本判断（Android 12+ 才走蓝牙运行时权限）；
 * 其余字段保持与 Permissions.* 查询结果同义。
 */
data class PermissionSnapshot(
    val notificationsGranted: Boolean,
    val bluetoothMissing: Boolean,
    val locationGranted: Boolean,
    val exactAlarmOk: Boolean,
    val batteryOk: Boolean,
    val overlayOk: Boolean,
    val writeSettingsOk: Boolean,
    val dndAccessOk: Boolean,
    val usageAccessOk: Boolean,
    val cameraGranted: Boolean,
    val audioReadGranted: Boolean,
    /** 无障碍服务是否已启用且已连接（或系统开关已打开）。 */
    val accessibilityOk: Boolean = true,
)

class PermissionFlowPlanner {

    /** 当前这一轮在补哪一组权限；null = 没有进行中的流程。 */
    var pending: PermNeed? = null
        private set

    /** 本轮已经发起过系统弹窗/跳转的项（key 与旧代码的 asked 一致）。 */
    private val asked = mutableSetOf<String>()

    /** 用户新触发一组权限：从这一组的第一个缺项开始，清掉上一轮的已问记录。 */
    fun request(need: PermNeed) {
        pending = need
        asked.clear()
    }

    /**
     * 返回下一步要发起的弹窗/跳转；发起后由 Android 层等用户回来后再次调 [next]。
     * 本轮全部满足/已尝试过时清空 [pending] 并返回 [PermissionStep.DONE]。
     */
    fun next(s: PermissionSnapshot): PermissionStep {
        val need = pending ?: return PermissionStep.DONE
        when (need) {
            PermNeed.ALL -> {
                if (!s.notificationsGranted && asked.add("notif")) return PermissionStep.NOTIFICATIONS
                if (s.bluetoothMissing && asked.add("bt")) return PermissionStep.BLUETOOTH
                if (!s.locationGranted && asked.add("loc")) return PermissionStep.LOCATION
                if (!s.exactAlarmOk && asked.add("exact")) return PermissionStep.EXACT_ALARM
                if (!s.batteryOk && asked.add("battery")) return PermissionStep.BATTERY
                // 下面两项不在提醒那条链路上，但「权限体检」会把它们列出来，
                // 所以「一键补齐」也要一起走完，否则清单里永远有红的、按钮却不管。
                if (!s.overlayOk && asked.add("overlay")) return PermissionStep.OVERLAY
                if (!s.writeSettingsOk && asked.add("writeSettings")) return PermissionStep.WRITE_SETTINGS
                // 勿扰访问 / 使用情况访问没有普通运行时权限框，只能跳系统特殊权限页；
                // 不戴项圈时「补齐权限」也要覆盖它们，否则权限页里永远有红的却点不了。
                if (!s.dndAccessOk && asked.add("dnd")) return PermissionStep.DND_ACCESS
                if (!s.usageAccessOk && asked.add("usage")) return PermissionStep.USAGE_ACCESS
                // 权限体检「锁打卡所需 → 相机」也属于一键补齐的清单，缺了要一起要
                if (!s.cameraGranted && asked.add("camera")) return PermissionStep.CAMERA
                // 旧版（包括早期独立英文包）的提示音可能 leftovers 在公共 Ringtones 里，
                // 需要读音频媒体权限才能看见并还原；放在一键补齐里一起要。
                if (!s.audioReadGranted && asked.add("audioRead")) return PermissionStep.AUDIO_READ
            }
            PermNeed.CAMERA -> {
                if (!s.cameraGranted && asked.add("camera")) return PermissionStep.CAMERA
            }
            PermNeed.LOCATION -> {
                if (!s.locationGranted && asked.add("loc")) return PermissionStep.LOCATION
            }
            PermNeed.REMINDER -> {
                if (!s.notificationsGranted && asked.add("notif")) return PermissionStep.NOTIFICATIONS
                // 没有精确闹钟权限，提醒只能"差不多"到点才响
                if (!s.exactAlarmOk && asked.add("exact")) return PermissionStep.EXACT_ALARM
                // 不加电池白名单，后台容易被杀，闹钟会漏
                if (!s.batteryOk && asked.add("battery")) return PermissionStep.BATTERY
            }
            PermNeed.BLOCK_APPS -> {
                if (!s.accessibilityOk && asked.add("a11y")) return PermissionStep.ACCESSIBILITY
                if (!s.overlayOk && asked.add("overlay")) return PermissionStep.OVERLAY
                if (!s.usageAccessOk && asked.add("usage")) return PermissionStep.USAGE_ACCESS
            }
            PermNeed.LOCK_TERM -> {
                if (!s.accessibilityOk && asked.add("a11y")) return PermissionStep.ACCESSIBILITY
                if (!s.overlayOk && asked.add("overlay")) return PermissionStep.OVERLAY
                if (!s.usageAccessOk && asked.add("usage")) return PermissionStep.USAGE_ACCESS
                if (!s.writeSettingsOk && asked.add("writeSettings")) return PermissionStep.WRITE_SETTINGS
            }
            PermNeed.UNIFORM -> {
                if (!s.writeSettingsOk && asked.add("writeSettings")) return PermissionStep.WRITE_SETTINGS
            }
        }
        pending = null
        return PermissionStep.DONE
    }

    companion object {
        /** 这一组功能当前是否已经满足全部所需权限（纯判定，不改 pending/asked）。 */
        fun ready(need: PermNeed, s: PermissionSnapshot): Boolean = when (need) {
            PermNeed.ALL -> s.notificationsGranted && !s.bluetoothMissing && s.locationGranted &&
                s.exactAlarmOk && s.batteryOk && s.overlayOk && s.writeSettingsOk && s.dndAccessOk &&
                s.usageAccessOk && s.cameraGranted && s.audioReadGranted
            PermNeed.REMINDER -> s.notificationsGranted && s.exactAlarmOk && s.batteryOk
            PermNeed.CAMERA -> s.cameraGranted
            PermNeed.LOCATION -> s.locationGranted
            PermNeed.BLOCK_APPS -> s.accessibilityOk && s.overlayOk && s.usageAccessOk
            PermNeed.LOCK_TERM -> s.accessibilityOk && s.overlayOk && s.usageAccessOk && s.writeSettingsOk
            PermNeed.UNIFORM -> s.writeSettingsOk
        }
    }
}
