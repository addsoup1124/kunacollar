package com.local.bambi.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.res.stringResource
import com.local.bambi.R
import com.local.bambi.immersive.ImmersivePrefs
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.sp
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import kotlinx.coroutines.delay

/**
 * 悬浮导航栏占掉的高度，由 MainActivity 提供。
 *
 * 内容现在是铺满整屏的（导航栏浮在上面），所以每个可滚动页面都要在自己的
 * contentPadding 里加上这个值，否则最后一项会被导航栏永久挡住、滚不出来。
 * 用 CompositionLocal 是为了不必给五六个页面各加一个参数。
 */
val LocalNavInset = compositionLocalOf { 0.dp }

/**
 * 通用组件。
 *
 * 柔和的做法：层次靠「底色 ↔ 卡片色」的色阶差 + 大圆角 + 饱满留白，
 * 不靠硬描边。描边只在需要"指路"时用一次（highlighted）。
 */

/** 软卡片。默认无描边，靠色阶和背景区分；highlighted 时才加主色描边。 */
@Composable
fun AppCard(
    modifier: Modifier = Modifier,
    highlighted: Boolean = false,
    contentPadding: Int = 18,
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(if (highlighted) 22.dp else 20.dp),
        color = MaterialTheme.colorScheme.surface,
        border = if (highlighted)
            BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary)
        else null,
    ) {
        Column(Modifier.padding(contentPadding.dp), content = content)
    }
}

/**
 * 子页页头：圆形返回钮 + 大标题（右侧可选一个动作）。
 *
 * 全 App 的子页都用这一个，避免有的页面是粉色「返回」文字、有的是圆圈箭头 ——
 * 之前导入页 / 编辑器用文字按钮，跟设置子页的圆圈钮并排看就很突兀。
 */
