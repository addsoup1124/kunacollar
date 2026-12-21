package com.local.bambi.ui

import android.Manifest
import android.app.Activity
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.local.bambi.BambiApp
import com.local.bambi.R
import com.local.bambi.data.CourseMode
import com.local.bambi.data.Day
import com.local.bambi.player.PlayerEngine
import com.local.bambi.data.TaskStore
import com.local.bambi.data.UiPrefs
import com.local.bambi.map.LocationSource
import com.local.bambi.perm.PermNeed
import com.local.bambi.perm.Permissions
import com.local.bambi.ui.theme.BambiTheme
import kotlinx.coroutines.launch
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.runtime.derivedStateOf

class MainActivity : ComponentActivity() {

    /** 界面语言（跟随系统 / 中文 / English）。改完要 recreate 才生效。 */
    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(com.local.bambi.i18n.LocalePrefs.wrap(newBase))

    }
    /** 当前正在为什么功能要权限 */
    private var pendingNeed: PermNeed? = null

    /** 本次流程里已经问过的项，避免用户拒绝后无限重弹 */
    private val asked = mutableSetOf<String>()

    private val notifLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { advance() }

    /** 相机（锁打卡拍照）：运行时权限，直接弹系统框 */
    private val cameraLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { advance() }

    /** 读取音频库：用于清理旧版/早期英文包留下的 bambi-* 系统铃声（卸载后仍在响的残留）。 */
    private val audioLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {
        runCatching { com.local.bambi.immersive.Uniform.healPendingSound(this) }
        runCatching { com.local.bambi.immersive.Uniform.onAppForeground(this) }
        advance()
    }

    /** 定位要一次要两个（精确 + 粗略），系统会把两个弹窗合并成一个 */
    private val locLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { advance() }

    /** 蓝牙（郊狼）：扫描 + 连接，31+ 是两个运行时权限 */
    private val btLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { advance() }

    /** 跳系统设置页（精确闹钟 / 电池白名单）之后回来继续下一步 */
    private val settingsLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { advance() }

    /** 用到某功能时才调这个。会按顺序把缺的权限一项项要过来。 */
    fun requestFor(need: PermNeed) {
        pendingNeed = need
        asked.clear()
        advance()

    }
    /**
     * 一步一步来：通知 → 精确闹钟 → 电池白名单。
     * 已经有的直接跳过，所以重复调用不会打扰用户。
     */
    private fun advance() {
        val need = pendingNeed ?: return

        // 「一键补齐」：通知 → 蓝牙 → 定位 → 精确闹钟 → 电池白名单
        if (need == PermNeed.ALL) {
            if (!Permissions.notificationsGranted(this) && asked.add("notif")) {
                runCatching { notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) }
                return
            }
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S &&
                !com.local.bambi.immersive.Coyote.hasPermissions(this) && asked.add("bt")
            ) {
                runCatching { btLauncher.launch(com.local.bambi.immersive.Coyote.permissions()) }
                return
            }
            if (!LocationSource.anyPermission(this) && asked.add("loc")) {
                runCatching {
                    locLauncher.launch(
                        arrayOf(
                            Manifest.permission.ACCESS_FINE_LOCATION,
                            Manifest.permission.ACCESS_COARSE_LOCATION,
                        )
                    )
                }
                return
            }
            if (!Permissions.exactAlarmOk(this) && asked.add("exact")) {
                runCatching { settingsLauncher.launch(Permissions.exactAlarmIntent(this)) }
                return
            }
            if (!Permissions.batteryOk(this) && asked.add("battery")) {
                runCatching { settingsLauncher.launch(Permissions.batteryIntent(this)) }
                return
            }
            // 下面两项不在提醒那条链路上，但「权限体检」会把它们列出来，
            // 所以「一键补齐」也要一起走完，否则清单里永远有红的、按钮却不管。
            if (!Permissions.overlayOk(this) && asked.add("overlay")) {
                runCatching { settingsLauncher.launch(Permissions.overlayIntent(this)) }
                return
            }
            if (!Permissions.writeSettingsOk(this) && asked.add("writeSettings")) {
                runCatching { settingsLauncher.launch(Permissions.writeSettingsIntent(this)) }
                return
            }
            // 勿扰访问 / 使用情况访问没有普通运行时权限框，只能跳系统特殊权限页；
            // 不戴项圈时「补齐权限」也要覆盖它们，否则权限页里永远有红的却点不了。
            val nm = getSystemService(android.app.NotificationManager::class.java)
            if (nm?.isNotificationPolicyAccessGranted != true && asked.add("dnd")) {
                runCatching {
                    settingsLauncher.launch(
                        android.content.Intent(android.provider.Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)
                    )
                }
                return
            }
            if (!com.local.bambi.immersive.UsageAccess.granted(this) && asked.add("usage")) {
                runCatching {
                    settingsLauncher.launch(com.local.bambi.immersive.UsageAccess.settingsIntent())
                }
                return
            }
            // 权限体检「锁打卡所需 → 相机」也属于一键补齐的清单，缺了要一起要
            if (!Permissions.cameraGranted(this) && asked.add("camera")) {
                runCatching { cameraLauncher.launch(Manifest.permission.CAMERA) }
                return
            }
            // 旧版（包括早期独立英文包）的提示音可能 leftovers 在公共 Ringtones 里，
            // 需要读音频媒体权限才能看见并还原；放在一键补齐里一起要。
            if (!Permissions.audioReadGranted(this) && asked.add("audioRead")) {
                val perm = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                    Manifest.permission.READ_MEDIA_AUDIO
                } else {
                    Manifest.permission.READ_EXTERNAL_STORAGE
                }
                runCatching { audioLauncher.launch(perm) }
                return
            }
            pendingNeed = null
            return

        }
        if (need == PermNeed.CAMERA) {
            if (!Permissions.cameraGranted(this) && asked.add("camera")) {
                runCatching { cameraLauncher.launch(Manifest.permission.CAMERA) }
                return
            }
            pendingNeed = null
            return
        }
        if (need == PermNeed.LOCATION) {
            if (!LocationSource.anyPermission(this) && asked.add("loc")) {
                runCatching {
                    locLauncher.launch(
                        arrayOf(
                            Manifest.permission.ACCESS_FINE_LOCATION,
                            Manifest.permission.ACCESS_COARSE_LOCATION,
                        )
                    )
                }
                return
            }
            pendingNeed = null
            return

        }
        if (!Permissions.notificationsGranted(this) && asked.add("notif")) {
            runCatching { notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) }
            return

        }
        if (need == PermNeed.REMINDER) {
            // 没有精确闹钟权限，提醒只能"差不多"到点才响
            if (!Permissions.exactAlarmOk(this) && asked.add("exact")) {
                runCatching { settingsLauncher.launch(Permissions.exactAlarmIntent(this)) }
                return
            }
            // 不加电池白名单，后台容易被杀，闹钟会漏
            if (!Permissions.batteryOk(this) && asked.add("battery")) {
                runCatching { settingsLauncher.launch(Permissions.batteryIntent(this)) }
                return

            }
        }
        pendingNeed = null

    }
    /** 上次真正执行 hide 的时刻，用来给「露一下就缩」去抖 */
    private var lastHideAt = 0L

    /**
     * 收起系统导航栏（三大金刚键 / 手势条）。状态栏保留 —— 时间电量还是要看的。
     *
     * ⚠️ 必须去抖（2026-12-13，§12.48）：
     * `hide(navigationBars())` 本身会再触发一次 inset 变化，如果 insets 回调里无条件立刻再 hide，
     * 就会形成「hide → inset 变化 → hide → …」的循环。MIUI 上这个循环会占住输入派发，
     * 表现就是「设置页点不动，滑动把导航栏唤出来才恢复」。这里 400ms 内最多收一次。
     */
    private fun applyImmersive() {
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - lastHideAt < 400) return
        lastHideAt = now
        WindowCompat.getInsetsController(window, window.decorView).apply {
            systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.navigationBars())
        }
    }
    /**
     * 从后台回来、或者系统栏被系统自己弹出来之后，重新收一次。
     * 有些系统操作（切任务、下拉通知栏）会把导航栏带回来，这个兜底能覆盖。
     */
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) applyImmersive()

    }
    // ---- 沉浸模式靠这两个回调判断"App 在不在前台" ----
    // 放在 Activity 里而不是 App 里：Application 收不到这个信号。
    override fun onStart() {
        super.onStart()
        com.local.bambi.immersive.ForegroundTracker.onMainStarted()
        // 桌面名字状态机：前台只记状态，不切 alias
        runCatching { com.local.bambi.immersive.LauncherState.onForeground() }
        // 从「修改系统设置」授权页回来时，把还挂着的制服铃声还原掉
        runCatching { com.local.bambi.immersive.Uniform.healPendingSound(this) }
        // 手机制服跨天：回前台先补排/检查每日换壁纸（同一天内是幂等的，只读一个日期）。
        runCatching { com.local.bambi.immersive.Uniform.onAppForeground(this) }

    }
    override fun onStop() {
        com.local.bambi.immersive.ForegroundTracker.onMainStopped()
        // 支配档 + 接管屏幕：漩涡界面一消失就等于人离开了这一屏。
        // 按 Home / 多任务 / 从系统导航栏切走都会走到这里 —— 立刻把这一段判掉，
        // 不等轮询（以前"回桌面"被记账豁免名单连作废一起挡掉，音频会一路播到底）。
        // insideBambi 还 true 说明盖上去的是提醒页（算还在 bambi 里）；
        // 拦截页不算 —— 玩家是去了被限制的 App 才被盖住的，那时已经离开过了。
        if (!com.local.bambi.immersive.ForegroundTracker.insideBambi) {
            runCatching { com.local.bambi.immersive.ImmersiveSession.onAppLeftForeground(this) }
        }
        // 退到后台才切桌面名字（桌面名字本来只有这时候看得见）
        runCatching { com.local.bambi.immersive.LauncherState.onBackground(this) }
        // 小组件刷新一次：进 App 里可能改了计划/锁定期/制服开关
        runCatching { com.local.bambi.widget.WidgetUpdater.refresh(this) }
        super.onStop()

    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        com.local.bambi.player.PlayLog.log(this, "MainActivity onCreate (recreated=${savedInstanceState != null})")

        enableEdgeToEdge()
        applyImmersive()

        // ---- 全局：系统导航栏一被划出来就立刻收回去 ----
        // 导航栏照旧常收（系统一露出就再收回去），但 applyImmersive 内部有 400ms 去抖，
        // 避免 hide 自己触发的 inset 变化把我们带进无限循环（§12.48）。
        ViewCompat.setOnApplyWindowInsetsListener(window.decorView) { v, insets ->
            if (insets.isVisible(WindowInsetsCompat.Type.navigationBars())) {
                // 必须 post 到下一帧：在 insets 回调里直接 hide 会被系统忽略
                v.post { applyImmersive() }
            }
            // 原样返回，不消费任何 inset，免得影响 Compose 的内边距计算
            insets
        }

        runCatching { PlayerEngine.init(this) }

        // 注意：这里不再一启动就无脑要通知权限了。
        // 改成等用户真的用到（开提醒 / 下载音频）时再要，见 requestFor()。

        val app = application as BambiApp
        val chastity = app.chastity
        // 任务模式、首次使用日、论坛点赞评论都存这里
        val taskStore = TaskStore(this)
        // 界面开关（论坛/地图/锁三个页签），启动时读一次
        UiPrefs.load(this)
        // 沉浸模式 / 通知口气的偏好，同样启动时读一次
        com.local.bambi.immersive.ImmersivePrefs.load(this)
        com.local.bambi.notify.NotifyStores.load(this)

        setContent {
            BambiTheme {
                val playerState by PlayerEngine.state.collectAsState()
                // 刚走完一轮时非空 —— 用来弹通关反馈页
                val roundDone by app.roundComplete.collectAsState()
                val ctx = LocalContext.current
    var tab by remember { mutableStateOf(0) }
    // 计划页「还没有音频」卡 → 直接落到设置的资源管理页 / 导入流程
    var openResource by remember { mutableStateOf(false) }
    var openImport by remember { mutableStateOf(false) }
                // 导航栏的滑动量：1 = 完全显示，0 = 完全收起。
                // 用 Animatable 是为了跟手 —— 拖动时直接 snapTo，松手才动画归位。
                val navSlide = remember { Animatable(1f) }
                val uiScope = rememberCoroutineScope()

                // 首次打开的提权：**先在 App 内说明，用户同意后才弹系统权限框**。
                // 以前是直接 requestFor(ALL)，一进 App 就连续弹系统框（2026-12-13 改）。
                // 用户点「稍后」就不再自动弹；之后可以从 设置 → 系统 → 补齐权限 走。
                // 首次启动先选语言：在权限说明之前弹（§12.59）。
                // 判据是「bambi_lang 里有没有存过语言」——没存过就是第一次。
                val langPrefs = remember { getSharedPreferences("bambi_lang", MODE_PRIVATE) }
                var needLang by remember { mutableStateOf(!langPrefs.contains("lang")) }
                if (needLang) {
                    FirstRunLanguageDialog { picked ->
                        com.local.bambi.i18n.LocalePrefs.setLang(this@MainActivity, picked)
                        needLang = false
                        if (android.os.Build.VERSION.SDK_INT < 33) recreate()
                    }
                }

                // 权限说明：语言选完之后才弹（老用户装新版本时语言已存过，直接进这一步）。
                val permPrefs = remember { getSharedPreferences("bambi", MODE_PRIVATE) }
                var showPermConsent by remember {
                    mutableStateOf(
                        !permPrefs.getBoolean("perm/consent", false) &&
                            !permPrefs.getBoolean("perm/consentSkipped", false)
                    )
                }
                if (showPermConsent && !needLang) {
                    PermissionConsentDialog(
                        onConfirm = {
                            permPrefs.edit().putBoolean("perm/consent", true).apply()
                            showPermConsent = false
                            runCatching { requestFor(PermNeed.ALL) }
                        },
                        onLater = {
                            permPrefs.edit().putBoolean("perm/consentSkipped", true).apply()
                            showPermConsent = false
                        },
                    )
                }
                // 上一次的显隐意图（只在「进地图自动收起」用得上）
                var lastNavWant by remember { mutableStateOf(true) }

                // 滚动方向自动收放导航栏（保留底部空间），但加去抖：
                // 连续滚动时最多每 350ms 切一次状态，避免 LocalNavInset 反复翻转让内容区
                // 连续重排、把点击吃掉（§12.48）。
                var lastNavAt = remember { 0L }
                val scrollConn = remember {
                    object : NestedScrollConnection {
                        override fun onPreScroll(
                            available: Offset,
                            source: NestedScrollSource,
                        ): Offset {
                            if (source == NestedScrollSource.Drag &&
                                kotlin.math.abs(available.y) > 24f
                            ) {
                                val want = available.y > 0f
                                val now = android.os.SystemClock.elapsedRealtime()
                                if (want != lastNavWant && now - lastNavAt > 350) {
                                    lastNavWant = want
                                    lastNavAt = now
                                    uiScope.launch {
                                        navSlide.animateTo(if (want) 1f else 0f, tween(200))
                                    }
                                }
                            }
                            // 不消费，滚动照常交给内容
                            return Offset.Zero
                        }
                    }
                }
                var showPlayer by remember { mutableStateOf(false) }
    // 会话真的结束（没有当前曲目且没在播）就关掉播放页，避免"空壳播放页"
    LaunchedEffect(playerState.current, playerState.playing) {
        if (playerState.current == null && !playerState.playing) showPlayer = false
    }
    com.local.bambi.player.PlayLog.log(ctx, "MainActivity composed, showPlayer initial=false")
                var openDay by remember { mutableStateOf<Day?>(null) }
                // 计划介绍（计划页右上角问号进来的二级页面）
                var showIntro by remember { mutableStateOf(false) }

                // 当前课程。切换后 plan 和 course 一起换；
                // 进度按 planId 分命名空间存，两套课互不干扰。
                var planId by remember { mutableStateOf(app.activePlanId) }
    // 导入 / 删除课程后 plans 会变，但这行 planId 只在 Activity 创建时取一次。
    // 不同步的话：首装导入后 planId 还是 ""，首页读的是空课程的进度仓库（永远 0/N）。
    LaunchedEffect(app.plans) {
        if (app.plans.none { it.id == planId }) planId = app.activePlanId
    }
                val plan = app.plans.firstOrNull { it.id == planId } ?: app.activePlan
                val course = app.course(planId)

                val day = openDay

                // ---- 小组件点进来的「开始今天」 ----
                // 桌面上点小组件主体时带 EXTRA_START_TODAY，这里直接起今天该听的课，
                // 省掉「打开 App -> 选天 -> 点播放」那两步。
                var handledStartToday by remember { mutableStateOf(false) }
                LaunchedEffect(Unit) {
                    if (handledStartToday) return@LaunchedEffect
                    if (intent?.getBooleanExtra(EXTRA_START_TODAY, false) != true) return@LaunchedEffect
                    handledStartToday = true
                    // 清掉标记，避免 Activity 重建时又触发一次
                    intent.removeExtra(EXTRA_START_TODAY)
                    runCatching {
                        val dueDay = app.dueDay()
                        val target = plan.days.firstOrNull { it.dayIndex == dueDay && it.available }
                            ?: plan.availableDays.firstOrNull()
                        if (target != null && target.tracks.isNotEmpty()) {
                            app.lastPlayedPlanId = plan.id
                            PlayerEngine.playQueue(target.dayIndex, target.tracks, 0, plan.id, resumeFromUnfinished = true)
                            showPlayer = true
                            com.local.bambi.player.PlayLog.log(ctx, "showPlayer -> true @L388")
                            com.local.bambi.player.PlayLog.log(ctx, "showPlayer -> true (start)")

                        }
                    }
                }
                // 页签被设置里关掉之后，如果当前正停在那一页，退回计划页
                LaunchedEffect(UiPrefs.showForum, UiPrefs.showMap, UiPrefs.showLock) {
                    if (visibleTabs().none { it.index == tab }) tab = 0

                }
                // ---- 返回键分级（全局生效，不是可开关的模式） ----
                //
                // 层级从深到浅，返回永远只退一级：
                //
                //     播放器          二级
                //     计划介绍        二级
                //     某一天的详情     二级
                //     论坛子页        三级（任务 / 交流 之间，在 ForumTabScreen 里处理）
                //     首页（计划页）   一级  ← 已经在这儿再按才是"退出"
                //
                // 两处之前做错的地方：
                //
                //   1. 回到首页时**没有复位导航栏**。从地图页返回时导航栏是收起的
                //      （进地图会自动收起），直接切 tab 就会"回到首页但底下空着"。
                //
                //   2. 双击退出的计时没有清零。在别的页面按过一次返回之后，
                //      回到首页再按一下就直接退出了 —— 用户根本没想退出。
                //      现在每次发生导航都把计时清零，"再按一次"只在首页有效。
                var lastBackAt by remember { mutableLongStateOf(0L) }

                // 退出播放页。
                //   支配：接管屏幕只罩在播放页上，按返回 = 人离开了这一屏 ——
                //         当前这首作废重放。
                //   约束：返回 = 停止这一段（已听完的保留），2026-12-13 用户定。
                //   沉浸：返回只是收起播放页，音频继续。
                val leavePlayer: () -> Unit = {
                    val leaveMode = com.local.bambi.immersive.ImmersivePrefs.mode
                    // 用“队列还在”而不是“正在出声”：被抢焦点暂停时按返回也要能停下。
                    if ((leaveMode == com.local.bambi.immersive.ImmersivePrefs.Mode.FULL ||
                            leaveMode == com.local.bambi.immersive.ImmersivePrefs.Mode.IMMERSIVE) &&
                        PlayerEngine.state.value.queue.isNotEmpty()
                    ) {
                        runCatching {
                            // 约束档：返回就是“停止这一段”，限制应用也该放回；
                            // 支配档保持原样（沿用“放弃这一段、不放锁”的旧行为）。
                            com.local.bambi.player.PlayerEngine.stop(
                                clearDayProgress = false,
                                releaseHold = leaveMode == com.local.bambi.immersive.ImmersivePrefs.Mode.IMMERSIVE,
                            )
                        }
                    }
                    showPlayer = false
                    com.local.bambi.player.PlayLog.log(ctx, "showPlayer -> false (leavePlayer/consume)")
                    lastBackAt = 0L

                }
                BackHandler {
                    when {
                        showPlayer -> {
                            leavePlayer()
                        }
                        showIntro -> {
                            showIntro = false; lastBackAt = 0L
                        }
                        openDay != null -> {
                            openDay = null; lastBackAt = 0L
                        }
                        tab != 0 -> {
                            tab = 0
                            lastBackAt = 0L
                            // 复位导航栏：从地图页回来时它是收起的
                            lastNavWant = true
                            uiScope.launch { navSlide.animateTo(1f, tween(240)) }
                        }
                        else -> {
                            // 已经在一级页面了，这里什么都不做，只提示；
                            // 再按一次才真的退出。
                            val now = System.currentTimeMillis()
                            if (lastBackAt != 0L && now - lastBackAt < 2000L) {
                                (ctx as? Activity)?.finish()
                            } else {
                                lastBackAt = now
                                Toast.makeText(ctx, ctx.getString(R.string.x_exit_again), Toast.LENGTH_SHORT).show()

                            }
                        }
                    }
                }
                Box(Modifier.fillMaxSize()) {
                when {
                    // 全屏页面各自带 Scaffold，单独处理内边距
                    // freeMode 交给播放器决定要不要显示曲目列表 —— 这就是两种模式的区分点
                    showPlayer -> PlayerScreen(
                        state = playerState,
                        freeMode = course.mode == CourseMode.FREE,
                    ) { leavePlayer() }

                    // 计划介绍：二级页面，返回键应该回到计划页，而不是退出 App
                    showIntro -> PlanIntroScreen(
                        plans = app.plans,
                        onBack = { showIntro = false },
                    )

                    day != null -> DayDetailScreen(
                        day = day,
                        course = course,
                        chastity = chastity,
                        playerState = playerState,
                        onPlayTrack = { index, resume ->
                            // 记下"上次实际听的是哪套课程"，提醒按这个报天数
                            app.lastPlayedPlanId = plan.id
                            PlayerEngine.playQueue(day.dayIndex, day.tracks, index, plan.id, resumeFromUnfinished = resume)
                            showPlayer = true
                            com.local.bambi.player.PlayLog.log(ctx, "showPlayer -> true @L490")
                        },
                        onBack = { openDay = null },
                    )

                    else -> Box(
                        Modifier
                            .fillMaxSize()
                            // 根容器必须有底色。否则内容被 padding 顶上去之后，
                            // 下面让出来的那块没有任何东西绘制，露出来的是窗口白底。
                            .background(MaterialTheme.colorScheme.background)
                    ) {
                        Box(
                            Modifier
                                .fillMaxSize()
                                .statusBarsPadding()
                                .nestedScroll(scrollConn)
                        ) {
                            // 内容铺满整屏，导航栏浮在上面 —— 所以这里**不能**用 padding，
                            // 那会把内容的布局区域缩小，底部那块就真的什么都不画了。
                            // 底部避让交给各页的 contentPadding（通过 LocalNavInset）。
                            //
                            // 关键：这里只给**离散值**（导航栏在 / 不在），不直接暴露动画里的
                            // navSlide.value。以前把动画值传进来，导航栏收放的 200ms 里整页
                            // contentPadding 每帧都在变、整页每帧重排，手指正好在这时按下就会
                            // 丢点击（表现就是"设置页偶尔点不动、滑一下唤出导航栏才恢复"）。
                            val navShown by remember {
                                derivedStateOf { navSlide.value > 0.5f }
                            }
                            CompositionLocalProvider(
                                LocalNavInset provides if (navShown) NAV_SPACE else 0.dp
                            ) {
                            when (tab) {
                                0 -> PlanScreen(
                                    plan = plan,
                                    allPlans = app.plans,
                                    onSwitchPlan = { id ->
                                        // 锁定期内不许换课程：期的"完成本轮"判定跟着
                                        // 上次听的那套课程走，换一套就能改掉期的结束条件。
                                        if (com.local.bambi.immersive.LockTerm.active) {
                                            android.widget.Toast.makeText(
                                                this@MainActivity,
                                                getString(R.string.x_no_switch),
                                                android.widget.Toast.LENGTH_SHORT,
                                            ).show()
                                        } else {
                                            app.activePlanId = id
                                            planId = id
                                            openDay = null
                                        }
                                    },
                                    course = course,
                                    chastity = chastity,
                                    playerState = playerState,
                                    onPlayTrack = { d, index ->
                                        // 同上：开始听之前先记住是哪套课程
                                        app.lastPlayedPlanId = plan.id
                                        PlayerEngine.playQueue(d.dayIndex, d.tracks, index, plan.id, resumeFromUnfinished = true)
                                        showPlayer = true
                                        com.local.bambi.player.PlayLog.log(ctx, "showPlayer -> true @L549")
                                    },
                                    onOpenDay = { openDay = it },
                                    onOpenPlayer = { showPlayer = true },
                                    onNeedPermission = { requestFor(it) },
                                    onOpenIntro = { showIntro = true },
                                    onOpenResources = { openResource = true; tab = 4 },
                                    onOpenImport = { openImport = true; tab = 4 },
                                )
                                1 -> ForumTabScreen(taskStore)
                                2 -> MapScreen(taskStore, onRevealNav = {
                                    uiScope.launch { navSlide.animateTo(1f, tween(240)) }
                                })
                                3 -> LockScreen()
                                else -> SettingsScreen(
                                    course = course,
                                    chastity = chastity,
                                    onNeedPermission = { requestFor(it) },
                                    onRequestPermissions = { requestFor(PermNeed.ALL) },
                                    openResource = openResource,
                                    onResourceOpened = { openResource = false },
                                    openImport = openImport,
                                    onImportOpened = { openImport = false },
                                )

                            }
                        }
                        // ---- 悬浮导航栏 ----
                        val tabs = visibleTabs()
                        FloatingNavBar(
                            modifier = Modifier.align(Alignment.BottomCenter),
                            tab = tab,
                            tabs = tabs,
                            slide = navSlide,
                            onSelect = { picked ->
                                tab = picked
                                uiScope.launch {
                                    // 进地图自动收起，那里要整屏视野
                                    val show = picked != TAB_MAP
                                    lastNavWant = show
                                    navSlide.animateTo(if (show) 1f else 0f, tween(240))
                                }
                            },
                        )

                    }
                    // ---- 通关反馈：盖在所有东西上面 ----
                    // 一整轮走完的那一刻弹出来。关掉之后清状态，免得返回 App 又弹一次。
                    roundDone?.let { rs ->
                        RoundCompleteScreen(summary = rs) {
                            app.consumeRoundComplete()
                            showPlayer = false

                        }
                }
            }
        }
    }
            }
        }
    }
    companion object {
        /** 小组件点主体时带这个标记：直接开始今天该听的课，不停在首页。 */
        const val EXTRA_START_TODAY = "com.local.bambi.extra.START_TODAY"

    }
}
/** 地图页的下标。 */
private const val TAB_MAP = 2

