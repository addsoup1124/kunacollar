package com.local.bambi.ui

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.local.bambi.R
import com.local.bambi.data.GenTask
import com.local.bambi.data.TaskBoard
import com.local.bambi.data.TaskStore
import com.local.bambi.map.LocationSource
import com.local.bambi.map.MapStatus
import com.local.bambi.map.MapStore
import com.local.bambi.map.Pt
import com.local.bambi.map.RealMap
import kotlin.math.atan2
import kotlin.math.hypot

/** 走到多少米以内算"到了" */
private const val ARRIVE_M = 60f

/**
 * 任务针的颜色。
 * 刻意不用主色（粉），否则在地图上跟"我的位置"那个粉点根本分不清 —— 之前就是这样。
 */
private val TASK_PIN = Color(0xFF5B4BD6)

/** "我的位置"那圈的深色描边，用来在浅色路面上拉出对比 */
private val ME_RING = Color(0xFF3A2A33)

/** 底部横条往上拖多少像素算"唤出导航栏" */
private const val REVEAL_DRAG_PX = 24f

@Composable
fun MapScreen(store: TaskStore, onRevealNav: () -> Unit) {
    val ctx = LocalContext.current
    val fix by LocationSource.fix.collectAsState()
    val anchor by LocationSource.anchor.collectAsState()
    val map by MapStore.map.collectAsState()
    val mapStatus by MapStore.status.collectAsState()
    val mapError by MapStore.error.collectAsState()
    val mapConsent by MapStore.pendingConsent.collectAsState()
    mapConsent?.let { pending -> MapConsentDialog(pending) }

    val mode = store.mode
    val task: GenTask = remember(mode) { TaskBoard.forEpochDay(TaskBoard.todayEpochDay(), mode) }

    var zoom by remember { mutableFloatStateOf(0.5f) }   // 每米多少像素
    var follow by remember { mutableStateOf(true) }      // 相机是否跟着我
    // 一旦手指拖过，相机就固定在这个点（米），不再跟着我
    var freeX by remember { mutableFloatStateOf(0f) }
    var freeY by remember { mutableFloatStateOf(0f) }

    var permTick by remember { mutableIntStateOf(0) }
    val hasPerm = remember(permTick) { LocationSource.anyPermission(ctx) }

    val locLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        permTick++
        if (result.values.any { it }) LocationSource.start()
    }

    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val obs = LifecycleEventObserver { _, e ->
            if (e == Lifecycle.Event.ON_RESUME) {
                permTick++
                if (LocationSource.anyPermission(ctx)) LocationSource.start()
            }
        }
        owner.lifecycle.addObserver(obs)
        onDispose { owner.lifecycle.removeObserver(obs) }
    }

    LaunchedEffect(Unit) {
        if (LocationSource.anyPermission(ctx)) {
            LocationSource.start()
        } else {
            locLauncher.launch(
                arrayOf(
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION,
                )
            )
        }
    }

    val fixKey = fix?.let { "%.3f_%.3f".format(it.lat, it.lon) }
    LaunchedEffect(fixKey, hasPerm) {
        val f = fix ?: return@LaunchedEffect
        if (hasPerm) MapStore.ensureFor(ctx, f.lat, f.lon)
    }

    // 精度圈平滑过渡。
    // GPS 回调每秒一次，精度值在几米到几十米之间乱跳；直接用原始值画，
    // 那个圈就会一胀一缩地闪，看着像在反复重画。这里让它慢慢趋近目标值。
    val accSmooth by animateFloatAsState(
        targetValue = fix?.accuracyM ?: 0f,
        animationSpec = tween(1200),
        label = "accuracy",
    )

    val m = map
    val me: Pt? = if (m != null && fix != null) m.project(fix!!.lat, fix!!.lon) else null
    val anchorWorld: Pt? = if (m != null && anchor != null) {
        m.project(anchor!!.lat, anchor!!.lon)
    } else null
    val taskWorld: Pt? = anchorWorld?.let { Pt(it.x + task.offsetXM, it.y + task.offsetYM) }
    val distTask = if (me != null && taskWorld != null) {
        hypot(taskWorld.x - me.x, taskWorld.y - me.y)
    } else null
    val arrived = distTask != null && distTask <= ARRIVE_M

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val c = MaterialTheme.colorScheme
        val land = c.background
        val greenCol = c.surfaceVariant
        val waterCol = c.primaryContainer
        val minorRoad = c.surface
        val majorRoad = c.outlineVariant
        val accent = c.primary
        val onAcc = c.onPrimary
        val labelCol = c.onSurfaceVariant
        val tm = rememberTextMeasurer()

        val hPx = with(LocalDensity.current) { maxHeight.toPx() }

        // 视野跟着模式走：模式视野半径大约占屏幕高度的 42%
        LaunchedEffect(mode, hPx) {
            if (hPx > 0f) {
                zoom = (0.42f * hPx / mode.viewRadiusM).coerceIn(0.05f, 40f)
                follow = true
            }
        }

        val canvasTop = 96.dp
        val canvasBottom = 132.dp

        Canvas(
            Modifier
                .fillMaxSize()
                .padding(top = canvasTop, bottom = canvasBottom)
                // 双指缩放 + 单指拖动。拖动之后相机就脱开我的位置，
                // 否则地图会一直把我拽回屏幕中心，根本拖不动。
                .pointerInput(Unit) {
                    detectTransformGestures { _, pan, zoomChange, _ ->
                        if (follow) {
                            freeX = me?.x ?: anchorWorld?.x ?: 0f
                            freeY = me?.y ?: anchorWorld?.y ?: 0f
                            follow = false
                        }
                        zoom = (zoom * zoomChange).coerceIn(0.05f, 40f)
                        // pan 是屏幕像素，除以 zoom 换成米；
                        // 屏幕 y 向下、世界 y 向上，所以符号要反
                        freeX -= pan.x / zoom
                        freeY += pan.y / zoom
                    }
                }
        ) {
            drawRect(color = land, size = size)

            if (m == null) return@Canvas

            val camX = if (follow) (me?.x ?: anchorWorld?.x ?: 0f) else freeX
            val camY = if (follow) (me?.y ?: anchorWorld?.y ?: 0f) else freeY

            fun sx(wx: Float) = size.width / 2f + (wx - camX) * zoom
            fun sy(wy: Float) = size.height / 2f - (wy - camY) * zoom
            fun o(p: Pt) = Offset(sx(p.x), sy(p.y))

            drawPolys(m.green, greenCol, ::o, zoom)
            drawPolys(m.water, waterCol, ::o, zoom)
            drawRoads(m, minorRoad, majorRoad, ::o, zoom)

            // 任务落点：**只有需要出门的模式才画**。
            // 室内任务的"地点"是浴室、床边这种房间内的位置，那不是地图坐标，
            // 画个针在地图上等于告诉用户"去别的地方"，是错的。
            if (mode.needsTravel) {
                taskWorld?.let { tw -> drawTaskPin(o(tw), TASK_PIN, arrived, tm) }
            }

            // 我的位置
            me?.let { mw ->
                val p = o(mw)
                // 精度圈：用平滑后的值，并且**封顶在屏幕短边的 28%**。
                // 当前缩放很高（室内/楼道模式的视野只有一两百米），
                // 不加限制的话一个 20m 的精度圈就能糊住半个屏幕。
                val accPx = (accSmooth * zoom).coerceAtMost(size.minDimension * 0.28f)
                if (accPx > 16f) {
                    drawCircle(accent.copy(alpha = 0.07f), accPx, p)
                    drawCircle(accent.copy(alpha = 0.32f), accPx, p, style = Stroke(1.2f))
                }
                // 三层：白底 → 深色描边 → 粉色实心。
                // 只画"白圈 + 粉点"在粉底和白色路面上几乎看不见，所以补一道深色环。
                drawCircle(Color.White, 15f, p)
                drawCircle(ME_RING, 13.5f, p, style = Stroke(2.5f))
                drawCircle(accent, 9.5f, p)
                // 朝向线，只有拿到有效方位角才画
                fix?.bearing?.let { b ->
                    if (b >= 0f) {
                        val rad = Math.toRadians((b - 90.0).toDouble())
                        val ex = p.x + (kotlin.math.cos(rad) * 30).toFloat()
                        val ey = p.y + (kotlin.math.sin(rad) * 30).toFloat()
                        drawLine(accent, p, Offset(ex, ey), strokeWidth = 4f)
                    }
                }
            }

            // 比例尺靠左下，署名靠右下，两者都贴着画布底边往上留 8px，
            // 之前两者挤在同一行还压住了任务卡，所以这里分开摆、留足余量。
            drawScaleBar(labelCol.copy(alpha = 0.85f), tm, zoom)
            drawAttribution(m.attribution, labelCol, tm)
        }

        // ---- 底部把手：唤出 App 导航栏 ----
        //
        // 地图页的导航栏永远是收起的，而地图是一张 Canvas、没有可滚动内容，
        // 所以 nestedScroll 那套手势在地图页不触发 —— 必须给一个常驻把手。
        //
        // 这里不存在"收起来之后找不到入口"的问题：把手在地图页是一直显示的。
        // 位置就贴着屏幕底部那根系统手势条，做大了好按。
        Surface(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 4.dp)
                .clip(RoundedCornerShape(999.dp))
                .clickable { onRevealNav() },
            shape = RoundedCornerShape(999.dp),
            color = c.surface,
            border = BorderStroke(1.dp, c.outlineVariant.copy(alpha = 0.8f)),
            shadowElevation = 3.dp,
        ) {
            Box(
                Modifier.width(140.dp).height(36.dp),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    Modifier
                        .width(56.dp)
                        .height(5.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .background(c.outline.copy(alpha = 0.55f))
                )
            }
        }

        // ---- 右侧功能键：三个都是圆钮，统一形状 ----
        // 第三个原来是带文字的长条按钮，跟上面两个圆钮不是一套视觉，很突兀。
        // 现在换成准心图标，三个按钮形状、大小、间距完全一致。
        Column(
            Modifier
                .align(Alignment.CenterEnd)
                .padding(end = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            RoundBtn(onClick = { zoom = (zoom * 1.4f).coerceAtMost(40f) }) {
                Text("＋", style = MaterialTheme.typography.titleMedium, color = c.onSurface)
            }
            RoundBtn(onClick = { zoom = (zoom / 1.4f).coerceAtLeast(0.05f) }) {
                Text("－", style = MaterialTheme.typography.titleMedium, color = c.onSurface)
            }
            // 回到我 + 重新锚定
            RoundBtn(onClick = {
                follow = true
                LocationSource.resetAnchor()
            }) {
                Icon(
                    painter = painterResource(R.drawable.ic_locate),
                    contentDescription = "回到我",
                    tint = c.onSurface,
                    modifier = Modifier.size(24.dp),
                )
            }
        }

        // ---- 底部任务卡 ----
        Surface(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .padding(start = 16.dp, end = 16.dp, bottom = 48.dp),
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surface,
        ) {
            Column(Modifier.padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "今日任务",
                        style = MaterialTheme.typography.labelSmall,
                        color = c.onSurfaceVariant,
                    )
                    Spacer(Modifier.weight(1f))
                    Text(
                        when {
                            // 不需要出门的任务根本没有"目的地"，说距离没意义
                            !mode.needsTravel -> "原地完成"
                            !hasPerm -> "未授权定位"
                            fix == null -> "定位中…"
                            mapStatus == MapStatus.FETCHING -> "正在获取本地地图…"
                            mapStatus == MapStatus.ERROR -> "地图获取失败"
                            arrived -> "已到达"
                            else -> "${fmtM(distTask ?: 0f)} 外"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = if (mode.needsTravel && arrived) accent else c.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.height(4.dp))
                Text(task.title, style = MaterialTheme.typography.titleSmall)
                Spacer(Modifier.height(2.dp))
                Text(
                    // 出门类任务没有"房间里的位置"这回事，别硬塞一个 place 上去
                    if (mode.needsTravel) task.mode.label + " · " + task.durationText
                    else task.mode.label + " · " + task.place.label + " · " + task.durationText,
                    style = MaterialTheme.typography.labelSmall,
                    color = c.onSurfaceVariant,
                )

                if (me != null && taskWorld != null && !arrived && mode.needsTravel) {
                    val ang = Math.toDegrees(
                        atan2((taskWorld.y - me.y).toDouble(), (taskWorld.x - me.x).toDouble())
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "朝${compass(ang)}走，约 ${fmtM(distTask ?: 0f)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = accent,
                    )
                }

                if (!hasPerm) {
                    Spacer(Modifier.height(10.dp))
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(999.dp))
                            .background(accent)
                            .clickable {
                                locLauncher.launch(
                                    arrayOf(
                                        Manifest.permission.ACCESS_FINE_LOCATION,
                                        Manifest.permission.ACCESS_COARSE_LOCATION,
                                    )
                                )
                            }
                            .padding(vertical = 11.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text("开启定位", style = MaterialTheme.typography.labelLarge, color = onAcc)
                    }
                } else if (mapStatus == MapStatus.ERROR) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        (mapError ?: "获取失败") + "　点击重试",
                        style = MaterialTheme.typography.labelSmall,
                        color = c.error,
                        modifier = Modifier.clickable {
                            fix?.let { MapStore.requestNetworkAgain(ctx, it.lat, it.lon) }
                        },
                    )
                }
            }
        }

        // ---- 底部横条：往上拖（或者点一下）唤出 App 导航栏 ----
        // 不给这个的话，在地图页就只剩系统手势可用，一拉出来的是系统导航栏。
        Box(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .height(26.dp)
                .pointerInput(Unit) {
                    detectVerticalDragGestures { _, drag ->
                        if (drag < -REVEAL_DRAG_PX) onRevealNav()
                    }
                }
                .clickable { onRevealNav() },
            contentAlignment = Alignment.Center,
        ) {
            Box(
                Modifier
                    .width(48.dp)
                    .height(4.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(labelCol.copy(alpha = 0.45f))
            )
        }
    }
}

