package com.local.bambi.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.local.bambi.R
import com.local.bambi.data.CourseRepository
import com.local.bambi.data.UiPrefs
import com.local.bambi.immersive.ImmersivePrefs
import com.local.bambi.immersive.LockTerm
import com.local.bambi.data.Day
import com.local.bambi.data.Plan
import com.local.bambi.lock.ChastityEngine
import com.local.bambi.net.AudioStore
import com.local.bambi.player.ListenLedger
import com.local.bambi.player.PlayerState

private enum class DayState { DONE, DUE, OPEN, LOCKED, MISSING, NEXT }

@Composable
fun PlanScreen(
    plan: Plan,
    allPlans: List<Plan>,
    onSwitchPlan: (String) -> Unit,
    course: CourseRepository,
    chastity: ChastityEngine,
    playerState: PlayerState,
    onPlayTrack: (Day, Int) -> Unit,
    onOpenDay: (Day) -> Unit,
    onOpenPlayer: () -> Unit,
    onNeedPermission: (com.local.bambi.perm.PermNeed) -> Unit,
    onOpenIntro: () -> Unit,
    /** 没有音频时的入口：跳到设置的「资源管理」页（导入音频包 / 壁纸包都在那）。 */
    onOpenResources: () -> Unit,
    /** 没有音频时的主按钮：直接进导入流程（拉起系统选择器）。 */
    onOpenImport: () -> Unit,
) {
    val availableDays = remember(plan) { plan.availableDays.map { it.dayIndex } }
    // 「这套课的音频齐了没有」只看这一件事：它的每个 blob 在本地都找得到。
    //   · 完整包：blob 全在 assets 里 → AudioStore.ready() 恒 true
    //   · 瘦包 + 已导入官方包：imported 的课程表覆盖了内置 id，track 指向
    //     filesDir/blobs 里真实存在的文件 → missingTracks == 0
    //   · 都没导：missingTracks > 0 → 显示导入引导
    val audioReady = AudioStore.hasBundled || AudioStore.missingTracks(plan) == 0
    val round = course.round
    val completed = availableDays.count { course.isDayCompleted(it) }
    val dueDay = course.firstIncomplete(availableDays)
    val streak = course.streak()
    val todayChecked = course.todayCheckedIn()
    val finished = course.isRoundComplete(availableDays)
    // 今天已打卡时，大卡片留在今天打卡的那一天，不再跳到 firstIncomplete（下一天）。
    // 下一天只在天格里以虚线 NEXT 出现。
    val todayCheckedDay = if (todayChecked) {
        course.checkIns()
            .filter { it.epochDay == com.local.bambi.data.LocalDay.today() && it.round == round }
            .maxByOrNull { it.at }?.dayIndex
    } else null

    Column(Modifier.fillMaxSize()) {
        // 页头：课程名 + 课程切换 + 一行状态 + 细进度条。
        // 外层 Scaffold 已吃掉状态栏内边距，这里不再套 Scaffold。
        // 零课程（还没导入资源包）：不显示课程名/切换器/进度条，整页只留导入引导
        if (plan.id.isNotBlank()) Column(Modifier.padding(start = 20.dp, end = 20.dp, top = 12.dp)) {
            // 标题 + 右上角的介绍入口。
            // 问号用主色的淡底圆钮，跟主题是一套的，不至于像外挂上去的。
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    plan.name,
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.weight(1f),
                )
                // 问号只在**官方课程**上出现：它的内容是写死的官方说明（20 天 / 9 日），
                // 拿它解释用户自己导入的课程是错的（2026-12-13）。
                if (plan.id in com.local.bambi.ui.OFFICIAL_INTRO_PLAN_IDS) {
                    Surface(
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.primary.copy(alpha = 0.12f),
                        onClick = onOpenIntro,
                    ) {
                        Box(
                            Modifier.size(36.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                "?",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                }
            }

            // 切换器只列「有音频」的课程：删掉资源包之后那套课程不该还挂在首页上
            // （2026-12-13 用户实测反馈）。全都缺音频时退回列全部，否则首页会一片空白、连导入入口都没有。
            val usablePlans = remember(allPlans, plan.id) {
                val ready = allPlans.filter { p ->
                    AudioStore.hasBundled || AudioStore.missingTracks(p) == 0
                }
                ready.ifEmpty { allPlans }
            }
            if (usablePlans.size > 1) {
                Spacer(Modifier.height(10.dp))
                PlanSwitcher(
                    plans = usablePlans,
                    activeId = plan.id,
                    onSelect = onSwitchPlan,
                )
            }

            Spacer(Modifier.height(10.dp))
            Text(
                when {
                    availableDays.isEmpty() -> stringResource(R.string.plan_no_audio)
                    // 单日导入课程没有“轮次”概念：只显示今天听没听
                    plan.singleDay -> if (completed > 0) {
                        stringResource(R.string.plan_single_done)
                    } else {
                        stringResource(R.string.plan_single_todo)
                    }
                    else -> stringResource(
                        R.string.plan_round_stats, round, completed, availableDays.size, streak
                    )
                },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (UiPrefs.showUsedTotal) {
                Spacer(Modifier.height(4.dp))
                Text(
                    stringResource(R.string.plan_used_total, fmtListen(ListenLedger.totalMs())),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(10.dp))
            ThinProgress(
                fraction = if (availableDays.isNotEmpty()) completed.toFloat() / availableDays.size else 0f
            )

        }

        // 这套课程还没有音频（没导入资源包 / 删掉了资源包）：
        // 页面中间放导入卡，不要把一张小卡贴在顶部、下面留一大片空白。
        if (availableDays.isEmpty() || !audioReady) {
            Box(
                Modifier
                    .fillMaxSize()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 40.dp + LocalNavInset.current),
                contentAlignment = Alignment.Center,
            ) {
                AudioImportCard(onImport = onOpenImport, onResources = onOpenResources)
            }
            return@Column
        }

        LazyVerticalGrid(
            columns = GridCells.Fixed(3),
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                // 列表区（「今日该听」那块大卡就在列表第一项）的顶部留白。
                // 这块空间只在滚到顶部时看得见：滚动后内容会一直滑到进度条下面，没有间隙。
                // 18 -> 16 -> 14dp（用户觉得"稍微大了一点"，再收 2dp）。其它间距不动。
                start = 20.dp, end = 20.dp, top = 14.dp,
                bottom = 20.dp + LocalNavInset.current,
            ),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (!finished) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    val cardDay = if (todayChecked) (todayCheckedDay ?: dueDay) else dueDay
                    val due = plan.days.firstOrNull { it.dayIndex == cardDay }
                        ?: plan.availableDays.lastOrNull()
                    if (due != null) {
                        TodayCard(
                            day = due,
                            todayChecked = todayChecked,
                            onStart = { onPlayTrack(due, 0) },
                        )
                    }
                }
            } else {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    AppCard {
                        Text(
                            stringResource(R.string.plan_round_done, round),
                            style = MaterialTheme.typography.titleSmall,
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            stringResource(R.string.plan_round_done_hint),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            if (playerState.current != null) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    NowPlayingBar(playerState, onOpenPlayer)
                }
            }

            item(span = { GridItemSpan(maxLineSpan) }) {
                if (plan.singleDay) {
                    SectionHeader(stringResource(R.string.plan_tracks))
                } else {
                    SectionHeader(stringResource(R.string.plan_all_days, plan.days.size))
                }
            }

            // 接管档（约束/支配）**不提供"点天数看曲目列表"**：这两天只让人走
            // "今天该听"那条线，自己挑天挑歌是沉浸档的事。不给引导文案，保持页面干净。
            val browseDays = !ImmersivePrefs.playbackLocked

            if (plan.singleDay) {
                // 单日课程：不摆“全部 N 天”的天格，直接把这一天的曲目列出来
                val only = plan.days.firstOrNull()
                val canBrowse = browseDays && only != null
                items(only?.tracks?.size ?: 0) { idx ->
                    val tr = only?.tracks?.getOrNull(idx)
                    if (tr != null) {
                        Row(
                            Modifier.fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(MaterialTheme.colorScheme.surface)
                                .clickable(enabled = canBrowse) { onPlayTrack(only, idx) }
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                "${idx + 1}",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(Modifier.width(10.dp))
                            Text(tr.display, style = MaterialTheme.typography.bodyMedium, maxLines = 1)
                        }
                    }
                }
            } else {
            items(plan.days, key = { it.dayIndex }) { day ->
                val s = stateOf(day, course, availableDays, dueDay)
                // 锁头照旧显示（stateOf 用 isUnlocked 判）；
                // 沉浸档里通关过之后锁住的天也能点开 —— 能听，只是不打卡。
                // 约束/支配档里天格本来不可点（不让人自己挑天挑歌），但今天已打卡后
                // 虚线 NEXT 那格是唯一的提前听入口：单独放行，点了直接播那一天（不展开曲目列表）。
                val directEarlyPlay = !browseDays && s == DayState.NEXT &&
                    course.canPlay(day.dayIndex, availableDays)
                val canOpen = (browseDays || directEarlyPlay) && s != DayState.MISSING &&
                    course.canPlay(day.dayIndex, availableDays)
                DayTile(day, s, canOpen) {
                    if (directEarlyPlay) onPlayTrack(day, 0) else onOpenDay(day)
                }
            }
            }
        }
    }
}

