package com.local.bambi.ui

import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.unit.dp
import com.local.bambi.R
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.local.bambi.immersive.BambiAccessibilityService
import com.local.bambi.immersive.Held
import com.local.bambi.immersive.ImmersivePrefs
import com.local.bambi.immersive.LockTerm
import com.local.bambi.immersive.QuietHour
import com.local.bambi.immersive.Uniform
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 接管（二级）：三档用胶囊切换（和主页的计划切换一套），下面是"离开判定"状态。
 *
 * 选「全控」时如果无障碍还没开，**自动跳系统授权页**（不摆"去开通"这种字）。
 */
@Composable
fun ImmersiveModeCard(ctx: Context) {
    var tick by remember { mutableIntStateOf(0) }
    // 锁定期内点了不该点的东西：统一弹这个，别再只闪一条 Toast
    var blockedSwitch by remember { mutableStateOf(false) }
    val lifecycle = LocalLifecycleOwner.current
    DisposableEffect(lifecycle) {
        val obs = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                runCatching { BambiAccessibilityService.refreshEnabled(ctx) }
                tick++
            }
        }
        lifecycle.lifecycle.addObserver(obs)
        onDispose { lifecycle.lifecycle.removeObserver(obs) }
    }
    @Suppress("UNUSED_VARIABLE")
    val bump = tick
    val cooling = ImmersivePrefs.modeCooldownRemaining(ctx) > 0L
    LaunchedEffect(cooling) {
        if (cooling) {
            // 冷却到点后重绘，让变灰的降档按钮自动恢复可点
            while (true) {
                delay(60_000L)
                tick++
            }
        }
    }

    val mode = ImmersivePrefs.mode

    Card(
        Modifier.fillMaxWidth(),
        shape = androidx.compose.foundation.shape.RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    ) {
        Column(Modifier.padding(18.dp)) {
            // 自由模式没有每日计划，不允许「支配」；
            // 如果之前停在支配档，切到自由时自动落回沉浸。
            // 只在「计划」课程模式下才有约束/支配：自由模式没有每日任务，两档都无从生效。
            val allowDominant = ImmersivePrefs.dominantAvailable(ctx)
            LaunchedEffect(allowDominant) {
                if (!allowDominant && mode != ImmersivePrefs.Mode.OFF) {
                    ImmersivePrefs.setMode(ctx, ImmersivePrefs.Mode.OFF)
                }
            }
            val visible = ImmersivePrefs.Mode.entries.filter {
                allowDominant || it == ImmersivePrefs.Mode.OFF
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                visible.forEach { m ->
                    // 锁定期固定在支配；戴项圈/升档后 24h 冷却内不能降档 → 直接变灰不可点。
                    val blocked = ImmersivePrefs.modeBlockReason(ctx, m) != null
                    Pill(
                        text = m.label,
                        selected = mode == m,
                        modifier = Modifier.weight(1f),
                        enabled = !blocked,
                    ) {
                        if (!blocked) ImmersivePrefs.setMode(ctx, m)
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            Text(
                if (LockTerm.active) stringResource(R.string.m_locked_dom2) else mode.desc,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            // 「锁打卡」只看「锁」模块：三个档位下都出现（2026-12-13）。
            // 光开「锁」还不够：不是每个人都戴锁，这里再给一道开关。
            if (com.local.bambi.lock.LockVerify.switchVisible()) {
                Spacer(Modifier.height(8.dp))
                SwitchRow(
                    title = stringResource(R.string.m_lock_checkin),
                    subtitle = if (com.local.bambi.lock.LockVerify.checkinEnabled(ctx)) {
                        stringResource(R.string.m_lock_checkin_desc)
                    } else {
                        stringResource(R.string.m_lock_checkin_off)
                    },
                    checked = com.local.bambi.lock.LockVerify.checkinEnabled(ctx),
                ) { on ->
                    // 期内「锁打卡」也算支配档的设置，一律不许动（关掉就等于跳过拍照验证）
                    if (LockTerm.active) {
                        blockedSwitch = true
                    } else {
                        com.local.bambi.lock.LockVerify.setCheckinEnabled(ctx, on)
                        // 关掉开关时，把"听完但还挂着验证"的那天补上打卡，别让它僵在那
                        if (!on) com.local.bambi.lock.LockVerify.onGateDisabled(ctx)
                        if (on && !com.local.bambi.net.ApiPrefs.ready(ctx)) {
                            Toast.makeText(
                                ctx,
                                ctx.getString(R.string.m_lock_checkin_api),
                                Toast.LENGTH_LONG,
                            ).show()
                        }
                        tick++
                    }
                }
            }

        }
    }
    if (blockedSwitch) LockTermBlockedDialog { blockedSwitch = false }
}

/**
 * 接管设置（三级）：分「播放期间」和「结束与标识」两组。
 *
 * 约束档也能进来：静音通知、手机制服是约束/支配共用的；
 * 接管屏幕、限制应用、离开记账仍然只对支配档显示。
 */
@Composable
fun ImmersiveFullCard(ctx: Context) {
    var pickOpen by remember { mutableStateOf(false) }
    // 制服穿/脱要解码壁纸 + 写系统壁纸，放到 IO 去做，别卡界面
    val uiScope = rememberCoroutineScope()
    // 锁定期内「支配设置」**整块锁死**：任何一个开关、限制应用名单、常驻壁纸都不许动。
    // 用户明确要求"所有支配设置无法更改" —— 只挑两三个拦不算。
    var blockedSwitch by remember { mutableStateOf(false) }
    val mode = ImmersivePrefs.mode
    // 没有桌面「常驻壁纸」时，开启手机制服要先提醒：Android 14+ 读不回原壁纸，关闭后只能回系统默认。
    var confirmUniformNoPreset by remember { mutableStateOf(false) }

    fun applyUniform(on: Boolean) {
        // 穿/脱制服 = 解码壁纸 + 写系统壁纸 + 换铃声 + 切桌面名，全在主线程就是几秒卡顿。
        // 开关状态立刻落（界面马上有反馈），重活丢 IO，失败了再 Toast。
        val app = ctx.applicationContext
        ImmersivePrefs.setHoldUniformPref(ctx, on)
        uiScope.launch {
            val msg = withContext(Dispatchers.IO) {
                if (on) {
                    runCatching { Uniform.apply(app) }.getOrElse {
                        com.local.bambi.i18n.L.s(
                            R.string.uf_set_failed_generic,
                            it.message ?: it.javaClass.simpleName,
                        )
                    }
                } else {
                    runCatching { Uniform.restore(app) }
                    ""
                }
            }
            if (msg.isNotEmpty()) Toast.makeText(ctx, msg, Toast.LENGTH_LONG).show()
        }
    }

    Column(Modifier.fillMaxWidth()) {
        GroupLabel(stringResource(R.string.m_sec_playback))
        SettingsCardSurface {
            // 接管屏幕：支配专属
            if (mode == ImmersivePrefs.Mode.FULL) {
                SwitchRow(
                    title = stringResource(R.string.m_screen),
                    subtitle = stringResource(R.string.m_screen_desc),
                    checked = ImmersivePrefs.holdScreen,
                ) { on ->
                    if (LockTerm.active) blockedSwitch = true
                    else ImmersivePrefs.setHoldScreen(ctx, on)
                }
            }

            SwitchRow(
                title = stringResource(R.string.m_silence),
                subtitle = stringResource(R.string.m_silence_desc),
                checked = ImmersivePrefs.muteNotifications,
            ) { on ->
                if (LockTerm.active) {
                    blockedSwitch = true
                } else {
                    ImmersivePrefs.setMuteNotifications(ctx, on)
                    // 没「勿扰访问」时 QuietHour.start() 直接 return —— 开关点了等于没开，
                    // 而且玩家不会知道差在这一项。打开时直接拉去授权页。
                    if (on && !QuietHour.available(ctx)) {
                        Toast.makeText(
                            ctx, ctx.getString(R.string.m_silence_no_perm), Toast.LENGTH_LONG,
                        ).show()
                        runCatching {
                            ctx.startActivity(
                                Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)
                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            )
                        }
                    }
                }
            }

            // 限制应用：约束与支配共用（2026-12-13）
            SwitchRow(
                title = stringResource(R.string.m_block),
                subtitle = when {
                    LockTerm.active -> stringResource(R.string.m_block_locked)
                    ImmersivePrefs.heldPackages.isEmpty() -> stringResource(R.string.m_block_none)
                    else -> stringResource(R.string.m_block_selected_count, ImmersivePrefs.heldPackages.size)
                },
                checked = LockTerm.active || ImmersivePrefs.holdApps,
            ) { on ->
                if (LockTerm.active) {
                    // 期内关掉等于把整期的锁拆了，所以这里不让动。
                    blockedSwitch = true
                } else {
                    ImmersivePrefs.setHoldApps(ctx, on)
                    // 第一次打开时自动勾好娱乐类 App（通讯/系统由白名单排除）
                    if (on && ImmersivePrefs.heldPackages.isEmpty()) {
                        ImmersivePrefs.setHeldPackages(ctx, Held.suggested(ctx).toSet())
                    }
                }
            }

            if (ImmersivePrefs.holdApps) {
                Text(
                    stringResource(R.string.m_block_manage),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .padding(start = 2.dp, bottom = 8.dp)
                        .clickable {
                            // 名单也算接管设置：期内一个都不许增删（减掉一个就是拆锁）
                            if (LockTerm.active) blockedSwitch = true else pickOpen = true
                        },
                )
            }
        }

        GroupLabel(stringResource(R.string.m_sec_end))
        SettingsCardSurface {
            // 壁纸池为空（没导入壁纸包、也不是完整包）时整项置灰：
            // 制服靠池子抽图，没有池子点了只会得到一句"没有可用壁纸"。
            val wallPoolOk = remember { Uniform.hasWallPool(ctx) }
            SwitchRow(
                title = stringResource(R.string.m_uniform),
                subtitle = when {
                    !wallPoolOk -> stringResource(R.string.res_wall_need)
                    LockTerm.active -> stringResource(R.string.m_uniform_locked)
                    ImmersivePrefs.holdUniform -> stringResource(R.string.m_uniform_on)
                    else -> stringResource(R.string.m_uniform_desc)
                },
                checked = wallPoolOk && (LockTerm.active || ImmersivePrefs.holdUniform),
                enabled = wallPoolOk,
            ) { on ->
                if (LockTerm.active) {
                    blockedSwitch = true
                } else if (on && !Uniform.hasPreset(ctx, Uniform.PresetTarget.DESK)) {
                    confirmUniformNoPreset = true
                } else {
                    applyUniform(on)
                }
            }

            // 常驻壁纸要在开启手机制服之前就能设置：否则「开启后才知道要设」会变成死循环
            // （不设就没提醒，设了才看得到入口）。只要壁纸池在，就一直显示两行。
            if (wallPoolOk) {
                // 常驻壁纸：Android 14 起系统不允许应用读取原壁纸，
                // 所以要有一个"脱下之后用哪张"的明确目标，否则只能回系统默认。
                // 桌面 / 锁屏分开选（2026-12-13）：制服本身就是两张图，脱下时也各回各的。
                var presetVer by remember { mutableIntStateOf(0) }
                val deskSet = remember(presetVer) { Uniform.hasPreset(ctx, Uniform.PresetTarget.DESK) }
                val lockSet = remember(presetVer) { Uniform.hasPreset(ctx, Uniform.PresetTarget.LOCK) }
                val deskPicker = rememberLauncherForActivityResult(
                    ActivityResultContracts.PickVisualMedia()
                ) { uri ->
                    if (uri == null) return@rememberLauncherForActivityResult
                    val msg = Uniform.setPreset(ctx, uri, Uniform.PresetTarget.DESK)
                    Toast.makeText(
                        ctx,
                        msg.ifEmpty { ctx.getString(R.string.m_standby_saved_desk) },
                        Toast.LENGTH_SHORT,
                    ).show()
                    presetVer++
                }
                val lockPicker = rememberLauncherForActivityResult(
                    ActivityResultContracts.PickVisualMedia()
                ) { uri ->
                    if (uri == null) return@rememberLauncherForActivityResult
                    val msg = Uniform.setPreset(ctx, uri, Uniform.PresetTarget.LOCK)
                    Toast.makeText(
                        ctx,
                        msg.ifEmpty { ctx.getString(R.string.m_standby_saved_lock) },
                        Toast.LENGTH_SHORT,
                    ).show()
                    presetVer++
                }
                PresetRow(
                    title = stringResource(R.string.m_standby_desk),
                    subtitle = if (deskSet) stringResource(R.string.m_standby_set)
                    else stringResource(R.string.m_standby_unset),
                    action = stringResource(R.string.m_choose),
                    onPick = {
                        if (LockTerm.active) blockedSwitch = true
                        else deskPicker.launch(
                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                        )
                    },
                    clearLabel = stringResource(R.string.m_clear),
                    onClear = if (deskSet) {
                        {
                            if (LockTerm.active) blockedSwitch = true
                            else {
                                Uniform.clearPreset(ctx, Uniform.PresetTarget.DESK)
                                presetVer++
                            }
                        }
                    } else null,
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f))
                PresetRow(
                    title = stringResource(R.string.m_standby_lock),
                    subtitle = if (lockSet) stringResource(R.string.m_standby_set)
                    else stringResource(R.string.m_standby_unset),
                    action = stringResource(R.string.m_choose),
                    onPick = {
                        if (LockTerm.active) blockedSwitch = true
                        else lockPicker.launch(
                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                        )
                    },
                    clearLabel = stringResource(R.string.m_clear),
                    onClear = if (lockSet) {
                        {
                            if (LockTerm.active) blockedSwitch = true
                            else {
                                Uniform.clearPreset(ctx, Uniform.PresetTarget.LOCK)
                                presetVer++
                            }
                        }
                    } else null,
                )
            }
        }
    }

    if (pickOpen) {
        HeldAppsDialog(ctx) { pickOpen = false }
    }
    if (blockedSwitch) LockTermBlockedDialog { blockedSwitch = false }
    if (confirmUniformNoPreset) {
        AlertDialog(
            onDismissRequest = { confirmUniformNoPreset = false },
            title = { Text(stringResource(R.string.m_uniform_no_preset_title)) },
            text = { Text(stringResource(R.string.m_uniform_no_preset_body)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmUniformNoPreset = false
                    applyUniform(true)
                }) { Text(stringResource(R.string.m_uniform_no_preset_ok)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmUniformNoPreset = false }) {
                    Text(stringResource(R.string.s_cancel))
                }
            },
        )
    }
}

