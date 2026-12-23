package com.local.bambi.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.local.bambi.R
import androidx.compose.ui.unit.sp
import com.local.bambi.RoundSummary
import com.local.bambi.player.ListenLedger

/** 数值用的深玫色。比黑柔和，但在粉底上仍压得住。 */
private val DeepRose = Color(0xFF8C3A5E)

/** 分隔线用的极淡粉。 */
private val HairLine = Color(0xFFF0E2E8)

/**
 * 「本轮完成」全屏页。
 *
 * 两种版式，**在通关那一刻随机定一次**，存在 [RoundSummary.heroLayout] 里：
 *   true  -> H 破格大数字 + 底部数据带
 *   false -> G 白卡 + 左对齐数据行
 *
 * 注意：随机数不能在绘制的地方掷。Compose 每次重组都会重新求值，
 * 那样界面会因为别的状态变化反复换版式。掷一次、存下来、照着画。
 */
@Composable
fun RoundCompleteScreen(summary: RoundSummary, onDismiss: () -> Unit) {
    val c = MaterialTheme.colorScheme
    Box(
        Modifier
            .fillMaxSize()
            .background(c.background)
            .statusBarsPadding()
            // 点任意位置关掉
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onDismiss,
            ),
    ) {
        if (summary.heroLayout) LayoutHero(summary) else LayoutCard(summary)

        Text(
            stringResource(R.string.r_tap),
            style = MaterialTheme.typography.labelMedium,
            color = c.onSurfaceVariant,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 64.dp),
        )
    }
}

// ---------------------------------------------------------------- G 白卡

@Composable
private fun LayoutCard(s: RoundSummary) {
    val c = MaterialTheme.colorScheme
    Box(
        Modifier
            .fillMaxSize()
            .padding(horizontal = 20.dp),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(28.dp),
            color = c.surface,
        ) {
            Column(Modifier.padding(28.dp)) {
                Text(
                    stringResource(R.string.r_title),
                    style = MaterialTheme.typography.labelLarge,
                    color = c.primary.copy(alpha = 0.55f),
                )
                Spacer(Modifier.height(10.dp))
                Text(
                    stringResource(R.string.s_round_n, s.round),
                    fontSize = 46.sp,
                    lineHeight = 52.sp,
                    fontWeight = FontWeight.Black,
                    color = c.primary,
                )

                Spacer(Modifier.height(26.dp))
                HorizontalDivider(color = HairLine)
                Spacer(Modifier.height(18.dp))

                StatRow(stringResource(R.string.r_plan), stringResource(R.string.r_days, s.planDays))
                StatRow(stringResource(R.string.r_streak), stringResource(R.string.r_streak_days, s.streakDays))
                StatRow(stringResource(R.string.r_total), fmtListen(ListenLedger.totalMs()))
            }
        }
    }
}

@Composable
private fun StatRow(label: String, value: String) {
    val c = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().padding(vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label,
            style = MaterialTheme.typography.bodyMedium,
            color = c.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        Text(
            value,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = DeepRose,
        )
    }
}

// ---------------------------------------------------------------- H 破格大数字

@Composable
private fun LayoutHero(s: RoundSummary) {
    val c = MaterialTheme.colorScheme
    Box(Modifier.fillMaxSize()) {
        // 背景水印：巨大的轮次数字，压在右上，颜色很淡
        Text(
            "${s.round}",
            fontSize = 260.sp,
            lineHeight = 260.sp,
            fontWeight = FontWeight.Black,
            color = c.primaryContainer,
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(top = 96.dp, end = 8.dp),
        )

        Column(
            Modifier
                .align(Alignment.CenterStart)
                .padding(horizontal = 32.dp),
        ) {
            Text(
                stringResource(R.string.r_title),
                style = MaterialTheme.typography.labelLarge,
                color = c.primary.copy(alpha = 0.55f),
            )
            Spacer(Modifier.height(10.dp))
            Text(
                stringResource(R.string.s_round_n, s.round),
                fontSize = 58.sp,
                lineHeight = 64.sp,
                fontWeight = FontWeight.Black,
                color = c.primary,
            )
            Spacer(Modifier.height(12.dp))
            Text(
                s.planName,
                style = MaterialTheme.typography.bodyLarge,
                color = c.onSurfaceVariant,
            )
        }

        // 底部数据带：三格，细竖线分隔
        Column(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .padding(start = 32.dp, end = 32.dp, bottom = 140.dp),
        ) {
            HorizontalDivider(color = HairLine)
            Spacer(Modifier.height(20.dp))
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly,
            ) {
                BandCol(stringResource(R.string.r_streak), stringResource(R.string.r_streak_days, s.streakDays), Modifier.weight(1f))
                BandCol(stringResource(R.string.r_total), fmtListen(ListenLedger.totalMs()), Modifier.weight(1f))
                BandCol(stringResource(R.string.r_span), stringResource(R.string.r_used_days, s.usedDays), Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun BandCol(label: String, value: String, modifier: Modifier = Modifier) {
    val c = MaterialTheme.colorScheme
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            value,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = DeepRose,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            label,
            style = MaterialTheme.typography.labelSmall,
            color = c.onSurfaceVariant,
        )
    }
}

/**
 * 累计收听的显示格式。
 * 不足一小时显示分钟，超过就显示"几.X 小时"——这个量级一般是十几到几十小时。
 */
@Composable
internal fun fmtListen(ms: Long): String {
    if (ms <= 0L) return stringResource(R.string.r_zero_min)
    val mins = (ms / 60_000L).toInt()
    if (mins < 60) return stringResource(R.string.r_minutes, mins)
    val h = mins / 60
    val m = mins % 60
    return if (m == 0) stringResource(R.string.r_hours, h) else stringResource(R.string.r_hours_minutes, h, m)
}
