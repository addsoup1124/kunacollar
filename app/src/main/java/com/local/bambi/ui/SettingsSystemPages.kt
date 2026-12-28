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

// ---------------- 重建：系统 / 权限 / 诊断 ----------------

@Composable
internal fun SettingsSystem(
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
internal fun SettingsSystemCompat(onBack: () -> Unit) {
    val ctx = LocalContext.current
    // 不缓存：页面开着时脱下项圈/结束锁定期，文案要跟着变（实际 grant 的窗口也是现算的）。
    val collarOrTerm = com.local.bambi.admin.DeviceOwner.isWearing(ctx) ||
        com.local.bambi.immersive.LockTerm.active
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
                Text(
                    stringResource(
                        if (collarOrTerm) R.string.s_compat_exempt_long
                        else R.string.s_compat_exempt_short
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                )
                Spacer(Modifier.height(6.dp))
                Button(
                    onClick = {
                        runCatching {
                            // 先发豁免：项圈/锁定期下看门狗会很快把无障碍写回来，
                            // 豁免期内不自动恢复，保证用户能关掉后去用银行/支付 App。
                            com.local.bambi.startup.AccessibilityWatchdog.grantCompatExemption(ctx)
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
internal fun SettingsSystemPerm(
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
internal fun DiagnosticsCard(ctx: android.content.Context, reminders: List<Reminder>) {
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