/** 分组小标题（比如stringResource(R.string.m_sec_playback)）。 */
@Composable
private fun GroupLabel(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 4.dp, bottom = 6.dp),
    )
}

/** 「限制应用」的一行状态字（带码的那种也走这里，保持只有一处）。 */
@Composable
private fun LockStatus(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.primary,
    )
}

/** 「解除码」输入框 + 按钮。四个状态的输入长得一模一样，抽出来免得写四遍。 */
@Composable
private fun CodeEntry(
    value: String,
    onValue: (String) -> Unit,
    error: Boolean,
    errorText: String = stringResource(R.string.m_code_wrong),
    label: String,
    action: String,
    onSubmit: () -> Unit,
) {
    Spacer(Modifier.height(8.dp))
    OutlinedTextField(
        value = value,
        onValueChange = onValue,
        singleLine = true,
        label = { Text(label) },
        isError = error,
        modifier = Modifier.fillMaxWidth(),
    )
    if (error) {
        Text(
            errorText,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.error,
        )
    }
    TextButton(onClick = onSubmit) { Text(action) }
}

/** 统一的卡片外壳，跟设置里其他页一致。 */
@Composable
private fun SettingsCardSurface(content: @Composable ColumnScope.() -> Unit) {
    Card(
        Modifier.fillMaxWidth(),
        shape = androidx.compose.foundation.shape.RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    ) {
        Column(Modifier.padding(horizontal = 18.dp, vertical = 6.dp), content = content)
    }
}

