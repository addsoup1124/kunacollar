package com.local.bambi.immersive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 队列顺序/竞态测试：用假端口驱动生产同款 [UniformQueueActions] + [UniformIntentGate] + [UniformPolicy]。
 * 覆盖：finishDay 后立即重开开关、restoreLatest 被新任务顶掉、睡眠续播对账、锁定期开始、锁定期结束、
 * 还原失败重试、跨天补穿、约束↔支配保持 / 沉浸还原。
 */
class UniformQueueCoreTest {

    private class FakePort : UniformQueuePort {
        var lockedTerm = false
        var hold = true
        var applied = false
        var pending = false
        var releasedKey = ""
        var currentKey = "plan:1:1"
        var stale = false
        var restoreSucceeds = true
        val calls = mutableListOf<String>()

        val restoreCalls: Int get() = calls.count { it == "restore" }
        val applyCalls: Int get() = calls.count { it == "apply" }

        override fun lockedTerm(): Boolean = lockedTerm
        override fun holdUniform(): Boolean = hold
        override fun isApplied(): Boolean = applied
        override fun isRestorePending(): Boolean = pending
        override fun isDayReleased(): Boolean {
            if (releasedKey.isEmpty()) return false
            return if (currentKey.isNotEmpty()) releasedKey == currentKey else !applied
        }
        override fun isStaleForToday(): Boolean = applied && stale
        override fun clearRestorePending() { calls += "clearPending"; pending = false }
        override fun clearDayReleased() { calls += "clearReleased"; releasedKey = "" }
        override fun apply(): String {
            calls += "apply"
            if (!hold || pending || isDayReleased()) return ""
            applied = true; stale = false; return ""
        }
        override fun refresh(): Boolean { calls += "refresh"; stale = false; return true }
        override fun restore(): Boolean {
            if (lockedTerm) return false
            calls += "restore"
            if (!applied && !pending) return false
            if (!restoreSucceeds) { applied = true; pending = true; return false }
            applied = false; pending = false; return true
        }
        override fun markDayFinished(dayKey: String, pendingRestore: Boolean) {
            calls += "markDayFinished:$dayKey:$pendingRestore"
            releasedKey = dayKey; pending = pendingRestore
        }
        override fun markRestorePending() { calls += "markPending"; pending = true }
        override fun migrateLegacySound() { calls += "migrate" }
        override fun uniformShouldBeOn(): Boolean {
            if (!hold) return false
            if (lockedTerm) return applied
            return applied && !pending && !isDayReleased()
        }
        override fun enforceWallpaperIfChanged(): Boolean { calls += "enforce"; return true }
        override fun log(msg: String) { calls += "log:$msg" }
    }

    /** 模拟某个异步任务拿到锁后：只有代号仍最新才执行。 */
    private fun runTask(gate: UniformIntentGate, token: Long, action: () -> Unit): Boolean =
        gate.runIfLatest(token, action)

    @Test
    fun finishDay_then_user_reenable_old_restore_is_dropped() {
        val port = FakePort().apply { applied = true }
        val gate = UniformIntentGate()

        // 听完当天：同步落盘意图，再排代号受检的还原任务
        UniformQueueActions.persistFinish(port, dayFinished = true, dayKey = "plan:1:1")
        val restoreToken = gate.submit()
        assertTrue(port.pending)
        assertEquals("plan:1:1", port.releasedKey)

        // 用户立即重开手机制服：syncBlocking 取新代号、清标记并按最新状态执行
        val userToken = gate.submit()
        assertTrue(runTask(gate, userToken) {
            UniformQueueActions.runSync(port, prepare = { port.clearRestorePending(); port.clearDayReleased() }, reapplyAfterRestore = false)
        })
        assertTrue(port.applied)
        assertFalse(port.pending)

        // 迟到的 finishDay 还原任务：代号已过期，必须丢弃，不能把刚穿上的制服脱掉
        assertFalse(runTask(gate, restoreToken) { UniformQueueActions.runRestore(port) })
        assertEquals(0, port.restoreCalls)
        assertTrue(port.applied)
    }

