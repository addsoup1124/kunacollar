package com.local.bambi.immersive

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicLong

/**
 * 手机制服所有状态变更（标记清理 + apply/refresh/restore）的唯一串行入口。
 *
 * 规则：
 *  * 所有任务在同一个 IO Scope + [Mutex] 上串行；锁内一律重新读取最新状态，按 [UniformPolicy] 计算目标态，
 *    不在主线程做「读状态 → 决定 → 异步执行」的旧判断。
 *  * [generation] 是意图代号：每次提交新任务（含界面开关、锁定期开始/结束、听完收尾、前后台）都会递增；
 *    排队中的旧任务拿到锁后发现代号已过期就丢弃，避免例如锁定期结束后旧的对账任务又把制服穿上。
 *  * 「写入持久标记」的收尾任务（[finishDay]）无论代号是否过期都必须先把标记落盘。
 */
internal object UniformQueue {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()
    private val generation = AtomicLong(0L)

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
        val gen = generation.incrementAndGet()
        scope.launch {
            mutex.withLock {
                if (gen != generation.get()) return@withLock
                runCatching { prepare?.invoke(appCtx) }
                runCatching { executeLocked(appCtx, reapplyAfterRestore) }
            }
        }
    }

    /**
     * 还原（锁定期结束）：新的代号会丢弃更早排队的对账任务，但本任务自身**不按代号丢弃**。
     * 锁定期结束的意图由 LockTerm.end 先同步落盘（待还原 + 已释放日键），之后任何后到的
     * 对账任务都会看到 pending 而走 RESTORE；本任务拿到锁后执行 restore 也是幂等的。
     */
    fun restoreLatest(ctx: Context) {
        val appCtx = ctx.applicationContext
        generation.incrementAndGet()
        scope.launch {
            mutex.withLock {
                runCatching { Uniform.restore(appCtx) }
            }
        }
    }

    /**
     * 当天听完（[dayFinished] = true）/ 关闭模式（false）的收尾：
     * 先在锁内线程持久化标记（dayFinished + 开关生效时写「今日已释放」，并原子带上「待还原」），
     * 再执行还原。标记写入始终执行，不因代号过期被丢弃；还原由 [Uniform.restore] 自身按锁定期/状态幂等。
     */
    fun finishDay(ctx: Context, dayFinished: Boolean) {
        val appCtx = ctx.applicationContext
        // 日键在调用线程（主线程）捕获，避免排队期间状态变化导致记错日期。
        val dayKey = com.local.bambi.player.PlayerEngine.currentDayKey()
        generation.incrementAndGet()
        scope.launch {
            mutex.withLock {
                runCatching {
                    // 竞态保护：若队列已切到另一天（用户马上开始了新一天/重听旧日），
                    // 这次旧日的听完收尾不得覆盖新一天的穿着/释放状态，交给新一天自己的对账处理。
                    val currentKey = com.local.bambi.player.PlayerEngine.currentDayKey()
                    if (currentKey.isNotEmpty() && currentKey != dayKey) return@withLock
                    val needRestore = Uniform.isApplied(appCtx) || Uniform.isRestorePending(appCtx)
                    if (dayFinished && ImmersivePrefs.active(ImmersivePrefs.holdUniform)) {
                        Uniform.markDayFinished(appCtx, dayKey, pendingRestore = needRestore)
                    } else if (needRestore) {
                        Uniform.markRestorePending(appCtx)
                    }
                    Uniform.restore(appCtx)
                }
            }
        }
    }

    /**
     * 阻塞式串行执行（界面已在 IO 线程时使用），返回 apply 失败文案（空串 = 正常）。
     * 递增代号：本次用户意图之后，之前排队的旧任务全部作废。
     */
    fun syncBlocking(ctx: Context, prepare: ((Context) -> Unit)? = null): String {
        val appCtx = ctx.applicationContext
        return runBlocking {
            generation.incrementAndGet()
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
            generation.incrementAndGet()
            mutex.withLock { runCatching { Uniform.restore(appCtx) } }
        }
    }

    /**
     * 回到前台：继续未完成的还原（失败重试）、迁移旧铃声、按最新目标态维持或补穿。
     * 锁定期内残留的待还原/已释放标记在这里被同步清掉（Uniform.uniformShouldBeOn 也已按锁定期兜底）。
     */
    fun onAppForeground(ctx: Context) {
        val appCtx = ctx.applicationContext
        val gen = generation.incrementAndGet()
        scope.launch {
            mutex.withLock {
                if (gen != generation.get()) return@withLock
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
