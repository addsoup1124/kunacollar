package com.local.bambi.forum

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Random

class ForumLocalGeneratorTest {
    private val sampleJson = """
        {"version":1,"directions":[
          {"id":"fantasy","name":"异种","level":"high","reality":"fantasy","weight":1.0,"intensity":5,
           "postTypes":["discussion","bounty"],"tags":["触手"],"elements":["触手"],"core":"核心",
           "howTo":["写"],"avoid":["不写"],"titles":["被缠住的梦"],"hooks":["梦里在潮湿的地方醒来。"],
           "details":["触感一层层压上来。"],"afters":["醒来之后只是梦。"],"questions":["这是幻想吗？"],
           "advices":["写明幻想。"],"tasks":["写一段性幻想。"],"replies":["这个幻想设定不错。"]},
          {"id":"real","name":"现实","level":"standard","weight":1.0,"intensity":2,
           "postTypes":["discussion"],"tags":["日常"],"elements":["相处"],"core":"核心",
           "howTo":[],"avoid":[],"titles":["普通的一天"],"hooks":["今天一起吃了饭。"],
           "details":["聊了很久。"],"afters":["心情不错。"],"questions":["你们呢？"],
           "advices":["慢一点。"],"tasks":[],"replies":["真好。"]}
        ],"genericReplies":["通用回复"]}
    """.trimIndent()

    @Test
    fun parsesRealityAndAllowedPostTypes() {
        val pack = ForumContentPackLoader.parse(sampleJson)
        assertEquals(2, pack.directions.size)
        assertEquals("fantasy", pack.directions[0].reality)
        assertEquals("real", pack.directions[1].reality)
        assertEquals(listOf(ForumKind.DISCUSSION, ForumKind.BOUNTY), pack.directions[0].postTypes)
        assertEquals("通用回复", pack.genericReplies.single())
    }

    @Test
    fun fantasyPostsAreAlwaysMarkedAsFantasy() {
        val pack = ForumContentPackLoader.parse(sampleJson)
        val dir = pack.directions.first { it.id == "fantasy" }
        repeat(30) { i ->
            val gen = ForumLocalGenerator.post(pack, dir, if (i % 2 == 0) ForumKind.DISCUSSION else ForumKind.BOUNTY, Random(i.toLong()))
            assertTrue(gen.title.isBlank() || gen.title.startsWith("【性幻想】"))
            assertTrue("#性幻想" in gen.tags)
            assertTrue(gen.tags.size in 1..3)
            assertTrue(gen.body.contains("幻想") || gen.body.contains("梦"))
            assertTrue(gen.body.isNotBlank())
            if (gen.kind == ForumKind.BOUNTY) {
                assertNotNull(gen.bountyTitle)
                assertNotNull(gen.task)
                assertTrue(gen.task!!.instruction.isNotBlank())
            } else {
                assertEquals(null, gen.bountyTitle)
                assertEquals(null, gen.task)
            }
        }
    }

    @Test
    fun realPostsKeepDirectionTagAndNoFantasyPrefix() {
        val pack = ForumContentPackLoader.parse(sampleJson)
        val dir = pack.directions.first { it.id == "real" }
        val gen = ForumLocalGenerator.post(pack, dir, ForumKind.DISCUSSION, Random(1))
        assertTrue(gen.tags.isNotEmpty())
        assertTrue(gen.tags.all { it.startsWith("#") })
        assertFalse(gen.title.startsWith("【性幻想】"))
        assertTrue(gen.body.contains("今天一起吃了饭"))
    }

    @Test
    fun repliesAndUserRepliesAreNeverBlank() {
        val pack = ForumContentPackLoader.parse(sampleJson)
        repeat(20) { i ->
            val r = ForumLocalGenerator.reply(pack, pack.directions[0], Random(i.toLong()))
            val u = ForumLocalGenerator.replyToUserComment(pack, null, "标题", Random(i.toLong()))
            assertTrue(r.isNotBlank())
            assertTrue(u.isNotBlank())
        }
    }

    @Test
    fun realAssetPackLoadsWithCoverageAndFantasyMarker() {
        val candidates = listOf(
            File("src/main/assets/forum/forum_pack.json"),
            File("app/src/main/assets/forum/forum_pack.json"),
        )
        val file = candidates.firstOrNull { it.exists() }
        assertNotNull("forum_pack.json must exist in module assets", file)
        val pack = ForumContentPackLoader.parse(file!!.readText(Charsets.UTF_8))
        assertTrue(pack.directions.size >= 10)
        val fantasy = pack.directions.filter { it.reality == "fantasy" }
        assertTrue(fantasy.isNotEmpty())
        assertTrue(fantasy.all { it.tags.isNotEmpty() && it.replies.isNotEmpty() })
        val ids = pack.directions.map { it.id }.toSet()
        assertTrue("chastity_control" in ids)
        assertTrue("community_life" in ids)
        assertTrue(pack.genericReplies.isNotEmpty())
        pack.directions.forEach { d ->
            assertTrue("${d.id} needs titles", d.titles.isNotEmpty())
            assertTrue("${d.id} needs hooks", d.hooks.isNotEmpty())
            assertTrue("${d.id} needs details", d.details.isNotEmpty())
            assertTrue("${d.id} needs replies", d.replies.isNotEmpty())
            assertTrue("${d.id} needs postTypes", d.postTypes.isNotEmpty())
        }
    }
}
