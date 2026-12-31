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
        var markDayFinishedFails = false
        var markPendingFails = false
        var markDayReleasedFails = false
        var clearPendingFails = false
        var clearReleasedFails = false
        var barrierSeq = 0L
        /** 已持久化（磁盘）的预写意图记录，和进程内可见值区分开，用来断言 commit 失败时旧记录没有被当成已清除。 */
        var persistedIntent = ""
        var pendingIntent = ""
            set(value) {
                field = value
                persistedIntent = value
            }
        var beginIntentFails = false
        var completeIntentFails = false
        var abortIntentFails = false
        var crashOnCompleteIntent = false
        var pendingIntentReadFails = false
        var barrierReadFails = false
        @Volatile var restoreEntered: CountDownLatch? = null
        @Volatile var restoreRelease: CountDownLatch? = null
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
        override fun currentDayKey(): String = currentKey
        override fun intentBarrierSeq(): Long {
            if (barrierReadFails) throw RuntimeException("simulated intentBarrierSeq read failure")
            return barrierSeq
        }
        override fun pendingIntentRecord(): String {
            if (pendingIntentReadFails) throw RuntimeException("simulated pendingIntent read failure")
            return pendingIntent
        }
        override fun beginIntent(record: String): Boolean {
            if (beginIntentFails) return false
            pendingIntent = record
            return true
        }
        override fun completeIntent(seq: Long): Boolean {
            // 模拟：实际操作已成功、预写记录已落盘，但在“清记录 + 推进水位”这一提交前进程被杀。
            if (crashOnCompleteIntent) throw RuntimeException("simulated crash before barrier commit")
            if (completeIntentFails) return false
            if (seq > barrierSeq) barrierSeq = seq
            pendingIntent = ""
            return true
        }
        override fun abortIntent(): Boolean {
            if (abortIntentFails) return false // 可见值与持久值都保留旧 WAL（生产端会回滚内存镜像）
            pendingIntent = ""
            return true
        }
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
            restoreEntered?.countDown()
            restoreRelease?.await(3, TimeUnit.SECONDS)
            if (restoreLockFails) {
                deskWall = W.PRESET; applied = true; pending = true; stale = false
                return false
            }
            deskWall = W.PRESET; lockWall = W.PRESET; applied = false; pending = false; stale = false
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
        var maxSeqReadFails = false
        override fun append(event: String): Boolean = synchronized(this) {
            if (!appendOk) return false
            events.add(event); true
        }
        override fun peek(): String? = synchronized(this) { events.firstOrNull() }
        override fun remove(expected: String): Boolean = synchronized(this) {
            if (removeFailures > 0) { removeFailures--; return false }
            if (events.firstOrNull() == expected) { events.removeAt(0); true } else false
        }
        override fun maxSeq(): Long = synchronized(this) {
            if (maxSeqReadFails) throw RuntimeException("simulated maxSeq read failure")
            events.maxOfOrNull { UniformQueueEvents.seqOf(it) } ?: 0L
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
        exec.runAll() // 两槽都失败：worker 降级直接处理收尾，不再经过事件队列
        assertFalse(port.applied)
        assertEquals("plan:1:1", port.releasedKey)
        assertEquals(1, port.count("restore"))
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

    // ---------------- drain 消费边界：不越过后续提交的任务 ----------------

    @Test
    fun drain_started_before_toggle_does_not_consume_event_submitted_after_toggle() {
        // 复审场景：A → drainA 开始 → 用户 toggle 入队 → 事件 B 入队 → drainA 结束 → toggle → drainB。
        // 最终执行顺序必须与提交顺序一致：restore(A) → applyForce(toggle) → restore(B)。
        val port = TestPort().apply { wearBoth() }
        val store = FakeEventStore()
        val exec = ManualExecutor()
        val q = UniformSerialQueue(port, store, exec)

        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        port.restoreEntered = entered
        port.restoreRelease = release

        assertTrue(q.finishDay(true, "plan:1:1")) // 事件 A + drainA
        val worker = thread { exec.runNext() }    // drainA 开始执行，卡在 A 的壁纸还原里
        assertTrue(entered.await(2, TimeUnit.SECONDS))

        val toggle = q.submitUserToggle(true)     // 排在 drainA 之后
        port.currentKey = "plan:1:2"              // playQueue 已切到新的一天
        assertTrue(q.finishDay(true, "plan:1:2")) // 事件 B + drainB，排在 toggle 之后
        assertEquals(2, exec.pendingCount())      // 正在跑 drainA，队列里是 [toggle, drainB]

        release.countDown()
        worker.join(3000)
        exec.runAll()

        assertEquals("", toggle.get())
        // 最终必须是 B（在 toggle 之后）的还原生效，而不是 toggle 的穿戴。
        assertFalse(port.applied)
        assertEquals(W.PRESET, port.deskWall)
        assertEquals(W.PRESET, port.lockWall)
        assertEquals("plan:1:2", port.releasedKey)
        assertTrue(store.events.isEmpty())

        val restores = port.calls.mapIndexedNotNull { i, c -> if (c == "restore") i else null }
        val applyIdx = port.calls.indexOf("applyForce")
        assertEquals(2, restores.size)
        assertTrue(restores[0] < applyIdx)
        assertTrue(applyIdx < restores[1])
    }

    // ---------------- 状态标记 commit 失败 ----------------

    @Test
    fun finish_event_marker_commit_failure_keeps_event_and_restore_is_not_started() {
        val port = TestPort().apply { wearBoth(); markDayFinishedFails = true }
        val store = FakeEventStore()
        val exec = ManualExecutor()
        val logs = mutableListOf<String>()
        val q = UniformSerialQueue(port, store, exec) { logs += it }

        assertTrue(q.finishDay(true, "plan:1:1"))
        exec.runAll()

        // 必要标记没写成功：事件必须保留、不能删、不能开始还原
        assertEquals(1, store.events.size)
        assertTrue(port.applied)
        assertEquals(W.UNIFORM, port.deskWall)
        assertEquals(W.UNIFORM, port.lockWall)
        assertEquals("", port.releasedKey)
        assertFalse(port.pending)
        assertEquals(0, port.count("restore"))
        assertTrue(logs.any { it.contains("处理制服事件失败，保留待下次重试") })

        // 落盘恢复后重放：事件才被处理并删除
        port.markDayFinishedFails = false
        q.replayPendingEvents()
        exec.runAll()
        assertTrue(store.events.isEmpty())
        assertFalse(port.applied)
        assertEquals("plan:1:1", port.releasedKey)
        assertEquals(1, port.count("restore"))
    }

    @Test
    fun close_mode_event_pending_marker_commit_failure_keeps_event_and_retries() {
        val port = TestPort().apply { wearBoth(); markPendingFails = true }
        val store = FakeEventStore()
        val exec = ManualExecutor()
        val q = UniformSerialQueue(port, store, exec)

        assertTrue(q.finishDay(false, "")) // F|0| 关闭模式
        exec.runAll()

        assertEquals(1, store.events.size)
        assertTrue(port.applied)
        assertFalse(port.pending)
        assertEquals(0, port.count("restore"))

        port.markPendingFails = false
        q.replayPendingEvents()
        exec.runAll()
        assertTrue(store.events.isEmpty())
        assertFalse(port.applied)
        assertFalse(port.pending)
        assertEquals(1, port.count("restore"))
    }

    @Test
    fun user_toggle_reports_error_when_old_markers_cannot_be_cleared() {
        val port = TestPort().apply {
            wearBoth(); pending = true; releasedKey = "plan:1:1"; clearPendingFails = true
        }
        val store = FakeEventStore()
        val exec = ManualExecutor()
        val q = UniformSerialQueue(port, store, exec)

        val f1 = q.submitUserToggle(true); exec.runAll()
        assertTrue(f1.get().isNotEmpty()) // 旧待办没清掉：不能报告完整成功
        assertTrue(port.applied)
        assertTrue(port.pending)          // 没清掉的待还原保留
        assertEquals(W.UNIFORM, port.deskWall)
        assertEquals(W.UNIFORM, port.lockWall)

        port.clearPendingFails = false
        val f2 = q.submitUserToggle(true); exec.runAll()
        assertEquals("", f2.get())
        assertFalse(port.pending)
        assertEquals("", port.releasedKey)
    }

    @Test
    fun relisten_released_marker_commit_failure_keeps_following_sync_from_rewearing() {
        val port = TestPort().apply { applied = false; currentKey = "plan:1:1"; markDayReleasedFails = true }
        val store = FakeEventStore()
        val exec = ManualExecutor()
        val logs = mutableListOf<String>()
        val q = UniformSerialQueue(port, store, exec) { logs += it }

        q.onQueueDayStarted("plan:1:1", allTracksDone = true) // markDayReleased 落盘失败
        q.sync(reapplyAfterRestore = true)                    // 紧随其后的对账
        exec.runAll()

        // 释放标记没写成功，但进程内兜底仍把它当作已释放：不能重穿制服
        assertFalse(port.applied)
        assertEquals(0, port.count("apply"))
        assertEquals(0, port.count("applyForce"))
        assertEquals(W.PRESET, port.deskWall)
        assertTrue(logs.any { it.contains("更新已释放标记失败") })
    }

    @Test
    fun relisten_fallback_is_replaced_by_new_persisted_release_marker() {
        val port = TestPort().apply { applied = false; currentKey = "plan:1:1"; markDayReleasedFails = true }
        val store = FakeEventStore()
        val exec = ManualExecutor()
        val q = UniformSerialQueue(port, store, exec)

        q.onQueueDayStarted("plan:1:1", allTracksDone = true) // 失败 → 进程内兜底记住 plan:1:1
        exec.runAll()
        port.markDayReleasedFails = false
        port.currentKey = "plan:1:2"
        q.onQueueDayStarted("plan:1:2", allTracksDone = true) // 成功落盘 plan:1:2 → 清掉旧兜底
        q.sync(reapplyAfterRestore = true)
        exec.runAll()

        assertFalse(port.applied)
        assertEquals("plan:1:2", port.releasedKey)
        assertEquals(0, port.count("apply"))
        assertEquals(0, port.count("applyForce"))
    }

    // ---------------- 失败事件重试不得越过后续用户操作（意图水位） ----------------

    @Test
    fun marker_failure_then_user_toggle_then_new_event_does_not_apply_old_event_after_toggle() {
        val port = TestPort().apply { wearBoth(); markDayFinishedFails = true }
        val store = FakeEventStore()
        val exec = ManualExecutor()
        val q = UniformSerialQueue(port, store, exec)

        assertTrue(q.finishDay(true, "plan:1:1")) // 事件 A
        exec.runAll()                              // drainA：标记失败 → A 保留，未还原
        assertEquals(1, store.events.size)
        assertTrue(port.applied)
        assertEquals(0, port.count("restore"))

        port.markDayFinishedFails = false
        val toggle = q.submitUserToggle(true)      // 用户重新开启制服：排在 drainA 之后
        exec.runAll()
        assertEquals("", toggle.get())
        assertTrue(port.applied)
        assertEquals(W.UNIFORM, port.deskWall)
        assertEquals(W.UNIFORM, port.lockWall)
        assertTrue(store.events.isEmpty()) // 被取代的旧事件 A 在 toggle 成功时已从队列清理

        port.currentKey = "plan:1:2"
        assertTrue(q.finishDay(true, "plan:1:2")) // 事件 B：排在 toggle 之后
        exec.runAll()

        // 旧事件 A 不能在 toggle 之后再次生效：唯一的一次还原属于 B，最终为 B 的释放状态。
        assertFalse(port.applied)
        assertEquals(W.PRESET, port.deskWall)
        assertEquals(W.PRESET, port.lockWall)
        assertEquals("plan:1:2", port.releasedKey)
        assertEquals(1, port.count("restore"))
        assertTrue(store.events.isEmpty())
        assertTrue(port.calls.indexOf("applyForce") < port.calls.indexOf("restore"))
    }

    @Test
    fun processed_event_remove_failure_then_user_toggle_is_not_reapplied_by_replay() {
        val port = TestPort().apply { wearBoth() }
        val store = FakeEventStore().apply { removeFailures = 1 }
        val exec = ManualExecutor()
        val q = UniformSerialQueue(port, store, exec)

        assertTrue(q.finishDay(true, "plan:1:1"))
        exec.runAll() // 业务已完成（restore），但 remove 失败 → 事件保留
        assertFalse(port.applied)
        assertEquals(1, store.events.size)
        assertEquals(1, port.count("restore"))

        val toggle = q.submitUserToggle(true)
        exec.runAll() // 用户重新穿上：更新水位
        assertEquals("", toggle.get())
        assertTrue(port.applied)

        q.replayPendingEvents()
        exec.runAll() // 旧事件只被移出，不再还原
        assertTrue(store.events.isEmpty())
        assertTrue(port.applied)
        assertEquals(W.UNIFORM, port.deskWall)
        assertEquals(W.UNIFORM, port.lockWall)
        assertEquals(1, port.count("restore"))
    }

    @Test
    fun app_foreground_replays_pending_event_after_marker_failure_recovers() {
        val port = TestPort().apply { wearBoth(); markDayFinishedFails = true }
        val store = FakeEventStore()
        val exec = ManualExecutor()
        val q = UniformSerialQueue(port, store, exec)

        assertTrue(q.finishDay(true, "plan:1:1"))
        exec.runAll() // 标记失败，事件保留
        assertEquals(1, store.events.size)
        assertTrue(port.applied)

        port.markDayFinishedFails = false
        q.onAppForeground() // 应用内回到前台：先重放未消费事件，再对账
        exec.runAll()
        assertTrue(store.events.isEmpty())
        assertFalse(port.applied)
        assertEquals("plan:1:1", port.releasedKey)
        assertEquals(1, port.count("restore"))
    }

    @Test
    fun superseded_old_event_is_skipped_after_restart_with_persisted_barrier() {
        val port = TestPort().apply { wearBoth(); markDayFinishedFails = true }
        val store = FakeEventStore()
        val exec1 = ManualExecutor()
        val q1 = UniformSerialQueue(port, store, exec1)

        assertTrue(q1.finishDay(true, "plan:1:1"))
        exec1.runAll() // A 标记失败保留
        assertEquals(1, store.events.size)
        port.markDayFinishedFails = false
        val toggle = q1.submitUserToggle(true) // 成功重穿 → 水位写入假端口的持久状态
        exec1.runAll()
        assertEquals("", toggle.get())
        assertTrue(port.applied)

        // 进程重启：新队列实例共享同一 port（含水位）与 store，启动重放旧事件
        val exec2 = ManualExecutor()
        val q2 = UniformSerialQueue(port, store, exec2)
        q2.replayPendingEvents()
        exec2.runAll()

        assertTrue(store.events.isEmpty())
        assertTrue(port.applied)
        assertEquals(W.UNIFORM, port.deskWall)
        assertEquals(W.UNIFORM, port.lockWall)
        assertEquals(0, port.count("restore"))
    }

    // ---------------- 重听已完成日、正穿着时清除释放标记失败 ----------------

    @Test
    fun relisten_completed_day_while_worn_clear_marker_failure_does_not_restore_on_sync() {
        val port = TestPort().apply {
            wearBoth(); currentKey = "plan:1:1"; releasedKey = "plan:1:1"; clearReleasedFails = true
        }
        val store = FakeEventStore()
        val exec = ManualExecutor()
        val q = UniformSerialQueue(port, store, exec)

        q.onQueueDayStarted("plan:1:1", allTracksDone = true) // 正穿着 → 清旧释放键失败
        q.sync(reapplyAfterRestore = true)                    // 紧随其后的对账
        exec.runAll()

        // 清理没落盘，但进程内兜底覆盖旧释放键：不能把正穿着的制服还原
        assertTrue(port.applied)
        assertEquals(W.UNIFORM, port.deskWall)
        assertEquals(W.UNIFORM, port.lockWall)
        assertEquals(0, port.count("restore"))

        port.clearReleasedFails = false
        q.onQueueDayStarted("plan:1:1", allTracksDone = true) // 重试清除成功
        q.sync(reapplyAfterRestore = true)
        exec.runAll()
        assertTrue(port.applied)
        assertEquals("", port.releasedKey)
        assertEquals(0, port.count("restore"))
    }

    // ---------------- 普通完成事件的持久兜底槽 / 双槽失败降级 ----------------

    @Test
    fun finish_day_event_uses_fallback_slot_when_primary_append_fails() {
        val port = TestPort().apply { wearBoth() }
        val primary = FakeEventStore().apply { appendOk = false }
        val fallback = FakeEventStore()
        val store = UniformDualEventStore(primary, fallback)
        val exec = ManualExecutor()
        val q = UniformSerialQueue(port, store, exec)

        assertTrue(q.finishDay(true, "plan:1:1")) // 主槽失败 → 兜底槽成功，仍算持久化成功
        assertTrue(primary.events.isEmpty())
        assertEquals(1, fallback.events.size)

        exec.runAll()
        assertTrue(fallback.events.isEmpty())
        assertFalse(port.applied)
        assertEquals("plan:1:1", port.releasedKey)
        assertEquals(1, port.count("restore"))
    }

    @Test
    fun append_total_failure_falls_back_to_direct_worker_processing_and_reports_false() {
        val port = TestPort().apply { wearBoth() }
        val primary = FakeEventStore().apply { appendOk = false }
        val fallback = FakeEventStore().apply { appendOk = false }
        val store = UniformDualEventStore(primary, fallback)
        val exec = ManualExecutor()
        val logs = mutableListOf<String>()
        val q = UniformSerialQueue(port, store, exec) { logs += it }

        assertFalse(q.finishDay(true, "plan:1:1")) // 两槽都失败：如实报告落盘失败
        exec.runAll()                              // worker 降级直接处理收尾
        assertFalse(port.applied)
        assertEquals("plan:1:1", port.releasedKey)
        assertEquals(1, port.count("restore"))
        assertTrue(primary.events.isEmpty() && fallback.events.isEmpty())
        assertTrue(logs.any { it.contains("降级为 worker 直接处理") })
    }

    @Test
    fun dual_event_store_merges_slots_by_sequence_and_removes_duplicate_heads() {
        val primary = FakeEventStore()
        val fallback = FakeEventStore()
        val store = UniformDualEventStore(primary, fallback)
        val a = UniformQueueEvents.withSeq(1L, UniformQueueEvents.finishEvent(true, "plan:1:1"))
        val b = UniformQueueEvents.withSeq(2L, UniformQueueEvents.finishEvent(true, "plan:1:2"))
        primary.events.add(a)
        fallback.events.add(b)
        assertEquals(2L, store.maxSeq())
        assertEquals(a, store.peek()) // 序号更小的 A 先出，即使它在主槽

        // 模拟主槽 commit 失败后内存残留、兜底槽又落了一份：B 两个槽各有一份
        primary.events.add(b)
        assertTrue(store.remove(a))
        assertEquals(b, store.peek())
        assertTrue(store.remove(b)) // 两槽队首相同的同一事件一起移除
        assertTrue(primary.events.isEmpty())
        assertTrue(fallback.events.isEmpty())
    }

    // ---------------- 意图水位崩溃一致性：预写记录 + 重启先恢复 ----------------

    @Test
    fun toggle_success_then_crash_before_barrier_commit_is_recovered_on_restart_and_keeps_worn_uniform() {
        val port = TestPort().apply { wearBoth(); markDayFinishedFails = true }
        val store = FakeEventStore()
        val exec1 = ManualExecutor()
        val q1 = UniformSerialQueue(port, store, exec1)

        assertTrue(q1.finishDay(true, "plan:1:1")) // 旧事件 A
        exec1.runAll()                              // 标记失败 → A 保留，未还原
        assertEquals(1, store.events.size)
        assertTrue(port.applied)
        assertEquals(0, port.count("restore"))

        port.markDayFinishedFails = false
        port.crashOnCompleteIntent = true // 实际穿戴成功后、水位提交前“进程被杀”
        val crashed = q1.submitUserToggle(true)
        exec1.runAll()
        // 注意：applyForce 与清旧待办已真实成功（系统壁纸已重新写穿），但完成提交被模拟为中断。
        assertFalse(runCatching { crashed.get() }.isSuccess)
        assertTrue(port.pendingIntent.contains("I|T|"))
        assertEquals(0L, port.barrierSeq)     // 磁盘水位仍是旧值
        assertEquals(1, store.events.size)    // 旧事件 A 仍在磁盘上
        assertTrue(port.applied)

        // 进程重启：新队列实例共享同一 port（磁盘状态）与 store
        port.crashOnCompleteIntent = false
        val exec2 = ManualExecutor()
        val q2 = UniformSerialQueue(port, store, exec2)
        q2.replayPendingEvents()
        exec2.runAll()

        // 启动先恢复未完成意图：幂等重做穿戴，同一次提交清预写记录并推进水位；随后 A 被判定过期并移除，不还原。
        assertEquals("", port.pendingIntent)
        assertEquals(2L, port.barrierSeq)
        assertTrue(port.applied)
        assertEquals(W.UNIFORM, port.deskWall)
        assertEquals(W.UNIFORM, port.lockWall)
        assertEquals("", port.releasedKey)
        assertFalse(port.pending)
        assertEquals(0, port.count("restore"))
        assertTrue(store.events.isEmpty())
    }

    @Test
    fun toggle_is_not_executed_when_intent_journal_commit_fails() {
        val port = TestPort().apply { applied = false; beginIntentFails = true }
        val store = FakeEventStore()
        val exec = ManualExecutor()
        val q = UniformSerialQueue(port, store, exec)

        val f = q.submitUserToggle(true)
        exec.runAll()
        assertTrue(f.get().isNotEmpty()) // 预写失败：本次操作不执行、不产生副作用
        assertFalse(port.applied)
        assertEquals(0, port.count("applyForce"))
        assertEquals("", port.pendingIntent)
        assertEquals(0L, port.barrierSeq)
    }

    @Test
    fun complete_intent_commit_failure_keeps_journal_and_next_foreground_recovers() {
        val port = TestPort().apply { wearBoth(); markDayFinishedFails = true }
        val store = FakeEventStore()
        val exec = ManualExecutor()
        val q = UniformSerialQueue(port, store, exec)

        assertTrue(q.finishDay(true, "plan:1:1"))
        exec.runAll() // A 标记失败保留
        assertEquals(1, store.events.size)
        port.markDayFinishedFails = false

        port.completeIntentFails = true // 操作成功，但“清记录 + 推进水位”提交返回 false
        val f = q.submitUserToggle(true)
        exec.runAll()
        assertEquals("", f.get())
        assertTrue(port.applied)
        assertTrue(port.pendingIntent.contains("I|T|"))
        assertEquals(0L, port.barrierSeq)

        // 下一次前台恢复：先幂等重做该意图并成功提交水位，再对账；不重穿也不被旧事件还原。
        port.completeIntentFails = false
        q.onAppForeground()
        exec.runAll()
        assertEquals("", port.pendingIntent)
        assertEquals(2L, port.barrierSeq)
        assertTrue(port.applied)
        assertEquals(W.UNIFORM, port.deskWall)
        assertEquals(W.UNIFORM, port.lockWall)
        assertEquals(0, port.count("restore"))
        assertTrue(store.events.isEmpty())
    }

    // ---------------- 未完成 WAL 的序号隔离与恢复屏障 ----------------

    @Test
    fun new_event_submitted_while_recovery_task_not_yet_run_gets_seq_above_pending_intent_and_runs() {
        // 复审场景：pendingIntent=I|T|2，历史事件 A=1；恢复任务已入队但尚未执行，期间提交新完成事件 B。
        val port = TestPort().apply {
            wearBoth(); currentKey = "plan:1:2"
            pendingIntent = "I|T|2" // 崩溃留下的未完成“用户打开制服”意图
            barrierSeq = 0L
            releasedKey = ""
        }
        val store = FakeEventStore()
        store.events.add(UniformQueueEvents.withSeq(1L, UniformQueueEvents.finishEvent(true, "plan:1:1"))) // A
        val exec = ManualExecutor()
        val q = UniformSerialQueue(port, store, exec)

        q.replayPendingEvents() // 恢复任务已入队，但还没跑
        assertTrue(q.finishDay(true, "plan:1:2")) // B 在恢复任务执行前提交
        val bRaw = store.events.last()
        assertEquals(3L, UniformQueueEvents.seqOf(bRaw)) // B 必须避开尚未恢复的意图序号 2
        assertEquals(2, exec.pendingCount()) // [恢复+重放任务, B 的 drain]

        exec.runAll()

        // T 先恢复 → 水位 2、A(1) 被清理；B(3) 不被水位误杀，正常执行并还原。
        assertEquals("", port.pendingIntent)
        assertEquals(2L, port.barrierSeq)
        assertFalse(port.applied)
        assertEquals("plan:1:2", port.releasedKey)
        assertEquals(1, port.count("restore")) // 只有 B 的还原；A 被恢复意图取代
        assertTrue(store.events.isEmpty())
        assertTrue(port.calls.indexOf("applyForce") < port.calls.indexOf("restore"))
    }

    @Test
    fun startup_intent_submitted_before_replay_recovers_old_wal_first_and_does_not_overwrite_it() {
        // 模拟 LockTerm.load 启动修复档位：在 replayPendingEvents 之前先提交 onModeChanged（新具名意图）。
        val port = TestPort().apply {
            wearBoth(); currentKey = "plan:1:1"; releasedKey = "plan:1:1"
            pendingIntent = "I|T|2" // 崩溃留下的“用户打开制服”意图（序号 2）
            barrierSeq = 0L
        }
        val store = FakeEventStore()
        store.events.add(UniformQueueEvents.withSeq(1L, UniformQueueEvents.finishEvent(true, "plan:1:1"))) // A
        val exec = ManualExecutor()
        val q = UniformSerialQueue(port, store, exec)

        q.onModeChanged()       // 先于 replay 提交的新意图：必须等旧 WAL 恢复后才能执行并取得更大序号
        q.replayPendingEvents() // 启动重放任务排在其后
        exec.runAll()

        // 旧意图 T 先被恢复（重穿并清掉释放键），新意图拿到序号 3 并完成 → 水位 3；A(1) 被清理，没有重号覆盖。
        assertEquals("", port.pendingIntent)
        assertEquals(3L, port.barrierSeq)
        assertTrue(port.applied)
        assertEquals(W.UNIFORM, port.deskWall)
        assertEquals(W.UNIFORM, port.lockWall)
        assertEquals("", port.releasedKey)
        assertEquals(0, port.count("restore")) // A 被取代，未还原
        assertTrue(store.events.isEmpty())
    }

    @Test
    fun new_intent_is_refused_when_old_journal_cannot_be_recovered_and_is_not_overwritten() {
        val port = TestPort().apply {
            wearBoth(); currentKey = "plan:1:1"
            pendingIntent = "I|T|2"
            completeIntentFails = true // 恢复旧意图时无法完成提交 → 预写记录清不掉
        }
        val store = FakeEventStore()
        val exec = ManualExecutor()
        val logs = mutableListOf<String>()
        val q = UniformSerialQueue(port, store, exec) { logs += it }

        q.onModeChanged() // 旧 WAL 无法清除时尝试提交新意图
        exec.runAll()

        // 旧记录仍在（没有被新意图覆盖），新意图被拒绝执行并记录日志
        assertEquals("I|T|2", port.pendingIntent)
        assertEquals("I|T|2", port.persistedIntent)
        assertEquals(0L, port.barrierSeq)
        // 恢复屏障在任务开头就因“完成提交未确认”阻塞：新意图既没有覆盖旧 WAL，也没有执行
        assertTrue(logs.any { it.contains("阻塞后续任务") })
        assertTrue(logs.any { it.contains("意图完成提交失败") })
    }

    @Test
    fun abort_intent_commit_failure_blocks_following_event_drain() {
        // 1) 未完成 WAL：I|T|2；A=1、B=3 在磁盘事件队列。
        val port = TestPort().apply {
            wearBoth()
            currentKey = "plan:1:2"
            pendingIntent = "I|T|2"
            barrierSeq = 0L
            abortIntentFails = true // 清除旧 WAL 的 commit 模拟失败
            hold = false            // 让 T（用户打开制服）的恢复操作失败 → 走 abort 分支
        }
        val store = FakeEventStore()
        store.events.add(UniformQueueEvents.withSeq(1L, UniformQueueEvents.finishEvent(true, "plan:1:1")))
        store.events.add(UniformQueueEvents.withSeq(3L, UniformQueueEvents.finishEvent(true, "plan:1:2")))
        val exec = ManualExecutor()
        val logs = mutableListOf<String>()
        val q = UniformSerialQueue(port, store, exec) { logs += it }

        // 2) 前台恢复：T 重做失败，abort 的 commit 返回 false → 恢复屏障必须 BLOCKED
        q.onAppForeground()
        exec.runAll()

        // 3) A、B 都没有被消费，旧 WAL 没被覆盖，水位没推进
        assertEquals(2, store.events.size)
        assertEquals("I|T|2", port.pendingIntent)
        assertEquals("I|T|2", port.persistedIntent)
        assertEquals(0L, port.barrierSeq)
        assertTrue(port.applied) // 没有被事件还原
        assertEquals(0, port.count("restore"))
        assertTrue(logs.any { it.contains("阻塞后续任务") })

        // 4) 新事件提交触发的 drain 同样被屏障挡住；序号仍严格大于旧 WAL
        assertTrue(q.finishDay(true, "plan:1:3"))
        assertEquals(4L, UniformQueueEvents.seqOf(store.events.last()))
        exec.runAll()
        assertEquals(3, store.events.size) // 仍未被消费
        assertEquals(0, port.count("restore"))
        val blockedFuture = q.onDailyRefresh()
        exec.runAll()
        assertTrue(blockedFuture.isCancelled) // 被阻塞的 FutureTask 必须取消，等待方不会永久挂起

        // 5) 存储恢复正常：abort 成功清除 WAL，T 被明确处置为失败取消；之后事件按序号正常消费
        port.abortIntentFails = false
        q.replayPendingEvents()
        exec.runAll()
        assertEquals("", port.pendingIntent)
        assertEquals("", port.persistedIntent)
        assertTrue(store.events.isEmpty()) // A、B、C 均被按序处理
        assertEquals(1, port.count("restore")) // A 触发一次还原；B、C 时已无穿着/待办
        assertFalse(port.applied)
    }

    // ---------------- 持久状态读取失败：状态未知 ≠ 不存在/为 0（fail-closed） ----------------

    @Test
    fun pending_intent_read_failure_blocks_worker_tasks() {
        val port = TestPort().apply { wearBoth(); currentKey = "plan:1:1"; pendingIntentReadFails = true }
        val store = FakeEventStore()
        val exec = ManualExecutor()
        val logs = mutableListOf<String>()
        val q = UniformSerialQueue(port, store, exec) { logs += it }

        // 普通任务（restoreNow）经恢复屏障：读取 WAL 抛错 → BLOCKED → 任务不执行、Future 被取消
        val blocked = q.restoreNow()
        exec.runAll()
        assertTrue(blocked.isCancelled)
        assertTrue(port.applied)
        assertEquals(0, port.count("restore"))
        assertTrue(logs.any { it.contains("读取意图预写记录失败") })
        assertTrue(logs.any { it.contains("阻塞后续任务") })

        // 读取恢复后：没有旧 WAL，任务正常执行
        port.pendingIntentReadFails = false
        val done = q.restoreNow()
        exec.runAll()
        assertTrue(done.get())
        assertFalse(port.applied)
        assertEquals(1, port.count("restore"))
    }

    @Test
    fun pending_intent_read_failure_refuses_sequence_allocation_and_retries_after_recovery() {
        val port = TestPort().apply {
            wearBoth(); currentKey = "plan:1:2"
            pendingIntent = "I|T|2" // 磁盘上确有未完成 WAL（序号 2）
            pendingIntentReadFails = true
        }
        val store = FakeEventStore()
        store.events.add(UniformQueueEvents.withSeq(1L, UniformQueueEvents.finishEvent(true, "plan:1:1"))) // A
        val exec = ManualExecutor()
        val logs = mutableListOf<String>()
        val q = UniformSerialQueue(port, store, exec) { logs += it }

        // 读取 WAL 失败 = 序号未知：拒绝提交新事件（不分配、不写盘），不能拿 0 顶替后撞上序号 2
        assertFalse(q.finishDay(true, "plan:1:2"))
        assertEquals(1, store.events.size)
        assertTrue(logs.any { it.contains("无法安全分配事件序号") })

        // 用户开关同样拒绝执行并返回错误文案
        val f = q.submitUserToggle(true)
        exec.runAll()
        assertTrue(f.get().isNotEmpty())
        assertEquals(0, port.count("applyForce"))

        // 普通对账任务经恢复屏障被阻塞（WAL 读取失败）
        q.sync(false)
        exec.runAll()
        assertEquals(1, store.events.size)
        assertEquals(0, port.count("restore"))

        // 读取恢复：新事件 B 拿到序号 3（> WAL 2）；恢复 T 后水位 2，A 被清理，B 正常执行
        port.pendingIntentReadFails = false
        assertTrue(q.finishDay(true, "plan:1:2"))
        assertEquals(3L, UniformQueueEvents.seqOf(store.events.last()))
        exec.runAll()
        assertEquals("", port.pendingIntent)
        assertEquals(2L, port.barrierSeq)
        assertFalse(port.applied)
        assertEquals("plan:1:2", port.releasedKey)
        assertEquals(1, port.count("restore"))
        assertTrue(store.events.isEmpty())
    }

    @Test
    fun barrier_read_failure_stops_event_drain_and_keeps_events() {
        val port = TestPort().apply { wearBoth(); currentKey = "plan:1:1"; barrierReadFails = true }
        val store = FakeEventStore()
        store.events.add(UniformQueueEvents.withSeq(1L, UniformQueueEvents.finishEvent(true, "plan:1:1")))
        val exec = ManualExecutor()
        val logs = mutableListOf<String>()
        val q = UniformSerialQueue(port, store, exec) { logs += it }

        q.replayPendingEvents()
        exec.runAll()
        // 水位读取失败 = 状态未知：旧事件不得执行、不得删除
        assertEquals(1, store.events.size)
        assertTrue(port.applied)
        assertEquals(0, port.count("restore"))
        assertTrue(logs.any { it.contains("读取意图水位失败") })

        port.barrierReadFails = false
        q.replayPendingEvents()
        exec.runAll()
        assertTrue(store.events.isEmpty())
        assertFalse(port.applied)
        assertEquals(1, port.count("restore"))
    }

    @Test
    fun event_store_max_seq_read_failure_refuses_sequence_allocation() {
        val port = TestPort().apply { wearBoth() }
        val store = FakeEventStore().apply { maxSeqReadFails = true }
        val exec = ManualExecutor()
        val logs = mutableListOf<String>()
        val q = UniformSerialQueue(port, store, exec) { logs += it }

        assertFalse(q.finishDay(true, "plan:1:1"))
        assertTrue(store.events.isEmpty())
        assertTrue(logs.any { it.contains("无法安全分配事件序号") })

        // 读取恢复后正常提交并处理
        store.maxSeqReadFails = false
        assertTrue(q.finishDay(true, "plan:1:1"))
        exec.runAll()
        assertTrue(store.events.isEmpty())
        assertFalse(port.applied)
        assertEquals("plan:1:1", port.releasedKey)
        assertEquals(1, port.count("restore"))
    }
}
