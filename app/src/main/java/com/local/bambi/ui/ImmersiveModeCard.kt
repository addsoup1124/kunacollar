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
                    // 锁定期/项圈是硬锁，冷却中可用虚线+秒表；样式由 ModeChoicePill 区分。
                    ModeChoicePill(
                        text = m.label,
                        selected = mode == m,
                        block = ImmersivePrefs.modeBlockReason(ctx, m),
                        modifier = Modifier.weight(1f),
                    ) {
                        ImmersivePrefs.setMode(ctx, m)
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

