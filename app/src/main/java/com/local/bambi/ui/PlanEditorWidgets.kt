package com.local.bambi.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.local.bambi.R

/**
 * 计划编辑器的小组件、数据模型与时长工具（从 PlanEditorScreen.kt 纯搬移）。
 * 主编辑器 [PlanEditorScreen] 仍负责拖拽/保存/弹窗流程；这里只放无状态的展示组件。
 */

// ==========================================================
// 小组件
// ==========================================================

@Composable
internal fun Banner(text: String, bg: Color, fg: Color, icon: Color? = null) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 18.dp, vertical = 4.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(bg)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Box(
                Modifier.size(6.dp).clip(CircleShape).background(icon),
            )
            Spacer(Modifier.width(8.dp))
        }
        Text(text, fontSize = 13.sp, color = fg)
    }
}

/** surfaceVariant 底、16dp 圆角、无描边的输入框（设计稿的输入样式） */
@Composable
internal fun EditorField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    fontSize: Int,
    bold: Boolean,
) {
    BasicTextField(
        value = value,
        onValueChange = onValueChange,
        singleLine = true,
        textStyle = TextStyle(
            fontSize = fontSize.sp,
            fontWeight = if (bold) FontWeight.Medium else FontWeight.Normal,
            color = MaterialTheme.colorScheme.onSurface,
        ),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        decorationBox = { inner ->
            Box {
                if (value.isEmpty()) {
                    Text(
                        placeholder,
                        fontSize = fontSize.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                inner()
            }
        },
    )
}

/** 曲目行：序号 + 名称 + 时长 + 拖拽把手（把手 ≥44dp） */
@Composable
internal fun TrackRow(
    index: Int,
    title: String,
    duration: String,
    dragging: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        shadowElevation = if (dragging) 8.dp else 0.dp,
    ) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(start = 14.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "$index",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.width(20.dp),
            )
            Spacer(Modifier.width(10.dp))
            Text(
                title,
                fontSize = 15.sp,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).clickable { onClick() },
            )
            Text(
                duration,
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(end = 8.dp),
            )
            Box(Modifier.size(44.dp), contentAlignment = Alignment.Center) {
                Text("⠿", fontSize = 18.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/**
 * 底部面板。
 *
 * ⚠️ 别退回 `Dialog` 实现（§12.45）：默认 Dialog 是「居中 + 限宽」，面板会浮在屏幕中间、下沿被裁；
 * 改成 `usePlatformDefaultWidth=false` 之后，edge-to-edge 下底部位置又算不准（「取消」只剩半行）。
 * Material3 的 [ModalBottomSheet] 自己处理安全区、键盘和超高滚动，用它就对了。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SheetPanel(onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        shape = RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp),
        containerColor = MaterialTheme.colorScheme.surface,
        dragHandle = { BottomSheetDefaults.DragHandle() },
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp)
                .padding(bottom = 18.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            content = content,
        )
    }
}

@Composable
internal fun SheetItem(
    text: String,
    enabled: Boolean,
    danger: Boolean = false,
    selected: Boolean = false,
    onClick: () -> Unit,
) {
    Surface(
        onClick = { if (enabled) onClick() },
        shape = RoundedCornerShape(16.dp),
        color = if (selected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Box(
            Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 12.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            Text(
                text,
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                color = when {
                    !enabled -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)
                    danger -> MaterialTheme.colorScheme.error
                    else -> MaterialTheme.colorScheme.onSurface
                },
            )
        }
    }
}

@Composable
internal fun SheetCancel(text: String, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(999.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        modifier = Modifier.fillMaxWidth().height(48.dp),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(text, fontSize = 14.sp, fontWeight = FontWeight.Medium)
        }
    }
}

// 曲目时长：按 blob 读不到就退回空串（编辑器不阻塞在解码上）
internal fun trackDurationText(blob: String): String = ""

internal fun totalDurationText(min: Int): String {
    return when {
        min <= 0 -> ""
        min < 60 -> com.local.bambi.i18n.L.s(R.string.dur_min, min)
        min % 60 == 0 -> com.local.bambi.i18n.L.s(R.string.dur_hour, min / 60)
        else -> com.local.bambi.i18n.L.s(R.string.dur_hour_min, min / 60, min % 60)
    }
}

// ==========================================================
// 数据模型 / 拖拽落点（与旧版一致）
// ==========================================================

internal data class ETrack(
    val id: Long,
    val display: String,
    val file: String,
    val blob: String,
    val size: Long,
    /** 实测时长（毫秒）。0 = 老课程表没存，界面按 blob 现场探一次 */
    val durationMs: Long = 0L,
)

internal data class EDay(val id: Long, val title: String, val tracks: List<ETrack>)

internal data class DragNode(
    val isDay: Boolean,
    val dayId: Long,
    val nodeId: Long,
    val label: String,
)

internal sealed interface DropHint {
    data object Trash : DropHint
    data class Day(val dayId: Long) : DropHint
    data class Track(val dayId: Long, val trackId: Long, val after: Boolean) : DropHint
    data class DayEnd(val dayId: Long) : DropHint
}

/** 毫秒 → "m:ss"；0 显示空串。 */
internal fun formatMs(ms: Long): String {
    if (ms <= 0) return ""
    val total = ms / 1000
    return "%d:%02d".format(total / 60, total % 60)
}

private val durationCache = HashMap<String, Long>()

/**
 * 这一首的实际时长。
 *
 * 课程表里存了就用存的；老课程表（早期版本没存单曲时长）就按 blob 现场读一次并缓存 ——
 * **不拿标称时长顶替**：自定义课程是自己的音频，没有"标称"这回事。
 */
internal fun effectiveDurationMs(ctx: android.content.Context, blob: String, stored: Long): Long {
    if (stored > 0) return stored
    if (blob.isBlank()) return 0
    durationCache[blob]?.let { return it }
    val ms = runCatching {
        val f = com.local.bambi.net.AudioStore.fileOf(blob)
        if (!f.isFile) return@runCatching 0L
        val r = android.media.MediaMetadataRetriever()
        try {
            r.setDataSource(f.absolutePath)
            r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull() ?: 0L
        } finally {
            runCatching { r.release() }
        }
    }.getOrDefault(0L)
    durationCache[blob] = ms
    return ms
}
