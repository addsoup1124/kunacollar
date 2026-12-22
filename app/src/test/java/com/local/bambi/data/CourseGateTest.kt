package com.local.bambi.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 课程闸门纯策略测试（JVM，不需要 Android 设备）。
 * 覆盖：自由模式、计划模式、今日已打卡、已完成、本轮已通关。
 */
class CourseGateTest {

    @Test
    fun freeMode_unlocksAndChecksInEverything() {
        assertTrue(CourseGate.isUnlocked(CourseMode.FREE, completed = false, dayIndex = 5, firstIncomplete = 2))
        assertTrue(CourseGate.canCheckIn(CourseMode.FREE, completed = false, todayCheckedIn = true, dayIndex = 5, firstIncomplete = 2))
        assertTrue(CourseGate.canPlay(CourseMode.FREE, completedRound = false, unlocked = false))
    }

    @Test
    fun courseMode_onlyFirstIncompleteAndCompletedDaysAreUnlocked() {
        assertTrue(CourseGate.isUnlocked(CourseMode.COURSE, completed = false, dayIndex = 2, firstIncomplete = 2))
        assertFalse(CourseGate.isUnlocked(CourseMode.COURSE, completed = false, dayIndex = 3, firstIncomplete = 2))
        assertTrue(CourseGate.isUnlocked(CourseMode.COURSE, completed = true, dayIndex = 1, firstIncomplete = 2))
    }

    @Test
    fun courseMode_whenAllDaysCompletedEverythingIsUnlocked() {
        assertTrue(CourseGate.isUnlocked(CourseMode.COURSE, completed = false, dayIndex = 7, firstIncomplete = null))
    }

    @Test
    fun planMode_canCheckInOnlyForFirstIncompleteDay() {
        assertTrue(CourseGate.canCheckIn(CourseMode.COURSE, completed = false, todayCheckedIn = false, dayIndex = 2, firstIncomplete = 2))
        assertFalse(CourseGate.canCheckIn(CourseMode.COURSE, completed = false, todayCheckedIn = false, dayIndex = 3, firstIncomplete = 2))
    }

    @Test
    fun planMode_doesNotCheckInCompletedDayOrWhenTodayAlreadyChecked() {
        assertFalse(CourseGate.canCheckIn(CourseMode.COURSE, completed = true, todayCheckedIn = false, dayIndex = 2, firstIncomplete = 2))
        assertFalse(CourseGate.canCheckIn(CourseMode.COURSE, completed = false, todayCheckedIn = true, dayIndex = 2, firstIncomplete = 2))
    }

    @Test
    fun planMode_doesNotCheckInWhenRoundIsAlreadyComplete() {
        assertFalse(CourseGate.canCheckIn(CourseMode.COURSE, completed = false, todayCheckedIn = false, dayIndex = 2, firstIncomplete = null))
    }

    @Test
    fun canPlay_completedRoundUnlocksLockedDaysInPlanMode() {
        assertTrue(CourseGate.canPlay(CourseMode.COURSE, completedRound = true, unlocked = false))
        assertFalse(CourseGate.canPlay(CourseMode.COURSE, completedRound = false, unlocked = false))
        assertTrue(CourseGate.canPlay(CourseMode.COURSE, completedRound = false, unlocked = true))
    }

    @Test
    fun dueDay_midRoundIsFirstIncomplete() {
        assertEquals(3, CourseGate.dueDay(listOf(1, 2, 3, 4), firstIncomplete = 3))
    }

    @Test
    fun dueDay_allDoneIsLastDay() {
        assertEquals(4, CourseGate.dueDay(listOf(1, 2, 3, 4), firstIncomplete = null))
    }

    @Test
    fun dueDay_emptyAvailableFallsBackToDayOne() {
        assertEquals(1, CourseGate.dueDay(emptyList(), firstIncomplete = null))
    }
}
