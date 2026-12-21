package com.local.bambi.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.local.bambi.R
import androidx.compose.ui.unit.sp
import com.local.bambi.ui.theme.Figtree
import kotlinx.coroutines.delay
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin

/**
 * 支配 · 接管屏幕。
 *
 * 设计原则是「看着不累」：
 *   - 不放任何高频闪烁。所有动效周期都在十几秒以上
 *   - 环几乎不动，只是极慢地向外涌；没有脉冲、没有变色闪
 *   - 亮度整体压得很低，夜里看不刺眼
 *   - 中心一句指令词，每 12 秒才换一次
 *
 * 参考方向来自 X 上 hypno / bambi 圈子的通用做法（同心螺旋 + 中心命令词），
 * 但把那些视频里常见的频闪全部去掉了。
 */
@Composable
fun HypnosisTakeover(blob: String?, positionMs: Int, playing: Boolean, onStop: () -> Unit) {
    // ---- 已播时长 ----
    // 不用 positionMs：那是「当前这一首」的进度，切歌会归零。
    // 存在 PlaySessionClock（进程级单例）而不是 remember 里：
    // 息屏再亮会重建 Activity，remember 会跟着丢掉，计时就归零了。
    // 暂停不计、切歌不断；会话边界由 PlayerEngine 负责重置。
    val playingNow by rememberUpdatedState(playing)
    LaunchedEffect(Unit) {
        var last = android.os.SystemClock.elapsedRealtime()
        while (true) {
            delay(250)
            val now = android.os.SystemClock.elapsedRealtime()
            if (playingNow) com.local.bambi.player.PlaySessionClock.add(now - last)
            last = now
        }
    }
    val totalSec = com.local.bambi.player.PlaySessionClock.elapsedMs / 1000
    val mm = totalSec / 60
    val ss = totalSec % 60

    // ---- 屏幕上说的话 ----
    // 取自 Bambi Sleep 那种对着听者说话的语气：第二人称、现在时、不断重复的肯定句。
    // 不是触发词（那东西音频里已经有了），而是一句句「你……」。每 12 秒换一句。
    // 每一句都对应 Bambi Bimbodoll Conditioning 台本里真实出现的句子：
    //   "you're going to be such a good girl"        -> 你是个好女孩
    //   "deeper and deeper / ready to obey"          -> 越来越深，准备好服从
    //   "listen to the sound of my voice"            -> 听着我的声音
    //   "take a deep breath ... just start to relax" -> 慢慢呼吸，放松下来
    //   "you are Bambi now"                          -> 你现在是 Bambi
    //   "as you go blank"                            -> 脑子一点点变空
    //   "sleep and obey"                             -> 睡着，然后服从
    //   "forgetting feels wonderful"                 -> 忘掉，感觉很舒服
    //   "that's a good girl"                         -> 做我的好女孩
        // 语言可以切换，这里不能放进 remember —— 每次重组都要按当前语言取。
    val lines = listOf(
            stringResource(R.string.h1),
            stringResource(R.string.h2),
            stringResource(R.string.h3),
            stringResource(R.string.h4),
            stringResource(R.string.h5),
            stringResource(R.string.h6),
            stringResource(R.string.h7),
            stringResource(R.string.h8),
            stringResource(R.string.h9),
        )
    var lineIdx by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        while (true) {
            // 60 秒一换。催眠这种东西，一句话得有余地落下去，快了就只是走马灯。
            delay(60_000)
            lineIdx = (lineIdx + 1) % lines.size
        }
    }
    // 换句时淡入，不要硬切
    // ---- 触发词跟随 ----
    // 音频念到 BAMBI SLEEP / GOOD GIRL 这类词时，中心换成那个词。
    // 只是查表（TriggerTimeline），不做识别。
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val trigger = com.local.bambi.immersive.TriggerTimeline.displayFor(ctx, blob, positionMs)
    val targetText = if (trigger != null) {
        HypnoText(titleCase(trigger), trigger = true)
    } else {
        HypnoText(lines[lineIdx], trigger = false)
    }

    // ---- 文字切换：串行淡化，全程只有一段文字 ----
    //
    // 之前用 Crossfade 会有"往右挪一点"的感觉，原因：
    // Crossfade 在过渡期间**同时画两段文字**，两段文字宽度不同、各自居中，
    // 于是左边缘位置不同，叠加在一起就显出横向位移。
    //
    // 现在改成：旧文字先淡化到 0 -> 换内容 -> 新文字从 0 淡回来。
    // 任何时刻屏幕上只有一段文字，位置永远不变，看起来就是"溶解"。
    var shownText by remember { mutableStateOf(targetText) }
    val textAlpha = remember { Animatable(1f) }
    LaunchedEffect(targetText) {
        if (targetText == shownText) return@LaunchedEffect
        textAlpha.animateTo(0f, tween(520, easing = LinearEasing))
        shownText = targetText
        textAlpha.animateTo(1f, tween(760, easing = LinearEasing))
    }

    val trans = rememberInfiniteTransition(label = "hypno")
    // 环外涌：18 秒走一轮，肉眼几乎察觉不到「动」
    val flow by trans.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(18_000, easing = LinearEasing), RepeatMode.Restart),
        label = "flow",
    )
    // 整体极慢旋转：2 分钟一圈
    val spin by trans.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(120_000, easing = LinearEasing), RepeatMode.Restart),
        label = "spin",
    )

    val pink = Color(0xFFFF4D94)
    val magenta = Color(0xFFB02A78)
    val violet = Color(0xFF6A2A8E)

    Box(
        Modifier
            .fillMaxSize()
            .background(Color(0xFF060209)),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val c = Offset(size.width / 2f, size.height / 2f)
            val maxR = size.maxDimension * 0.80f

            // ---- 底色：中心一点暗紫红，四周几乎全黑 ----
            drawRect(
                Brush.radialGradient(
                    colors = listOf(
                        Color(0xFF2A0819),
                        Color(0xFF14040E),
                        Color(0xFF060209),
                    ),
                    center = c,
                    radius = size.maxDimension * 0.70f,
                )
            )

            // ---- 同心环（保留「内粗外细」的纵深感）----
            // 中心会闪的原因：环从 t=0 生成时半径≈0，但线宽是 12dp，
            // 等于在圆心糊了一个 12dp 的实心小圆点，而且是满亮度 —— 看着就是闪。
            //
            // 两个办法一起用，把闪压掉但不牺牲粗细：
            //   1. 环不从 0 起步，从 minR（6% 半径）开始 —— 最小也还是个环，不是点
            //   2. 前 20% 淡入 —— 它在中心附近的时候是透明的，涨起来才看得见
            // ---- 同心环：14 圈，间距拉开，不要糊成一团 ----
            // 只改一处：线宽不能超过半径的 1.5 倍。
            // 原因是环刚生成时半径接近 0，而线宽有 12dp，等于在圆心糊了个实心点、
            // 而且是满亮度 —— 这就是「中心频闪」。限一下宽度，点就没了，其余观感不变。
            val rings = 14
            for (i in 0 until rings) {
                val t = ((i + flow) % rings) / rings.toFloat()
                val r = t * maxR
                val fade = (1f - t).pow(1.4f)
                val col = if (t < 0.5f) lerp(pink, magenta, t / 0.5f)
                else lerp(magenta, violet, (t - 0.5f) / 0.5f)
                val w = (2f + 10f * (1f - t)).dp.toPx().coerceAtMost(r * 1.5f)
                drawCircle(
                    color = col,
                    radius = r,
                    center = c,
                    style = Stroke(width = w, cap = StrokeCap.Round),
                    alpha = fade * 0.26f,
                )
            }

            // ---- 一条很淡的螺旋，只是让画面不那么死 ----
            val arms = 4
            val turns = 2.2f
            val steps = 220
            val twoPi = (2 * PI).toFloat()
            val baseRot = spin * PI.toFloat() / 180f
            repeat(arms) { a ->
                val path = androidx.compose.ui.graphics.Path()
                for (k in 0..steps) {
                    val t = k / steps.toFloat()
                    val r = maxR * t
                    val ang = t * turns * twoPi + baseRot + a * (twoPi / arms)
                    val x = c.x + cos(ang) * r
                    val y = c.y + sin(ang) * r
                    if (k == 0) path.moveTo(x, y) else path.lineTo(x, y)
                }
                drawPath(
                    path,
                    brush = Brush.sweepGradient(
                        listOf(pink, violet, magenta, violet, pink),
                        center = c,
                    ),
                    alpha = 0.10f,
                    style = Stroke(width = 1.dp.toPx(), cap = StrokeCap.Round),
                )
            }

            // ---- 中心一点柔光，不呼吸 ----
            drawCircle(
                Brush.radialGradient(
                    colors = listOf(Color(0x4DFF9EC9), Color(0x00FF9EC9)),
                    center = c,
                    radius = 130.dp.toPx(),
                ),
                radius = 130.dp.toPx(),
                center = c,
            )
        }

        // ---- 一句话 + 计时 ----
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            // 文字切换：只做透明度，不碰任何几何属性。
            //
            // 之前用 Crossfade 会"画布在动"，原因有两个：
            //   1. 触发词 40sp、常规句子 30sp，Crossfade 期间两段文字大小不同，
            //      肉眼看到的是字号在缩放在跳动，不是纯粹的淡入淡出；
            //   2. 字距、行高、颜色也各不相同，布局在过渡中被重新测量。
            // 现在统一成同一套排版参数，只有 color 的 alpha 在变，
            // 文字的位置、大小、字距全程不动，换字就是一次干净的溶解。
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 120.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = shownText.text,
                    color = (if (shownText.trigger) Color(0xFFFFF1F7) else Color(0xFFEBD3DF))
                        .copy(alpha = textAlpha.value),
                    fontSize = 34.sp,
                    fontWeight = FontWeight.Light,
                    fontFamily = Figtree,
                    letterSpacing = 5.sp,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    lineHeight = 50.sp,
                    modifier = Modifier.padding(horizontal = 36.dp),
                )
            }
            Spacer(Modifier.height(26.dp))
            Text(
                text = "%02d:%02d".format(mm, ss),
                color = Color(0x8CFFB8D4),
                fontSize = 24.sp,
                fontFamily = FontFamily.Monospace,
                letterSpacing = 3.sp,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = if (playing) stringResource(R.string.h10) else stringResource(R.string.h11),
                color = Color(0x59FF9EC9),
                fontSize = 11.sp,
                letterSpacing = 4.sp,
            )
        }

        TextButton(
            onClick = onStop,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 64.dp),
        ) {
            Text(stringResource(R.string.h12), color = Color(0x33FFFFFF), fontSize = 12.sp)
        }
    }
}

/** "GOOD GIRL" -> "Good Girl"。全大写太硬，标题大小写柔和很多。 */
private fun titleCase(s: String): String =
    s.split(' ').joinToString(" ") { w ->
        if (w.isEmpty()) w
        else w.substring(0, 1).uppercase() + w.substring(1).lowercase()
    }

/**
 * 中心文字的两种形态。做成 data class 是为了让 Crossfade 能按「内容」判断是否要过渡：
 * 从常规句子切到触发词、或反向切回，都会走一次淡出+淡入。
 */
private data class HypnoText(val text: String, val trigger: Boolean)
