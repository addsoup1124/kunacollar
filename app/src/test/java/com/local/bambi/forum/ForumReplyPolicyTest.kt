package com.local.bambi.forum

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

class ForumReplyPolicyTest {
    private fun c(id: String) = ForumCharacter(id, "名$id", "@$id", 1, "regular", "plain", 0L)

    @Test
    fun neverPicksPostAuthor() {
        val chars = listOf(c("author"), c("b"), c("c"))
        repeat(50) { i ->
            val picked = ForumReplyPolicy.pickAuthor(chars, "author", null, Random(i.toLong()))
            assertTrue(picked != null && picked.id != "author")
        }
    }

    @Test
    fun avoidsLastCommenterWhenPossible() {
        val chars = listOf(c("author"), c("b"), c("c"))
        repeat(50) { i ->
            val picked = ForumReplyPolicy.pickAuthor(chars, "author", "b", Random(i.toLong()))
            assertEquals("c", picked?.id)
        }
    }

    @Test
    fun fallsBackToOtherWhenOnlyLastCommenterLeftBesidesAuthor() {
        val chars = listOf(c("author"), c("b"))
        assertEquals("b", ForumReplyPolicy.pickAuthor(chars, "author", "b", Random(1))?.id)
    }

    @Test
    fun returnsNullWhenOnlyPostAuthorExists() {
        assertNull(ForumReplyPolicy.pickAuthor(listOf(c("author")), "author", null, Random(1)))
    }

    @Test
    fun targetedReplyIsLikelyButNotGuaranteed() {
        val rng = Random(20261228L)
        var replied = 0
        repeat(500) {
            val delay = ForumReplyPolicy.nextUserReplyDelay(targeted = true, rng)
            if (delay != null) {
                replied++
                assertTrue("delay in 1..6 min, was $delay", delay in 60_000L until 360_000L)
            }
        }
        assertTrue("targeted should reply sometimes, got $replied/500", replied in 150..420)
        assertTrue("targeted must not always reply, got $replied/500", replied < 500)
    }

    @Test
    fun plainCommentIsAlsoNotGuaranteed() {
        val rng = Random(7L)
        var replied = 0
        repeat(500) {
            val delay = ForumReplyPolicy.nextUserReplyDelay(targeted = false, rng)
            if (delay != null) {
                replied++
                assertTrue("delay in 1.5..11.5 min, was $delay", delay in 90_000L until 690_000L)
            }
        }
        assertTrue("plain should sometimes be ignored, got $replied/500", replied < 450)
        assertTrue("plain should sometimes get a reply, got $replied/500", replied > 100)
    }
}