private fun stateOf(
    day: Day,
    course: CourseRepository,
    availableDays: List<Int>,
    dueDay: Int?,
): DayState = when {
    !day.available -> DayState.MISSING
    course.isDayCompleted(day.dayIndex) -> DayState.DONE
    !course.isUnlocked(day.dayIndex, availableDays) -> DayState.LOCKED
    // 今天已打卡、当天不能再打卡时，下一个该听的天只标成 NEXT（虚线）：
    // 可以点进去听，但红色 DUE 只留给今天真正能打卡的那一天。
    day.dayIndex == dueDay ->
        if (course.canCheckIn(day.dayIndex, availableDays)) DayState.DUE else DayState.NEXT
    else -> DayState.OPEN
}

/** 今天该听哪天。整屏只有这一块用主色系填充，作为视觉落点。 */
@Composable
private fun TodayCard(day: Day, todayChecked: Boolean, onStart: () -> Unit) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    // 锁打卡：音频听完但还没验证时，这张卡要告诉玩家"还差什么才打卡"
    val lockPending = remember(day.dayIndex, todayChecked) {
        com.local.bambi.lock.LockVerify.pending(ctx)?.takeIf { it.day == day.dayIndex }
    }
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(22.dp),
        color = MaterialTheme.colorScheme.primaryContainer,
    ) {
        Column(Modifier.padding(20.dp)) {
            Text(
                stringResource(R.string.plan_today),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.7f),
            )
            Spacer(Modifier.height(2.dp))
            Row(verticalAlignment = Alignment.Bottom) {
                Text(
                    "DAY ${day.dayIndex}",
                    style = MaterialTheme.typography.displaySmall,
                    color = MaterialTheme.colorScheme.primary,
                )
                if (day.title.isNotBlank()) {
                    Spacer(Modifier.width(9.dp))
                    Text(
                        day.title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f),
                        modifier = Modifier.padding(bottom = 8.dp),
                    )
                }
            }
            Spacer(Modifier.height(5.dp))
            Text(
                listOfNotNull(
                    stringResource(R.string.plan_track_count, day.trackCount)
                        .takeIf { day.trackCount > 0 },
                    dayDurationText(day.durationMin).takeIf { it.isNotBlank() },
                    stringResource(
                        if (todayChecked) R.string.plan_checked else R.string.plan_unchecked
                    ),
                ).joinToString(" · "),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.7f),
            )
            if (lockPending != null) {
                Spacer(Modifier.height(6.dp))
                Text(
                    stringResource(R.string.plan_need_lock),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            Spacer(Modifier.height(16.dp))
            Button(
                onClick = onStart,
                modifier = Modifier.fillMaxWidth().height(50.dp),
                shape = RoundedCornerShape(999.dp),
            ) {
                Text(
                    stringResource(R.string.plan_start_today),
                    style = MaterialTheme.typography.labelLarge,
                )
            }
        }
    }
}

