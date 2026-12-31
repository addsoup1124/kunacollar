package com.local.bambi.immersive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/**
 * 针对**真实队列类** [UniformSerialQueue] 的调度与持久事件测试（纯 JVM）：
 *  * 可控 [ManualExecutor] 模拟单线程 FIFO worker：测试决定任务何时执行，验证提交顺序；
 *  * [FakeEventStore] 模拟 Android SharedPreferences 事件队列，可注入 append 失败 / remove 失败 / 损坏事件 / 重启；
 *  * [TestPort] 模拟含桌面/锁屏两面墙纸状态的 AndroidUniformPort。
 */
class UniformSerialQueueTest {

    private enum class W { UNIFORM, PRESET }

    private class TestPort : UniformQueuePort {
        var lockedTerm = false
        var hold = true
        var applied = false
        var pending = false
        var releasedKey = ""
        var currentKey = "plan:1:1"
        var stale = false
        var restoreLockFails = false
        var forceWearFails = false
        var deskWall = W.PRESET
        var lockWall = W.PRESET
        val calls = mutableListOf<String>()

        fun wearBoth() { deskWall = W.UNIFORM; lockWall = W.UNIFORM; applied = true; stale = false }
        fun count(name: String) = calls.count { it == name }

        override fun lockedTerm(): Boolean = lockedTerm
        override fun holdUniform(): Boolean = hold
        override fun isApplied(): Boolean = applied
        override fun isRestorePending(): Boolean = pending
        override fun isStaleForToday(): Boolean = applied && stale
        override fun isDayReleased(): Boolean {
            if (releasedKey.isEmpty()) return false
            return if (currentKey.isNotEmpty()) releasedKey == currentKey else !applied
        }
        override fun clearRestorePending() { if (pending) { calls += "clearPending"; pending = false } }
        override fun clearDayReleased() { if (releasedKey.isNotEmpty()) { calls += "clearReleased"; releasedKey = "" } }
        override fun apply(): String {
            if (!hold || pending || isDayReleased()) return ""
            calls += "apply"; wearBoth(); return ""
        }
        override fun applyForce(): String {
            if (!hold) return ""
            if (forceWearFails) return "手机制服需要壁纸包"
            calls += "applyForce"; wearBoth(); return ""
        }
        override fun refresh(): Boolean {
            if (!applied || !stale) return false
            calls += "refresh"; wearBoth(); return true
        }
        override fun restore(): Boolean {
            if (lockedTerm) return false
            if (!applied && !pending) return false
            calls += "restore"
            if (restoreLockFails) {
                deskWall = W.PRESET; applied = true; pending = true; stale = false
                return false
            }
            deskWall = W.PRESET; lockWall = W.PRESET; applied = false; pending = false; stale = false
            return true
        }
        override fun markDayFinished(dayKey: String, pendingRestore: Boolean) {
            calls += "markDayFinished"; releasedKey = dayKey; pending = pendingRestore
        }
        override fun markRestorePending() { calls += "markPending"; pending = true }
        override fun markDayReleased(dayKey: String) {
            if (dayKey.isNotEmpty()) { calls += "markDayReleased"; releasedKey = dayKey }
        }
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

    /** 可控 FIFO 执行器：模拟单线程 worker，测试决定何时执行下一个任务。 */
    private class ManualExecutor : Executor {
        private val tasks = ArrayDeque<Runnable>()
        override fun execute(command: Runnable) { synchronized(this) { tasks.addLast(command) } }
        fun pendingCount(): Int = synchronized(this) { tasks.size }
        fun runNext(): Boolean {
            val t = synchronized(this) { if (tasks.isEmpty()) null else tasks.removeFirst() } ?: return false
            t.run()
            return true
        }
        fun runAll() { while (runNext()) { /* run */ } }
    }

    private open class FakeEventStore : UniformEventStore {
        val events = mutableListOf<String>()
        var appendOk = true
        var removeFailures = 0
        override fun append(event: String): Boolean = synchronized(this) {
            if (!appendOk) return false
            events.add(event); true
        }
        override fun peek(): String? = synchronized(this) { events.firstOrNull() }
        override fun remove(expected: String): Boolean = synchronized(this) {
            if (removeFailures > 0) { removeFailures--; return false }
            if (events.firstOrNull() == expected) { events.removeAt(0); true } else false
        }
    }

