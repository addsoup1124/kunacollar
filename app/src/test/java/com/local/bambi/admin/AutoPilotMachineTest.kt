package com.local.bambi.admin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * AutoPilot 状态机纯转移测试（JVM）：不依赖 Android 节点、手势、线程。
 * 假屏幕 [FakeUi] 只回放「当前屏幕上能找到什么」，并记录机器发出的点按/滑动/日志。
 */
class AutoPilotMachineTest {

    private class FakeUi : AutoPilotUi<String> {
        var allow: String? = null
        var wireless: String? = null
        var pair: String? = null
        var marker: String? = null
        var build: String? = null
        var specs: String? = null
        var devTop: String? = null
        var usbDebug: AutoPilotToggle<String>? = null
        var usbSecurity: AutoPilotToggle<String>? = null
        var firstSwitch: AutoPilotToggle<String>? = null
        var code: String? = null
        var sig: String = ""
        var scrollResult: Boolean = true

        val taps = mutableListOf<String>()
        val tapStages = mutableListOf<AutoPilotStage>()
        val scrolls = mutableListOf<Boolean>()
        val logs = mutableListOf<String>()

        override fun allowButton(): String? = allow
        override fun wirelessEntry(): String? = wireless
        override fun pairEntry(): String? = pair
        override fun wirelessMarker(): String? = marker
        override fun buildLabel(): String? = build
        override fun specsLabel(): String? = specs
        override fun devTopLabel(): String? = devTop
        override fun usbDebugToggle(): AutoPilotToggle<String>? = usbDebug
        override fun usbSecurityToggle(): AutoPilotToggle<String>? = usbSecurity
        override fun firstSwitch(): AutoPilotToggle<String>? = firstSwitch
        override fun pairingCode(): String? = code
        override fun signature(): String = sig
        override fun tap(node: String, atStage: AutoPilotStage) {
            taps.add(node)
            tapStages.add(atStage)
        }
        override fun scroll(forward: Boolean): Boolean {
            scrolls.add(forward)
            return scrollResult
        }
        override fun logInfo(message: String) {
            logs.add(message)
        }
    }

    // ---------------- 生命周期 / 超时 ----------------

    @Test
    fun beginAuto_choosesDevListOrDevWaitByDeveloperOptions() {
        val a = AutoPilotMachine()
        a.beginAuto(devOptionsEnabled = false, now = 1_000L)
        assertTrue(a.running)
        assertEquals(AutoPilotStage.DEV_WAIT, a.stage)
        assertEquals(AutoPilotMachine.TIMEOUT_MS, 180_000L)

        val b = AutoPilotMachine()
        b.beginAuto(devOptionsEnabled = true, now = 1_000L)
        assertTrue(b.running)
        assertEquals(AutoPilotStage.DEV_LIST, b.stage)
    }

    @Test
    fun beginManual_startsWaitingForPairingCode() {
        val m = AutoPilotMachine()
        m.beginManual(now = 5_000L)
        assertTrue(m.running)
        assertEquals(AutoPilotStage.PAIRING_WAIT, m.stage)
        assertEquals(ActivationStage.PAIRING_TIMEOUT, m.timeoutStage())
    }

    @Test
    fun watchdog_timeoutUsesStageSpecificFailureCode() {
        val nav = AutoPilotMachine()
        nav.beginAuto(devOptionsEnabled = false, now = 0L)
        assertEquals(
            AutoPilotWatchdogDecision.Fail("timeout", ActivationStage.NAV_TIMEOUT),
            nav.watchdog(now = 180_001L, manual = false, accessibilityConnected = true),
        )

        val pairing = AutoPilotMachine()
        pairing.beginCode(now = 0L)
        assertEquals(ActivationStage.TIMEOUT, pairing.timeoutStage())
        assertEquals(
            AutoPilotWatchdogDecision.Fail("timeout", ActivationStage.TIMEOUT),
            pairing.watchdog(now = 180_001L, manual = false, accessibilityConnected = true),
        )

        val manual = AutoPilotMachine()
        manual.beginManual(now = 0L)
        // 手动配对允许 300s：180s 时不该超时，300s 后才失败，且码是 PAIRING_TIMEOUT
        assertEquals(
            AutoPilotWatchdogDecision.Continue,
            manual.watchdog(now = 180_001L, manual = true, accessibilityConnected = true),
        )
        assertEquals(
            AutoPilotWatchdogDecision.Fail("timeout", ActivationStage.PAIRING_TIMEOUT),
            manual.watchdog(now = 300_001L, manual = true, accessibilityConnected = true),
        )
    }

