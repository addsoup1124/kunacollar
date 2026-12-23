package com.local.bambi.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** PlanLoader 的课程表 JSON 解析（损坏时由 imported() 负责备份+跳过，这里只测纯解析）。 */
class PlanLoaderTest {

    @Test
    fun parse_validPlanReadsDaysAndTracks() {
        val plan = PlanLoader.parse(
            """{"id":"demo","name":"演示","description":"说明","days":[{"dayIndex":1,"title":"第 1 天","tracks":[{"order":1,"display":"开场","file":"a.mp3","blob":"blob-a","size":123,"duration":456}]}]}"""
        )
        assertEquals("demo", plan.id)
        assertEquals("演示", plan.name)
        assertEquals("说明", plan.description)
        assertEquals(1, plan.days.size)
        assertEquals("第 1 天", plan.days[0].title)
        assertEquals(1, plan.days[0].tracks.size)
        val track = plan.days[0].tracks[0]
        assertEquals("开场", track.display)
        assertEquals("blob-a", track.blob)
        assertEquals(456L, track.durationMs)
    }

    @Test
    fun parse_missingDaysYieldsEmptyPlan() {
        val plan = PlanLoader.parse("""{"id":"empty","name":"空课程"}""")
        assertEquals("empty", plan.id)
        assertTrue(plan.days.isEmpty())
    }

    @Test
    fun parse_malformedJsonThrows() {
        var threw = false
        try {
            PlanLoader.parse("{not json")
        } catch (t: Throwable) {
            threw = true
        }
        assertTrue(threw)
    }
}
