package com.local.bambi.immersive

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * 手机制服所有状态变更（标记清理 + apply/refresh/restore）的唯一串行入口。
 *
 * 规则：
 *  * 所有任务在同一个 IO Scope + [Mutex] 上串行；锁内一律重新读取最新状态，按 [UniformPolicy] 计算目标态，
 *    不在主线程做「读状态 → 决定 → 异步执行」的旧判断。
 *  * [UniformIntentGate] 是意图代号：每次提交新任务（含界面开关、锁定期开始/结束、听完收尾、前后台）都会递增；
 *    异步任务（含 sync / restoreLatest / onAppForeground）拿到锁后发现代号已过期就丢弃，避免旧任务覆盖新用户操作
 *    （如旧还原任务把用户刚重新打开的制服脱掉）。
 *  * 持久意图与执行分离：听完收尾（[finishDay]）与锁定期结束（LockTerm.end）都在调用线程**同步**落盘
 *    「待还原 / 已释放日键」，再交给代号受检的 [restoreLatest] 执行；即使执行任务被更新意图丢弃，
 *    只要用户没有撤销该意图，后续对账看到 pending 就会按最新状态完成还原。
 */
internal object UniformQueue {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()
    private val gate = UniformIntentGate()

    /**
     * 提交一次按最新状态的目标态对账（异步、可丢弃过期任务）。
     * [reapplyAfterRestore]：传 true 表示本次对账允许在「还原旧待办成功后」补穿当前队列日制服
     * （仅 ImmersiveSession.reconcile 传；前后台/锁定期入口不传，避免误补穿）。
     */
    fun sync(
        ctx: Context,
        prepare: ((Context) -> Unit)? = null,
        reapplyAfterRestore: Boolean = false,
    ) {
        val appCtx = ctx.applicationContext
        val gen = gate.submit()
        scope.launch {
            mutex.withLock {
                if (!gate.isLatest(gen)) return@withLock
                runCatching { prepare?.invoke(appCtx) }
                runCatching { executeLocked(appCtx, reapplyAfterRestore) }
            }
        }
    }

    /**
     * 排一个「只做还原」的任务：提交时取新代号并丢弃更早排队的对账任务；
     * 拿到锁后必须仍是当前最新代号才执行，过期（说明其后又提交了更新的用户/对账意图）就丢弃。
     *
     * 持久意图与执行分离：finishDay / LockTerm.end 在调用线程已先同步落盘「待还原 + 已释放日键」，
     * 所以本任务即使被丢掉，意图也不会丢——若没有更新的用户撤销操作，后续任何对账任务看到 pending
     * 都会执行 RESTORE；若用户随后主动重开制服（syncBlocking 清标记并穿戴），本任务已过期、不会把新穿的制服脱掉。
     */
    fun restoreLatest(ctx: Context) {
        val appCtx = ctx.applicationContext
        val gen = gate.submit()
        scope.launch {
            mutex.withLock {
                if (!gate.isLatest(gen)) return@withLock
                runCatching { Uniform.restore(appCtx) }
            }
        }
    }

    /**
     * 当天听完（[dayFinished] = true）/ 关闭模式（false）的收尾：
     * ① 在调用线程**同步**落盘持久意图（当天听完且开关生效时写「今日已释放」并原子带上「待还原」；
     *    否则仅写待还原）——此时没有任何更新的任务能插到它前面，所以它不会迟到覆盖用户的后续操作；
     * ② 再交给代号受检的 [restoreLatest] 执行还原：若用户随后立即重开制服（syncBlocking 会清标记并穿戴），
     *    本次还原任务因代号过期被丢弃；若没有新操作 / 只是睡眠续播的 reconcile 先到，则持久标记让
     *    该对账按最新状态完成 RESTORE，意图不丢。
     */
    fun finishDay(ctx: Context, dayFinished: Boolean) {
        val appCtx = ctx.applicationContext
        val dayKey = com.local.bambi.player.PlayerEngine.currentDayKey()
        runCatching {
            val needRestore = Uniform.isApplied(appCtx) || Uniform.isRestorePending(appCtx)
            if (dayFinished && ImmersivePrefs.active(ImmersivePrefs.holdUniform)) {
                Uniform.markDayFinished(appCtx, dayKey, pendingRestore = needRestore)
            } else if (needRestore) {
                Uniform.markRestorePending(appCtx)
            }
        }
        restoreLatest(appCtx)
    }

