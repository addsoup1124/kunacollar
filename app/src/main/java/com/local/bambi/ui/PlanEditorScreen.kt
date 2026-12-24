package com.local.bambi.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.local.bambi.BambiApp
import com.local.bambi.R
import com.local.bambi.data.Plan
import com.local.bambi.net.ImportDiag
import com.local.bambi.net.PackImporter
import kotlin.math.roundToInt
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.window.Dialog
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState

/**
 * 导入课程的编辑器 —— 竖向层级树（文件管理器那种缩进）。
 *
 *   ┌ 我的测试                       ✎ ┐
 *   │ 3 天 · 3 首                      │
 *   └──────────────────────────────────┘
 *   │
 *   ├─ DAY 1  Day 01          2 首  ✕ ⠿
 *   │   ├─ ● 01 引入                 ⠿
 *   │   └─ ● 02 加深                 ⠿
 *   │
 *   └─ ＋ 新增一天
 *
 * **拖动是整行跟着手指走**（不是只拖一个小影子）：被拖的那一行实时位移 + 抬起阴影，
 * 同时把落点高亮出来 —— 落在某首曲目上就给那一行描边，落在某天上就整块染色，
 * 松手才知道结果的交互不能要。
 */
@Composable
fun PlanEditorScreen(planId: String, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val app = ctx.applicationContext as BambiApp
    val scope = rememberCoroutineScope()
    val plan: Plan? = app.plans.firstOrNull { it.id == planId }

    if (plan == null) {
        Column(Modifier.padding(20.dp)) {
            Text(stringResource(R.string.ed_missing), fontSize = 14.sp)
            Spacer(Modifier.height(10.dp))
            TextButton(onClick = onBack) { Text(stringResource(R.string.imp_back)) }
        }
        return
    }

    var nextId by remember(plan) { mutableStateOf(1L) }
    fun newId(): Long = nextId++

    val original = remember(plan) {
        plan.days.map { d ->
            EDay(
                id = newId(),
                title = d.title ?: "",
                tracks = d.tracks.map { t -> ETrack(newId(), t.display, t.file, t.blob, t.sizeBytes, t.durationMs) },
            )
        }
    }
    var days by remember(plan) { mutableStateOf(original) }
    var name by remember(plan) { mutableStateOf(plan.name) }
    var desc by remember(plan) { mutableStateOf(plan.description) }
    var saved by remember { mutableStateOf(false) }
    var err by remember { mutableStateOf<String?>(null) }
    var playingWarn by remember { mutableStateOf(false) }
    var confirmDelDay by remember { mutableStateOf<EDay?>(null) }
    // 添加曲目（从手机选 mp3 等音频）的状态
    var addingTracks by remember { mutableStateOf(false) }
    var pickDayId by remember { mutableStateOf<Long?>(null) }
    /** 本次编辑中新写出的 blob；保存后清空，未保存就退出时删掉，避免留垃圾音频 */
    val pendingBlobs = remember { mutableStateListOf<String>() }

    DisposableEffect(Unit) {
        onDispose {
            pendingBlobs.forEach { b ->
                runCatching { com.local.bambi.net.AudioStore.fileOf(b).delete() }
            }
        }
    }

    // 保存中（顶部按钮转圈）＋「载入/上次保存」快照，用来算有没有未保存改动
    var isSaving by remember { mutableStateOf(false) }
    var baseName by remember(plan) { mutableStateOf(plan.name) }
    var baseDesc by remember(plan) { mutableStateOf(plan.description) }
    var baseDays by remember(plan) { mutableStateOf(original) }

    // 拖拽状态：谁在拖、位移多少、当前落点
    var dragNode by remember { mutableStateOf<DragNode?>(null) }
    var dragDelta by remember { mutableStateOf(Offset.Zero) }
    var dropHint by remember { mutableStateOf<DropHint?>(null) }
    var fingerPos by remember { mutableStateOf(Offset.Zero) }

    val trackRects = remember { mutableStateMapOf<Long, Rect>() }
    val dayRects = remember { mutableStateMapOf<Long, Rect>() }
    var trashRect by remember { mutableStateOf<Rect?>(null) }

    fun commitDrop() {
        val d = dragNode ?: return
        val hint = dropHint
        dragNode = null
        dropHint = null
        dragDelta = Offset.Zero
        if (hint == null) return

        when (hint) {
            DropHint.Trash -> {
                if (d.isDay) {
                    val day = days.firstOrNull { it.id == d.dayId } ?: return
                    if (days.size <= 1) err = ctx.getString(R.string.ed_last_day)
                    else confirmDelDay = day
                } else {
                    days = PlanEditorLogic.normalizeDays(
                        days.map { day ->
                            if (day.id == d.dayId) {
                                day.copy(tracks = day.tracks.filterNot { it.id == d.nodeId })
                            } else day
                        },
                    )
                }
            }

            is DropHint.Day -> {
                val moving = days.firstOrNull { it.id == d.dayId } ?: return
                val without = days.filterNot { it.id == d.dayId }
                val at = without.indexOfFirst { it.id == hint.dayId }.coerceAtLeast(0)
                days = without.toMutableList().also { it.add(at, moving) }
            }

            is DropHint.Track -> {
                val moving = days.firstOrNull { it.id == d.dayId }
                    ?.tracks?.firstOrNull { it.id == d.nodeId } ?: return
                if (moving.id == hint.trackId) return
                val without = days.map { day ->
                    if (day.id == d.dayId) {
                        day.copy(tracks = day.tracks.filterNot { it.id == moving.id })
                    } else day
                }
                days = without.map { day ->
                    if (day.id != hint.dayId) day
                    else {
                        val list = day.tracks.toMutableList()
                        val idx = list.indexOfFirst { it.id == hint.trackId }
                        if (idx < 0) list.add(moving) else list.add(if (hint.after) idx + 1 else idx, moving)
                        day.copy(tracks = list)
                    }
                }
            }

            is DropHint.DayEnd -> {
                val moving = days.firstOrNull { it.id == d.dayId }
                    ?.tracks?.firstOrNull { it.id == d.nodeId } ?: return
                val without = days.map { day ->
                    if (day.id == d.dayId) {
                        day.copy(tracks = day.tracks.filterNot { it.id == moving.id })
                    } else day
                }
                days = without.map { day ->
                    if (day.id != hint.dayId) day else day.copy(tracks = day.tracks + moving)
                }
            }
        }
    }

    fun save() {
        if (com.local.bambi.player.PlayerEngine.playingPlanId == planId) {
            playingWarn = true
            return
        }
        if (days.isEmpty() || days.any { it.tracks.isEmpty() }) {
            err = ctx.getString(R.string.ed_empty_day)
            return
        }
        val ok = PackImporter.savePlan(
            ctx = ctx,
            plan = plan,
            name = name.ifBlank { plan.name },
            description = desc,
            days = days.map { d ->
                PackImporter.PlanDay(
                    d.title,
                    d.tracks.map { PackImporter.PlanTrack(it.display, it.file, it.blob, it.size, it.durationMs) },
                )
            },
            clearProgress = PlanEditorLogic.structureChanged(original, days),
        )
        if (ok) {
            saved = true
            err = null
            baseName = name
            baseDesc = desc
            baseDays = days
            // 新加的音频已经写进课程表；加了又删、没被任何一天使用的才清掉
            val used = days.flatMap { d -> d.tracks.map { it.blob } }.toSet()
            pendingBlobs.forEach { b ->
                if (b !in used) runCatching { com.local.bambi.net.AudioStore.fileOf(b).delete() }
            }
            pendingBlobs.clear()
        } else {
            err = ctx.getString(R.string.ed_save_failed)
        }
    }



    // ==========================================================
    // 界面（按 AI Studio 设计稿 CourseEditorScreen.tsx 还原）
    // 层级：课程头卡 → 天卡（22dp / 18dp 内边距 / 天与天 14dp）→ 曲目行（16dp / surfaceVariant / 行间 10dp）
    // ==========================================================

    // 有没有未保存的改动：与「载入/上次保存」的快照比
    val isDirty = name != baseName || desc != baseDesc || days != baseDays
    val canSave = days.isNotEmpty() && days.none { it.tracks.isEmpty() } && !isSaving && !addingTracks
    val hasEmptyDay = days.any { it.tracks.isEmpty() }

    // 单日课程退化成「曲目列表编辑器」：没有天相关的操作
    // 单日课程（一次听完）：没有「天」的层级，加天/拆分/合并都不出现
    val singleDay = plan.singleDay

    var openMenuDayId by remember { mutableStateOf<Long?>(null) }
    var insertingDay by remember { mutableStateOf(false) }
    var splittingDayId by remember { mutableStateOf<Long?>(null) }
    var splitAt by remember { mutableStateOf(1) }
    var editingTrack by remember { mutableStateOf<Pair<Long, Long>?>(null) }
    var moveTrackTo by remember { mutableStateOf<Pair<Long, Long>?>(null) }
    var confirmExit by remember { mutableStateOf(false) }
    var toast by remember { mutableStateOf<String?>(null) }
    val collapsed = remember { mutableStateMapOf<Long, Boolean>() }

    // 保存成功 → 轻提示 1.5s
    LaunchedEffect(saved) {
        if (saved) {
            toast = ctx.getString(R.string.ed_saved)
            delay(1500)
            toast = null
            saved = false
        }
    }

    fun doSave() {
        isSaving = true
        save()
        isSaving = false
    }

    fun requestBack() {
        if (addingTracks) return
        if (isDirty) confirmExit = true else onBack()
    }

    BackHandler { requestBack() }

    // 「添加曲目」：选手机里的音频（可多选），读完直接追加到那一天；保存后生效。
    val addTrackPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        val targetDay = pickDayId
        if (uris.isNotEmpty() && targetDay != null) {
            addingTracks = true
            err = null
            val srcName = runCatching {
                uris.firstOrNull()?.let { PackImporter.displayName(ctx, it) }
            }.getOrNull() ?: "audio"
            scope.launch {
                val result = withContext(Dispatchers.IO) {
                    PackImporter.importAudioTracks(ctx, uris)
                }
                addingTracks = false
                pickDayId = null
                result.onSuccess { res ->
                    if (days.none { it.id == targetDay }) {
                        // 目标天在读取期间没了（理论上不会）→ 回滚新 blob
                        PackImporter.rollback(ctx, res.written)
                        ImportDiag.failed(
                            ctx, "audio", srcName, "editor-add",
                            "target day disappeared while reading",
                        )
                    } else {
                        val fresh = res.tracks.map {
                            ETrack(newId(), it.display, it.file, it.blob, it.sizeBytes, it.durationMs)
                        }
                        days = days.map {
                            if (it.id == targetDay) it.copy(tracks = it.tracks + fresh) else it
                        }
                        pendingBlobs.addAll(res.written)
                        ImportDiag.succeeded(
                            ctx, "audio", srcName,
                            "editor-add tracks=${res.tracks.size} bytes=${res.tracks.sumOf { it.sizeBytes }}",
                        )
                        val msg = ctx.getString(R.string.ed_add_track_added, fresh.size)
                        toast = msg
                        scope.launch {
                            delay(1800)
                            if (toast == msg) toast = null
                        }
                    }
                }.onFailure { t ->
                    ImportDiag.failed(
                        ctx, "audio", srcName, "editor-add",
                        t.message ?: t.javaClass.simpleName, t,
                    )
                    err = ctx.getString(
                        R.string.ed_add_track_failed,
                        t.message ?: t.javaClass.simpleName,
                    )
                }
            }
        } else {
            pickDayId = null
        }
    }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            // ---------- 顶部栏 56dp ----------
            Row(
                Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Surface(
                    shape = CircleShape,
                    color = Color.Transparent,
                    onClick = { requestBack() },
                ) {
                    Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                        Text("‹", fontSize = 24.sp, color = MaterialTheme.colorScheme.onSurface)
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                    Text(
                        stringResource(R.string.ed_title),
                        fontSize = 19.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    if (isDirty) {
                        Spacer(Modifier.width(8.dp))
                        Box(
                            Modifier
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.primary),
                        )
                    }
                }
                // 唯一主动作：保存
                Surface(
                    onClick = { if (canSave) doSave() },
                    shape = RoundedCornerShape(999.dp),
                    color = if (canSave) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.surfaceVariant,
                ) {
                    Box(
                        Modifier.height(40.dp).widthIn(min = 76.dp).padding(horizontal = 16.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (isSaving) {
                            CircularProgressIndicator(
                                Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.onPrimary,
                            )
                        } else {
                            Text(
                                stringResource(R.string.ed_save),
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Medium,
                                color = if (canSave) MaterialTheme.colorScheme.onPrimary
                                else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
                Spacer(Modifier.width(8.dp))
            }

            // ---------- 常驻提示条（不是弹窗）----------
            if (PlanEditorLogic.structureChanged(original, days)) {
                Banner(
                    text = stringResource(R.string.ed_clear_progress_badge),
                    bg = MaterialTheme.colorScheme.primaryContainer,
                    fg = MaterialTheme.colorScheme.onPrimaryContainer,
                    icon = MaterialTheme.colorScheme.primary,
                )
            }
            if (hasEmptyDay) {
                Banner(
                    text = stringResource(R.string.ed_empty_day_blocked),
                    bg = MaterialTheme.colorScheme.surfaceVariant,
                    fg = MaterialTheme.colorScheme.error,
                )
            }

            // ---------- 滚动内容 ----------
            Column(
                Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 18.dp)
                    .padding(bottom = 20.dp + LocalNavInset.current),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                if (err != null) {
                    Surface(
                        Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(22.dp),
                        color = MaterialTheme.colorScheme.surface,
                    ) {
                        Row(
                            Modifier.padding(18.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                err ?: "",
                                fontSize = 14.sp,
                                color = MaterialTheme.colorScheme.error,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }

                // ---------- 课程头卡 ----------
                Surface(
                    Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(22.dp),
                    color = MaterialTheme.colorScheme.surface,
                ) {
                    Column(
                        Modifier.padding(18.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        EditorField(
                            value = name,
                            onValueChange = { name = it },
                            placeholder = stringResource(R.string.ed_name),
                            fontSize = 16,
                            bold = true,
                        )
                        EditorField(
                            value = desc,
                            onValueChange = { desc = it },
                            placeholder = stringResource(R.string.ed_desc_optional),
                            fontSize = 13,
                            bold = false,
                        )
                        // 总时长：优先每首实测时长之和；老课程表没存单曲时长时退回「每天的总和」
                        // （那也是导入时实测出来的，不是包里的标称值）
                        val trackMs = days.sumOf { d -> d.tracks.sumOf { it.durationMs } }
                        val statMin = if (trackMs > 0) {
                            ((trackMs + 59_999L) / 60_000L).toInt()
                        } else {
                            plan.days.sumOf { it.durationMin }
                        }
                        Text(
                            if (statMin > 0) {
                                stringResource(
                                    R.string.ed_stat_line,
                                    days.size,
                                    days.sumOf { it.tracks.size },
                                    totalDurationText(statMin),
                                )
                            } else {
                                stringResource(
                                    R.string.ed_stat_line_nodur,
                                    days.size,
                                    days.sumOf { it.tracks.size },
                                )
                            },
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                // ---------- 天 ----------
                days.forEachIndexed { di, day ->
                    val beingDraggedDay = dragNode?.isDay == true && dragNode?.nodeId == day.id
                    val isDayDropTarget = (dropHint as? DropHint.Day)?.dayId == day.id
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .onGloballyPositioned { c -> dayRects[day.id] = c.boundsInRoot() }
                            .then(
                                if (beingDraggedDay) {
                                    Modifier
                                        .offset {
                                            IntOffset(dragDelta.x.roundToInt(), dragDelta.y.roundToInt())
                                        }
                                        .zIndex(10f)
                                } else if (isDayDropTarget) {
                                    Modifier.border(
                                        1.5.dp,
                                        MaterialTheme.colorScheme.primary,
                                        RoundedCornerShape(22.dp),
                                    )
                                } else Modifier,
                            ),
                        shape = RoundedCornerShape(22.dp),
                        color = MaterialTheme.colorScheme.surface,
                    ) {
                        Column(
                            Modifier.padding(18.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            // 天头
                            Row(
                                Modifier.fillMaxWidth().heightIn(min = 48.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                val isCollapsed = collapsed[day.id] == true
                                Surface(
                                    onClick = { collapsed[day.id] = !isCollapsed },
                                    shape = CircleShape,
                                    color = Color.Transparent,
                                ) {
                                    Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) {
                                        Text(
                                            if (isCollapsed) "▸" else "▾",
                                            fontSize = 14.sp,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                                Column(Modifier.weight(1f)) {
                                    Row(verticalAlignment = Alignment.Bottom) {
                                        Text(
                                            stringResource(R.string.ed_day_n, di + 1),
                                            fontSize = 16.sp,
                                            fontWeight = FontWeight.Medium,
                                        )
                                        Spacer(Modifier.width(8.dp))
                                        // 设计稿：点一下就能给这天起名（标题可空）
                                        BasicTextField(
                                            value = day.title,
                                            onValueChange = { v ->
                                                days = days.map {
                                                    if (it.id == day.id) it.copy(title = v) else it
                                                }
                                            },
                                            singleLine = true,
                                            textStyle = TextStyle(
                                                fontSize = 12.sp,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            ),
                                            modifier = Modifier.weight(1f),
                                            decorationBox = { inner ->
                                                Box {
                                                    if (day.title.isEmpty()) {
                                                        Text(
                                                            stringResource(R.string.ed_tap_to_name),
                                                            fontSize = 12.sp,
                                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                                                .copy(alpha = 0.7f),
                                                        )
                                                    }
                                                    inner()
                                                }
                                            },
                                        )
                                    }
                                }
                                Surface(
                                    onClick = { openMenuDayId = day.id },
                                    shape = CircleShape,
                                    color = Color.Transparent,
                                ) {
                                    Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                                        Text(
                                            "⋮",
                                            fontSize = 18.sp,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                            }

                            if (collapsed[day.id] != true) {
                                // 曲目行
                                day.tracks.forEachIndexed { ti, tr ->
                                    val beingDragged =
                                        dragNode?.isDay == false && dragNode?.nodeId == tr.id
                                    val insertBefore = (dropHint as? DropHint.Track)
                                        ?.let { it.dayId == day.id && it.trackId == tr.id && !it.after } == true
                                    if (insertBefore) {
                                        Box(
                                            Modifier
                                                .fillMaxWidth()
                                                .height(2.dp)
                                                .clip(RoundedCornerShape(999.dp))
                                                .background(MaterialTheme.colorScheme.primary),
                                        )
                                    }
                                    TrackRow(
                                        index = ti + 1,
                                        title = tr.display,
                                        duration = formatMs(remember(tr.blob, tr.durationMs) { effectiveDurationMs(ctx, tr.blob, tr.durationMs) }),
                                        dragging = beingDragged,
                                        modifier = Modifier
                                            .onGloballyPositioned { c -> trackRects[tr.id] = c.boundsInRoot() }
                                            .then(
                                                if (beingDragged) Modifier
                                                    .offset {
                                                        IntOffset(
                                                            dragDelta.x.roundToInt(),
                                                            dragDelta.y.roundToInt(),
                                                        )
                                                    }
                                                    .zIndex(10f) else Modifier,
                                            )
                                            .pointerInput(tr.id, day.id) {
                                                detectDragGesturesAfterLongPress(
                                                    onDragStart = { local ->
                                                        dragNode = DragNode(
                                                            false, day.id, tr.id, tr.display,
                                                        )
                                                        dragDelta = Offset.Zero
                                                        fingerPos =
                                                            (trackRects[tr.id]?.topLeft ?: Offset.Zero) + local
                                                        dropHint = null
                                                    },
                                                    onDrag = { change, delta ->
                                                        change.consume()
                                                        dragDelta += delta
                                                        fingerPos += delta
                                                        dropHint = PlanEditorLogic.hintAt(dragNode!!, fingerPos, days, trackRects, dayRects, trashRect)
                                                    },
                                                    onDragEnd = { commitDrop() },
                                                    onDragCancel = {
                                                        dragNode = null; dropHint = null; dragDelta = Offset.Zero
                                                    },
                                                )
                                            },
                                        onClick = { editingTrack = day.id to tr.id },
                                    )
                                }

                                if (day.tracks.isEmpty()) {
                                    Surface(
                                        Modifier.fillMaxWidth(),
                                        shape = RoundedCornerShape(16.dp),
                                        color = MaterialTheme.colorScheme.surfaceVariant,
                                    ) {
                                        Row(
                                            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            // 顶部常驻提示条已经说了「有空的一天」，
                                            // 卡片里只留一句操作提示，别重复同一句话
                                            Text(
                                                stringResource(R.string.ed_empty_day_hint_short),
                                                fontSize = 12.sp,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                    }
                                }

                                if ((dropHint as? DropHint.DayEnd)?.dayId == day.id) {
                                    Box(
                                        Modifier
                                            .fillMaxWidth()
                                            .height(2.dp)
                                            .clip(RoundedCornerShape(999.dp))
                                            .background(MaterialTheme.colorScheme.primary),
                                    )
                                }

                                // 从手机里选 mp3 等音频，直接追加到这一天（保存后生效）
                                val addBusy = addingTracks && pickDayId == day.id
                                Row(
                                    Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(16.dp))
                                        .clickable(enabled = !addingTracks) {
                                            pickDayId = day.id
                                            addTrackPicker.launch(arrayOf("audio/*"))
                                        }
                                        .padding(vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.Center,
                                ) {
                                    Text(
                                        stringResource(
                                            if (addBusy) R.string.ed_add_track_busy else R.string.ed_add_track
                                        ),
                                        fontSize = 13.sp,
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                }
                            }
                        }
                    }
                }

                // ---------- 加一天 ----------
                if (!singleDay) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .clickable { insertingDay = true }
                            .padding(vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center,
                    ) {
                        Text(
                            stringResource(R.string.ed_add_day),
                            fontSize = 14.sp,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
            }
        }

        // ---------- 拖拽时的垃圾桶（60dp 圆）----------
        if (dragNode != null && !dragNode!!.isDay) {
            val hot = dropHint == DropHint.Trash
            Surface(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 20.dp, bottom = 20.dp + LocalNavInset.current)
                    .size(60.dp)
                    .onGloballyPositioned { trashRect = it.boundsInRoot() },
                shape = CircleShape,
                color = if (hot) MaterialTheme.colorScheme.error
                else MaterialTheme.colorScheme.surfaceVariant,
                shadowElevation = 10.dp,
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Text("🗑", fontSize = 22.sp)
                }
            }
        }

        // ---------- 轻提示 ----------
        toast?.let { msg ->
            Surface(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 28.dp + LocalNavInset.current),
                shape = RoundedCornerShape(999.dp),
                color = MaterialTheme.colorScheme.surfaceVariant,
            ) {
                Text(
                    msg,
                    fontSize = 13.sp,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
        }
    }

    // ================= 底部面板 =================
    // 面板 UI 在 PlanEditorSheets.kt；这里保留各面板的开关状态、days 更新与保存/返回回调。

    // 天的 ⋮ 菜单
    openMenuDayId?.let { dayId ->
        val idx = days.indexOfFirst { it.id == dayId }
        if (idx < 0) {
            openMenuDayId = null
        } else {
            DayMenuSheet(
                days = days,
                idx = idx,
                onDaysChange = { days = it },
                onDismiss = { openMenuDayId = null },
                onSplit = { splittingDayId = it; splitAt = 1 },
                onDelete = { confirmDelDay = it },
            )
        }
    }

    // 新增一天：选择插到哪一天之前（或末尾）
    if (insertingDay) {
        InsertDaySheet(
            days = days,
            allocId = { newId() },
            onDaysChange = { days = it },
            onDismiss = { insertingDay = false },
        )
    }

    // 拆分
    splittingDayId?.let { dayId ->
        val day = days.firstOrNull { it.id == dayId }
        if (day == null) {
            splittingDayId = null
        } else {
            SplitDaySheet(
                days = days,
                day = day,
                splitAt = splitAt,
                onSplitAtChange = { splitAt = it },
                allocId = { newId() },
                onDaysChange = { days = it },
                onDismiss = { splittingDayId = null },
            )
        }
    }

    // 曲目编辑
    editingTrack?.let { (dayId, trId) ->
        val day = days.firstOrNull { it.id == dayId }
        val tr = day?.tracks?.firstOrNull { it.id == trId }
        if (day == null || tr == null) {
            editingTrack = null
        } else {
            EditTrackSheet(
                days = days,
                dayId = dayId,
                trId = trId,
                display = tr.display,
                onDaysChange = { days = it },
                onDismiss = { editingTrack = null },
                onMoveTo = { d, t -> moveTrackTo = d to t },
            )
        }
    }

    // 移到其它天
    moveTrackTo?.let { (dayId, trId) ->
        val day = days.firstOrNull { it.id == dayId }
        val tr = day?.tracks?.firstOrNull { it.id == trId }
        if (day == null || tr == null) {
            moveTrackTo = null
        } else {
            MoveTrackSheet(
                days = days,
                dayId = dayId,
                trId = trId,
                track = tr,
                onDaysChange = { days = it },
                onDismiss = { moveTrackTo = null },
            )
        }
    }

    // 删除一天
    confirmDelDay?.let { day ->
        DeleteDaySheet(
            day = day,
            onConfirm = {
                days = days.filterNot { it.id == day.id }
                confirmDelDay = null
            },
            onDismiss = { confirmDelDay = null },
        )
    }

    // 正在播放
    if (playingWarn) {
        PlayingWarnSheet(
            onDismiss = { playingWarn = false },
            onConfirm = {
                playingWarn = false
                runCatching { com.local.bambi.player.PlayerEngine.stop(false, false) }
                doSave()
            },
        )
    }

    // 未保存就返回
    if (confirmExit) {
        ConfirmExitSheet(
            onDismiss = { confirmExit = false },
            onDiscard = {
                confirmExit = false
                onBack()
            },
        )
    }
}
