package com.local.bambi.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.local.bambi.R
import com.local.bambi.data.Plan

/**
 * 计划介绍。从计划页右上角的问号进来。
 *
 * 逐日安排表是**从 [plans] 里读出来的**，不再写死 ——
 * 中文版和英文版日程结构完全不同（中文每天 4–10 首长篇，英文固定 10 首骨架 + 1 首主题曲），
 * 写死任何一套，另一套就是错的。
 *
 * 说明文字按语言走 `values` / `values-en` 的资源。
 *
 * ⚠️ 这个页面渲染在 `else -> Box` 的**外面**（它是全屏二级页），
 *    所以必须自己吃状态栏内边距 —— 否则标题和返回按钮会顶到状态栏底下。
 */
@Composable
fun PlanIntroScreen(plans: List<Plan>, onBack: () -> Unit) {
    val c = MaterialTheme.colorScheme
    val dualPlans = plans.size > 1
    // 计划卡和逐日表都只讲"第一套"（中文双计划版里是 20 天，英文版里也只有这一套）
    val plan = plans.firstOrNull()
    val days = plan?.days.orEmpty()
    val mins = days.map { it.durationMin }.filter { it > 0 }

    LazyColumn(
        Modifier
            .fillMaxSize()
            .statusBarsPadding(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Surface(shape = CircleShape, color = c.surface, onClick = onBack) {
                    Box(
                        Modifier.size(38.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text("‹", style = MaterialTheme.typography.titleLarge, color = c.onSurface)
                    }
                }
                Spacer(Modifier.width(12.dp))
                Text(stringResource(R.string.intro_title), style = MaterialTheme.typography.titleLarge)
            }
        }

        // ---------------- 使用说明 ----------------
        item {
            AppCard {
                Text(stringResource(R.string.intro_usage), style = MaterialTheme.typography.titleSmall)
                Spacer(Modifier.height(8.dp))
                stringArrayResource(R.array.intro_usage).forEach { Bullet(it) }
                Bullet(
                    stringResource(
                        if (dualPlans) R.string.intro_usage_pace_dual_plans
                        else R.string.intro_usage_pace_single_plan
                    )
                )
            }
        }

        // ---------------- 当前课程的说明 ----------------
        // 只讲**当前这套课程**（2026-12-13）：以前是"两套都在就都列出来"，
        // 一旦用户导入的是自定义课程，页面就会拿官方 20 天/9 日的说明去解释它。
        val isNine = plan?.id == "slavedoll9"
        item {
            if (isNine) {
                PlanCard(
                    title = stringResource(R.string.intro_9_title),
                    subtitle = stringResource(R.string.intro_9_subtitle),
                    badge = stringResource(R.string.intro_9_badge),
                    heads = stringArrayResource(R.array.intro_9_heads).toList(),
                    bodies = stringArrayResource(R.array.intro_9_bodies).toList(),
                    note = stringResource(R.string.intro_9_note),
                )
            } else {
                PlanCard(
                    title = plan?.name ?: stringResource(R.string.intro_20_title),
                    subtitle = stringResource(R.string.intro_20_subtitle),
                    badge = stringResource(R.string.intro_days_badge, days.size),
                    heads = stringArrayResource(R.array.intro_20_heads).toList(),
                    bodies = stringArrayResource(R.array.intro_20_bodies).toList(),
                    note = stringResource(R.string.intro_20_note),
                )
            }
        }

        // ---------------- 逐日安排（数据驱动） ----------------
        if (days.isNotEmpty()) item {
            AppCard {
                Text(stringResource(R.string.intro_days_title), style = MaterialTheme.typography.titleSmall)
                Spacer(Modifier.height(4.dp))
                if (mins.isNotEmpty()) {
                    Text(
                        stringResource(R.string.intro_days_range, mins.min(), mins.max()),
                        style = MaterialTheme.typography.labelSmall,
                        color = c.outline,
                    )
                }
                Spacer(Modifier.height(10.dp))
                days.forEach { d ->
                    Row(Modifier.padding(vertical = 5.dp), verticalAlignment = Alignment.Top) {
                        Text(
                            "%02d".format(d.dayIndex),
                            style = MaterialTheme.typography.labelSmall,
                            color = c.primary,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.width(26.dp),
                        )
                        Column(Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    d.title.ifBlank { "DAY ${d.dayIndex}" },
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Bold,
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    dayDurationText(d.durationMin),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = c.outline,
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    stringResource(R.string.plan_track_count, d.trackCount),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = c.outline,
                                )
                            }
                        }
                        // 中文版里第 20 天本来就是英文素材，标一下免得听着像放错了。
                        // 英文版（plan.id = 20day-en）整天都是英文，不用标。
                        if (plan != null && plan.id != "20day-en" && d.dayIndex == 20) {
                            Surface(
                                color = c.secondaryContainer,
                                shape = RoundedCornerShape(6.dp),
                            ) {
                                Text(
                                    stringResource(R.string.intro_badge_english),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = c.onSecondaryContainer,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp),
                                )
                            }
                        }
                    }
                }
            }
        }

        // ---------------- 节奏 ----------------
        item {
            AppCard {
                Text(stringResource(R.string.intro_pace_title), style = MaterialTheme.typography.titleSmall)
                Spacer(Modifier.height(8.dp))
                stringArrayResource(R.array.intro_pace).forEach { Bullet(it) }
            }
        }

        // ---------------- 术语 ----------------
        item {
            AppCard {
                Text(stringResource(R.string.intro_terms_title), style = MaterialTheme.typography.titleSmall)
                Spacer(Modifier.height(10.dp))
                val names = stringArrayResource(R.array.intro_term_names)
                val descs = stringArrayResource(R.array.intro_term_descs)
                names.forEachIndexed { i, term ->
                    if (i > 0) Spacer(Modifier.height(6.dp))
                    Text(term, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(2.dp))
                    Text(
                        descs.getOrElse(i) { "" },
                        style = MaterialTheme.typography.labelSmall,
                        color = c.onSurfaceVariant,
                    )
                }
            }
        }

        // ---------------- 强化轨道 ----------------
        item {
            AppCard {
                Text(stringResource(R.string.intro_tracks_title), style = MaterialTheme.typography.titleSmall)
                Spacer(Modifier.height(4.dp))
                Text(
                    stringResource(R.string.intro_tracks_sub),
                    style = MaterialTheme.typography.labelSmall,
                    color = c.outline,
                )
                Spacer(Modifier.height(10.dp))
                val tNames = stringArrayResource(R.array.intro_track_names)
                val tDescs = stringArrayResource(R.array.intro_track_descs)
                tNames.forEachIndexed { i, name ->
                    Row(Modifier.padding(vertical = 4.dp)) {
                        Text(
                            "%02d".format(i),
                            style = MaterialTheme.typography.labelSmall,
                            color = c.primary,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.width(26.dp),
                        )
                        Column(Modifier.weight(1f)) {
                            Text(
                                name,
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.Medium,
                            )
                            Text(
                                tDescs.getOrElse(i) { "" },
                                style = MaterialTheme.typography.labelSmall,
                                color = c.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PlanCard(
    title: String,
    subtitle: String,
    badge: String,
    heads: List<String>,
    bodies: List<String>,
    note: String,
) {
    val c = MaterialTheme.colorScheme
    AppCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(2.dp))
                Text(subtitle, style = MaterialTheme.typography.labelSmall, color = c.outline)
            }
            Surface(shape = CircleShape, color = c.primary.copy(alpha = 0.12f)) {
                Text(
                    badge,
                    style = MaterialTheme.typography.labelSmall,
                    color = c.primary,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                )
            }
        }
        Spacer(Modifier.height(12.dp))
        heads.forEachIndexed { i, head ->
            Text(head, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            Spacer(Modifier.height(3.dp))
            Text(
                bodies.getOrElse(i) { "" },
                style = MaterialTheme.typography.bodySmall,
                color = c.onSurfaceVariant,
            )
            Spacer(Modifier.height(10.dp))
        }
        HorizontalDivider()
        Spacer(Modifier.height(8.dp))
        Text(note, style = MaterialTheme.typography.labelSmall, color = c.outline)
    }
}

@Composable
private fun Bullet(text: String) {
    Row(Modifier.padding(vertical = 3.dp)) {
        Text("·", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.width(8.dp))
        Text(
            text,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/**
 * 哪些课程的「?」有内置说明可看。
 *
 * 说明文案是写在 APK 里的（intro_20_* / intro_9_*），只对官方课程成立；
 * 用户自己导入的课程没有对应说明，就干脆不显示这个入口，而不是拿官方说明去解释它。
 * 以后要让资源包自带说明，就在这里加 `plan.intro != null` 的分支。
 */
val OFFICIAL_INTRO_PLAN_IDS: Set<String> = setOf("20day", "20day-en", "slavedoll9")