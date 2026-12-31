package com.local.bambi.immersive

import java.util.concurrent.Executor
import java.util.concurrent.Future
import java.util.concurrent.FutureTask

/** 队列为空时用于「锁定期结束已释放」的占位日键：非空，且不会等于任何真实的 计划:轮次:天数。 */
internal const val TERM_ENDED_SENTINEL = "term-ended"

/**
 * 手机制服队列的「平台操作」端口：把 Android 单例（Uniform / ImmersivePrefs / LockTerm / 播放器）隔离在接口后面，
 * 使队列的决策与顺序逻辑可以在 JVM 上用假实现测试（不依赖 Android 运行时）。
 * 生产实现见 UniformQueue.kt 里的 AndroidUniformPort。
 */
internal interface UniformQueuePort {
    fun lockedTerm(): Boolean
    fun holdUniform(): Boolean
    fun isApplied(): Boolean
    fun isRestorePending(): Boolean
    fun isDayReleased(): Boolean
    fun isStaleForToday(): Boolean
    fun clearRestorePending()
    fun clearDayReleased()
    /** 普通穿戴：遵守待还原 / 已释放守卫。返回空串表示成功（或无须处理）。 */
    fun apply(): String
    /** 强制完整穿戴：忽略待还原 / 已释放守卫，写入桌面+锁屏两面制服壁纸与身份层。返回空串表示成功。 */
    fun applyForce(): String
    fun refresh(): Boolean
    fun restore(): Boolean
    fun markDayFinished(dayKey: String, pendingRestore: Boolean)
    fun markRestorePending()
    /** 仅记录「该队列日已释放」（重听已完成当天时使用）。 */
    fun markDayReleased(dayKey: String)
    /** 壁纸包删除后：若不穿着则不动；穿着时若当前壁纸来自被删包则换到剩余启用包（worker 上执行）。 */
    fun retargetAfterWallPackRemoved(hashes: Set<String>): Boolean
    fun migrateLegacySound()
    fun uniformShouldBeOn(): Boolean
    fun enforceWallpaperIfChanged(): Boolean
    fun log(msg: String)
}

/** 持久事件（完成当天 / 锁定期结束）的纯编解码；事件记录在磁盘上，由单一 worker 按 FIFO 消费。 */
internal object UniformQueueEvents {
    data class Event(val kind: Char, val dayFinished: Boolean, val dayKey: String)

    fun finishEvent(dayFinished: Boolean, dayKey: String): String =
        "F|" + (if (dayFinished) "1" else "0") + "|" + dayKey

    fun termEvent(dayKey: String): String = "T|" + dayKey

    fun parse(raw: String): Event? {
        if (raw.isEmpty()) return null
        val kind = raw[0]
        return when (kind) {
            'F' -> {
                val idx = raw.indexOf('|', 2)
                if (idx < 0) return null
                Event('F', raw[2] == '1', raw.substring(idx + 1))
            }
            'T' -> Event('T', false, if (raw.length > 2) raw.substring(2) else "")
            else -> null
        }
    }
}

/**
 * 手机制服队列的核心动作（纯 Kotlin，JVM 可测）。
 *
 * 所有动作都假设由**同一条串行 worker** 调用（生产 UniformQueue 的单线程 FIFO 执行器）：
 * 没有并发穿插，顺序就是提交顺序；后提交的用户操作一定排在旧完成事件之后执行并覆盖其结果。
 */
internal object UniformQueueActions {

    /** 按最新状态对账（播放开始 / 前后台 / 锁定期开始 / 切档 / 资源变化等）。 */
    fun runSync(port: UniformQueuePort, reapplyAfterRestore: Boolean): String =
        execute(port, reapplyAfterRestore)

    /**
     * 用户主动打开/关闭开关：
     *  * 打开（enable=true）：强制完整穿戴两面制服壁纸与身份层；**成功后才清除**旧的待还原 / 已释放待办。
     *    这样即使上次还原只恢复了一半（applied=true + restorePending=true、appliedDay=今天），
     *    也不会因为 cleared pending 后 applied && !stale 被判 IDLE 而停在两壁纸不一致的状态。
     *  * 关闭：按当前状态走一次对账（未穿着且无待办时不动壁纸）。
     */
    fun runUserToggle(port: UniformQueuePort, enable: Boolean): String {
        if (!enable) return execute(port, reapplyAfterRestore = false)
        if (!port.holdUniform()) return ""
        val msg = port.applyForce()
        if (msg.isEmpty()) {
            port.clearRestorePending()
            port.clearDayReleased()
        }
        return msg
    }

