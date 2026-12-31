package com.local.bambi.immersive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 队列顺序/竞态测试：用假端口（含桌面/锁屏两面墙纸状态，可模拟“桌面恢复成功、锁屏失败”）驱动生产同款
 * [UniformQueueActions] + [UniformPolicy] + [UniformQueueEvents]。
 *
 * 生产队列是单线程 FIFO worker：下面的用例按提交顺序依次调用动作，即等价于 worker 的执行顺序；
 * 后提交的用户操作（runUserToggle）排在旧完成事件之后，其效果最后生效。
 */
class UniformQueueCoreTest {

    private enum class Wall { UNIFORM, PRESET }

    private class FakePort : UniformQueuePort {
        var lockedTerm = false
        var hold = true
        var applied = false
        var pending = false
        var releasedKey = ""
        var currentKey = "plan:1:1"
        /** 仅 applied=true 时有效：壁纸不是今天的。 */
        var stale = false
        /** 模拟锁屏写入失败：restore 时桌面恢复成功、锁屏保持原样，返回失败并留下 applied=true + pending=true。 */
        var restoreLockFails = false
        /** 模拟无壁纸池时强制完整穿戴失败（Uniform.apply(force=true) 返回错误文案）。 */
        var forceWearFails = false
        /** 模拟关键状态标记的 commit 返回 false（不修改状态、不写盘）。 */
        var markDayFinishedFails = false
        var markPendingFails = false
        var markDayReleasedFails = false
        var clearPendingFails = false
        var clearReleasedFails = false

        var deskWall = Wall.PRESET
        var lockWall = Wall.PRESET
        val calls = mutableListOf<String>()
        val applyCalls: Int get() = calls.count { it == "apply" }
        val applyForceCalls: Int get() = calls.count { it == "applyForce" }
        val restoreCalls: Int get() = calls.count { it == "restore" }

        fun wearBoth() { deskWall = Wall.UNIFORM; lockWall = Wall.UNIFORM; applied = true; stale = false }

        override fun lockedTerm(): Boolean = lockedTerm
        override fun holdUniform(): Boolean = hold
        override fun isApplied(): Boolean = applied
        override fun isRestorePending(): Boolean = pending
        override fun isStaleForToday(): Boolean = applied && stale
        override fun isDayReleased(): Boolean {
            if (releasedKey.isEmpty()) return false
            return if (currentKey.isNotEmpty()) releasedKey == currentKey else !applied
        }
        override fun currentDayKey(): String = currentKey
        override fun intentBarrierSeq(): Long = 0L
        override fun pendingIntentRecord(): String = ""
        override fun beginIntent(record: String): Boolean = true
        override fun completeIntent(seq: Long): Boolean = true
        override fun abortIntent(): Boolean = true
        override fun intentJournalFailedMessage(): String = "操作状态未能保存，请重试"
        override fun clearRestorePending(): Boolean {
            if (clearPendingFails) return false
            if (pending) { calls += "clearPending"; pending = false }
            return true
        }
        override fun clearDayReleased(): Boolean {
            if (clearReleasedFails) return false
            if (releasedKey.isNotEmpty()) { calls += "clearReleased"; releasedKey = "" }
            return true
        }
        override fun apply(): String {
            if (!hold || pending || isDayReleased()) return ""
            calls += "apply"
            wearBoth()
            return ""
        }
        override fun applyForce(): String {
            if (!hold) return ""
            if (forceWearFails) return "手机制服需要壁纸包"
            calls += "applyForce"
            wearBoth()
            return ""
        }
        override fun refresh(): Boolean {
            if (!applied || !stale) return false
            calls += "refresh"
            wearBoth()
            return true
        }
        override fun restore(): Boolean {
            if (lockedTerm) return false
            if (!applied && !pending) return false
            calls += "restore"
            if (restoreLockFails) {
                // 桌面恢复成功，锁屏写入失败：锁屏保持原样；状态回到 applied=true + pending=true、appliedDay=今天（stale=false）
                deskWall = Wall.PRESET
                applied = true; pending = true; stale = false
                return false
            }
            deskWall = Wall.PRESET; lockWall = Wall.PRESET
            applied = false; pending = false; stale = false
            return true
        }
        override fun markDayFinished(dayKey: String, pendingRestore: Boolean): Boolean {
            calls += "markDayFinished"
            if (markDayFinishedFails) return false
            releasedKey = dayKey; pending = pendingRestore
            return true
        }
        override fun markRestorePending(): Boolean {
            calls += "markPending"
            if (markPendingFails) return false
            pending = true
            return true
        }
        override fun markDayReleased(dayKey: String): Boolean {
            if (dayKey.isEmpty()) return false
            calls += "markDayReleased"
            if (markDayReleasedFails) return false
            releasedKey = dayKey
            return true
        }
        override fun markerClearFailedMessage(): String = "旧待办状态未能保存，请重试"
        override fun retargetAfterWallPackRemoved(hashes: Set<String>): Boolean { calls += "retarget"; return true }
        override fun migrateLegacySound() { calls += "migrate" }
        override fun uniformShouldBeOn(): Boolean {
            if (!hold) return false
            if (lockedTerm) return applied
            return applied && !pending && !isDayReleased()
        }
        override fun enforceWallpaperIfChanged(): Boolean { calls += "enforce"; return true }
        override fun log(msg: String) { calls += "log:$msg" }
    }

