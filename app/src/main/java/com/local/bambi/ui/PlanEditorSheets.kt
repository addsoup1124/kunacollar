package com.local.bambi.ui

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.local.bambi.R

/**
 * 计划编辑器的底部面板（天菜单 / 新增一天 / 拆分 / 曲目编辑 / 移到其它天 / 删除确认 / 播放提醒 / 退出确认）。
 * 从 PlanEditorScreen.kt 的末尾整块搬出：面板内部只读写传入的 days 与回调，编辑器的拖拽/保存/状态仍留在
 * PlanEditorScreen.kt。行为、文案与旧版逐行一致。
 */

/** 天的 ⋮ 菜单：上移 / 下移 / 拆分 / 合并到下一天 / 删除。 */
@Composable
internal fun DayMenuSheet(
    days: List<EDay>,
    idx: Int,
    onDaysChange: (List<EDay>) -> Unit,
    onDismiss: () -> Unit,
    onSplit: (Long) -> Unit,
    onDelete: (EDay) -> Unit,
) {
    val day = days[idx]
    SheetPanel(onDismiss = onDismiss) {
        Text(
            stringResource(R.string.ed_day_menu),
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 4.dp, bottom = 6.dp),
        )
        SheetItem(stringResource(R.string.ed_up), idx > 0) {
            onDaysChange(days.toMutableList().also { it.add(idx - 1, it.removeAt(idx)) })
            onDismiss()
        }
        SheetItem(stringResource(R.string.ed_down), idx in 0 until days.lastIndex) {
            onDaysChange(days.toMutableList().also { it.add(idx + 1, it.removeAt(idx)) })
            onDismiss()
        }
        SheetItem(
            stringResource(R.string.ed_split),
            days[idx].tracks.size >= 2,
        ) {
            onSplit(day.id)
            onDismiss()
        }
        SheetItem(
            stringResource(R.string.ed_merge),
            idx < days.lastIndex && days[idx + 1].tracks.isNotEmpty(),
        ) {
            val cur = days[idx]
            val next = days[idx + 1]
            onDaysChange(days.toMutableList().also {
                it[idx] = cur.copy(tracks = cur.tracks + next.tracks)
                it.removeAt(idx + 1)
            })
            onDismiss()
        }
        SheetItem(stringResource(R.string.ed_delete), days.size > 1, danger = true) {
            onDelete(day)
            onDismiss()
        }
        SheetCancel(stringResource(R.string.imp_cancel), onDismiss)
    }
}

/** 新增一天：选择插到哪一天之前（或末尾）。 */
@Composable
internal fun InsertDaySheet(
    days: List<EDay>,
    allocId: () -> Long,
    onDaysChange: (List<EDay>) -> Unit,
    onDismiss: () -> Unit,
) {
    SheetPanel(onDismiss = onDismiss) {
        Text(
            stringResource(R.string.ed_insert_title),
            fontSize = 16.sp,
            fontWeight = FontWeight.Medium,
        )
        Spacer(Modifier.height(4.dp))
        Text(
            stringResource(R.string.ed_insert_hint),
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(8.dp))
        days.indices.forEach { i ->
            SheetItem(
                stringResource(R.string.ed_insert_before, i + 1),
                true,
            ) {
                onDaysChange(days.toMutableList().also { it.add(i, EDay(allocId(), "", emptyList())) })
                onDismiss()
            }
        }
        SheetItem(
            stringResource(R.string.ed_insert_at_end, days.size + 1),
            true,
        ) {
            onDaysChange(days + EDay(allocId(), "", emptyList()))
            onDismiss()
        }
        SheetCancel(stringResource(R.string.imp_cancel), onDismiss)
    }
}

/** 拆分某一天：在指定曲目处切成两天。 */
@Composable
internal fun SplitDaySheet(
    days: List<EDay>,
    day: EDay,
    splitAt: Int,
    onSplitAtChange: (Int) -> Unit,
    allocId: () -> Long,
    onDaysChange: (List<EDay>) -> Unit,
    onDismiss: () -> Unit,
) {
    SheetPanel(onDismiss = onDismiss) {
        Text(
            stringResource(R.string.ed_split_title),
            fontSize = 16.sp,
            fontWeight = FontWeight.Medium,
        )
        Spacer(Modifier.height(4.dp))
        Text(
            stringResource(R.string.ed_split_hint),
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(10.dp))
        (1 until day.tracks.size).forEach { cut ->
            SheetItem(
                stringResource(R.string.ed_split_at, cut + 1),
                true,
                selected = splitAt == cut,
            ) { onSplitAtChange(cut) }
        }
        Spacer(Modifier.height(8.dp))
        Button(
            onClick = {
                val head = day.copy(tracks = day.tracks.take(splitAt))
                val tail = EDay(allocId(), "", day.tracks.drop(splitAt))
                onDaysChange(days.toMutableList().also {
                    val at = it.indexOfFirst { d -> d.id == day.id }
                    it[at] = head
                    it.add(at + 1, tail)
                })
                onDismiss()
            },
            modifier = Modifier.fillMaxWidth().height(50.dp),
            shape = RoundedCornerShape(999.dp),
        ) { Text(stringResource(R.string.ed_split)) }
        SheetCancel(stringResource(R.string.imp_cancel), onDismiss)
    }
}