    @Test
    fun restoreLatest_then_new_wear_task_stale_restore_does_not_override() {
        val port = FakePort().apply {
            applied = true; hold = true; lockedTerm = false
            markDayFinished("plan:1:1", pendingRestore = true) // 等价 LockTerm.end 先落的待还原+已释放
        }
        val gate = UniformIntentGate()
        val restoreToken = gate.submit() // LockTerm.end → restoreLatest 入队

        // 用户随后主动穿戴（例如关→开开关后 enable 分支）：新代号、清标记、穿戴成功
        val userToken = gate.submit()
        runTask(gate, userToken) {
            UniformQueueActions.runSync(port, prepare = { port.clearRestorePending(); port.clearDayReleased() }, reapplyAfterRestore = false)
        }
        assertTrue(port.applied)

        // 旧的还原任务拿到锁时已过期 → 丢弃
        assertFalse(runTask(gate, restoreToken) { UniformQueueActions.runRestore(port) })
        assertEquals(0, port.restoreCalls)
        assertTrue(port.applied)
    }

    @Test
    fun finishDay_without_new_intent_restores() {
        val port = FakePort().apply { applied = true }
        val gate = UniformIntentGate()
        val restoreToken = gate.submit()
        UniformQueueActions.persistFinish(port, dayFinished = true, dayKey = "plan:1:1")
        assertTrue(runTask(gate, restoreToken) { UniformQueueActions.runRestore(port) })
        assertEquals(1, port.restoreCalls)
        assertFalse(port.applied)
        assertFalse(port.pending)
        assertEquals("plan:1:1", port.releasedKey)
    }

    @Test
    fun finishDay_then_sleep_reconcile_restores_once_and_does_not_reapply() {
        val port = FakePort().apply { applied = true }
        val gate = UniformIntentGate()
        UniformQueueActions.persistFinish(port, dayFinished = true, dayKey = "plan:1:1")
        val restoreToken = gate.submit()

        // 睡眠循环续播：下一首 resume → reconcile → sync（带 reapply=true）先拿到锁
        val reconcileToken = gate.submit()
        runTask(gate, reconcileToken) {
            UniformQueueActions.runSync(port, prepare = null, reapplyAfterRestore = true)
        }
        assertEquals(1, port.restoreCalls)
        assertEquals(0, port.applyCalls)
        assertFalse(port.applied)
        assertFalse(port.pending)

        // 原 restoreLatest 任务过期，被丢弃
        assertFalse(runTask(gate, restoreToken) { UniformQueueActions.runRestore(port) })
        assertEquals(1, port.restoreCalls)
        assertEquals(0, port.applyCalls)
    }

    @Test
    fun lockTerm_end_pending_intent_survives_when_foreground_task_comes_first() {
        val port = FakePort().apply {
            applied = true; lockedTerm = false
            markDayFinished("plan:1:1", pendingRestore = true) // LockTerm.end 同步落盘的待还原意图
        }
        val gate = UniformIntentGate()
        val restoreToken = gate.submit() // restoreLatest 入队

        // 回到前台触发 onAppForeground：新代号，先拿到锁 → 看到 pending 应执行还原
        val fgToken = gate.submit()
        runTask(gate, fgToken) { UniformQueueActions.runForeground(port) }
        assertEquals(1, port.restoreCalls)
        assertEquals(0, port.applyCalls)
        assertFalse(port.applied)
        assertFalse(port.pending)
        assertEquals("plan:1:1", port.releasedKey) // 已释放日键保留 → 之后排队任务不会再穿回

        // 原 restoreLatest 被顶掉：丢弃（意图已完成）
        assertFalse(runTask(gate, restoreToken) { UniformQueueActions.runRestore(port) })
        assertEquals(1, port.restoreCalls)

        // 之后一个不带 reapply 的前台/对账任务：已释放日键命中 → 既不穿也不脱
        val nextToken = gate.submit()
        runTask(gate, nextToken) { UniformQueueActions.runSync(port, prepare = null, reapplyAfterRestore = false) }
        assertEquals(0, port.applyCalls)
        assertEquals(1, port.restoreCalls)
        assertFalse(port.applied)
    }