@Composable
private fun RoundBtn(onClick: () -> Unit, content: @Composable () -> Unit) {
    Surface(
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surface,
        shadowElevation = 2.dp,
        onClick = onClick,
    ) {
        Box(
            // 从 42dp 放大到 50dp，之前偏小不好点
            Modifier.size(50.dp),
            contentAlignment = Alignment.Center,
        ) {
            content()
        }
    }
}

/**
 * 任务落点画成**地图针**：圆头 + 三角尾，针尖指着具体坐标。
 *
 * 形状和颜色都跟"我的位置"拉开 ——
 * 我是"带白圈的圆点"，任务针是"紫针"，一眼就能分清哪个是哪个。
 */
private fun DrawScope.drawTaskPin(
    p: Offset,
    col: Color,
    arrived: Boolean,
    tm: TextMeasurer,
) {
    val r = if (arrived) 15f else 12f
    val head = Offset(p.x, p.y - r * 1.7f)

    // 地面投影，让针看着是"立"在地上的
    drawCircle(col.copy(alpha = 0.18f), r * 0.95f, p)

    // 三角尾
    val tail = Path().apply {
        moveTo(head.x, head.y + r * 0.5f)
        lineTo(p.x - r * 0.72f, head.y + r * 0.72f)
        lineTo(p.x, p.y)
        lineTo(p.x + r * 0.72f, head.y + r * 0.72f)
        close()
    }
    drawPath(tail, col)

    // 圆头
    drawCircle(Color.White, r * 1.42f, head)
    drawCircle(col, r, head)
    drawCircle(Color.White, r * 0.4f, head)

    // 针顶上的标签，免得用户还要猜这个紫针是什么
    val laid = tm.measure(
        if (arrived) "任务·到了" else "任务",
        TextStyle(fontSize = 10.sp, color = col, fontWeight = FontWeight.Bold),
    )
    drawText(
        laid,
        topLeft = Offset(
            head.x - laid.size.width / 2f,
            head.y - r * 1.42f - laid.size.height - 4f,
        ),
    )
}

