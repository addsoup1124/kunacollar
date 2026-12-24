package com.local.bambi.net

import org.junit.Assert.assertEquals
import org.junit.Test

/** PackTemplates 自动模板识别（纯逻辑 JVM）。 */
class PackTemplatesTest {

    @Test
    fun manifestAlwaysWins() {
        assertEquals(PackImporter.Template.MANIFEST, PackTemplates.inferTemplate(listOf("a.mp3"), true))
        assertEquals(PackImporter.Template.MANIFEST, PackTemplates.inferTemplate(emptyList(), true))
    }

    @Test
    fun nestedAudioAfterWrapperStrippingIsMultiDay() {
        val names = listOf("course/day1/01.mp3", "course/day1/02.mp3", "course/day2/01.mp3")
        assertEquals(PackImporter.Template.MULTI_DAY, PackTemplates.inferTemplate(names, false))
        // 单层目录 + 音频平铺：这一层就是「天」，按 MULTI_DAY（而不是误当包装剥掉）
        val flatWrapped = listOf("course/01.mp3", "course/02.mp3")
        assertEquals(PackImporter.Template.MULTI_DAY, PackTemplates.inferTemplate(flatWrapped, false))
    }

    @Test
    fun flatEpisodesMajorityBecomesOneAudioPerDay() {
        assertEquals(
            PackImporter.Template.ONE_AUDIO_PER_DAY,
            PackTemplates.inferTemplate(listOf("EP01.mp3", "第2集.mp3", "S01E03.mp3"), false),
        )
        assertEquals(
            PackImporter.Template.ONE_AUDIO_PER_DAY,
            PackTemplates.inferTemplate(listOf("01 - intro.mp3", "02 - deep.mp3", "notes.mp3"), false),
        )
    }

    @Test
    fun tooFewOrMostlyNonEpisodeIsSingleDay() {
        assertEquals(PackImporter.Template.SINGLE_DAY, PackTemplates.inferTemplate(listOf("EP01.mp3", "EP02.mp3"), false))
        assertEquals(
            PackImporter.Template.SINGLE_DAY,
            PackTemplates.inferTemplate(listOf("EP01.mp3", "relax.mp3", "sleep.mp3"), false),
        )
        assertEquals(PackImporter.Template.SINGLE_DAY, PackTemplates.inferTemplate(emptyList(), false))
    }

    @Test
    fun wrappersUpToEightLevelsAreStripped() {
        val deep = "a/b/c/d/e/f/g/h/i/day1/01.mp3"
        // 9 层以上仍可能是 MULTI_DAY；至少不崩溃
        assertEquals(PackImporter.Template.MULTI_DAY, PackTemplates.inferTemplate(listOf(deep), false))
    }
}