    // ---------------- 完成事件 + 用户操作顺序 ----------------

    @Test
    fun finish_event_without_new_intent_restores_and_keeps_released_key() {
        val port = FakePort().apply { wearBoth() }
        UniformQueueActions.processFinishEvent(port, dayFinished = true, dayKey = "plan:1:1")
        assertEquals(Wall.PRESET, port.deskWall)
        assertEquals(Wall.PRESET, port.lockWall)
        assertFalse(port.applied)
        assertFalse(port.pending)
        assertEquals("plan:1:1", port.releasedKey)
        assertEquals(1, port.restoreCalls)
    }

    @Test
    fun finish_event_then_later_user_enable_final_state_is_worn() {
        // GPT 场景 1：finishDay 的持久事件先提交，随后用户立即重新开启制服（点击顺序在后）。
        // FIFO worker：完成事件先还原；用户操作后在最后执行强制完整穿戴 → 用户的新意图最终生效。
        val port = FakePort().apply { wearBoth() }
        UniformQueueActions.processFinishEvent(port, dayFinished = true, dayKey = "plan:1:1")
        assertFalse(port.applied)

        val msg = UniformQueueActions.runUserToggle(port, enable = true)
        assertEquals("", msg)
        assertEquals(Wall.UNIFORM, port.deskWall)
        assertEquals(Wall.UNIFORM, port.lockWall)
        assertTrue(port.applied)
        assertFalse(port.pending)
        assertEquals("", port.releasedKey)
        assertEquals(1, port.restoreCalls)
        assertEquals(1, port.applyForceCalls)
    }

    @Test
    fun user_enable_then_finish_event_finish_wins_because_it_happened_later() {
        // 用户先打开制服，随后当天播完（完成事件在之后提交）→ 最终应当是还原状态。
        val port = FakePort().apply { applied = false }
        UniformQueueActions.runUserToggle(port, enable = true)
        assertTrue(port.applied)

        UniformQueueActions.processFinishEvent(port, dayFinished = true, dayKey = "plan:1:1")
        assertEquals(Wall.PRESET, port.deskWall)
        assertEquals(Wall.PRESET, port.lockWall)
        assertFalse(port.applied)
        assertEquals("plan:1:1", port.releasedKey)
    }

    @Test
    fun finish_event_then_sleep_reconcile_restores_once_and_does_not_reapply() {
        val port = FakePort().apply { wearBoth() }
        UniformQueueActions.processFinishEvent(port, dayFinished = true, dayKey = "plan:1:1")
        val restoreBefore = port.restoreCalls

        // 睡眠循环下一首 resume → reconcile → runSync(reapply=true)：见 released 且未穿着 → IDLE
        UniformQueueActions.runSync(port, reapplyAfterRestore = true)
        assertEquals(restoreBefore, port.restoreCalls)
        assertEquals(0, port.applyCalls)
        assertEquals(0, port.applyForceCalls)
        assertEquals(Wall.PRESET, port.deskWall)
        assertFalse(port.applied)
    }

    // ---------------- 单侧恢复失败 / 部分状态 ----------------

