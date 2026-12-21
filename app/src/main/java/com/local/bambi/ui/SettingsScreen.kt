package com.local.bambi.ui

import android.widget.Toast

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.app.TimePickerDialog
import androidx.core.content.FileProvider
import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import com.local.bambi.BambiApp
import com.local.bambi.R
import com.local.bambi.CrashLogger
import com.local.bambi.alarm.AlarmScheduler
import com.local.bambi.alarm.PermissionAudit
import com.local.bambi.data.UiPrefs
import com.local.bambi.data.CourseMode
import com.local.bambi.data.CourseRepository
import com.local.bambi.data.Reminder
import com.local.bambi.data.ScheduleStore
import com.local.bambi.lock.ChastityEngine
import com.local.bambi.perm.PermNeed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow

private enum class SettingsPage {
    MAIN,

    // 二级（音频包 / 壁纸包合并进 RESOURCE，不再单独一个「音频」页）
    COURSE, MODE, REMINDER, COYOTE, RESOURCE, UI, SYSTEM, HELP, API, IMPORT, EDITOR, LANGUAGE,

    // 三级
    MODE_FULL, MODE_LOCKTERM,
    REMINDER_NOTIFY,
    COYOTE_CAP, COYOTE_LINK,
   SYSTEM_PERM, SYSTEM_DIAG, SYSTEM_ANTI_UNINSTALL, SYSTEM_COMPAT,
}

/** 返回键往哪儿退：三级 → 二级 → 一级。 */
private fun parentOf(p: SettingsPage): SettingsPage = when (p) {
    SettingsPage.MAIN -> SettingsPage.MAIN
    SettingsPage.COURSE, SettingsPage.MODE, SettingsPage.REMINDER,
    SettingsPage.COYOTE, SettingsPage.RESOURCE, SettingsPage.UI,
    SettingsPage.SYSTEM, SettingsPage.API, SettingsPage.HELP, SettingsPage.LANGUAGE ->
        SettingsPage.MAIN

    // 导入流程和课程编辑器是**两个独立页面**：编辑器返回必须回资源管理，
    // 不能被复用成"导入页"（那会一返回就拉起系统选择器）
    SettingsPage.IMPORT, SettingsPage.EDITOR -> SettingsPage.RESOURCE
    SettingsPage.MODE_FULL, SettingsPage.MODE_LOCKTERM -> SettingsPage.MODE
    SettingsPage.REMINDER_NOTIFY -> SettingsPage.REMINDER
    SettingsPage.COYOTE_CAP, SettingsPage.COYOTE_LINK -> SettingsPage.COYOTE
   SettingsPage.SYSTEM_PERM, SettingsPage.SYSTEM_DIAG, SettingsPage.SYSTEM_ANTI_UNINSTALL,
   SettingsPage.SYSTEM_COMPAT -> SettingsPage.SYSTEM
}

/**
 * 设置 = 一级列表 + 子页。
 *
 * 之前是一个超长 LazyColumn，课程、音频、郊狼、模式、提醒、界面、权限、诊断全堆在一起，
 * 找东西全靠往下滚。现在一级只放七行（带摘要），点进去才是那一块的所有东西；
 * 返回键先回列表，再回首页（外层 MainActivity 的 BackHandler 看到这里已经消费了）。
 */
