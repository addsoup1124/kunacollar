package com.local.bambi.perm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 「一键补齐」/提醒/相机/定位 的权限提示顺序与去重规则（JVM）。 */
class PermissionFlowTest {

    private fun ok(
        notificationsGranted: Boolean = true,
        bluetoothMissing: Boolean = false,
        locationGranted: Boolean = true,
        exactAlarmOk: Boolean = true,
        batteryOk: Boolean = true,
        overlayOk: Boolean = true,
        writeSettingsOk: Boolean = true,
        dndAccessOk: Boolean = true,
        usageAccessOk: Boolean = true,
        cameraGranted: Boolean = true,
        audioReadGranted: Boolean = true,
        accessibilityOk: Boolean = true,
    ) = PermissionSnapshot(
        notificationsGranted = notificationsGranted,
        bluetoothMissing = bluetoothMissing,
        locationGranted = locationGranted,
        exactAlarmOk = exactAlarmOk,
        batteryOk = batteryOk,
        overlayOk = overlayOk,
        writeSettingsOk = writeSettingsOk,
        dndAccessOk = dndAccessOk,
        usageAccessOk = usageAccessOk,
        cameraGranted = cameraGranted,
        audioReadGranted = audioReadGranted,
        accessibilityOk = accessibilityOk,
    )

    private val allMissing = PermissionSnapshot(
        notificationsGranted = false,
        bluetoothMissing = true,
        locationGranted = false,
        exactAlarmOk = false,
        batteryOk = false,
        overlayOk = false,
        writeSettingsOk = false,
        dndAccessOk = false,
        usageAccessOk = false,
        cameraGranted = false,
        audioReadGranted = false,
    )

    @Test
    fun allMissing_promptsInExactOrderThenDone() {
        val p = PermissionFlowPlanner()
        p.request(PermNeed.ALL)
        val expected = listOf(
            PermissionStep.NOTIFICATIONS,
            PermissionStep.BLUETOOTH,
            PermissionStep.LOCATION,
            PermissionStep.EXACT_ALARM,
            PermissionStep.BATTERY,
            PermissionStep.OVERLAY,
            PermissionStep.WRITE_SETTINGS,
            PermissionStep.DND_ACCESS,
            PermissionStep.USAGE_ACCESS,
            PermissionStep.CAMERA,
            PermissionStep.AUDIO_READ,
        )
        val actual = mutableListOf<PermissionStep>()
        // 每次回调时用同一份快照（用户一直拒绝）：同一轮不能重复弹同一项
        repeat(expected.size + 1) {
            val step = p.next(allMissing)
            if (step == PermissionStep.DONE) return@repeat
            actual.add(step)
        }
        assertEquals(expected, actual)
        assertEquals(PermissionStep.DONE, p.next(allMissing))
        assertNull(p.pending)
    }

    @Test
    fun allGranted_isDoneImmediately() {
        val p = PermissionFlowPlanner()
        p.request(PermNeed.ALL)
        assertEquals(PermissionStep.DONE, p.next(ok()))
        assertNull(p.pending)
    }

    @Test
    fun all_skipsAlreadyGrantedItems() {
        val p = PermissionFlowPlanner()
        p.request(PermNeed.ALL)
        val s = ok(batteryOk = false, cameraGranted = false)
        assertEquals(PermissionStep.BATTERY, p.next(s))
        assertEquals(PermissionStep.CAMERA, p.next(s))
        assertEquals(PermissionStep.DONE, p.next(s))
        assertNull(p.pending)
    }

    @Test
    fun all_bluetoothNotApplicableIsSkipped() {
        val p = PermissionFlowPlanner()
        p.request(PermNeed.ALL)
        val s = ok(locationGranted = false, bluetoothMissing = false)
        assertEquals(PermissionStep.LOCATION, p.next(s))
        assertEquals(PermissionStep.DONE, p.next(s))
    }

    @Test
    fun reminder_promptsNotificationsThenExactAlarmThenBattery() {
        val p = PermissionFlowPlanner()
        p.request(PermNeed.REMINDER)
        val s = ok(notificationsGranted = false, exactAlarmOk = false, batteryOk = false)
        assertEquals(PermissionStep.NOTIFICATIONS, p.next(s))
        assertEquals(PermissionStep.EXACT_ALARM, p.next(s))
        assertEquals(PermissionStep.BATTERY, p.next(s))
        assertEquals(PermissionStep.DONE, p.next(s))
        assertNull(p.pending)
    }

    @Test
    fun reminder_notificationGrantedStartsAtExactAlarm() {
        val p = PermissionFlowPlanner()
        p.request(PermNeed.REMINDER)
        val s = ok(notificationsGranted = true, exactAlarmOk = false, batteryOk = false)
        assertEquals(PermissionStep.EXACT_ALARM, p.next(s))
        assertEquals(PermissionStep.BATTERY, p.next(s))
        assertEquals(PermissionStep.DONE, p.next(s))
    }

    @Test
    fun reminder_onlyBatteryMissing_startsAtBattery() {
        val p = PermissionFlowPlanner()
        p.request(PermNeed.REMINDER)
        val s = ok(batteryOk = false)
        assertEquals(PermissionStep.BATTERY, p.next(s))
        assertEquals(PermissionStep.DONE, p.next(s))
    }

    @Test
    fun reminder_doesNotAskOverlayOrCameraOrAudio() {
        val p = PermissionFlowPlanner()
        p.request(PermNeed.REMINDER)
        val s = ok(
            overlayOk = false,
            writeSettingsOk = false,
            dndAccessOk = false,
            usageAccessOk = false,
            cameraGranted = false,
            audioReadGranted = false,
        )
        assertEquals(PermissionStep.DONE, p.next(s))
    }

