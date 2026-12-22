package com.local.bambi.immersive

/**
 * 锁定期的状态快照（纯数据，可从 prefs 读出/写回；不依赖 Context）。
 * 与 LockTerm 的持久化字段一一对应。
 */
data class LockTermState(
    val active: Boolean = false,
    val countedDays: Int = 0,
    val targetDays: Int = 0,
    val byPlan: Boolean = false,
    val code: String = "",
    val codeReady: Boolean = false,
    val escaped: Int = 0,
    val startedDay: Long = -1L,
    val lastCountedDay: Long = -1L,
    val dailyCode: String = "",
    val dailyCodeReady: Boolean = false,
    val dailyCodeDay: Long = -1L,
    val freeUntil: Long = 0L,
    val codeIssuedAt: Long = 0L,
)

/**
 * 锁定期状态机的纯转移（不读时间、不读 prefs、不生成随机数——全部由调用方传入）。
 *
 * 覆盖：
 *   - begin：开始一期（targetDays 夹在 1..60；每日码/窗口/进度清零，escaped 保留）；
 *   - completeDay：当天完整听完 → 计一天；若到期末（byPlan 看剩余天数，否则 counted>=target）
 *     只亮期末码；否则按 requireCode 发当日码（24h 起算点=播完时刻）或直接放行 24h；
 *   - tryDailyRelease：输当日码的结果与状态（OK 才设置 freeUntil 并清码）；
 *   - tryRelease：期末码解除整期；emergencyStop：记一次 escaped 后结束；
 *   - inFreeWindow / freeRemainingMs / stalled 的判定。
 *
 * 规则与抽取前的 LockTerm 完全一致；LockTerm 只负责读写 prefs、生码、副作用。
 */
object LockTermMachine {

    /** 每日放行窗口长度：24 小时（滚动，不按自然日截断）。 */
    const val FREE_WINDOW_MS = 24L * 60 * 60 * 1000

    const val MAX_TARGET_DAYS = 60

    /** 开始一期（调用方已检查 active=false 等前置条件）。 */
    fun begin(
        current: LockTermState,
        days: Int,
        byPlan: Boolean,
        today: Long,
        endCode: String,
    ): LockTermState = current.copy(
        active = true,
        byPlan = byPlan,
        targetDays = days.coerceIn(1, MAX_TARGET_DAYS),
        countedDays = 0,
        codeReady = false,
        code = endCode,
        startedDay = today,
        lastCountedDay = -1L,
        dailyCode = "",
        dailyCodeReady = false,
        dailyCodeDay = -1L,
        freeUntil = 0L,
    )

    /**
     * 当天完整听完。前置条件（active、!codeReady、今天还没计过）不满足时原样返回。
     *
     * @param remainingDaysInRound 只在 byPlan 时用到（本轮还剩几天没完成）
     * @param newDailyCode 未到期末且 requireCode 时要发的新当日码（由调用方生成传入）
     */
    fun completeDay(
        s: LockTermState,
        today: Long,
        now: Long,
        requireCode: Boolean,
        remainingDaysInRound: Int,
        newDailyCode: String,
    ): LockTermState {
        if (!s.active || s.codeReady) return s
        if (s.lastCountedDay == today) return s
        val advanced = s.copy(countedDays = s.countedDays + 1, lastCountedDay = today)
        val lastDay = if (advanced.byPlan) {
            remainingDaysInRound == 0
        } else {
            advanced.countedDays >= advanced.targetDays
        }
        return when {
            lastDay -> advanced.copy(
                codeReady = true,
                dailyCode = "",
                dailyCodeReady = false,
                dailyCodeDay = today,
                freeUntil = 0L,
            )
            requireCode -> advanced.copy(
                dailyCode = newDailyCode,
                dailyCodeReady = true,
                dailyCodeDay = today,
                codeIssuedAt = now,
            )
            else -> advanced.copy(
                dailyCode = "",
                dailyCodeReady = false,
                dailyCodeDay = today,
                freeUntil = now + FREE_WINDOW_MS,
            )
        }
    }

    /** 输入当日码：放行 24 小时、不结束期。只有 OK 才改状态。 */
    fun tryDailyRelease(
        s: LockTermState,
        input: String,
        now: Long,
    ): Pair<LockTerm.DailyReleaseResult, LockTermState> {
        if (!s.active) return LockTerm.DailyReleaseResult.INACTIVE to s
        if (!s.dailyCodeReady) return LockTerm.DailyReleaseResult.NOT_READY to s
        if (input.trim() != s.dailyCode) return LockTerm.DailyReleaseResult.WRONG to s
        val base = if (s.codeIssuedAt > 0L) s.codeIssuedAt else now
        val until = base + FREE_WINDOW_MS
        if (now >= until) return LockTerm.DailyReleaseResult.EXPIRED to s
        return LockTerm.DailyReleaseResult.OK to s.copy(
            freeUntil = until,
            dailyCodeReady = false,
            dailyCode = "",
        )
    }

    /** 输入期末码：成功返回 (true, 结束后的状态)；未激活视为成功且不改状态。 */
    fun tryRelease(s: LockTermState, input: String): Pair<Boolean, LockTermState> {
        if (!s.active) return true to s
        if (!s.codeReady) return false to s
        if (input.trim() != s.code) return false to s
        return true to ended(s)
    }

    /** 紧急停止：期作废、escaped+1；未激活时原样返回。 */
    fun emergencyStop(s: LockTermState): LockTermState =
        if (!s.active) s else ended(s.copy(escaped = s.escaped + 1))

    /** 结束整期的状态重置（escaped 保留）。 */
    fun ended(s: LockTermState): LockTermState = s.copy(
        active = false,
        codeReady = false,
        code = "",
        countedDays = 0,
        targetDays = 0,
        byPlan = false,
        startedDay = -1L,
        lastCountedDay = -1L,
        dailyCode = "",
        dailyCodeReady = false,
        dailyCodeDay = -1L,
        freeUntil = 0L,
        codeIssuedAt = 0L,
    )

    /** 现在是否处在每日放行窗口里。 */
    fun inFreeWindow(s: LockTermState, now: Long): Boolean =
        s.active && !s.codeReady && s.freeUntil > now

    /** 放行还剩多久；没在放行返回 0。 */
    fun freeRemainingMs(s: LockTermState, now: Long): Long =
        if (!s.active || s.codeReady) 0L else (s.freeUntil - now).coerceAtLeast(0L)

    /** 期还没结束但今天还没听（已听过至少一天）——进度卡住提示用。 */
    fun stalled(s: LockTermState, today: Long): Boolean =
        s.active && !s.codeReady && s.lastCountedDay != today && s.countedDays > 0
}
