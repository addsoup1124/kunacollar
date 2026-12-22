package com.local.bambi

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import android.content.Context
import android.util.Log
import com.local.bambi.alarm.AlarmScheduler
import com.local.bambi.data.CourseRepository
import com.local.bambi.data.Plan
import com.local.bambi.data.PlanLoader
import com.local.bambi.lock.ChastityEngine
import com.local.bambi.lock.LockStore
import com.local.bambi.map.LocationSource
import com.local.bambi.map.MapStore
import com.local.bambi.net.AudioStore
import com.local.bambi.notify.ReminderNotifier
import com.local.bambi.player.PlayerEngine
import com.local.bambi.data.DataHealth
import com.local.bambi.data.StartupHealth
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class BambiApp : Application() {

    /**
     * 界面语言在这里落定（跟随系统 / 中文 / English）。
     *
     * 必须在 onCreate 之前包好：onCreate 里就要读一堆本地化文案
     * （通知语气、锁定期提示），晚了那些取的还是系统语言。
     */
    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(com.local.bambi.i18n.LocalePrefs.wrap(base))
    }

    companion object {
        /** 通关链路的日志标签，用来在 logcat 里看它走到哪一步了 */
        const val TAG = "BambiRound"

        /** 全局单例：LauncherState 这类没有 Context 参数的地方要读课程状态。 */
        lateinit var instance: BambiApp
            private set
    }

    /** 桌面名字状态机用的协程作用域（跟随进程，不随 Activity 走）。 */
    private val appScope = kotlinx.coroutines.CoroutineScope(
        kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Main.immediate
    )

    /**
     * 所有课程：内置（assets/plans/）+ 用户导入（filesDir/imported/plans/）。
     *
     * 以前是 `by lazy`（只加载一次）。导入课程需要在**不重启 App** 的情况下出现在
     * 计划页/课程切换器里，所以改成 Compose 状态：导入完成后调 [reloadPlans]，
     * 读到它的界面会自动重组。
     */
    var plans: List<Plan> by androidx.compose.runtime.mutableStateOf(emptyList())
        private set

    /**
     * 重新扫描课程表（导入 / 删除 / 编辑导入课程后调）。
     *
     * **扫描一律放开**（`includeImported = true`）——"能不能导入"是界面上的事，
     * 不该由扫描开关决定。之前这里传 `importEnabled`，发布版一旦关掉，
     * 即使用户已经导入了音频包，导入目录里的课程表也不会被读到，
     * 表现是"导入成功但切换器里什么都没有"。
     */
    fun reloadPlans() {
        plans = runCatching { PlanLoader.loadAll(this, includeImported = true) }.getOrDefault(plans)
    }

    /**
     * **自定义课程编辑器**的开关（不是扫描开关，也不是导入开关）。
     *
     * 编辑器界面还没打磨好（树形排版、拖拽手感），发布版不暴露。
     * 官方音频包的导入入口不受这个开关影响。
     */
    val customCourseEditing: Boolean = BuildConfig.IMPORT_ENABLED

    /** 贞操锁 / 禁欲模块（全局，不分课程） */
    val chastity: ChastityEngine by lazy { ChastityEngine(LockStore(this), this) }

    private val planPrefs by lazy { getSharedPreferences("plans", Context.MODE_PRIVATE) }

    /**
     * 存着的 planId 可能指向这个版本里没有的课程 ——
     * 比如对外发布版去掉了 9 日计划，而玩家上一版停在 Slavedoll 上。
     * 这种失效 id 直接当作没存过，退回默认课程，免得课程进度页显示一套空的。
     */
    private fun validPlanId(key: String): String? =
        planPrefs.getString(key, null)?.takeIf { v -> plans.any { it.id == v } }

    var activePlanId: String
        get() = validPlanId("active")
            ?: plans.firstOrNull { it.installed }?.id
            ?: plans.firstOrNull()?.id
            ?: ""
        set(v) = planPrefs.edit().putString("active", v).apply()

    /**
     * **上一次实际开始听的课程**。
     *
     * 提醒必须按这个来，不能按 [activePlanId]。
     * 两套课程并存时，"选中哪套"和"在听哪套"是两件事：
     * 用户可以在 A 课程里听到第 7 天，然后只是切到 B 看了一眼，
     * 这时 activePlanId 变成 B，但当天该听的仍然是 A 的第 8 天。
     */
    var lastPlayedPlanId: String
        get() = validPlanId("lastPlayed")
            ?: plans.firstOrNull { it.installed }?.id
            ?: activePlanId
        set(v) = planPrefs.edit().putString("lastPlayed", v).apply()

    /** 按 id 找课程，找不到就退回当前课程 */
    fun planById(id: String): Plan =
        plans.firstOrNull { it.id == id }
            ?: plans.firstOrNull { it.installed }
            ?: plans.firstOrNull()
            ?: emptyPlan

    val activePlan: Plan
        get() = plans.firstOrNull { it.id == activePlanId }
            ?: plans.firstOrNull { it.installed }
            ?: plans.firstOrNull()
            ?: emptyPlan

    /**
     * 一套课程都没有时的占位（瘦包装好、还没导入任何资源包）。
     *
     * 课程表不再打进 APK，所以「零课程」是**正常状态**，不是异常。
     * 用一个 id 为空的占位，让所有 `app.plan` 的调用点不用改签名；
     * 界面看到 `id.isBlank()` 就渲染导入引导。
     */
    private val emptyPlan = Plan(
        id = "",
        name = "",
        description = "",
        installed = false,
        totalFiles = 0,
        totalBytes = 0L,
        uniqueBlobs = 0,
        uniqueBytes = 0L,
        days = emptyList(),
    )

    /** 兼容旧调用点：不指定课程时就是当前课程 */
    val plan: Plan get() = activePlan

    private val repoCache = HashMap<String, CourseRepository>()

    /** 每套课程一个独立的进度仓库，按 planId 分命名空间 */
    fun course(planId: String = activePlanId): CourseRepository =
        repoCache.getOrPut(planId) { CourseRepository(this, planId) }

    val course: CourseRepository get() = course(activePlanId)

    override fun onCreate() {
        super.onCreate()
        instance = this
        StartupHealth.begin()
        DataHealth.reset()
        // 发布包：collarStartupHook 是空实现（没有 files/unlock 后门）。
        // 测试包（src/testhook）：启动时检查 files/unlock，存在则释放 owner 并清关闭次数。
        StartupHealth.step("collarStartupHook") { com.local.bambi.ui.collarStartupHook(this) }
        // 用户侧解除项圈只能走项圈页的关闭阶梯（后台累计收听时长）。
        // 让 CJK 字体选择与数字格式跟应用语言一致（§12.63）
        StartupHealth.step("LocalePrefs.syncProcessLocale") { com.local.bambi.i18n.LocalePrefs.syncProcessLocale(this) }

        // 第一件事：装上崩溃捕获，后面任何一步炸了都能留下堆栈
        CrashLogger.install(this)

        // 课程表：内置 + 导入。后面的初始化会读 activePlanId → plans，必须最先有值。
        reloadPlans()

        // 偏好要在任何播放之前读好：通知口气、沉浸模式都在别处被查询
        StartupHealth.step("UiPrefs.load") { com.local.bambi.data.UiPrefs.load(this) }
        StartupHealth.step("ImmersivePrefs.load") { com.local.bambi.immersive.ImmersivePrefs.load(this) }
        // 常驻壁纸迁移：旧版单张 preset.jpg → 桌面/锁屏两张（幂等）。
        // 放在 LockTerm.load 之前：期内启动可能马上要穿/还原制服，别让旧格式拖到那时才迁。
        StartupHealth.step("Uniform.migratePresets") { com.local.bambi.immersive.Uniform.migratePresets(this) }
        // 手机制服按天换壁纸：还穿着且跨天了就后台换成今天的，并补排明天零点的闹钟。
        StartupHealth.step("Uniform.onAppForeground") { com.local.bambi.immersive.Uniform.onAppForeground(this) }
        // 状态自愈：自由模式下不能停在支配档，否则启动会崩且已存盘
        StartupHealth.step("ImmersivePrefs.sanitizeForFree") { com.local.bambi.immersive.ImmersivePrefs.sanitizeForFree(this, course.mode == com.local.bambi.data.CourseMode.FREE) }
        // AI 接口配置（锁验证用）：读一次当前服务商，后面 ApiClient 直接用
        StartupHealth.step("ApiPrefs.load") { com.local.bambi.net.ApiPrefs.load(this) }
        // 上一次播放若被系统杀掉，「静音通知」设下的勿扰会残留在系统里，
        // 表现是手机一直没声音。启动时兜底还原一次。
        StartupHealth.step("QuietHour.forceReset") { com.local.bambi.immersive.QuietHour.forceReset(this) }
        StartupHealth.step("LockTerm.load") { com.local.bambi.immersive.LockTerm.load(this) }
        StartupHealth.step("ImmersiveSession.init") { com.local.bambi.immersive.ImmersiveSession.init(this) }
        StartupHealth.step("Coyote.load") { com.local.bambi.immersive.Coyote.load(this) }
        StartupHealth.step("Timeline.load") { com.local.bambi.immersive.Timeline.load(this) }
        StartupHealth.step("Held.load") { com.local.bambi.immersive.Held.load(this) }
        // 无障碍之外的第二条执行通道：有「使用情况访问」时，服务被关也能继续拦
        StartupHealth.step("LimitWatchdog.start") { com.local.bambi.immersive.LimitWatchdog.start(this) }
        // 方向锁定一旦变化就记一笔（时间/前台/播放/档位），用来查"用着用着被解锁"到底是谁干的
        StartupHealth.step("RotationWatch.start") { com.local.bambi.immersive.RotationWatch.start(this) }

        // 铃声自愈：只有"制服没穿"时才检查 —— 穿着的时候系统铃声本来就该是制服片段。
        // 这处理的坏状态是：上次还原时缺权限/写失败，标志清了但系统铃声还挂着制服片段。
        // 制服此刻不该穿着、但铃声还挂着制服片段 → 尝试还原（缺权限会发通知，回来再试）
        StartupHealth.step("Uniform.healPendingSound") { com.local.bambi.immersive.Uniform.healPendingSound(this) }
        // 兜底：如果「锁打卡」现在根本不在生效状态（模块关了/档位不对/接口没配齐），
        // 但还留着"等验证"的挂起记录，就把它补成打卡清掉，避免那一天僵在未打卡。
        StartupHealth.step("LockVerify.onGateDisabled") {
            if (!com.local.bambi.lock.LockVerify.gateActive(this)) {
                com.local.bambi.lock.LockVerify.onGateDisabled(this)
            }
        }

        // 一次性迁移：单曲进度键从「计划:天:序号」改成「计划:轮次:天:序号」之后，
        // 第 1 轮里旧键（没轮次的那批）读不到，表现为"当时中断的那天从第 1 首重来"。
        // 这里把旧键补成新键（只补缺的、不覆盖，且只做第 1 轮）。
        StartupHealth.step("ProgressStore.migrateLegacyRoundKeys") {
            val ps = com.local.bambi.player.ProgressStore(this)
            var moved = 0
            plans.forEach { p ->
                if (course(p.id).round == 1) moved += ps.migrateLegacyRoundKeys(p.id)
            }
            if (moved > 0) android.util.Log.i("BambiMigration", "单曲进度迁移 $moved 条")
        }
        // 无障碍服务的常态化看门狗：
        //   * 项圈佩戴中 / 锁定期：激活时已经用无线 ADB 授过 WRITE_SECURE_SETTINGS，
        //     掉了就用它写回系统无障碍列表，不需要用户再操作；
        //   * 没有这个权限（老用户/未激活项圈）或平时开「限制应用」：仍然只提醒，不能
        //     也不会绕过系统权限强行打开。
        // 延迟几秒再判断：进程刚起来时服务可能还在重连，别误报。
        appScope.launch {
            runCatching {
                // 先等 6 秒再判：进程刚起来时服务可能还在重连，别误报。
                kotlinx.coroutines.delay(6_000)
                while (true) {
                    val ctx = this@BambiApp
                    runCatching {
                        com.local.bambi.immersive.BambiAccessibilityService.refreshEnabled(ctx)
                    }
                    val ownerOrTerm = com.local.bambi.admin.DeviceOwner.isOwner(ctx) ||
                        com.local.bambi.immersive.LockTerm.active
                    val holdApps = com.local.bambi.immersive.ImmersivePrefs.full(
                        com.local.bambi.immersive.ImmersivePrefs.holdApps
                    )
                    val needsAttention = !com.local.bambi.immersive.BambiAccessibilityService.usable() &&
                        (ownerOrTerm || (holdApps && !com.local.bambi.immersive.UsageAccess.granted(ctx)))
                    if (needsAttention) {
                        val healed = if (ownerOrTerm) {
                            runCatching {
                                com.local.bambi.immersive.BambiAccessibilityService.reenableWithGrantedPermission(ctx)
                            }.getOrDefault(false)
                        } else {
                            false
                        }
                        // 自动恢复失败（没有 WRITE_SECURE_SETTINGS；老用户/尚未激活项圈）才继续通知。
                        // 用量访问在顶班时不报"完全不生效"，那是误报。
                        if (!healed && holdApps && !com.local.bambi.immersive.UsageAccess.granted(ctx)) {
                            com.local.bambi.notify.ReminderNotifier.showA11yOff(this@BambiApp)
                        }
                    }
                    val delayMs = when {
                        ownerOrTerm && !com.local.bambi.immersive.BambiAccessibilityService.usable() -> 10_000L
                        ownerOrTerm -> 30_000L
                        else -> 60_000L
                    }
                    kotlinx.coroutines.delay(delayMs)
                }
            }
        }
        StartupHealth.step("NotifyStores.load") { com.local.bambi.notify.NotifyStores.load(this) }

        // 偏好要在任何播放之前读好：通知口气、沉浸模式都在别处被查询
        // 全局累计收听时长（项圈门槛的依据）要在 PlayerEngine 之前初始化
        StartupHealth.step("ListenLedger.init") { com.local.bambi.player.ListenLedger.init(this) }
        // 学生证 XP 的“终身完成轮次”：第一次升级时按已有轮次补种一次，之后只增不减
        StartupHealth.step("ListenLedger.seedCompletedRounds") {
            val completed = plans.filter { it.id.isNotBlank() }
                .sumOf { p -> (course(p.id).round - 1).coerceAtLeast(0) }
            com.local.bambi.player.ListenLedger.seedCompletedRounds(completed)
        }
        // 项圈状态：设备所有者身份下把本地状态补写进系统镜像（防清数据洗白）
        StartupHealth.step("Collar.sync") { com.local.bambi.admin.Collar.sync(this) }

        StartupHealth.step("ReminderNotifier.ensureChannel") { ReminderNotifier.ensureChannel(this) }
        StartupHealth.step("AudioStore.init") { AudioStore.init(this) }
        StartupHealth.step("LocationSource.init") { LocationSource.init(this) }
        StartupHealth.step("MapStore.init") { MapStore.init(this) }
        StartupHealth.step("PlayerEngine.init") { PlayerEngine.init(this) }
        StartupHealth.step("ImmersiveSession.init#2") { com.local.bambi.immersive.ImmersiveSession.init(this) }
        // 桌面名字状态机：启动时按真实状态对齐一次（应用可能上次被强杀）
        StartupHealth.step("LauncherState.init") { com.local.bambi.immersive.LauncherState.init(this) }

        // 播放时累计"实际听了多久"。引擎不认识计划和轮次，
        // 所以由这里给它一个键：计划:轮次。轮次变了键会跟着变。
        PlayerEngine.listenKeyProvider = {
            runCatching { "${lastPlayedPlanId}:${course(lastPlayedPlanId).round}" }.getOrNull()
        }

        // 播放状态一变就通知桌面名字状态机（它只在 App 在后台时才真去切）
        appScope.launch {
            var last = PlayerEngine.isPlayingNow()
            PlayerEngine.state.collect { s ->
                if (s.playing != last) {
                    last = s.playing
                    runCatching { com.local.bambi.immersive.LauncherState.onPlaybackChanged(this@BambiApp) }
                }
                // 小组件跟着播放状态刷新（歌曲切换、进度变化都要更新）
                runCatching { com.local.bambi.widget.WidgetUpdater.refresh(this@BambiApp) }
            }
        }

        // 一整天听完了 → 按规则决定要不要打卡 + 缩短锁定期
        PlayerEngine.onDayFinished = { day ->
            // ---- 1) 记账：单步失败留痕，但不能拦住后面的解锁 ----
            runCatching {
                // 打卡要记到**正在听的那套课程**上，不是当前选中的那套
                val repo = course(lastPlayedPlanId)
                val avail = planById(lastPlayedPlanId).availableDays.map { it.dayIndex }

                // 关键：**"能听"和"打卡"是两件事**，这里判的是后者。
                if (repo.canCheckIn(day, avail)) {
                    // 锁打卡：先挂起这一天的打卡，等「锁」页里拍照验证通过再补上。
                    // 规则：必须先开「锁」模块 → 三个档位下都能开「锁打卡」→ 开关开了才拦。
                    val needLock = com.local.bambi.lock.LockVerify.requiredForCheckin(this@BambiApp) &&
                        !com.local.bambi.lock.LockVerify.passed(
                            this@BambiApp, lastPlayedPlanId, repo.round, day
                        )
                    if (needLock) {
                        runCatching {
                            com.local.bambi.lock.LockVerify.setPending(
                                this@BambiApp, lastPlayedPlanId, repo.round, day
                            )
                        }.onFailure { DayFinishDiag.error(this@BambiApp, "setPending", it) }
                    } else {
                        runCatching { repo.markDayCompleted(day, auto = true) }
                            .onFailure { DayFinishDiag.error(this@BambiApp, "markDayCompleted", it) }
                        if (com.local.bambi.data.UiPrefs.showLock) {
                            runCatching { chastity.onDayCompleted(day, manual = false) }
                                .onFailure { DayFinishDiag.error(this@BambiApp, "chastity.onDayCompleted", it) }
                        }
                        // 锁定期：只有"真的听完一天"才推进
                        runCatching { com.local.bambi.immersive.LockTerm.onDayCompleted(this@BambiApp) }
                            .onFailure { DayFinishDiag.error(this@BambiApp, "LockTerm.onDayCompleted", it) }
                    }
                }

                // 收尾（含通关判定）放在 if **外面**
                runCatching { syncRoundComplete() }
                    .onFailure { DayFinishDiag.error(this@BambiApp, "syncRoundComplete", it) }
            }.onFailure { DayFinishDiag.error(this@BambiApp, "onDayFinished.bookkeeping", it) }

            // ---- 2) 解锁 / 收尾：不管账本那步成没成，都必须走到（7.2.21）----
            // 以前这一步和记账包在同一个 runCatching 里：记账中途抛异常
            // （例如 markDayCompleted 成功后 chastity / syncRoundComplete 抛）
            // 会跳过 Held.release → “打卡显示成功，手机还锁着”。
            // 期内：Held 保留，由 LockTerm 的放行码 / 期末码决定；
            // 期外：播完就还回去，不需要码。
            if (com.local.bambi.immersive.LockTerm.active) {
                runCatching {
                    com.local.bambi.immersive.TriggerSound.play(
                        this@BambiApp, com.local.bambi.immersive.TriggerSound.GOOD_GIRL
                    )
                }.onFailure { DayFinishDiag.error(this@BambiApp, "TriggerSound", it) }
            } else {
                runCatching { com.local.bambi.immersive.Held.release(this@BambiApp) }
                    .onFailure { DayFinishDiag.error(this@BambiApp, "Held.release", it) }
                runCatching {
                    com.local.bambi.immersive.TriggerSound.play(
                        this@BambiApp, com.local.bambi.immersive.TriggerSound.GOOD_GIRL
                    )
                }.onFailure { DayFinishDiag.error(this@BambiApp, "TriggerSound", it) }
            }
            // 这一天结束，把运行时接管（音量/勿扰/离开判定）收干净
            // 制服由 shutdown() 在 IO 线程还原（解码原图 + 写系统壁纸，主线程会卡）。
            runCatching { com.local.bambi.immersive.ImmersiveSession.shutdown() }
                .onFailure { DayFinishDiag.error(this@BambiApp, "ImmersiveSession.shutdown", it) }
        }

        StartupHealth.step("LockModule.evaluate") {
            if (com.local.bambi.data.UiPrefs.showLock) chastity.evaluate()
            if (com.local.bambi.data.UiPrefs.showLock) chastity.evaluateMissedDays(course.checkIns().map { it.epochDay }.toSet())
        }

        // 闹钟是一次性的，每次冷启动都重排，避免链断掉
        StartupHealth.step("AlarmScheduler.rescheduleAll") { AlarmScheduler.rescheduleAll(this) }

        // 上次通关的画面如果还没展示过（听的时候进程被回收了、或者手动标记的），
        // 这里补上。syncRoundComplete 自己会判要不要弹。
        syncRoundComplete()
    }

    /**
     * 锁打卡验证通过后补打卡（由 LockVerify 调用）。
     *
     * 规则和 [PlayerEngine.onDayFinished] 里完全一致：
     * 只有"该听的那天"才记账；同时推进锁定期、给软件锁加时、做通关判定。
     */
    fun completeDayAfterLockVerify(planId: String, round: Int, day: Int): Boolean {
        val repo = runCatching { course(planId) }.getOrNull() ?: return false
        if (repo.round != round) return false
        val avail = runCatching {
            planById(planId).availableDays.map { it.dayIndex }
        }.getOrDefault(emptyList())
        if (!repo.canCheckIn(day, avail)) return false

        repo.markDayCompleted(day, auto = true)
        if (com.local.bambi.data.UiPrefs.showLock) chastity.onDayCompleted(day, manual = false)
        runCatching { com.local.bambi.immersive.LockTerm.onDayCompleted(this) }
        syncRoundComplete()
        return true
    }

    /**
     * 提醒该报哪一套课程。
     * 用**上次实际听的那套**，不是当前选中的那套。
     */
    fun duePlan(): Plan = planById(lastPlayedPlanId)

    /** 该听第几天（用于提醒文案和「今日」）。跟着 [duePlan] 走。 */
    fun dueDay(): Int {
        val p = duePlan()
        // 零课程（还没导入资源包）：没有「该听第几天」这回事，返回 0 让调用方跳过
        if (p.id.isBlank()) return 0
        val avail = p.availableDays.map { it.dayIndex }
        if (avail.isEmpty()) return 1
        return course(p.id).firstIncomplete(avail) ?: avail.last()
    }

    // ---------------- 本轮完成的反馈 ----------------

    /**
     * 刚走完一轮时给界面看的数据。null 表示没有待展示的通关。
     * 界面消费掉之后要调 [consumeRoundComplete] 清空，否则返回 App 会反复弹。
     */
    private val _roundComplete = MutableStateFlow<RoundSummary?>(null)
    val roundComplete: StateFlow<RoundSummary?> = _roundComplete.asStateFlow()

    fun consumeRoundComplete() {
        // **要清的是"正在展示的那套课"的标记，不是 lastPlayedPlanId 那套。**
        //
        // 之前清错了对象：展示的可能不是"上次听的那套"，
        // 于是被展示的那套标记一直留着，而每次手动标记完成都会调一次
        // syncRoundComplete()，它又把标记翻出来 —— 表现就是**每标记一天就弹一次通关页**。
        val shown = _roundComplete.value
        _roundComplete.value = null
        if (shown != null) {
            runCatching { course(shown.planId).pendingRoundComplete = 0 }
            Log.i(TAG, "consume: 清掉 ${shown.planId} 的待展示标记（轮次 ${shown.round}）")
        }
    }

    /**
     * 通关收尾。**所有打卡路径之后都要调这里**，这是唯一的判定点。
     *
     * 为什么不能在各自的地方各判一次：打卡有两条路——
     *   1. 播放器把一天放完   （PlayerEngine.onDayFinished）
     *   2. 用户在详情页点「标记完成」
     * 之前只给第 1 条写了通关判定，所以**手动标记最后一天不会弹通关页**，
     * 只会在主界面看到"第 N 轮已完成"。
     *
     * 另外这个判定是**幂等 + 自愈**的：只要发现"这一轮已走完但还没展示过"，
     * 就补上。所以进程被杀、第二天才打开 App 也不会漏掉。
     */
    fun syncRoundComplete() {
        // 之前这里是 runCatching { }，把异常整个吞掉了；而且**只检查
        // lastPlayedPlanId 指向的那一套课**。于是：
        //   手动标记 B 课通关时，lastPlayedPlanId 可能还停在 A 课
        //   -> B 课的完成状态永远扫不到 -> B 课的通关页永远不弹
        // 现在两处都改：显式 catch + 打日志，并且**遍历所有课程**。
        try {
            if (_roundComplete.value != null) {
                Log.i(TAG, "sync: 已经有一屏在等着，跳过")
                return
            }

            // 先把每套课都扫一遍：谁走完了就把它排上（并开新一轮）
            for (plan in plans) {
                val repo = course(plan.id)
                val avail = plan.availableDays.map { it.dayIndex }
                val done = repo.isRoundComplete(avail)
                Log.i(
                    TAG, "sync: 计划=${plan.id} 轮次=${repo.round} " +
                        "待展示=${repo.pendingRoundComplete} 全部完成=$done"
                )
                // 单日导入课程：不开通关页，直接进下一轮（这样每天听完都能再打一次卡）
                if (plan.imported && plan.singleDay && done) {
                    repo.markRoundCompleted()
                    repo.startNewRound()
                    runCatching { com.local.bambi.player.ListenLedger.addCompletedRound() }
                    continue
                }
                if (repo.pendingRoundComplete == 0 && done) {
                    repo.pendingRoundComplete = repo.round
                    repo.markRoundCompleted()
                    repo.startNewRound()
                    runCatching { com.local.bambi.player.ListenLedger.addCompletedRound() }
                    Log.i(
                        TAG, "sync: ${plan.id} 记下待展示轮次 ${repo.pendingRoundComplete}，" +
                            "已开新一轮 ${repo.round}"
                    )
                }
            }

            // 再挑一套有货的展示出来。优先"上次听的那套"，其次按顺序找。
            val ordered = plans.sortedByDescending { it.id == lastPlayedPlanId }
            for (plan in ordered) {
                val repo = course(plan.id)
                val r = repo.pendingRoundComplete
                if (r == 0) continue
                val s = summaryFor(plan, repo, r)
                _roundComplete.value = s
                Log.i(
                    TAG, "sync: 通关页数据就绪 -> 计划=${plan.id} 轮次=${s.round} " +
                        "连续=${s.streakDays} 用时=${s.usedDays} 累计=${s.listenMs}"
                )
                return
            }
            Log.i(TAG, "sync: 所有课程都没有待展示的通关")
        } catch (t: Throwable) {
            Log.e(TAG, "sync 失败（通关页弹不出来就是这里）", t)
        }
    }

    /**
     * 汇总某一轮的数据。
     *
     * 三个数各自的含义：
     *   连续  连续打卡天数（按本地日历日往回数）
     *   用时  本轮从第一次到最后一次打卡跨了几个日历天 —— 跟计划天数一比就知道断没断
     *   累计  本轮实际播放时长（墙钟，重复听会累加）
     */
    private fun summaryFor(plan: Plan, repo: CourseRepository, r: Int): RoundSummary {
        val listenMs = runCatching {
            val ps = com.local.bambi.player.ProgressStore(this)
            ps.listenMs(com.local.bambi.player.ProgressStore.listenKeyOf(plan.id, r))
        }.getOrDefault(0L)
        return RoundSummary(
            planId = plan.id,
            planName = plan.name,
            round = r,
            planDays = plan.availableDays.size,
            streakDays = repo.streak(),
            usedDays = repo.roundUsedDays(r) ?: plan.availableDays.size,
            listenMs = listenMs,
            // 版式在这里定下来，**只掷这一次**。
            // 不能在绘制的地方掷 —— Compose 每次重组都会重新求值。
            heroLayout = java.util.Random().nextBoolean(),
        )
    }
}

/** 「本轮完成」页要显示的数据 */
data class RoundSummary(
    /** 这套课是谁。关掉时要靠它去清对应课程的"待展示"标记。 */
    val planId: String,
    val planName: String,
    val round: Int,
    val planDays: Int,
    val streakDays: Int,
    val usedDays: Int,
    val listenMs: Long,
    /** true = 破格大数字版式，false = 白卡版式。通关那一刻就定好，之后不变。 */
    val heroLayout: Boolean,
)
