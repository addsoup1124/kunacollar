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
    /** 已成功完成并落盘的较新意图水位（用户开关成功 / 队列日开始或停止 / 档位变化），事件序号 <= 水位的重试一律视为被取代。 */
    fun intentBarrierSeq(): Long
    /** 未完成的意图预写记录（执行前写入、成功完成或失败后清除）；进程在意图执行中被杀时用于重启恢复。没有则为空串。 */
    fun pendingIntentRecord(): String
    /** 开始执行具名意图前同步写入预写记录。@return commit 是否成功；失败时不得执行该意图。 */
    fun beginIntent(record: String): Boolean
    /** 意图成功完成：同一次 commit 内清除预写记录并把水位推进到 seq（只增不减）。@return commit 是否成功。 */
    fun completeIntent(seq: Long): Boolean
    /** 意图执行失败：清除预写记录、不推进水位（旧事件语义保持有效）。@return commit 是否成功。 */
    fun abortIntent(): Boolean
    /** 意图预写记录落盘失败、本次操作被取消时给界面看的文案。 */
    fun intentJournalFailedMessage(): String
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

    /** 需要“执行成功后取代旧事件重试”的具名意图（预写记录类型）。 */
    enum class IntentKind { TOGGLE_ON, DAY_STARTED, QUEUE_STOPPED, MODE_CHANGED }

    data class PendingIntent(
        val kind: IntentKind,
        val seq: Long,
        val dayKey: String = "",
        val allTracksDone: Boolean = false,
    )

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

    // ---- 意图预写记录：`I|<类型>|<seq>|...`，与事件序号共用同一提交序号 ----

    fun toggleIntent(seq: Long): String = "I|T|$seq"

    fun dayStartedIntent(seq: Long, dayKey: String, allTracksDone: Boolean): String =
        "I|D|$seq|" + (if (allTracksDone) "1" else "0") + "|" + dayKey

    fun queueStoppedIntent(seq: Long): String = "I|S|$seq"

    fun modeChangedIntent(seq: Long): String = "I|M|$seq"

    fun parseIntent(raw: String): PendingIntent? {
        val parts = raw.split("|", limit = 5)
        if (parts.size < 3 || parts[0] != "I") return null
        val seq = parts[2].toLongOrNull() ?: return null
        return when (parts[1]) {
            "T" -> PendingIntent(IntentKind.TOGGLE_ON, seq)
            "S" -> PendingIntent(IntentKind.QUEUE_STOPPED, seq)
            "M" -> PendingIntent(IntentKind.MODE_CHANGED, seq)
            "D" -> {
                if (parts.size < 4) return null
                PendingIntent(
                    kind = IntentKind.DAY_STARTED,
                    seq = seq,
                    dayKey = if (parts.size >= 5) parts[4] else "",
                    allTracksDone = parts[3] == "1",
                )
            }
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
 * 双槽持久事件存储：主队列 append 失败（commit 返回 false）时改写到第二个 key（兜底槽）。
 * 两个槽都按事件提交序号归并：peek 取序号最小的队首，maxSeq 取两槽最大，remove 对两槽队首相同的同一事件都执行移除。
 * （SharedPreferences commit 失败时内存可能已经带上新事件；随后兜底槽提交成功又落了一份，因此同一事件可能在两槽各有一份。）
 *
 * 注意：生产端两个槽是同一个 SharedPreferences 文件里的两个 key（pendingEvents / pendingFallbackEvents），
 * 只是逻辑上的两个槽：能防单次 commit 失败与内存残留，**不是独立的持久化故障域**；整份 SharedPreferences 文件写不进去时两槽会一起失败。
 */
internal class UniformDualEventStore(
    private val primary: UniformEventStore,
    private val fallback: UniformEventStore,
) : UniformEventStore {

    override fun append(event: String): Boolean {
        if (runCatching { primary.append(event) }.getOrDefault(false)) return true
        return runCatching { fallback.append(event) }.getOrDefault(false)
    }

    override fun peek(): String? {
        // 读取异常必须向上传播（由队列停住 drain / 取消清理），不能把读取失败当作槽内没有事件。
        val a = primary.peek()
        val b = fallback.peek()
        if (a == null) return b
        if (b == null) return a
        return if (UniformQueueEvents.seqOf(b) < UniformQueueEvents.seqOf(a)) b else a
    }

    override fun remove(expected: String): Boolean {
        var touched = false
        var allOk = true
        for (store in listOf(primary, fallback)) {
            val head = store.peek()
            if (head == expected) {
                touched = true
                if (!store.remove(expected)) allOk = false
            }
        }
        return touched && allOk
    }

    override fun maxSeq(): Long = maxOf(primary.maxSeq(), fallback.maxSeq())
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
 *  * 被后续意图取代：用户开关成功、队列日开始/停止、档位变化会把「已成功完成并落盘的意图水位」推进到该任务序号；
 *    之后任何序号 <= 水位的旧事件（无论是之前处理失败保留的，还是业务已完成但删除失败保留的）都只移出队列、
 *    不再执行业务动作，避免旧事件在更新的用户意图之后重新生效。
 *  * 意图预写日志（崩溃一致性）：具名意图执行前先把意图记录同步 commit 到 pendingIntent；执行成功后在**同一次 commit**
 *    里清除记录并推进水位。若进程在“实际操作已成功、水位尚未提交”之间被杀，磁盘上仍有记录，启动/前台恢复时
 *    先幂等重做该意图并完成同一提交，再处理旧事件；若意图执行失败则清除记录、不推进水位，旧事件语义保持有效。
 *    预写记录 commit 失败时不执行该意图（避免产生没有日志覆盖的副作用）。
 */
internal class UniformSerialQueue(
    private val port: UniformQueuePort,
    private val eventStore: UniformEventStore,
    private val executor: Executor,
    private val log: (String) -> Unit = {},
) {
    private val submissionLock = Any()

    /** 内存已知的意图水位（成功提交后更新）；null 表示持久水位尚未成功读取，状态未知。 */
    @Volatile
    private var memoryBarrierSeq: Long? = null

    /** 下一个待分配的提交序号；null 表示尚未成功初始化（读取失败时每次分配都会重新读取并重试）。 */
    private var nextSeq: Long? = null

    // ---- 持久状态读取：null 一律表示“读取失败 / 状态未知”，绝不能与正常空值或 0 混用 ----

    /** 读取预写意图记录；null = 读取失败（状态未知，恢复屏障必须 BLOCKED，不得当作没有 WAL）。 */
    private fun readPendingRecord(): String? = runCatching { port.pendingIntentRecord() }.getOrNull()

    /** 读取持久水位；null = 读取失败（不得当作 0）。 */
    private fun readPersistedBarrier(): Long? = runCatching { port.intentBarrierSeq() }.getOrNull()

    /** 读取事件队列最大序号；null = 读取失败（不得当作 0，否则可能分配重号）。 */
    private fun readMaxEventSeq(): Long? = runCatching { eventStore.maxSeq() }.getOrNull()

    /** 读取持久水位并与内存已知值取最大；读取失败返回 null（状态未知）。 */
    private fun barrierSeqOrNull(): Long? {
        val persisted = readPersistedBarrier() ?: return null
        val known = maxOf(memoryBarrierSeq ?: 0L, persisted)
        memoryBarrierSeq = known
        return known
    }

    /** 未完成 WAL 的序号：0 = 没有 WAL；null = 读取失败或记录无法解析（序号未知，不得分配新序号）。 */
    private fun pendingIntentSeqOrNull(): Long? {
        val record = readPendingRecord() ?: return null
        if (record.isEmpty()) return 0L
        return UniformQueueEvents.parseIntent(record)?.seq
    }

    /**
     * markDayReleased 落盘失败时的进程内兜底：让 worker 上紧随其后的对账仍把该队列日记为「已释放」，
     * 否则磁盘上没有释放键，对账会把重听已完成日的制服重新穿上。成功写入/清除释放键后撤销。
     * （commit 失败本身无法跨进程持久，这只保护本次进程内的后续对账。）
     */
    @Volatile
    private var unsavedReleasedDayKey: String? = null

    /**
     * clearDayReleased 落盘失败时的进程内兜底：记录当时的队列日，使该日不再被旧的持久释放键误判为「已释放」，
     * 避免重听已完成日且正穿着时，清除失败后紧接着的对账把制服还原。
     */
    @Volatile
    private var unsavedClearedDayKey: String? = null

    /** 所有动作实际使用的端口：在原始端口之上叠加释放标记的兜底读写。 */
    private val guardedPort: UniformQueuePort = object : UniformQueuePort by port {
        override fun isDayReleased(): Boolean {
            val current = port.currentDayKey()
            val clearedFor = unsavedClearedDayKey
            if (clearedFor != null && (current.isEmpty() || clearedFor == current)) return false
            val fallback = unsavedReleasedDayKey
            if (fallback != null) {
                val fallbackMatches = if (current.isNotEmpty()) fallback == current else !port.isApplied()
                if (fallbackMatches) return true
            }
            return port.isDayReleased()
        }

        override fun markDayReleased(dayKey: String): Boolean {
            val ok = port.markDayReleased(dayKey)
            if (ok) {
                // 释放键已真正落盘：任何更早的进程内兜底都被磁盘状态取代。
                unsavedReleasedDayKey = null
                unsavedClearedDayKey = null
            } else if (dayKey.isNotEmpty()) {
                unsavedReleasedDayKey = dayKey
                unsavedClearedDayKey = null
            }
            return ok
        }

        override fun clearDayReleased(): Boolean {
            val ok = port.clearDayReleased()
            if (ok) {
                unsavedReleasedDayKey = null
                unsavedClearedDayKey = null
            } else {
                // 清除意图已发生但没落盘：本进程内覆盖掉旧的释放判定，避免后续对账按旧键把正穿着的制服还原。
                unsavedClearedDayKey = port.currentDayKey()
                unsavedReleasedDayKey = null
            }
            return ok
        }

        override fun markDayFinished(dayKey: String, pendingRestore: Boolean): Boolean {
            val ok = port.markDayFinished(dayKey, pendingRestore)
            if (ok) {
                unsavedReleasedDayKey = null
                unsavedClearedDayKey = null
            }
            return ok
        }
    }

    /** 恢复屏障的结果：只有 NONE / RECOVERED / ABORTED 才允许后续任务越过旧 WAL；BLOCKED 必须停住。 */
    private enum class RecoveryOutcome { NONE, RECOVERED, ABORTED, BLOCKED }

    /** 预写意图记录；commit 失败时调用方不得执行该意图（否则会产生没有日志覆盖的副作用，崩溃后无法恢复）。 */
    private fun beginIntent(record: String): Boolean {
        val existing = readPendingRecord()
        if (existing == null) {
            // 读取失败 = 旧 WAL 状态未知，不能当作“没有旧记录”直接写入新记录。
            log("读取旧意图预写记录失败（状态未知），拒绝写入新预写记录：$record")
            return false
        }
        if (existing.isNotEmpty()) {
            // 正常情况下任务开头的恢复屏障已经处理掉旧记录；这里再兜底恢复一次，仍清不掉就拒绝覆盖。
            recoverSafely()
            val still = readPendingRecord()
            if (still == null || still.isNotEmpty()) {
                log("已有未完成的意图预写记录，拒绝覆盖：${still ?: "<读取失败>"}")
                return false
            }
        }
        val ok = runCatching { port.beginIntent(record) }.getOrDefault(false)
        if (!ok) {
            // commit 失败时 SharedPreferences 的内存态可能已经带上这条记录；清一次，
            // 避免本进程后续把“因预写失败而从未执行”的意图误当成待恢复意图去执行。
            runCatching { port.abortIntent() }
            log("意图预写记录落盘失败（$record），本次意图未执行")
        }
        return ok
    }

    /**
     * 意图成功完成：同一次 commit 里清掉预写记录并推进水位（只增不减）。
     * commit 失败（或抛错）时不推进进程内水位、不清理旧事件：恢复屏障会阻塞后续任务直到提交被确认。
     */
    private fun completeIntent(seq: Long): Boolean {
        // 不吞异常：若完成提交阶段抛错（等同进程在此刻中断），保留预写记录、不做后续清理，交给恢复屏障。
        val ok = port.completeIntent(seq)
        if (!ok) {
            log("意图完成提交失败（seq=$seq）：预写记录仍在，恢复屏障阻塞后续任务直到确认完成")
            return false
        }
        val known = maxOf(memoryBarrierSeq ?: 0L, seq)
        memoryBarrierSeq = known
        // 主动把已被这次成功意图取代的旧队首事件移出队列（在 worker 线程上直接做，不需要等下一次 drain）；
        // 删除失败也没关系：水位会让之后的 drain 只跳过它们的业务动作，继续等待移除。
        while (true) {
            val raw = runCatching { eventStore.peek() }.getOrNull() ?: break
            if (UniformQueueEvents.seqOf(raw) > known) break
            val removed = runCatching { eventStore.remove(raw) }.getOrDefault(false)
            if (!removed) break
            log("清理已被后续操作取代的旧制服事件：$raw")
        }
        return true
    }

    /** 意图执行失败：清除预写记录、不推进水位，让旧事件按原语义继续生效。@return commit 是否成功；失败时恢复屏障阻塞后续任务。 */
    private fun abortIntent(): Boolean {
        val ok = runCatching { port.abortIntent() }.getOrDefault(false)
        if (!ok) log("清除意图预写记录失败：恢复屏障将阻塞后续任务直到确认清除")
        return ok
    }

    /**
     * 恢复执行前预写、但尚未确认完成的意图（进程在意图执行中被杀，或完成提交失败）。
     * 必须在 worker 线程上、任何后续任务之前调用。
     * @return NONE（没有 WAL）/ RECOVERED（意图重做成功且水位+清记录已落盘）/ ABORTED（意图失败且 WAL 已确认清除）/
     *         BLOCKED（完成或清除的 commit 未被确认，后续任务不得越过旧 WAL）
     */
    private fun recoverPendingIntent(): RecoveryOutcome {
        val record = readPendingRecord()
        if (record == null) {
            // 读取失败 = WAL 状态未知：必须按未确认处理（BLOCKED），不能当作没有 WAL 放行后续任务。
            log("读取意图预写记录失败（状态未知），恢复屏障按 BLOCKED 处理")
            return RecoveryOutcome.BLOCKED
        }
        if (record.isEmpty()) return RecoveryOutcome.NONE
        val intent = UniformQueueEvents.parseIntent(record)
        if (intent == null) {
            log("忽略损坏的意图预写记录：$record")
            return if (abortIntent()) RecoveryOutcome.ABORTED else RecoveryOutcome.BLOCKED
        }
        log("发现未完成的制服意图，先恢复：$record")
        val ok = runCatching {
            when (intent.kind) {
                UniformQueueEvents.IntentKind.TOGGLE_ON -> {
                    if (!guardedPort.holdUniform()) false
                    else {
                        val msg = UniformQueueActions.runUserToggle(guardedPort, enable = true)
                        msg.isEmpty() && guardedPort.holdUniform()
                    }
                }
                UniformQueueEvents.IntentKind.DAY_STARTED ->
                    UniformQueueActions.onDayStart(guardedPort, intent.dayKey, intent.allTracksDone)
                UniformQueueEvents.IntentKind.QUEUE_STOPPED -> UniformQueueActions.onQueueStopped(guardedPort)
                UniformQueueEvents.IntentKind.MODE_CHANGED -> UniformQueueActions.onModeChanged(guardedPort)
            }
        }.getOrDefault(false)
        if (!ok) return if (abortIntent()) RecoveryOutcome.ABORTED else RecoveryOutcome.BLOCKED
        return if (completeIntent(intent.seq)) RecoveryOutcome.RECOVERED else RecoveryOutcome.BLOCKED
    }

    /** 调恢复屏障并吞掉异常（异常同样视为未能确认，fail-closed）。 */
    private fun recoverSafely(): RecoveryOutcome =
        runCatching { recoverPendingIntent() }.getOrElse { t ->
            log("恢复意图预写记录异常：${t.javaClass.simpleName} ${t.message}")
            RecoveryOutcome.BLOCKED
        }

    /** worker 任务包装：旧 WAL 未确认完成/清除（BLOCKED）时直接丢弃本任务，不再消费事件或执行新操作。 */
    private fun guardWithRecovery(task: Runnable): Runnable = Runnable {
        val outcome = recoverSafely()
        if (outcome == RecoveryOutcome.BLOCKED) {
            log("旧意图预写记录未能确认完成或清除，阻塞后续任务（等待下次前台/启动/事件重放重试）")
            // 被阻塞的 FutureTask（onDailyRefresh / restoreNow）必须取消，不能让等待方 get() 永久挂起。
            (task as? FutureTask<*>)?.cancel(false)
        } else {
            task.run()
        }
    }

    private fun enqueue(task: Runnable) {
        synchronized(submissionLock) { executor.execute(guardWithRecovery(task)) }
    }

    /**
     * 必须在 submissionLock 内调用：给事件/意图任务分配单调递增的提交序号，并与磁盘最大事件序号、已持久水位、
     * 尚未恢复的预写意图序号对齐（新序号必须严格大于这三者，否则新事件会被恢复后的水位误判为过期而丢弃）。
     * 任意一项读取失败（状态未知）都返回 null：拒绝分配，绝不用 0 顶替后继续提交。
     */
    private fun nextSeqLocked(): Long? {
        val maxOnDisk = readMaxEventSeq() ?: return null
        val pendingSeq = pendingIntentSeqOrNull() ?: return null
        val barrier = barrierSeqOrNull() ?: return null
        val seq = maxOf(nextSeq ?: 1L, maxOnDisk + 1L, barrier + 1L, pendingSeq + 1L)
        nextSeq = seq + 1L
        return seq
    }

    private fun enqueueIntent(task: (Long) -> Unit) {
        synchronized(submissionLock) {
            val seq = nextSeqLocked()
            if (seq == null) {
                log("读取持久意图/事件/水位状态失败，无法安全分配意图序号，跳过本次具名意图")
                return
            }
            // 恢复屏障：旧 WAL 未确认完成/清除之前，新的具名意图不得覆盖它或先执行。
            executor.execute(guardWithRecovery(Runnable { task(seq) }))
        }
    }

    fun sync(reapplyAfterRestore: Boolean) {
        enqueue(Runnable { runCatching { UniformQueueActions.runSync(guardedPort, reapplyAfterRestore) } })
    }

    /** 用户开关：在调用线程立即入队并返回 Future；打开走强制完整穿戴，成功后才清旧待办。 */
    fun submitUserToggle(enable: Boolean): Future<String> {
        lateinit var task: FutureTask<String>
        synchronized(submissionLock) {
            val seqOrNull = nextSeqLocked()
            task = FutureTask<String> {
                if (seqOrNull == null) {
                    log("读取持久意图/事件/水位状态失败，无法安全分配序号，拒绝本次用户操作")
                    guardedPort.intentJournalFailedMessage()
                } else {
                    val seq = seqOrNull
                    // 恢复屏障：先处理尚未完成的旧意图预写记录，再执行本次用户操作。
                    val recovery = recoverSafely()
                    if (recovery == RecoveryOutcome.BLOCKED) {
                        log("旧意图预写记录未能确认完成或清除，阻塞用户操作")
                        guardedPort.intentJournalFailedMessage()
                    } else if (!enable) {
                        UniformQueueActions.runUserToggle(guardedPort, enable = false)
                    } else if (!guardedPort.holdUniform()) {
                        ""
                    } else if (!beginIntent(UniformQueueEvents.toggleIntent(seq))) {
                        guardedPort.intentJournalFailedMessage()
                    } else {
                        val msg = UniformQueueActions.runUserToggle(guardedPort, enable = true)
                        if (msg.isEmpty() && guardedPort.holdUniform()) completeIntent(seq) else abortIntent()
                        msg
                    }
                }
            }
            executor.execute(task)
        }
        return task
    }

    /** 只还原（资源页等需要等待结果的场景）：入队并返回结果 Future。 */
    fun restoreNow(): Future<Boolean> {
        val task = FutureTask<Boolean> { port.restore() }
        enqueue(task)
        return task
    }

    fun onAppForeground() {
        synchronized(submissionLock) {
            // 应用内回到前台：先把当前磁盘上已存在的未消费事件（含之前处理失败/删除失败保留的旧事件）重放一次，
            // 再按最新状态对账；边界取入队这一刻的最大序号，之后追加的事件仍由各自的 drain 按提交顺序处理。
            // 若存在未完成的意图预写记录，先恢复该意图（幂等重做并完成提交），再重放旧事件。
            val bound = readMaxEventSeq()
            if (bound == null) {
                log("读取事件队列最大序号失败（状态未知），跳过本次前台重放与对账，保留事件待下次重试")
                // 仍然尝试恢复未完成意图（仅恢复，不消费事件）；恢复屏障自身失败时会阻塞并记录。
                executor.execute(guardWithRecovery(Runnable { log("事件最大序号未知：本次前台仅恢复意图，不重放事件") }))
            } else {
                executor.execute(guardWithRecovery(Runnable {
                    // 不能因为 bound==0 就跳过：旧版无序号事件/损坏事件的序号就是 0，仍需要被消费或清理。
                    drainEvents(upToSeq = bound)
                }))
                executor.execute(guardWithRecovery(Runnable { runCatching { UniformQueueActions.runForeground(guardedPort) } }))
            }
        }
    }

    /** 播放器新队列日开始：worker 上读写制服状态，PlayerEngine 不直接触碰。 */
    fun onQueueDayStarted(dayKey: String, allTracksDone: Boolean) {
        enqueueIntent { seq ->
            runCatching {
                val record = UniformQueueEvents.dayStartedIntent(seq, dayKey, allTracksDone)
                if (!beginIntent(record)) {
                    log("队列日开始意图预写失败，跳过（dayKey=$dayKey）")
                } else if (UniformQueueActions.onDayStart(guardedPort, dayKey, allTracksDone)) {
                    completeIntent(seq)
                } else {
                    log("播放器队列日开始：更新已释放标记失败（dayKey=$dayKey allTracksDone=$allTracksDone）")
                    abortIntent()
                }
            }
        }
    }

    /** 播放器停止：worker 上清已释放记录。 */
    fun onQueueStopped() {
        enqueueIntent { seq ->
            runCatching {
                if (!beginIntent(UniformQueueEvents.queueStoppedIntent(seq))) {
                    log("播放器停止意图预写失败，跳过")
                } else if (UniformQueueActions.onQueueStopped(guardedPort)) {
                    completeIntent(seq)
                } else {
                    log("播放器停止：清除已释放标记失败")
                    abortIntent()
                }
            }
        }
    }

    fun onModeChanged() {
        enqueueIntent { seq ->
            runCatching {
                if (!beginIntent(UniformQueueEvents.modeChangedIntent(seq))) {
                    log("档位变化意图预写失败，跳过")
                } else if (UniformQueueActions.onModeChanged(guardedPort)) {
                    completeIntent(seq)
                } else {
                    log("档位变化：清除已释放标记失败")
                    abortIntent()
                }
            }
        }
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
        val parsed = UniformQueueEvents.parse(event)
        synchronized(submissionLock) {
            // 锁内重新对照磁盘最大序号续号，避免复用到尚未消费的旧事件序号。
            val seq = nextSeqLocked()
            if (seq == null) {
                log("读取持久意图/事件/水位状态失败，无法安全分配事件序号，拒绝提交事件：$event")
                return false
            }
            val raw = UniformQueueEvents.withSeq(seq, event)
            val ok = runCatching { eventStore.append(raw) }.getOrDefault(false)
            if (ok) {
                // 恢复屏障：旧 WAL 未确认完成/清除时阻塞，不消费本次事件；确认后才 drain（本次事件序号严格大于旧 WAL 序号）。
                executor.execute(guardWithRecovery(Runnable {
                    drainEvents(upToSeq = seq)
                }))
            } else {
                // 主队列与持久兜底槽都没写进去：本次进程内降级为 worker 直接执行事件意图，并如实返回失败让调用方记录/重试。
                log("制服事件落盘失败（主队列与持久兜底均失败），降级为 worker 直接处理：$raw")
                executor.execute(guardWithRecovery(Runnable {
                    runCatching {
                        val processed = when (parsed?.kind) {
                            'F' -> UniformQueueActions.processFinishEvent(guardedPort, parsed.dayFinished, parsed.dayKey)
                            'T' -> UniformQueueActions.processTermEvent(guardedPort, parsed.dayKey)
                            else -> false
                        }
                        if (!processed) log("降级处理制服事件失败，未能登记必要状态：$raw；需重新触发收尾或外部诊断，不能保证自动恢复")
                    }
                }))
            }
            return ok
        }
    }

    /** 启动/恢复时重放磁盘上尚未消费的事件（也是 FIFO 中的一个普通任务；只消费入队时已存在的事件）。 */
    fun replayPendingEvents() {
        synchronized(submissionLock) {
            val bound = readMaxEventSeq()
            if (bound == null) {
                log("读取事件队列最大序号失败（状态未知），跳过本次启动重放，保留事件待下次重试")
                executor.execute(guardWithRecovery(Runnable { log("事件最大序号未知：本次启动仅恢复意图，不重放事件") }))
            } else {
                // 启动顺序：恢复屏障先恢复未完成意图（若有）；未能确认完成/清除则阻塞，不重放旧事件。
                executor.execute(guardWithRecovery(Runnable {
                    drainEvents(upToSeq = bound)
                }))
            }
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
            val seq = UniformQueueEvents.seqOf(raw)
            if (seq > upToSeq) break
            val barrier = barrierSeqOrNull()
            if (barrier == null) {
                log("读取意图水位失败（状态未知），暂停消费事件并保留待重试：$raw")
                break
            }
            val processed = if (barrier > 0L && seq <= barrier) {
                // 旧事件的重试被更新的已成功意图取代（如用户重新开启制服 / 新队列日开始 / 停止 / 切档）：
                // 只把它移出队列，绝不在新意图之后再次执行业务动作。
                log("跳过已被后续操作取代的旧制服事件：$raw")
                true
            } else {
                runCatching {
                    when (ev.kind) {
                        'F' -> UniformQueueActions.processFinishEvent(guardedPort, ev.dayFinished, ev.dayKey)
                        'T' -> UniformQueueActions.processTermEvent(guardedPort, ev.dayKey)
                        else -> false
                    }
                }.getOrDefault(false)
            }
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
