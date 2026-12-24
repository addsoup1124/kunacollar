package com.local.bambi.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 计划编辑器纯判定逻辑（JVM）：结构变化、空天归一化、拖动落点。 */
class PlanEditorLogicTest {

    private fun track(id: Long, blob: String = "b$id") = ETrack(id, "t$id", "f$id", blob, 10L, 1000L)

    private fun day(id: Long, vararg tracks: ETrack) = EDay(id, "day$id", tracks.toList())

    @Test
    fun structureChanged_detectsDayCountTrackCountAndBlobButNotNamesOrIds() {
        val orig = listOf(day(1, track(1), track(2)), day(2, track(3)))
        assertFalse(PlanEditorLogic.structureChanged(orig, orig))
        // 改名/换 id 不算层级变化
        val renamed = listOf(day(9, track(1).copy(display = "renamed"), track(2)), day(8, track(3).copy(display = "x")))
        assertFalse(PlanEditorLogic.structureChanged(orig, renamed))
        // 天数变化
        assertTrue(PlanEditorLogic.structureChanged(orig, orig.dropLast(1)))
        // 曲目数变化
        assertTrue(PlanEditorLogic.structureChanged(orig, listOf(day(1, track(1)), day(2, track(3)))))
        // blob 替换/重排
        assertTrue(PlanEditorLogic.structureChanged(orig, listOf(day(1, track(1), track(99)), day(2, track(3)))))
        assertTrue(PlanEditorLogic.structureChanged(orig, listOf(day(1, track(2), track(1)), day(2, track(3)))))
    }

    @Test
    fun normalizeDays_removesEmptyDaysButKeepsNonEmptyShape() {
        val d1 = day(1, track(1))
        val empty = day(2)
        val d3 = day(3, track(3))
        assertEquals(listOf(d1, d3), PlanEditorLogic.normalizeDays(listOf(d1, empty, d3)))
        // 只有一天时不动
        assertEquals(listOf(empty), PlanEditorLogic.normalizeDays(listOf(empty)))
        // 全空时保底返回原列表
        assertEquals(listOf(empty, day(4)), PlanEditorLogic.normalizeDays(listOf(empty, day(4))))
    }

    @Test
    fun hintAt_trashWinsOverEverything() {
        val d = DragNode(false, 1, 1, "t1")
        val trash = Rect(0f, 0f, 50f, 50f)
        assertEquals(
            DropHint.Trash,
            PlanEditorLogic.hintAt(d, Offset(10f, 10f), listOf(day(1, track(1))), emptyMap(), emptyMap(), trash),
        )
    }

    @Test
    fun hintAt_trackDrop_detectsBeforeAfterAndSelf() {
        val t1 = track(1)
        val t2 = track(2)
        val days = listOf(day(1, t1, t2))
        val trackRects = mapOf(2L to Rect(0f, 100f, 100f, 140f)) // center y = 120
        val d = DragNode(false, 1, 1, "t1")
        assertEquals(
            DropHint.Track(1L, 2L, after = false),
            PlanEditorLogic.hintAt(d, Offset(50f, 110f), days, trackRects, emptyMap(), null),
        )
        assertEquals(
            DropHint.Track(1L, 2L, after = true),
            PlanEditorLogic.hintAt(d, Offset(50f, 130f), days, trackRects, emptyMap(), null),
        )
        // 拖到自己身上：无落点
        val selfRects = mapOf(1L to Rect(0f, 0f, 100f, 40f))
        assertNull(PlanEditorLogic.hintAt(d, Offset(50f, 20f), days, selfRects, emptyMap(), null))
    }

    @Test
    fun hintAt_dayDrop_andDayEndFallback() {
        val days = listOf(day(1, track(1)), day(2, track(2)))
        val dayRects = mapOf(2L to Rect(0f, 0f, 100f, 200f))
        val dayDrag = DragNode(true, 1, 1, "day1")
        assertEquals(DropHint.Day(2L), PlanEditorLogic.hintAt(dayDrag, Offset(50f, 50f), days, emptyMap(), dayRects, null))
        // 拖到自己的天：null
        val selfDayRects = mapOf(1L to Rect(0f, 0f, 100f, 200f))
        assertNull(PlanEditorLogic.hintAt(dayDrag, Offset(50f, 50f), days, emptyMap(), selfDayRects, null))
        // 曲目拖到某天空白处：DayEnd
        val trackDrag = DragNode(false, 1, 1, "t1")
        assertEquals(DropHint.DayEnd(2L), PlanEditorLogic.hintAt(trackDrag, Offset(50f, 50f), days, emptyMap(), dayRects, null))
        // 什么都没命中
        assertNull(PlanEditorLogic.hintAt(trackDrag, Offset(500f, 500f), days, emptyMap(), dayRects, null))
        assertNull(PlanEditorLogic.hintAt(dayDrag, Offset(500f, 500f), days, emptyMap(), dayRects, null))
    }
}