    @Test
    fun camera_missingPromptsOnceThenDone() {
        val p = PermissionFlowPlanner()
        p.request(PermNeed.CAMERA)
        val s = ok(cameraGranted = false)
        assertEquals(PermissionStep.CAMERA, p.next(s))
        // 用户拒绝后回调：同一轮不重复弹
        assertEquals(PermissionStep.DONE, p.next(s))
        assertNull(p.pending)
    }

    @Test
    fun camera_grantedIsDoneImmediately() {
        val p = PermissionFlowPlanner()
        p.request(PermNeed.CAMERA)
        assertEquals(PermissionStep.DONE, p.next(ok()))
        assertNull(p.pending)
    }

    @Test
    fun location_missingPromptsOnceThenDone() {
        val p = PermissionFlowPlanner()
        p.request(PermNeed.LOCATION)
        val s = ok(locationGranted = false)
        assertEquals(PermissionStep.LOCATION, p.next(s))
        assertEquals(PermissionStep.DONE, p.next(s))
        assertNull(p.pending)
    }

    @Test
    fun location_grantedIsDoneImmediately() {
        val p = PermissionFlowPlanner()
        p.request(PermNeed.LOCATION)
        assertEquals(PermissionStep.DONE, p.next(ok()))
        assertNull(p.pending)
    }

    @Test
    fun newRequest_clearsAskedHistory() {
        val p = PermissionFlowPlanner()
        val s = ok(cameraGranted = false)
        p.request(PermNeed.ALL)
        assertEquals(PermissionStep.CAMERA, p.next(s))
        // 上一轮的 camera 已问过；重新发起 CAMERA 后必须还能再弹一次
        p.request(PermNeed.CAMERA)
        assertEquals(PermissionStep.CAMERA, p.next(s))
        assertEquals(PermissionStep.DONE, p.next(s))
    }

    @Test
    fun noPendingFlow_returnsDone() {
        val p = PermissionFlowPlanner()
        assertEquals(PermissionStep.DONE, p.next(allMissing))
        assertNull(p.pending)
    }

    @Test
    fun secondCallback_continuesWithNextMissingPermission() {
        val p = PermissionFlowPlanner()
        p.request(PermNeed.ALL)
        val s = ok(cameraGranted = false, audioReadGranted = false)
        // 相机被拒绝 → 回调继续问音频读取，而不是再弹相机
        assertEquals(PermissionStep.CAMERA, p.next(s))
        assertEquals(PermissionStep.AUDIO_READ, p.next(s))
        assertEquals(PermissionStep.DONE, p.next(s))
        assertNull(p.pending)
    }

    @Test
    fun blockApps_promptsAccessibilityThenOverlayThenUsage() {
        val p = PermissionFlowPlanner()
        p.request(PermNeed.BLOCK_APPS)
        val s = ok(accessibilityOk = false, overlayOk = false, usageAccessOk = false, writeSettingsOk = false)
        assertEquals(PermissionStep.ACCESSIBILITY, p.next(s))
        assertEquals(PermissionStep.OVERLAY, p.next(s))
        assertEquals(PermissionStep.USAGE_ACCESS, p.next(s))
        assertEquals(PermissionStep.DONE, p.next(s))
        assertNull(p.pending)
        // 写 Secure 设置权限不是限制应用所需
        assertFalse(PermissionFlowPlanner.ready(PermNeed.BLOCK_APPS, ok(accessibilityOk = false)))
        assertTrue(PermissionFlowPlanner.ready(PermNeed.BLOCK_APPS, ok(writeSettingsOk = false)))
    }

    @Test
    fun lockTerm_promptsAccessibilityOverlayUsageThenWriteSettings() {
        val p = PermissionFlowPlanner()
        p.request(PermNeed.LOCK_TERM)
        val s = ok(accessibilityOk = false, overlayOk = false, usageAccessOk = false, writeSettingsOk = false)
        assertEquals(PermissionStep.ACCESSIBILITY, p.next(s))
        assertEquals(PermissionStep.OVERLAY, p.next(s))
        assertEquals(PermissionStep.USAGE_ACCESS, p.next(s))
        assertEquals(PermissionStep.WRITE_SETTINGS, p.next(s))
        assertEquals(PermissionStep.DONE, p.next(s))
        assertTrue(PermissionFlowPlanner.ready(PermNeed.LOCK_TERM, ok()))
        assertFalse(PermissionFlowPlanner.ready(PermNeed.LOCK_TERM, ok(writeSettingsOk = false)))
        assertFalse(PermissionFlowPlanner.ready(PermNeed.LOCK_TERM, ok(accessibilityOk = false)))
        assertFalse(PermissionFlowPlanner.ready(PermNeed.LOCK_TERM, ok(overlayOk = false)))
    }

    @Test
    fun uniform_requiresOnlyWriteSettings() {
        val p = PermissionFlowPlanner()
        p.request(PermNeed.UNIFORM)
        val s = ok(writeSettingsOk = false, overlayOk = false, accessibilityOk = false)
        assertEquals(PermissionStep.WRITE_SETTINGS, p.next(s))
        assertEquals(PermissionStep.DONE, p.next(s))
        assertFalse(PermissionFlowPlanner.ready(PermNeed.UNIFORM, s))
        assertTrue(PermissionFlowPlanner.ready(PermNeed.UNIFORM, ok(overlayOk = false, accessibilityOk = false)))
    }
}
