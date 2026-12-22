package com.local.bambi

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import android.content.Context
import com.local.bambi.data.CourseRepository
import com.local.bambi.data.Plan
import com.local.bambi.data.PlanLoader
import com.local.bambi.lock.ChastityEngine
import com.local.bambi.lock.LockStore
import com.local.bambi.player.PlayerEngine
import com.local.bambi.startup.AccessibilityWatchdog
import com.local.bambi.startup.AppStartup
import com.local.bambi.startup.PlaybackCoordinator
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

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
