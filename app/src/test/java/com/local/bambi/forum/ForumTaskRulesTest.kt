package com.local.bambi.forum

import com.local.bambi.map.PoiCategory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ForumTaskRulesTest {
    @Test
    fun vagueTaskIsRejectedAndConcreteTaskIsAccepted() {
        assertFalse(ForumTaskRules.isConcrete("今晚挑一家晚高峰的便利店，进去待五分钟再出来。"))
        assertFalse(ForumTaskRules.isConcrete("记录一下今天的感受，写完就睡。"))
        assertTrue(ForumTaskRules.isConcrete("真空出门，不穿内裤，在便利店待满十分钟再回来。"))
        assertTrue(ForumTaskRules.isConcrete("把跳蛋塞进小穴开最低档，在超市货架间走十分钟。"))
        assertTrue(ForumTaskRules.isConcrete("写一段触手性幻想，开头注明是梦。"))
    }

    @Test
    fun outdoorInferenceFollowsTextNotOnlyDirection() {
        assertTrue(ForumTaskRules.inferOutdoor("真空出门，不穿内裤，在便利店待满十分钟再回来。", "public_exposure"))
        assertFalse(ForumTaskRules.inferOutdoor("在家用假阳具缓慢抽插十次就停。", "public_exposure"))
        assertFalse(ForumTaskRules.inferOutdoor("写一段触手缠住后颈的幻想。", "fantasy_tentacle"))
        assertFalse(ForumTaskRules.inferOutdoor("出门前让他帮你理好衣领。", "daily_romance"))
    }

    @Test
    fun minutesAreExtractedFromText() {
        assertEquals(10, ForumTaskRules.minutesFromText("在便利店待满十分钟再回来。"))
        assertEquals(30, ForumTaskRules.minutesFromText("最低档开 30分钟"))
        assertEquals(30, ForumTaskRules.minutesFromText("坐半小时"))
        assertEquals(3, ForumTaskRules.minutesFromText("坐三分钟"))
        assertEquals(25, ForumTaskRules.minutesFromText("二十五分钟后结束"))
        assertNull(ForumTaskRules.minutesFromText("把钥匙保管一整天"))
    }

    @Test
    fun outdoorInferenceDoesNotMistakeChairOrAmbientWords() {
        // “公园长椅上”不能被“椅上/椅子上”判成室内；“只听外面的声音”也不该算户外。
        assertTrue(ForumTaskRules.inferOutdoor("晚上在公园长椅上坐十分钟，拍一张照片交上来。", "public_exposure"))
        assertFalse(ForumTaskRules.inferOutdoor("蒙上眼五分钟，只听自己的呼吸和外面的声音。", "group_relations"))
        assertFalse(ForumTaskRules.inferOutdoor("在房间的椅子上坐五分钟。", "daily_romance"))
        assertTrue(ForumTaskRules.inferOutdoor("不穿内裤去楼下走一圈。", "public_exposure"))
    }

    @Test
    fun minutesUseFirstDurationInMultiStepTask() {
        // 总时长写在前面的多步骤任务：不能被步骤里的小时长（30 分钟 / 30 秒）顶掉。
        assertEquals(10, ForumTaskRules.minutesFromText("憋尿十分钟：①喝水；②等 30 分钟；③憋满 10 分钟再释放。"))
        assertEquals(15, ForumTaskRules.minutesFromText("去人多的地方逛十五分钟，中间站 20 秒。"))
        assertNull(ForumTaskRules.minutesFromText("把钥匙交给他保管一整天"))
    }

    @Test
    fun proofKindIsInferredFromWordingAndDirection() {
        // 所有任务凭证统一为照片：文字里写“视频/写出来”也不改凭证类型（对话模型只看图）。
        assertEquals("photo", ForumTaskRules.inferProofKind("真空出门，不穿内裤，在便利店逛十分钟，拍一张照片交上来。", "public_exposure"))
        assertEquals("photo", ForumTaskRules.inferProofKind("戴上乳夹十分钟，录一段视频交上来。", "bondage_gear"))
        assertEquals("photo", ForumTaskRules.inferProofKind("写一段触手性幻想，开头注明是梦。", "fantasy_tentacle"))
        assertEquals("photo", ForumTaskRules.inferProofKind("写一段自己昨晚自慰的经过发出来。", "community_life"))
    }

    @Test
    fun placeTypeSeparatesPointAndArea() {
        assertEquals("point", ForumTaskRules.inferPlaceType("真空出门，不穿内裤，在便利店待满十分钟，拍一张照片交上来。", "public_exposure"))
        assertEquals("area", ForumTaskRules.inferPlaceType("真空穿短裙去人多的地方逛十五分钟，拍一张照片交上来。", "public_exposure"))
        assertEquals("area", ForumTaskRules.inferPlaceType("不穿内裤穿长裙去楼下走一圈，录一段视频交上来。", "public_exposure"))
        assertEquals("none", ForumTaskRules.inferPlaceType("戴上口球十分钟，录一段视频交上来。", "bondage_gear"))
        assertEquals(60, ForumTaskRules.radiusFor("point"))
        assertEquals(200, ForumTaskRules.radiusFor("area"))
        assertEquals(0, ForumTaskRules.radiusFor("none"))
    }

    @Test
    fun poiCategoriesFollowVenueWordsInTaskText() {
        assertEquals(
            listOf(PoiCategory.CONVENIENCE.id),
            ForumTaskRules.inferPoiCategories("在便利店门口待十分钟，拍一张照片交上来。", "public_exposure"),
        )
        assertTrue(PoiCategory.PARK.id in ForumTaskRules.inferPoiCategories("在公园长椅上坐着，拍一张照片交上来。", "public_exposure"))
        // 室内任务没有户外地点词 → 空列表（由地图层判断 indoor，不落地图点）
        assertTrue(ForumTaskRules.inferPoiCategories("在家戴上口球十分钟，拍一张照片交上来。", "bondage_gear").isEmpty())
    }
}