/**
 * 四种状态的区分靠「饱和度梯度」而不是靠描边：
 *   今日    实心主色 + 白字       —— 最重，这是你现在要做的事
 *   已完成  淡粉底 + 主色 + 对勾   —— 次重，做过的好事，给正反馈
 *   可听    白底 + 极淡描边        —— 中性，随时可点
 *   锁定    灰粉底 + 弱化文字 + 锁 —— 最轻，且不可点
 */
private data class TileStyle(
    val bg: androidx.compose.ui.graphics.Color,
    val border: androidx.compose.ui.graphics.Color?,
    val fg: androidx.compose.ui.graphics.Color,
    val icon: Int,
    val clickable: Boolean,
    val dashed: Boolean = false,
)

@Composable
private fun tileStyle(state: DayState): TileStyle {
    val c = MaterialTheme.colorScheme
    return when (state) {
        DayState.DUE -> TileStyle(
            bg = c.primary,
            border = null,
            fg = c.onPrimary,
            icon = R.drawable.ic_play,
            clickable = true,
        )
        DayState.DONE -> TileStyle(
            bg = c.primaryContainer,
            border = null,
            fg = c.primary,
            icon = R.drawable.ic_check,
            clickable = true,
        )
        DayState.OPEN -> TileStyle(
            bg = c.surface,
            border = c.outlineVariant,
            fg = c.onSurface,
            icon = 0,
            clickable = true,
        )
        DayState.LOCKED -> TileStyle(
            bg = c.surfaceVariant,
            border = null,
            fg = c.onSurfaceVariant.copy(alpha = 0.5f),
            icon = R.drawable.ic_tab_lock,
            clickable = false,
        )
        DayState.MISSING -> TileStyle(
            bg = c.surfaceVariant.copy(alpha = 0.55f),
            border = null,
            fg = c.onSurfaceVariant.copy(alpha = 0.35f),
            icon = 0,
            clickable = false,
        )
        // 明天（今天已打卡，只能提前听、不能打卡）：白底 + 主色虚线，区别于实心红的 DUE。
        DayState.NEXT -> TileStyle(
            bg = c.surface,
            border = c.primary,
            fg = c.primary,
            icon = R.drawable.ic_play,
            clickable = true,
            dashed = true,
        )
    }
}