    @Test
    fun watchdog_accessibilityDisconnectFailsOnlyAfterGraceAndOnlyInTickStages() {
        val m = AutoPilotMachine()
        m.beginAuto(devOptionsEnabled = true, now = 0L)
        assertEquals(
            AutoPilotWatchdogDecision.Continue,
            m.watchdog(now = 1_000L, manual = false, accessibilityConnected = false),
        )
        // 断连计时从 1000 开始；到 6000 恰好 5000ms，还不超过；6001 才失败
        assertEquals(
            AutoPilotWatchdogDecision.Continue,
            m.watchdog(now = 6_000L, manual = false, accessibilityConnected = false),
        )
        assertEquals(
            AutoPilotWatchdogDecision.Fail(
                "accessibility service disconnected",
                ActivationStage.A11Y_DISCONNECTED,
            ),
            m.watchdog(now = 6_001L, manual = false, accessibilityConnected = false),
        )

        // 中途恢复会清零断连计时
        val m2 = AutoPilotMachine()
        m2.beginAuto(devOptionsEnabled = true, now = 0L)
        m2.watchdog(now = 1_000L, manual = false, accessibilityConnected = false)
        m2.watchdog(now = 2_000L, manual = false, accessibilityConnected = true)
        assertEquals(
            AutoPilotWatchdogDecision.Continue,
            m2.watchdog(now = 3_000L, manual = false, accessibilityConnected = false),
        )
        assertEquals(
            AutoPilotWatchdogDecision.Fail(
                "accessibility service disconnected",
                ActivationStage.A11Y_DISCONNECTED,
            ),
            m2.watchdog(now = 8_001L, manual = false, accessibilityConnected = false),
        )

        // 后台激活阶段不看无障碍连接
        val act = AutoPilotMachine()
        act.beginShizuku(now = 0L)
        assertEquals(
            AutoPilotWatchdogDecision.Continue,
            act.watchdog(now = 60_000L, manual = false, accessibilityConnected = false),
        )
    }

    @Test
    fun gate_skipsWhenBusyPairingDoneOrActionGap() {
        val m = AutoPilotMachine()
        m.beginAuto(devOptionsEnabled = true, now = 0L)
        assertEquals(AutoPilotGate.SKIP, m.gate(now = 100L, manual = false))
        assertEquals(AutoPilotGate.RUN, m.gate(now = 650L, manual = false))
        assertEquals(AutoPilotGate.TIMEOUT, m.gate(now = 180_001L, manual = false))

        val code = AutoPilotMachine()
        code.beginCode(now = 0L)
        assertEquals(AutoPilotGate.SKIP, code.gate(now = 10_000L, manual = false))

        val done = AutoPilotMachine()
        done.beginAuto(devOptionsEnabled = true, now = 0L)
        done.doneState()
        assertFalse(done.running)
        assertEquals(AutoPilotStage.DONE, done.stage)
        assertEquals(AutoPilotGate.SKIP, done.gate(now = 10_000L, manual = false))
        assertEquals(
            AutoPilotWatchdogDecision.Idle,
            done.watchdog(now = 10_000L, manual = false, accessibilityConnected = false),
        )

        val failed = AutoPilotMachine()
        failed.beginAuto(devOptionsEnabled = true, now = 0L)
        failed.failState()
        assertEquals(AutoPilotStage.FAILED, failed.stage)
        assertFalse(failed.running)
        assertFalse(failed.busy)
    }

