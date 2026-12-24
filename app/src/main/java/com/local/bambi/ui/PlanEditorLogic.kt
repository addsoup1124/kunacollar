package com.local.bambi.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect

/**
 * 计划编辑器的纯判定逻辑（从 PlanEditorScreen.kt 主 Composable 拆出，行为不变）：
 * 结构是否改动、空天归一化、拖动落点提示。状态持有仍在 PlanEditorScreen。
 */
internal object PlanEditorLogic {

    /** 与初始快照比：天数、每天曲目数或任意曲目 blob 变了才算层级改动（改名不算）。 */
    fun structureChanged(original: List<EDay>, days: List<EDay>): Boolean {
        if (days.size != original.size) return true
        for (i in original.indices) {
            val a = original[i].tracks
            val b = days[i].tracks
            if (a.size != b.size) return true
            for (j in a.indices) if (a[j].blob != b[j].blob) return true
        }
        return false
    }

    /** 多于一天时去掉空天（全空则保持原样，避免把唯一/全部内容抹掉）。 */
    fun normalizeDays(list: List<EDay>): List<EDay> {
        if (list.size <= 1) return list
        val kept = list.filter { it.tracks.isNotEmpty() }
        return kept.ifEmpty { list }
    }

    /** 拖动过程中实时算落点：手指在哪一行上，就提示会插到哪儿。 */
    fun hintAt(
        d: DragNode,
        pos: Offset,
        days: List<EDay>,
        trackRects: Map<Long, Rect>,
        dayRects: Map<Long, Rect>,
        trashRect: Rect?,
    ): DropHint? {
        if (trashRect?.contains(pos) == true) return DropHint.Trash

        val hitTrack = days.asSequence()
            .flatMap { day -> day.tracks.asSequence().map { tr -> day to tr } }
            .firstOrNull { (_, tr) -> trackRects[tr.id]?.contains(pos) == true }
        val hitDay = days.firstOrNull { dayRects[it.id]?.contains(pos) == true }

        return if (d.isDay) {
            val target = hitDay ?: hitTrack?.first ?: return null
            if (target.id == d.dayId) null else DropHint.Day(target.id)
        } else {
            if (hitTrack != null) {
                val (day, tr) = hitTrack
                if (tr.id == d.nodeId) null
                else {
                    val after = trackRects[tr.id]?.let { pos.y > it.center.y } == true
                    DropHint.Track(day.id, tr.id, after)
                }
            } else if (hitDay != null) {
                DropHint.DayEnd(hitDay.id)
            } else null
        }
    }
}
