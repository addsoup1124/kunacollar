package com.local.bambi.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TaskBoardTest {

    @Test
    fun forEpochDay_isDeterministicAndModeSensitive() {
        val a1 = TaskBoard.forEpochDay(20_000L, PlayMode.OUTDOOR)
        val a2 = TaskBoard.forEpochDay(20_000L, PlayMode.OUTDOOR)
        val b = TaskBoard.forEpochDay(20_000L, PlayMode.BLOCK)
        assertEquals(a1, a2)
        assertNotEquals(a1.title to a1.offsetXM, b.title to b.offsetXM)
    }

    @Test
    fun forEpochDay_respectsDistanceBoundsForEveryMode() {
        for (mode in PlayMode.entries) {
            for (day in 20_000L..20_030L) {
                val t = TaskBoard.forEpochDay(day, mode)
                if (!mode.needsTravel) {
                    assertEquals(0f, t.offsetXM, 0f)
                    assertEquals(0f, t.offsetYM, 0f)
                } else {
                    assertTrue(t.distanceM >= mode.maxDistanceM * 0.35f - 1f)
                    assertTrue(t.distanceM <= mode.maxDistanceM + 1f)
                }
            }
        }
    }

    @Test
    fun history_isDescendingAndCappedAt60Days() {
        val hist = TaskBoard.history(today = 20_100L, firstDay = 20_000L, mode = PlayMode.ROOM)
        assertEquals(60, hist.size)
        assertEquals(20_100L, hist.first().epochDay)
        assertEquals(20_041L, hist.last().epochDay)
        assertTrue(hist.zipWithNext().all { (a, b) -> a.epochDay == b.epochDay + 1 })
    }
}