/** 内容底部要给悬浮栏让出的高度（栏 64 + 底边距 22 + 一点呼吸） */
private val NAV_SPACE = 104.dp

/** 收起时导航栏往屏幕外移多少 */
private val NAV_OFFSCREEN = 118.dp

/**
 * 悬浮导航栏。
 *
 * 从 Scaffold.bottomBar 挪出来做成覆盖层，两个原因：
 *   1. 要圆角 + 留边 + 悬浮观感，bottomBar 那个槽位只能贴边画一整条
 *   2. 要能在任何页面收起
 *
 * ⚠️ 这里只发一个 Surface，外面不套任何 Box。
 *    之前套了一层容器，那层容器本身占满整条底边，看起来就是"导航栏外面有个大方框"，
 *    而且会把下面界面的点击吃掉。
 */
/** 底栏上的一个页签。labelRes 是字符串资源 id —— 界面语言要在运行时能切。 */
private data class NavTab(val index: Int, val icon: Int, val labelRes: Int)

/**
 * 当前该显示哪些页签。
 *
 * 「论坛」「地图」「锁」默认关闭 —— 一装上就摆五个页签太满，
 * 而且这三个都是可选玩法。用户想要就去设置里打开。
 */
/**
 * 论坛 / 地图这两个模块有大量原创中文语料，英文版还没做，先不给入口。
 * 用构建期常量判，不做成运行期开关 —— 英文包里这两页就是不存在。
 */
