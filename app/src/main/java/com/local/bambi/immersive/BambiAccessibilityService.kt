package com.local.bambi.immersive

import android.accessibilityservice.AccessibilityService
import android.net.Uri
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

/**
 * 观察者，不是狱警。
 *
 * 这个服务只做两件事：
 *
 *   1. **知道现在前台是哪个 App**（离开判定用）。
 *   2. 约束档 / 支配档里，把**你自己勾出去**的那几个 App 关掉（前台切过去就回桌面）。
 *
 * 2026-12-19 起服务额外申请了 canRetrieveWindowContent / canPerformGestures：
 *  - 服务于「设置 → 系统 → 防卸载」的「一键自动激活」：由 DeviceOwnerAutoPilot 在用户点下按钮后驱动，
 *    读取并点击系统设置页面，自动走完 开发者选项 → 无线调试 → 配对码 → dpm 激活；
 *  - 2026-12-25 起，仅在项圈佩戴/锁定期/自动激活流程中、且本应用刚刚发起运行时权限请求的 30 秒窗口内，
 *    对已知权限控制器弹窗且出现本应用标识时，按多语言精确白名单点击“允许”按钮（PermissionAutoClickPolicy）；
 *    其它应用/其它弹窗/未匹配文案一概不读不点，退回通知 + 手动设置引导。
 *
 * 注意这里的分寸：限制应用只关**玩家自己在设置里勾选、并且自己愿意被扣住**的那几个包
 * （见 [Held]），电话、拨号、系统界面永远放行。所以它拦得住娱乐，
 * 拦不住电话 —— 而电话必须永远放行。
 *
 * 服务被系统杀掉 / 用户关掉时，[connected] 变 false，
 * [ForegroundTracker] 自动退回只看屏幕亮灭的粗判定，不报错也不记假账。
 */
class BambiAccessibilityService : AccessibilityService() {

    /** 用来延迟核对"拦截页到底有没有显示出来"。 */
    private val handler = android.os.Handler(android.os.Looper.getMainLooper())
    private var lastWallpaperGuardAt = 0L
    private var lastPermissionClickAt = 0L

