package com.local.bambi.ui

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.Surface
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.local.bambi.R
import com.local.bambi.admin.Collar
import com.local.bambi.admin.DeviceOwner
import com.local.bambi.admin.ShizukuShell
import com.local.bambi.admin.WirelessAdb
import com.local.bambi.immersive.BambiAccessibilityService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 摘项圈时的拒绝弹窗。
 *
 * 不用 Material 默认 AlertDialog：与全站卡片不是一套（见 Common.kt 的 PermissionConsentDialog）。
 * 形状/留白/字号/按钮照「设计令牌 v5」：腮红粉底上的纯白卡片、22dp 圆角、主色胶囊通栏按钮、Figtree。
 */
@Composable
internal fun CollarRefusalDialog(onDismiss: () -> Unit) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier
                .padding(horizontal = 20.dp)
                .fillMaxWidth(0.88f)
                .widthIn(max = 460.dp),
            shape = RoundedCornerShape(22.dp),
            color = MaterialTheme.colorScheme.surface,
        ) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .padding(22.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Box(
                        Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primary),
                    )
                    Text(
                        stringResource(R.string.ug_tag),
                        fontSize = 11.sp,
                        lineHeight = 16.sp,
                        letterSpacing = 1.2.sp,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                Spacer(Modifier.height(12.dp))
                Text(
                    stringResource(R.string.au_off_title),
                    fontSize = 20.sp,
                    lineHeight = 27.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Spacer(Modifier.height(10.dp))
                val bodyScroll = rememberScrollState()
                val acknowledged = rememberScrollToEndAcknowledged(bodyScroll)
                BambiScrollArea(state = bodyScroll, maxHeight = 360.dp) {
                    Text(
                        stringResource(R.string.au_off_body),
                        fontSize = 14.sp,
                        lineHeight = 23.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                CollarDialogPrimaryButton(
                    text = stringResource(R.string.au_off_only_ok),
                    onClick = onDismiss,
                    enabled = acknowledged,
                )
            }
        }
    }
}

/**
 * 戴上项圈前的二次确认弹窗，防止误触。样式与 CollarRefusalDialog / 全站卡片一致：
 * 纯白 22dp 圆角卡片 + Figtree + 主色胶囊通栏主按钮；下面一个轻量的「取消」。
 */
