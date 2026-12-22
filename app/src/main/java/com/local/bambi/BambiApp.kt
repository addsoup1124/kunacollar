package com.local.bambi

import android.app.Application
import android.content.Context
import com.local.bambi.data.CourseRepository
import com.local.bambi.data.Plan
import com.local.bambi.lock.ChastityEngine
import com.local.bambi.lock.LockStore
import com.local.bambi.player.PlayerEngine
import com.local.bambi.startup.AccessibilityWatchdog
import com.local.bambi.startup.AppStartup
import com.local.bambi.startup.PlaybackCoordinator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.StateFlow

/**
 * 应用级单例：只保留进程级 scope、全局模块句柄（chastity）、
 * 课程注册表委托、锁打卡补记与通关协调器入口。
 *
 * 启动顺序在 `startup/AppStartup`，运行期回调在
 * `startup/PlaybackCoordinator` + `startup/AccessibilityWatchdog`，
 * 课程状态在 `CourseRegistry`，通关在 `RoundCompletionController`。
 */
class BambiApp : Application() {

    /**
     * 界面语言在这里落定（跟随系统 / 中文 / English）。
     * 必须在 onCreate 之前包好：onCreate 里就要读一堆本地化文案。
     */
    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(com.local.bambi.i18n.LocalePrefs.wrap(base))
    }

    companion object {
        /** 通关链路的日志标签（历史名称）。 */
        const val TAG = "BambiRound"

        /** 全局单例：LauncherState 这类没有 Context 参数的地方要读课程状态。 */
        lateinit var instance: BambiApp
            private set
    }

    /** 跟随进程的协程作用域（不随 Activity 走）。 */
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    /** 课程状态 / 仓库缓存的注册表（从本类抽出的第 4 层）。 */
    private val courses by lazy { CourseRegistry(this) }

    // ---- 课程注册表委托（调用点仍用 app.plans / app.course(...) 等原 API） ----
    val plans: List<Plan> get() = courses.plans
    fun reloadPlans() = courses.reloadPlans()

    var activePlanId: String
        get() = courses.activePlanId
        set(v) { courses.activePlanId = v }

    var lastPlayedPlanId: String
        get() = courses.lastPlayedPlanId
        set(v) { courses.lastPlayedPlanId = v }

    fun planById(id: String): Plan = courses.planById(id)
    val activePlan: Plan get() = courses.activePlan
    val plan: Plan get() = courses.plan
    fun course(planId: String = activePlanId): CourseRepository = courses.course(planId)
    val course: CourseRepository get() = courses.course
    fun duePlan(): Plan = courses.duePlan()
    fun dueDay(): Int = courses.dueDay()

    /** 自定义课程编辑器开关（不是扫描开关，也不是导入开关）。 */
    val customCourseEditing: Boolean = BuildConfig.IMPORT_ENABLED

    /** 贞操锁 / 禁欲模块（全局，不分课程） */
    val chastity: ChastityEngine by lazy { ChastityEngine(LockStore(this), this) }

    override fun onCreate() {
        super.onCreate()
        instance = this
        AppStartup.initialize(this)
        AccessibilityWatchdog.start(this, appScope)
        PlaybackCoordinator.install(this, appScope)
        AppStartup.afterCallbacks(this)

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

    // ---------------- 本轮完成的反馈 ----------------

    private val roundCompletion by lazy {
        RoundCompletionController(
            ctx = this,
            plans = { plans },
            course = { id -> course(id) },
            lastPlayedPlanId = { lastPlayedPlanId },
        )
    }

    /**
     * 刚走完一轮时给界面看的数据。null 表示没有待展示的通关。
     * 界面消费掉之后要调 [consumeRoundComplete] 清空，否则返回 App 会反复弹。
     */
    val roundComplete: StateFlow<RoundSummary?> get() = roundCompletion.roundComplete

    fun consumeRoundComplete() = roundCompletion.consume()

    /** 通关收尾：所有打卡路径之后都要调这里。实现见 [RoundCompletionController]。 */
    fun syncRoundComplete() = roundCompletion.sync()
}
