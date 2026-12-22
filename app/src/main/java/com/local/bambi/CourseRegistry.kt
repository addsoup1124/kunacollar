package com.local.bambi

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.local.bambi.data.CourseGate
import com.local.bambi.data.CourseRepository
import com.local.bambi.data.Plan
import com.local.bambi.data.PlanLoader

/**
 * 课程注册表 + 仓库缓存（从 BambiApp 抽出的第 4 层）。
 *
 * 负责：
 *   - plans 的 Compose 状态（导入/删除课程后 reloadPlans 触发界面重组）；
 *   - activePlanId / lastPlayedPlanId（存着的 id 失效时回退默认课程）；
 *   - 每套课程一个 CourseRepository 的缓存；
 *   - planById / activePlan / duePlan / dueDay。
 *
 * 依赖只有 Context（BambiApp 传入 this），不再依赖 BambiApp 具体类型。
 * 数据格式与键名完全没变（prefs "plans" 的 active / lastPlayed，共享 course3）。
 */
class CourseRegistry(private val ctx: Context) {

    var plans: List<Plan> by mutableStateOf(emptyList())
        private set

    private val planPrefs by lazy { ctx.getSharedPreferences("plans", Context.MODE_PRIVATE) }

    /** 存着的 planId 可能指向这个版本里没有的课程 → 当没存过，退回默认课程。 */
    private fun validPlanId(key: String): String? =
        planPrefs.getString(key, null)?.takeIf { v -> plans.any { it.id == v } }

    var activePlanId: String
        get() = validPlanId("active")
            ?: plans.firstOrNull { it.installed }?.id
            ?: plans.firstOrNull()?.id
            ?: ""
        set(v) = planPrefs.edit().putString("active", v).apply()

    /**
     * 上一次实际开始听的课程。提醒/今天该听哪天的判定必须按它来，不能按 activePlanId：
     * 选中哪套和在听哪套是两件事。
     */
    var lastPlayedPlanId: String
        get() = validPlanId("lastPlayed")
            ?: plans.firstOrNull { it.installed }?.id
            ?: activePlanId
        set(v) = planPrefs.edit().putString("lastPlayed", v).apply()

    /** 按 id 找课程，找不到就退回当前课程。 */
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

    /** 一套课程都没有时的占位（瘦包装好、还没导入资源包 = 正常状态）。 */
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

    /** 兼容旧调用点：不指定课程时就是当前课程。 */
    val plan: Plan get() = activePlan

    private val repoCache = HashMap<String, CourseRepository>()

    /** 每套课程一个独立的进度仓库，按 planId 分命名空间；同一 planId 共用一个实例。 */
    fun course(planId: String = activePlanId): CourseRepository =
        repoCache.getOrPut(planId) { CourseRepository(ctx, planId) }

    val course: CourseRepository get() = course(activePlanId)

    /**
     * 重新扫描课程表（导入 / 删除 / 编辑后调）。
     * 扫描一律放开（includeImported = true）：能不能导入是界面上的事，
     * 发布版导入的课程也必须能被加载出来。
     */
    fun reloadPlans() {
        plans = runCatching { PlanLoader.loadAll(ctx, includeImported = true) }.getOrDefault(plans)
    }

    /** 提醒该报哪一套课程：上次实际听的那套。 */
    fun duePlan(): Plan = planById(lastPlayedPlanId)

    /** 该听第几天（提醒文案 / 今日）。纯判定在 [CourseGate.dueDay]。 */
    fun dueDay(): Int {
        val p = duePlan()
        // 零课程（还没导入资源包）：没有「该听第几天」这回事，返回 0 让调用方跳过
        if (p.id.isBlank()) return 0
        val avail = p.availableDays.map { it.dayIndex }
        return CourseGate.dueDay(avail, course(p.id).firstIncomplete(avail))
    }
}
