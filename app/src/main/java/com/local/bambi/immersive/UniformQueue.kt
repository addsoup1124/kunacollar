package com.local.bambi.immersive

import android.content.Context
import java.util.concurrent.Executors
import java.util.concurrent.Future

/**
 * 手机制服所有状态变更（标记读写 + apply/refresh/restore）的唯一生产入口。
 *
 * 架构：全部委托给单实例的 [UniformSerialQueue]（见 UniformQueueCore.kt）：
 *  * 单线程 FIFO worker：所有任务（对账、用户开关、前后台、播放器队列开始/停止、事件消费）共用同一执行器，
 *    按入队顺序执行；状态读写与壁纸操作只发生在这个线程上。
 *  * 事件持久化与入队在同一个 submissionLock 临界区内完成：先 append 事件再入队 drain，普通任务入队也取同一把锁，
 *    因此“谁先发生谁先执行”的线性化边界覆盖持久化动作本身（不只是 execute 调用顺序）。
 *  * 听完收尾/锁定期结束写持久事件，进程被杀后启动由 AppStartup 调用 [replayPendingEvents] 重放；
 *    锁定期结束的结束状态与事件写入之间的崩溃窗口由 LockTerm.endEventPending 兜底（见 LockTerm）。
 *
 * 注意：PlayerEngine 不再直接调用 Uniform 的状态读写方法，而是提交 [onQueueDayStarted] / [onQueueStopped] 命令，
 * 由 worker 自己读取 isApplied() 并更新已释放记录。
 */
internal object UniformQueue {

    private val worker = Executors.newSingleThreadExecutor { r ->
        Thread(r, "uniform-queue").apply { isDaemon = true }
    }

    @Volatile
    private var instance: UniformSerialQueue? = null

    /** 单实例（submissionLock 必须全局唯一）；首次调用时用首个 Context 的应用上下文绑定 Android 端口与事件存储。 */
    private fun queue(ctx: Context): UniformSerialQueue {
        val appCtx = ctx.applicationContext
        instance?.let { return it }
        synchronized(this) {
            return instance ?: UniformSerialQueue(
                port = AndroidUniformPort(appCtx),
                eventStore = UniformDualEventStore(
                    AndroidKeyEventStore(appCtx, UniformState.KEY_PENDING_EVENTS),
                    AndroidKeyEventStore(appCtx, UniformState.KEY_FALLBACK_EVENTS),
                ),
                executor = worker,
                log = { msg -> runCatching { Uniform.log(appCtx, msg) } },
            ).also { instance = it }
        }
    }

    /** 提交一次按最新状态的对账（异步，FIFO）。 */
    fun sync(ctx: Context, reapplyAfterRestore: Boolean = false) {
        queue(ctx).sync(reapplyAfterRestore)
    }

    /**
     * 用户主动打开/关闭「手机制服」开关：在调用线程立即入队并返回结果 Future。
     * 打开时由队列执行强制完整穿戴（两面壁纸），成功后才清旧待办；界面在 IO 线程等待 Future.get 再 Toast。
     */
    fun submitUserToggle(ctx: Context, on: Boolean): Future<String> = queue(ctx).submitUserToggle(on)

    /**
     * 听完当天（[dayFinished] = true）/ 关闭模式（false）的收尾：调用线程把事件同步写进持久事件队列（主槽失败时
     * 写独立兜底槽）并在同一临界区内入队 drain。返回事件是否成功落盘；false 时 worker 已降级直接处理，
     * 调用方必须记录可追踪的错误。
     */
    fun finishDay(ctx: Context, dayFinished: Boolean): Boolean {
        val dayKey = com.local.bambi.player.PlayerEngine.currentDayKey()
        return queue(ctx).finishDay(dayFinished, dayKey)
    }

    /** 锁定期结束（期末码 / 紧急停止）：写入持久事件并排队消费。返回事件是否成功落盘。 */
    fun termEnded(ctx: Context): Boolean {
        val dayKey = com.local.bambi.player.PlayerEngine.currentDayKey()
        return queue(ctx).termEnded(dayKey)
    }

    /** 启动时重放磁盘上尚未消费的完成/锁定期事件；应在 Uniform.onAppForeground 之前调用。 */
    fun replayPendingEvents(ctx: Context) {
        queue(ctx).replayPendingEvents()
    }

    /** 播放器开始一个新队列日：由 worker 读 isApplied 并更新已释放记录（PlayerEngine 不再直接读写制服状态）。 */
    fun onQueueDayStarted(ctx: Context, dayKey: String, allTracksDone: Boolean) {
        queue(ctx).onQueueDayStarted(dayKey, allTracksDone)
    }

    /** 播放器停止（支配档作废整天进度）：由 worker 清已释放记录。 */
    fun onQueueStopped(ctx: Context) {
        queue(ctx).onQueueStopped()
    }

