package com.local.bambi.immersive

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
}