    @Test
    fun reset_goesBackToIdleAndStopsGate() {
        val m = AutoPilotMachine()
        m.beginAuto(devOptionsEnabled = true, now = 0L)
        m.reset()
        assertEquals(AutoPilotStage.IDLE, m.stage)
        assertFalse(m.running)
        assertFalse(m.busy)
        assertEquals(AutoPilotGate.SKIP, m.gate(now = 10_000L, manual = false))
    }

    @Test
    fun ownWindow_cooldownThenReopensDependingOnStage() {
        val m = AutoPilotMachine()
        m.beginAuto(devOptionsEnabled = false, now = 0L) // lastOpenAt = 0
        assertEquals(AutoPilotOwnWindowDecision.Cooldown, m.onOwnWindow(now = 1_200L))
        assertEquals(AutoPilotOwnWindowDecision.OpenDeviceInfo, m.onOwnWindow(now = 1_201L))
        assertEquals(AutoPilotStage.DEV_WAIT, m.stage)

        val list = AutoPilotMachine()
        list.beginAuto(devOptionsEnabled = true, now = 0L) // lastOpenAt = 0
        assertEquals(AutoPilotOwnWindowDecision.OpenDevOptions, list.onOwnWindow(now = 2_000L))
        assertEquals(AutoPilotStage.DEV_LIST, list.stage)
        // 刚重新打开过，1.2 秒内不再重复
        assertEquals(AutoPilotOwnWindowDecision.Cooldown, list.onOwnWindow(now = 2_500L))

        // 后台阶段不重新打开设置页，但仍记录动作时间（返回 None）
        val busy = AutoPilotMachine()
        busy.beginShizuku(now = 0L)
        assertEquals(AutoPilotOwnWindowDecision.None, busy.onOwnWindow(now = 2_000L))
    }

    // ---------------- 开发者选项 ----------------

    @Test
    fun devWait_buildNumberNeedsSevenTapsThenMovesToDevList() {
        val m = AutoPilotMachine()
        m.beginAuto(devOptionsEnabled = false, now = 0L)
        val ui = FakeUi().apply { build = "build" }
        var last: AutoPilotEffect = AutoPilotEffect.None
        for (i in 1..7) {
            last = m.stepDevWait(ui, now = i * 1_000L)
            if (i < 7) {
                assertEquals(AutoPilotStage.DEV_WAIT, m.stage)
                assertEquals(AutoPilotEffect.None, last)
            }
        }
        assertEquals(7, ui.taps.size)
        assertTrue(ui.taps.all { it == "build" })
        assertTrue(ui.tapStages.all { it == AutoPilotStage.DEV_WAIT })
        assertEquals(AutoPilotStage.DEV_LIST, m.stage)
        assertEquals(AutoPilotEffect.OpenDevOptions(450L), last)
        assertTrue(ui.logs.contains("tap build number 7"))
    }

    @Test
    fun devWait_allowDialogTapsThenSwitchesToDevList() {
        val m = AutoPilotMachine()
        m.beginAuto(devOptionsEnabled = false, now = 0L)
        val ui = FakeUi().apply { allow = "allow" }
        val effect = m.stepDevWait(ui, now = 1_000L)
        assertEquals(listOf("allow"), ui.taps)
        // 日志里的阶段应是点按发生时的阶段（还没切到 DEV_LIST）
        assertEquals(listOf(AutoPilotStage.DEV_WAIT), ui.tapStages)
        assertEquals(AutoPilotEffect.OpenDevOptions(450L), effect)
        assertEquals(AutoPilotStage.DEV_LIST, m.stage)
    }

    @Test
    fun devWait_alreadyOnDevOptionsPageMovesOnWithoutTap() {
        val m = AutoPilotMachine()
        m.beginAuto(devOptionsEnabled = false, now = 0L)
        val ui = FakeUi().apply {
            wireless = "wireless"
            pair = null
        }
        assertEquals(AutoPilotEffect.None, m.stepDevWait(ui, now = 1_000L))
        assertEquals(AutoPilotStage.DEV_LIST, m.stage)
        assertTrue(ui.taps.isEmpty())
    }