    @Test
    fun partial_restore_failure_then_reconcile_retries_and_succeeds() {
        // 桌面恢复成功、锁屏失败：applied=true + pending=true（appliedDay=今天，stale=false）。
        val port = FakePort().apply { wearBoth(); restoreLockFails = true }
        UniformQueueActions.processFinishEvent(port, dayFinished = true, dayKey = "plan:1:1")
        assertEquals(Wall.PRESET, port.deskWall)
        assertEquals(Wall.UNIFORM, port.lockWall)
        assertTrue(port.applied)
        assertTrue(port.pending)

        // 下一次对账（如回前台）不能因为 applied && !stale 而 IDLE：pending 优先 → 再还原一次
        port.restoreLockFails = false
        UniformQueueActions.runSync(port, reapplyAfterRestore = true)
        assertEquals(Wall.PRESET, port.deskWall)
        assertEquals(Wall.PRESET, port.lockWall)
        assertFalse(port.applied)
        assertFalse(port.pending)
        assertEquals(0, port.applyCalls)
        assertEquals(0, port.applyForceCalls)
    }

    @Test
    fun partial_restore_failure_then_user_enable_rewrites_both_walls() {
        // GPT 场景 2：桌面恢复成功、锁屏失败后用户重新开启制服。
        // 旧实现会清 pending 后 applied&&!stale 判 IDLE，留下桌面常驻/锁屏制服的不一致；
        // 新实现强制完整穿戴两面，成功后再清旧待办。
        val port = FakePort().apply { wearBoth(); restoreLockFails = true }
        UniformQueueActions.processFinishEvent(port, dayFinished = true, dayKey = "plan:1:1")
        assertTrue(port.applied && port.pending)
        assertEquals(Wall.PRESET, port.deskWall)
        assertEquals(Wall.UNIFORM, port.lockWall)

        val msg = UniformQueueActions.runUserToggle(port, enable = true)
        assertEquals("", msg)
        assertEquals(Wall.UNIFORM, port.deskWall)
        assertEquals(Wall.UNIFORM, port.lockWall)
        assertTrue(port.applied)
        assertFalse(port.pending)
        assertEquals("", port.releasedKey)
        assertEquals(1, port.applyForceCalls)
    }

    @Test
    fun force_wear_without_wallpaper_pool_fails_and_keeps_old_markers() {
        // 壁纸池为空时强制穿戴返回错误文案：不能被当作“完整重穿成功”而清掉旧的待还原/已释放待办。
        val port = FakePort().apply { wearBoth(); restoreLockFails = true }
        UniformQueueActions.processFinishEvent(port, dayFinished = true, dayKey = "plan:1:1")
        assertTrue(port.applied && port.pending)

        port.forceWearFails = true
        val msg = UniformQueueActions.runUserToggle(port, enable = true)
        assertTrue(msg.isNotEmpty())
        assertTrue(port.pending)
        assertEquals("plan:1:1", port.releasedKey)
        assertEquals(Wall.PRESET, port.deskWall)
        assertEquals(Wall.UNIFORM, port.lockWall)
        assertEquals(0, port.applyForceCalls)

        // 导入壁纸包后重开成功：两面重写为制服并清旧待办
        port.forceWearFails = false
        assertEquals("", UniformQueueActions.runUserToggle(port, enable = true))
        assertEquals(Wall.UNIFORM, port.deskWall)
        assertEquals(Wall.UNIFORM, port.lockWall)
        assertFalse(port.pending)
        assertEquals("", port.releasedKey)
    }

    // ---------------- 播放器队列开始/停止命令（worker 上执行） ----------------

    @Test
    fun on_day_start_replay_completed_day_not_worn_marks_released_and_no_rewear() {
        val port = FakePort().apply { applied = false }
        UniformQueueActions.onDayStart(port, "plan:1:1", allTracksDone = true)
        assertEquals("plan:1:1", port.releasedKey)
        UniformQueueActions.runSync(port, reapplyAfterRestore = true)
        assertFalse(port.applied)
        assertEquals(0, port.applyCalls)
        assertEquals(0, port.applyForceCalls)
    }