// ---------------- 绘制 ----------------

private fun DrawScope.drawPolys(
    polys: List<List<Pt>>,
    col: Color,
    o: (Pt) -> Offset,
    zoom: Float,
) {
    polys.forEach { poly ->
        if (poly.size < 3) return@forEach
        val p = Path()
        val f = o(poly.first())
        p.moveTo(f.x, f.y)
        for (i in 1 until poly.size) {
            val q = o(poly[i])
            p.lineTo(q.x, q.y)
        }
        p.close()
        drawPath(p, col)
    }
}

private fun DrawScope.drawRoads(
    m: RealMap,
    minor: Color,
    major: Color,
    o: (Pt) -> Offset,
    zoom: Float,
) {
    var layer = 5
    while (layer >= 0) {
        val col = if (layer <= 1) major else minor
        for (r in m.roads) {
            if (r.layer != layer) continue
            val w = (r.widthM * zoom).coerceAtLeast(1.1f)
            var prev: Offset? = null
            for (p in r.pts) {
                val q = o(p)
                prev?.let { drawLine(col, it, q, strokeWidth = w) }
                prev = q
            }
        }
        layer--
    }
}

/**
 * 比例尺挪到**左上角**。
 *
 * 原来放左下角，跟底部的任务卡重叠了 —— 卡片一高就把它压住。
 * 顶部右边是缩放按钮，左边本来就是空的，放这儿永远不会被挡。
 */
