package com.local.bambi.immersive

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 队列意图代号语义：只有最后提交的任务可执行；过期任务不能覆盖新用户操作。 */
class UniformIntentGateTest {

    @Test fun only_latest_token_is_current() {
        val gate = UniformIntentGate()
        val first = gate.submit()
        assertTrue(gate.isLatest(first))
        val second = gate.submit()
        assertTrue(gate.isLatest(second))
        assertFalse(gate.isLatest(first))
    }

    @Test fun stale_restore_latest_is_dropped_when_newer_user_task_submitted() {
        // 复现 GPT 复审场景：旧还原任务入队（代号 A）→ 用户主动重开制服（代号 B > A）
        // → B 先执行并穿戴成功 → A 拿到锁时 isLatest(A)=false，必须丢弃、不得执行 restore。
        val gate = UniformIntentGate()
        val restoreToken = gate.submit()
        val userEnableToken = gate.submit()
        assertTrue(gate.isLatest(userEnableToken))
        assertFalse(gate.isLatest(restoreToken))
    }

    @Test fun restore_without_newer_intent_still_runs() {
        // 没有更新的意图（例如只是 finishDay 里同步落盘后自己排的还原），代号仍是最新，可执行。
        val gate = UniformIntentGate()
        val restoreToken = gate.submit()
        assertTrue(gate.isLatest(restoreToken))
    }
}