    /** 系统壁纸变化广播：用户手动换壁纸后尽快贴回手机制服的今日壁纸（只在穿着时生效）。 */
    private val wallpaperChangedReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != Intent.ACTION_WALLPAPER_CHANGED) return
            val appCtx = applicationContext
            Thread { runCatching { Uniform.enforceWallpaperIfChanged(appCtx) } }.start()
        }
    }

    /** 约束档拦截之后，延迟把被抢走的音频焦点要回来。 */
    private val resumeAudio = Runnable {
        runCatching { com.local.bambi.player.PlayerEngine.resumeAfterBlock() }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        connected = true
        instance = this
        enabledInSettings = true
        lastEventAt = SystemClock.elapsedRealtime()
        runCatching { Uniform.log(this, "无障碍服务已连接") }
        runCatching {
            val filter = IntentFilter(Intent.ACTION_WALLPAPER_CHANGED)
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(wallpaperChangedReceiver, filter, Context.RECEIVER_EXPORTED)
            } else {
                registerReceiver(wallpaperChangedReceiver, filter)
            }
        }
        runCatching { Uniform.enforceWallpaperIfChanged(applicationContext) }
        // 轮询兜底：光靠事件的话，静态页面要等玩家动一下才有反应
        handler.removeCallbacks(poller)
        handler.postDelayed(poller, 600L)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val e = event ?: return
        // 只关心"前台换了"这一个信号。
        // TYPE_WINDOW_CONTENT_CHANGED 也收：有些 App 切页面时不发 STATE_CHANGED，
        // 漏收就会把"一直在用"误判成"没在动"。
        if (e.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
            e.eventType != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
        ) {
            return
        }
        // 「防卸载」一键自动激活：只在用户显式点了自动激活按钮后才会推进
        if (com.local.bambi.admin.DeviceOwnerAutoPilot.running) {
            runCatching { com.local.bambi.admin.DeviceOwnerAutoPilot.tick(this) }
                .onFailure { android.util.Log.w("BambiA11y", "AutoPilot tick failed (event)", it) }
        }
        val pkg = e.packageName?.toString() ?: return
        if (pkg.isBlank()) return
        lastPackage = pkg
        lastEventAt = SystemClock.elapsedRealtime()

        runCatching { maybeAutoClickPermissionDialog(pkg) }
            .onFailure { android.util.Log.w("BambiA11y", "permission auto-click failed", it) }

        // 约束档 / 支配档：被扣住的 App 一露头就盖拦截页。
        // 只做"盖拦截页/回桌面"这两个动作，不读它界面的任何东西。
        if (pkg != packageName && Held.blocks(this, pkg)) maybeBlock(pkg)
    }

    /**
     * 受限的权限弹窗自动点击：只在权限控制器包、本应用刚发起请求、佩戴/限制/自动激活状态、
     * 弹窗出现本应用标识且按钮精确命中允许白名单时点一次。任何不满足都静默退出。
     */
    private fun maybeAutoClickPermissionDialog(pkg: String) {
        if (!com.local.bambi.perm.PermissionAutoClickPolicy.isPermissionController(pkg)) return
        if (!com.local.bambi.perm.PermissionRequestTracker.isAwaiting()) return
        val root = rootInActiveWindow ?: return
        val texts = collectNodeTexts(root)
        val ownerOrTerm = com.local.bambi.admin.DeviceOwner.isOwner(this) || LockTerm.active
        val autopilot = com.local.bambi.admin.DeviceOwnerAutoPilot.running
        val now = SystemClock.elapsedRealtime()
        val ok = com.local.bambi.perm.PermissionAutoClickPolicy.shouldAutoClick(
            pkg = pkg,
            texts = texts,
            appMarkers = listOf("bambi", packageName),
            ownerOrTerm = ownerOrTerm,
            autopilotRunning = autopilot,
            awaitingRequest = true,
            nowMs = now,
            lastClickAtMs = lastPermissionClickAt,
        )
        if (!ok) return
        val node = findAllowClickable(root) ?: return
        if (node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
            lastPermissionClickAt = now
            com.local.bambi.perm.PermissionRequestTracker.clear()
            runCatching { Uniform.log(this, "权限弹窗自动点击：允许（$pkg）") }
        }
    }

    private fun collectNodeTexts(root: AccessibilityNodeInfo, max: Int = 240): List<String> {
        val out = ArrayList<String>()
        val stack = ArrayDeque<AccessibilityNodeInfo>()
        stack.add(root)
        while (stack.isNotEmpty() && out.size < max) {
            val n = stack.removeLast()
            n.text?.toString()?.takeIf { it.isNotBlank() }?.let { out.add(it) }
            n.contentDescription?.toString()?.takeIf { it.isNotBlank() }?.let { out.add(it) }
            for (i in 0 until n.childCount) n.getChild(i)?.let { stack.add(it) }
        }
        return out
    }

    private fun findAllowClickable(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val stack = ArrayDeque<AccessibilityNodeInfo>()
        stack.add(root)
        var checked = 0
        while (stack.isNotEmpty() && checked < 300) {
            val n = stack.removeLast()
            checked++
            val labels = listOfNotNull(n.text?.toString(), n.contentDescription?.toString())
            if (labels.any { com.local.bambi.perm.PermissionAutoClickPolicy.isAllowLabel(it) }) {
                var cur: AccessibilityNodeInfo? = n
                var depth = 0
                while (cur != null && depth < 6) {
                    if (cur.isClickable && cur.isEnabled) return cur
                    cur = cur.parent
                    depth++
                }
            }
            for (i in 0 until n.childCount) n.getChild(i)?.let { stack.add(it) }
        }
        return null
    }

    /**
     * 试试把拦截页盖上去。
     *
     * 事件来的时候走这里，[poller] 轮询兜底也走这里。
     *
     * 为什么还要轮询：有些 App 打开后画面是静的（加载完就不再发 content-changed），
     * 光等事件的话要等玩家动一下屏幕才有反应 —— 表现就是"点进去没拦，碰一下才拦"。
     * 轮询只读 [lastPackage]（最后一次事件给的包名），不看界面内容。
     *
     * 拦截页用**全屏 Activity**：被拦的 App 会被完全压到后台，它自己的声音/画面都停了。
     * （试过用无障碍浮窗，浮窗只盖画面、底下 App 还在出声，不如这个干净，已去掉。）
     */
    private fun maybeBlock(pkg: String) {
        // 限制应用只负责“拦”：这里**不**停播、不清进度、不记账。
        // “离开 bambi 就作废”是支配档离开判定自己的事（ImmersiveSession），
        // 拦截页不能替它做决定 —— 之前这里顺手 stop(clearDayProgress = true)，
        // 就是“限制应用越界”的根源。
        // 日志写在下面两道闸门之后：以前写在这里，每条无障碍事件都记一次，
        // 拦一次 App 能刷 5 行一样的 `限制应用拦截：xxx`。

        // 约束档：拦截页盖住之后，把被限制 App 抢走的音频焦点要回来（催眠音频继续）。
        // 支配档不排这个：那一档的离开判定会把这一段作废。
        if (com.local.bambi.immersive.ImmersivePrefs.mode ==
            com.local.bambi.immersive.ImmersivePrefs.Mode.IMMERSIVE
        ) {
            handler.removeCallbacks(resumeAudio)
            handler.postDelayed(resumeAudio, 800L)
        }

        if (com.local.bambi.ui.BlockedAppActivity.visible) return
        val now = SystemClock.elapsedRealtime()
        // 同一个包反复触发时限个流，别一直弹
        if (now - lastKickAt < 1200L) return
        lastKickAt = now
        runCatching { Uniform.log(this, "限制应用拦截：$pkg") }

        val started = runCatching {
            startActivity(com.local.bambi.ui.BlockedAppActivity.intent(this, pkg))
        }.isSuccess
        if (!started) {
            // 系统拒绝启动拦截页。**先试悬浮层**（显示在其他应用上层，另一条权限），
            // 两条都走不通才退回"通知 + 回桌面"。
            overlayDenied = true
            val label = runCatching {
                packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
            }.getOrNull()
            val overlaid = com.local.bambi.ui.BlockerOverlay.show(this, pkg, label)
            runCatching {
                Uniform.log(this, "拦截页起不来（系统拒绝启动 Activity）；悬浮层兜底=$overlaid pkg=$pkg")
            }
            if (!overlaid) {
                notifyLimitFallback(pkg)
                runCatching { performGlobalAction(GLOBAL_ACTION_HOME) }
            }
            return
        }
        verifyOverlay(pkg, attempt = 0)
    }

    /** 退回桌面时发一条通知：光"回桌面"解释不了自己，玩家分不清是谁干的。 */
    private fun notifyLimitFallback(pkg: String) {
        runCatching {
            val name = packageManager.getApplicationLabel(
                packageManager.getApplicationInfo(pkg, 0)
            ).toString()
            com.local.bambi.notify.ReminderNotifier.showLimitFallback(this, name)
        }
    }

    private fun verifyOverlay(pkg: String, attempt: Int) {
        handler.postDelayed({
            when {
                com.local.bambi.ui.BlockedAppActivity.visible -> overlayDenied = false
                attempt == 0 -> verifyOverlay(pkg, attempt = 1)
                else -> {
                    overlayDenied = true
                    val label = runCatching {
                        packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
                    }.getOrNull()
                    val overlaid = com.local.bambi.ui.BlockerOverlay.show(this, pkg, label)
                    runCatching {
                        Uniform.log(
                            this,
                            "拦截页没盖上（小米需要「后台弹出界面」权限）；悬浮层兜底=$overlaid pkg=$pkg",
                        )
                    }
                    if (!overlaid) {
                        notifyLimitFallback(pkg)
                        runCatching { performGlobalAction(GLOBAL_ACTION_HOME) }
                    }
                }
            }
        }, if (attempt == 0) 1100L else 1500L)
    }

    /**
     * 轮询兜底：每 600ms 看一眼 [lastPackage]。
     *
     * 只处理"最后一次事件说前台是被扣住的 App、但拦截页没盖上"这一种情况，
     * 不去主动查前台（那需要读界面内容或用量权限）。开销就是一次字符串比较。
     */
    private val poller = object : Runnable {
        override fun run() {
            // 「防卸载」自动激活的节拍：设置页不会一直发事件，靠 600ms 轮询推进
            val autoPilot = com.local.bambi.admin.DeviceOwnerAutoPilot.running
            if (autoPilot) {
                runCatching { com.local.bambi.admin.DeviceOwnerAutoPilot.tick(this@BambiAccessibilityService) }
                    .onFailure { android.util.Log.w("BambiA11y", "AutoPilot tick failed (poll)", it) }
            }
            val uniformOn = Uniform.uniformShouldBeOn(this@BambiAccessibilityService)
            // 手机制服还穿着时，每 10 秒检查一次壁纸 ID 是否被手动改掉（系统壁纸广播不可靠时的兜底）。
            val nowGuard = SystemClock.elapsedRealtime()
            if (nowGuard - lastWallpaperGuardAt >= 10_000L) {
                lastWallpaperGuardAt = nowGuard
                if (uniformOn) {
                    val appCtx = applicationContext
                    Thread { runCatching { Uniform.enforceWallpaperIfChanged(appCtx) } }.start()
                }
            }
            // 没扣着东西、也没锁定期的时候不用真干活（省电）；计时器照走，
            // 条件一变（开始播放 / 开锁定期）下一轮就接手。
            val enforcing = Held.held || LockTerm.active
            if (enforcing) {
                val p = lastPackage
                if (p != null && p != packageName && Held.blocks(this@BambiAccessibilityService, p)) maybeBlock(p)
            // 前台已经不是被挡的 App 了就把悬浮层收掉
            runCatching { com.local.bambi.ui.BlockerOverlay.syncWithForeground(p) }
            } else {
                // 扣留结束/不在锁定期：把可能残留的悬浮拦截层收掉，避免继续盖着当前 App。
                runCatching { com.local.bambi.ui.BlockerOverlay.hide() }
            }
            // 按状态决定下一拍：
            //   - 自动激活/拦截/锁定期中的事件补漏：600–800ms
            //   - 手机制服壁纸兜底：10s
            //   - 空闲：30s（原先固定 600ms 会让无障碍服务一直每 0.6 秒醒一次）
            val nextMs = when {
                autoPilot -> 600L
                enforcing -> 800L
                uniformOn -> 10_000L
                else -> 30_000L
            }
            handler.postDelayed(this, nextMs)
        }
    }

    override fun onInterrupt() = Unit

    override fun onUnbind(intent: Intent?): Boolean {
        connected = false
        instance = null
        handler.removeCallbacks(poller)
        runCatching { unregisterReceiver(wallpaperChangedReceiver) }
        runCatching { Uniform.log(this, "无障碍服务已断开（onUnbind）") }
        runCatching { com.local.bambi.ui.BlockerOverlay.hide() }
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        connected = false
        instance = null
        handler.removeCallbacks(poller)
        runCatching { unregisterReceiver(wallpaperChangedReceiver) }
        runCatching { com.local.bambi.ui.BlockerOverlay.hide() }
        super.onDestroy()
    }

    companion object {
        /** 扣留开始/结束、进入锁定期、每日放行到期等状态切换时，立刻跑一次轮询（不等空闲的 30s）。 */
        fun kickPoller() {
            val svc = instance ?: return
            svc.handler.removeCallbacks(svc.poller)
            svc.handler.post(svc.poller)
        }

        /** 供「防卸载」自动激活抓当前窗口、派发点击手势用；服务没连上时为 null。 */
        @Volatile
        var instance: BambiAccessibilityService? = null
            private set

        /** 服务是否连着（已开通、且没被系统杀掉）。 */
        @Volatile
        var connected: Boolean = false
            private set

        /** 最后一次出现在前台的应用包名。 */
        @Volatile
        var lastPackage: String? = null
            private set

        /** 最后一个事件的单调时刻。 */
        @Volatile
        var lastEventAt: Long = 0L
            private set

        /** 上一次把被扣住的 App 关掉的单调时刻，用来限流。 */
        @Volatile
        private var lastKickAt: Long = 0L

        /**
         * 拦截页有没有被系统拒绝显示过。
         *
         * 小米（MIUI/HyperOS）缺「后台弹出界面」权限时，`startActivity` 不会报错，
         * 但 Activity 建出来不显示 —— 只能靠"前台包名没变成自己"间接发现。
         * 发现过一次就置 true，设置页据此提示用户去开那个权限。
         */
        @Volatile
        var overlayDenied: Boolean = false
            private set

        /**
         * 息屏/锁屏时清掉前台包名。
         *
         * 无障碍事件只在界面变化时来，息屏不产生事件，所以 [lastPackage]
         * 会一直停在息屏前那个 App 上。不清的话，"退出到微信→按电源键"
         * 之后整夜都算在微信里。
         *
         * 由 [ForegroundTracker.isScreenInteractiveUnlocked] 的调用方在发现
         * 屏幕灭了时顺手调一次。
         */
        fun onScreenOff() {
            lastPackage = null
        }

        /**
         * 用户有没有在系统设置里开通这个服务。
         *
         * 读 Settings 是要 IO 的，热点路径不能每次都读，所以由
         * [ImmersivePrefs.load] 和设置页刷新时调 [refreshEnabled] 把结果写进
         * [enabledInSettings]，判定路径只读那个变量。
         */
        @Volatile
        var enabledInSettings: Boolean = false
            private set

        fun refreshEnabled(ctx: Context) {
            enabledInSettings = runCatching {
                val want = ctx.packageName + "/" + BambiAccessibilityService::class.java.name
                val list = Settings.Secure.getString(
                    ctx.contentResolver,
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
                ) ?: return@runCatching false
                list.split(':').mapNotNull { android.content.ComponentName.unflattenFromString(it.trim()) }
                    .any { it.packageName == ctx.packageName && it.className == BambiAccessibilityService::class.java.name }
            }.getOrDefault(false)
        }

        /** 细判定可用：用户开了、服务也真的连上了。 */
        /** 系统里开关是不是开着（不代表服务活着）。 */
        fun enabled(): Boolean = enabledInSettings

        fun usable(): Boolean = enabledInSettings && connected

        /** 是否已由激活时的无线 ADB 授予写 Secure 设置权限。 */
        fun hasWriteSecurePermission(ctx: Context): Boolean =
            ctx.checkSelfPermission(android.Manifest.permission.WRITE_SECURE_SETTINGS) ==
                android.content.pm.PackageManager.PERMISSION_GRANTED

        /**
         * 用已授予的 WRITE_SECURE_SETTINGS 把本应用重新加回系统无障碍列表。
         *
         * 只在调用方已经判断“应该保持无障碍”时调用（项圈佩戴中/锁定期）。
         * 保留用户已开启的其它无障碍服务，只追加自己这一项；不直接覆盖成只有自己。
         */
        fun reenableWithGrantedPermission(ctx: Context): Boolean {
            val app = ctx.applicationContext
            if (!hasWriteSecurePermission(app)) return false
            val resolver = app.contentResolver
            val own = android.content.ComponentName(app, BambiAccessibilityService::class.java)
            val current = Settings.Secure.getString(
                resolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            ).orEmpty()
            val entries = current.split(':')
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .toMutableList()
            val already = entries.any {
                val c = android.content.ComponentName.unflattenFromString(it)
                c?.packageName == own.packageName && c.className == own.className
            }
            if (!already) entries.add(own.flattenToString())
            val ok = runCatching {
                Settings.Secure.putString(
                    resolver,
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
                    entries.joinToString(":"),
                )
                Settings.Secure.putInt(resolver, Settings.Secure.ACCESSIBILITY_ENABLED, 1)
            }.onFailure {
                android.util.Log.w("BambiA11y", "auto re-enable failed: ${it.javaClass.simpleName}: ${it.message}")
            }.isSuccess
            refreshEnabled(app)
            return ok && enabledInSettings
        }

        /** 跳系统无障碍设置页。 */
        /**
         * 打开无障碍设置。优先直达本服务详情页，系统不认就退回整页列表。
         * 之前只返回 details 那个 Intent，而 MIUI 不认它、点了毫无反应 ——
         * 所以这里自己先判可达性，不让调用方去猜。
         */
        fun settingsIntent(ctx: Context): Intent {
            val pkg = com.local.bambi.BuildConfig.APPLICATION_ID
            val cls = BambiAccessibilityService::class.java.name
            val details = Intent("android.settings.ACCESSIBILITY_DETAILS_SETTINGS")
                .setData(android.net.Uri.parse("package:$pkg/$cls"))
                // 清掉旧的设置任务：之前开过开发者选项/无线调试时，只带 NEW_TASK 会把旧任务
                // 顶到前台（仍停在开发者选项），而不是无障碍页（§12.93 真机复现）。
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            val resolvable = runCatching {
                ctx.packageManager.resolveActivity(details, 0) != null
            }.getOrDefault(false)
            return if (resolvable) details else settingsIntentFallback()
        }

        /** 详情页跳不动时的退路：整页无障碍设置 */
        fun settingsIntentFallback(): Intent =
            Intent("android.settings.ACCESSIBILITY_SETTINGS")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)


    }
}
