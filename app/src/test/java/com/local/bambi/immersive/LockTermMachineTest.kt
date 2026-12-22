package com.local.bambi.immersive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 锁定期状态机纯转移测试（JVM）：开始、当天听完发码/期末、每日放行、期末解除、紧急停止、
 * 放行窗口/剩余时间/卡住判定。时间与随机码都由测试传入，不依赖设备。
 */
class LockTermMachineTest {

    private val hour = 60 * 60 * 1000L

    private fun countdown(
        target: Int = 3,
        counted: Int = 0,
        code: String = "654321",
        escaped: Int = 0,
    ) = LockTermState(
        active = true,
        targetDays = target,
        countedDays = counted,
        code = code,
        escaped = escaped,
    )

    @Test
    fun begin_clampsDaysAndResetsProgressButKeepsEscaped() {
        val s = LockTermMachine.begin(
            current = LockTermState(escaped = 2, countedDays = 5, targetDays = 9, codeReady = true),
            days = 99,
            byPlan = false,
            today = 100L,
            endCode = "111111",
        )
        assertTrue(s.active)
        assertEquals(60, s.targetDays)
        assertEquals(0, s.countedDays)
        assertEquals(2, s.escaped)
        assertEquals("111111", s.code)
        assertFalse(s.codeReady)
        assertEquals(100L, s.startedDay)
        assertEquals(-1L, s.lastCountedDay)
        assertEquals("", s.dailyCode)
        assertFalse(s.dailyCodeReady)
        assertEquals(-1L, s.dailyCodeDay)
        assertEquals(0L, s.freeUntil)

        assertEquals(1, LockTermMachine.begin(LockTermState(), 0, false, 1L, "222222").targetDays)
    }

    @Test
    fun completeDay_advancesOncePerDayAndIssuesDailyCode() {
        val s = countdown()
        val next = LockTermMachine.completeDay(
            s = s, today = 10L, now = 1_000L, requireCode = true,
            remainingDaysInRound = 0, newDailyCode = "222222",
        )
        assertEquals(1, next.countedDays)
        assertEquals(10L, next.lastCountedDay)
        assertEquals("222222", next.dailyCode)
        assertTrue(next.dailyCodeReady)
        assertEquals(10L, next.dailyCodeDay)
        assertEquals(1_000L, next.codeIssuedAt)
        assertFalse(next.codeReady)

        // 同一天再听一次不推进
        val again = LockTermMachine.completeDay(
            s = next, today = 10L, now = 2_000L, requireCode = true,
            remainingDaysInRound = 0, newDailyCode = "333333",
        )
        assertEquals(next, again)
    }

    @Test
    fun completeDay_lastDayByDays_showsEndCodeOnly() {
        val s = countdown(target = 1)
        val next = LockTermMachine.completeDay(
            s = s, today = 10L, now = 1_000L, requireCode = true,
            remainingDaysInRound = 0, newDailyCode = "222222",
        )
        assertEquals(1, next.countedDays)
        assertTrue(next.codeReady)
        assertEquals("654321", next.code)
        assertEquals("", next.dailyCode)
        assertFalse(next.dailyCodeReady)
        assertEquals(10L, next.dailyCodeDay)
        assertEquals(0L, next.freeUntil)
    }

    @Test
    fun completeDay_byPlan_endsOnlyWhenRoundIsFullyDone() {
        val byPlan = LockTermState(active = true, byPlan = true, targetDays = 3, code = "654321")
        val notLast = LockTermMachine.completeDay(
            s = byPlan, today = 10L, now = 1_000L, requireCode = true,
            remainingDaysInRound = 1, newDailyCode = "222222",
        )
        assertFalse(notLast.codeReady)
        assertTrue(notLast.dailyCodeReady)
        assertEquals(1, notLast.countedDays)

        val last = LockTermMachine.completeDay(
            s = byPlan, today = 10L, now = 1_000L, requireCode = true,
            remainingDaysInRound = 0, newDailyCode = "222222",
        )
        assertTrue(last.codeReady)
        assertFalse(last.dailyCodeReady)
    }

    @Test
    fun completeDay_withoutRequireCode_grantsFreeWindow24h() {
        val next = LockTermMachine.completeDay(
            s = countdown(), today = 10L, now = 1_000L, requireCode = false,
            remainingDaysInRound = 0, newDailyCode = "222222",
        )
        assertFalse(next.codeReady)
        assertFalse(next.dailyCodeReady)
        assertEquals("", next.dailyCode)
        assertEquals(10L, next.dailyCodeDay)
        assertEquals(1_000L + 24 * hour, next.freeUntil)
    }

    @Test
    fun completeDay_ignoredWhenInactiveOrEndCodeAlreadyReady() {
        val inactive = countdown().copy(active = false)
        assertEquals(
            inactive,
            LockTermMachine.completeDay(inactive, 10L, 1_000L, true, 0, "222222"),
        )
        val endReady = countdown().copy(codeReady = true)
        assertEquals(
            endReady,
            LockTermMachine.completeDay(endReady, 10L, 1_000L, true, 0, "222222"),
        )
    }

