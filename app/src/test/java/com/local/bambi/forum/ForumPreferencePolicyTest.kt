package com.local.bambi.forum

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

class ForumPreferencePolicyTest {
    private val now = 1_700_000_000_000L

    private fun dir(id: String, weight: Float = 1f, types: List<ForumKind> = ForumKind.entries): ForumDirection =
        ForumDirection(
            id = id, name = id, level = "standard", reality = "real", weight = weight, intensity = 2,
            postTypes = types, tags = emptyList(), elements = emptyList(), core = "", howTo = emptyList(),
            avoid = emptyList(), titles = emptyList(), hooks = emptyList(), details = emptyList(),
            afters = emptyList(), questions = emptyList(), advices = emptyList(), tasks = emptyList(),
            replies = emptyList(),
        )

    @Test
    fun blockedDirectionIsNeverCandidate() {
        val w = ForumPreferencePolicy.candidateWeights(
            listOf(dir("a"), dir("b")), emptyList(), emptyList(), setOf("a"), now,
        )
        assertFalse(w.containsKey("a"))
        assertTrue(w.containsKey("b"))
    }

    @Test
    fun sameDirectionCannotAppearTwiceInARow() {
        val w = ForumPreferencePolicy.candidateWeights(
            listOf(dir("a"), dir("b")), emptyList(), listOf("a"), emptySet(), now,
        )
        assertFalse(w.containsKey("a"))
        assertTrue(w.containsKey("b"))
    }

    @Test
    fun directionAtCapInRecentWindowIsPaused() {
        // b is the latest -> disallowed as consecutive; a appears 7 times in last 20 -> cap 35% reached.
        val recent = listOf("b") + List(7) { "a" } + List(3) { "c" }
        val w = ForumPreferencePolicy.candidateWeights(
            listOf(dir("a"), dir("b"), dir("c")), emptyList(), recent, emptySet(), now,
        )
        assertFalse(w.containsKey("a"))
        assertTrue(w.containsKey("c"))
    }

    @Test
    fun positiveAffinityRaisesWeightAndResetIgnoresOldSignals() {
        val dirs = listOf(dir("a"), dir("b"))
        val signals = List(5) { ForumAffinitySignal("a", 1f, now) }
        val plain = ForumPreferencePolicy.candidateWeights(dirs, emptyList(), emptyList(), emptySet(), now)
        val boosted = ForumPreferencePolicy.candidateWeights(dirs, signals, emptyList(), emptySet(), now)
        assertTrue((boosted["a"] ?: 0f) > (plain["a"] ?: 0f))
        assertEquals(plain["a"], boosted["b"])
        val afterReset = ForumPreferencePolicy.candidateWeights(
            dirs, signals, emptyList(), emptySet(), now, resetAt = now + 1L,
        )
        assertEquals(plain["a"], afterReset["a"])
    }

    @Test
    fun negativeSignalLowersWeight() {
        val dirs = listOf(dir("a"), dir("b"))
        val plain = ForumPreferencePolicy.candidateWeights(dirs, emptyList(), emptyList(), emptySet(), now)
        val lowered = ForumPreferencePolicy.candidateWeights(
            dirs, listOf(ForumAffinitySignal("a", -4f, now)), emptyList(), emptySet(), now,
        )
        assertTrue((lowered["a"] ?: 0f) < (plain["a"] ?: 0f))
    }

    @Test
    fun oldSignalsDecay() {
        val dirs = listOf(dir("a"), dir("b"))
        val fresh = ForumPreferencePolicy.candidateWeights(
            dirs, listOf(ForumAffinitySignal("a", 3f, now)), emptyList(), emptySet(), now,
        )
        val old = ForumPreferencePolicy.candidateWeights(
            dirs, listOf(ForumAffinitySignal("a", 3f, now - 60L * 86_400_000L)), emptyList(), emptySet(), now,
        )
        assertTrue((fresh["a"] ?: 0f) > (old["a"] ?: 0f))
    }

    @Test
    fun kindChoicePrefersLeastRepresentedType() {
        val d = dir("a")
        val kinds = ForumPreferencePolicy.chooseKind(
            d,
            listOf(ForumKind.DISCUSSION, ForumKind.DISCUSSION, ForumKind.DISCUSSION, ForumKind.EXPERIENCE),
            Random(1),
        )
        assertTrue(kinds == ForumKind.TASK_LOG || kinds == ForumKind.BOUNTY)
    }

    @Test
    fun chooseDirectionRespectsBlockedAndUsesRng() {
        val d = listOf(dir("a"), dir("b"))
        val picked = ForumPreferencePolicy.chooseDirection(
            d, emptyList(), emptyList(), setOf("a"), now, Random(7),
        )
        assertEquals("b", picked?.id)
    }
}
