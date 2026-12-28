package com.local.bambi.forum

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 模拟 API 返回的验收：
 * 把“程序会拼给模型的 prompt”当输入、把“模型可能返回的 JSON”当输出，
 * 用程序自己的 parsePostResponse / parseReplyResponse 解析，
 * 再确认没被 ForumStyleGuard 删句（删了就说明返回里有禁写句）。
 */
class ForumApiSimulationTest {

    private fun pack(): ForumContentPack {
        val candidates = listOf(
            File("src/main/assets/forum/forum_pack.json"),
            File("app/src/main/assets/forum/forum_pack.json"),
            File("../app/src/main/assets/forum/forum_pack.json"),
        )
        val f = candidates.firstOrNull { it.exists() } ?: error("forum_pack.json not found")
        return ForumContentPackLoader.parse(f.readText(Charsets.UTF_8))
    }

    @Test
    fun simulatedApiPostForListStyleBountyParsesAndPassesGuard() {
        val dir = pack().byId["public_exposure"]!!
        val raw = """{"title":"","body":"1. 晚高峰的便利店门口人很多，我把外套拉链拉到下巴，裙子里面空着，没穿内裤。风从裙摆钻进来，阴唇被吹得发凉，两腿一碰就磨得发麻。\n2. 他让我在货架前站三十秒。我攥着手机，腿根已经湿了，淫水贴着大腿内侧往下淌，裙子贴在阴唇上，每走一步都蹭得发软。\n3. 店员从旁边经过，我低头看商品标签，膝盖夹紧，阴唇一阵阵缩。走到拐角，我扶了一下货架，腿根还在抖。","tags":["#露出","#公共场合","#真空"],"bountyTitle":"真空出门，不穿内裤，在便利店待满十分钟，拍一张照片交上来。"}"""
        val g = ForumApiGenerator.parsePostResponse(raw, dir, ForumKind.BOUNTY)
        assertTrue("API 模拟返回没通过解析", g != null)
        val p = g!!
        assertTrue("title 为空也应该能解析", p.title.isBlank())
        assertEquals(3, p.tags.size)
        assertEquals("真空出门，不穿内裤，在便利店待满十分钟，拍一张照片交上来。", p.bountyTitle)
        assertTrue("正文长度应在 150–300 字，实际 ${p.body.length}", p.body.length in 150..300)
        assertTrue("guard 改动了正文，说明返回里有禁写句", ForumStyleGuard.sanitize(p.body, 1) == p.body)
        assertTrue("悬赏任务说明应与 bountyTitle 同步", p.task != null && p.task!!.instruction == p.bountyTitle)
        // 任务里写的地点和时长要同步到地图用的 task spec
        assertEquals("outdoor", p.task!!.placeMode)
        assertEquals(10, p.task!!.minutes)
        assertEquals("photo", p.task!!.proofKind)
        assertEquals("point", p.task!!.placeType)
        assertEquals(60, p.task!!.radiusM)
        assertTrue("任务文字应通过具体性检查", ForumTaskRules.isConcrete(p.bountyTitle!!))
    }

    @Test
    fun vagueBountyTitleIsRejected() {
        val dir = pack().byId["public_exposure"]!!
        val body = "1. 晚高峰的便利店门口人很多，我把外套拉链拉到下巴，裙子里面空着，没穿内裤。风从裙摆钻进来，阴唇被吹得发凉，两腿一碰就磨得发麻。\n2. 他让我在货架前站三十秒。我攥着手机，腿根已经湿了，淫水贴着大腿内侧往下淌，裙子贴在阴唇上，每走一步都蹭得发软。\n3. 店员从旁边经过，我低头看商品标签，膝盖夹紧，阴唇一阵阵缩。走到拐角，我扶了一下货架，腿根还在抖。"
        val raw = """{"title":"今晚","body":"$body","tags":["#露出"],"bountyTitle":"今晚挑一家晚高峰的便利店，进去待五分钟再出来。"}"""
        assertTrue(
            "只写“出门待五分钟”这种没有具体色情动作的悬赏应被拒（回退本地生成）",
            ForumApiGenerator.parsePostResponse(raw, dir, ForumKind.BOUNTY) == null,
        )
    }

    @Test
    fun simulatedApiReplyParsesAndPassesGuard() {
        val text = "推不动车就先扶着，别硬撑着走。腿软是紧张闹的，站定喘两口气会好一点。回去把湿的那件换了，别闷着。"
        val raw = """{"text":"$text"}"""
        val parsed = ForumApiGenerator.parseReplyResponse(raw)
        assertTrue("回复没通过解析", parsed != null)
        assertTrue("回复长度应在 40–140 字，实际 ${parsed!!.length}", parsed.length in 40..140)
        assertTrue("guard 改动了回复", ForumStyleGuard.sanitize(parsed, 1) == parsed)
        assertEquals(text, parsed)
    }
}