    @Test
    fun on_day_start_replay_completed_day_while_worn_keeps_worn() {
        val port = FakePort().apply { wearBoth(); releasedKey = "plan:1:1" }
        UniformQueueActions.onDayStart(port, "plan:1:1", allTracksDone = true)
        assertEquals("", port.releasedKey) // 正穿着：清掉旧释放键，保持穿着
        UniformQueueActions.runSync(port, reapplyAfterRestore = true)
        assertTrue(port.applied)
        assertEquals(Wall.UNIFORM, port.deskWall)
        assertEquals(Wall.UNIFORM, port.lockWall)
        assertEquals(0, port.restoreCalls) // 保持穿着不会再还原
    }

    @Test
    fun on_day_start_unfinished_clears_released_and_sync_wears() {
        val port = FakePort().apply { applied = false; releasedKey = "plan:1:1"; currentKey = "plan:1:2" }
        UniformQueueActions.onDayStart(port, "plan:1:2", allTracksDone = false)
        assertEquals("", port.releasedKey)
        UniformQueueActions.runSync(port, reapplyAfterRestore = true)
        assertTrue(port.applied)
        assertEquals(Wall.UNIFORM, port.deskWall)
        assertEquals(Wall.UNIFORM, port.lockWall)
    }

    @Test
    fun on_queue_stopped_clears_released_key() {
        val port = FakePort().apply { applied = true; releasedKey = "plan:1:1" }
        UniformQueueActions.onQueueStopped(port)
        assertEquals("", port.releasedKey)
    }

    // ---------------- 还原过程中 / 之后启动锁定期 ----------------

    @Test
    fun lock_term_started_after_restore_finished_re_wears_complete_uniform() {
        // GPT 场景 3a：壁纸还原期间启动锁定期 —— 还原已执行完（制服被脱下），随后锁定期对账到来。
        val port = FakePort().apply { wearBoth() }
        UniformQueueActions.processFinishEvent(port, dayFinished = true, dayKey = "plan:1:1")
        assertFalse(port.applied)
        assertEquals(Wall.PRESET, port.deskWall)

        port.lockedTerm = true
        UniformQueueActions.runSync(port, reapplyAfterRestore = false)
        assertEquals(Wall.UNIFORM, port.deskWall)
        assertEquals(Wall.UNIFORM, port.lockWall)
        assertTrue(port.applied)
        assertFalse(port.pending)
        assertEquals("", port.releasedKey)
        assertEquals(1, port.applyForceCalls)
    }

    @Test
    fun lock_term_started_during_partial_restore_repairs_both_walls() {
        // GPT 场景 3b：还原只恢复了桌面（锁屏失败）时锁定期已经开启 → 不能只恢复一侧，必须完整重穿两面。
        val port = FakePort().apply { wearBoth(); restoreLockFails = true }
        UniformQueueActions.processFinishEvent(port, dayFinished = true, dayKey = "plan:1:1")
        assertEquals(Wall.PRESET, port.deskWall)
        assertEquals(Wall.UNIFORM, port.lockWall)
        assertTrue(port.applied && port.pending)

        port.lockedTerm = true
        UniformQueueActions.runSync(port, reapplyAfterRestore = false)
        assertEquals(Wall.UNIFORM, port.deskWall)
        assertEquals(Wall.UNIFORM, port.lockWall)
        assertTrue(port.applied)
        assertFalse(port.pending)
        assertEquals("", port.releasedKey)
    }

    @Test
    fun finish_event_consumed_while_lock_term_already_active_is_skipped() {
        val port = FakePort().apply { wearBoth(); lockedTerm = true }
        UniformQueueActions.processFinishEvent(port, dayFinished = true, dayKey = "plan:1:1")
        // 锁定期已激活：完成事件不得把制服脱掉，也不写释放/待还原标记
        assertTrue(port.applied)
        assertFalse(port.pending)
        assertEquals("", port.releasedKey)
        assertEquals(0, port.restoreCalls)
        assertEquals(Wall.UNIFORM, port.deskWall)
        assertEquals(Wall.UNIFORM, port.lockWall)
    }

    // ---------------- 锁定期结束 ----------------

    @Test
    fun term_ended_event_restores_and_foreground_does_not_re_wear() {
        val port = FakePort().apply { wearBoth(); currentKey = "" } // 停止后队列已清空
        UniformQueueActions.processTermEvent(port, "")
        assertEquals(Wall.PRESET, port.deskWall)
        assertEquals(Wall.PRESET, port.lockWall)
        assertFalse(port.applied)
        assertFalse(port.pending)
        assertEquals(TERM_ENDED_SENTINEL, port.releasedKey)

        // 结束后回到前台：已释放占位命中（队列空且未穿着）→ 不能重穿
        UniformQueueActions.runForeground(port)
        assertEquals(Wall.PRESET, port.deskWall)
        assertFalse(port.applied)
        assertEquals(0, port.applyCalls)
        assertEquals(0, port.applyForceCalls)
    }