private fun DrawScope.drawScaleBar(label: Color, tm: TextMeasurer, zoom: Float) {
    val barM = niceBar(110f / zoom)
    val barPx = barM * zoom
    val x0 = 12f
    val yLine = 14f

    drawLine(label, Offset(x0, yLine), Offset(x0 + barPx, yLine), strokeWidth = 3f)
    drawLine(label, Offset(x0, yLine - 6f), Offset(x0, yLine + 6f), strokeWidth = 3f)
    drawLine(label, Offset(x0 + barPx, yLine - 6f), Offset(x0 + barPx, yLine + 6f), strokeWidth = 3f)
    // 文字画在刻度线下面，免得顶出画布上边缘
    drawText(
        tm,
        if (barM >= 1000) "${(barM / 1000).toInt()} km" else "${barM.toInt()} m",
        Offset(x0, yLine + 9f),
        TextStyle(fontSize = 11.sp, color = label),
    )
}

/**
 * OSM 的 ODbL 授权要求署名，这行不能删。
 * 也挪到顶部右侧，跟比例尺同一行，两边各占一角，互不打架。
 */
private fun DrawScope.drawAttribution(text: String, label: Color, tm: TextMeasurer) {
    val style = TextStyle(
        fontSize = 9.sp,
        color = label.copy(alpha = 0.7f),
        textAlign = TextAlign.End,
    )
    val laid = tm.measure(text, style)
    drawText(
        laid,
        topLeft = Offset(size.width - laid.size.width - 12f, 8f),
    )
}

private fun niceBar(m: Float): Float = when {
    m >= 5000 -> 5000f
    m >= 2000 -> 2000f
    m >= 1000 -> 1000f
    m >= 500 -> 500f
    m >= 200 -> 200f
    m >= 100 -> 100f
    m >= 50 -> 50f
    else -> 20f
}

private fun fmtM(m: Float): String =
    if (m >= 1000) "%.1f km".format(m / 1000f) else "${m.toInt()} m"

private fun compass(deg: Double): String {
    val names = listOf("东", "东北", "北", "西北", "西", "西南", "南", "东南")
    val d = ((deg % 360) + 360) % 360
    return names[(((d + 22.5) / 45).toInt()) % 8]
}