@Composable
fun PageHeader(
    title: String,
    onBack: () -> Unit,
    action: (@Composable () -> Unit)? = null,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(top = 6.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Surface(
            shape = CircleShape,
            color = MaterialTheme.colorScheme.primary.copy(alpha = 0.12f),
            onClick = onBack,
        ) {
            Box(Modifier.size(36.dp), contentAlignment = Alignment.Center) {
                Text(
                    "‹",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
        Spacer(Modifier.width(10.dp))
        Text(title, style = MaterialTheme.typography.headlineSmall)
        if (action != null) {
            Spacer(Modifier.weight(1f))
            action()
        }
    }
}

/**
 * 分区小标题：小字号 + 加字距 + 次级色。
 *
 * 上下内边距刻意留得小（4dp）：外层列表自己的 item 间距是 10dp，
 * 要让"上一个大卡 → 这行字 → 下面每一项"三段间距**一样**，这里只能补到 4dp
 * （10 + 4 = 14，和列表顶部的 contentPadding 对齐）。
 */
@Composable
fun SectionHeader(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        fontWeight = FontWeight.Medium,
        letterSpacing = 0.8.sp,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier.padding(start = 4.dp, top = 4.dp, bottom = 4.dp),
    )
}

/**
 * 档位 / 课程模式共用的选项胶囊。禁用不靠整颗变灰，而用和计划天格一致的视觉语言：
 *   - 选中：主色实心；
 *   - 可用：白底细描边；
 *   - 降档冷却：白底 + 主色虚线 + 秒表（时间没到，不是永久锁）；
 *   - 锁定期：灰粉底 + 挂锁；
 *   - 项圈佩戴：灰粉底 + 项圈。
 * 不在按钮里塞原因文字，避免设置页每行变得臃肿。
 */
@Composable
internal fun ModeChoicePill(
    text: String,
    selected: Boolean,
    block: ImmersivePrefs.ModeBlock?,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val c = MaterialTheme.colorScheme
    val gate = block?.takeIf { !selected }
    val shape = RoundedCornerShape(999.dp)
    val bg = when {
        selected -> c.primary
        gate == ImmersivePrefs.ModeBlock.COOLDOWN -> c.surface
        gate != null -> c.surfaceVariant
        else -> c.surface
    }
    val fg = when {
        selected -> c.onPrimary
        gate == ImmersivePrefs.ModeBlock.COOLDOWN -> c.primary.copy(alpha = 0.72f)
        gate != null -> c.onSurfaceVariant.copy(alpha = 0.55f)
        else -> c.onSurfaceVariant
    }
    val icon = when (gate) {
        ImmersivePrefs.ModeBlock.LOCK_TERM -> R.drawable.ic_tab_lock
        ImmersivePrefs.ModeBlock.COLLAR -> R.drawable.ic_widget_campus_collar_worn
        ImmersivePrefs.ModeBlock.COOLDOWN -> R.drawable.ic_timer
        null -> 0
    }
    val dashed = gate == ImmersivePrefs.ModeBlock.COOLDOWN

    Surface(
        modifier = modifier
            .height(40.dp)
            .clip(shape)
            .clickable(enabled = !selected && gate == null, onClick = onClick),
        shape = shape,
        color = bg,
        border = if (!selected && gate == null) {
            BorderStroke(1.dp, c.outlineVariant)
        } else {
            null
        },
    ) {
        Box(Modifier.fillMaxSize()) {
            Row(
                Modifier.fillMaxSize().padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
            ) {
                if (icon != 0) {
                    Icon(
                        painter = painterResource(icon),
                        contentDescription = null,
                        tint = fg,
                        modifier = Modifier.size(15.dp),
                    )
                    Spacer(Modifier.width(4.dp))
                }
                Text(
                    text,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Medium,
                    color = fg,
                    maxLines = 1,
                )
            }
            if (dashed) {
                Box(
                    Modifier.matchParentSize().drawBehind {
                        drawRoundRect(
                            color = c.primary.copy(alpha = 0.85f),
                            cornerRadius = CornerRadius(999.dp.toPx()),
                            style = Stroke(
                                width = 1.5.dp.toPx(),
                                pathEffect = PathEffect.dashPathEffect(
                                    floatArrayOf(5.dp.toPx(), 3.dp.toPx()), 0f
                                ),
                            ),
                        )
                    }
                )
            }
        }
    }
}

/** 细进度条，圆头，比 LinearProgressIndicator 的默认外观饱满 */
@Composable
fun ThinProgress(fraction: Float, modifier: Modifier = Modifier, barHeight: Int = 6) {
    Box(
        modifier
            .fillMaxWidth()
            .height(barHeight.dp)
            .clip(RoundedCornerShape(999.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant),
    ) {
        val f = fraction.coerceIn(0f, 1f)
        if (f > 0f) {
            Box(
                Modifier
                    .fillMaxWidth(f)
                    .height(barHeight.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(MaterialTheme.colorScheme.primary)
            )
        }
    }
}

/** 状态小圆点，替代 ✅ / ⚠️ 这类会被系统渲染成彩色 emoji 的字符 */
@Composable
fun StatusDot(color: Color, dotSize: Int = 8) {
    Box(
        Modifier
            .size(dotSize.dp)
            .clip(RoundedCornerShape(999.dp))
            .background(color)
    )
}

/** 一行「标题 + 说明 + 右侧内容」，整行可点 */
@Composable
fun SettingRow(
    title: String,
    subtitle: String? = null,
    danger: Boolean = false,
    trailing: (@Composable () -> Unit)? = null,
    onClick: (() -> Unit)? = null,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // 文字列和右侧控件之间留一条呼吸缝：说明小字是会自动折行的，
        // 折到最长那一行时如果紧贴开关/按钮，看起来就像"贴上去"了。
        Column(Modifier.weight(1f).padding(end = 14.dp)) {
            Text(
                title,
                style = MaterialTheme.typography.bodyLarge,
                color = if (danger) MaterialTheme.colorScheme.error
                else MaterialTheme.colorScheme.onSurface,
            )
            if (subtitle != null) {
                Text(
                    subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        trailing?.invoke()
    }
}

/**
 * 「X 小时 Y 分」/「55 分」这类时长文案。
 *
 * 原来挂在 `Day.durationText` 上，但那是数据层、拿不到资源，只能写死中文。
 * 界面语言能切之后必须走字符串资源，所以搬到 UI 层。
 */
@Composable
fun dayDurationText(minutes: Int): String = when {
    minutes <= 0 -> ""
    minutes < 60 -> stringResource(R.string.duration_min, minutes)
    minutes % 60 == 0 -> stringResource(R.string.duration_hour, minutes / 60)
    else -> stringResource(R.string.duration_hour_min, minutes / 60, minutes % 60)
}

/**
 * 记录滚动正文是否已经到达底部（用于「滑到底才可点击」的知情确认）。
 * 首帧布局前保持 false；内容本来就不需要滚动（maxValue==0）时首帧后自动视为已读；
 * 一旦到达底部就保持已读，滚回上面不会重新禁用。
 */
@Composable
fun rememberScrollToEndAcknowledged(state: ScrollState): Boolean {
    var acknowledged by remember(state) { mutableStateOf(false) }
    LaunchedEffect(state) {
        // 新弹窗每次都从顶部开始；等布局稳定后再判定 maxValue（否则首帧 maxValue=0 会误判为无需滚动）。
        state.scrollTo(0)
        withFrameNanos { }
        withFrameNanos { }
        delay(80)
        snapshotFlow { state.maxValue to state.value }.collect { (max, value) ->
            if (!acknowledged && (max == 0 || value >= max - 2)) acknowledged = true
        }
    }
    return acknowledged
}

/**
 * 固定最大高度的弹窗正文滚动区：右侧始终有可见的细轨道 + 滑块；
 * 内容没有溢出时不显示滚动条，也不占用右侧文字空间。
 */
@Composable
fun BambiScrollArea(
    state: ScrollState,
    maxHeight: Dp,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val hasScroll = state.maxValue > 0
    val trackColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.16f)
    val thumbColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.72f)
    Box(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(max = maxHeight),
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .then(if (hasScroll) Modifier.padding(end = 12.dp) else Modifier)
                .verticalScroll(state),
            content = content,
        )
        if (hasScroll) {
            Canvas(Modifier.matchParentSize()) {
                val barWidth = 4.dp.toPx()
                val x = size.width - barWidth
                val viewport = state.viewportSize.toFloat().coerceAtLeast(1f)
                val max = state.maxValue.toFloat().coerceAtLeast(1f)
                val thumbHeight = (size.height * viewport / (viewport + max))
                    .coerceAtLeast(28.dp.toPx())
                    .coerceAtMost(size.height)
                val travel = (size.height - thumbHeight).coerceAtLeast(0f)
                val progress = (state.value.toFloat() / max).coerceIn(0f, 1f)
                val thumbTop = travel * progress
                val radius = CornerRadius(barWidth / 2f, barWidth / 2f)
                drawRoundRect(
                    color = trackColor,
                    topLeft = Offset(x, 0f),
                    size = Size(barWidth, size.height),
                    cornerRadius = radius,
                )
                drawRoundRect(
                    color = thumbColor,
                    topLeft = Offset(x, thumbTop),
                    size = Size(barWidth, thumbHeight),
                    cornerRadius = radius,
                )
            }
        }
    }
}

/**
 * 全站统一弹窗容器：22dp 圆角、surface 底色、左右 20dp 边距、最大 460dp、22dp 内边距；
 * 标题 18sp SemiBold，正文区 13～14sp，主操作是通栏 50dp 胶囊 Button，次操作是通栏 44dp TextButton。
 * 与 PermissionConsentDialog / CollarDialogs 同一套视觉语言，避免各页面直接使用 Material 默认 AlertDialog。
 *
 * 标题、kicker 与底部按钮固定；正文在独立区域里滚动（maxContentHeight，默认 360dp）。
 * 需要明确知情的长文弹窗传 acknowledgeContent=true，actions 会收到 canProceed：
 * 未滚到底时为 false，调用方应把主按钮 enabled=canProceed（禁用时 Material 自动呈灰色），取消/次按钮保持可用。
 */
@Composable
fun BambiDialog(
    title: String,
    onDismissRequest: () -> Unit,
    kicker: String? = null,
    scrollable: Boolean = true,
    maxContentHeight: Dp = 360.dp,
    acknowledgeContent: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
    actions: @Composable ColumnScope.(canProceed: Boolean) -> Unit,
) {
    val bodyScroll = rememberScrollState()
    val reachedEnd = rememberScrollToEndAcknowledged(bodyScroll)
    val canProceed = !acknowledgeContent || reachedEnd
    androidx.compose.ui.window.Dialog(
        onDismissRequest = onDismissRequest,
        properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false),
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
                if (!kicker.isNullOrBlank()) {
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
                            kicker,
                            fontSize = 11.sp,
                            lineHeight = 16.sp,
                            letterSpacing = 1.2.sp,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    Spacer(Modifier.height(12.dp))
                }
                Text(
                    title,
                    fontSize = 18.sp,
                    lineHeight = 25.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Spacer(Modifier.height(10.dp))
                if (scrollable) {
                    BambiScrollArea(state = bodyScroll, maxHeight = maxContentHeight, content = content)
                } else {
                    Column(Modifier.fillMaxWidth(), content = content)
                }
                Spacer(Modifier.height(18.dp))
                actions(canProceed)
            }
        }
    }
}

/** 统一主操作按钮（通栏 50dp 胶囊）；破坏性操作传 destructive=true。 */
@Composable
fun BambiDialogPrimaryButton(
    text: String,
    onClick: () -> Unit,
    destructive: Boolean = false,
    enabled: Boolean = true,
) {
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.fillMaxWidth().height(50.dp),
        shape = RoundedCornerShape(999.dp),
        colors = if (destructive) ButtonDefaults.buttonColors(
            containerColor = MaterialTheme.colorScheme.error,
            contentColor = MaterialTheme.colorScheme.onError,
        ) else ButtonDefaults.buttonColors(),
    ) {
        Text(
            text,
            fontSize = 14.sp,
            lineHeight = 18.sp,
            fontWeight = FontWeight.Medium,
        )
    }
}