    @Test
    fun term_ended_then_user_enable_wears_and_clears_markers() {
        val port = FakePort().apply { wearBoth(); currentKey = "" }
        UniformQueueActions.processTermEvent(port, "")
        UniformQueueActions.runUserToggle(port, enable = true)
        assertEquals(Wall.UNIFORM, port.deskWall)
        assertEquals(Wall.UNIFORM, port.lockWall)
        assertTrue(port.applied)
        assertFalse(port.pending)
        assertEquals("", port.releasedKey)
    }

    @Test
    fun term_ended_then_new_day_playback_wears_normally() {
        val port = FakePort().apply { wearBoth(); currentKey = "plan:1:1" }
        UniformQueueActions.processTermEvent(port, "plan:1:1")
        assertFalse(port.applied)
        assertEquals("plan:1:1", port.releasedKey)

        // 新一天开始：playQueue 清释放键、日键变化
        port.clearDayReleased()
        port.currentKey = "plan:1:2"
        UniformQueueActions.runSync(port, reapplyAfterRestore = true)
        assertEquals(Wall.UNIFORM, port.deskWall)
        assertEquals(Wall.UNIFORM, port.lockWall)
        assertTrue(port.applied)
    }

    // ---------------- 失败重试 / 跨天补穿 / 切档 ----------------

    @Test
    fun failed_restore_then_new_day_reapplies_after_restore() {
        val port = FakePort().apply {
            hold = true; stale = false
            deskWall = Wall.PRESET; lockWall = Wall.UNIFORM
            applied = true; pending = true
            releasedKey = ""           // playQueue.begin 清过旧释放键
            currentKey = "plan:1:2"    // 新的一天
        }
        UniformQueueActions.runSync(port, reapplyAfterRestore = true)
        // 先完成旧待办还原（两面回常驻），再补穿新一天的制服（两面制服）
        assertEquals(1, port.restoreCalls)
        assertEquals(1, port.applyCalls)
        assertEquals(Wall.UNIFORM, port.deskWall)
        assertEquals(Wall.UNIFORM, port.lockWall)
        assertTrue(port.applied)
        assertFalse(port.pending)
    }

    @Test
    fun switch_to_immersion_restores_uniform() {
        val port = FakePort().apply { wearBoth(); hold = false } // 沉浸档：active(holdUniform)=false
        UniformQueueActions.processFinishEvent(port, dayFinished = false, dayKey = "")
        assertEquals(Wall.PRESET, port.deskWall)
        assertEquals(Wall.PRESET, port.lockWall)
        assertFalse(port.applied)
    }

    @Test
    fun mode_switch_constraint_to_domination_keeps_uniform() {
        val port = FakePort().apply { wearBoth() } // applied=true, hold=true, 未释放, 非 stale
        UniformQueueActions.runSync(port, reapplyAfterRestore = false)
        assertEquals(Wall.UNIFORM, port.deskWall)
        assertEquals(Wall.UNIFORM, port.lockWall)
        assertTrue(port.applied)
        assertEquals(0, port.restoreCalls)
        assertEquals(0, port.applyCalls)
        assertEquals(0, port.applyForceCalls)
    }

    // ---------------- 持久事件编解码 / 重放幂等 ----------------

    @Test
    fun events_encode_decode_roundtrip() {
        val f1 = UniformQueueEvents.parse(UniformQueueEvents.finishEvent(true, "plan:1:3"))
        assertNotNull(f1)
        assertEquals('F', f1!!.kind)
        assertTrue(f1.dayFinished)
        assertEquals("plan:1:3", f1.dayKey)

        val f0 = UniformQueueEvents.parse(UniformQueueEvents.finishEvent(false, ""))
        assertNotNull(f0)
        assertFalse(f0!!.dayFinished)
        assertEquals("", f0.dayKey)

        val t = UniformQueueEvents.parse(UniformQueueEvents.termEvent("plan:2:5"))
        assertNotNull(t)
        assertEquals('T', t!!.kind)
        assertEquals("plan:2:5", t.dayKey)

        val tEmpty = UniformQueueEvents.parse(UniformQueueEvents.termEvent(""))
        assertNotNull(tEmpty)
        assertEquals("", tEmpty!!.dayKey)
        assertNull(UniformQueueEvents.parse(""))
        assertNull(UniformQueueEvents.parse("X|what"))
    }

