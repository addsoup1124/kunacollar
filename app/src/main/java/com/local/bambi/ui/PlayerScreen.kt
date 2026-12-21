package com.local.bambi.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.local.bambi.R
import com.local.bambi.player.LoopMode
import com.local.bambi.player.PlayerEngine
import com.local.bambi.player.PlayerState
import kotlinx.coroutines.delay

private fun hms(ms: Int): String {
    if (ms <= 0) return "0:00"
    val total = ms / 1000
    val h = total / 3600
    val m = total % 3600 / 60
    val s = total % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlayerScreen(state: PlayerState, freeMode: Boolean, onBack: () -> Unit) {
    com.local.bambi.player.PlayLog.log(androidx.compose.ui.platform.LocalContext.current, "PlayerScreen composed queue=" + state.queue.size + " current=" + (state.current != null) + " takeOver=" + state.queue.isNotEmpty())
    // 全控档 + 接管屏幕：播放期间整页换成催眠界面，只给「已播多久」和一个停止。
    //
    // 注意判定条件是 **队列还在**，不是 playing：
    // 切下一首时 PlayerEngine 会先把 playing 置 false 再异步 prepare，
    // 用 playing 当条件会让整个界面卸载再挂载，肉眼就是一次闪。
    // 队列只有在 stop() / 换日时才清空，所以拿它判断，切歌期间界面是连续的。
    if (com.local.bambi.immersive.ImmersivePrefs.mode == com.local.bambi.immersive.ImmersivePrefs.Mode.FULL &&
        com.local.bambi.immersive.ImmersivePrefs.holdScreen &&
        state.queue.isNotEmpty()
    ) {
        HypnosisTakeover(
            blob = state.current?.blob,
            positionMs = state.positionMs,
            // 准备阶段也算在计时里：prepareAsync 要 1~2 秒，只等 playing=true 会晚一两秒
            playing = state.playing,
            onStop = {
                PlayerEngine.stop()
                onBack()
            },
        )
        return
    }

    val track = state.current
    // 约束/支配：播放控制全部归它，UI 不给任何能改的控件
    val locked = com.local.bambi.immersive.ImmersivePrefs.playbackLocked
    var scrub by remember { mutableStateOf<Float?>(null) }
    var sleepLeft by remember { mutableIntStateOf(0) }
    var sleepChoice by remember { mutableIntStateOf(0) }
    // 定时小窗的开关
    var timerOpen by remember { mutableStateOf(false) }
    // 覆盖层定位用：根节点坐标、定时按钮坐标、小窗自身尺寸
    var rootCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }
    var timerAnchor by remember { mutableStateOf(Offset.Zero) }
    var popupSize by remember { mutableStateOf(IntSize.Zero) }
    // 一个 0→1 的量同时驱动透明度和位置，就是小窗的过渡
    val popupAlpha by animateFloatAsState(
        targetValue = if (timerOpen) 1f else 0f,
        animationSpec = tween(180),
        label = "timerPopup",
    )

    LaunchedEffect(Unit) {
        while (true) {
            sleepLeft = (PlayerEngine.sleepRemainingMs() / 1000).toInt()
            if (sleepLeft <= 0) sleepChoice = 0
            delay(1000)
        }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                ),
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            painter = painterResource(R.drawable.ic_arrow_back),
                            contentDescription = stringResource(R.string.p_back),
                            modifier = Modifier.size(24.dp),
                        )
                    }
                },
                title = {
                    Column {
                        Text(
                            track?.display ?: stringResource(R.string.p_not_playing),
                            style = MaterialTheme.typography.titleSmall,
                            maxLines = 1,
                        )
                        if (state.dayIndex > 0) {
                            Text(
                                "DAY ${state.dayIndex} · ${state.index + 1}/${state.queue.size}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        } else if (state.queue.isEmpty() &&
                            com.local.bambi.immersive.Coyote.autoConnect
                        ) {
                            // 播放前先连郊狼：连的过程中这里显示设备状态
                            Text(
                                com.local.bambi.immersive.Coyote.status.ifBlank { stringResource(R.string.cy_disconnected) },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                            )
                        }
                    }
                },
                actions = {
                    TextButton(onClick = {
                        PlayerEngine.stop()
                        onBack()
                    }) {
                        Text(stringResource(R.string.p_stop), color = MaterialTheme.colorScheme.error)
                    }
                },
            )
        },
    ) { pad ->
        // 定时小窗挂在这一层，当作独立覆盖层。
        //
        // 之前把它塞在传送控制那个 Box 里，结果一打开整段内容往下掉 ——
        // 因为 Modifier.offset 只移动绘制、**不改变测量**，而 Box 的高度
        // 取的是子节点最大值，凭空多出一个 168dp 的子节点，Box 就变高了。
        // 它是浮层，本来就不该参与排版。
        Box(
            Modifier
                .fillMaxSize()
                .padding(pad)
                .onGloballyPositioned { rootCoords = it }
        ) {
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(Modifier.height(20.dp))

            // 封面：大圆角软方块，配一层柔和的粉色底
            Surface(
                modifier = Modifier.size(176.dp),
                shape = RoundedCornerShape(28.dp),
                color = MaterialTheme.colorScheme.primaryContainer,
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        // 曲目编号。
                        //
                        // 要求是：**右边的数字不动，左边的往左**，也就是拉开中间的同时
                        // 整体视觉左移。
                        //
                        // 为什么不用 letterSpacing：它让整串变宽，而 Compose 居中的是
                        // 整串的排版宽度，于是两个数字会同时向外移。实测 "0" 左移 6px
                        // 的同时 "1" 右移了 4px —— "1" 动了，不符合要求。
                        //
                        // 这里用两个 Text 中间夹一段间隔，**末尾再补一段同样宽的不可见间隔**。
                        // 末尾那段把整组的居中基准往右"压"了 G，正好抵消掉 "1" 的位移：
                        //   总宽 = w0 + G + w1 + G
                        //   左边缘 = 中心 - (w0 + G + w1 + G)/2
                        //   "0" 中心 = 左边缘 + w0/2        = 原位置 - G   → 左移
                        //   "1" 中心 = 左边缘 + w0 + G + w1/2 = 原位置       → 不动
                        // 曲目编号。
                        //
                        // 两块要同时满足：
                        //   1. "1" 比 "0" 窄得多，直接排会显得整串偏右 —— 要让左边的数字往左一点
                        //   2. **切换 01/02/03 时排版不能跳** —— 各数字宽度不同，
                        //      整组宽度一变，居中位置就跟着变
                        //
                        // 第 2 点是关键：拆成两个 Text 加固定间隔只解决了"间距固定"，
                        // 没解决"整组宽度固定"。所以必须开 **等宽数字（tnum）**，
                        // 让每个数字的排版宽度完全一致，这样任何两位数组合的总宽都相同。
                        //
                        // 等宽之后，末尾那段不可见间隔的作用就和之前一样：
                        //   总宽 = W + G + W + G（W 恒定）
                        //   左边缘 = 中心 - (2W + 2G)/2
                        //   "0" 中心 = 左边缘 + W/2 = 原位置 - G   → 左移
                        //   "1" 中心 = 原位置                        → 不动
                        val no = "%02d".format(track?.order ?: 0)
                        val digitStyle = MaterialTheme.typography.headlineLarge.copy(
                            fontSize = 38.sp,
                            lineHeight = 42.sp,
                            fontWeight = FontWeight.Black,
                            fontFeatureSettings = "tnum",
                            color = MaterialTheme.colorScheme.primary,
                        )
                        val digitGap = 8.dp
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(no.take(1), style = digitStyle)
                            Spacer(Modifier.width(digitGap))
                            Text(no.drop(1), style = digitStyle)
                            Spacer(Modifier.width(digitGap))
                        }
                        Text(
                            "DAY ${state.dayIndex}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            state.error?.let {
                Spacer(Modifier.height(16.dp))
                Text(
                    it,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }

            // 「支配」档离开检测的状态提示：只说事实，不解释、不劝。
            if (com.local.bambi.immersive.ImmersivePrefs.mode ==
                com.local.bambi.immersive.ImmersivePrefs.Mode.FULL
            ) {
                val away = com.local.bambi.immersive.ImmersiveSession.awayNow
                if (away) {
                    Spacer(Modifier.height(16.dp))
                    Text(
                        stringResource(R.string.p_absent),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.outline,
                    )
                }
            }

            Spacer(Modifier.height(28.dp))

            Spacer(Modifier.height(28.dp))

            val dur = state.durationMs.coerceAtLeast(1)
            val shown = scrub ?: state.progress

            // 约束/支配：藏掉进度和时间。不让你知道还剩多久 ——
            // 知道剩多久就可以安排，可以安排就不叫被带着走。
            val hideProgress = locked

            if (!hideProgress) {
                Slider(
                    value = shown,
                    onValueChange = { scrub = it },
                    onValueChangeFinished = {
                        scrub?.let { PlayerEngine.seekTo((it * dur).toInt()) }
                        scrub = null
                    },
                    colors = SliderDefaults.colors(
                        thumbColor = MaterialTheme.colorScheme.primary,
                        activeTrackColor = MaterialTheme.colorScheme.primary,
                        inactiveTrackColor = MaterialTheme.colorScheme.outlineVariant,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(Modifier.fillMaxWidth()) {
                    Text(
                        hms((shown * dur).toInt()),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.weight(1f))
                    Text(
                        hms(state.durationMs),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            Spacer(Modifier.height(20.dp))

            // ---- 传送控制 ----
            // 约束/支配整排不显示：不能暂停、不能切歌、不能改循环、不能定时停。
            // 这一段里能做的只有"停止 = 本轮作废"。
            if (!locked) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // 定时停止
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    TransportIcon(
                        iconRes = R.drawable.ic_timer,
                        label = if (sleepLeft > 0) stringResource(R.string.p_sleep_left, hms(sleepLeft)) else stringResource(R.string.p_sleep_timer),
                        modifier = Modifier
                            // 把按钮的真实坐标报上去，小窗靠它定位
                            .onGloballyPositioned { c ->
                                val root = rootCoords
                                if (root != null) {
                                    timerAnchor = root.localPositionOf(c, Offset.Zero)
                                }
                            },
                    ) { timerOpen = !timerOpen }
                }

                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    TransportIcon(R.drawable.ic_prev, stringResource(R.string.p_prev)) { PlayerEngine.prev() }
                }

                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    Box(
                        Modifier
                            .size(60.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primary)
                            .clickable { PlayerEngine.toggle() },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            painter = painterResource(
                                if (state.playing) R.drawable.ic_pause else R.drawable.ic_play
                            ),
                            contentDescription = if (state.playing) stringResource(R.string.p_pause) else stringResource(R.string.p_play),
                            tint = MaterialTheme.colorScheme.onPrimary,
                            modifier = Modifier.size(26.dp),
                        )
                    }
                }

                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    TransportIcon(R.drawable.ic_next, stringResource(R.string.p_next)) { PlayerEngine.next() }
                }

                // 循环：三种模式三个不同的图形
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    TransportIcon(
                        iconRes = when (state.loopMode) {
                            LoopMode.OFF -> R.drawable.ic_play_once
                            LoopMode.ALL -> R.drawable.ic_repeat
                            LoopMode.ONE -> R.drawable.ic_repeat_one
                        },
                        label = stringResource(R.string.p_when_done, state.loopMode.label),
                    ) {
                        PlayerEngine.setLoopMode(
                            when (state.loopMode) {
                                LoopMode.OFF -> LoopMode.ALL
                                LoopMode.ALL -> LoopMode.ONE
                                LoopMode.ONE -> LoopMode.OFF
                            }
                        )
                    }
                }
            }
            }

            Spacer(Modifier.height(26.dp))

            // 约束/支配锁了倍速就整块不显示。
            // 不是把它置灰 —— 摆一个不能碰的控件，比不摆更像在逗你。
            val speedLocked = locked

            if (!speedLocked) {
                Label(stringResource(R.string.p_speed))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(0.75f, 1.0f, 1.25f, 1.5f).forEach { s ->
                        Pill(
                            text = if (s == 1.0f) "1.0×" else "${s}×",
                            selected = kotlin.math.abs(state.speed - s) < 0.01f,
                            modifier = Modifier.weight(1f),
                        ) { PlayerEngine.setSpeed(s) }
                    }
                }
            }

            Spacer(Modifier.height(12.dp))

            // ---- 自由模式：曲目列表 ----
            // 严格模式靠"放完自动进下一条"走流程，不需要列表；
            // 自由模式就是要随便挑，所以下面直接摆出来。
            if (!locked && freeMode && state.queue.isNotEmpty()) {
                Spacer(Modifier.height(12.dp))
                Label(stringResource(R.string.p_tracks))
                state.queue.forEachIndexed { i, t ->
                    val active = i == state.index
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 8.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .clickable { PlayerEngine.jumpTo(i) },
                        shape = RoundedCornerShape(14.dp),
                        color = if (active) MaterialTheme.colorScheme.primaryContainer
                        else MaterialTheme.colorScheme.surface,
                        border = if (active) null
                        else BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    ) {
                        Row(
                            Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                "%02d".format(t.order),
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                color = if (active) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.outline,
                                modifier = Modifier.width(30.dp),
                            )
                            Column(Modifier.weight(1f)) {
                                Text(
                                    t.display,
                                    style = MaterialTheme.typography.bodySmall,
                                    fontWeight = if (active) FontWeight.Bold else FontWeight.Normal,
                                    maxLines = 1,
                                )
                                val realName = t.name
                                if (realName != null && realName != t.display) {
                                    Text(
                                        realName,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                    )
                                }
                            }
                            // 固定的 24dp 槽位。不管是在播放还是暂停，
                            // 也不管有没有指示符，这个位置占的宽度都不变。
                            // 之前直接用 "▮▮" / "▶" 两个字符，字宽不一样，
                            // 一点暂停整行就会左右微动。
                            Box(
                                Modifier.size(24.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                if (active) {
                                    Icon(
                                        painter = painterResource(
                                            if (state.playing) R.drawable.ic_pause
                                            else R.drawable.ic_play
                                        ),
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(40.dp))
        }

        // ---- 定时小窗：独立覆盖层，完全不参与排版 ----
        // 位置由定时按钮的真实坐标算出来（onGloballyPositioned），
        // 不是一个写死的偏移量，所以屏幕多高、内容滚到哪都对得上。
        if (popupAlpha > 0.01f) {
            Surface(
                modifier = Modifier
                    .offset {
                        IntOffset(
                            x = timerAnchor.x.toInt(),
                            y = (timerAnchor.y - popupSize.height - 8.dp.toPx()).toInt(),
                        )
                    }
                    // 首帧还不知道自身高度，先不画，量完再显示，避免闪一下
                    .alpha(if (popupSize.height == 0) 0f else popupAlpha)
                    .onGloballyPositioned { popupSize = it.size },
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(
                    1.dp,
                    MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f),
                ),
                shadowElevation = 10.dp,
            ) {
                Column(Modifier.width(150.dp).padding(vertical = 8.dp)) {
                    Text(
                        stringResource(R.string.p_sleep_timer),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(
                            start = 16.dp, end = 16.dp, top = 4.dp, bottom = 6.dp,
                        ),
                    )
                    listOf(15, 30, 60, 0).forEach { m ->
                        val sel = sleepChoice == m
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clickable {
                                    sleepChoice = m
                                    PlayerEngine.setSleepTimer(m)
                                    timerOpen = false
                                }
                                .padding(horizontal = 16.dp, vertical = 11.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                if (m == 0) stringResource(R.string.p_close) else stringResource(R.string.p_minutes, m),
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = if (sel) FontWeight.Bold else FontWeight.Normal,
                                color = if (sel) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.weight(1f),
                            )
                            if (sel) {
                                Text(
                                    "·",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }
                        }
                    }
                }
            }
        }
        }
    }
}