    /** append 阻塞在临界区内（模拟 commit 慢），用于验证 append+入队与其它提交互斥。 */
    private class BlockingAppendStore : FakeEventStore() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        override fun append(event: String): Boolean {
            entered.countDown()
            release.await(3, TimeUnit.SECONDS)
            return super.append(event)
        }
    }

    // ---------------- 提交顺序 / 原子 append+入队 ----------------

    @Test
    fun finish_day_event_then_user_toggle_runs_in_submission_order() {
        val port = TestPort().apply { wearBoth() }
        val store = FakeEventStore()
        val exec = ManualExecutor()
        val q = UniformSerialQueue(port, store, exec)

        assertTrue(q.finishDay(true, "plan:1:1")) // append + enqueue drain
        val future = q.submitUserToggle(true)     // 点击在完成事件之后：排在 drain 后
        exec.runAll()

        assertEquals("", future.get())
        assertTrue(port.applied)
        assertEquals(W.UNIFORM, port.deskWall)
        assertEquals(W.UNIFORM, port.lockWall)
        assertFalse(port.pending)
        assertEquals("", port.releasedKey)
        assertTrue(store.events.isEmpty())
        assertTrue(port.calls.indexOf("restore") in 0 until port.calls.indexOf("applyForce"))
    }

    @Test
    fun user_toggle_submitted_before_finish_event_finish_restores_afterwards() {
        val port = TestPort().apply { applied = false }
        val store = FakeEventStore()
        val exec = ManualExecutor()
        val q = UniformSerialQueue(port, store, exec)

        val future = q.submitUserToggle(true) // 用户先打开
        assertTrue(q.finishDay(true, "plan:1:1")) // 之后播完
        exec.runAll()

        assertEquals("", future.get())
        assertFalse(port.applied)
        assertEquals(W.PRESET, port.deskWall)
        assertEquals(W.PRESET, port.lockWall)
        assertEquals("plan:1:1", port.releasedKey)
        assertTrue(store.events.isEmpty())
    }

    @Test
    fun append_and_enqueue_are_linearized_against_user_toggle() {
        // 完成事件线程先进入 append（持有 submissionLock 且被阻塞）；此时用户点击 toggle 必须等待，
        // 不能先于 drain 入队。释放 append 后任务顺序应为 [drain, toggle]，最终用户开启生效。
        val port = TestPort().apply { wearBoth() }
        val store = BlockingAppendStore()
        val exec = ManualExecutor()
        val q = UniformSerialQueue(port, store, exec)

        val finishResult = AtomicReference<Boolean>()
        val ta = thread { finishResult.set(q.finishDay(true, "plan:1:1")) }
        assertTrue(store.entered.await(2, TimeUnit.SECONDS))

        val userFuture = AtomicReference<Future<String>>()
        val tb = thread { userFuture.set(q.submitUserToggle(true)) }
        Thread.sleep(200)
        // A 还卡在 append（未把 drain 入队），B 被 submissionLock 挡住 → 队列里暂时没有任何任务
        assertEquals(0, exec.pendingCount())

        store.release.countDown()
        ta.join(3000)
        tb.join(3000)
        assertEquals(true, finishResult.get())
        assertEquals(2, exec.pendingCount())

        exec.runAll()
        assertEquals("", userFuture.get().get())
        assertTrue(port.applied)
        assertEquals(W.UNIFORM, port.deskWall)
        assertEquals(W.UNIFORM, port.lockWall)
        assertEquals("", port.releasedKey)
        assertTrue(port.calls.indexOf("restore") in 0 until port.calls.indexOf("applyForce"))
        assertTrue(store.events.isEmpty())
    }

    // ---------------- 持久事件：追加 / 消费 / 删除失败 / 重启 / 重复 / 损坏 ----------------

    @Test
    fun event_remove_failure_stops_drain_and_keeps_event_for_retry() {
        val port = TestPort().apply { wearBoth() }
        val store = FakeEventStore().apply { removeFailures = 1 }
        val exec = ManualExecutor()
        val logs = mutableListOf<String>()
        val q = UniformSerialQueue(port, store, exec) { logs += it }

        assertTrue(q.finishDay(true, "plan:1:1"))
        exec.runNext() // 执行 drain 任务

        // 处理了一次还原，但 remove 失败：必须退出循环（队列里不再有任务），事件保留
        assertFalse(port.applied)
        assertEquals(1, store.events.size)
        assertEquals(0, exec.pendingCount())
        assertTrue(logs.any { it.contains("移除制服事件失败") })

        // 下一次重放（remove 恢复正常）：事件被移除，重复处理幂等、不会重穿
        q.replayPendingEvents()
        exec.runAll()
        assertTrue(store.events.isEmpty())
        assertFalse(port.applied)
        assertFalse(port.pending)
        assertEquals(0, port.count("applyForce"))
        assertEquals(0, port.count("apply"))
        assertEquals(1, port.count("restore")) // 第二次处理时 applied=false,pending=false → restore 直接返回
    }

