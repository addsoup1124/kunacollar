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

@Composable
fun LockTermCard(
    ctx: Context,
    onNeedPermission: (com.local.bambi.perm.PermNeed) -> Unit = {},
) {
    var lockCode by remember { mutableStateOf("") }
    // null = 没错误；非 null = 错误提示（输错 / 码已过期）
    var lockCodeError by remember { mutableStateOf<String?>(null) }
    var picking by remember { mutableStateOf(false) }
    // 期内「锁定期」内部的设置（开关本身、完成校验）也不许动 —— 用户要求只有
    // "完成本期" 和 "重置进度" 两条路能解锁
    var blockedSwitch by remember { mutableStateOf(false) }

    fun startTerm(days: Int, byPlan: Boolean = false) {
        // 锁定期 = 限制应用（无障碍/悬浮窗/使用情况）+ 手机制服铃声（修改系统声音）。
        // 缺权限时先拉起对应系统设置页，开关/期状态都保持未开启，不让用户开一个不生效的锁定期。
        if (!com.local.bambi.perm.FeaturePermissionGate.ensureOrRequest(
                ctx, com.local.bambi.perm.PermNeed.LOCK_TERM, onNeedPermission,
            )
        ) return
        picking = false
        val why = LockTerm.start(ctx, days, byPlan = byPlan)
        if (why.isNotEmpty()) {
            Toast.makeText(ctx, why, Toast.LENGTH_LONG).show()
        }
    }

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
                            startTerm(d)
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
                        startTerm(LockTerm.remainingDaysInRound(ctx).coerceAtLeast(1), byPlan = true)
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
