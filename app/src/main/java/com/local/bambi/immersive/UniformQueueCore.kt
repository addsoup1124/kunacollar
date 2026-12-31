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
    /** 当前播放器队列日键（队列为空时为空串）；仅用于「释放标记落盘失败」的进程内兜底判断。 */
    fun currentDayKey(): String
    fun isStaleForToday(): Boolean
    /** @return 是否确认旧标记已不在磁盘上（原本就没有视为成功）。 */
    fun clearRestorePending(): Boolean
    /** @return 是否确认旧标记已不在磁盘上（原本就没有视为成功）。 */
    fun clearDayReleased(): Boolean
    /** 普通穿戴：遵守待还原 / 已释放守卫。返回空串表示成功（或无须处理）。 */
    fun apply(): String
    /** 强制完整穿戴：忽略待还原 / 已释放守卫，写入桌面+锁屏两面制服壁纸与身份层。返回空串表示成功。 */
    fun applyForce(): String
    fun refresh(): Boolean
    fun restore(): Boolean
    /** @return 「已释放日键 + 待还原」是否已同步落盘。 */
    fun markDayFinished(dayKey: String, pendingRestore: Boolean): Boolean
    /** @return 待还原标记是否已同步落盘。 */
    fun markRestorePending(): Boolean
    /** 仅记录「该队列日已释放」（重听已完成当天时使用）。@return 是否已同步落盘。 */
    fun markDayReleased(dayKey: String): Boolean
    /** 强制重穿成功但旧待办标记清除失败时给界面看的文案（让核心逻辑不直接依赖 Android 资源）。 */
    fun markerClearFailedMessage(): String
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

    /** 带上提交序号的磁盘事件：`<seq>|F|1|dayKey`。序号单调递增，用于给每次 drain 划定消费边界。 */
    fun withSeq(seq: Long, payload: String): String = "$seq|$payload"

    /** 旧版（无序号前缀）事件和损坏事件返回 0：它们排在所有带序号事件之前。 */
    fun seqOf(raw: String): Long {
        val i = raw.indexOf('|')
        if (i <= 0) return 0L
        return raw.substring(0, i).toLongOrNull() ?: 0L
    }

    /** 去掉序号前缀得到原始事件内容；没有合法序号前缀则原样返回（兼容旧版事件）。 */
    fun payloadOf(raw: String): String {
        val i = raw.indexOf('|')
        if (i <= 0) return raw
        return if (raw.substring(0, i).toLongOrNull() != null) raw.substring(i + 1) else raw
    }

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
 * 关键状态标记（释放日键 / 待还原）的落盘结果会传回这里：没写成功就不能把事件当作已处理，
 * 也不能向界面报告完整成功。
 */
internal object UniformQueueActions {

    /**
     * 清除「待还原 + 已释放」旧待办；两步都会尝试，任一步没能确认落盘就返回 false。
     */
    private fun clearWearMarkers(port: UniformQueuePort): Boolean {
        val pendingCleared = port.clearRestorePending()
        val releasedCleared = port.clearDayReleased()
        if (!pendingCleared || !releasedCleared) {
            port.log("清除制服旧待办标记失败：pendingCleared=$pendingCleared releasedCleared=$releasedCleared")
            return false
        }
        return true
    }

    /** 按最新状态对账（播放开始 / 前后台 / 锁定期开始 / 切档 / 资源变化等）。 */
    fun runSync(port: UniformQueuePort, reapplyAfterRestore: Boolean): String =
        execute(port, reapplyAfterRestore)

    /**
     * 用户主动打开/关闭开关：
     *  * 打开（enable=true）：强制完整穿戴两面制服壁纸与身份层；**成功后才清除**旧的待还原 / 已释放待办。
     *    这样即使上次还原只恢复了一半（applied=true + restorePending=true、appliedDay=今天），
     *    也不会因为 cleared pending 后 applied && !stale 被判 IDLE 而停在两壁纸不一致的状态。
     *    若旧待办没能确认清除，不能报告完整成功，返回错误文案。
     *  * 关闭：按当前状态走一次对账（未穿着且无待办时不动壁纸）。
     */
    fun runUserToggle(port: UniformQueuePort, enable: Boolean): String {
        if (!enable) return execute(port, reapplyAfterRestore = false)
        if (!port.holdUniform()) return ""
        val msg = port.applyForce()
        if (msg.isEmpty() && !clearWearMarkers(port)) {
            // 两面制服壁纸已经写回，但旧待办没能清掉：不能向界面报告完整成功，否则之后对账会按旧待办把它再还原。
            return port.markerClearFailedMessage()
        }
        return msg
    }