@Composable
private fun DayTile(day: Day, state: DayState, canOpen: Boolean, onClick: () -> Unit) {
    val st = tileStyle(state)
    val interaction = remember { MutableInteractionSource() }

    var m = Modifier
        .aspectRatio(1.1f)
        .clip(RoundedCornerShape(18.dp))
    // 能不能点由 canOpen 说了算，不再是"外观是不是锁头"。
    // 通关之后的课程模式里，锁头格也能点进去听。
    if (canOpen) {
        m = m.clickable(
            interactionSource = interaction,
            indication = ripple(color = st.fg),
            onClick = onClick,
        )
    }

    Surface(
        modifier = m,
        shape = RoundedCornerShape(18.dp),
        color = st.bg,
        border = if (st.dashed) null else st.border?.let { BorderStroke(1.dp, it) },
    ) {
        Box(Modifier.fillMaxSize()) {
            Column(
                Modifier.fillMaxSize().padding(horizontal = 13.dp, vertical = 11.dp),
                verticalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    "%02d".format(day.dayIndex),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = st.fg,
                )
                when {
                    st.icon != 0 -> Icon(
                        painter = painterResource(st.icon),
                        contentDescription = null,
                        tint = st.fg,
                        modifier = Modifier.size(16.dp),
                    )
                    state == DayState.MISSING -> Text(
                        stringResource(R.string.plan_missing),
                        style = MaterialTheme.typography.labelSmall,
                        color = st.fg,
                    )
                }
            }
            if (st.dashed && st.border != null) {
                Box(
                    Modifier.matchParentSize().drawBehind {
                        drawRoundRect(
                            color = st.border,
                            cornerRadius = CornerRadius(18.dp.toPx()),
                            style = Stroke(
                                width = 1.5.dp.toPx(),
                                pathEffect = PathEffect.dashPathEffect(
                                    floatArrayOf(6.dp.toPx(), 4.dp.toPx()), 0f
                                ),
                            ),
                        )
                    }
                )
            }
        }
    }
}

/** 课程切换：一排可横滑的胶囊，选中的填主色；未安装的右侧点一个红点 */
@Composable
private fun PlanSwitcher(
    plans: List<Plan>,
    activeId: String,
    onSelect: (String) -> Unit,
) {
    val locked = LockTerm.active
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        plans.forEach { p ->
            val selected = p.id == activeId
            val lockedTarget = !selected && locked
            val fg = when {
                selected -> MaterialTheme.colorScheme.onPrimary
                lockedTarget -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                else -> MaterialTheme.colorScheme.onSurfaceVariant
            }
            Surface(
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .clickable(enabled = !selected && !lockedTarget) { onSelect(p.id) },
                shape = RoundedCornerShape(999.dp),
                color = when {
                    selected -> MaterialTheme.colorScheme.primary
                    lockedTarget -> MaterialTheme.colorScheme.surfaceVariant
                    else -> MaterialTheme.colorScheme.surface
                },
                border = if (selected || lockedTarget) null
                else BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            ) {
                Row(
                    Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (lockedTarget) {
                        Icon(
                            painter = painterResource(R.drawable.ic_tab_lock),
                            contentDescription = null,
                            tint = fg,
                            modifier = Modifier.size(13.dp),
                        )
                        Spacer(Modifier.width(4.dp))
                    }
                    Text(
                        p.name,
                        style = MaterialTheme.typography.labelMedium,
                        color = fg,
                    )
                    if (!p.installed) {
                        Spacer(Modifier.width(6.dp))
                        Box(
                            Modifier
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.error)
                        )
                    }
                }
            }
        }
    }
}

/** 这套课程还没拿到音频文件 */
@Composable
private fun NotInstalledCard(plan: Plan) {
    Box(
        Modifier.fillMaxSize().padding(20.dp),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column {
            AppCard {
                Text(plan.name, style = MaterialTheme.typography.titleSmall)
                Spacer(Modifier.height(6.dp))
                Text(
                    plan.description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(14.dp))
                Text(
                    stringResource(R.string.plan_no_assets),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}

@Composable
private fun NowPlayingBar(state: PlayerState, onOpen: () -> Unit) {
    val t = state.current ?: return
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onOpen),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Row(
            Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primary)
            )
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    t.display,
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                )
                Text(
                    "DAY ${state.dayIndex} · ${state.index + 1}/${state.queue.size} · " +
                        stringResource(
                            if (state.playing) R.string.state_playing else R.string.state_paused
                        ),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text(
                stringResource(R.string.action_open),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
            )
        }
    }
}