@Composable
fun SettingsScreen(
    course: CourseRepository,
    chastity: ChastityEngine,
    onNeedPermission: (com.local.bambi.perm.PermNeed) -> Unit,
    /** 一键补权限：由 MainActivity 逐个弹系统授权（不是让用户自己去设置里翻）。 */
    onRequestPermissions: () -> Unit,
    /** 从计划页的「还没有音频」卡直接跳到资源管理。 */
    openResource: Boolean = false,
    onResourceOpened: () -> Unit = {},
    /** 从计划页的空音频卡直接进导入流程（拉起系统选择器）。 */
    openImport: Boolean = false,
    onImportOpened: () -> Unit = {},
) {
    val ctx = LocalContext.current
    val store = remember { ScheduleStore(ctx) }
    var list by remember { mutableStateOf(store.all()) }
    var perms by remember { mutableStateOf(PermissionAudit.check(ctx)) }
    var version by remember { mutableStateOf(0) }
    var page by remember { mutableStateOf(SettingsPage.MAIN) }
    // 外部要求直接进资源管理（计划页的空音频卡）
    LaunchedEffect(openResource) {
        if (openResource) {
            page = SettingsPage.RESOURCE
            onResourceOpened()
        }
    }
    LaunchedEffect(openImport) {
        if (openImport) {
            page = SettingsPage.IMPORT
            onImportOpened()
        }
    }
    // 导入课程的编辑器：非空时盖在导入页上
    var editingPlanId by remember { mutableStateOf<String?>(null) }

    // 不要 remember：导入课程后 plans 变化要立刻反映到这里的标题与进度
    val plan = (ctx.applicationContext as BambiApp).plan
    val availableDays = remember(plan) { plan.availableDays.map { it.dayIndex } }

    // 权限状态是系统里的东西，Compose 看不见它什么时候变。
    // 从系统设置页回来时必须重新读一遍，否则界面一直停在旧值上。
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val obs = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                runCatching { com.local.bambi.immersive.BambiAccessibilityService.refreshEnabled(ctx) }
                perms = PermissionAudit.check(ctx)
                list = store.all()
                // 从系统无障碍设置页回来时，开通状态可能变了。
                version++
            }
        }
        lifecycleOwner.lifecycle.addObserver(obs)
        onDispose { lifecycleOwner.lifecycle.removeObserver(obs) }
    }

    fun refresh() {
        list = store.all()
        perms = PermissionAudit.check(ctx)
        version++
    }

    @Suppress("UNUSED_EXPRESSION")
    version

    // 返回键：三级 → 二级 → 一级
    BackHandler(enabled = page != SettingsPage.MAIN || editingPlanId != null) {
        if (page == SettingsPage.EDITOR) {
            editingPlanId = null
            page = SettingsPage.RESOURCE
        } else {
            page = parentOf(page)
        }
    }

    when (page) {
        SettingsPage.MAIN -> SettingsMain(
            ctx = ctx,
            course = course,
            availableDays = availableDays,
            reminders = list,
            perms = perms,
            onOpen = { page = it },
        )

        // ---- 课程 ----
        SettingsPage.COURSE -> SettingsCourse(
            ctx = ctx,
            course = course,
            availableDays = availableDays,
            onBack = { page = SettingsPage.MAIN },
            onChanged = { refresh() },
        )

        // ---- 模式 ----
        SettingsPage.MODE -> SettingsMode(
            ctx = ctx,
            onBack = { page = SettingsPage.MAIN },
            onOpenFull = { page = SettingsPage.MODE_FULL },
            onOpenLockTerm = { page = SettingsPage.MODE_LOCKTERM },
        )
        SettingsPage.MODE_FULL -> SettingsSubPage(stringResource(R.string.s_dom_settings), { page = SettingsPage.MODE }) {
            ImmersiveFullCard(ctx)
        }
        SettingsPage.MODE_LOCKTERM -> SettingsSubPage(stringResource(R.string.s_lock_term), { page = SettingsPage.MODE }) {
            LockTermCard(ctx)
        }

        // ---- API 设置 ----
        SettingsPage.API -> SettingsSubPage(stringResource(R.string.s_api), { page = SettingsPage.MAIN }) {
            ApiSettingsContent(ctx)
        }

        // ---- 提醒 ----
        SettingsPage.REMINDER -> SettingsReminder(
            ctx = ctx,
            store = store,
            list = list,
            onBack = { page = SettingsPage.MAIN },
            onRefresh = { refresh() },
            onNeedPermission = onNeedPermission,
            onOpenNotify = { page = SettingsPage.REMINDER_NOTIFY },
        )
        SettingsPage.REMINDER_NOTIFY -> SettingsSubPage(stringResource(R.string.s_notify), { page = SettingsPage.REMINDER }) {
            NotifyTimingCard(ctx, onChanged = { refresh() })
        }

        // ---- 郊狼 ----
        SettingsPage.COYOTE -> SettingsCoyote(
            ctx = ctx,
            onBack = { page = SettingsPage.MAIN },
            onOpenCap = { page = SettingsPage.COYOTE_CAP },
            onOpenLink = { page = SettingsPage.COYOTE_LINK },
        )
        SettingsPage.COYOTE_CAP -> SettingsSubPage(stringResource(R.string.s_cap), { page = SettingsPage.COYOTE }) {
            CoyoteCapCard(ctx)
        }
        SettingsPage.COYOTE_LINK -> SettingsSubPage(stringResource(R.string.s_play_link), { page = SettingsPage.COYOTE }) {
            CoyoteLinkCard(ctx)
        }

        // ---- 资源管理（音频包 / 壁纸包合并在此，2026-12-13 用户要求去掉独立的「音频」页）----
        SettingsPage.RESOURCE -> SettingsSubPage(stringResource(R.string.res_title), { page = SettingsPage.MAIN }) {
            val app = ctx.applicationContext as BambiApp
            ResourcePage(
                version = version,
                importEnabled = app.customCourseEditing,
                onOpenAudioImport = if (app.customCourseEditing) ({ page = SettingsPage.IMPORT }) else null,
                onEditPlan = { editingPlanId = it; page = SettingsPage.EDITOR },
                onChanged = { refresh() },
            )
        }
        SettingsPage.IMPORT -> {
            // 关掉导入时不存在任何可达入口，这里再兜一层，防止残留状态把人带进来
            ImportScreen(
                onBack = { page = SettingsPage.RESOURCE },
                onEdit = { editingPlanId = it; page = SettingsPage.EDITOR },
            )
        }
        SettingsPage.EDITOR -> {
            val editing = editingPlanId
            if (editing == null) {
                // 兜底：没有目标课程就回资源管理（不要在组合期直接改 page）
                LaunchedEffect(Unit) { page = SettingsPage.RESOURCE }
            } else {
                PlanEditorScreen(
                    planId = editing,
                    onBack = { editingPlanId = null; page = SettingsPage.RESOURCE },
                )
            }
        }
        SettingsPage.UI -> SettingsUi(ctx, { page = SettingsPage.MAIN })
        SettingsPage.LANGUAGE -> SettingsLanguage(ctx, { page = SettingsPage.MAIN })

        // ---- 系统 ----
        SettingsPage.SYSTEM -> SettingsSystem(
            ctx = ctx,
            perms = perms,
            onBack = { page = SettingsPage.MAIN },
            onOpenPerm = { page = SettingsPage.SYSTEM_PERM },
            onOpenDiag = { page = SettingsPage.SYSTEM_DIAG },
            onOpenAntiUninstall = { page = SettingsPage.SYSTEM_ANTI_UNINSTALL },
            onOpenCompat = { page = SettingsPage.SYSTEM_COMPAT },
        )
        SettingsPage.SYSTEM_PERM -> SettingsSystemPerm(
            ctx = ctx,
            perms = perms,
            onBack = { page = SettingsPage.SYSTEM },
            onRequestAll = onRequestPermissions,
            onRequestCamera = { onNeedPermission(PermNeed.CAMERA) },
        )
        SettingsPage.SYSTEM_DIAG -> SettingsSubPage(stringResource(R.string.s_diag), { page = SettingsPage.SYSTEM }) {
            DiagnosticsCard(ctx, list)
        }
            SettingsPage.SYSTEM_ANTI_UNINSTALL -> SettingsAntiUninstall(onBack = { page = SettingsPage.SYSTEM })
            SettingsPage.SYSTEM_COMPAT -> SettingsSystemCompat(onBack = { page = SettingsPage.SYSTEM })

        // ---- 帮助 ----
        SettingsPage.HELP -> SettingsHelp(onBack = { page = SettingsPage.MAIN })
    }
}

