package com.local.bambi.forum

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ForumApiGeneratorTest {
    private fun dir(reality: String) = ForumDirection(
        id = "d1", name = "测试方向", level = "standard", reality = reality, weight = 1f, intensity = 3,
        postTypes = ForumKind.entries, tags = listOf("测试"), elements = listOf("元素甲", "元素乙"),
        core = "核心", howTo = listOf("写法"), avoid = listOf("不要"), titles = listOf("标题"),
        hooks = emptyList(), details = emptyList(), afters = emptyList(), questions = emptyList(),
        advices = emptyList(), tasks = emptyList(), replies = emptyList(),
    )

    private val author = ForumCharacter("a", "测试员", "@tester_1", 1, "regular", "plain", 0L)

    @Test
    fun parsesPostJsonInsideCodeFenceAndKeepsRealReality() {
        val body = "今天下班回来又把锁戴上了。钥匙不在手里，走路的时候有点磨，到晚上才慢慢习惯。洗澡的时候低头看了一眼，还是没敢多碰。出来的时候看了一眼镜子，锁扣上有点反光。"
        val raw = "```json\n{\"title\":\"今天的记录\",\"body\":\"$body\",\"tag\":\"#日常\",\"bountyTitle\":null}\n```"
        val g = ForumApiGenerator.parsePostResponse(raw, dir("real"), ForumKind.DISCUSSION)
        assertTrue(g != null)
        assertEquals("今天的记录", g!!.title)
        assertTrue("#日常" in g.tags)
        assertNull(g.bountyTitle)
        assertNull(g.task)
        assertEquals("d1", g.directionId)
        assertTrue(g.elementIds.isNotEmpty())
    }

    @Test
    fun fantasyDirectionIsAlwaysFramedAsFantasy() {
        val raw = "{\"title\":\"被触手缠住的夜里\",\"body\":\"触手从脚踝缠上来，我动不了。它顺着小腿慢慢往上爬，皮肤上留下一道湿痕，我攥着床单没敢出声。\",\"tag\":\"#触手\",\"bountyTitle\":null}"
        val g = ForumApiGenerator.parsePostResponse(raw, dir("fantasy"), ForumKind.DISCUSSION)
        assertTrue(g != null)
        assertTrue(g!!.title.startsWith("【性幻想】"))
        assertTrue("#性幻想" in g.tags)
        assertTrue(g.body.contains("幻想") || g.body.contains("梦"))
    }

    @Test
    fun bountyGetsBountyTitleAndTask() {
        val raw = "{\"title\":\"今晚的任务\",\"body\":\"今天按提示把步骤做完了，过程比想象中慢。中途想停下来，深呼吸几次才继续。回来记下这些感受，下次再调整节奏。写下来的时候手还有点抖，今天先到这里。\",\"tag\":\"#任务\",\"bountyTitle\":\"不穿内裤真空出门，在便利店逛十分钟，拍一张照片交上来\"}"
        val g = ForumApiGenerator.parsePostResponse(raw, dir("real"), ForumKind.BOUNTY)
        assertTrue(g != null)
        assertEquals("不穿内裤真空出门，在便利店逛十分钟，拍一张照片交上来", g!!.bountyTitle)
        assertTrue(g.task != null)
        assertTrue(g.task!!.instruction.contains("十分钟"))
        assertEquals("outdoor", g.task!!.placeMode)
        assertEquals(10, g.task!!.minutes)
        assertEquals("photo", g.task!!.proofKind)
    }

    @Test
    fun invalidOrRefusalOutputFallsBackToNull() {
        assertNull(ForumApiGenerator.parsePostResponse("抱歉，我无法生成这类内容。", dir("real"), ForumKind.DISCUSSION))
        assertNull(ForumApiGenerator.parsePostResponse("{\"title\":\"\",\"body\":\"\"}", dir("real"), ForumKind.DISCUSSION))
        assertNull(ForumApiGenerator.parseReplyResponse("{\"text\":\"\"}"))
        assertNull(ForumApiGenerator.parseReplyResponse("抱歉"))
    }

    @Test
    fun titlelessPostIsAcceptedAndFantasyStillFramed() {
        val body = "今天按提示把步骤做完了，过程比想象中慢。中途想停下来，深呼吸几次才继续。回来记下这些感受，下次再调整节奏。写下来的时候手还有点抖，今天先到这里。"
        val real = ForumApiGenerator.parsePostResponse(
            "{\"title\":\"\",\"body\":\"$body\",\"tags\":[\"#记录\"]}", dir("real"), ForumKind.DISCUSSION,
        )
        assertTrue(real != null && real.title.isBlank())
        val fantasy = ForumApiGenerator.parsePostResponse(
            "{\"title\":\"\",\"body\":\"$body\",\"tags\":[]}", dir("fantasy"), ForumKind.DISCUSSION,
        )
        assertTrue(fantasy != null && fantasy.title.isBlank())
        val f = fantasy!!
        assertTrue("#性幻想" in f.tags)
        assertTrue(f.body.contains("幻想") || f.body.contains("梦"))
    }

    @Test
    fun replyJsonIsParsedAndTrimmed() {
        val text = "你这个写得我也跟着紧张，先别硬撑，慢一点来。"
        assertEquals(text, ForumApiGenerator.parseReplyResponse("{\"text\":\"$text\"}"))
        val long = "字".repeat(500)
        assertEquals(360, ForumApiGenerator.parseReplyResponse("{\"text\":\"$long\"}")!!.length)
    }

    @Test
    fun promptContainsDirectionRealityAndSchema() {
        val p = ForumApiGenerator.postPrompt(dir("fantasy"), ForumKind.DISCUSSION, author, listOf("旧标题"))
        assertTrue(p.contains("测试方向"))
        assertTrue(p.contains("reality=fantasy"))
        assertTrue(p.contains("【性幻想】"))
        assertTrue(p.contains("旧标题"))
        assertTrue(p.contains("bountyTitle"))
        val r = ForumApiGenerator.replyPrompt(dir("real"), "原帖", "正文", author, "我的留言")
        assertTrue(r.contains("我的留言"))
        assertTrue(r.contains("text"))
        assertFalse(r.contains("reality=fantasy"))
    }

    @Test
    fun replyUsesShortSystemPromptToSaveTokens() {
        // 回复只有一两句，不能每次把整份 ~2400 字文风规范当输入 token 发过去。
        val short = ForumApiGenerator.replySystemPrompt()
        assertTrue(short.contains("JSON"))
        assertTrue(short.contains("text"))
        assertFalse(short.contains("【写作要求】"))
        assertTrue("回复 system prompt 太长: ${short.length}", short.length < 600)
    }
}