    @Test
    fun replaying_same_finish_event_is_idempotent() {
        val port = FakePort().apply { wearBoth() }
        UniformQueueActions.processFinishEvent(port, dayFinished = true, dayKey = "plan:1:1")
        assertEquals(Wall.PRESET, port.deskWall)
        assertFalse(port.applied)

        // 进程在“标记已落盘、事件尚未移除”时重启 → 同一事件再处理一次：不得重穿，状态不变
        UniformQueueActions.processFinishEvent(port, dayFinished = true, dayKey = "plan:1:1")
        assertEquals(Wall.PRESET, port.deskWall)
        assertEquals(Wall.PRESET, port.lockWall)
        assertFalse(port.applied)
        assertFalse(port.pending)
        assertEquals("plan:1:1", port.releasedKey)
        assertEquals(0, port.applyCalls)
        assertEquals(0, port.applyForceCalls)
    }

    // ---------------- 状态标记 commit 失败：结果必须如实传回队列核心 ----------------

    @Test
    fun finish_event_with_failed_day_finished_commit_reports_failure_and_skips_restore() {
        val port = FakePort().apply { wearBoth(); markDayFinishedFails = true }
        val ok = UniformQueueActions.processFinishEvent(port, dayFinished = true, dayKey = "plan:1:1")
        assertFalse(ok)
        assertTrue(port.applied)
        assertEquals("", port.releasedKey)
        assertFalse(port.pending)
        assertEquals(0, port.restoreCalls)
    }

    @Test
    fun finish_event_with_failed_pending_commit_reports_failure_and_skips_restore() {
        val port = FakePort().apply { wearBoth(); markPendingFails = true }
        val ok = UniformQueueActions.processFinishEvent(port, dayFinished = false, dayKey = "")
        assertFalse(ok)
        assertTrue(port.applied)
        assertFalse(port.pending)
        assertEquals(0, port.restoreCalls)
    }

    @Test
    fun term_event_with_failed_marker_commit_reports_failure_and_skips_restore() {
        val port = FakePort().apply { wearBoth(); currentKey = ""; markDayFinishedFails = true }
        val ok = UniformQueueActions.processTermEvent(port, "")
        assertFalse(ok)
        assertTrue(port.applied)
        assertEquals("", port.releasedKey)
        assertEquals(0, port.restoreCalls)
    }

    @Test
    fun user_enable_reports_error_when_pending_marker_cannot_be_cleared() {
        val port = FakePort().apply { wearBoth(); pending = true; releasedKey = "plan:1:1"; clearPendingFails = true }
        val msg = UniformQueueActions.runUserToggle(port, enable = true)
        assertTrue(msg.isNotEmpty())
        assertTrue(port.applied)
        assertTrue(port.pending)
        // 落盘恢复后重试：清除成功才返回空串并清掉旧待办
        port.clearPendingFails = false
        assertEquals("", UniformQueueActions.runUserToggle(port, enable = true))
        assertFalse(port.pending)
        assertEquals("", port.releasedKey)
    }

    @Test
    fun user_enable_reports_error_when_released_marker_cannot_be_cleared() {
        val port = FakePort().apply { wearBoth(); releasedKey = "plan:1:1"; clearReleasedFails = true }
        val msg = UniformQueueActions.runUserToggle(port, enable = true)
        assertTrue(msg.isNotEmpty())
        assertEquals("plan:1:1", port.releasedKey)
        port.clearReleasedFails = false
        assertEquals("", UniformQueueActions.runUserToggle(port, enable = true))
        assertEquals("", port.releasedKey)
    }

    @Test
    fun on_day_start_reports_failure_when_released_marker_commit_fails() {
        val port = FakePort().apply { applied = false; markDayReleasedFails = true }
        val ok = UniformQueueActions.onDayStart(port, "plan:1:1", allTracksDone = true)
        assertFalse(ok)
        assertEquals("", port.releasedKey)
    }
}
