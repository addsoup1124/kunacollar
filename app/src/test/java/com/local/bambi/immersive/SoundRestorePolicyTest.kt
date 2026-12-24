package com.local.bambi.immersive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 铃声恢复读回核验（JVM）：不再把「读回 null/不是自己的」当恢复成功。 */
class SoundRestorePolicyTest {

    private val target = "content://media/internal/audio/media/37"
    private val fallback = "content://media/internal/audio/media/15"

    @Test
    fun exactReadBackMatchingTarget_isRestored() {
        assertEquals(
            SoundRestoreState.RESTORED,
            SoundRestorePolicy.classify(target, target, fallback, isOurSound = false),
        )
        assertEquals(
            SoundRestoreState.RESTORED,
            SoundRestorePolicy.classify("  $target  ", target, fallback, isOurSound = false),
        )
    }

    @Test
    fun nullOrMismatchedReadBack_isPending_evenIfNotOurSound() {
        assertEquals(
            SoundRestoreState.RESTORE_PENDING,
            SoundRestorePolicy.classify(null, target, fallback, isOurSound = false),
        )
        assertEquals(
            SoundRestoreState.RESTORE_PENDING,
            SoundRestorePolicy.classify("", target, fallback, isOurSound = false),
        )
        assertEquals(
            SoundRestoreState.RESTORE_PENDING,
            SoundRestorePolicy.classify("content://media/internal/audio/media/99", target, fallback, isOurSound = false),
        )
        assertEquals(
            SoundRestoreState.RESTORE_PENDING,
            SoundRestorePolicy.classify(target, target, fallback, isOurSound = true),
        )
    }

    @Test
    fun fallbackReadBackMatchingFallback_isFallbackRestored() {
        assertEquals(
            SoundRestoreState.FALLBACK_RESTORED,
            SoundRestorePolicy.classify(fallback, target, fallback, isOurSound = false),
        )
        // 读回成另一个 URI 也不算
        assertEquals(
            SoundRestoreState.RESTORE_PENDING,
            SoundRestorePolicy.classify("content://other", target, fallback, isOurSound = false),
        )
    }

    @Test
    fun sameUriRejectsNullEmptyAndDifferent() {
        assertTrue(SoundRestorePolicy.sameUri(target, target))
        assertFalse(SoundRestorePolicy.sameUri(null, target))
        assertFalse(SoundRestorePolicy.sameUri(target, null))
        assertFalse(SoundRestorePolicy.sameUri("", ""))
        assertFalse(SoundRestorePolicy.sameUri(target, fallback))
    }
}
