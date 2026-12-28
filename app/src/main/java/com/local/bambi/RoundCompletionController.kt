package com.local.bambi

import android.content.Context
import android.util.Log
import com.local.bambi.data.CourseRepository
import com.local.bambi.data.Plan
import com.local.bambi.player.ListenLedger
import com.local.bambi.player.ProgressStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 本轮通关的协调器（从 BambiApp 抽出的第 3 层）：
 *   - 「这一轮刚走完、还没给用户看」的标记在每个 CourseRepository 里；
 *   - 这里负责遍历所有课程、把该开的新一轮开掉、挑一套有待展示标记的课，
 *     把 [RoundSummary] 放进 StateFlow 给界面看；
 *   - consume() 清掉正在展示那套课的待展示标记。
 *
 * 依赖通过构造函数注入（Context / plans / course / lastPlayedPlanId），
 * 不再直接依赖 BambiApp 单例。同步规则（单日导入课直接开下一轮、
 * 每套课完成只排一次、优先上次听的那套）与抽取前完全一致。
 */
class RoundCompletionController(
    private val ctx: Context,
    private val plans: () -> List<Plan>,
    private val course: (String) -> CourseRepository,
    private val lastPlayedPlanId: () -> String,
) {
    private val _roundComplete = MutableStateFlow<RoundSummary?>(null)
    val roundComplete: StateFlow<RoundSummary?> = _roundComplete.asStateFlow()

    fun consume() {
        // **要清的是"正在展示的那套课"的标记，不是 lastPlayedPlanId 那套。**
        // 之前清错了对象：展示的可能不是"上次听的那套"，于是被展示的那套标记一直留着，
        // 而每次手动标记完成都会调一次 sync()，它又把标记翻出来 —— 每标记一天就弹一次通关页。
        val shown = _roundComplete.value
        _roundComplete.value = null
        if (shown != null) {
            runCatching { course(shown.planId).pendingRoundComplete = 0 }
            Log.i(TAG, "consume: 清掉 ${shown.planId} 的待展示标记（轮次 ${shown.round}）")
        }
    }

    /**
     * 通关收尾。**所有打卡路径之后都要调这里**，这是唯一的判定点（幂等 + 自愈）。
     * 只要发现"这一轮已走完但还没展示过"，就补上；进程被杀、第二天打开也不会漏。
     */
    fun sync() {
        try {
            if (_roundComplete.value != null) {
                Log.i(TAG, "sync: 已经有一屏在等着，跳过")
                return
            }

            // 先把每套课都扫一遍：谁走完了就把它排上（并开新一轮）
            val all = plans()
            for (plan in all) {
                val repo = course(plan.id)
                val avail = plan.availableDays.map { it.dayIndex }
                val done = repo.isRoundComplete(avail)
                Log.i(
                    TAG, "sync: 计划=${plan.id} 轮次=${repo.round} " +
                        "待展示=${repo.pendingRoundComplete} 全部完成=$done"
                )
                // 单日导入课程：不开通关页，直接进下一轮（这样每天听完都能再打一次卡）
                if (plan.imported && plan.singleDay && done) {
                    // 旧的一轮照片不能因为开了新一轮就“消失”：整轮归档，展览柜「往期存档」里还能看。
                    runCatching { com.local.bambi.lock.LockGallery.archiveRound(ctx, plan.id, repo.round) }
                    repo.markRoundCompleted()
                    repo.startNewRound()
                    runCatching { ListenLedger.addCompletedRound() }
                    continue
                }
                if (repo.pendingRoundComplete == 0 && done) {
                    // 先把这一轮的照片整轮归档（轮回还没 +1 之前取当前轮次）。
                    runCatching { com.local.bambi.lock.LockGallery.archiveRound(ctx, plan.id, repo.round) }
                    repo.pendingRoundComplete = repo.round
                    repo.markRoundCompleted()
                    repo.startNewRound()
                    runCatching { ListenLedger.addCompletedRound() }
                    Log.i(
                        TAG, "sync: ${plan.id} 记下待展示轮次 ${repo.pendingRoundComplete}，" +
                            "已开新一轮 ${repo.round}"
                    )
                }
            }

            // 再挑一套有货的展示出来。优先"上次听的那套"，其次按顺序找。
            val ordered = all.sortedByDescending { it.id == lastPlayedPlanId() }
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
     *   连续  连续打卡天数（按本地日历日往回数）
     *   用时  本轮从第一次到最后一次打卡跨了几个日历天
     *   累计  本轮实际播放时长（墙钟，重复听会累加）
     */
    private fun summaryFor(plan: Plan, repo: CourseRepository, r: Int): RoundSummary {
        val listenMs = runCatching {
            val ps = ProgressStore(ctx)
            ps.listenMs(ProgressStore.listenKeyOf(plan.id, r))
        }.getOrDefault(0L)
        return RoundSummary(
            planId = plan.id,
            planName = plan.name,
            round = r,
            planDays = plan.availableDays.size,
            streakDays = repo.streak(),
            usedDays = repo.roundUsedDays(r) ?: plan.availableDays.size,
            listenMs = listenMs,
            // 版式在这里定下来，**只掷这一次**。不能在绘制的地方掷 —— Compose 重组会重新求值。
            heroLayout = java.util.Random().nextBoolean(),
        )
    }

    private companion object {
        const val TAG = "BambiRound"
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