/** 一级设置列表：只有七行，每行带一句摘要。 */
@Composable
private fun SettingsMain(
    ctx: android.content.Context,
    course: CourseRepository,
    availableDays: List<Int>,
    reminders: List<Reminder>,
    perms: List<PermissionAudit.Item>,
    onOpen: (SettingsPage) -> Unit,
) {
    val done = availableDays.count { course.isDayCompleted(it) }
    // 三档的标签在 ImmersivePrefs.Mode 里是「沉浸 / 约束 / 支配」，
    // 这里原来还写着一个更老的「默认 · 普通音频播放」，三档对不上号。
    // 摘要统一用 mode.label，后面跟一句这一档到底做什么。
    val immMode = com.local.bambi.immersive.ImmersivePrefs.mode
    val modeLabel = when (immMode) {
        com.local.bambi.immersive.ImmersivePrefs.Mode.OFF ->
            stringResource(R.string.s_imm_audio_only, immMode.label)
        com.local.bambi.immersive.ImmersivePrefs.Mode.IMMERSIVE ->
            stringResource(R.string.s_imm_restrained, immMode.label)
        com.local.bambi.immersive.ImmersivePrefs.Mode.FULL ->
            stringResource(R.string.s_imm_dom, immMode.label)
    }
    val remindOn = reminders.count { it.enabled }
    val coyoteSummary = (if (com.local.bambi.immersive.Coyote.connected) stringResource(R.string.s_connected) else stringResource(R.string.s_not_connected)) +
        stringResource(R.string.s_cap_suffix, com.local.bambi.immersive.Coyote.capLevel)
    val uiSummary = buildList {
        // 英文版没有论坛和地图，摘要里也别列
        if (com.local.bambi.i18n.LocalePrefs.isChinese(ctx)) {
            if (UiPrefs.showForum) add(stringResource(R.string.settings_page_forum))
            if (UiPrefs.showMap) add(stringResource(R.string.settings_page_map))
        }
        if (UiPrefs.showLock) add(stringResource(R.string.settings_page_lock))
    }.joinToString(" / ").ifBlank { stringResource(R.string.settings_ui_default) }
    val permBad = perms.count { !it.ok }
    val crash = CrashLogger.last(ctx)

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = 16.dp, end = 16.dp, top = 10.dp,
            bottom = 20.dp + LocalNavInset.current,
        ),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            Text(
                stringResource(R.string.s_settings_title),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(bottom = 4.dp),
            )
        }

        item {
            Card(
        Modifier.fillMaxWidth(),
        shape = androidx.compose.foundation.shape.RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    ) {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                    SettingsEntry(
                        stringResource(R.string.s_course),
                        stringResource(
                            R.string.s_course_round_stats,
                            course.round, done, availableDays.size,
                        ) +
                            if (course.mode == CourseMode.COURSE) stringResource(R.string.s_plan_suffix) else stringResource(R.string.s_free_suffix),
                    ) { onOpen(SettingsPage.COURSE) }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f))
                    SettingsEntry(stringResource(R.string.s_imm), modeLabel) { onOpen(SettingsPage.MODE) }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f))
                    SettingsEntry(
                        stringResource(R.string.s_remind),
                        stringResource(R.string.s_remind_on_prefix, remindOn) +
                            com.local.bambi.notify.NotifyStores.timing.label,
                    ) { onOpen(SettingsPage.REMINDER) }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f))
                    SettingsEntry(stringResource(R.string.s_coyote), coyoteSummary) { onOpen(SettingsPage.COYOTE) }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f))
                    SettingsEntry(stringResource(R.string.res_title), stringResource(R.string.res_subtitle)) { onOpen(SettingsPage.RESOURCE) }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f))
                    SettingsEntry(stringResource(R.string.settings_ui), uiSummary) { onOpen(SettingsPage.UI) }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f))
                    SettingsEntry(
                        stringResource(R.string.s_language),
                        stringResource(
                            when (com.local.bambi.i18n.LocalePrefs.lang(ctx)) {
                                com.local.bambi.i18n.LocalePrefs.Lang.EN -> R.string.s_lang_en
                                com.local.bambi.i18n.LocalePrefs.Lang.JA -> R.string.s_lang_ja
                                else -> R.string.s_lang_zh
                            },
                        ),
                    ) { onOpen(SettingsPage.LANGUAGE) }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f))
                    SettingsEntry(
                        stringResource(R.string.s_api),
                        com.local.bambi.net.ApiPrefs.active.label + " · " +
                            com.local.bambi.net.ApiPrefs.model(ctx).ifBlank { stringResource(R.string.s_no_model) } +
                            if (com.local.bambi.net.ApiPrefs.ready(ctx)) "" else stringResource(R.string.s_incomplete_suffix),
                    ) { onOpen(SettingsPage.API) }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f))
                    SettingsEntry(
                        stringResource(R.string.s_system),
                        when {
                            crash != null -> stringResource(R.string.s_crash_perm, permBad)
                            permBad > 0 -> stringResource(R.string.s_perm_missing, permBad)
                            else -> stringResource(R.string.s_perm_ok)
                        },
                    ) { onOpen(SettingsPage.SYSTEM) }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f))
                    SettingsEntry(
                        stringResource(R.string.s_help),
                        stringResource(R.string.s_help_summary),
                    ) { onOpen(SettingsPage.HELP) }
                }
            }
        }
    }
}