    /** 档位实际变化：由 worker 清掉今日已释放记录（不再由 setMode 直接写状态）。 */
    fun onModeChanged(ctx: Context) {
        queue(ctx).onModeChanged()
    }

    /**
     * 零点换壁纸闹钟：worker 上判断是否已穿着且壁纸过期并刷新。
     * 返回 Future，调用方（广播接收器）等待真正的壁纸操作完成后再结束广播。
     */
    fun onDailyRefresh(ctx: Context): Future<Boolean> = queue(ctx).onDailyRefresh()

    /** 壁纸包删除后的壁纸重定向：worker 上执行，避免与穿戴/还原并发写壁纸。 */
    fun retargetAfterWallPackRemoved(ctx: Context, removedHashes: Set<String>) {
        queue(ctx).onWallPackRemoved(removedHashes)
    }

    /** 阻塞式还原（资源页等需要“先还原再继续后续操作”的场景使用）：入队后等待完成。 */
    fun restoreBlocking(ctx: Context) {
        runCatching { queue(ctx).restoreNow().get() }
    }

    /** 回到前台：待还原重试日志、旧铃声迁移、按最新目标态执行、穿着维护（FIFO）。 */
    fun onAppForeground(ctx: Context) {
        queue(ctx).onAppForeground()
    }
}

/** [UniformQueuePort] 的生产实现：把端口操作映射到 Android 单例。 */
private class AndroidUniformPort(private val ctx: Context) : UniformQueuePort {
    override fun lockedTerm(): Boolean = LockTerm.active
    override fun holdUniform(): Boolean = ImmersivePrefs.active(ImmersivePrefs.holdUniform)
    override fun isApplied(): Boolean = Uniform.isApplied(ctx)
    override fun isRestorePending(): Boolean = Uniform.isRestorePending(ctx)
    override fun isDayReleased(): Boolean = Uniform.isDayReleased(ctx)
    override fun currentDayKey(): String = com.local.bambi.player.PlayerEngine.currentDayKey()
    override fun intentBarrierSeq(): Long = UniformState.intentBarrierSeq(ctx)
    override fun pendingIntentRecord(): String = UniformState.pendingIntentRecord(ctx)
    override fun beginIntent(record: String): Boolean = UniformState.beginIntent(ctx, record)
    override fun completeIntent(seq: Long): Boolean = UniformState.completeIntent(ctx, seq)
    override fun abortIntent(): Boolean = UniformState.abortIntent(ctx)
    override fun intentJournalFailedMessage(): String =
        com.local.bambi.i18n.L.s(com.local.bambi.R.string.uf_intent_save_failed)
    override fun isStaleForToday(): Boolean = Uniform.isStaleForToday(ctx)
    override fun clearRestorePending(): Boolean = Uniform.clearRestorePending(ctx)
    override fun clearDayReleased(): Boolean = Uniform.clearDayReleased(ctx)
    override fun apply(): String = Uniform.apply(ctx)
    override fun applyForce(): String = Uniform.apply(ctx, force = true)
    override fun refresh(): Boolean = Uniform.refreshWallpaperForToday(ctx)
    override fun restore(): Boolean = Uniform.restore(ctx)
    override fun markDayFinished(dayKey: String, pendingRestore: Boolean): Boolean =
        Uniform.markDayFinished(ctx, dayKey, pendingRestore)
    override fun markRestorePending(): Boolean = Uniform.markRestorePending(ctx)
    override fun markDayReleased(dayKey: String): Boolean = Uniform.markDayReleased(ctx, dayKey)
    override fun markerClearFailedMessage(): String =
        com.local.bambi.i18n.L.s(com.local.bambi.R.string.uf_marker_clear_failed)
    override fun retargetAfterWallPackRemoved(hashes: Set<String>): Boolean =
        Uniform.retargetAfterWallPackRemoved(ctx, hashes)
    override fun migrateLegacySound() { UniformExtras.migrateLegacySoundIfNeeded(ctx) }
    override fun uniformShouldBeOn(): Boolean = Uniform.uniformShouldBeOn(ctx)
    override fun enforceWallpaperIfChanged(): Boolean = Uniform.enforceWallpaperIfChanged(ctx)
    override fun log(msg: String) { Uniform.log(ctx, msg) }
}

/** [UniformEventStore] 的生产单槽实现：读写 UniformState 某个 key 下的事件队列（每次操作 commit 落盘）。 */
private class AndroidKeyEventStore(private val ctx: Context, private val key: String) : UniformEventStore {
    override fun append(event: String): Boolean = UniformState.appendUniformEvent(ctx, key, event)
    override fun peek(): String? = UniformState.peekUniformEvent(ctx, key)
    override fun remove(expected: String): Boolean = UniformState.removeUniformEvent(ctx, key, expected)
    override fun maxSeq(): Long = UniformState.maxUniformEventSeq(ctx, key)
}