    @Test
    fun devWait_specsEntryTapsAndScrollsWhenNothingFound() {
        val m = AutoPilotMachine()
        m.beginAuto(devOptionsEnabled = false, now = 0L)
        val ui = FakeUi().apply { specs = "specs" }
        assertEquals(AutoPilotEffect.None, m.stepDevWait(ui, now = 1_000L))
        assertEquals(listOf("specs"), ui.taps)
        assertEquals(AutoPilotStage.DEV_WAIT, m.stage)

        val ui2 = FakeUi().apply { scrollResult = true }
        val m2 = AutoPilotMachine()
        m2.beginAuto(devOptionsEnabled = false, now = 0L)
        assertEquals(AutoPilotEffect.None, m2.stepDevWait(ui2, now = 1_000L))
        assertEquals(listOf(true), ui2.scrolls)
        // 滚动成功也记录一次动作时间，下一次 650ms 内的 tick 会被 gate 跳过
        assertEquals(AutoPilotGate.SKIP, m2.gate(now = 1_500L, manual = false))
        assertEquals(AutoPilotGate.RUN, m2.gate(now = 1_650L, manual = false))
    }

    @Test
    fun devList_pairOrMarkerEntersWirelessPage() {
        val m = AutoPilotMachine()
        m.beginAuto(devOptionsEnabled = true, now = 0L)
        val ui = FakeUi().apply { pair = "pair" }
        assertEquals(AutoPilotEffect.None, m.stepDevList(ui, now = 1_000L))
        assertEquals(AutoPilotStage.WIRELESS_PAGE, m.stage)
        assertTrue(ui.taps.isEmpty())

        val m2 = AutoPilotMachine()
        m2.beginAuto(devOptionsEnabled = true, now = 0L)
        val ui2 = FakeUi().apply { marker = "ip" }
        m2.stepDevList(ui2, now = 1_000L)
        assertEquals(AutoPilotStage.WIRELESS_PAGE, m2.stage)
    }

    @Test
    fun devList_usbDebugToggleTappedAtMostFourTimes() {
        val m = AutoPilotMachine()
        m.beginAuto(devOptionsEnabled = true, now = 0L)
        val ui = FakeUi().apply {
            usbDebug = AutoPilotToggle("usb", checked = false)
            scrollResult = true
            sig = "s0"
        }
        for (i in 1..4) {
            m.stepDevList(ui, now = i * 1_000L)
        }
        assertEquals(4, ui.taps.count { it == "usb" })
        assertTrue(ui.logs.contains("tap USB debugging to enable (4)"))

        // 第 5 次不再点 USB 调试（次数上限 4）
        ui.sig = "s1"
        m.stepDevList(ui, now = 5_000L)
        assertEquals(4, ui.taps.count { it == "usb" })
    }

    @Test
    fun devList_usbSecurityToggleTappedAtMostThreeTimes() {
        val m = AutoPilotMachine()
        m.beginAuto(devOptionsEnabled = true, now = 0L)
        val ui = FakeUi().apply {
            usbSecurity = AutoPilotToggle("usbsec", checked = false)
            sig = "s0"
        }
        for (i in 1..3) {
            m.stepDevList(ui, now = i * 1_000L)
        }
        assertEquals(3, ui.taps.count { it == "usbsec" })
        assertTrue(ui.logs.contains("tap USB debugging security settings to enable (3)"))
        ui.sig = "s1"
        m.stepDevList(ui, now = 4_000L)
        assertEquals(3, ui.taps.count { it == "usbsec" })
    }

    @Test
    fun devList_checkedUsbToggleIsNotTapped() {
        val m = AutoPilotMachine()
        m.beginAuto(devOptionsEnabled = true, now = 0L)
        val ui = FakeUi().apply {
            usbDebug = AutoPilotToggle("usb", checked = true)
            usbSecurity = AutoPilotToggle("usbsec", checked = true)
            devTop = "top"
            sig = "s0"
        }
        m.stepDevList(ui, now = 1_000L)
        assertTrue(ui.taps.isEmpty())
        // devTop 在，直接进入向下扫
        assertEquals(listOf(true), ui.scrolls)
    }

