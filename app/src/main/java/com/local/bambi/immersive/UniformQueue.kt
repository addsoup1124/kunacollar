package com.local.bambi.immersive

import android.content.Context
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.FutureTask

/**
 * 手机制服所有状态变更（标记读写 + apply/refresh/restore）的唯一串行入口。
 *
 * 并发模型（2026-12-31 重写，回应复审）：
 *  * **单线程 FIFO worker**：所有任务在同一个单线程执行器上按**提交顺序**执行；状态读取、持久化、
 *    壁纸/铃声/桌面身份写入都只发生在这个 worker 上，不存在「一边穿戴/还原、一边在别处改标记」的穿插。
 *  * 顺序即意图：后提交的用户操作一定在旧任务之后执行，因此用户「关→开」或主动重开开关始终是最后生效的结果；
 *    不再需要靠代号丢弃任务（旧任务先执行、新任务随后覆盖，最终状态等价且少了一类竞态）。
 *  * 持久事件与执行分离：听完当天 [finishDay] 与锁定期结束 [termEnded] 在调用线程**同步 append 一条
 *    事件记录**（只写事件本身，不读写 applied/pending 等状态，因此不会与 worker 的状态写互相穿插），
 *    再由 worker 的 FIFO 队列消费：锁内重新读取最新状态 → 写「待还原/已释放」标记 → 还原。
 *    进程在消费前被杀，事件仍在磁盘上；下次启动 [replayPendingEvents] 会重新排队处理，
 *    已确认的待还原意图不会丢。事件重放是幂等的。
 *  * 界面开关 [submitUserToggle] 在调用线程立即入队并返回 Future，界面在 IO 上等待结果再 Toast，
 *    保证「点击时刻」的提交顺序与完成事件等其它意图一致。
 */
internal object UniformQueue {

    private val worker = Executors.newSingleThreadExecutor { r ->
        Thread(r, "uniform-queue").apply { isDaemon = true }
    }

    /** 提交一次按最新状态的对账（异步，FIFO）。 */
    fun sync(ctx: Context, reapplyAfterRestore: Boolean = false) {
        val appCtx = ctx.applicationContext
        worker.execute {
            runCatching { UniformQueueActions.runSync(AndroidUniformPort(appCtx), reapplyAfterRestore) }
        }
    }

    /**
     * 用户主动打开/关闭「手机制服」开关：**在调用线程立即入队**并返回结果 Future。
     * 打开时强制完整穿戴（两面壁纸），成功后才清旧待办；界面在 IO 线程等待 [Future.get] 后 Toast。
     */
    fun submitUserToggle(ctx: Context, on: Boolean): Future<String> {
        val appCtx = ctx.applicationContext
        val task = FutureTask<String> {
            UniformQueueActions.runUserToggle(AndroidUniformPort(appCtx), on)
        }
        worker.execute(task)
        return task
    }

    /**
     * 听完当天（[dayFinished] = true）/ 关闭模式（false）的收尾：
     * ① 在调用线程把事件同步写入磁盘事件队列（持久落盘，不触碰状态标记）；
     * ② worker 之后按 FIFO 消费：若期间已有更新的用户操作排在它后面，用户操作会在其后执行并覆盖；
     *    若期间锁定期已开启，worker 消费时看到 lockedTerm 就跳过还原（整期穿着由锁定期对账负责）。
     */
    fun finishDay(ctx: Context, dayFinished: Boolean) {
        val appCtx = ctx.applicationContext
        val dayKey = com.local.bambi.player.PlayerEngine.currentDayKey()
        val event = UniformQueueEvents.finishEvent(dayFinished, dayKey)
        val ok = runCatching { UniformState.appendUniformEvent(appCtx, event) }.getOrDefault(false)
        if (!ok) Uniform.log(appCtx, "听完收尾事件落盘失败：SharedPreferences.commit 返回 false")
        worker.execute { drainEvents(appCtx) }
    }

    /** 锁定期结束（期末码 / 紧急停止）：同 [finishDay] 一样先落盘事件，再由 worker 消费（待还原 + 已释放 + 还原）。 */
    fun termEnded(ctx: Context) {
        val appCtx = ctx.applicationContext
        val dayKey = com.local.bambi.player.PlayerEngine.currentDayKey()
        val event = UniformQueueEvents.termEvent(dayKey)
        val ok = runCatching { UniformState.appendUniformEvent(appCtx, event) }.getOrDefault(false)
        if (!ok) Uniform.log(appCtx, "锁定期结束事件落盘失败：SharedPreferences.commit 返回 false")
        worker.execute { drainEvents(appCtx) }
    }

    /** 启动时重放磁盘上尚未消费的完成/锁定期事件（进程在上次执行前被杀的情况）。应在 onAppForeground 之前调用。 */
    fun replayPendingEvents(ctx: Context) {
        val appCtx = ctx.applicationContext
        worker.execute { drainEvents(appCtx) }
    }

    /**
     * 阻塞式还原（资源页等需要“先还原再继续后续操作”的场景使用）：入队后等待完成。
     * 注意它与其它任务同队列 FIFO；若前面有正在执行的还原/穿戴会等待其结束。
     */
    fun restoreBlocking(ctx: Context) {
        val appCtx = ctx.applicationContext
        val task = FutureTask<Unit> {
            AndroidUniformPort(appCtx).restore()
        }
        worker.execute(task)
        runCatching { task.get() }
    }

    /** 回到前台：待还原日志、旧铃声迁移、按最新目标态执行、穿着维护（单线程 FIFO）。 */
    fun onAppForeground(ctx: Context) {
        val appCtx = ctx.applicationContext
        worker.execute {
            runCatching { UniformQueueActions.runForeground(AndroidUniformPort(appCtx)) }
        }
    }

    /** 由 worker 调用：按顺序消费事件队列。处理成功才移除；异常则保留事件等下次重放。 */
    private fun drainEvents(appCtx: Context) {
        val port = AndroidUniformPort(appCtx)
        while (true) {
            val raw = runCatching { UniformState.peekUniformEvent(appCtx) }.getOrNull() ?: break
            val ev = UniformQueueEvents.parse(raw)
            var ok = true
            if (ev != null) {
                ok = runCatching {
                    when (ev.kind) {
                        'F' -> UniformQueueActions.processFinishEvent(port, ev.dayFinished, ev.dayKey)
                        'T' -> UniformQueueActions.processTermEvent(port, ev.dayKey)
                    }
                }.isSuccess
            }
            if (!ok) {
                runCatching { Uniform.log(appCtx, "处理制服事件失败，保留待下次重试：$raw") }
                break
            }
            runCatching { UniformState.removeUniformEvent(appCtx, raw) }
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
    override fun applyForce(): String = Uniform.apply(ctx, force = true)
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