    /** 持久完成事件的消费：先把待还原/已释放意图落盘，再执行还原。进程重放同一事件是幂等的。 */
    fun processFinishEvent(port: UniformQueuePort, dayFinished: Boolean, dayKey: String) {
        if (port.lockedTerm()) return // 期内整期穿着：完成事件作废，锁定期自己的对账会维持/修复完整制服
        val needRestore = port.isApplied() || port.isRestorePending()
        if (dayFinished && port.holdUniform()) {
            port.markDayFinished(dayKey, pendingRestore = needRestore)
        } else if (needRestore) {
            port.markRestorePending()
        }
        port.restore()
    }

    /** 锁定期结束事件：登记「当前队列日已释放 + 待还原」再还原；即使被后续前台对账抢先/顶替也不会重穿。 */
    fun processTermEvent(port: UniformQueuePort, dayKey: String) {
        if (port.lockedTerm()) return
        if (port.isApplied() || port.isRestorePending()) {
            port.markDayFinished(dayKey.ifEmpty { TERM_ENDED_SENTINEL }, pendingRestore = true)
        }
        port.restore()
    }

    /** 回到前台：标出待还原重试、迁移旧铃声、按最新目标态执行，再做穿着维护。 */
    fun runForeground(port: UniformQueuePort) {
        if (port.isRestorePending()) port.log("发现待还原制服，前台重试还原")
        port.migrateLegacySound()
        execute(port, reapplyAfterRestore = false)
        if (port.uniformShouldBeOn()) {
            if (port.isStaleForToday()) port.refresh() else port.enforceWallpaperIfChanged()
        }
    }

    /** 按最新状态计算目标态并执行。 */
    fun execute(port: UniformQueuePort, reapplyAfterRestore: Boolean = false): String {
        val lockedTerm = port.lockedTerm()
        val hold = port.holdUniform()
        val applied = port.isApplied()
        val pending = port.isRestorePending()
        val released = port.isDayReleased()
        val stale = applied && port.isStaleForToday()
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
            UniformAction.APPLY -> port.apply()
            UniformAction.REWEAR -> {
                val msg = port.applyForce()
                if (msg.isEmpty()) {
                    port.clearRestorePending()
                    port.clearDayReleased()
                }
                msg
            }
            UniformAction.REFRESH -> {
                port.refresh()
                ""
            }
            UniformAction.RESTORE -> {
                val restored = port.restore()
                if (restored && reapplyAfterRestore &&
                    UniformPolicy.shouldReapplyAfterRestore(
                        lockedTerm = port.lockedTerm(),
                        holdUniform = port.holdUniform(),
                        applied = port.isApplied(),
                        restorePending = port.isRestorePending(),
                        dayReleased = port.isDayReleased(),
                    )
                ) {
                    // 旧还原失败跨到新的一天/新一轮：还原成功后同一串行任务里补穿新队列日制服。
                    port.apply()
                } else ""
            }
        }
    }

    /**
     * 播放器开始一个新队列日（由 PlayerEngine.playQueue.begin 提交，在 worker 上执行）：
     * 不再由 PlayerEngine 直接读写制服状态。判断全部在 worker 上按 FIFO 顺序完成——
     *  * 当天/该队列日所有曲目都已听过（重听已完成日）：没穿着则标为已释放（避免开播重穿），
     *    正穿着则清掉旧释放键保持穿着（重听旧日不剥离今天在穿的制服）；
     *  * 还有未听完的曲目：清掉上一次的已释放记录，恢复正常穿着流程。
     */
    fun onDayStart(port: UniformQueuePort, dayKey: String, allTracksDone: Boolean) {
        if (allTracksDone) {
            if (port.isApplied()) port.clearDayReleased() else port.markDayReleased(dayKey)
        } else {
            port.clearDayReleased()
        }
    }

    /** 播放器停止：支配档停止会作废整天进度，已释放记录随之失效（worker 上执行）。 */
    fun onQueueStopped(port: UniformQueuePort) {
        port.clearDayReleased()
    }

    /** 档位变化（setMode 实际改变）：清掉旧的今日已释放记录，随后由 setMode 提交的对账决定穿着状态。 */
    fun onModeChanged(port: UniformQueuePort) {
        port.clearDayReleased()
    }

    /** 零点换今日壁纸闹钟：只有已穿着且壁纸是昨天的才刷新当天壁纸（其余情况 IDLE）。 */
    fun onDailyRefresh(port: UniformQueuePort) {
        if (port.isStaleForToday()) port.refresh()
    }

    /** 壁纸包删除后的重定向（worker 上执行）。 */
    fun onWallPackRemoved(port: UniformQueuePort, hashes: Set<String>) {
        port.retargetAfterWallPackRemoved(hashes)
    }
}

/** 制服持久事件存储（生产实现是 UniformState 的 SharedPreferences；测试用内存假实现）。 */
internal interface UniformEventStore {
    fun append(event: String): Boolean
    fun peek(): String?
    fun remove(expected: String): Boolean
}