@Composable
internal fun CollarConfirmDialog(
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
    showDoWarning: Boolean = false,
) {
    Dialog(
        onDismissRequest = onCancel,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier
                .padding(horizontal = 20.dp)
                .fillMaxWidth(0.88f)
                .widthIn(max = 460.dp),
            shape = RoundedCornerShape(22.dp),
            color = MaterialTheme.colorScheme.surface,
        ) {
            Column(Modifier.fillMaxWidth().padding(22.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Box(
                        Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primary),
                    )
                    Text(
                        stringResource(R.string.au_title),
                        fontSize = 11.sp,
                        lineHeight = 16.sp,
                        letterSpacing = 1.2.sp,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                Spacer(Modifier.height(12.dp))
                Text(
                    stringResource(R.string.au_auto_confirm_title),
                    fontSize = 20.sp,
                    lineHeight = 27.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Spacer(Modifier.height(10.dp))
                // 固定正文视口 + 内部滚动；标题与底部按钮固定，不再把整张弹窗撑到满屏。
                val bodyScroll = rememberScrollState()
                val acknowledged = rememberScrollToEndAcknowledged(bodyScroll)
                BambiScrollArea(state = bodyScroll, maxHeight = 360.dp) {
                    // 这个弹窗每次打开都按「已摘下次数」给不同的提示（累计数值本身不显示）
                    val state = Collar.state(LocalContext.current)
                    val stage = when {
                        state.permanent -> stringResource(R.string.au_close_permanent)
                        state.closes <= 0 -> stringResource(R.string.au_wear_stage_first)
                        state.isFinalWear ->
                            stringResource(R.string.au_wear_stage_permanent)
                        else -> stringResource(
                            R.string.au_wear_stage_need,
                            (Collar.requiredMsForClose(state.closes + 1) / 3_600_000L).toInt(),
                        )
                    }
                    Text(
                        stringResource(R.string.au_auto_confirm_body, stage),
                        fontSize = 14.sp,
                        lineHeight = 23.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (showDoWarning) {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            stringResource(R.string.au_auto_confirm_do_warning),
                            fontSize = 12.sp,
                            lineHeight = 19.sp,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        stringResource(R.string.au_batch_grant_disclosure),
                        fontSize = 12.sp,
                        lineHeight = 19.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        stringResource(R.string.au_batch_grant_security_note),
                        fontSize = 12.sp,
                        lineHeight = 19.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                // 初始灰色不可点；滑到正文最底部视为已知情，主按钮才激活。取消始终可用。
                CollarDialogPrimaryButton(
                    text = stringResource(R.string.au_auto_confirm_ok),
                    onClick = onConfirm,
                    enabled = acknowledged,
                )
                CollarDialogSecondaryButton(text = stringResource(R.string.s_cancel), onClick = onCancel)
            }
        }
    }
}

/**
 * 无障碍未开启时的操作指引：在跳系统无障碍设置之前把路径写清楚，
 * 不让玩家到系统页面里摸黑找（HyperOS / MIUI 在 通用 → 已下载的应用）。
 */
@Composable
internal fun CollarA11yGuideDialog(onGo: () -> Unit, onCancel: () -> Unit) {
    Dialog(
        onDismissRequest = onCancel,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier
                .padding(horizontal = 20.dp)
                .fillMaxWidth(0.88f)
                .widthIn(max = 460.dp),
            shape = RoundedCornerShape(22.dp),
            color = MaterialTheme.colorScheme.surface,
        ) {
            Column(Modifier.fillMaxWidth().padding(22.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Box(
                        Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primary),
                    )
                    Text(
                        stringResource(R.string.au_title),
                        fontSize = 11.sp,
                        lineHeight = 16.sp,
                        letterSpacing = 1.2.sp,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                Spacer(Modifier.height(12.dp))
                Text(
                    stringResource(R.string.au_a11y_guide_title),
                    fontSize = 20.sp,
                    lineHeight = 27.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Spacer(Modifier.height(10.dp))
                val bodyScroll = rememberScrollState()
                val acknowledged = rememberScrollToEndAcknowledged(bodyScroll)
                BambiScrollArea(state = bodyScroll, maxHeight = 360.dp) {
                    Text(
                        stringResource(R.string.au_a11y_guide_body),
                        fontSize = 14.sp,
                        lineHeight = 23.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                CollarDialogPrimaryButton(
                    text = stringResource(R.string.au_a11y_guide_go),
                    onClick = onGo,
                    enabled = acknowledged,
                )
                CollarDialogSecondaryButton(text = stringResource(R.string.s_cancel), onClick = onCancel)
            }
        }
    }
}

// ---------------- 关闭阶梯（2026-12-20） ----------------

/** 关闭项圈时弹出的四种情况。 */
internal sealed interface CollarOffDialog {
    /** 时长已达标（第 1 次为免费豁免）：确认后解除。 */
    data class Confirm(val closeNumber: Int, val requiredMs: Long) : CollarOffDialog
    /** 累计收听时长不够。 */
    data class Blocked(val closeNumber: Int, val requiredMs: Long) : CollarOffDialog
    /** 已经永久佩戴。 */
    data object PermanentBlocked : CollarOffDialog
}

/** 把毫秒时长写成当前的「X 小时 Y 分」，复用已有的 duration_* 三语文案。 */
@Composable
internal fun describeMs(ms: Long): String {
    val totalMinutes = ms.coerceAtLeast(0L) / 60_000L
    val hours = (totalMinutes / 60L).toInt()
    val minutes = (totalMinutes % 60L).toInt()
    return when {
        hours > 0 && minutes > 0 -> stringResource(R.string.duration_hour_min, hours, minutes)
        hours > 0 -> stringResource(R.string.duration_hour, hours)
        else -> stringResource(R.string.duration_min, minutes)
    }
}

/** 统一弹窗外壳，沿用 CollarRefusalDialog 的卡片样式。 */
@Composable
internal fun CollarDialogShell(
    title: String,
    onDismiss: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier
                .padding(horizontal = 20.dp)
                .fillMaxWidth(0.88f)
                .widthIn(max = 460.dp),
            shape = RoundedCornerShape(22.dp),
            color = MaterialTheme.colorScheme.surface,
        ) {
            Column(Modifier.fillMaxWidth().padding(22.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Box(
                        Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primary),
                    )
                    Text(
                        stringResource(R.string.au_title),
                        fontSize = 11.sp,
                        lineHeight = 16.sp,
                        letterSpacing = 1.2.sp,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                Spacer(Modifier.height(12.dp))
                Text(
                    title,
                    fontSize = 20.sp,
                    lineHeight = 27.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Spacer(Modifier.height(10.dp))
                content()
            }
        }
    }
}

@Composable
internal fun CollarDialogBody(text: String) {
    Text(
        text,
        fontSize = 14.sp,
        lineHeight = 23.sp,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
internal fun CollarDialogPrimaryButton(text: String, onClick: () -> Unit, enabled: Boolean = true) {
    Spacer(Modifier.height(20.dp))
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.fillMaxWidth().height(50.dp),
        shape = RoundedCornerShape(999.dp),
    ) {
        Text(text, fontSize = 14.sp, lineHeight = 18.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
internal fun CollarDialogSecondaryButton(text: String, onClick: () -> Unit) {
    Spacer(Modifier.height(4.dp))
    TextButton(onClick = onClick, modifier = Modifier.fillMaxWidth().height(44.dp)) {
        Text(
            text,
            fontSize = 14.sp,
            lineHeight = 18.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
internal fun CollarOffConfirmDialog(
    dlg: CollarOffDialog.Confirm,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
) {
    CollarDialogShell(title = stringResource(R.string.au_close_title), onDismiss = onCancel) {
        if (dlg.closeNumber <= 1) {
            CollarDialogBody(stringResource(R.string.au_close_body_free))
        } else {
            CollarDialogBody(
                stringResource(
                    R.string.au_close_body,
                    dlg.closeNumber,
                    describeMs(dlg.requiredMs),
                )
            )
        }
        CollarDialogPrimaryButton(stringResource(R.string.au_close_ok), onConfirm)
        CollarDialogSecondaryButton(stringResource(R.string.s_cancel), onCancel)
    }
}

@Composable
internal fun CollarOffBlockedDialog(dlg: CollarOffDialog.Blocked, onDismiss: () -> Unit) {
    CollarDialogShell(title = stringResource(R.string.au_close_block_title), onDismiss = onDismiss) {
        CollarDialogBody(
            stringResource(
                R.string.au_close_block_body,
                dlg.closeNumber,
                describeMs(dlg.requiredMs),
            )
        )
        CollarDialogPrimaryButton(stringResource(R.string.au_off_only_ok), onDismiss)
    }
}

@Composable
internal fun CollarModeControl(
    mode: DeviceOwner.AdminMode,
    enabled: Boolean,
    onPick: (DeviceOwner.AdminMode) -> Unit,
) {
    Row(
        Modifier
            .alpha(if (enabled) 1f else 0.55f)
            .clip(RoundedCornerShape(999.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CollarModeSegment(
            label = stringResource(R.string.au_mode_short_standard),
            selected = mode == DeviceOwner.AdminMode.DO,
            enabled = enabled,
            onClick = { onPick(DeviceOwner.AdminMode.DO) },
        )
        CollarModeSegment(
            label = stringResource(R.string.au_mode_short_private),
            selected = mode == DeviceOwner.AdminMode.PO,
            enabled = enabled,
            onClick = { onPick(DeviceOwner.AdminMode.PO) },
        )
    }
}

@Composable
internal fun CollarModeSegment(
    label: String,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        modifier = Modifier
            .height(34.dp)
            .clip(RoundedCornerShape(999.dp))
            .clickable(enabled = enabled, onClick = onClick),
        shape = RoundedCornerShape(999.dp),
        color = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
    ) {
        Box(
            Modifier.padding(horizontal = 18.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                label,
                fontSize = 12.sp,
                lineHeight = 16.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                color = if (selected) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
internal fun CollarModeDialog(
    selected: DeviceOwner.AdminMode,
    onSelect: (DeviceOwner.AdminMode) -> Unit,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    CollarDialogShell(title = stringResource(R.string.au_mode_title), onDismiss = onDismiss) {
        CollarDialogBody(stringResource(R.string.au_mode_body))
        Spacer(Modifier.height(14.dp))
        CollarModeOption(
            title = stringResource(R.string.au_mode_standard_title),
            desc = stringResource(R.string.au_mode_standard_desc),
            selected = selected == DeviceOwner.AdminMode.DO,
            onClick = { onSelect(DeviceOwner.AdminMode.DO) },
        )
        Spacer(Modifier.height(8.dp))
        CollarModeOption(
            title = stringResource(R.string.au_mode_private_title),
            desc = stringResource(R.string.au_mode_private_desc),
            selected = selected == DeviceOwner.AdminMode.PO,
            onClick = { onSelect(DeviceOwner.AdminMode.PO) },
        )
        CollarDialogPrimaryButton(
            stringResource(
                R.string.au_mode_confirm,
                stringResource(
                    if (selected == DeviceOwner.AdminMode.PO) R.string.au_mode_short_private
                    else R.string.au_mode_short_standard
                ),
            ),
            onConfirm,
        )
        CollarDialogSecondaryButton(stringResource(R.string.s_cancel), onDismiss)
    }
}

@Composable
internal fun CollarModeOption(
    title: String,
    desc: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(16.dp),
        color = if (selected) MaterialTheme.colorScheme.primaryContainer
        else MaterialTheme.colorScheme.surfaceVariant,
        border = BorderStroke(
            1.dp,
            if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
        ),
    ) {
        Column(Modifier.fillMaxWidth().padding(14.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    title,
                    fontSize = 15.sp,
                    lineHeight = 20.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer
                    else MaterialTheme.colorScheme.onSurface,
                )
                Spacer(Modifier.weight(1f))
                if (selected) {
                    Text(
                        stringResource(R.string.au_mode_current),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
            Spacer(Modifier.height(4.dp))
            Text(
                desc,
                fontSize = 12.sp,
                lineHeight = 18.sp,
                color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer
                else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** 只管解释刚选中的那一个模式：不再给第二个选项。 */
@Composable
internal fun CollarModeInfoDialog(mode: DeviceOwner.AdminMode, onDismiss: () -> Unit) {
    val private = mode == DeviceOwner.AdminMode.PO
    CollarDialogShell(
        title = stringResource(if (private) R.string.au_mode_private_title else R.string.au_mode_standard_title),
        onDismiss = onDismiss,
    ) {
        CollarDialogBody(
            stringResource(if (private) R.string.au_mode_private_desc else R.string.au_mode_standard_desc)
        )
        CollarDialogPrimaryButton(stringResource(R.string.au_mode_got_it), onDismiss)
    }
}