/**
 * 锁定期（三级）。
 *
 * 开关默认关着；关着时不显示任何进度。
 * 打开开关后先选目标：1/3/7 天，或「完成本轮计划」；选完才正式生效。
 * 生效期间把开关关掉 = 紧急停止（需要确认）。
 */
@Composable
fun LockTermCard(ctx: Context) {
    var lockCode by remember { mutableStateOf("") }
    // null = 没错误；非 null = 错误提示（输错 / 码已过期）
    var lockCodeError by remember { mutableStateOf<String?>(null) }
    var picking by remember { mutableStateOf(false) }
    // 期内「锁定期」内部的设置（开关本身、完成校验）也不许动 —— 用户要求只有
    // "完成本期" 和 "重置进度" 两条路能解锁
    var blockedSwitch by remember { mutableStateOf(false) }

    Card(
        Modifier.fillMaxWidth(),
        shape = androidx.compose.foundation.shape.RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    ) {
        Column(Modifier.padding(horizontal = 18.dp, vertical = 6.dp)) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f).padding(end = 14.dp)) {
                    Text(stringResource(R.string.m_lock_term), style = MaterialTheme.typography.titleSmall)
                    Text(
                        when {
                            LockTerm.active && LockTerm.codeReady -> stringResource(R.string.m_term_counted, LockTerm.countedDays)
                            LockTerm.active -> LockTerm.progressText() +
                                if (LockTerm.byPlan) stringResource(R.string.m_term_until_round) else ""
                            else -> stringResource(R.string.m_term_off)
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(
                    checked = LockTerm.active,
                    onCheckedChange = { checked ->
                        if (checked) {
                            picking = true
                        } else if (LockTerm.active) {
                            // 期内不许关：中止本期只有「重置进度」一条路（会记一次放弃）
                            blockedSwitch = true
                        }
                    },
                )
            }

            // 还没开始：选目标。开关保持关闭，选完才生效。
            if (!LockTerm.active && picking) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f))
                Spacer(Modifier.height(14.dp))

                // 「完成校验」放在"确定阶段"：这是开期前要定下来的事 ——
                // 期内播完是否要输码换 24 小时自由。开期之后它就锁死了，改不了。
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f).padding(end = 14.dp)) {
                        Text(stringResource(R.string.m_verify), style = MaterialTheme.typography.titleSmall)
                        Text(
                            stringResource(R.string.m_verify_desc),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = ImmersivePrefs.requireCode,
                        onCheckedChange = { on -> ImmersivePrefs.setRequireCode(ctx, on) },
                    )
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f))
                Spacer(Modifier.height(14.dp))

                Text(
                    stringResource(R.string.m_by_days),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(1, 3, 7).forEach { d ->
                        Pill(
                            text = stringResource(R.string.m_days_n, d),
                            selected = false,
                            modifier = Modifier.weight(1f),
                        ) {
                            picking = false
                            val why = LockTerm.start(ctx, d)
                            if (why.isNotEmpty()) {
                                Toast.makeText(ctx, why, Toast.LENGTH_LONG).show()
                            }
                        }
                    }
                }

                Spacer(Modifier.height(16.dp))
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f))
                Spacer(Modifier.height(14.dp))

                Text(
                    stringResource(R.string.m_by_round),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(8.dp))
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surface,
                    border = androidx.compose.foundation.BorderStroke(
                        1.dp,
                        MaterialTheme.colorScheme.outlineVariant,
                    ),
                    onClick = {
                        picking = false
                        val why = LockTerm.start(
                            ctx,
                            LockTerm.remainingDaysInRound(ctx).coerceAtLeast(1),
                            byPlan = true,
                        )
                        if (why.isNotEmpty()) {
                            Toast.makeText(ctx, why, Toast.LENGTH_LONG).show()
                        }
                    },
                ) {
                    Row(
                        Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f).padding(end = 14.dp)) {
                            Text(stringResource(R.string.m_finish_round), style = MaterialTheme.typography.titleSmall)
                            Text(
                                stringResource(R.string.m_finish_round_desc),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Text(
                            "›",
                            style = MaterialTheme.typography.titleLarge,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }

                Text(
                    stringResource(R.string.m_start_note1) +
                        stringResource(R.string.m_start_note2),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 12.dp),
                )

                Text(
                    stringResource(R.string.m_cancel),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .padding(top = 12.dp, bottom = 8.dp)
                        .clickable { picking = false },
                )
            }
            // ---- 限制应用 / 解除码 ----
            //
            // 这一整块都放在「锁定期」页：它和期是同一件事，玩家是听完当天音频
            // 才来拿码的，码在哪儿他就该在哪一页看到。「支配设置」那边只留开关
            // 和名单，不再出现任何码。
            //
            // 每种状态只写一行状态字 + （有码时）一个输入框，
            // 不再把同一个码同时写在标题、说明和状态行上。
            if (ImmersivePrefs.holdApps) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f))
                Spacer(Modifier.height(12.dp))

                val n = ImmersivePrefs.heldPackages.size
                val restricted = Held.held || LockTerm.active

                when {
                    // 期内 · 整期走完：期末码
                    LockTerm.active && LockTerm.codeReady -> {
                        LockStatus(stringResource(R.string.m_status_term_code, n, LockTerm.code))
                        CodeEntry(
                            value = lockCode,
                            onValue = {
                                lockCode = it
                                lockCodeError = null
                            },
                            error = lockCodeError != null,
                            errorText = lockCodeError ?: "",
                            label = stringResource(R.string.m_enter_release),
                            action = stringResource(R.string.m_end_term),
                            onSubmit = {
                                val ok = LockTerm.tryRelease(ctx, lockCode)
                                lockCodeError = if (ok) null else ctx.getString(R.string.m_code_wrong)
                                if (ok) lockCode = ""
                            },
                        )
                    }
                    // 期内 · 今天听完：当日码
                    LockTerm.active && !LockTerm.codeReady && LockTerm.dailyCodeReady -> {
                        LockStatus(stringResource(R.string.m_status_daily_code, n, LockTerm.dailyCode))
                        CodeEntry(
                            value = lockCode,
                            onValue = {
                                lockCode = it
                                lockCodeError = null
                            },
                            error = lockCodeError != null,
                            errorText = lockCodeError ?: "",
                            label = stringResource(R.string.m_enter_daily),
                            action = stringResource(R.string.m_release_24h),
                            onSubmit = {
                                when (LockTerm.tryDailyRelease(ctx, lockCode)) {
                                    LockTerm.DailyReleaseResult.OK -> {
                                        lockCodeError = null
                                        lockCode = ""
                                    }
                                    LockTerm.DailyReleaseResult.EXPIRED ->
                                        lockCodeError = ctx.getString(R.string.m_daily_code_expired)
                                    else -> lockCodeError = ctx.getString(R.string.m_code_wrong)
                                }
                            },
                        )
                    }
                    // 期内 · 还没拿到今天的码
                    LockTerm.active ->
                        LockStatus(stringResource(R.string.m_status_term_running, n))
                    // 期外 · 正在播放：只在这段时间里拦，播完自动解除
                    Held.held ->
                        LockStatus(stringResource(R.string.m_status_blocked, n))
                    // 期外 · 还没开始播
                    else ->
                        LockStatus(stringResource(R.string.m_status_selected, n))
                }

                // 全屏拦截页被系统拒绝过（小米没给「后台弹出界面」）。
                // 这时只能把人退回桌面（并会发一条通知说明原因），把情况和修法写出来。
                if (BambiAccessibilityService.overlayDenied && restricted) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        stringResource(R.string.m_block_warn1) +
                            stringResource(R.string.m_block_warn2),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }

                // 无障碍服务没在跑 = 限制完全不生效。常见于：把 bambi 从最近任务里划掉之后
                // 系统没把服务拉回来（国产系统尤其），或者被省电策略清掉。
                if (ImmersivePrefs.mode == ImmersivePrefs.Mode.FULL &&
                    !BambiAccessibilityService.usable()
                ) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        stringResource(R.string.m_a11y_warn1) +
                            stringResource(R.string.m_a11y_warn2) +
                            stringResource(R.string.m_a11y_warn3),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                Spacer(Modifier.height(12.dp))
            }

            // 正在跑：说明
            if (LockTerm.active && !LockTerm.codeReady) {
                Text(
                    stringResource(R.string.m_term_note),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = 12.dp),
                )
            }
        }
    }

    if (blockedSwitch) LockTermBlockedDialog { blockedSwitch = false }
}