/** 曲目编辑：改名 / 移到其它天 / 删除。 */
@Composable
internal fun EditTrackSheet(
    days: List<EDay>,
    dayId: Long,
    trId: Long,
    display: String,
    onDaysChange: (List<EDay>) -> Unit,
    onDismiss: () -> Unit,
    onMoveTo: (Long, Long) -> Unit,
) {
    var tmp by remember(trId) { mutableStateOf(display) }
    SheetPanel(onDismiss = onDismiss) {
        Text(
            stringResource(R.string.ed_track_name),
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(6.dp))
        EditorField(
            value = tmp,
            onValueChange = { tmp = it },
            placeholder = stringResource(R.string.ed_track_name),
            fontSize = 15,
            bold = false,
        )
        Spacer(Modifier.height(10.dp))
        SheetItem(stringResource(R.string.ed_rename_apply), true) {
            onDaysChange(days.map { d ->
                if (d.id != dayId) d else d.copy(
                    tracks = d.tracks.map {
                        if (it.id == trId) it.copy(display = tmp.trim()) else it
                    },
                )
            })
            onDismiss()
        }
        if (days.size > 1) {
            SheetItem(stringResource(R.string.ed_move_to), true) {
                onMoveTo(dayId, trId)
                onDismiss()
            }
        }
        SheetItem(
            stringResource(R.string.ed_delete_track),
            true,
            danger = true,
        ) {
            onDaysChange(days.map { d ->
                if (d.id != dayId) d
                else d.copy(tracks = d.tracks.filterNot { it.id == trId })
            })
            onDismiss()
        }
        SheetCancel(stringResource(R.string.imp_cancel), onDismiss)
    }
}

/** 把某首曲目移到其它天。 */
@Composable
internal fun MoveTrackSheet(
    days: List<EDay>,
    dayId: Long,
    trId: Long,
    track: ETrack,
    onDaysChange: (List<EDay>) -> Unit,
    onDismiss: () -> Unit,
) {
    SheetPanel(onDismiss = onDismiss) {
        Text(
            stringResource(R.string.ed_move_to_title),
            fontSize = 16.sp,
            fontWeight = FontWeight.Medium,
        )
        Spacer(Modifier.height(8.dp))
        days.filter { it.id != dayId }.forEachIndexed { i, target ->
            SheetItem(
                stringResource(R.string.ed_day_n, days.indexOfFirst { it.id == target.id } + 1),
                true,
            ) {
                onDaysChange(days.map { d ->
                    when {
                        d.id == dayId -> d.copy(tracks = d.tracks.filterNot { it.id == trId })
                        d.id == target.id -> d.copy(tracks = d.tracks + track)
                        else -> d
                    }
                })
                onDismiss()
            }
        }
        SheetCancel(stringResource(R.string.imp_cancel), onDismiss)
    }
}

/** 删除一天前的确认面板。 */
@Composable
internal fun DeleteDaySheet(
    day: EDay,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    SheetPanel(onDismiss = onDismiss) {
        Text(
            stringResource(R.string.ed_del_day_title),
            fontSize = 16.sp,
            fontWeight = FontWeight.Medium,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            stringResource(R.string.ed_del_day_body, day.tracks.size),
            fontSize = 13.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(10.dp))
        Button(
            onClick = onConfirm,
            modifier = Modifier.fillMaxWidth().height(50.dp),
            shape = RoundedCornerShape(999.dp),
        ) { Text(stringResource(R.string.ed_delete)) }
        SheetCancel(stringResource(R.string.imp_cancel), onDismiss)
    }
}

/** 正在播放时的保存确认面板。 */
@Composable
internal fun PlayingWarnSheet(
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    SheetPanel(onDismiss = onDismiss) {
        Text(
            stringResource(R.string.ed_playing),
            fontSize = 16.sp,
            fontWeight = FontWeight.Medium,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            stringResource(R.string.ed_playing_hint),
            fontSize = 13.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(10.dp))
        Button(
            onClick = onConfirm,
            modifier = Modifier.fillMaxWidth().height(50.dp),
            shape = RoundedCornerShape(999.dp),
        ) { Text(stringResource(R.string.ed_stop_and_save)) }
        SheetCancel(stringResource(R.string.imp_cancel), onDismiss)
    }
}

/** 未保存就返回时的确认面板。 */
@Composable
internal fun ConfirmExitSheet(
    onDismiss: () -> Unit,
    onDiscard: () -> Unit,
) {
    SheetPanel(onDismiss = onDismiss) {
        Text(
            stringResource(R.string.ed_unsaved_title),
            fontSize = 16.sp,
            fontWeight = FontWeight.Medium,
        )
        Spacer(Modifier.height(10.dp))
        Button(
            onClick = onDiscard,
            modifier = Modifier.fillMaxWidth().height(50.dp),
            shape = RoundedCornerShape(999.dp),
        ) { Text(stringResource(R.string.ed_discard)) }
        SheetCancel(stringResource(R.string.ed_keep_editing), onDismiss)
    }
}
