package com.local.bambi.forum

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ForumStyleGuardTest {

    @Test
    fun removesTimeSummarySentenceAnywhere() {
        val out = ForumStyleGuard.sanitize("不知过了多久，我醒过来。手还被他按在腰上，我动了一下。")
        assertNotNull(out)
        assertFalse(out!!.contains("不知过了多久"))
        assertTrue(out.contains("手还被他按在腰上"))
    }

    @Test
    fun trimsReflectiveEnding() {
        val out = ForumStyleGuard.sanitize("他把衣服扔过来，转身去开门。我知道，事情开始不一样了。")
        assertEquals("他把衣服扔过来，转身去开门。", out)
    }

    @Test
    fun trimsOwnershipDeclarationAtEnd() {
        val out = ForumStyleGuard.sanitize("他把钥匙收进兜里。从这一刻开始，你不再属于你自己。")
        assertEquals("他把钥匙收进兜里。", out)
    }

    @Test
    fun dropsMetaphorSentence() {
        val out = ForumStyleGuard.sanitize("他凑过来。空气仿佛凝固了。我把脸偏开，耳朵发烫。")
        assertNotNull(out)
        assertFalse(out!!.contains("仿佛"))
        assertTrue(out.contains("我把脸偏开，耳朵发烫。"))
    }

    @Test
    fun dropsNotButClauseAtEnd() {
        val out = ForumStyleGuard.sanitize("他盯着我看。这不是生气，而是失望。")
        assertEquals("他盯着我看。", out)
    }

    @Test
    fun returnsNullWhenEverythingIsBanned() {
        assertNull(ForumStyleGuard.sanitize("不知过了多久。从这一刻开始，我意识到一切都彻底改变了。"))
    }

    @Test
    fun keepsConcreteEnding() {
        assertEquals("他伸手关掉了灯。", ForumStyleGuard.sanitize("他伸手关掉了灯。"))
    }

    @Test
    fun respectsMinChars() {
        assertNull(ForumStyleGuard.sanitize("好。", minChars = 5))
    }

    @Test
    fun dropsTurnEmphasisSentences() {
        val out = ForumStyleGuard.sanitize("他把门关上。他等了一会儿才开口。我的腿一直在抖。")
        assertEquals("他把门关上。我的腿一直在抖。", out)
        val out2 = ForumStyleGuard.sanitize("他把绳子收紧。连呼吸都不敢。我咬着下唇。")
        assertEquals("他把绳子收紧。我咬着下唇。", out2)
        val out3 = ForumStyleGuard.sanitize("我站在门边。直到门锁响了我才抬头。膝盖有些发软。")
        assertEquals("我站在门边。膝盖有些发软。", out3)
    }

    @Test
    fun apiParseAppliesGuardAndFallsBackWhenBodyIsAllBanned() {
        val dir = ForumDirection(
            id = "d1", name = "测试方向", level = "standard", reality = "real", weight = 1f, intensity = 3,
            postTypes = ForumKind.entries, tags = listOf("测试"), elements = listOf("元素甲", "元素乙"),
            core = "核心", howTo = listOf("写法"), avoid = listOf("不要"), titles = listOf("标题"),
            hooks = emptyList(), details = emptyList(), afters = emptyList(), questions = emptyList(),
            advices = emptyList(), tasks = emptyList(), replies = emptyList(),
        )
        val body = "他关掉灯，屋里一下暗下来。她站在门口没动，手一直攥着衣角。门外有人走过，脚步声在楼道里停了一下。" +
            "他走过去把门带上，回来按着她的肩让她坐下。我不知道，那一刻我意识到，一切都彻底改变了。"
        val raw = "{\"title\":\"夜里\",\"body\":\"$body\",\"tags\":[\"#日常\"]}"
        val g = ForumApiGenerator.parsePostResponse(raw, dir, ForumKind.DISCUSSION)
        assertNotNull(g)
        assertFalse(g!!.body.contains("彻底改变"))
        assertTrue(g.body.endsWith("让她坐下。"))

        val banned = "{\"title\":\"夜里\",\"body\":\"不知过了多久。从这一刻开始，一切都彻底改变了。\",\"tags\":[\"#日常\"]}"
        assertNull(ForumApiGenerator.parsePostResponse(banned, dir, ForumKind.DISCUSSION))
    }
}