private val forumMapAvailable: Boolean
    get() = com.local.bambi.i18n.LocalePrefs.isChinese(com.local.bambi.BambiApp.instance)

private fun visibleTabs(): List<NavTab> = buildList {
    add(NavTab(0, R.drawable.ic_tab_plan, R.string.nav_plan))
    if (forumMapAvailable && UiPrefs.showForum) {
        add(NavTab(1, R.drawable.ic_tab_board, R.string.nav_forum))
    }
    if (forumMapAvailable && UiPrefs.showMap) {
        add(NavTab(2, R.drawable.ic_tab_map, R.string.nav_map))
    }
    if (UiPrefs.showLock) add(NavTab(3, R.drawable.ic_tab_lock, R.string.nav_lock))
    add(NavTab(4, R.drawable.ic_tab_settings, R.string.nav_settings))

}
@Composable
private fun FloatingNavBar(
    modifier: Modifier = Modifier,
    tab: Int,
    tabs: List<NavTab>,
    slide: Animatable<Float, androidx.compose.animation.core.AnimationVector1D>,
    onSelect: (Int) -> Unit,
) {
    val c = MaterialTheme.colorScheme
    // 收起的位移量：NAV_OFFSCREEN 是导航栏高度 + 边距，够把它整个推出屏幕
    val hidePx = with(LocalDensity.current) { NAV_OFFSCREEN.toPx() }

    Surface(
        modifier = modifier
            .navigationBarsPadding()
            // 抬高一点，之前贴着系统手势条太近
            .padding(start = 20.dp, end = 20.dp, bottom = 22.dp)
            .fillMaxWidth()
            // 用 graphicsLayer 的 translationY 做收放：
            // 只在绘制阶段平移，不触发重排，也不会让下面的内容跟着动。
            // （以前用 layout 的 offset，动画时整块重新布局，容易把点击吃掉。）
            .graphicsLayer { translationY = (1f - slide.value) * hidePx },
        shape = RoundedCornerShape(30.dp),
        color = c.surface,
        // 用一道很淡的描边代替重阴影，避免看着像一块白板
        border = BorderStroke(1.dp, c.outlineVariant.copy(alpha = 0.7f)),
        shadowElevation = 4.dp,
    ) {
        Row(
            Modifier.fillMaxWidth().height(64.dp).padding(horizontal = 6.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            tabs.forEach { t ->
                BarItem(tab == t.index, t.icon, stringResource(t.labelRes)) { onSelect(t.index) }

        }
    }
}
}
@Composable
private fun RowScope.BarItem(
    selected: Boolean,
    iconRes: Int,
    label: String,
    onClick: () -> Unit,
) {
    val c = MaterialTheme.colorScheme
    val content = if (selected) c.onPrimary else c.outline
    Box(
        Modifier
            .weight(1f)
            .fillMaxHeight()
            .padding(vertical = 6.dp, horizontal = 2.dp)
            .clip(RoundedCornerShape(20.dp))
            // 选中项做成实心胶囊。之前只是换个文字颜色，五个页签挤在一起分不清哪个是当前页。
            .background(if (selected) c.primary else Color.Transparent)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = ripple(bounded = true),
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(
                painter = painterResource(iconRes),
                contentDescription = label,
                tint = content,
                modifier = Modifier.size(21.dp),
            )
            Spacer(Modifier.height(3.dp))
            Text(
                label,
                fontSize = 10.sp,
                lineHeight = 11.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                color = content,
            )
        }
    }
}
