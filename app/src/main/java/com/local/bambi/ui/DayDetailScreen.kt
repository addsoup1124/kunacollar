package com.local.bambi.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.local.bambi.BambiApp
import com.local.bambi.R
import com.local.bambi.data.CourseRepository
import com.local.bambi.data.Day
import com.local.bambi.data.LockReason
import com.local.bambi.lock.ChastityEngine
import com.local.bambi.player.PlayerState

private fun mb(b: Long) = "%.1f MB".format(b / 1024.0 / 1024.0)

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun DayDetailScreen(
    day: Day,
    course: CourseRepository,
    chastity: ChastityEngine,
    playerState: PlayerState,
    onPlayTrack: (index: Int, resume: Boolean) -> Unit,
    onBack: () -> Unit,
) {
    var version by remember { mutableStateOf(0) }
    var confirmDone by remember { mutableStateOf(false) }

    val completed = remember(version, day) { course.isDayCompleted(day.dayIndex) }

    // 解锁状态必须在这里再判一次：列表页已经把锁定的格子做成不可点了，
    // 但播放界面本身不能只靠上一层把关，否则任何路径进来都能播。
    val ctx = LocalContext.current
    val availableDays = remember(day) {
        val app = ctx.applicationContext as BambiApp
        app.plan.availableDays.map { it.dayIndex }
    }
    val unlocked = remember(version, day) { course.isUnlocked(day.dayIndex, availableDays) }
    // 能不能听，跟"锁不锁"分开判：
    // 课程模式通关过之后，锁头的天也能听 —— 锁头只表示"听了不打卡"。
    val playable = remember(version, day) { course.canPlay(day.dayIndex, availableDays) }
    // 这一天听完算不算数。**手动stringResource(R.string.d_mark_done)也必须受它管** ——
    // 否则通关后所有天都能打开，用户可以在第二轮里直接标记 Day 15，
    // 把按顺序推进的进度打乱。
    val countable = remember(version, day) { course.canCheckIn(day.dayIndex, availableDays) }
    val lockReason = remember(version, day) { course.lockReason(day.dayIndex, availableDays) }
    val needDay = remember(version, day) { course.nextDayToDo(availableDays) }

    if (confirmDone) {
        AlertDialog(
            onDismissRequest = { confirmDone = false },
            title = { Text(stringResource(R.string.d_mark_title, day.dayIndex)) },
            text = { Text(stringResource(R.string.d_mark_body)) },
            confirmButton = {
                TextButton(onClick = {
                    // 再判一次。composable 里的 countable 是 remember 出来的，
                    // 万一弹窗开着的时候状态变了，这里兜住。
                    if (course.canCheckIn(day.dayIndex, availableDays)) {
                        val app = ctx.applicationContext as BambiApp
                        val lockBlocked = com.local.bambi.lock.LockVerify.requiredForCheckin(ctx) &&
                            !com.local.bambi.lock.LockVerify.passed(
                                ctx, app.plan.id, course.round, day.dayIndex
                            )
                        if (lockBlocked) {
                            android.widget.Toast.makeText(
                                ctx,
                                ctx.getString(R.string.d_need_lock),
                                android.widget.Toast.LENGTH_LONG,
                            ).show()
                        } else {
                            val first = !course.isDayCompleted(day.dayIndex)
                            course.markDayCompleted(day.dayIndex, auto = false)
                            if (first && com.local.bambi.data.UiPrefs.showLock) chastity.onDayCompleted(day.dayIndex, manual = true)
                        }
                    }
                    // 打卡之后统一收尾 —— 通关判定就在这里面。
                    // 漏掉这一句的话，**手动标记最后一天不会弹通关页**。
                    (ctx.applicationContext as? BambiApp)?.syncRoundComplete()
                    confirmDone = false
                    version++
                }) { Text(stringResource(R.string.d_confirm)) }
            },
            dismissButton = { TextButton(onClick = { confirmDone = false }) { Text(stringResource(R.string.d_cancel)) } },
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("DAY ${day.dayIndex}") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            painter = painterResource(R.drawable.ic_arrow_back),
                            contentDescription = stringResource(R.string.d_back),
                            modifier = Modifier.size(24.dp),
                        )
                    }
                },
            )
        },
    ) { pad ->
        LazyColumn(
            Modifier.fillMaxSize().padding(pad),
            contentPadding = PaddingValues(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item {
                Card(
                    Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
                ) {
                    Column(Modifier.padding(16.dp)) {
                        Text(
                            day.title.ifBlank { "DAY ${day.dayIndex}" },
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            listOfNotNull(
                                stringResource(R.string.plan_track_count, day.trackCount),
                                dayDurationText(day.durationMin).takeIf { it.isNotBlank() },
                                mb(day.totalBytes),
                                if (completed) stringResource(R.string.d_done) else null,
                            ).joinToString(" · "),
                            style = MaterialTheme.typography.bodySmall,
                        )

                        Spacer(Modifier.height(14.dp))

                        if (!playable) {
                            // 真的不能听（没过通关、也不是该听的那天）：只说明原因，不给入口
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    painter = painterResource(R.drawable.ic_tab_lock),
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(16.dp),
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    when (lockReason) {
                                        LockReason.LISTEN_ONLY -> stringResource(R.string.day_listen_only)
                                        LockReason.ROUND_DONE -> stringResource(R.string.day_round_done)
                                        LockReason.NEED_DAY ->
                                            stringResource(R.string.day_need_prev, needDay ?: 0)
                                        null -> stringResource(R.string.day_locked)
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        } else {
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                Box(
                                    Modifier
                                        .weight(1f)
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(MaterialTheme.colorScheme.primary)
                                        .clickable { onPlayTrack(0, true) }
                                        .padding(vertical = 12.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        if (completed) stringResource(R.string.d_listen_again) else stringResource(R.string.d_start),
                                        style = MaterialTheme.typography.labelLarge,
                                        color = MaterialTheme.colorScheme.onPrimary,
                                    )
                                }

                                // 手动打卡也要过 canCheckIn：
                                // 通关后所有天都能听，但只有"该听的那天"能标记完成。
                                // 不听只标记也不行 —— 这个按钮是给"已经听完了但没记上"准备的。
                                if (!completed && countable) {
                                    Box(
                                        Modifier
                                            .clip(RoundedCornerShape(12.dp))
                                            .background(MaterialTheme.colorScheme.surfaceVariant)
                                            .clickable { confirmDone = true }
                                            .padding(horizontal = 16.dp, vertical = 12.dp),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Text(
                                            stringResource(R.string.d_mark_done),
                                            style = MaterialTheme.typography.labelLarge,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            item {
                Text(
                    stringResource(R.string.d_tracks),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(top = 6.dp),
                )
            }

            items(day.tracks, key = { it.order }) { t ->
                val current = playerState.dayIndex == day.dayIndex && playerState.current?.order == t.order
                Card(
                    Modifier.fillMaxWidth().clickable(enabled = playable) { onPlayTrack(day.tracks.indexOf(t), false) },
                    colors = CardDefaults.cardColors(
                        containerColor = if (current) MaterialTheme.colorScheme.primaryContainer
                        else MaterialTheme.colorScheme.surface
                    ),
                ) {
                    Row(
                        Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            "%02d".format(t.order),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = if (current) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.outline,
                            modifier = Modifier.width(34.dp),
                        )
                        Column(Modifier.weight(1f)) {
                            Text(
                                t.display,
                                style = MaterialTheme.typography.bodyMedium,
                                color = if (current) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                // 官方曲目编号跟播放顺序不是一回事（编号不连续），
                                // 两个都留着，方便对着原版计划表核对。
                                buildString {
                                    t.sessionNo?.let { append(stringResource(R.string.d_orig_no, "%02d".format(it))) }
                                    append(t.file)
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.outline,
                                maxLines = 1,
                            )
                        }
                        Text(
                            mb(t.sizeBytes),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.outline,
                        )
                    }
                }
            }

            item {
                HorizontalDivider(Modifier.padding(vertical = 8.dp))
                Text(
                    stringResource(R.string.d_src_note),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.outline,
                )
                Spacer(Modifier.height(20.dp))
            }
        }
    }
}