    @Test
    fun corrupt_event_is_logged_and_removed_without_touching_state() {
        val port = TestPort().apply { wearBoth() }
        val store = FakeEventStore().apply { events.add("not-an-event") }
        val exec = ManualExecutor()
        val logs = mutableListOf<String>()
        val q = UniformSerialQueue(port, store, exec) { logs += it }

        q.replayPendingEvents()
        exec.runAll()
        assertTrue(store.events.isEmpty())
        assertTrue(logs.any { it.contains("忽略损坏的制服事件") })
        assertTrue(port.applied)
        assertEquals(W.UNIFORM, port.deskWall)
        assertEquals(W.UNIFORM, port.lockWall)
        assertEquals(0, port.count("restore"))
    }

    @Test
    fun append_failure_is_reported_and_no_pending_event_is_created() {
        val port = TestPort().apply { wearBoth() }
        val store = FakeEventStore().apply { appendOk = false }
        val exec = ManualExecutor()
        val logs = mutableListOf<String>()
        val q = UniformSerialQueue(port, store, exec) { logs += it }

        assertFalse(q.finishDay(true, "plan:1:1"))
        assertTrue(store.events.isEmpty())
        assertTrue(logs.any { it.contains("制服事件落盘失败") })
        exec.runAll() // drain 任务照常执行，但无事件可处理
        assertTrue(port.applied)
    }

    @Test
    fun replay_after_simulated_process_restart_restores_pending_finish_event() {
        // 进程 1：append 成功、worker 还没来得及执行 drain 就被杀（任务从未运行）
        val port = TestPort().apply { wearBoth() }
        val store = FakeEventStore()
        val exec1 = ManualExecutor()
        val q1 = UniformSerialQueue(port, store, exec1)
        assertTrue(q1.finishDay(true, "plan:1:1"))
        assertEquals(1, exec1.pendingCount())
        assertTrue(port.applied) // 尚未处理

        // 进程 2：新执行器/新队列实例，共享磁盘事件与持久状态；启动重放
        val exec2 = ManualExecutor()
        val q2 = UniformSerialQueue(port, store, exec2)
        q2.replayPendingEvents()
        exec2.runAll()

        assertTrue(store.events.isEmpty())
        assertFalse(port.applied)
        assertEquals(W.PRESET, port.deskWall)
        assertEquals(W.PRESET, port.lockWall)
        assertEquals("plan:1:1", port.releasedKey)
        assertEquals(1, port.count("restore"))
    }

    @Test
    fun duplicate_persisted_events_are_consumed_idempotently() {
        val port = TestPort().apply { wearBoth() }
        val store = FakeEventStore()
        val ev = UniformQueueEvents.finishEvent(true, "plan:1:1")
        store.events.add(ev); store.events.add(ev)
        val exec = ManualExecutor()
        val q = UniformSerialQueue(port, store, exec)

        q.replayPendingEvents()
        exec.runAll()
        assertTrue(store.events.isEmpty())
        assertFalse(port.applied)
        assertFalse(port.pending)
        assertEquals(W.PRESET, port.deskWall)
        assertEquals(W.PRESET, port.lockWall)
        assertEquals(1, port.count("restore"))
        assertEquals(0, port.count("apply"))
        assertEquals(0, port.count("applyForce"))
    }

    // ---------------- 播放器队列开始/停止命令（替代 PlayerEngine 直接写状态） ----------------