    @Test
    fun finishDay_then_lockTerm_starts_lockedTerm_wins_and_rejects_restore() {
        val port = FakePort().apply { applied = true }
        val gate = UniformIntentGate()
        UniformQueueActions.persistFinish(port, dayFinished = true, dayKey = "plan:1:1")
        val restoreToken = gate.submit()

        // 用户紧接着开始锁定期：lockedTerm=true，新对账任务先到
        port.lockedTerm = true
        val lockToken = gate.submit()
        runTask(gate, lockToken) { UniformQueueActions.runSync(port, prepare = null, reapplyAfterRestore = false) }
        assertTrue(port.applied)
        assertFalse(port.pending)
        assertEquals("", port.releasedKey)
        assertEquals(0, port.restoreCalls)

        // 即使旧 restoreLatest 没有被代号丢弃，Uniform.restore 在锁定期内也拒绝还原
        UniformQueueActions.runRestore(port)
        assertTrue(port.applied)
        assertEquals(0, port.restoreCalls) // FakePort.restore 在 lockedTerm 时在记录前返回前会记 "restore"? 见下
    }

    @Test
    fun restore_failure_keeps_pending_then_retries_to_success() {
        val port = FakePort().apply { applied = true; restoreSucceeds = false }
        val gate = UniformIntentGate()
        UniformQueueActions.persistFinish(port, dayFinished = true, dayKey = "plan:1:1")
        val restoreToken = gate.submit()
        runTask(gate, restoreToken) { UniformQueueActions.runRestore(port) }
        assertFalse(port.calls.none { it == "restore" })
        assertTrue(port.applied)
        assertTrue(port.pending) // 失败保留待还原

        // 下次对账（新的代号）：见 pending 先还原，成功后同一天已释放 → 不补穿
        port.restoreSucceeds = true
        val retryToken = gate.submit()
        runTask(gate, retryToken) { UniformQueueActions.runSync(port, prepare = null, reapplyAfterRestore = true) }
        assertEquals(2, port.restoreCalls)
        assertFalse(port.applied)
        assertFalse(port.pending)
        assertEquals(0, port.applyCalls)
    }

    @Test
    fun failed_restore_then_new_day_reapplies_after_restore() {
        val port = FakePort().apply {
            applied = true; pending = true; hold = true
            releasedKey = "plan:1:1" // 上次听完的旧日键
            currentKey = "plan:1:2"  // 新的一天开始播放（begin 清过释放键）
            releasedKey = ""
        }
        val gate = UniformIntentGate()
        val token = gate.submit()
        runTask(gate, token) { UniformQueueActions.runSync(port, prepare = null, reapplyAfterRestore = true) }
        assertEquals(1, port.restoreCalls)
        assertEquals(1, port.applyCalls) // 还原成功后补穿新一天的制服
        assertTrue(port.applied)
        assertFalse(port.pending)
    }

    @Test
    fun mode_switch_constraint_to_domination_keeps_uniform() {
        val port = FakePort().apply { applied = true; hold = true; lockedTerm = false; releasedKey = "" }
        UniformQueueActions.runSync(port, prepare = null, reapplyAfterRestore = false)
        assertEquals(0, port.restoreCalls)
        assertEquals(0, port.applyCalls)
        assertTrue(port.applied)
    }

    @Test
    fun mode_switch_to_immersion_restores_uniform() {
        val port = FakePort().apply { applied = true; hold = false } // 沉浸档：active(holdUniform)=false
        UniformQueueActions.runSync(port, prepare = null, reapplyAfterRestore = false)
        assertEquals(1, port.restoreCalls)
        assertFalse(port.applied)
    }
}