    @Test
    fun devList_failsAfterEightForwardScrollsWhenWirelessEntryMissing() {
        val m = AutoPilotMachine()
        m.beginAuto(devOptionsEnabled = true, now = 0L)
        val ui = FakeUi().apply {
            devTop = "top" // 跳过回顶，直接向下扫
            scrollResult = true
        }
        var effect: AutoPilotEffect = AutoPilotEffect.None
        for (i in 0 until 8) {
            ui.sig = "sig-$i"
            effect = m.stepDevList(ui, now = (i + 1) * 1_000L)
            assertEquals(AutoPilotEffect.None, effect)
        }
        assertEquals(8, ui.scrolls.count { it })
        ui.sig = "sig-8" // 屏幕确实动了
        effect = m.stepDevList(ui, now = 9_000L)
        assertEquals(
            AutoPilotEffect.Fail("wireless entry not found", ActivationStage.DEV_OPTIONS_NAV_FAILED),
            effect,
        )
        assertEquals(8, ui.scrolls.count { it })
    }

    @Test
    fun devList_failingBackwardScrollLowersResetBudgetThenStopsAtTop() {
        val m = AutoPilotMachine()
        m.beginAuto(devOptionsEnabled = true, now = 0L)
        val ui = FakeUi().apply {
            scrollResult = false // 手势每次都没被接受
            sig = "same"
        }
        // 12 次回顶尝试（每次递减 devResetLeft；失败不记录 lastSwipeDir）
        for (i in 1..12) {
            ui.sig = "same-$i"
            m.stepDevList(ui, now = i * 1_000L)
        }
        assertEquals(12, ui.scrolls.size)
        assertTrue(ui.scrolls.all { !it })
        // 预算用完 → 转入向下扫（devForwardCount 仍为 0）
        ui.sig = "forward-1"
        ui.scrollResult = true
        m.stepDevList(ui, now = 13_000L)
        assertEquals(13, ui.scrolls.size)
        assertTrue(ui.scrolls.last())
    }

    // ---------------- 无线调试 / 配对码 ----------------

    @Test
    fun wirelessPage_tapsSwitchThenPairThenAwaitsCode() {
        val m = AutoPilotMachine()
        m.beginAuto(devOptionsEnabled = true, now = 0L)
        val ui = FakeUi()
        ui.pair = "pair"
        m.stepDevList(ui, now = 1_000L) // → WIRELESS_PAGE
        assertEquals(AutoPilotStage.WIRELESS_PAGE, m.stage)

        ui.pair = null
        ui.firstSwitch = AutoPilotToggle("switch", checked = false)
        m.stepWirelessPage(ui, now = 2_000L)
        assertEquals(listOf("switch"), ui.taps)
        assertEquals(AutoPilotStage.WIRELESS_PAGE, m.stage)

        ui.firstSwitch = AutoPilotToggle("switch", checked = true)
        ui.pair = "pair"
        m.stepWirelessPage(ui, now = 3_000L)
        assertEquals(listOf("switch", "pair"), ui.taps)
        assertEquals(AutoPilotStage.PAIRING_WAIT, m.stage)
        assertFalse(m.busy)
    }

    @Test
    fun pairingWait_withoutCodeWaits_withCodeStartsPairing() {
        val m = AutoPilotMachine()
        m.beginManual(now = 0L)
        val ui = FakeUi().apply { code = null }
        assertEquals(AutoPilotEffect.None, m.stepPairingWait(ui, now = 1_000L))
        assertEquals(AutoPilotStage.PAIRING_WAIT, m.stage)
        assertFalse(m.busy)

        ui.code = "654321"
        assertEquals(
            AutoPilotEffect.StartPairing("654321"),
            m.stepPairingWait(ui, now = 2_000L),
        )
        assertEquals(AutoPilotStage.PAIRING, m.stage)
        assertTrue(m.busy)
        assertTrue(ui.logs.contains("pairing code found (6 digits)"))
        // 进入 PAIRING 后 tick 不再推进（后台线程接管）
        assertEquals(AutoPilotGate.SKIP, m.gate(now = 3_000L, manual = true))
    }

