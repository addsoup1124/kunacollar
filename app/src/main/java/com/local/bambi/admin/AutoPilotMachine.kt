package com.local.bambi.admin

/**
 * AutoPilot 的纯状态机（JVM 可测，无 Android 依赖）。
 *
 * 负责：阶段转换、计数器（连点版本号 / USB 调试开关 / 回顶与翻页次数 / 滑动反馈）、
 * 超时与无障碍断连看门狗、失败码选择。节点查找、手势、后台配对/激活线程与界面通知
 * 仍由 [DeviceOwnerAutoPilot] 的 Android 薄层完成——这里只通过 [AutoPilotUi] 读取屏幕事实、
 * 触发点按/滑动，并返回需要薄层执行的 [AutoPilotEffect]。
 */
internal enum class AutoPilotStage {
    IDLE,
    /** 在找「版本号」连点 7 次开启开发者选项 */
    DEV_WAIT,
    /** 在开发者选项页找「无线调试」 */
    DEV_LIST,
    /** 在无线调试页打开开关并点「使用配对码配对设备」 */
    WIRELESS_PAGE,
    /** 配对码弹窗已打开，等读取 6 位码 */
    PAIRING_WAIT,
    /** 后台配对中 */
    PAIRING,
    /** 后台激活中 */
    ACTIVATING,
    DONE,
    FAILED,
}

/** 一个可见的 checkable 开关节点 + 当前是否打开。 */
internal data class AutoPilotToggle<T>(val node: T, val checked: Boolean)

/**
 * 屏幕读取/操作抽象：泛型 T 是节点句柄（Android 层是 AccessibilityNodeInfo，单测里是假节点）。
 * 方法按调用顺序返回当前屏幕事实，不做任何状态修改。
 */
internal interface AutoPilotUi<T> {
    fun allowButton(): T?
    fun wirelessEntry(): T?
    fun pairEntry(): T?
    fun wirelessMarker(): T?
    fun buildLabel(): T?
    fun specsLabel(): T?
    fun devTopLabel(): T?
    fun usbDebugToggle(): AutoPilotToggle<T>?
    fun usbSecurityToggle(): AutoPilotToggle<T>?
    fun firstSwitch(): AutoPilotToggle<T>?
    fun pairingCode(): String?
    /** 当前可见内容的指纹；滚动前后相等 = 屏幕没有动（到底 / 到顶）。 */
    fun signature(): String
    /** 实际执行点按（日志 + 手势），atStage 是点按发生时的阶段。 */
    fun tap(node: T, atStage: AutoPilotStage)
    /** 实际执行滑动（forward=true 为向下翻 / 前进）；返回手势是否被接受。 */
    fun scroll(forward: Boolean): Boolean
    fun logInfo(message: String)
}

/** 一步决策后交给 Android 薄层执行的后续动作。 */
internal sealed interface AutoPilotEffect {
    data object None : AutoPilotEffect
    /** 稍后（delayMs 毫秒）打开开发者选项页；0 表示立即。 */
    data class OpenDevOptions(val delayMs: Long = 0L) : AutoPilotEffect
    data class OpenDeviceInfo(val delayMs: Long = 0L) : AutoPilotEffect
    /** 已读取到 6 位配对码：启动了后台配对/激活线程。 */
    data class StartPairing(val code: String) : AutoPilotEffect
    data class Fail(val message: String, val stageCode: String) : AutoPilotEffect
}

/** 看门狗每秒检查一次的结果。 */
internal sealed interface AutoPilotWatchdogDecision {
    data object Idle : AutoPilotWatchdogDecision
    data object Continue : AutoPilotWatchdogDecision
    data class Fail(val message: String, val stageCode: String) : AutoPilotWatchdogDecision
}

/** 无障碍 tick 是否应该继续推进当前阶段。 */
internal enum class AutoPilotGate { RUN, SKIP, TIMEOUT }

