package com.local.bambi.lock

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalLockPolicyTest {

    @Test
    fun highProbabilityMeansWorn() {
        assertEquals(LocalLockDecision.WORN, LocalLockPolicy.decide(LocalLockPolicy.PASS_THRESHOLD))
        assertEquals(LocalLockDecision.WORN, LocalLockPolicy.decide(1f))
    }

    @Test
    fun middleBandAsksForRetakeInsteadOfPassing() {
        assertEquals(LocalLockDecision.UNCERTAIN, LocalLockPolicy.decide(LocalLockPolicy.RETRY_THRESHOLD))
        val justBelowPass = LocalLockPolicy.PASS_THRESHOLD - 0.001f
        assertTrue(justBelowPass >= LocalLockPolicy.RETRY_THRESHOLD)
        assertEquals(LocalLockDecision.UNCERTAIN, LocalLockPolicy.decide(justBelowPass))
    }

    @Test
    fun lowProbabilityIsNotWorn() {
        assertEquals(LocalLockDecision.NOT_WORN, LocalLockPolicy.decide(0f))
        assertEquals(LocalLockDecision.NOT_WORN, LocalLockPolicy.decide(LocalLockPolicy.RETRY_THRESHOLD - 0.001f))
    }

    @Test
    fun passThresholdIsAboveRetryThreshold() {
        assertTrue(LocalLockPolicy.PASS_THRESHOLD > LocalLockPolicy.RETRY_THRESHOLD)
        assertTrue(LocalLockPolicy.PASS_THRESHOLD <= 1f)
        assertTrue(LocalLockPolicy.RETRY_THRESHOLD >= 0f)
    }
}