    /**
     * 阻塞式串行执行（界面已在 IO 线程时使用），返回 apply 失败文案（空串 = 正常）。
     * 递增代号：本次用户意图之后，之前排队的旧任务全部作废。
     */
    fun syncBlocking(ctx: Context, prepare: ((Context) -> Unit)? = null): String {
        val appCtx = ctx.applicationContext
        return runBlocking {
            gate.submit()
            mutex.withLock {
                runCatching { prepare?.invoke(appCtx) }
                executeLocked(appCtx)
            }
        }
    }

    /**
     * 阻塞式还原（资源页等需要“先还原再继续后续操作”的场景使用）；
     * 与其它制服任务串行，新的代号会丢弃更早排队的对账任务。
     */
    fun restoreBlocking(ctx: Context) {
        val appCtx = ctx.applicationContext
        runBlocking {
            gate.submit()
            mutex.withLock { runCatching { Uniform.restore(appCtx) } }
        }
    }

    /**
     * 回到前台：继续未完成的还原（失败重试）、迁移旧铃声、按最新目标态维持或补穿。
     * 锁定期内残留的待还原/已释放标记在这里被同步清掉（Uniform.uniformShouldBeOn 也已按锁定期兜底）。
     */
    fun onAppForeground(ctx: Context) {
        val appCtx = ctx.applicationContext
        val gen = gate.submit()
        scope.launch {
            mutex.withLock {
                if (!gate.isLatest(gen)) return@withLock
                runCatching {
                    if (LockTerm.active) {
                        Uniform.clearRestorePending(appCtx)
                        Uniform.clearDayReleased(appCtx)
                    } else if (Uniform.isRestorePending(appCtx)) {
                        Uniform.log(appCtx, "发现待还原制服，前台重试还原")
                    }
                    // 旧版把铃声片段留在公共 Ringtones；穿着制服升级后迁移到 Android/media/<包名>/
                    UniformExtras.migrateLegacySoundIfNeeded(appCtx)
                    executeLocked(appCtx)
                    // 仍处于正式穿着时按天维护：跨天重贴当天壁纸，被改离则拉回。
                    if (Uniform.uniformShouldBeOn(appCtx)) {
                        if (Uniform.isStaleForToday(appCtx)) Uniform.refreshWallpaperForToday(appCtx)
                        else Uniform.enforceWallpaperIfChanged(appCtx)
                    }
                }
            }
        }
    }

    /** 调用方须已持有 [mutex]。 */
    private fun executeLocked(appCtx: Context, reapplyAfterRestore: Boolean = false): String {
        val lockedTerm = LockTerm.active
        val hold = ImmersivePrefs.active(ImmersivePrefs.holdUniform)
        val applied = Uniform.isApplied(appCtx)
        val pending = Uniform.isRestorePending(appCtx)
        val released = Uniform.isDayReleased(appCtx)
        val stale = applied && Uniform.isStaleForToday(appCtx)
        if (lockedTerm) {
            // 锁定期内整期穿着：残留的待还原 / 已释放留给旧状态作废，否则 uniformShouldBeOn 会变 false。
            Uniform.clearRestorePending(appCtx)
            Uniform.clearDayReleased(appCtx)
        }
        val action = UniformPolicy.target(
            lockedTerm = lockedTerm,
            holdUniform = hold,
            applied = applied,
            restorePending = pending,
            dayReleased = released,
            stale = stale,
        )
        return when (action) {
            UniformAction.IDLE -> ""
            UniformAction.APPLY -> Uniform.apply(appCtx)
            UniformAction.REFRESH -> {
                Uniform.refreshWallpaperForToday(appCtx)
                ""
            }
            UniformAction.RESTORE -> {
                val restored = Uniform.restore(appCtx)
                if (restored && reapplyAfterRestore &&
                    UniformPolicy.shouldReapplyAfterRestore(
                        lockedTerm = LockTerm.active,
                        holdUniform = ImmersivePrefs.active(ImmersivePrefs.holdUniform),
                        applied = Uniform.isApplied(appCtx),
                        restorePending = Uniform.isRestorePending(appCtx),
                        dayReleased = Uniform.isDayReleased(appCtx),
                    )
                ) {
                    // 旧还原失败跨到新的一天/新一轮：还原成功后同一串行任务里补穿新队列日制服。
                    Uniform.apply(appCtx)
                } else ""
            }
        }
    }
}
