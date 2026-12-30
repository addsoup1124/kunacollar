package com.local.bambi.immersive

/**
 * 手机制服队列的「平台操作」端口：把 Android 单例（Uniform / ImmersivePrefs / LockTerm / PlayerEngine）
 * 隔离在接口后面，使队列的决策与顺序逻辑可以在 JVM 上用假实现测试（不依赖 Android 运行时）。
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
    fun apply(): String
    fun refresh(): Boolean
    fun restore(): Boolean
    fun markDayFinished(dayKey: String, pendingRestore: Boolean)
    fun markRestorePending()
    fun migrateLegacySound()
    fun uniformShouldBeOn(): Boolean
    fun enforceWallpaperIfChanged(): Boolean
    fun log(msg: String)
}

/**
 * 手机制服队列的核心动作（纯 Kotlin，JVM 可测；并发调度与 Mutex/意图代号在 UniformQueue 里）。
 * 生产与测试走同一份代码：测试用假端口驱动真实的 [UniformPolicy] 与这里的状态转换。
 */
internal object UniformQueueActions {

    /** 提交了新的用户/对账意图后执行：先 prepare（仅代号最新时才会被调用），再按最新状态决策。 */
    fun runSync(port: UniformQueuePort, prepare: (() -> Unit)?, reapplyAfterRestore: Boolean): String {
        runCatching { prepare?.invoke() }
        return execute(port, reapplyAfterRestore)
    }

    /** 只做还原的任务体（restoreLatest 的协程拿到锁且代号仍最新时调用）。 */
    fun runRestore(port: UniformQueuePort) {
        port.restore()
    }

    /**
     * 当天听完 / 关闭模式的收尾①：在调用线程同步落盘持久意图（不查代号——
     * 它在任何更新的任务提交之前执行，所以不会迟到覆盖用户后续操作）。
     */
    fun persistFinish(port: UniformQueuePort, dayFinished: Boolean, dayKey: String) {
        val needRestore = port.isApplied() || port.isRestorePending()
        if (dayFinished && port.holdUniform()) {
            port.markDayFinished(dayKey, pendingRestore = needRestore)
        } else if (needRestore) {
            port.markRestorePending()
        }
    }

    /** 回到前台：清理锁定期残留标记 / 标出待还原重试，迁移旧铃声，按最新目标态执行，再做穿着维护。 */
    fun runForeground(port: UniformQueuePort) {
        if (port.lockedTerm()) {
            port.clearRestorePending()
            port.clearDayReleased()
        } else if (port.isRestorePending()) {
            port.log("发现待还原制服，前台重试还原")
        }
        port.migrateLegacySound()
        execute(port, reapplyAfterRestore = false)
        if (port.uniformShouldBeOn()) {
            if (port.isStaleForToday()) port.refresh() else port.enforceWallpaperIfChanged()
        }
    }

    /** 按最新状态计算目标态并执行（对应旧实现 executeLocked）。 */
    fun execute(port: UniformQueuePort, reapplyAfterRestore: Boolean = false): String {
        val lockedTerm = port.lockedTerm()
        val hold = port.holdUniform()
        val applied = port.isApplied()
        val pending = port.isRestorePending()
        val released = port.isDayReleased()
        val stale = applied && port.isStaleForToday()
        if (lockedTerm) {
            // 锁定期内整期穿着：残留的待还原 / 已释放标记作废，否则 uniformShouldBeOn 会变 false。
            port.clearRestorePending()
            port.clearDayReleased()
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
            UniformAction.APPLY -> port.apply()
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