    @Test
    fun wirelessPage_afterEnterActivatingDoneReportsDone() {
        val m = AutoPilotMachine()
        m.beginManual(now = 0L)
        m.stepPairingWait(FakeUi().apply { code = "123456" }, now = 1_000L)
        m.enterActivating()
        assertEquals(AutoPilotStage.ACTIVATING, m.stage)
        assertTrue(m.busy)
        m.doneState()
        assertEquals(AutoPilotStage.DONE, m.stage)
        assertFalse(m.running)
        assertFalse(m.busy)
        // 配对码之后再给码也不推进（阶段已 DONE）
        assertEquals(AutoPilotGate.SKIP, m.gate(now = 5_000L, manual = true))
    }

    @Test
    fun wirelessPage_failsAfterFiveScrollsWithoutPairEntry() {
        val m = AutoPilotMachine()
        m.beginAuto(devOptionsEnabled = true, now = 0L)
        val ui = FakeUi().apply { pair = "pair" }
        m.stepDevList(ui, now = 1_000L) // → WIRELESS_PAGE
        ui.pair = null
        ui.firstSwitch = null
        ui.scrollResult = true
        for (i in 0 until 5) {
            ui.sig = "sig-$i"
            assertEquals(
                AutoPilotEffect.None,
                m.stepWirelessPage(ui, now = (i + 2) * 1_000L),
            )
        }
        assertEquals(5, ui.scrolls.count { it })
        // 屏幕动了 → 不触发「没动」失败，但次数用完，仍报配对入口找不到
        ui.sig = "sig-5"
        assertEquals(
            AutoPilotEffect.Fail("pair entry not found", ActivationStage.PAIRING_PAGE_NAV_FAILED),
            m.stepWirelessPage(ui, now = 8_000L),
        )
    }

    @Test
    fun wirelessPage_failsWhenForwardSwipeDidNotMoveScreen() {
        val m = AutoPilotMachine()
        m.beginAuto(devOptionsEnabled = true, now = 0L)
        val ui = FakeUi().apply { pair = "pair" }
        m.stepDevList(ui, now = 1_000L) // → WIRELESS_PAGE
        ui.pair = null
        ui.firstSwitch = null
        ui.sig = "same"
        // 第一次：向下翻成功，记录 before=same、dir=1
        m.stepWirelessPage(ui, now = 2_000L)
        assertEquals(listOf(true), ui.scrolls)
        // 第二次：屏幕指纹还是 same → 判定没动，失败
        assertEquals(
            AutoPilotEffect.Fail("pair entry not found", ActivationStage.PAIRING_PAGE_NAV_FAILED),
            m.stepWirelessPage(ui, now = 3_000L),
        )
    }

    @Test
    fun gate_actionGapIsMeasuredFromLastTapNotStepCall() {
        val m = AutoPilotMachine()
        m.beginAuto(devOptionsEnabled = true, now = 0L)
        val ui = FakeUi().apply {
            usbDebug = AutoPilotToggle("usb", checked = false)
            sig = "s0"
        }
        m.stepDevList(ui, now = 1_000L) // tap → lastActionAt = 1000
        assertEquals(AutoPilotGate.SKIP, m.gate(now = 1_649L, manual = false))
        assertEquals(AutoPilotGate.RUN, m.gate(now = 1_650L, manual = false))
    }

    @Test
    fun rootNullLogIsRateLimitedToOncePerFiveSeconds() {
        val m = AutoPilotMachine()
        m.beginAuto(devOptionsEnabled = true, now = 0L)
        assertTrue(m.shouldLogRootNull(now = 6_000L))
        assertFalse(m.shouldLogRootNull(now = 7_000L))
        assertTrue(m.shouldLogRootNull(now = 11_001L))
    }
}
