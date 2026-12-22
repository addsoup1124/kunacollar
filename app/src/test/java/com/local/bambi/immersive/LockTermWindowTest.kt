package com.local.bambi.immersive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 锁定期「每日放行 24 小时」窗口的纯函数测试（JVM）。
 * 窗口从播完/发码那一刻起算，不是从输码那一刻起算。
 */
class LockTermWindowTest {

    private val hour = 60 * 60 * 1000L
    private val issued = 1_800_000_000_000L

    @Test
    fun windowIsExactly24HoursFromIssue() {
        assertEquals(issued + 24 * hour, LockTerm.dailyWindowUntil(issued))
    }

    @Test
    fun usableJustBeforeExpiry() {
        assertTrue(LockTerm.dailyWindowUsable(issued + 24 * hour - 1, issued))
    }

    @Test
    fun notUsableAtExpiryBoundary() {
        assertFalse(LockTerm.dailyWindowUsable(issued + 24 * hour, issued))
    }

    @Test
    fun notUsableAfterExpiry() {
        assertFalse(LockTerm.dailyWindowUsable(issued + 24 * hour + 1, issued))
    }

    @Test
    fun usableImmediatelyAtIssueAndLaterSameDay() {
        assertTrue(LockTerm.dailyWindowUsable(issued, issued))
        assertTrue(LockTerm.dailyWindowUsable(issued + 12 * hour, issued))
    }
}
