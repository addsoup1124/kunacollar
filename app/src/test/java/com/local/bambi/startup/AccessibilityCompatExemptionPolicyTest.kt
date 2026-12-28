package com.local.bambi.startup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AccessibilityCompatExemptionPolicyTest {

    @Test
    fun normalUserGetsShortCompatWindow() {
        assertEquals(3 * 60_000L, AccessibilityCompatExemptionPolicy.windowMs(collarWorn = false, lockTermActive = false))
    }

    @Test
    fun collarWornGetsLongWindow() {
        // 佩戴项圈时看门狗会自动把无障碍写回来，兼容页关闭后要留更长时间给银行 App。
        assertEquals(15 * 60_000L, AccessibilityCompatExemptionPolicy.windowMs(collarWorn = true, lockTermActive = false))
    }

    @Test
    fun lockTermAlsoGetsLongWindow() {
        assertEquals(15 * 60_000L, AccessibilityCompatExemptionPolicy.windowMs(collarWorn = false, lockTermActive = true))
    }

    @Test
    fun exemptionIsActiveUntilDeadline() {
        assertTrue(AccessibilityCompatExemptionPolicy.isActive(untilMs = 1_000L, nowMs = 999L))
        assertFalse(AccessibilityCompatExemptionPolicy.isActive(untilMs = 1_000L, nowMs = 1_000L))
        assertFalse(AccessibilityCompatExemptionPolicy.isActive(untilMs = 0L, nowMs = 1L))
        assertEquals(250L, AccessibilityCompatExemptionPolicy.remainingMs(untilMs = 1_000L, nowMs = 750L))
        assertEquals(0L, AccessibilityCompatExemptionPolicy.remainingMs(untilMs = 1_000L, nowMs = 1_500L))
    }
}