@Composable
private fun SettingsEntry(title: String, summary: String, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable { onClick() }
            .padding(vertical = 17.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 14.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            if (summary.isNotEmpty()) {
                Text(
                    summary,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }
        Text(
            "›",
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** 子页通用外壳：返回箭头 + 标题 + 单块内容。 */
@Composable
internal fun SettingsSubPage(
    title: String,
    onBack: () -> Unit,
    content: @Composable () -> Unit,
) {
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = 16.dp, end = 16.dp, top = 10.dp,
            bottom = 20.dp + LocalNavInset.current,
        ),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item { SettingsPageHeader(title, onBack) }
        item { content() }
    }
}

/** 子页页头：圆形返回钮 + 大标题，和主页右上角那个圆形入口是同一套。 */
@Composable
private fun SettingsPageHeader(title: String, onBack: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            // 原来 top 4 / bottom 2：返回钮贴着屏幕左边和标题一样平，看起来像飘出去的。
            // 现在和标题一起放进统一的 12dp 基线内，左边缘与下面卡片的 16dp 对齐区一致。
            .padding(top = 6.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Surface(
            shape = CircleShape,
            color = MaterialTheme.colorScheme.primary.copy(alpha = 0.12f),
            onClick = onBack,
        ) {
            Box(Modifier.size(36.dp), contentAlignment = Alignment.Center) {
                Text(
                    "‹",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
        Spacer(Modifier.width(12.dp))
        Text(title, style = MaterialTheme.typography.headlineSmall)
    }
}

// ---------------- 课程 ----------------

@Composable
private fun SettingsCourse(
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
    val courseLocked = com.local.bambi.immersive.LockTerm.active ||
        com.local.bambi.immersive.ImmersivePrefs.courseDowngradeBlocked(ctx)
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
                    runCatching { com.local.bambi.immersive.LockTerm.emergencyStop(ctx) }
                    // 照片**不删**：整体归档到 lock-gallery/archive/<批次>/，展览柜里还能看
                    runCatching { com.local.bambi.lock.LockGallery.archiveAll(ctx, course.planId) }
                    course.resetAll()
                    ctx.getSharedPreferences("progress", android.content.Context.MODE_PRIVATE).edit().clear().apply()
                    confirmReset = false
                    onChanged()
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
                    if (planSel) Button(onClick = {}, enabled = !courseLocked, modifier = Modifier.weight(1f))
                        { Text(stringResource(R.string.s_word_plan)) }
                    else OutlinedButton(onClick = {
                        course.mode = CourseMode.COURSE
                        mode = CourseMode.COURSE
                        onChanged()
                    }, enabled = !courseLocked, modifier = Modifier.weight(1f)) { Text(stringResource(R.string.s_word_plan)) }
                    val freeSel = mode == CourseMode.FREE
                    if (freeSel) Button(onClick = {}, enabled = !courseLocked, modifier = Modifier.weight(1f))
                        { Text(stringResource(R.string.s_word_free)) }
                    else OutlinedButton(onClick = {
                        course.mode = CourseMode.FREE
                        mode = CourseMode.FREE
                        runCatching { com.local.bambi.immersive.ImmersivePrefs.sanitizeForFree(ctx, true) }
                        onChanged()
                    }, enabled = !courseLocked, modifier = Modifier.weight(1f)) { Text(stringResource(R.string.s_word_free)) }
                }
                Text(
                    stringResource(if (mode == CourseMode.FREE) R.string.s_mode_free_desc else R.string.s_mode_plan_desc),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(6.dp))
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
private fun SettingsHelp(onBack: () -> Unit) {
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
private fun SectionTitle(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 2.dp, top = 4.dp, bottom = 6.dp),
    )
}

@Composable
private fun SettingSwitch(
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
private fun SettingAction(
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
private fun SettingsMode(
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
private fun ReminderRow(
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
private fun SettingsReminder(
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
private fun NotifyTimingCard(ctx: android.content.Context, onChanged: () -> Unit) {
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
private fun SettingsCoyote(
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
private fun SettingsUi(ctx: android.content.Context, onBack: () -> Unit) {
    val forumMap = com.local.bambi.i18n.LocalePrefs.isChinese(ctx)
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
                if (forumMap) {
                    // 三行分别是 论坛 / 地图 / 锁，各自只给名字，说明统一在上面一行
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
                }
                SettingSwitch(
                    stringResource(R.string.settings_page_lock),
                    null,
                    UiPrefs.showLock,
                ) { UiPrefs.setLock(ctx, it) }
            }
        }
    }
}

// ---------------- 重建：系统 / 权限 / 诊断 ----------------

@Composable
private fun SettingsSystem(
    ctx: android.content.Context,
    perms: List<PermissionAudit.Item>,
    onBack: () -> Unit,
    onOpenPerm: () -> Unit,
    onOpenDiag: () -> Unit,
    onOpenAntiUninstall: () -> Unit,
    onOpenCompat: () -> Unit,
) {
    val missing = perms.count { !it.ok }
    SettingsSubPage(stringResource(R.string.s_system), onBack) {
        Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
            Column(Modifier.padding(18.dp)) {
                SettingAction(
                    stringResource(R.string.s_permissions),
                    if (missing == 0) stringResource(R.string.s_all_granted)
                    else stringResource(R.string.s_perm_missing_short, missing),
                    onOpenPerm,
                )
                HorizontalDivider()
                SettingAction(
                    stringResource(R.string.s_diag),
                    stringResource(R.string.s_last_crash),
                    onOpenDiag,
                )
                HorizontalDivider()
                SettingAction(
                    stringResource(R.string.s_anti_uninstall),
                    if (com.local.bambi.admin.DeviceOwner.isUninstallBlocked(ctx)) {
                        stringResource(R.string.s_anti_uninstall_on)
                    } else {
                        stringResource(R.string.s_anti_uninstall_off)
                    },
                    onOpenAntiUninstall,
                )
                HorizontalDivider()
                SettingAction(
                    stringResource(R.string.s_compat),
                    stringResource(R.string.s_compat_hint),
                    onOpenCompat,
                )
            }
        }
    }
}

/**
 * 敏感应用兼容：部分银行/支付 App 检测到已启用的第三方无障碍服务会拒绝运行。
 * 这是对方的安全策略，App 不绕过；这里只说明影响并提供去系统无障碍设置的入口。
 */
@Composable
private fun SettingsSystemCompat(onBack: () -> Unit) {
    val ctx = LocalContext.current
    SettingsSubPage(stringResource(R.string.s_compat), onBack) {
        Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
            Column(
                Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    stringResource(R.string.s_compat_title),
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.primary,
                )
                Text(
                    stringResource(R.string.s_compat_body),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(6.dp))
                Button(
                    onClick = {
                        runCatching {
                            ctx.startActivity(
                                com.local.bambi.immersive.BambiAccessibilityService.settingsIntent(ctx)
                            )
                        }
                    },
                    modifier = Modifier.fillMaxWidth().height(50.dp),
                    shape = RoundedCornerShape(999.dp),
                ) {
                    Text(stringResource(R.string.s_compat_open))
                }
            }
        }
    }
}

@Composable
private fun SettingsSystemPerm(
    ctx: android.content.Context,
    perms: List<PermissionAudit.Item>,
    onBack: () -> Unit,
    onRequestAll: () -> Unit,
    onRequestCamera: () -> Unit,
) {
    val collarWorn = com.local.bambi.admin.DeviceOwner.isUninstallBlocked(ctx)
    var showNote by remember { mutableStateOf(false) }
    if (showNote) {
        PermissionConsentDialog(
            onConfirm = { showNote = false; onRequestAll() },
            onLater = { showNote = false },
        )
    }
    val missing = perms.count { !it.ok }
    val allGranted = missing == 0

    // 这一页不用 SettingsSubPage：它自带的 10dp 段距 + 大页头会把间隔撑开。
    // 按设计稿自己排：56dp 顶栏 → 4dp → 状态行 → 10dp → 主按钮 → 6dp → 说明 → 8dp → 分组。
    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Surface(onClick = onBack, shape = CircleShape, color = Color.Transparent) {
                Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                    Text("‹", fontSize = 24.sp, color = MaterialTheme.colorScheme.onSurface)
                }
            }
            Text(
                stringResource(R.string.s_permissions),
                fontSize = 19.sp,
                lineHeight = 26.sp,
                fontWeight = FontWeight.SemiBold,
            )
        }
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp)
                // 底部至少留 96dp：导航栏收起时 LocalNavInset 是 0，内容会钻到浮动导航栏底下
                .padding(bottom = 20.dp + maxOf(LocalNavInset.current, 96.dp)),
        ) {
            Spacer(Modifier.height(4.dp))
            // 状态与「权限说明」同一行：右边这个小入口不值得单独占一行，
            // 单独一行会在按钮和分组之间凭空多出 50dp 空白（§12.50）。
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (allGranted) stringResource(R.string.s_all_granted)
                    else stringResource(R.string.s_perm_missing, missing),
                    fontSize = 13.sp,
                    lineHeight = 21.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                if (!collarWorn) {
                    Text(
                        stringResource(R.string.s_perm_note),
                        fontSize = 13.sp,
                        lineHeight = 18.sp,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier
                            .clickable { showNote = true }
                            .padding(horizontal = 8.dp, vertical = 8.dp),
                    )
                }
            }
            // 戴着项圈：权限由激活时的 ADB shell 自动补齐，这里只读；
            // 没戴项圈：恢复一键补齐和单项“去开启”，否则玩家既点不了又找不到系统入口。
            if (!collarWorn) {
                Spacer(Modifier.height(10.dp))
                Button(
                    onClick = onRequestAll,
                    enabled = !allGranted,
                    modifier = Modifier.fillMaxWidth().height(50.dp),
                    shape = RoundedCornerShape(999.dp),
                ) {
                    Text(stringResource(R.string.s_grant_button), fontSize = 14.sp, lineHeight = 18.sp)
                }
            }
            val groups = listOf(
                "remind" to stringResource(R.string.pg_group_remind),
                "control" to stringResource(R.string.pg_group_control),
                "lock" to stringResource(R.string.pg_group_lock),
            )
            var first = true
            groups.forEach { (id, title) ->
                val items = perms.filter { it.group == id }
                if (items.isEmpty()) return@forEach
                Spacer(Modifier.height(if (first) 8.dp else 18.dp))
                first = false
                Text(
                    title,
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(start = 4.dp),
                )
                Spacer(Modifier.height(8.dp))
                Column(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(22.dp))
                        .background(MaterialTheme.colorScheme.surface)
                        .padding(horizontal = 18.dp),
                ) {
                    items.forEachIndexed { i, p ->
                        if (i > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        if (collarWorn) {
                            // 戴着项圈时只读：授权由戴上项圈时的 shell 完成。
                            PermissionRow(p.copy(actionLabel = null), onRequestCamera = {})
                        } else {
                            PermissionRow(p, onRequestCamera)
                        }
                    }
                }
            }

            // 厂商组：不是 Android 权限，单独一张卡
            Spacer(Modifier.height(18.dp))
            Text(
                stringResource(R.string.pg_vendor_group),
                fontSize = 12.sp,
                lineHeight = 16.sp,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(start = 4.dp),
            )
            Spacer(Modifier.height(8.dp))
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(22.dp))
                    .background(MaterialTheme.colorScheme.surface)
                    .padding(horizontal = 18.dp),
            ) {
                Column(Modifier.fillMaxWidth().padding(vertical = 12.dp)) {
                    Text(stringResource(R.string.pg_autostart_title), fontSize = 15.sp, lineHeight = 22.sp)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        PermissionAudit.autostartHint(),
                        fontSize = 12.sp,
                        lineHeight = 16.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(4.dp))
                }
            }
        }
    }
}
@Composable
private fun PermissionRow(p: PermissionAudit.Item, onRequestCamera: () -> Unit) {
    val ctx = LocalContext.current
    val granted = p.ok
    // 一行装得下就一行：左边名称，右边只有**一个**元素 —— 已允许是胶囊，未授权是「去允许」。
    // 以前把动作单独放第三行，每一行都多出一块空白，整页看着就散了。
    Column(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 10.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                p.title,
                fontSize = 15.sp,
                lineHeight = 22.sp,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(8.dp))
            if (granted) {
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = MaterialTheme.colorScheme.primaryContainer,
                ) {
                    Text(
                        stringResource(R.string.pg_granted),
                        fontSize = 12.sp,
                        lineHeight = 16.sp,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp),
                    )
                }
            } else {
                val label = p.actionLabel
                val intent = p.intent
                Text(
                    label ?: stringResource(R.string.pg_not_granted),
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .then(
                            if (label != null && (intent != null || p.refusedKey == "camera")) {
                                Modifier.clickable {
                                    if (p.refusedKey == "camera") {
                                        // 相机是运行时权限：直接弹系统授权框（onActivityResult 后由 ON_RESUME 刷新）
                                        onRequestCamera()
                                    } else if (p.refusedKey == "a11y") {
                                        runCatching {
                                            android.app.AlertDialog.Builder(ctx)
                                                .setTitle(R.string.a11y_guide_title)
                                                .setMessage(
                                                    ctx.getString(
                                                        R.string.a11y_guide_body,
                                                        ctx.getString(R.string.a11y_label),
                                                    ),
                                                )
                                                .setPositiveButton(R.string.a11y_guide_go) { _, _ ->
                                                    runCatching { ctx.startActivity(intent) }.onFailure {
                                                        runCatching {
                                                            ctx.startActivity(
                                                                com.local.bambi.immersive.BambiAccessibilityService
                                                                    .settingsIntentFallback(),
                                                            )
                                                        }.onFailure {
                                                            Toast.makeText(
                                                                ctx,
                                                                ctx.getString(R.string.a11y_open_failed),
                                                                Toast.LENGTH_SHORT,
                                                            ).show()
                                                        }
                                                    }
                                                }
                                                .setNegativeButton(android.R.string.cancel, null)
                                                .show()
                                        }
                                    } else {
                                        val opened = runCatching { ctx.startActivity(intent!!) }
                                        if (opened.isFailure) {
                                            // 只有真的打不开系统页才记"拒绝过"，误点/看完返回不把入口藏掉。
                                            p.refusedKey?.let { PermissionAudit.markRefused(ctx, it) }
                                            val fallback = Intent(
                                                android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                                android.net.Uri.fromParts("package", ctx.packageName, null),
                                            )
                                            val fallbackOk = runCatching { ctx.startActivity(fallback) }.isSuccess
                                            if (!fallbackOk) {
                                                Toast.makeText(
                                                    ctx,
                                                    ctx.getString(R.string.pg_open_failed),
                                                    Toast.LENGTH_LONG,
                                                ).show()
                                            }
                                        }
                                    }
                                }
                            } else Modifier,
                        )
                        .padding(horizontal = 4.dp, vertical = 10.dp),
                )
            }
        }
        // 未授权才需要一句后果；已允许不重复
        if (!granted) {
            Spacer(Modifier.height(2.dp))
            Text(
                p.detail,
                fontSize = 12.sp,
                lineHeight = 16.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
@Composable
private fun DiagnosticsCard(ctx: android.content.Context, reminders: List<Reminder>) {
    Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Column(Modifier.padding(18.dp)) {
            Text(
                stringResource(R.string.s_remind_count, reminders.count { it.enabled }),
                style = MaterialTheme.typography.bodyMedium,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                (runCatching { CrashLogger.last(ctx) }.getOrNull() ?: stringResource(R.string.s_no_crash)),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(14.dp))
            Button(
                onClick = { shareDiagnostics(ctx) },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(999.dp),
            ) {
                Text(stringResource(R.string.s_diag_export))
            }
            Spacer(Modifier.height(8.dp))
            OutlinedButton(
                onClick = { copyDiagnostics(ctx) },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(999.dp),
            ) {
                Text(stringResource(R.string.s_diag_copy))
            }
            Spacer(Modifier.height(8.dp))
            Text(
                stringResource(R.string.s_diag_export_desc),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

private fun shareDiagnostics(ctx: android.content.Context) {
    runCatching {
        val file = com.local.bambi.DiagnosticsReport.writeToCache(ctx)
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", file)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "Bambi diagnostics ${com.local.bambi.BuildConfig.VERSION_NAME}")
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newUri(ctx.contentResolver, "bambi-diagnostics", uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        ctx.startActivity(
            Intent.createChooser(send, ctx.getString(R.string.s_diag_export))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }.onFailure {
        com.local.bambi.DiagnosticsReport.recordExportFailure(ctx, it)
        Toast.makeText(
            ctx,
            ctx.getString(
                R.string.s_diag_export_failed_reason,
                "${it.javaClass.simpleName}: ${it.message ?: ""}".take(160),
            ),
            Toast.LENGTH_LONG,
        ).show()
    }
}

private fun copyDiagnostics(ctx: android.content.Context) {
    runCatching {
        val text = com.local.bambi.DiagnosticsReport.build(ctx)
        val cm = ctx.getSystemService(ClipboardManager::class.java)
            ?: error("no clipboard manager")
        cm.setPrimaryClip(ClipData.newPlainText("bambi-diagnostics", text))
        Toast.makeText(ctx, ctx.getString(R.string.s_diag_copied), Toast.LENGTH_SHORT).show()
    }.onFailure {
        com.local.bambi.DiagnosticsReport.recordExportFailure(ctx, it)
        Toast.makeText(
            ctx,
            ctx.getString(
                R.string.s_diag_export_failed_reason,
                "${it.javaClass.simpleName}: ${it.message ?: ""}".take(160),
            ),
            Toast.LENGTH_LONG,
        ).show()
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
private fun SettingsLanguage(ctx: android.content.Context, onBack: () -> Unit) {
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
            }
        }
    }
}

@Composable
private fun LanguageRow(label: String, selected: Boolean, onClick: () -> Unit) {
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