/** 统一次操作（通栏 44dp TextButton）。 */
@Composable
fun BambiDialogSecondaryButton(
    text: String,
    onClick: () -> Unit,
    tint: Color = MaterialTheme.colorScheme.onSurfaceVariant,
) {
    TextButton(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().height(44.dp),
    ) {
        Text(text, fontSize = 14.sp, lineHeight = 18.sp, color = tint)
    }
}

/**
 * 锁定期拦截弹窗。
 *
 * 期内不允许：换档（沉浸/约束）、切换课程模式（计划/自由）、关掉「限制应用」「手机制服」
 * 「离开记账」。以前这些要么静默无效、要么只闪一条 Toast —— 点了没反应，玩家会以为 App 坏了。
 *
 * 这里统一成一句话：**为什么不行**，以及**现在还剩哪两条路**（完成今天的音频 / 重置进度）。
 */
@Composable
fun LockTermBlockedDialog(onDismiss: () -> Unit) {
    BambiDialog(
        title = stringResource(R.string.lock_blocked_title),
        onDismissRequest = onDismiss,
        content = {
            Text(
                stringResource(R.string.lock_blocked_body),
                fontSize = 13.sp,
                lineHeight = 21.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
        actions = { _ ->
            BambiDialogPrimaryButton(text = stringResource(R.string.lock_blocked_ok), onClick = onDismiss)
        },
    )
}

/**
 * 提权前的说明与同意弹窗。
 *
 * 规矩：**任何提权前都先由 App 自己说明一次**，用户点「继续」才弹系统权限框；
 * 点「稍后」不自动再弹（可到 设置 → 系统 → 权限 里手动补）。
 */
@Composable
fun PermissionConsentDialog(
    onConfirm: () -> Unit,
    onLater: () -> Unit,
) {
    BambiDialog(
        title = stringResource(R.string.perm_consent_title),
        onDismissRequest = { },
        acknowledgeContent = true,
        content = {
            // 三组「组 + 项」上下排列；日文权限名较长也独占整行。
            ConsentRow(stringResource(R.string.perm_group_remind), stringResource(R.string.perm_items_remind))
            Spacer(Modifier.height(8.dp))
            ConsentRow(stringResource(R.string.perm_group_control), stringResource(R.string.perm_items_control))
            Spacer(Modifier.height(8.dp))
            ConsentRow(stringResource(R.string.perm_group_lock), stringResource(R.string.perm_items_lock))
            Spacer(Modifier.height(14.dp))
            Text(
                stringResource(R.string.perm_consent_body),
                fontSize = 13.sp,
                lineHeight = 21.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
        actions = { canProceed ->
            BambiDialogPrimaryButton(
                stringResource(R.string.perm_consent_ok),
                onClick = onConfirm,
                enabled = canProceed,
            )
            Spacer(Modifier.height(4.dp))
            BambiDialogSecondaryButton(stringResource(R.string.perm_consent_later), onClick = onLater)
        },
    )
}

/**
 * 弹窗里的一组：组名一行、权限项一行。
 *
 * 原来是「组名左列 + 权限项右列」。中文/英文够用，但日文的权限名很长
 * （アクセシビリティ、サイレントモードへのアクセス…），右列只剩 150dp，
 * 会在词中间断行。改成上下排列后权限项独占整行。
 */
@Composable
private fun ConsentRow(group: String, items: String) {
    Column(Modifier.fillMaxWidth()) {
        Text(
            group,
            fontSize = 13.sp,
            lineHeight = 19.sp,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Spacer(Modifier.height(2.dp))
        Text(
            items,
            fontSize = 13.sp,
            lineHeight = 20.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/**
 * 首次启动的语言选择（在权限说明之前弹）。
 *
 * 各选项都用**语言自称**：中文 / English / 日本語 / Deutsch / Português (Brasil)，此时还没有“当前语言”。
 * 选完写偏好并重建 Activity，界面按新语言重新求值。
 */
@Composable
fun FirstRunLanguageDialog(onPick: (com.local.bambi.i18n.LocalePrefs.Lang) -> Unit) {
    androidx.compose.ui.window.Dialog(
        onDismissRequest = { },
        properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier.padding(horizontal = 20.dp).fillMaxWidth(0.88f).widthIn(max = 460.dp),
            shape = RoundedCornerShape(22.dp),
            color = MaterialTheme.colorScheme.surface,
        ) {
            Column(Modifier.fillMaxWidth().padding(22.dp)) {
                Text(
                    stringResource(R.string.lang_first_title),
                    fontSize = 17.sp,
                    lineHeight = 23.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Spacer(Modifier.height(12.dp))
                // 固定列表高度：以后语言增多只在弹窗内部滚动，不把弹窗越撑越长。
                Column(
                    Modifier
                        .fillMaxWidth()
                        .height(280.dp)
                        .verticalScroll(rememberScrollState()),
                ) {
                    LanguageChoice("中文") { onPick(com.local.bambi.i18n.LocalePrefs.Lang.ZH) }
                    Spacer(Modifier.height(8.dp))
                    LanguageChoice("English") { onPick(com.local.bambi.i18n.LocalePrefs.Lang.EN) }
                    Spacer(Modifier.height(8.dp))
                    LanguageChoice("日本語") { onPick(com.local.bambi.i18n.LocalePrefs.Lang.JA) }
                    Spacer(Modifier.height(8.dp))
                    LanguageChoice("Deutsch") { onPick(com.local.bambi.i18n.LocalePrefs.Lang.DE) }
                    Spacer(Modifier.height(8.dp))
                    LanguageChoice("Português (Brasil)") { onPick(com.local.bambi.i18n.LocalePrefs.Lang.PT) }
                }
            }
        }
    }
}

@Composable
private fun LanguageChoice(label: String, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Box(
            Modifier.fillMaxWidth().height(48.dp).padding(horizontal = 16.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            Text(
                label,
                fontSize = 15.sp,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
    }
}