/** 自己界面在前台时的重新打开设置页决策。 */
internal sealed interface AutoPilotOwnWindowDecision {
    /** 距上次打开不足 1.2 秒，什么都不做。 */
    data object Cooldown : AutoPilotOwnWindowDecision
    /** 已记录 lastActionAt，但没有需要重新打开的页面。 */
    data object None : AutoPilotOwnWindowDecision
    data object OpenDevOptions : AutoPilotOwnWindowDecision
    data object OpenDeviceInfo : AutoPilotOwnWindowDecision
}

internal class AutoPilotMachine {

    companion object {
        const val ACTION_GAP_MS = 650L
        const val TIMEOUT_MS = 180_000L
        const val MANUAL_TIMEOUT_MS = 300_000L
        const val DISCONNECT_GRACE_MS = 5_000L
        const val OWN_WINDOW_REOPEN_MS = 1_200L
    }

    var stage: AutoPilotStage = AutoPilotStage.IDLE
        private set
    var running: Boolean = false
        private set
    var busy: Boolean = false
        private set

    private var startedAt = 0L
    private var lastActionAt = 0L
    private var devTapCount = 0
    private var lastRootNullLogAt = 0L
    private var devResetLeft = 0
    private var usbDebugAttempts = 0
    private var usbSecurityAttempts = 0
    private var devForwardCount = 0
    private var wirelessScrollCount = 0
    private var lastOpenAt = 0L
    /** 上一次滑动手势之前的屏幕内容指纹 + 方向（-1 回退 / +1 前进）；用于判断是否已经到顶/到底。 */
    private var lastSwipeSig: String? = null
    private var lastSwipeDir = 0
    private var disconnectedSince = 0L

    // ---------------- 生命周期 ----------------

    /** 关闭「防卸载」/ 重置状态。计数在下次 start 时清零（与旧行为一致）。 */
    fun reset() {
        running = false
        busy = false
        stage = AutoPilotStage.IDLE
    }

    /** 一键自动激活：开发者选项已开启则从开发者选项列表开始，否则先连点版本号。 */
    fun beginAuto(devOptionsEnabled: Boolean, now: Long) {
        resetRunCounters(now)
        running = true
        stage = if (devOptionsEnabled) AutoPilotStage.DEV_LIST else AutoPilotStage.DEV_WAIT
        lastOpenAt = now
    }

    /** 手动配对兜底：只等用户自己打开配对码弹窗后读码。 */
    fun beginManual(now: Long) {
        resetRunCounters(now)
        running = true
        stage = AutoPilotStage.PAIRING_WAIT
    }

    /** 手动填写 6 位码：直接进入后台配对。 */
    fun beginCode(now: Long) {
        startedAt = now
        disconnectedSince = 0L
        busy = true
        running = true
        stage = AutoPilotStage.PAIRING
        lastActionAt = now
    }

    /** Shizuku 备用通道：直接进入后台激活。 */
    fun beginShizuku(now: Long) {
        resetRunCounters(now)
        running = true
        stage = AutoPilotStage.ACTIVATING
        busy = true
        lastActionAt = now
    }

    private fun resetRunCounters(now: Long) {
        devTapCount = 0
        busy = false
        lastActionAt = 0L
        devResetLeft = 12
        usbDebugAttempts = 0
        usbSecurityAttempts = 0
        devForwardCount = 0
        wirelessScrollCount = 0
        lastOpenAt = 0L
        lastSwipeSig = null
        lastSwipeDir = 0
        startedAt = now
        disconnectedSince = 0L
    }

    /** 配对成功后（后台线程 post 回主线程）进入激活阶段。 */
    fun enterActivating() {
        stage = AutoPilotStage.ACTIVATING
    }

    fun doneState() {
        running = false
        busy = false
        stage = AutoPilotStage.DONE
    }

    fun failState() {
        running = false
        busy = false
        stage = AutoPilotStage.FAILED
    }

