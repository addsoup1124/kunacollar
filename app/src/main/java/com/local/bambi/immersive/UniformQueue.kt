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
 *  * 决策与状态转换在 [UniformQueueActions]（纯 Kotlin，由 [UniformQueuePort] 提供平台操作），
 *    本对象只负责调度、加锁、代号校验与 Android 端口实现；顺序/竞态由 JVM 测试 UniformQueueCoreTest 覆盖。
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
                gate.runIfLatest(gen) {
                    runCatching {
                        UniformQueueActions.runSync(
                            AndroidUniformPort(appCtx),
                            prepare = { prepare?.invoke(appCtx) },
                            reapplyAfterRestore = reapplyAfterRestore,
                        )
                    }
                }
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
                gate.runIfLatest(gen) {
                    runCatching { UniformQueueActions.runRestore(AndroidUniformPort(appCtx)) }
                }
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
            UniformQueueActions.persistFinish(AndroidUniformPort(appCtx), dayFinished, dayKey)
        }
        restoreLatest(appCtx)
    }

    /**
     * 阻塞式串行执行（界面已在 IO 线程时使用），返回 apply 失败文案（空串 = 正常）。
     * 递增代号：本次用户意图之后，之前排队的旧任务全部作废；本任务本身不自弃。
     */
    fun syncBlocking(ctx: Context, prepare: ((Context) -> Unit)? = null): String {
        val appCtx = ctx.applicationContext
        return runBlocking {
            gate.submit()
            mutex.withLock {
                runCatching {
                    UniformQueueActions.runSync(
                        AndroidUniformPort(appCtx),
                        prepare = { prepare?.invoke(appCtx) },
                        reapplyAfterRestore = false,
                    )
                }.getOrElse { "" }
            }
        }
    }

    /**
     * 阻塞式还原（资源页等需要“先还原再继续后续操作”的场景使用）；
     * 与其它制服任务串行，新的代号会丢弃更早排队的对账任务；本任务本身不自弃。
     */
    fun restoreBlocking(ctx: Context) {
        val appCtx = ctx.applicationContext
        runBlocking {
            gate.submit()
            mutex.withLock {
                runCatching { UniformQueueActions.runRestore(AndroidUniformPort(appCtx)) }
            }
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
                gate.runIfLatest(gen) {
                    runCatching { UniformQueueActions.runForeground(AndroidUniformPort(appCtx)) }
                }
            }
        }
    }
}

/** [UniformQueuePort] 的生产实现：把端口操作映射到 Android 单例。 */
private class AndroidUniformPort(private val ctx: Context) : UniformQueuePort {
    override fun lockedTerm(): Boolean = LockTerm.active
    override fun holdUniform(): Boolean = ImmersivePrefs.active(ImmersivePrefs.holdUniform)
    override fun isApplied(): Boolean = Uniform.isApplied(ctx)
    override fun isRestorePending(): Boolean = Uniform.isRestorePending(ctx)
    override fun isDayReleased(): Boolean = Uniform.isDayReleased(ctx)
    override fun isStaleForToday(): Boolean = Uniform.isStaleForToday(ctx)
    override fun clearRestorePending() { Uniform.clearRestorePending(ctx) }
    override fun clearDayReleased() { Uniform.clearDayReleased(ctx) }
    override fun apply(): String = Uniform.apply(ctx)
    override fun refresh(): Boolean = Uniform.refreshWallpaperForToday(ctx)
    override fun restore(): Boolean = Uniform.restore(ctx)
    override fun markDayFinished(dayKey: String, pendingRestore: Boolean) =
        Uniform.markDayFinished(ctx, dayKey, pendingRestore)
    override fun markRestorePending() { Uniform.markRestorePending(ctx) }
    override fun migrateLegacySound() { UniformExtras.migrateLegacySoundIfNeeded(ctx) }
    override fun uniformShouldBeOn(): Boolean = Uniform.uniformShouldBeOn(ctx)
    override fun enforceWallpaperIfChanged(): Boolean = Uniform.enforceWallpaperIfChanged(ctx)
    override fun log(msg: String) { Uniform.log(ctx, msg) }
}
