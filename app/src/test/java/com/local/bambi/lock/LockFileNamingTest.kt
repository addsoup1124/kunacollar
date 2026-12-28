package com.local.bambi.lock

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LockFileNamingTest {

    @Test
    fun shotFileName_sanitizesPlanIdBeforeJoiningPath() {
        assertEquals("imp-test_2_5_100.jpg", LockFileNaming.shotFileName("imp-test", 2, 5, 100L))
        val evil = LockFileNaming.shotFileName("../../evil/plan:1", 1, 2, 3L)
        assertEquals("evil_plan_1_1_2_3.jpg", evil)
        assertFalse(evil.contains(".."))
        assertFalse(evil.contains("/"))
        assertFalse(evil.contains(":"))
        assertTrue(evil.endsWith(".jpg"))
    }

    @Test
    fun shotFileName_chineseOrEmptyPlanIdUsesSafeFallback() {
        assertEquals("item_1_1_9.jpg", LockFileNaming.shotFileName("课程", 1, 1, 9L))
        assertEquals("item_1_1_9.jpg", LockFileNaming.shotFileName("", 1, 1, 9L))
        assertEquals("photo_1_1_9.jpg", LockFileNaming.shotFileName("课程", 1, 1, 9L, fallback = "photo"))
    }

    @Test
    fun shotFileName_usesDetectedFormatExtensionAndRejectsUnsafeExtension() {
        assertEquals("imp_1_2_3.png", LockFileNaming.shotFileName("imp", 1, 2, 3L, extension = "png"))
        assertEquals("imp_1_2_3.jpg", LockFileNaming.shotFileName("imp", 1, 2, 3L, extension = "../png"))
        assertEquals("imp_1_2_3.webp", LockFileNaming.shotFileName("imp", 1, 2, 3L, extension = "WEBP"))
    }
}
