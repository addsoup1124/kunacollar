package com.local.bambi.startup

import com.local.bambi.BambiApp
import com.local.bambi.DayFinishDiag
import com.local.bambi.data.UiPrefs
import com.local.bambi.immersive.Held
import com.local.bambi.immersive.ImmersiveSession
import com.local.bambi.immersive.LauncherState
import com.local.bambi.immersive.LockTerm
import com.local.bambi.immersive.TriggerSound
import com.local.bambi.lock.LockVerify
import com.local.bambi.player.PlayerEngine
import com.local.bambi.widget.WidgetUpdater
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * 播放相关的运行期接线（从 BambiApp.onCreate 抽出）：
 *   - PlayerEngine.listenKeyProvider：累计时长按 计划:轮次 记；
 *   - 播放状态收集：通知 LauncherState / 刷新小组件；
 *   - PlayerEngine.onDayFinished：听完一天后的记账 + 解锁/收尾。
 *
 * 只负责「何时做」，具体规则仍在各模块（CourseRepository / LockTerm / Held / ImmersiveSession）。
 * 第 1 段记账任一步失败都不能拦住第 2 段解锁/收尾（7.2.21 的约定）。
 */
object PlaybackCoordinator {

    /** 安装运行期回调；scope 由调用方传入（BambiApp 的进程级 appScope）。 */
    fun install(app: BambiApp, scope: CoroutineScope) {
        // 播放时累计"实际听了多久"。引擎不认识计划和轮次，
        // 所以由这里给它一个键：计划:轮次。轮次变了键会跟着变。
        PlayerEngine.listenKeyProvider = {
            runCatching { "${app.lastPlayedPlanId}:${app.course(app.lastPlayedPlanId).round}" }.getOrNull()
        }

        // 播放状态一变就通知桌面名字状态机（它只在 App 在后台时才真去切）
        scope.launch {
            var last = PlayerEngine.isPlayingNow()
            PlayerEngine.state.collect { s ->
                if (s.playing != last) {
                    last = s.playing
                    runCatching { LauncherState.onPlaybackChanged(app) }
                }
                // 小组件跟着播放状态刷新（歌曲切换、进度变化都要更新）
                runCatching { WidgetUpdater.refresh(app) }
            }
        }

        // 一整天听完了 → 按规则决定要不要打卡 + 缩短锁定期
        PlayerEngine.onDayFinished = { day -> handleDayFinished(app, day) }
    }

    /**
     * 一整天听完后的处理。拆成两段：
     *   1) 记账（单步失败留痕，但不能拦住后面的解锁）
     *   2) 解锁 / 收尾（不管账本那步成没成，都必须走到）
     */
    fun handleDayFinished(app: BambiApp, day: Int) {
        // ---- 1) 记账：单步失败留痕，但不能拦住后面的解锁 ----
        runCatching {
            // 打卡要记到**正在听的那套课程**上，不是当前选中的那套
            val repo = app.course(app.lastPlayedPlanId)
            val avail = app.planById(app.lastPlayedPlanId).availableDays.map { it.dayIndex }

            // 关键：**"能听"和"打卡"是两件事**，这里判的是后者。
            if (repo.canCheckIn(day, avail)) {
                // 锁打卡：先挂起这一天的打卡，等「锁」页里拍照验证通过再补上。
                // 规则：必须先开「锁」模块 → 三个档位下都能开「锁打卡」→ 开关开了才拦。
                val needLock = LockVerify.requiredForCheckin(app) &&
                    !LockVerify.passed(app, app.lastPlayedPlanId, repo.round, day)
                if (needLock) {
                    runCatching {
                        LockVerify.setPending(app, app.lastPlayedPlanId, repo.round, day)
                    }.onFailure { DayFinishDiag.error(app, "setPending", it) }
                } else {
                    runCatching { repo.markDayCompleted(day, auto = true) }
                        .onFailure { DayFinishDiag.error(app, "markDayCompleted", it) }
                    if (UiPrefs.showLock) {
                        runCatching { app.chastity.onDayCompleted(day, manual = false) }
                            .onFailure { DayFinishDiag.error(app, "chastity.onDayCompleted", it) }
                    }
                    // 锁定期：只有"真的听完一天"才推进
                    runCatching { LockTerm.onDayCompleted(app) }
                        .onFailure { DayFinishDiag.error(app, "LockTerm.onDayCompleted", it) }
                }
            }

            // 收尾（含通关判定）放在 if **外面**
            runCatching { app.syncRoundComplete() }
                .onFailure { DayFinishDiag.error(app, "syncRoundComplete", it) }
        }.onFailure { DayFinishDiag.error(app, "onDayFinished.bookkeeping", it) }

        // ---- 2) 解锁 / 收尾：不管账本那步成没成，都必须走到（7.2.21）----
        // 以前这一步和记账包在同一个 runCatching 里：记账中途抛异常
        // （例如 markDayCompleted 成功后 chastity / syncRoundComplete 抛）
        // 会跳过 Held.release → “打卡显示成功，手机还锁着”。
        // 期内：Held 保留，由 LockTerm 的放行码 / 期末码决定；
        // 期外：播完就还回去，不需要码。
        if (LockTerm.active) {
            runCatching {
                TriggerSound.play(app, TriggerSound.GOOD_GIRL)
            }.onFailure { DayFinishDiag.error(app, "TriggerSound", it) }
        } else {
            runCatching { Held.release(app) }
                .onFailure { DayFinishDiag.error(app, "Held.release", it) }
            runCatching {
                TriggerSound.play(app, TriggerSound.GOOD_GIRL)
            }.onFailure { DayFinishDiag.error(app, "TriggerSound", it) }
        }
        // 这一天结束，把运行时接管（音量/勿扰/离开判定）收干净
        // 制服由 shutdown() 在 IO 线程还原（解码原图 + 写系统壁纸，主线程会卡）。
        // dayFinished = true：期外听完当天全套，记下「当前队列日已释放」，
        // 之后睡眠模式/自动续播继续循环也不把制服重新穿上。
        runCatching { ImmersiveSession.shutdown(dayFinished = true) }
            .onFailure { DayFinishDiag.error(app, "ImmersiveSession.shutdown", it) }
    }

    /**
     * 锁打卡验证通过后补打卡（由 LockVerify 调用；原 BambiApp.completeDayAfterLockVerify）。
     * 规则和 [handleDayFinished] 的记账段一致：只有"该听的那天"才记账；
     * 同时推进锁定期、给软件锁加时、做通关判定。
     */
    fun completeDayAfterLockVerify(app: BambiApp, planId: String, round: Int, day: Int): Boolean {
        val repo = runCatching { app.course(planId) }.getOrNull() ?: return false
        if (repo.round != round) return false
        val avail = runCatching {
            app.planById(planId).availableDays.map { it.dayIndex }
        }.getOrDefault(emptyList())
        if (!repo.canCheckIn(day, avail)) return false

        repo.markDayCompleted(day, auto = true)
        if (UiPrefs.showLock) app.chastity.onDayCompleted(day, manual = false)
        runCatching { LockTerm.onDayCompleted(app) }
        app.syncRoundComplete()
        return true
    }
}