@Composable
private fun SwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    enabled: Boolean = true,
    onChange: (Boolean) -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 14.dp)) {
            Text(
                title,
                style = MaterialTheme.typography.titleSmall,
                // 置灰不是隐藏：让玩家知道功能存在、缺什么（规格 §3.6）
                color = if (enabled) MaterialTheme.colorScheme.onSurface
                else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
            )
            Text(
                subtitle,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(checked = checked, onCheckedChange = onChange, enabled = enabled)
    }
}

/** 一行「标题 + 说明 + 选择 + 清除」的常驻壁纸条目（桌面 / 锁屏各一行）。 */
@Composable
private fun PresetRow(
    title: String,
    subtitle: String,
    action: String,
    onPick: () -> Unit,
    clearLabel: String,
    onClear: (() -> Unit)?,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 8.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(
                subtitle,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        TextButton(onClick = onPick) {
            Text(
                "$action ›",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
            )
        }
        if (onClear != null) {
            TextButton(onClick = onClear) {
                Text(
                    clearLabel,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.outline,
                )
            }
        }
    }
}

/** 选择要限制的应用。通讯/系统 App 已在 [Held.NEVER] 里过滤掉，不显示也不能选。 */
@Composable
private fun HeldAppsDialog(ctx: Context, onClose: () -> Unit) {
    val apps = remember {
        runCatching { loadLauncherApps(ctx).filter { it.first !in Held.NEVER } }
            .getOrDefault(emptyList())
    }
    AlertDialog(
        onDismissRequest = onClose,
        confirmButton = { TextButton(onClick = onClose) { Text(stringResource(R.string.m_done)) } },
        title = { Text(stringResource(R.string.m_pick_title)) },
        text = {
            Column {
                Text(
                    stringResource(R.string.m_pick_note),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = 6.dp),
                )
                Text(
                    stringResource(R.string.m_pick_auto),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .clickable {
                            runCatching {
                                ImmersivePrefs.setHeldPackages(ctx, Held.suggested(ctx).toSet())
                            }
                        }
                        .padding(bottom = 6.dp),
                )
                if (apps.isEmpty()) {
                    Text(stringResource(R.string.m_pick_fail))
                } else {
                    LazyColumn(Modifier.heightIn(max = 400.dp)) {
                        items(apps, key = { it.first }) { (pkg, label) ->
                            val on = ImmersivePrefs.heldPackages.contains(pkg)
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .clickable { ImmersivePrefs.setHeldPackage(ctx, pkg, !on) }
                                    .padding(vertical = 2.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    label,
                                    style = MaterialTheme.typography.bodyMedium,
                                    modifier = Modifier.weight(1f),
                                )
                                Checkbox(checked = on, onCheckedChange = null)
                            }
                        }
                    }
                }
            }
        },
    )
}

/** 能点开的 App（带启动器入口的那些）。返回 (包名, 显示名)。 */
private fun loadLauncherApps(ctx: Context): List<Pair<String, String>> {
    val pm = ctx.packageManager
    val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
    return pm.queryIntentActivities(intent, 0)
        .mapNotNull { ri ->
            val info = ri.activityInfo?.applicationInfo ?: return@mapNotNull null
            val pkg = info.packageName
            if (pkg == ctx.packageName) return@mapNotNull null
            pkg to runCatching { pm.getApplicationLabel(info).toString() }.getOrDefault(pkg)
        }
        .distinctBy { it.first }
        .sortedBy { it.second }
}