    // ---------------- 超时 / 看门狗 ----------------

    fun gate(now: Long, manual: Boolean): AutoPilotGate {
        if (!running || busy) return AutoPilotGate.SKIP
        if (stage == AutoPilotStage.PAIRING || stage == AutoPilotStage.ACTIVATING ||
            stage == AutoPilotStage.DONE
        ) return AutoPilotGate.SKIP
        if (now - startedAt > timeoutLimit(manual)) return AutoPilotGate.TIMEOUT
        if (now - lastActionAt < ACTION_GAP_MS) return AutoPilotGate.SKIP
        return AutoPilotGate.RUN
    }

    fun watchdog(now: Long, manual: Boolean, accessibilityConnected: Boolean): AutoPilotWatchdogDecision {
        if (!running) return AutoPilotWatchdogDecision.Idle
        if (now - startedAt > timeoutLimit(manual)) {
            return AutoPilotWatchdogDecision.Fail("timeout", timeoutStage())
        }
        // 只有还依赖无障碍 tick 的阶段才检查服务连接；PAIRING/ACTIVATING 线程可独立完成。
        val needTick = stage == AutoPilotStage.DEV_WAIT || stage == AutoPilotStage.DEV_LIST ||
            stage == AutoPilotStage.WIRELESS_PAGE || stage == AutoPilotStage.PAIRING_WAIT
        if (needTick) {
            if (!accessibilityConnected) {
                if (disconnectedSince == 0L) disconnectedSince = now
                if (now - disconnectedSince > DISCONNECT_GRACE_MS) {
                    return AutoPilotWatchdogDecision.Fail(
                        "accessibility service disconnected",
                        ActivationStage.A11Y_DISCONNECTED,
                    )
                }
            } else {
                disconnectedSince = 0L
            }
        }
        return AutoPilotWatchdogDecision.Continue
    }

    /** 超时也要分阶段：导航等待超时 / 等配对码超时 / 其它（配对/激活后台超时）。 */
    fun timeoutStage(): String = when (stage) {
        AutoPilotStage.DEV_WAIT, AutoPilotStage.DEV_LIST, AutoPilotStage.WIRELESS_PAGE ->
            ActivationStage.NAV_TIMEOUT
        AutoPilotStage.PAIRING_WAIT -> ActivationStage.PAIRING_TIMEOUT
        else -> ActivationStage.TIMEOUT
    }

    private fun timeoutLimit(manual: Boolean): Long =
        if (manual) MANUAL_TIMEOUT_MS else TIMEOUT_MS

    /** 自己界面在前台时：不能默默空等，隔 1.2 秒重新打开对应设置页。 */
    fun onOwnWindow(now: Long): AutoPilotOwnWindowDecision {
        if (now - lastOpenAt <= OWN_WINDOW_REOPEN_MS) return AutoPilotOwnWindowDecision.Cooldown
        lastActionAt = now
        lastOpenAt = now
        return when (stage) {
            AutoPilotStage.DEV_LIST, AutoPilotStage.WIRELESS_PAGE -> {
                stage = AutoPilotStage.DEV_LIST
                resetScanFeedback()
                AutoPilotOwnWindowDecision.OpenDevOptions
            }
            AutoPilotStage.DEV_WAIT -> AutoPilotOwnWindowDecision.OpenDeviceInfo
            else -> AutoPilotOwnWindowDecision.None
        }
    }

    /** Android 层实际发起打开设置页时记录时刻（与旧 openDevOptions/openDeviceInfo 一致）。 */
    fun markOpened(now: Long) {
        lastOpenAt = now
    }

    /** 根节点为空的日志限频（5 秒一次）。 */
    fun shouldLogRootNull(now: Long): Boolean {
        if (now - lastRootNullLogAt > 5_000L) {
            lastRootNullLogAt = now
            return true
        }
        return false
    }

    // ---------------- 各步决策 ----------------