/**
 * 可测试的生产队列核心：**事件 append + 入队**与**普通任务入队**共用同一把短临界区锁 [submissionLock]，
 * 保证“操作发生顺序 = worker 执行顺序”（线性化边界覆盖持久化动作本身）；单线程 [executor] 按 FIFO 执行。
 *
 * 事件消费：
 *  * `remove` 返回 false（commit 失败）时记录日志并退出本轮消费，保留事件等下一次重试——绝不在 while 循环里原地重试；
 *  * 无法解析的损坏事件记录日志后尝试移除，不再无声丢失；
 *  * 同一事件重放幂等（见 UniformQueueActions.processFinishEvent / processTermEvent）。
 */
internal class UniformSerialQueue(
    private val port: UniformQueuePort,
    private val eventStore: UniformEventStore,
    private val executor: Executor,
    private val log: (String) -> Unit = {},
) {
    private val submissionLock = Any()

    private fun enqueue(task: Runnable) {
        synchronized(submissionLock) { executor.execute(task) }
    }

    fun sync(reapplyAfterRestore: Boolean) {
        enqueue(Runnable { runCatching { UniformQueueActions.runSync(port, reapplyAfterRestore) } })
    }

    /** 用户开关：在调用线程立即入队并返回 Future；打开走强制完整穿戴，成功后才清旧待办。 */
    fun submitUserToggle(enable: Boolean): Future<String> {
        val task = FutureTask<String> { UniformQueueActions.runUserToggle(port, enable) }
        enqueue(task)
        return task
    }

    /** 只还原（资源页等需要等待结果的场景）：入队并返回结果 Future。 */
    fun restoreNow(): Future<Boolean> {
        val task = FutureTask<Boolean> { port.restore() }
        enqueue(task)
        return task
    }

    fun onAppForeground() {
        enqueue(Runnable { runCatching { UniformQueueActions.runForeground(port) } })
    }

    /** 播放器新队列日开始：worker 上读写制服状态，PlayerEngine 不直接触碰。 */
    fun onQueueDayStarted(dayKey: String, allTracksDone: Boolean) {
        enqueue(Runnable { runCatching { UniformQueueActions.onDayStart(port, dayKey, allTracksDone) } })
    }

    /** 播放器停止：worker 上清已释放记录。 */
    fun onQueueStopped() {
        enqueue(Runnable { runCatching { UniformQueueActions.onQueueStopped(port) } })
    }

    fun onModeChanged() {
        enqueue(Runnable { runCatching { UniformQueueActions.onModeChanged(port) } })
    }

    fun onDailyRefresh() {
        enqueue(Runnable { runCatching { UniformQueueActions.onDailyRefresh(port) } })
    }

    fun onWallPackRemoved(hashes: Set<String>) {
        enqueue(Runnable { runCatching { UniformQueueActions.onWallPackRemoved(port, hashes) } })
    }

    /** 听完当天 / 锁定期结束事件：在同一个 submissionLock 临界区内完成 append + drain 入队，返回 append 是否成功。 */
    fun finishDay(dayFinished: Boolean, dayKey: String): Boolean =
        submitEvent(UniformQueueEvents.finishEvent(dayFinished, dayKey))

    fun termEnded(dayKey: String): Boolean =
        submitEvent(UniformQueueEvents.termEvent(dayKey))

    private fun submitEvent(event: String): Boolean {
        synchronized(submissionLock) {
            val ok = runCatching { eventStore.append(event) }.getOrDefault(false)
            if (!ok) log("制服事件落盘失败：SharedPreferences.commit 返回 false")
            executor.execute(Runnable { drainEvents() })
            return ok
        }
    }

    /** 启动/恢复时重放磁盘上尚未消费的事件（也是 FIFO 中的一个普通任务）。 */
    fun replayPendingEvents() {
        enqueue(Runnable { drainEvents() })
    }

    /** 必须在 worker 线程调用。 */
    private fun drainEvents() {
        while (true) {
            val raw = runCatching { eventStore.peek() }.getOrNull() ?: break
            val ev = UniformQueueEvents.parse(raw)
            if (ev == null) {
                log("忽略损坏的制服事件：$raw")
                val removed = runCatching { eventStore.remove(raw) }.getOrDefault(false)
                if (!removed) {
                    log("移除损坏的制服事件失败，保留待下次重试：$raw")
                    break
                }
                continue
            }
            val processed = runCatching {
                when (ev.kind) {
                    'F' -> UniformQueueActions.processFinishEvent(port, ev.dayFinished, ev.dayKey)
                    'T' -> UniformQueueActions.processTermEvent(port, ev.dayKey)
                }
            }.isSuccess
            if (!processed) {
                log("处理制服事件失败，保留待下次重试：$raw")
                break
            }
            val removed = runCatching { eventStore.remove(raw) }.getOrDefault(false)
            if (!removed) {
                log("移除制服事件失败，保留待下次重试：$raw")
                break
            }
        }
    }
}
