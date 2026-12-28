package com.local.bambi.ui

import android.widget.Toast

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.app.TimePickerDialog
import androidx.core.content.FileProvider
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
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

/** 设置页层级：主列表 0，二级页 1，三级页 2。用来决定前进/返回的滑动方向。 */
private fun settingsDepth(p: SettingsPage): Int {
    var depth = 0
    var cur = p
    while (cur != SettingsPage.MAIN && depth < 5) {
        cur = parentOf(cur)
        depth++
    }
    return depth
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
    /** 设置子页自己处理右滑返回，主页面才允许外层左右滑切 Tab。 */
    onSubpageChange: (Boolean) -> Unit = {},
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

    val isSubpage = page != SettingsPage.MAIN || editingPlanId != null
    LaunchedEffect(isSubpage) { onSubpageChange(isSubpage) }
    DisposableEffect(Unit) {
        onDispose { onSubpageChange(false) }
    }

    fun goBackPage() {
        if (page == SettingsPage.EDITOR) {
            editingPlanId = null
            page = SettingsPage.RESOURCE
        } else {
            page = parentOf(page)
        }
    }

    // 返回键：三级 → 二级 → 一级
    BackHandler(enabled = isSubpage) { goBackPage() }

    // 课程编辑器自己有未保存确认（返回键走编辑器的 requestBack）；编辑页不接管右滑返回，
    // 免得一滑就把未保存的修改/正在导入的曲目丢掉。
    val swipeBackEnabled = isSubpage && page != SettingsPage.EDITOR && editingPlanId == null
    Box(Modifier.fillMaxSize().horizontalPageSwipe(enabled = swipeBackEnabled) { dir ->
        // 设置子页只响应右滑返回；左滑不跨页，避免从三级页误跳到主级 Tab。
        if (dir < 0) goBackPage()
    }) {
    AnimatedContent(
        targetState = page,
        transitionSpec = {
            val fromDepth = settingsDepth(initialState)
            val toDepth = settingsDepth(targetState)
            if (fromDepth == toDepth) {
                fadeIn(tween(180)) togetherWith fadeOut(tween(140))
            } else {
                // 进入更深的页面：新页从右滑入；返回：新页从左滑入。
                val dir = if (toDepth > fromDepth) 1 else -1
                (slideInHorizontally(tween(260, easing = FastOutSlowInEasing)) { full ->
                    full * dir / 5
                } + fadeIn(tween(200))) togetherWith
                    (slideOutHorizontally(tween(260, easing = FastOutSlowInEasing)) { full ->
                        -full * dir / 5
                    } + fadeOut(tween(160)))
            }
        },
        label = "settingsPages",
        modifier = Modifier.fillMaxSize(),
    ) { currentPage ->
    when (currentPage) {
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
            ImmersiveFullCard(ctx, onNeedPermission = onNeedPermission)
        }
        SettingsPage.MODE_LOCKTERM -> SettingsSubPage(stringResource(R.string.s_lock_term), { page = SettingsPage.MODE }) {
            LockTermCard(ctx, onNeedPermission = onNeedPermission)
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
                                com.local.bambi.i18n.LocalePrefs.Lang.DE -> R.string.s_lang_de
                                com.local.bambi.i18n.LocalePrefs.Lang.PT -> R.string.s_lang_pt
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