    @Test
    fun finish_then_queue_day_started_for_new_day_then_sync_ends_worn() {
        // 完成事件先排入 → 随后 PlayerEngine 开始下一天（onQueueDayStarted, allTracksDone=false）→ 再对账。
        // 三个命令在同一个 worker 上按顺序执行：还原 → 清已释放 → 穿新一天的制服。
        val port = TestPort().apply { wearBoth(); currentKey = "plan:1:1" }
        val store = FakeEventStore()
        val exec = ManualExecutor()
        val q = UniformSerialQueue(port, store, exec)

        assertTrue(q.finishDay(true, "plan:1:1"))
        port.currentKey = "plan:1:2" // playQueue 已切换到新一天（仅内存队列值，不触碰制服状态）
        q.onQueueDayStarted("plan:1:2", allTracksDone = false)
        q.sync(reapplyAfterRestore = false)
        exec.runAll()

        assertTrue(store.events.isEmpty())
        assertTrue(port.applied)
        assertEquals(W.UNIFORM, port.deskWall)
        assertEquals(W.UNIFORM, port.lockWall)
        assertEquals("", port.releasedKey)
        assertTrue(port.calls.indexOf("restore") in 0 until port.calls.indexOf("apply"))
    }

    @Test
    fun queue_day_started_replaying_completed_day_while_not_worn_does_not_rewear() {
        val port = TestPort().apply { applied = false; currentKey = "plan:1:1" }
        val store = FakeEventStore()
        val exec = ManualExecutor()
        val q = UniformSerialQueue(port, store, exec)

        q.onQueueDayStarted("plan:1:1", allTracksDone = true) // worker 自己读 isApplied=false → markDayReleased
        q.sync(reapplyAfterRestore = true)
        exec.runAll()

        assertFalse(port.applied)
        assertEquals(W.PRESET, port.deskWall)
        assertEquals("plan:1:1", port.releasedKey)
        assertEquals(0, port.count("apply"))
        assertEquals(0, port.count("applyForce"))
    }

    @Test
    fun queue_day_started_replaying_completed_day_while_worn_stays_worn() {
        val port = TestPort().apply { wearBoth(); currentKey = "plan:1:1"; releasedKey = "plan:1:1" }
        val store = FakeEventStore()
        val exec = ManualExecutor()
        val q = UniformSerialQueue(port, store, exec)

        q.onQueueDayStarted("plan:1:1", allTracksDone = true) // 正穿着 → clearDayReleased，保持穿着
        q.sync(reapplyAfterRestore = true)
        exec.runAll()

        assertTrue(port.applied)
        assertEquals(W.UNIFORM, port.deskWall)
        assertEquals(W.UNIFORM, port.lockWall)
        assertEquals("", port.releasedKey)
        assertEquals(0, port.count("restore"))
        assertEquals(0, port.count("applyForce"))
    }

    @Test
    fun queue_stopped_clears_released_so_next_sync_wears_uniform() {
        val port = TestPort().apply { applied = false; releasedKey = "plan:1:1"; currentKey = "plan:1:1" }
        val store = FakeEventStore()
        val exec = ManualExecutor()
        val q = UniformSerialQueue(port, store, exec)

        q.onQueueStopped()              // 支配档停止：worker 清已释放记录
        q.sync(reapplyAfterRestore = false)
        exec.runAll()

        assertTrue(port.applied)
        assertEquals(W.UNIFORM, port.deskWall)
        assertEquals(W.UNIFORM, port.lockWall)
        assertEquals("", port.releasedKey)
    }

    @Test
    fun toggle_failure_on_worker_keeps_pending_and_markers() {
        val port = TestPort().apply {
            wearBoth(); restoreLockFails = true // 先制造部分失败状态
        }
        val store = FakeEventStore()
        val exec = ManualExecutor()
        val q = UniformSerialQueue(port, store, exec)

        assertTrue(q.finishDay(true, "plan:1:1")); exec.runAll()
        assertTrue(port.applied && port.pending) // 桌面已常驻、锁屏仍制服

        port.forceWearFails = true
        val f1 = q.submitUserToggle(true); exec.runAll()
        assertTrue(f1.get().isNotEmpty())
        assertTrue(port.pending)
        assertEquals("plan:1:1", port.releasedKey)
        assertEquals(W.PRESET, port.deskWall)
        assertEquals(W.UNIFORM, port.lockWall)

        port.forceWearFails = false
        val f2 = q.submitUserToggle(true); exec.runAll()
        assertEquals("", f2.get())
        assertEquals(W.UNIFORM, port.deskWall)
        assertEquals(W.UNIFORM, port.lockWall)
        assertFalse(port.pending)
        assertEquals("", port.releasedKey)
    }
}
