package com.local.bambi.ui

import android.app.TimePickerDialog
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.local.bambi.R
import com.local.bambi.alarm.AlarmScheduler
import com.local.bambi.data.CourseMode
import com.local.bambi.data.CourseRepository
import com.local.bambi.data.Reminder
import com.local.bambi.data.ScheduleStore
import com.local.bambi.data.UiPrefs
import com.local.bambi.perm.PermNeed
import kotlinx.coroutines.delay

/**
 * 设置子页（课程/帮助/模式/提醒/郊狼/界面/语言）与通用 SettingSwitch/SectionTitle/SettingAction。
 * 从 SettingsScreen.kt 纯搬移；一级列表与路由（SettingsPage/parentOf）仍在 SettingsScreen.kt。
 */
// ---------------- 课程 ----------------

@Composable
internal fun SettingsCourse(
    ctx: android.content.Context,
    course: CourseRepository,
    availableDays: List<Int>,
    onBack: () -> Unit,
    onChanged: () -> Unit,
) {
    var confirmReset by remember { mutableStateOf(false) }
    // 用本地状态驱动显示：切完模式立刻重绘，不依赖外层刷新
    var mode by remember { mutableStateOf(course.mode) }
    var tick by remember { mutableStateOf(0) }
    @Suppress("UNUSED_VARIABLE")
    val bump = tick
    val planBlock = com.local.bambi.immersive.ImmersivePrefs.courseModeBlockReason(ctx, targetFree = false)
    val freeBlock = com.local.bambi.immersive.ImmersivePrefs.courseModeBlockReason(ctx, targetFree = true)
    val courseLocked = planBlock != null || freeBlock != null
    LaunchedEffect(courseLocked) {
        if (courseLocked) {
            // 冷却到期/锁定期结束自动重绘，按钮恢复可点
            while (true) {
                delay(60_000L)
                tick++
            }
        }
    }

    if (confirmReset) {
        AlertDialog(
            onDismissRequest = { confirmReset = false },
            title = { Text(stringResource(R.string.s_reset_all_title)) },
            text = { Text(stringResource(R.string.s_reset_all_body)) },
            confirmButton = {
                TextButton(onClick = {
                    val stopped = runCatching { com.local.bambi.immersive.LockTerm.emergencyStop(ctx) }.getOrDefault(false)
                    if (stopped) {
                        // 照片**不删**：整体归档到 lock-gallery/archive/<批次>/，展览柜里还能看
                        runCatching { com.local.bambi.lock.LockGallery.archiveAll(ctx, course.planId) }
                        course.resetAll()
                        ctx.getSharedPreferences("progress", android.content.Context.MODE_PRIVATE).edit().clear().apply()
                        confirmReset = false
                        onChanged()
                    } else {
                        // 紧急停止未生效（锁定期结束状态 commit 失败已回滚）：必须中止后续归档/课程/进度重置，
                        // 不能留下「期仍在进行、课程进度却被清空」的半重置状态。
                        android.widget.Toast.makeText(
                            ctx,
                            R.string.lt_emergency_stop_failed,
                            android.widget.Toast.LENGTH_LONG,
                        ).show()
                    }
                }) { Text(stringResource(R.string.s_reset_confirm)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmReset = false }) { Text(stringResource(R.string.s_cancel)) }
            },
        )
    }
    SettingsSubPage(stringResource(R.string.s_course), onBack) {
        Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
            Column(Modifier.padding(18.dp)) {
                Text(
                    stringResource(
                        R.string.s_course_round_stats,
                        course.round,
                        availableDays.count { course.isDayCompleted(it) },
                        availableDays.size,
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                )
                HorizontalDivider(Modifier.padding(vertical = 14.dp))
                Text(stringResource(R.string.s_course), style = MaterialTheme.typography.labelLarge)
                Spacer(Modifier.height(10.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    val planSel = mode == CourseMode.COURSE
                    ModeChoicePill(
                        text = stringResource(R.string.s_word_plan),
                        selected = planSel,
                        block = planBlock,
                        modifier = Modifier.weight(1f),
                    ) {
                        course.mode = CourseMode.COURSE
                        mode = CourseMode.COURSE
                        onChanged()
                    }
                    val freeSel = mode == CourseMode.FREE
                    ModeChoicePill(
                        text = stringResource(R.string.s_word_free),
                        selected = freeSel,
                        block = freeBlock,
                        modifier = Modifier.weight(1f),
                    ) {
                        course.mode = CourseMode.FREE
                        mode = CourseMode.FREE
                        runCatching { com.local.bambi.immersive.ImmersivePrefs.sanitizeForFree(ctx, true) }
                        onChanged()
                    }
                }
                Text(
                    stringResource(if (mode == CourseMode.FREE) R.string.s_mode_free_desc else R.string.s_mode_plan_desc),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(6.dp))
                HorizontalDivider(Modifier.padding(vertical = 14.dp))
                SettingSwitch(
                    stringResource(R.string.plan_sleep_mode),
                    stringResource(R.string.plan_sleep_desc),
                    UiPrefs.sleepLoop,
                ) { UiPrefs.setSleepLoop(ctx, it) }
                HorizontalDivider(Modifier.padding(vertical = 14.dp))
                SettingAction(
                    stringResource(R.string.s_reset_progress),
                    stringResource(R.string.s_reset_progress_desc),
                ) { confirmReset = true }
            }
        }
    }
}

// ---------------- 帮助 ----------------

@Composable
internal fun SettingsHelp(onBack: () -> Unit) {
    // 一卡一主题，按功能分组；文案是说明书体（只陈述规则，不解释动机、不用口语）。
    // 内容要对得上当前行为：改功能时这里是必须同步的一处（§12.17）。
    val topics = listOf(
        stringResource(R.string.help_start_title) to stringResource(R.string.help_start_body),
        stringResource(R.string.help_import_title) to stringResource(R.string.help_import_body),
        stringResource(R.string.help_course_title) to stringResource(R.string.help_course_body),
        stringResource(R.string.help_levels_title) to stringResource(R.string.help_levels_body),
        stringResource(R.string.help_dom_play_title) to stringResource(R.string.help_dom_play_body),
        stringResource(R.string.help_away_title) to stringResource(R.string.help_away_body),
        stringResource(R.string.help_dom_end_title) to stringResource(R.string.help_dom_end_body),
        stringResource(R.string.help_term_title) to stringResource(R.string.help_term_body),
        stringResource(R.string.help_checkin_title) to stringResource(R.string.help_checkin_body),
        stringResource(R.string.help_coyote_title) to stringResource(R.string.help_coyote_body),
        stringResource(R.string.help_res_title) to stringResource(R.string.help_res_body),
        stringResource(R.string.help_compat_title) to stringResource(R.string.help_compat_body),
    )
    SettingsSubPage(title = stringResource(R.string.s_help), onBack = onBack) {
        Column(
            Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            topics.forEach { (t, body) ->
                Card(
                    Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                ) {
                    Column(Modifier.padding(18.dp)) {
                        Text(
                            t,
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = MaterialTheme.colorScheme.primary,
                        )
                        Spacer(Modifier.height(8.dp))
                        Text(
                            body,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }

// ---------------- 重建：基础组件 ----------------

}
@Composable
internal fun SectionTitle(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 2.dp, top = 4.dp, bottom = 6.dp),
    )
}

@Composable
internal fun SettingSwitch(
    title: String,
    subtitle: String? = null,
    checked: Boolean,
    enabled: Boolean = true,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (!subtitle.isNullOrBlank()) {
                Spacer(Modifier.height(3.dp))
                Text(
                    subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange, enabled = enabled)
    }
}

@Composable
internal fun SettingAction(
    title: String,
    subtitle: String? = null,
    onClick: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().clickable { onClick() }.padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (!subtitle.isNullOrBlank()) {
                Spacer(Modifier.height(3.dp))
                Text(
                    subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Text("›", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

// ---------------- 重建：模式 ----------------

@Composable
internal fun SettingsMode(
    ctx: android.content.Context,
    onBack: () -> Unit,
    onOpenFull: () -> Unit,
    onOpenLockTerm: () -> Unit,
) {
    SettingsSubPage(stringResource(R.string.s_imm), onBack) {
        com.local.bambi.ui.ImmersiveModeCard(ctx)
        // 「接管设置」约束和支配都能进（制服/静音约束也有）；锁定期仍只对支配有意义。
        val mode = com.local.bambi.immersive.ImmersivePrefs.mode
        if (mode != com.local.bambi.immersive.ImmersivePrefs.Mode.OFF) {
            Spacer(Modifier.height(14.dp))
            Card(
                Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            ) {
                Column(Modifier.padding(18.dp)) {
                    SettingAction(
                        stringResource(R.string.s_dom_settings),
                        // 不写副标题：跨档位比较（「沿用约束档的开关」）是错的，
                        // 而每档有什么、上面的档位卡已经讲清楚，这里再写一遍就是重复。
                        null,
                        onOpenFull,
                    )
                    if (mode == com.local.bambi.immersive.ImmersivePrefs.Mode.FULL) {
                        HorizontalDivider(Modifier.padding(vertical = 12.dp))
                        SettingAction(
                            stringResource(R.string.s_lock_term),
                            stringResource(R.string.s_lock_term_desc),
                            onOpenLockTerm,
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun ReminderRow(
    r: Reminder,
    onEdit: () -> Unit,
    onToggle: (Boolean) -> Unit,
    onDelete: () -> Unit,
) {
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(r.timeText(), style = MaterialTheme.typography.titleMedium)
            Text(
                r.weekdayText() + " · " + r.displayLabel,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        TextButton(onClick = onEdit) { Text(stringResource(R.string.s_change_time)) }
        TextButton(onClick = onDelete) { Text(stringResource(R.string.s_delete)) }
        Switch(checked = r.enabled, onCheckedChange = onToggle)
    }
}

@Composable
internal fun SettingsReminder(
    ctx: android.content.Context,
    store: ScheduleStore,
    list: List<Reminder>,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    onNeedPermission: (PermNeed) -> Unit,
    onOpenNotify: () -> Unit,
) {
    SettingsSubPage(stringResource(R.string.s_remind), onBack) {
        Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
            Column(Modifier.padding(18.dp)) {
                SettingAction(
                    stringResource(R.string.s_notify),
                    stringResource(R.string.s_remind_count, list.count { it.enabled }),
                    onOpenNotify,
                )
                HorizontalDivider()
                list.forEach { r ->
                    ReminderRow(
                        r,
                        onEdit = {
                            TimePickerDialog(
                                ctx,
                                { _, h, m -> store.updateTime(r.id, h, m); AlarmScheduler.rescheduleAll(ctx); onRefresh() },
                                r.hour, r.minute, true,
                            ).show()
                        },
                        onToggle = { on -> store.toggle(r.id, on); AlarmScheduler.rescheduleAll(ctx); onRefresh() },
                        onDelete = { store.remove(r.id); AlarmScheduler.rescheduleAll(ctx); onRefresh() },
                    )
                }
                HorizontalDivider()
                TextButton(onClick = {
                    onNeedPermission(PermNeed.ALL)
                    store.add(21, 0)
                    onRefresh()
                }) { Text(stringResource(R.string.s_add_reminder)) }
            }
        }
    }
}

@Composable
internal fun NotifyTimingCard(ctx: android.content.Context, onChanged: () -> Unit) {
    Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Column(Modifier.padding(18.dp)) {
            Text(
                com.local.bambi.notify.NotifyStores.timing.label,
                style = MaterialTheme.typography.bodyLarge,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                com.local.bambi.notify.NotifyStores.timing.desc,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

// ---------------- 重建：郊狼 ----------------

@Composable
internal fun SettingsCoyote(
    ctx: android.content.Context,
    onBack: () -> Unit,
    onOpenCap: () -> Unit,
    onOpenLink: () -> Unit,
) {
    SettingsSubPage(stringResource(R.string.s_coyote), onBack) {
        Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
            Column(Modifier.padding(18.dp)) {
                SettingAction(
                    stringResource(R.string.c_cap),
                    stringResource(R.string.s_cap_current, com.local.bambi.immersive.Coyote.capLevel),
                    onOpenCap,
                )
                HorizontalDivider()
                SettingAction(stringResource(R.string.c_link), stringResource(R.string.c_link_desc), onOpenLink)
            }
        }
    }
}

// ---------------- 重建：界面 ----------------

@Composable
internal fun SettingsUi(ctx: android.content.Context, onBack: () -> Unit) {
    SettingsSubPage(stringResource(R.string.settings_ui), onBack) {
        Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
            Column(Modifier.padding(18.dp)) {
                // 同一个说明只写一次：这三行讲的是同一件事（显示在底部导航栏），
                // 以前每行都挂一遍「界面：默认『计划』『设置』；论坛、地图、锁为可选」，重复三遍。
                Text(
                    stringResource(R.string.settings_ui_nav_hint),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = 6.dp),
                )
                // 三行分别是 论坛 / 地图 / 锁，各自只给名字，说明统一在上面一行；所有语言都可见。
                SettingSwitch(
                    stringResource(R.string.settings_page_forum),
                    null,
                    UiPrefs.showForum,
                ) { UiPrefs.setForum(ctx, it) }
                HorizontalDivider()
                SettingSwitch(
                    stringResource(R.string.settings_page_map),
                    null,
                    UiPrefs.showMap,
                ) { UiPrefs.setMap(ctx, it) }
                HorizontalDivider()
                SettingSwitch(
                    stringResource(R.string.settings_page_lock),
                    null,
                    UiPrefs.showLock,
                ) { UiPrefs.setLock(ctx, it) }
            }
        }
        Spacer(Modifier.height(12.dp))
        Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
            Column(Modifier.padding(18.dp)) {
                Text(
                    stringResource(R.string.settings_ui_plan_hint),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = 6.dp),
                )
                SettingSwitch(
                    stringResource(R.string.settings_ui_show_used_total),
                    null,
                    UiPrefs.showUsedTotal,
                ) { UiPrefs.setShowUsedTotal(ctx, it) }
            }
        }
    }
}


// ---------------- 重建：语言 ----------------

/**
 * 语言页。
 *
 * 一个安装包同时带中英两套文案，语言只影响界面文字；资源包是什么语言跟这里无关，
 * 导入中文包或英文包都能显示。切换后重建 Activity，让整棵树用新语言重新求值。
 */
@Composable
internal fun SettingsLanguage(ctx: android.content.Context, onBack: () -> Unit) {
    val current = com.local.bambi.i18n.LocalePrefs.lang(ctx)
    // LocalContext 可能是 ContextThemeWrapper（Compose 里很常见），直接 `as? Activity` 会失败；
    // 这里顺着 baseContext 一路解开，找不到就退回原行为（下次启动生效）。
    fun activityOf(c: android.content.Context): android.app.Activity? = when (c) {
        is android.app.Activity -> c
        is android.content.ContextWrapper -> activityOf(c.baseContext)
        else -> null
    }
    SettingsSubPage(stringResource(R.string.s_language), onBack) {
        Card(
            Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        ) {
            Column(Modifier.padding(horizontal = 18.dp, vertical = 6.dp)) {
                LanguageRow(
                    label = stringResource(R.string.s_lang_zh),
                    selected = current == com.local.bambi.i18n.LocalePrefs.Lang.ZH,
                ) {
                    com.local.bambi.i18n.LocalePrefs.setLang(ctx, com.local.bambi.i18n.LocalePrefs.Lang.ZH)
                    runCatching { com.local.bambi.notify.ReminderNotifier.ensureChannel(ctx) }
                    if (android.os.Build.VERSION.SDK_INT < 33) activityOf(ctx)?.recreate()
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                LanguageRow(
                    label = stringResource(R.string.s_lang_en),
                    selected = current == com.local.bambi.i18n.LocalePrefs.Lang.EN,
                ) {
                    com.local.bambi.i18n.LocalePrefs.setLang(ctx, com.local.bambi.i18n.LocalePrefs.Lang.EN)
                    runCatching { com.local.bambi.notify.ReminderNotifier.ensureChannel(ctx) }
                    if (android.os.Build.VERSION.SDK_INT < 33) activityOf(ctx)?.recreate()
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                LanguageRow(
                    label = stringResource(R.string.s_lang_ja),
                    selected = current == com.local.bambi.i18n.LocalePrefs.Lang.JA,
                ) {
                    com.local.bambi.i18n.LocalePrefs.setLang(ctx, com.local.bambi.i18n.LocalePrefs.Lang.JA)
                    runCatching { com.local.bambi.notify.ReminderNotifier.ensureChannel(ctx) }
                    if (android.os.Build.VERSION.SDK_INT < 33) activityOf(ctx)?.recreate()
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                LanguageRow(
                    label = stringResource(R.string.s_lang_de),
                    selected = current == com.local.bambi.i18n.LocalePrefs.Lang.DE,
                ) {
                    com.local.bambi.i18n.LocalePrefs.setLang(ctx, com.local.bambi.i18n.LocalePrefs.Lang.DE)
                    runCatching { com.local.bambi.notify.ReminderNotifier.ensureChannel(ctx) }
                    if (android.os.Build.VERSION.SDK_INT < 33) activityOf(ctx)?.recreate()
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                LanguageRow(
                    label = stringResource(R.string.s_lang_pt),
                    selected = current == com.local.bambi.i18n.LocalePrefs.Lang.PT,
                ) {
                    com.local.bambi.i18n.LocalePrefs.setLang(ctx, com.local.bambi.i18n.LocalePrefs.Lang.PT)
                    runCatching { com.local.bambi.notify.ReminderNotifier.ensureChannel(ctx) }
                    if (android.os.Build.VERSION.SDK_INT < 33) activityOf(ctx)?.recreate()
                }
            }
        }
    }
}

@Composable
internal fun LanguageRow(label: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label,
            fontSize = 15.sp,
            lineHeight = 22.sp,
            modifier = Modifier.weight(1f),
        )
        if (selected) {
            Text(
                "✓",
                fontSize = 16.sp,
                color = MaterialTheme.colorScheme.primary,
            )
        }
    }
}
