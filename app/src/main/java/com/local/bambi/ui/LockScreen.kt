package com.local.bambi.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.local.bambi.R
import com.local.bambi.immersive.ImmersivePrefs
import com.local.bambi.lock.LockVerify
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 「锁」页。
 *
 * 只做一件事：**每天打卡的戴锁验证**。
 *
 * 之前这里还挂着一套"贞操锁计时器"（选几小时、倒计时、紧急解锁、BLE 设备模板），
 * 那是没做完的东西，名字还和音频那边的「锁定期」撞车，所以整套从界面上去掉了。
 * 现在这一页不涉及"期"、不涉及计时，就是打卡验证 + 通过记录。
 */
@Composable
fun LockScreen() {
    val ctx = LocalContext.current
    var version by remember { mutableStateOf(0) }

    // 开关在「设置 → 接管」里：先开「锁」模块，三个档位下都能开「锁打卡」。
    val switchOn = LockVerify.checkinEnabled(ctx) && LockVerify.switchVisible()
    val passes = remember(version) { LockVerify.recentPasses(ctx, 12) }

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
                stringResource(R.string.l_title),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(bottom = 4.dp),
            )
        }

        item {
            LockVerifyCheckinCard(
                ctx = ctx,
                enabled = switchOn,
                onChanged = { version++ },
            )
        }

        // 展览柜：本轮每格一整天的照片
        if (switchOn) {
            item {
                val app = ctx.applicationContext as com.local.bambi.BambiApp
                val plan = app.plan
                val courseRepo = app.course
                val total = plan.availableDays.size.coerceAtLeast(1)
                val passedDays = remember(version, plan.id, courseRepo.round) {
                    (1..total).filter { courseRepo.isDayCompleted(it) }.toSet()
                }
                LockGallerySection(
                    planId = plan.id,
                    round = courseRepo.round,
                    totalDays = total,
                    passedDays = passedDays,
                    version = version,
                    onChanged = { version++ },
                )
            }
        }

        if (!switchOn) {
            item {
                AppCard {
                    Text(stringResource(R.string.l_off), style = MaterialTheme.typography.titleSmall)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        when {
                            !LockVerify.switchVisible() ->
                                stringResource(R.string.l_off_module)
                            else ->
                                stringResource(R.string.l_off_how1) +
                                    stringResource(R.string.l_off_how2)
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        // 档位说明：让"锁打卡"和音频那边的「锁定期」不再被当成同一个东西
        item {
            Text(
                when (ImmersivePrefs.mode) {
                    ImmersivePrefs.Mode.OFF -> stringResource(R.string.l_lv_immersive)
                    ImmersivePrefs.Mode.IMMERSIVE -> stringResource(R.string.l_lv_restrained)
                    ImmersivePrefs.Mode.FULL -> stringResource(R.string.l_lv_dom)
                },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
        }

        item {
            Spacer(Modifier.height(10.dp))
            Text(
                stringResource(R.string.l_history),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
            )
        }

        if (passes.isEmpty()) {
            item {
                Text(
                    stringResource(R.string.l_history_empty),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.outline,
                )
            }
        } else {
            items(passes, key = { "${it.planId}:${it.round}:${it.day}:${it.at}" }) { p ->
                Column(Modifier.fillMaxWidth()) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            "DAY ${p.day}",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.padding(end = 10.dp),
                        )
                        Text(
                            stringResource(R.string.l_pass),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        Spacer(Modifier.weight(1f))
                        Text(
                            SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(p.at)),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    HorizontalDivider(
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)
                    )
                }
            }
        }
    }
}
