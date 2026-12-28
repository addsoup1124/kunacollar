package com.local.bambi.forum

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ForumHotnessAndSearchTest {
    private val now = 1_700_000_000_000L

    private fun post(
        id: String,
        authorId: String = "a",
        title: String = "标题",
        body: String = "正文",
        tag: String? = "#标签",
        directionId: String? = "d1",
        kind: ForumKind = ForumKind.DISCUSSION,
        createdAt: Long = now - 3_600_000L,
        hidden: Boolean = false,
    ) = ForumPostRecord(
        id = id, authorId = authorId, kind = kind, directionId = directionId, elementIds = emptyList(),
        title = title, body = body, tag = tag, createdAt = createdAt, updatedAt = createdAt,
        likeCount = 0, replyCount = 0, nextReplyAt = null, lastReplyAt = null,
        bountyTitle = null, task = null, liked = false, bookmarked = false,
        bountyAccepted = false, hidden = hidden,
    )

    private fun snapshot(posts: List<ForumPostRecord>, blocks: List<ForumBlockRecord> = emptyList()) =
        ForumSnapshot(
            world = null,
            characters = mapOf(
                "a" to ForumCharacter("a", "林舟", "@lin_zhou_04", 1, "admin", "soft", now),
                "b" to ForumCharacter("b", "闻笛", "@wendi_m", 2, "regular", "quiet", now),
            ),
            posts = posts,
            commentsByPost = emptyMap(),
            blocks = blocks,
            loadTime = now,
        )

    @Test
    fun hotnessRewardsEngagementAndDecaysWithAge() {
        val recent = ForumHotness.score(10, 2, 0, now - 3_600_000L, now)
        val old = ForumHotness.score(10, 2, 0, now - 72 * 3_600_000L, now)
        val higher = ForumHotness.score(12, 2, 0, now - 3_600_000L, now)
        assertTrue(recent > old)
        assertTrue(higher > recent)
        assertTrue(ForumHotness.score(0, 0, 0, now, now) >= 0.0)
    }

    @Test
    fun replyWeighsMoreThanLike() {
        val likes = ForumHotness.score(3, 0, 0, now - 3_600_000L, now)
        val replies = ForumHotness.score(0, 2, 0, now - 3_600_000L, now)
        assertTrue(replies > likes)
    }

    @Test
    fun searchFindsTitleBodyTagAuthorAndDirection() {
        val p1 = post("p1", authorId = "a", title = "锁到第五天", body = "走路都开始磨", tag = "#锁期记录")
        val p2 = post("p2", authorId = "b", title = "普通记录", body = "今天出门绕了一圈", tag = "#复盘", directionId = "d2")
        val snap = snapshot(listOf(p1, p2))
        val names = mapOf("d1" to "贞操控制", "d2" to "论坛日常")
        assertEquals(listOf("p1"), ForumSearch.filter(snap, "锁到第五天", directionNames = names).map { it.id })
        assertEquals(listOf("p1"), ForumSearch.filter(snap, "走路", directionNames = names).map { it.id })
        assertEquals(listOf("p1"), ForumSearch.filter(snap, "@lin_zhou_04", directionNames = names).map { it.id })
        assertEquals(listOf("p1"), ForumSearch.filter(snap, "贞操控制", directionNames = names).map { it.id })
        assertEquals(listOf("p2"), ForumSearch.filter(snap, "复盘", directionNames = names).map { it.id })
        assertTrue(ForumSearch.filter(snap, "完全不存在", directionNames = names).isEmpty())
        assertTrue(ForumSearch.filter(snap, "   ", directionNames = names).isEmpty())
    }

    @Test
    fun searchRespectsKindAndHiddenAndBlocks() {
        val p1 = post("p1", kind = ForumKind.EXPERIENCE, title = "共同关键词")
        val p2 = post("p2", kind = ForumKind.DISCUSSION, title = "共同关键词")
        val p3 = post("p3", kind = ForumKind.EXPERIENCE, title = "共同关键词", hidden = true)
        val p4 = post("p4", kind = ForumKind.EXPERIENCE, title = "共同关键词", authorId = "b")
        val blocks = listOf(
            ForumBlockRecord(ForumBlockRecord.KIND_POST, "p1", now),
            ForumBlockRecord(ForumBlockRecord.KIND_CHARACTER, "b", now),
        )
        val snap = snapshot(listOf(p1, p2, p3, p4), blocks)
        val hits = ForumSearch.filter(snap, "共同关键词", kind = ForumKind.EXPERIENCE)
        assertTrue(hits.isEmpty())
        val hiddenIncluded = ForumSearch.filter(snap, "共同关键词", kind = ForumKind.EXPERIENCE, includeHidden = true)
        assertEquals(setOf("p1", "p3", "p4"), hiddenIncluded.map { it.id }.toSet())
        assertEquals(listOf("p2"), ForumSearch.filter(snap, "共同关键词", kind = ForumKind.DISCUSSION).map { it.id })
    }

    @Test
    fun hiddenPostHelperChecksPostAuthorAndDirectionBlocks() {
        val snap = snapshot(
            listOf(post("p1", authorId = "a", directionId = "d1")),
            listOf(ForumBlockRecord(ForumBlockRecord.KIND_DIRECTION, "d1", now)),
        )
        assertTrue(snap.posts.first().isHiddenBy(snap))
    }
}
