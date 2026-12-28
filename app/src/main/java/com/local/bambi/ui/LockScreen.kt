package com.local.bambi.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.local.bambi.BambiApp
import com.local.bambi.R
import com.local.bambi.immersive.ImmersivePrefs
import com.local.bambi.lock.LockVerify
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 「锁」页 · v2 视觉层。
 *
 * 业务/验证/隐私逻辑全部沿用 LockVerify / LockGallery；这里只重做展示：
 * 腮红底 + 白色圆角承载卡 + 亮粉主操作 + 新的锁主视觉、空态与图标。
 */
@Composable
fun LockScreen() {
    val ctx = LocalContext.current
    var version by remember { mutableStateOf(0) }

    // 开关在「设置 → 接管」里：先开「锁」模块，三个档位下都能开「锁打卡」。
    val switchOn = LockVerify.checkinEnabled(ctx) && LockVerify.switchVisible()
    val moduleVisible = LockVerify.switchVisible()
    val passes = remember(version) { LockVerify.recentPasses(ctx, 12) }
    val cs = MaterialTheme.colorScheme

    LazyColumn(
        Modifier.fillMaxSize().background(cs.background),
        contentPadding = PaddingValues(
            start = 16.dp, end = 16.dp, top = 4.dp,
            bottom = 20.dp + LocalNavInset.current,
        ),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item {
            Text(
                stringResource(R.string.l_title),
                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
                color = cs.onSurface,
                modifier = Modifier.padding(start = 4.dp, top = 2.dp, bottom = 2.dp),
            )
        }

        // LockVerifyCheckinCard 在 enabled=false 时不渲染任何内容。
        item {
            LockVerifyCheckinCard(
                ctx = ctx,
                enabled = switchOn,
                onChanged = { version++ },
            )
        }

        if (!switchOn) {
            item { LockOffGuideCard(moduleVisible = moduleVisible) }
        }

        if (switchOn) {
            item {
                val app = ctx.applicationContext as BambiApp
                val plan = app.plan
                val courseRepo = app.course
                val total = plan.availableDays.size.coerceAtLeast(1)
                val passedDays = remember(version, plan.id, courseRepo.round) {
                    (1..total).filter { courseRepo.isDayCompleted(it) }.toSet()
                }
                LockGallerySectionV2(
                    planId = plan.id,
                    round = courseRepo.round,
                    totalDays = total,
                    passedDays = passedDays,
                    version = version,
                    onChanged = { version++ },
                )
            }
        }

        item {
            Box(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(cs.surfaceVariant)
                    .padding(horizontal = 14.dp, vertical = 12.dp),
            ) {
                Text(
                    when (ImmersivePrefs.mode) {
                        ImmersivePrefs.Mode.OFF -> stringResource(R.string.l_lv_immersive)
                        ImmersivePrefs.Mode.IMMERSIVE -> stringResource(R.string.l_lv_restrained)
                        ImmersivePrefs.Mode.FULL -> stringResource(R.string.l_lv_dom)
                    },
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp, lineHeight = 20.sp),
                    color = cs.onSurfaceVariant,
                )
            }
        }

        if (switchOn || passes.isNotEmpty()) {
            item { LockHistoryCard(passes) }
        }
    }
}

@Composable
private fun LockOffGuideCard(moduleVisible: Boolean) {
    val cs = MaterialTheme.colorScheme
    val intro = if (moduleVisible) {
        stringResource(R.string.lock_v2_off_intro)
    } else {
        stringResource(R.string.l_off_module)
    }

    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(cs.surface).padding(18.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            LockEmblemBadge(48.dp, 26.dp)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    stringResource(R.string.l_off),
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontSize = 19.sp,
                        lineHeight = 26.sp,
                        fontWeight = FontWeight.SemiBold,
                    ),
                    color = cs.onSurface,
                )
                Spacer(Modifier.height(3.dp))
                Text(
                    intro,
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp, lineHeight = 20.sp),
                    color = cs.onSurfaceVariant,
                )
            }
        }
        Spacer(Modifier.height(16.dp))
        if (moduleVisible) {
            LockStepRow("1", stringResource(R.string.lock_v2_step_1))
            Spacer(Modifier.height(10.dp))
            LockStepRow("2", stringResource(R.string.lock_v2_step_2))
            Spacer(Modifier.height(10.dp))
            LockStepRow("3", stringResource(R.string.lock_v2_step_3))
        } else {
            Text(
                stringResource(R.string.lock_v2_module_tip),
                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp, lineHeight = 22.sp),
                color = cs.onSurfaceVariant,
            )
        }
        Spacer(Modifier.height(16.dp))
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(cs.surfaceVariant)
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Icon(
                painterResource(R.drawable.ic_lock_v2_verified),
                contentDescription = null,
                tint = cs.primary,
                modifier = Modifier.padding(top = 2.dp).size(16.dp),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                stringResource(if (moduleVisible) R.string.lock_v2_off_tip else R.string.lock_v2_module_tip),
                style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp, lineHeight = 19.sp),
                color = cs.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun LockStepRow(number: String, text: String) {
    val cs = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
        Box(
            Modifier.size(24.dp).clip(RoundedCornerShape(999.dp)).background(cs.primaryContainer),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                number,
                style = MaterialTheme.typography.labelSmall.copy(
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                ),
                color = cs.onPrimaryContainer,
            )
        }
        Spacer(Modifier.width(10.dp))
        Text(
            text,
            style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp, lineHeight = 22.sp),
            color = cs.onSurface,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun LockHistoryCard(passes: List<LockVerify.Pass>) {
    val cs = MaterialTheme.colorScheme
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(cs.surface).padding(18.dp),
    ) {
        Text(
            stringResource(R.string.l_history),
            style = MaterialTheme.typography.titleSmall.copy(
                fontSize = 16.sp,
                lineHeight = 23.sp,
                fontWeight = FontWeight.SemiBold,
            ),
            color = cs.onSurface,
        )
        Spacer(Modifier.height(6.dp))
        if (passes.isEmpty()) {
            Text(
                stringResource(R.string.l_history_empty),
                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp, lineHeight = 21.sp),
                color = cs.onSurfaceVariant,
                modifier = Modifier.padding(vertical = 6.dp),
            )
        } else {
            passes.forEachIndexed { index, pass ->
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "DAY ${pass.day}",
                        style = MaterialTheme.typography.bodyMedium.copy(
                            fontSize = 15.sp,
                            lineHeight = 22.sp,
                            fontWeight = FontWeight.Medium,
                        ),
                        color = cs.onSurface,
                    )
                    Spacer(Modifier.width(10.dp))
                    Row(
                        Modifier.clip(RoundedCornerShape(999.dp)).background(cs.primaryContainer)
                            .padding(horizontal = 8.dp, vertical = 3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            painterResource(R.drawable.ic_lock_v2_verified),
                            contentDescription = null,
                            tint = cs.primary,
                            modifier = Modifier.size(13.dp),
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            stringResource(R.string.l_pass),
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontSize = 12.sp,
                                lineHeight = 16.sp,
                                fontWeight = FontWeight.SemiBold,
                            ),
                            color = cs.onPrimaryContainer,
                        )
                    }
                    Spacer(Modifier.weight(1f))
                    Text(
                        SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(pass.at)),
                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp, lineHeight = 16.sp),
                        color = cs.onSurfaceVariant,
                    )
                }
                if (index != passes.lastIndex) {
                    HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.55f))
                }
            }
        }
    }
}