    /**
     * 持久完成事件的消费：先把待还原/已释放意图同步落盘，再执行还原。进程重放同一事件是幂等的。
     * @return 必要标记是否已成功落盘。false 表示事件必须保留在磁盘上等待重试（且不得开始破坏性还原）。
     */
    fun processFinishEvent(port: UniformQueuePort, dayFinished: Boolean, dayKey: String): Boolean {
        if (port.lockedTerm()) return true // 期内整期穿着：完成事件作废，锁定期自己的对账会维持/修复完整制服
        val needRestore = port.isApplied() || port.isRestorePending()
        if (dayFinished && port.holdUniform()) {
            if (!port.markDayFinished(dayKey, pendingRestore = needRestore)) {
                port.log("听完收尾标记落盘失败，保留事件待重试：dayKey=$dayKey")
                return false
            }
        } else if (needRestore) {
            if (!port.markRestorePending()) {
                port.log("记录待还原标记失败，保留事件待重试")
                return false
            }
        }
        port.restore()
        return true
    }

    /**
     * 锁定期结束事件：登记「当前队列日已释放 + 待还原」再还原；即使被后续前台对账抢先/顶替也不会重穿。
     * @return 必要标记是否已成功落盘。false 表示事件必须保留等待重试。
     */
    fun processTermEvent(port: UniformQueuePort, dayKey: String): Boolean {
        if (port.lockedTerm()) return true
        if (port.isApplied() || port.isRestorePending()) {
            if (!port.markDayFinished(dayKey.ifEmpty { TERM_ENDED_SENTINEL }, pendingRestore = true)) {
                port.log("锁定期结束标记落盘失败，保留事件待重试：dayKey=$dayKey")
                return false
            }
        }
        port.restore()
        return true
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
                if (msg.isEmpty() && !clearWearMarkers(port)) {
                    // 旧待办清除失败：锁定期内下一次对账仍会判 REWEAR 继续自愈；这里如实返回错误文案。
                    return port.markerClearFailedMessage()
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
     * @return 对应状态标记是否已成功落盘。
     */
    fun onDayStart(port: UniformQueuePort, dayKey: String, allTracksDone: Boolean): Boolean {
        if (allTracksDone) {
            return if (port.isApplied()) port.clearDayReleased() else port.markDayReleased(dayKey)
        }
        return port.clearDayReleased()
    }

    /** 播放器停止：支配档停止会作废整天进度，已释放记录随之失效（worker 上执行）。 */
    fun onQueueStopped(port: UniformQueuePort): Boolean = port.clearDayReleased()

    /** 档位变化（setMode 实际改变）：清掉旧的今日已释放记录，随后由 setMode 提交的对账决定穿着状态。 */
    fun onModeChanged(port: UniformQueuePort): Boolean = port.clearDayReleased()

    /** 零点换今日壁纸闹钟：只有已穿着且壁纸是昨天的才刷新当天壁纸（其余情况 IDLE）。 */
    fun onDailyRefresh(port: UniformQueuePort): Boolean =
        if (port.isStaleForToday()) port.refresh() else false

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
    /** 当前磁盘上排队事件的最大序号；旧版无序号事件/损坏事件按 0 计，没有事件返回 0。 */
    fun maxSeq(): Long
}

/**
 * 可测试的生产队列核心：**事件 append + 入队**与**普通任务入队**共用同一把短临界区锁 [submissionLock]，
 * 保证“操作发生顺序 = worker 执行顺序”（线性化边界覆盖持久化动作本身）；单线程 [executor] 按 FIFO 执行。
 *
 * 事件消费（有边界，不越过后续提交的任务）：
 *  * 每条事件带提交序号（`<seq>|F|1|dayKey`），对应 drain 任务带着入队那一刻的序号上界 [drainEvents] 的 upToSeq；
 *    只消费 `seq <= upToSeq` 的事件。drain A 执行期间用户 toggle 排在它后面、事件 B 也排在 toggle 后面时，
 *    drain A 处理完 A 必须停下，把 B 留给 drain B（在 toggle 之后执行），最终顺序 = 提交顺序；
 *  * 启动时的历史事件重放（[replayPendingEvents]）是一个独立任务，上界取入队时刻磁盘上已有事件的最大序号；
 *  * `remove` 返回 false（commit 失败）时记录日志并退出本轮消费，保留事件等下一次重试——绝不在 while 循环里原地重试；
 *  * 无法解析的损坏事件记录日志后尝试移除，不再无声丢失；
 *  * 同一事件重放幂等（见 UniformQueueActions.processFinishEvent / processTermEvent）；
 *  * 事件里的必要状态标记落盘失败时 process* 返回 false，事件保留、不执行还原。
 */
internal class UniformSerialQueue(
    private val port: UniformQueuePort,
    private val eventStore: UniformEventStore,
    private val executor: Executor,
    private val log: (String) -> Unit = {},
) {
    private val submissionLock = Any()

    /** 下一个待分配的事件序号；构造时接着磁盘上已有事件的最大序号续，序号随事件一起持久化，重启不回退。 */
    private var nextSeq: Long = runCatching { eventStore.maxSeq() }.getOrDefault(0L) + 1L

    /**
     * markDayReleased 落盘失败时的进程内兜底：让 worker 上紧随其后的对账仍把该队列日记为「已释放」，
     * 否则磁盘上没有释放键，对账会把重听已完成日的制服重新穿上。成功写入/清除释放键后撤销。
     * （commit 失败本身无法跨进程持久，这只保护本次进程内的后续对账。）
     */
    @Volatile
    private var unsavedReleasedDayKey: String? = null

    /** 所有动作实际使用的端口：在原始端口之上叠加释放标记的兜底读写。 */
    private val guardedPort: UniformQueuePort = object : UniformQueuePort by port {
        override fun isDayReleased(): Boolean {
            val fallback = unsavedReleasedDayKey ?: return port.isDayReleased()
            val current = port.currentDayKey()
            val fallbackMatches = if (current.isNotEmpty()) fallback == current else !port.isApplied()
            return fallbackMatches || port.isDayReleased()
        }

        override fun markDayReleased(dayKey: String): Boolean {
            val ok = port.markDayReleased(dayKey)
            if (ok) {
                // 释放键已真正落盘：任何更早的进程内兜底都被磁盘状态取代。
                unsavedReleasedDayKey = null
            } else if (dayKey.isNotEmpty()) {
                unsavedReleasedDayKey = dayKey
            }
            return ok
        }

        override fun clearDayReleased(): Boolean {
            val ok = port.clearDayReleased()
            if (ok) unsavedReleasedDayKey = null
            return ok
        }

        override fun markDayFinished(dayKey: String, pendingRestore: Boolean): Boolean {
            val ok = port.markDayFinished(dayKey, pendingRestore)
            if (ok) unsavedReleasedDayKey = null
            return ok
        }
    }

    private fun enqueue(task: Runnable) {
        synchronized(submissionLock) { executor.execute(task) }
    }

    fun sync(reapplyAfterRestore: Boolean) {
        enqueue(Runnable { runCatching { UniformQueueActions.runSync(guardedPort, reapplyAfterRestore) } })
    }

    /** 用户开关：在调用线程立即入队并返回 Future；打开走强制完整穿戴，成功后才清旧待办。 */
    fun submitUserToggle(enable: Boolean): Future<String> {
        val task = FutureTask<String> { UniformQueueActions.runUserToggle(guardedPort, enable) }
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
        enqueue(Runnable { runCatching { UniformQueueActions.runForeground(guardedPort) } })
    }

    /** 播放器新队列日开始：worker 上读写制服状态，PlayerEngine 不直接触碰。 */
    fun onQueueDayStarted(dayKey: String, allTracksDone: Boolean) {
        enqueue(Runnable {
            runCatching {
                val ok = UniformQueueActions.onDayStart(guardedPort, dayKey, allTracksDone)
                if (!ok) log("播放器队列日开始：更新已释放标记失败（dayKey=$dayKey allTracksDone=$allTracksDone）")
            }
        })
    }

    /** 播放器停止：worker 上清已释放记录。 */
    fun onQueueStopped() {
        enqueue(Runnable {
            runCatching {
                if (!UniformQueueActions.onQueueStopped(guardedPort)) log("播放器停止：清除已释放标记失败")
            }
        })
    }

    fun onModeChanged() {
        enqueue(Runnable {
            runCatching {
                if (!UniformQueueActions.onModeChanged(guardedPort)) log("档位变化：清除已释放标记失败")
            }
        })
    }

    /**
     * 零点换壁纸：返回 Future，调用方（广播接收器）可在后台线程等待真正执行完成后再结束广播，
     * 避免只入队就 finish 导致进程在换壁纸前被系统回收。
     */
    fun onDailyRefresh(): Future<Boolean> {
        val task = FutureTask<Boolean> { UniformQueueActions.onDailyRefresh(guardedPort) }
        enqueue(task)
        return task
    }

    fun onWallPackRemoved(hashes: Set<String>) {
        enqueue(Runnable { runCatching { UniformQueueActions.onWallPackRemoved(guardedPort, hashes) } })
    }

    /** 听完当天 / 锁定期结束事件：在同一个 submissionLock 临界区内完成 append + drain 入队，返回 append 是否成功。 */
    fun finishDay(dayFinished: Boolean, dayKey: String): Boolean =
        submitEvent(UniformQueueEvents.finishEvent(dayFinished, dayKey))

    fun termEnded(dayKey: String): Boolean =
        submitEvent(UniformQueueEvents.termEvent(dayKey))

    private fun submitEvent(event: String): Boolean {
        synchronized(submissionLock) {
            // 锁内重新对照磁盘最大序号续号，避免复用到尚未消费的旧事件序号。
            val maxOnDisk = runCatching { eventStore.maxSeq() }.getOrDefault(0L)
            val seq = maxOf(nextSeq, maxOnDisk + 1L)
            nextSeq = seq + 1L
            val raw = UniformQueueEvents.withSeq(seq, event)
            val ok = runCatching { eventStore.append(raw) }.getOrDefault(false)
            if (!ok) log("制服事件落盘失败：SharedPreferences.commit 返回 false")
            executor.execute(Runnable { drainEvents(upToSeq = seq) })
            return ok
        }
    }

    /** 启动/恢复时重放磁盘上尚未消费的事件（也是 FIFO 中的一个普通任务；只消费入队时已存在的事件）。 */
    fun replayPendingEvents() {
        synchronized(submissionLock) {
            val bound = runCatching { eventStore.maxSeq() }.getOrDefault(0L)
            executor.execute(Runnable { drainEvents(upToSeq = bound) })
        }
    }

    /** 必须在 worker 线程调用。只消费提交时已经存在于磁盘上的事件（序号 <= upToSeq）。 */
    private fun drainEvents(upToSeq: Long) {
        while (true) {
            val raw = runCatching { eventStore.peek() }.getOrNull() ?: break
            val ev = UniformQueueEvents.parse(UniformQueueEvents.payloadOf(raw))
            if (ev == null) {
                log("忽略损坏的制服事件：$raw")
                val removed = runCatching { eventStore.remove(raw) }.getOrDefault(false)
                if (!removed) {
                    log("移除损坏的制服事件失败，保留待下次重试：$raw")
                    break
                }
                continue
            }
            // 提交边界：这条事件属于本任务入队之后才提交的后续事件，必须留给排在它后面的任务（例如用户的 toggle）。
            if (UniformQueueEvents.seqOf(raw) > upToSeq) break
            val processed = runCatching {
                when (ev.kind) {
                    'F' -> UniformQueueActions.processFinishEvent(guardedPort, ev.dayFinished, ev.dayKey)
                    'T' -> UniformQueueActions.processTermEvent(guardedPort, ev.dayKey)
                    else -> false
                }
            }.getOrDefault(false)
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
