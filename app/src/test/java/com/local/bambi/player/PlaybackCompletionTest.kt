package com.local.bambi.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlaybackCompletionTest {

    @Test
    fun normalOffAdvancesThenStops() {
        assertEquals(1, nextIndexAfterCompletion(0, 3, LoopMode.OFF, sleepLoop = false))
        assertNull(nextIndexAfterCompletion(2, 3, LoopMode.OFF, sleepLoop = false))
    }

    @Test
    fun normalAllWraps() {
        assertEquals(0, nextIndexAfterCompletion(2, 3, LoopMode.ALL, sleepLoop = false))
    }

    @Test
    fun normalOneRepeats() {
        assertEquals(1, nextIndexAfterCompletion(1, 3, LoopMode.ONE, sleepLoop = false))
    }

    @Test
    fun sleepModeAlwaysLoopsWholeQueueEvenIfLoopModeOffOrOne() {
        assertEquals(1, nextIndexAfterCompletion(0, 3, LoopMode.OFF, sleepLoop = true))
        assertEquals(0, nextIndexAfterCompletion(2, 3, LoopMode.OFF, sleepLoop = true))
        assertEquals(1, nextIndexAfterCompletion(0, 3, LoopMode.ONE, sleepLoop = true))
        assertNull(nextIndexAfterCompletion(5, 3, LoopMode.OFF, sleepLoop = false)) // invalid index
    }

    @Test
    fun emptyOrInvalidQueueStops() {
        assertNull(nextIndexAfterCompletion(0, 0, LoopMode.ALL, sleepLoop = true))
        assertNull(nextIndexAfterCompletion(-1, 3, LoopMode.ALL, sleepLoop = true))
    }
}