/**
 * 功能键：前进/后退/定时/循环都用这一个。
 *
 * 五个按钮规格完全一致：52dp 圆形热区、26dp 图标、统一的 onSurface 颜色。
 *
 * **不加任何激活底色**。之前给激活状态垫了一层主色淡底圆，
 * 结果「停止」是透明的、「列表/单曲」是粉底，同一排按钮三种底色，看着很杂。
 * 状态本身已经由图形表达了 —— →| 是停止、⟳ 是列表、⟳1 是单曲，
 * 再加底色是重复表达，反而破坏一致性。
 */
@Composable
private fun TransportIcon(
    iconRes: Int,
    label: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Box(
        modifier
            .size(52.dp)
            .clip(CircleShape)
            .clickable { onClick() },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            painter = painterResource(iconRes),
            contentDescription = label,
            tint = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.size(26.dp),
        )
    }
}

@Composable
private fun Label(text: String) {
    Text(
        text,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        fontWeight = FontWeight.Medium,
        letterSpacing = 0.8.sp,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 8.dp),
    )
}

/** 胶囊选项：未选中是描边，选中是实心，不分两种圆角 */
@Composable
internal fun Pill(
    text: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    Surface(
        modifier = modifier
            .height(40.dp)
            .alpha(if (enabled) 1f else 0.38f)
            .clip(RoundedCornerShape(999.dp))
            .clickable(enabled = enabled, onClick = onClick),
        shape = RoundedCornerShape(999.dp),
        color = if (selected) MaterialTheme.colorScheme.primary
        else MaterialTheme.colorScheme.surface,
        border = if (selected) null else BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(
                text,
                style = MaterialTheme.typography.labelMedium,
                color = if (selected) MaterialTheme.colorScheme.onPrimary
                else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