    fun <T> stepDevWait(ui: AutoPilotUi<T>, now: Long): AutoPilotEffect {
        val confirm = ui.allowButton()
        if (confirm != null) {
            tap(ui, confirm)
            lastActionAt = now
            stage = AutoPilotStage.DEV_LIST
            return AutoPilotEffect.OpenDevOptions(450L)
        }
        // 已经在开发者选项页（有无线调试入口）→ 直接进下一步
        if (ui.wirelessEntry() != null && ui.pairEntry() == null) {
            stage = AutoPilotStage.DEV_LIST
            return AutoPilotEffect.None
        }
        val build = ui.buildLabel()
        if (build != null) {
            devTapCount++
            tap(ui, build)
            lastActionAt = now
            ui.logInfo("tap build number $devTapCount")
            if (devTapCount >= 7) {
                stage = AutoPilotStage.DEV_LIST
                devResetLeft = 12
                usbDebugAttempts = 0
                usbSecurityAttempts = 0
                devForwardCount = 0
                lastActionAt = now
                return AutoPilotEffect.OpenDevOptions(450L)
            }
            return AutoPilotEffect.None
        }
        val specs = ui.specsLabel()
        if (specs != null) {
            tap(ui, specs)
            lastActionAt = now
            return AutoPilotEffect.None
        }
        // 找不到就滚一下；滚动本身也算动作，避免每拍都刷
        if (ui.scroll(true)) lastActionAt = now
        return AutoPilotEffect.None
    }

    fun <T> stepDevList(ui: AutoPilotUi<T>, now: Long): AutoPilotEffect {
        // 「要开启开发者选项吗？」之类的确认框
        val confirm = ui.allowButton()
        if (confirm != null) {
            tap(ui, confirm)
            lastActionAt = now
            return AutoPilotEffect.OpenDevOptions(450L)
        }
        // 已经到无线调试页（有配对入口，或至少有「IP 地址…」；后者在配对入口被挤到屏幕外时也能识别）
        if (ui.pairEntry() != null || ui.wirelessMarker() != null) {
            stage = AutoPilotStage.WIRELESS_PAGE
            wirelessScrollCount = 0
            resetScanFeedback()
            return AutoPilotEffect.None
        }
        // Redmi Turbo 3 等 HyperOS 机型：未开 USB 调试时无线调试可能开不了；先在开发者选项里把 USB 调试打开。
        val usb = ui.usbDebugToggle()
        if (usb != null && !usb.checked && usbDebugAttempts < 4) {
            usbDebugAttempts++
            tap(ui, usb.node)
            ui.logInfo("tap USB debugging to enable ($usbDebugAttempts)")
            lastActionAt = now
            return AutoPilotEffect.None
        }
        // 小米 / Redmi HyperOS 的「USB调试（安全设置）」：不打开时 ADB 可能无法改权限 / 模拟点击 / 完成部分 dpm 操作。
        val usbSec = ui.usbSecurityToggle()
        if (usbSec != null && !usbSec.checked && usbSecurityAttempts < 3) {
            usbSecurityAttempts++
            tap(ui, usbSec.node)
            ui.logInfo("tap USB debugging security settings to enable ($usbSecurityAttempts)")
            lastActionAt = now
            return AutoPilotEffect.None
        }
        val wl = ui.wirelessEntry()
        if (wl != null) {
            tap(ui, wl)
            lastActionAt = now
            return AutoPilotEffect.None
        }
        // 上一次滑动手势前后屏幕内容一样 → 已经到顶或到底，不再重复拉。
        if (lastSwipeDir != 0) {
            val dir = lastSwipeDir
            val moved = ui.signature() != lastSwipeSig
            lastSwipeDir = 0
            lastSwipeSig = null
            if (!moved) {
                if (dir < 0) {
                    devResetLeft = 0
                } else {
                    return AutoPilotEffect.Fail(
                        "bottom reached: wireless entry not found",
                        ActivationStage.DEV_OPTIONS_NAV_FAILED,
                    )
                }
            }
        }
        // 先往下滑到顶，再从顶往下扫——开发者选项会记住上次滚动位置，
        // 只向下滚会错过已经在屏幕上方的「无线调试」。
        if (devResetLeft > 0) {
            // 回到顶部（最多 12 次下滑手势）；看到「开启开发者选项」说明已到顶，就直接转到向下扫。
            if (ui.devTopLabel() != null) {
                devResetLeft = 0
            } else {
                devResetLeft--
                val before = ui.signature()
                if (ui.scroll(false)) {
                    lastSwipeSig = before
                    lastSwipeDir = -1
                    lastActionAt = now
                }
                return AutoPilotEffect.None
            }
        }
        if (devForwardCount < 8) {
            val before = ui.signature()
            if (ui.scroll(true)) {
                devForwardCount++
                lastSwipeSig = before
                lastSwipeDir = 1
                lastActionAt = now
            }
            return AutoPilotEffect.None
        }
        // 找过了还是找不到就停，不再在底部无限上滑
        return AutoPilotEffect.Fail("wireless entry not found", ActivationStage.DEV_OPTIONS_NAV_FAILED)
    }

