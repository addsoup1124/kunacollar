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
import androidx.compose.ui.unit.sp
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
/**
 * 接管设置（三级）：分「播放期间」和「结束与标识」两组。
 *
 * 约束档也能进来：静音通知、手机制服是约束/支配共用的；
 * 接管屏幕、限制应用、离开记账仍然只对支配档显示。
 */
@Composable
fun ImmersiveFullCard(
    ctx: Context,
    onNeedPermission: (com.local.bambi.perm.PermNeed) -> Unit = {},
) {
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
        // 在点击线程**立即入队**（FIFO 顺序 = 点击顺序），保证与听完/锁定期等事件按意图先后执行；
        // 打开时由队列执行强制完整穿戴（两面壁纸），成功后才清旧待办；界面只在 IO 上等待结果。
        val result = runCatching {
            com.local.bambi.immersive.UniformQueue.submitUserToggle(app, on)
        }.getOrNull()
        uiScope.launch {
            val msg = withContext(Dispatchers.IO) {
                if (result == null) {
                    com.local.bambi.i18n.L.s(
                        R.string.uf_set_failed_generic,
                        "enqueue failed",
                    )
                } else runCatching { result.get() }.getOrElse {
                    val cause = it.cause ?: it
                    com.local.bambi.i18n.L.s(
                        R.string.uf_set_failed_generic,
                        cause.message ?: cause.javaClass.simpleName,
                    )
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
                    // 没「勿扰访问」时 QuietHour.start() 直接 return —— 开关点了等于没开，
                    // 而且玩家不会知道差在这一项。缺权限不要先把开关置为已开，直接拉去授权页。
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
                    } else {
                        ImmersivePrefs.setMuteNotifications(ctx, on)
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
                } else if (on && !com.local.bambi.perm.FeaturePermissionGate.ensureOrRequest(
                        ctx, com.local.bambi.perm.PermNeed.BLOCK_APPS, onNeedPermission,
                    )
                ) {
                    // 缺无障碍/悬浮窗/使用情况：已拉起对应系统设置页，开关保持关闭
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
                } else if (on && !com.local.bambi.perm.FeaturePermissionGate.ensureOrRequest(
                        ctx, com.local.bambi.perm.PermNeed.UNIFORM, onNeedPermission,
                    )
                ) {
                    // 缺「修改系统声音」：已拉起系统设置页，不把制服开关置为已开启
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
        // 统一弹窗风格（BambiDialog：22dp 圆角、通栏胶囊主按钮、44dp 次按钮、13sp 正文），
        // 不再使用 Material 默认 AlertDialog。
        BambiDialog(
            title = stringResource(R.string.m_uniform_no_preset_title),
            onDismissRequest = { confirmUniformNoPreset = false },
            content = {
                Text(
                    stringResource(R.string.m_uniform_no_preset_body),
                    fontSize = 13.sp,
                    lineHeight = 21.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            },
            actions = { _ ->
                BambiDialogPrimaryButton(
                    text = stringResource(R.string.m_uniform_no_preset_ok),
                    onClick = {
                        confirmUniformNoPreset = false
                        applyUniform(true)
                    },
                )
                Spacer(Modifier.height(6.dp))
                BambiDialogSecondaryButton(
                    text = stringResource(R.string.s_cancel),
                    onClick = { confirmUniformNoPreset = false },
                )
            },
        )
    }
}

/** 分组小标题（比如stringResource(R.string.m_sec_playback)）。 */
@Composable
internal fun GroupLabel(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 4.dp, bottom = 6.dp),
    )
}

/** 「限制应用」的一行状态字（带码的那种也走这里，保持只有一处）。 */
@Composable
internal fun LockStatus(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.primary,
    )
}

/** 「解除码」输入框 + 按钮。四个状态的输入长得一模一样，抽出来免得写四遍。 */
@Composable
internal fun CodeEntry(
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
internal fun SettingsCardSurface(content: @Composable ColumnScope.() -> Unit) {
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
internal fun SwitchRow(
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
internal fun PresetRow(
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
internal fun HeldAppsDialog(ctx: Context, onClose: () -> Unit) {
    val apps = remember {
        runCatching { loadLauncherApps(ctx).filter { it.first !in Held.NEVER } }
            .getOrDefault(emptyList())
    }
    BambiDialog(
        title = stringResource(R.string.m_pick_title),
        onDismissRequest = onClose,
        kicker = stringResource(R.string.m_block),
        scrollable = false,
        content = {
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
        actions = { _ ->
            BambiDialogPrimaryButton(stringResource(R.string.m_done), onClick = onClose)
        },
    )
}

/** 能点开的 App（带启动器入口的那些）。返回 (包名, 显示名)。 */
internal fun loadLauncherApps(ctx: Context): List<Pair<String, String>> {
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