    @Test
    fun dailyRelease_okWithinWindow_setsFreeUntilAndClearsCode() {
        val issued = 1_000L
        val s = LockTermState(
            active = true, code = "654321", dailyCode = "123456",
            dailyCodeReady = true, codeIssuedAt = issued,
        )
        val (result, next) = LockTermMachine.tryDailyRelease(s, " 123456 ", issued + 24 * hour - 1)
        assertEquals(LockTerm.DailyReleaseResult.OK, result)
        assertEquals(issued + 24 * hour, next.freeUntil)
        assertFalse(next.dailyCodeReady)
        assertEquals("", next.dailyCode)
        assertTrue(next.active) // 放行不结束期
        assertEquals("654321", next.code)
    }

    @Test
    fun dailyRelease_resultMatrix() {
        val base = LockTermState(
            active = true, code = "654321", dailyCode = "123456",
            dailyCodeReady = true, codeIssuedAt = 1_000L,
        )
        assertEquals(
            LockTerm.DailyReleaseResult.WRONG,
            LockTermMachine.tryDailyRelease(base, "000000", 1_000L).first,
        )
        assertEquals(
            LockTerm.DailyReleaseResult.EXPIRED,
            LockTermMachine.tryDailyRelease(base, "123456", 1_000L + 24 * hour).first,
        )
        assertEquals(
            LockTerm.DailyReleaseResult.NOT_READY,
            LockTermMachine.tryDailyRelease(base.copy(dailyCodeReady = false), "123456", 1_000L).first,
        )
        assertEquals(
            LockTerm.DailyReleaseResult.INACTIVE,
            LockTermMachine.tryDailyRelease(base.copy(active = false), "123456", 1_000L).first,
        )
    }

    @Test
    fun dailyRelease_expiredLeavesCodeReadyForRetryOrRelisten() {
        val base = LockTermState(
            active = true, dailyCode = "123456", dailyCodeReady = true, codeIssuedAt = 1_000L,
        )
        val (result, next) = LockTermMachine.tryDailyRelease(base, "123456", 1_000L + 24 * hour)
        assertEquals(LockTerm.DailyReleaseResult.EXPIRED, result)
        assertEquals(base, next)
    }

    @Test
    fun endCode_releaseResetsEverythingButEscaped() {
        val s = LockTermState(
            active = true, targetDays = 3, countedDays = 3, code = "654321",
            codeReady = true, escaped = 2, lastCountedDay = 10L,
            dailyCodeReady = true, dailyCode = "x", freeUntil = 999L, codeIssuedAt = 5L,
        )
        assertEquals(false, LockTermMachine.tryRelease(s, "000000").first)
        val (ok, ended) = LockTermMachine.tryRelease(s, "654321")
        assertTrue(ok)
        assertFalse(ended.active)
        assertFalse(ended.codeReady)
        assertEquals("", ended.code)
        assertEquals(0, ended.countedDays)
        assertEquals(0, ended.targetDays)
        assertFalse(ended.byPlan)
        assertEquals(-1L, ended.startedDay)
        assertEquals(-1L, ended.lastCountedDay)
        assertEquals("", ended.dailyCode)
        assertFalse(ended.dailyCodeReady)
        assertEquals(-1L, ended.dailyCodeDay)
        assertEquals(0L, ended.freeUntil)
        assertEquals(0L, ended.codeIssuedAt)
        assertEquals(2, ended.escaped)
        // 未激活时输入任何码都视为已结束，不改状态
        val inactive = countdown().copy(active = false)
        assertEquals(true to inactive, LockTermMachine.tryRelease(inactive, "whatever"))
    }

    @Test
    fun emergencyStop_incrementsEscapedAndEndsOnce() {
        val s = countdown(escaped = 1)
        val ended = LockTermMachine.emergencyStop(s)
        assertFalse(ended.active)
        assertEquals(2, ended.escaped)
        assertEquals(ended, LockTermMachine.emergencyStop(ended)) // 未激活不再加
    }

    @Test
    fun freeWindowAndRemainingMs() {
        val s = LockTermState(active = true, freeUntil = 2_000L)
        assertTrue(LockTermMachine.inFreeWindow(s, 1_500L))
        assertEquals(500L, LockTermMachine.freeRemainingMs(s, 1_500L))
        assertFalse(LockTermMachine.inFreeWindow(s, 2_000L))
        assertEquals(0L, LockTermMachine.freeRemainingMs(s, 2_000L))
        assertFalse(LockTermMachine.inFreeWindow(s.copy(codeReady = true), 1_500L))
        assertEquals(0L, LockTermMachine.freeRemainingMs(s.copy(active = false), 1_500L))
    }

    @Test
    fun stalled_onlyWhenActiveNotEndedCountedAndNotToday() {
        val s = LockTermState(active = true, countedDays = 2, lastCountedDay = 10L)
        assertTrue(LockTermMachine.stalled(s, 11L))
        assertFalse(LockTermMachine.stalled(s, 10L))
        assertFalse(LockTermMachine.stalled(s.copy(countedDays = 0), 11L))
        assertFalse(LockTermMachine.stalled(s.copy(codeReady = true), 11L))
        assertFalse(LockTermMachine.stalled(s.copy(active = false), 11L))
    }
}