    fun <T> stepWirelessPage(ui: AutoPilotUi<T>, now: Long): AutoPilotEffect {
        // 系统弹窗「允许在此网络进行无线调试？」→ 点允许
        val allow = ui.allowButton()
        if (allow != null) {
            tap(ui, allow)
            lastActionAt = now
            return AutoPilotEffect.None
        }
        val sw = ui.firstSwitch()
        // 先把主开关打开；关着的时候系统不展开「使用配对码配对设备」
        if (sw != null && !sw.checked) {
            tap(ui, sw.node)
            lastActionAt = now
            return AutoPilotEffect.None
        }
        val pair = ui.pairEntry()
        if (pair != null) {
            tap(ui, pair)
            lastActionAt = now
            stage = AutoPilotStage.PAIRING_WAIT
            return AutoPilotEffect.None
        }
        if (lastSwipeDir == 1) {
            val moved = ui.signature() != lastSwipeSig
            lastSwipeDir = 0
            lastSwipeSig = null
            if (!moved) {
                return AutoPilotEffect.Fail("pair entry not found", ActivationStage.PAIRING_PAGE_NAV_FAILED)
            }
        }
        // 配对入口不在当前可见区域（已配对设备多时会被挤下去，或开关刚打开页面还在刷新）：
        // 用上滑手势翻页；最多 5 次，找不到就停，不能无限拉。
        if (wirelessScrollCount < 5) {
            val before = ui.signature()
            if (ui.scroll(true)) {
                wirelessScrollCount++
                lastSwipeSig = before
                lastSwipeDir = 1
                lastActionAt = now
            }
        } else {
            return AutoPilotEffect.Fail("pair entry not found", ActivationStage.PAIRING_PAGE_NAV_FAILED)
        }
        return AutoPilotEffect.None
    }

    fun <T> stepPairingWait(ui: AutoPilotUi<T>, now: Long): AutoPilotEffect {
        val code = ui.pairingCode() ?: return AutoPilotEffect.None
        ui.logInfo("pairing code found (6 digits)")
        busy = true
        stage = AutoPilotStage.PAIRING
        lastActionAt = now
        return AutoPilotEffect.StartPairing(code)
    }

    // ---------------- 内部 ----------------

    private fun <T> tap(ui: AutoPilotUi<T>, node: T) {
        // 任何点按都清掉上一轮滑动反馈（与旧 tap() 内 resetScanFeedback 一致）
        resetScanFeedback()
        ui.tap(node, stage)
    }

    private fun resetScanFeedback() {
        lastSwipeDir = 0
        lastSwipeSig = null
    }
}
