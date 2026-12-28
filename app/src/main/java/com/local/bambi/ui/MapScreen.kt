package com.local.bambi.ui

import android.Manifest
import android.content.Intent
import android.provider.DocumentsContract
import android.widget.Toast
import android.content.pm.PackageManager
import android.net.Uri
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.local.bambi.R
import com.local.bambi.data.TaskStore
import com.local.bambi.forum.AcceptedForumTask
import com.local.bambi.forum.ForumRepository
import com.local.bambi.forum.ForumTaskVerifier
import com.local.bambi.net.ApiClient
import com.local.bambi.net.ApiPrefs
import com.local.bambi.map.LocationSource
import com.local.bambi.map.EnvironmentData
import com.local.bambi.map.BuildingPlace
import com.local.bambi.map.GeoPoint
import com.local.bambi.map.MapEnvironmentStore
import com.local.bambi.map.MapStatus
import com.local.bambi.map.MapStore
import com.local.bambi.map.OfflinePackStore
import com.local.bambi.map.Pt
import com.local.bambi.map.PoiCategory
import com.local.bambi.map.PoiPlace
import com.local.bambi.map.PoiDisplayMode
import com.local.bambi.map.MapPresentation
import com.local.bambi.map.MapTaskPlacement
import com.local.bambi.map.SavedTaskTarget
import com.local.bambi.map.TaskTargetStore
import com.local.bambi.map.GeoArea
import com.local.bambi.map.LocationSample
import com.local.bambi.map.PoiMatcher
import com.local.bambi.map.PlaceRefRegistry
import com.local.bambi.map.LanduseArea
import com.local.bambi.map.PlaceLabel
import java.io.File
import com.local.bambi.map.SpatialMath
import com.local.bambi.map.RealMap
import kotlin.math.atan2
import kotlin.math.hypot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 走到多少米以内算"到了" */
private const val ARRIVE_M = 60f
/** 离开范围后的宽限时间：短暂定位漂移不算离开，超过才暂停计时 */
private const val RANGE_GRACE_MS = 60_000L

/**
 * 任务针的颜色。
 * 刻意不用主色（粉），否则在地图上跟"我的位置"那个粉点根本分不清 —— 之前就是这样。
 */
private val TASK_PIN = Color(0xFF5B4BD6)

/** "我的位置"那圈的深色描边，用来在浅色路面上拉出对比 */
private val ME_RING = Color(0xFF3A2A33)

/** 底部横条往上拖多少像素算"唤出导航栏" */

/** 没有可用 POI 时的兜底落点：按帖子 id 稳定派生，离锚点 90–470 米。 */
private fun mapTaskOffset(postId: String): Pair<Float, Float> {
    val h = postId.hashCode()
    val x = 90f + ((h and 0x3FF) % 380).toFloat()
    val y = 90f + (((h ushr 10) and 0x3FF) % 380).toFloat()
    return (if ((h and 0x400) != 0) x else -x) to (if ((h and 0x800) != 0) y else -y)
}

/** 用户离开保存的任务落点超过 100km，视为换了区域，下一次有定位时重新匹配候选。 */
private const val TASK_TARGET_REMATCH_M = 100_000.0

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MapScreen(
    store: TaskStore,
    onRevealNav: () -> Unit,
    /** 地图边缘左右滑切主级 Tab：+1 下一个、-1 上一个。地图中间仍然只拖拽地图。 */
    onSwitchTab: (Int) -> Unit = {},
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val mode = store.mode
    val density = LocalDensity.current
    val fix by LocationSource.fix.collectAsState()
    val anchor by LocationSource.anchor.collectAsState()
    val map by MapStore.map.collectAsState()
    val mapStatus by MapStore.status.collectAsState()
    val mapError by MapStore.error.collectAsState()
    val mapConsent by MapStore.pendingConsent.collectAsState()
    mapConsent?.let { pending -> MapConsentDialog(pending) }
    val env by MapEnvironmentStore.data.collectAsState()
    val envLoading by MapEnvironmentStore.loading.collectAsState()
    val envError by MapEnvironmentStore.error.collectAsState()
    val offlinePack by OfflinePackStore.data.collectAsState()
    val offlineBaseMap by OfflinePackStore.baseMap.collectAsState()
    val offlineBaseFile by OfflinePackStore.baseFile.collectAsState()
    val offlinePlaceLabels by OfflinePackStore.offlinePlaceLabels.collectAsState()
    LaunchedEffect(offlineBaseMap) { MapStore.registerOfflineBase(offlineBaseMap) }
    LaunchedEffect(offlineBaseFile) { MapStore.registerOfflineBaseFile(offlineBaseFile) }
    val offlineStatus by OfflinePackStore.status.collectAsState()
    val offlineProgress by OfflinePackStore.progress.collectAsState()
    val offlineCanCancel by OfflinePackStore.canCancel.collectAsState()
    val offlineFailed by OfflinePackStore.failed.collectAsState()
    val offlineImportError by OfflinePackStore.importError.collectAsState()
    val offlineStatusText = when (offlineStatus) {
        "loading" -> stringResource(R.string.map_offline_fetching)
        "indexing" -> stringResource(R.string.map_offline_indexing)
        "failed" -> stringResource(R.string.map_offline_failed)
        "cancelled" -> stringResource(R.string.map_offline_cancelled)
        "importing" -> stringResource(R.string.map_offline_importing)
        "import_failed" -> stringResource(R.string.map_offline_import_failed)
        "imported_ok" -> offlinePack?.let { stringResource(R.string.map_imported_ok, it.totalCount, it.count) }
        else -> offlineStatus
    }

    var acceptedTasks by remember { mutableStateOf<List<AcceptedForumTask>>(emptyList()) }
    var taskDetailOpen by remember { mutableStateOf(false) }
    fun refreshAcceptedTasks() {
        scope.launch {
            acceptedTasks = withContext(Dispatchers.IO) { ForumRepository.acceptedTasks(ctx) }
        }
    }
    LaunchedEffect(Unit) { refreshAcceptedTasks() }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val obs = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) refreshAcceptedTasks()
        }
        lifecycleOwner.lifecycle.addObserver(obs)
        onDispose { lifecycleOwner.lifecycle.removeObserver(obs) }
    }
    val activeTask = acceptedTasks.firstOrNull()
    fun completeActiveTask() {
        val task = activeTask ?: return
        scope.launch {
            withContext(Dispatchers.IO) { ForumRepository.completeBounty(ctx, task.postId) }
            taskDetailOpen = false
            refreshAcceptedTasks()
            Toast.makeText(ctx, R.string.map_task_completed_toast, Toast.LENGTH_SHORT).show()
        }
    }
    // ---- 论坛任务凭证：地图任务卡里拍照交任务（凭证只收照片） ----
    var pendingPhotoCapture by remember { mutableStateOf(false) }
    var cameraTaskId by remember { mutableStateOf<String?>(null) }
    // 拍照时就把任务要求快照下来：判定必须用拍照那一刻的任务文字，不能读判定时可能已经变了的 activeTask。
    var cameraInstruction by remember { mutableStateOf("") }
    var cameraCacheFile by remember { mutableStateOf<File?>(null) }
    // 拍完照后交给 AI 判定期间为 true：按钮显示“AI 判定中…”，不重复触发。
    var proofChecking by remember { mutableStateOf(false) }
    // 普通数组当持有者：不能用 State 存每帧新建的 lambda，否则会触发无限重组
    val launchCaptureHolder = remember { arrayOfNulls<(() -> Unit)>(1) }
    fun finishProof(ok: Boolean) {
        val f = cameraCacheFile
        val taskId = cameraTaskId
        cameraCacheFile = null
        if (!ok || f == null || !f.exists() || taskId == null) {
            Toast.makeText(ctx, R.string.map_task_capture_cancelled, Toast.LENGTH_SHORT).show()
            return
        }
        // 判定用拍照那一刻锁定的任务要求。
        val instruction = cameraInstruction.trim()
        if (instruction.isEmpty()) {
            runCatching { f.delete() }
            Toast.makeText(ctx, R.string.map_task_proof_failed, Toast.LENGTH_SHORT).show()
            return
        }
        if (!ApiPrefs.ready(ctx)) {
            runCatching { f.delete() }
            Toast.makeText(ctx, R.string.map_task_need_ai, Toast.LENGTH_LONG).show()
            return
        }
        proofChecking = true
        // 判定用独立作用域：拍完照等 AI 时切去别的 Tab/页面，判定仍会跑完并落库，
        // 不会因为地图页的 rememberCoroutineScope 被取消而丢掉结果、留下临时文件。
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.Main.immediate).launch {
            // 先让 AI 看图核对：压成 1024 长边 JPEG（方向已校正），带上任务文字交给对话接口。
            // 通过才把照片落库并标记完成；不通过/拿不准/接口失败都保持“进行中”，可重拍再交。
            val verdict = withContext(Dispatchers.IO) {
                runCatching {
                    val jpeg = ApiClient.loadJpeg(ctx, Uri.fromFile(f))
                    ForumTaskVerifier.verify(ctx, instruction, jpeg).getOrThrow()
                }
            }
            val v = verdict.getOrNull()
            if (v == null) {
                runCatching { f.delete() }
                proofChecking = false
                val err = verdict.exceptionOrNull()?.message?.takeIf { it.isNotBlank() } ?: ctx.getString(R.string.map_task_verify_unknown)
                Toast.makeText(ctx, ctx.getString(R.string.map_task_verify_failed, err), Toast.LENGTH_LONG).show()
                return@launch
            }
            if (!v.ok) {
                runCatching { f.delete() }
                proofChecking = false
                val why = v.reason.ifBlank { ctx.getString(R.string.map_task_verify_unknown) }
                val msg = if (v.uncertain) R.string.map_task_verify_uncertain else R.string.map_task_verify_reject
                Toast.makeText(ctx, ctx.getString(msg, why), Toast.LENGTH_LONG).show()
                return@launch
            }
            val saved = withContext(Dispatchers.IO) {
                runCatching {
                    val dir = File(ctx.filesDir, "forum_proofs").apply { mkdirs() }
                    val dst = File(dir, f.name)
                    f.copyTo(dst, overwrite = true)
                    dst.absolutePath
                }.getOrNull()
            }
            val marked = saved != null && withContext(Dispatchers.IO) {
                ForumRepository.submitTaskProof(ctx, taskId, "photo", saved, System.currentTimeMillis())
            }
            runCatching { f.delete() }
            proofChecking = false
            if (marked) {
                val msg = if (v.reason.isBlank()) ctx.getString(R.string.map_task_verify_pass)
                else ctx.getString(R.string.map_task_verify_pass_reason, v.reason)
                Toast.makeText(ctx, msg, Toast.LENGTH_LONG).show()
                taskDetailOpen = false
                refreshAcceptedTasks()
            } else {
                Toast.makeText(ctx, R.string.map_task_proof_failed, Toast.LENGTH_SHORT).show()
            }
        }
    }
    val photoLauncher = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        finishProof(ok)
    }
    val cameraPermLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val want = pendingPhotoCapture
        pendingPhotoCapture = false
        if (granted && want) launchCaptureHolder[0]?.invoke()
        else if (!granted) Toast.makeText(ctx, R.string.map_task_no_camera_perm, Toast.LENGTH_SHORT).show()
    }
    fun launchCapture() {
        val task = activeTask ?: return
        val file = File(ctx.cacheDir, "task-proof-${task.postId}-${System.currentTimeMillis()}.jpg")
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", file)
        cameraTaskId = task.postId
        cameraInstruction = task.bountyTitle ?: task.task?.instruction ?: task.title
        cameraCacheFile = file
        photoLauncher.launch(uri)
    }
    launchCaptureHolder[0] = { launchCapture() }
    fun requestCapture() {
        if (proofChecking) return
        if (ContextCompat.checkSelfPermission(ctx, android.Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            launchCapture()
        } else {
            pendingPhotoCapture = true
            cameraPermLauncher.launch(android.Manifest.permission.CAMERA)
        }
    }
    val taskNeedsTravel = activeTask?.task?.let { it.placeMode == "outdoor" || !it.indoor } ?: false
    val taskOffset = remember(activeTask?.postId) {
        activeTask?.postId?.let { mapTaskOffset(it) } ?: (0f to 0f)
    }

    var zoom by remember { mutableFloatStateOf(0.5f) }   // 每米多少像素
    var follow by remember { mutableStateOf(true) }      // 相机是否跟着我
    // 一旦手指拖过，相机就固定在这个点（米），不再跟着我
    var freeX by remember { mutableFloatStateOf(0f) }
    var freeY by remember { mutableFloatStateOf(0f) }
    var anchorLat by remember { mutableStateOf<Double?>(null) }
    var anchorLon by remember { mutableStateOf<Double?>(null) }

    var permTick by remember { mutableIntStateOf(0) }
    var showPoiNames by remember { mutableStateOf(false) }
    var tappedPoi by remember { mutableStateOf<PoiPlace?>(null) }
    var showDemoRange by remember { mutableStateOf(false) }
    var sheet by remember { mutableStateOf<String?>(null) }
    var pendingRedownload by remember { mutableStateOf(false) }
    var taskDockHeight by remember { mutableStateOf(190.dp) }
    val demoRegistry = remember { PlaceRefRegistry() }
    val hasPerm = remember(permTick) { LocationSource.anyPermission(ctx) }

    val locLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        permTick++
        if (result.values.any { it }) LocationSource.start()
    }

    val owner = LocalLifecycleOwner.current
    // 是否在前台：后台/锁屏期间不拿旧定位每秒续计时（也不每秒写 SQLite）。
    var resumed by remember { mutableStateOf(owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) }
    // 只承认时间戳晚于“回前台时刻”的定位。回来时先等一条新定位，确认仍在范围内才补算离开的这段时间；
    // 新定位显示已离开则不补算（在旧逻辑里会先拿停定位前的旧 fix 把 lastSeen 刷成现在，整段都算进去）。
    var freshFixAt by remember { mutableLongStateOf(System.currentTimeMillis()) }
    DisposableEffect(owner) {
        val obs = LifecycleEventObserver { _, e ->
            when (e) {
                Lifecycle.Event.ON_RESUME -> {
                    permTick++
                    resumed = true
                    freshFixAt = System.currentTimeMillis()
                    if (LocationSource.anyPermission(ctx)) LocationSource.start()
                }
                Lifecycle.Event.ON_PAUSE, Lifecycle.Event.ON_STOP -> {
                    // 省电：切后台/锁屏/去相机时停掉 GPS 请求，回前台再恢复。
                    // 计时状态在 SQLite 里（since/lastSeen），回前台后按新定位决定是否补算。
                    resumed = false
                    LocationSource.stop()
                }
                else -> Unit
            }
        }
        owner.lifecycle.addObserver(obs)
        onDispose {
            owner.lifecycle.removeObserver(obs)
            // 离开地图页（切 Tab / Activity 销毁）就停定位；任务计时状态已持久化。
            // 不按 ON_PAUSE 停：相机/录屏/切后台期间仍要让在范围内的计时继续走。
            LocationSource.stop()
        }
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
            if (hasPerm) MapStore.ensureFor(ctx, f.lat, f.lon, 3_000)
    }
    LaunchedEffect(fixKey, hasPerm, mapStatus) {
        val f = fix ?: return@LaunchedEffect
        if (hasPerm && mapStatus == MapStatus.READY) MapEnvironmentStore.ensureFor(ctx, f.lat, f.lon)
    }
    LaunchedEffect(fixKey, hasPerm, pendingRedownload) {
        if (pendingRedownload && hasPerm) {
            fix?.let { f ->
                pendingRedownload = false
                OfflinePackStore.load(ctx, f.lat, f.lon)
            }
        }
    }
    LaunchedEffect(fixKey, hasPerm) {
        val f = fix ?: return@LaunchedEffect
        if (hasPerm) OfflinePackStore.load(ctx, f.lat, f.lon)
    }
    // 离线面板里显示已缓存的省份包数量与占用（JSON + SQLite 索引）；切换省份不会删旧包。
    var offlineCacheInfo by remember { mutableStateOf(0 to 0L) }
    LaunchedEffect(sheet, offlineStatus, offlineBaseFile) {
        if (sheet == "offline") {
            offlineCacheInfo = withContext(Dispatchers.IO) { OfflinePackStore.cachedPackSummary(ctx) }
        }
    }
    // 任务移动轨迹：只在任务进行中、地图页处于前台（resumed）且已定位时，每移动 ≥20m 且距上次 ≥5s
    // 记一个点；写入本地 SQLite task_track，随任务完成保留、随删帖/清空论坛删除。不启用后台定位。
    var lastTrackAt by remember(activeTask?.postId) { mutableLongStateOf(0L) }
    var lastTrackPoint by remember(activeTask?.postId) { mutableStateOf<GeoPoint?>(null) }
    LaunchedEffect(fixKey, activeTask?.postId, taskNeedsTravel, resumed) {
        val task = activeTask
        val f = fix
        if (task == null || !taskNeedsTravel || !resumed || f == null) return@LaunchedEffect
        val now = System.currentTimeMillis()
        if (now - lastTrackAt < 5_000L) return@LaunchedEffect
        val p = GeoPoint(f.lat, f.lon)
        val last = lastTrackPoint
        if (last != null && SpatialMath.distanceM(last, p) < 20.0) return@LaunchedEffect
        lastTrackAt = now
        lastTrackPoint = p
        withContext(Dispatchers.IO) {
            runCatching { ForumRepository.appendTaskTrack(ctx, task.postId, p.lat, p.lon, now) }
        }
    }

    // 精度圈平滑过渡。
    // GPS 回调每秒一次，精度值在几米到几十米之间乱跳；直接用原始值画，
    // 那个圈就会一胀一缩地闪，看着像在反复重画。这里让它慢慢趋近目标值。
    val accSmooth by animateFloatAsState(
        targetValue = fix?.accuracyM ?: 0f,
        animationSpec = tween(1200),
        label = "accuracy",
    )
    val offlineImportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val uri = result.data?.data
        if (uri != null) OfflinePackStore.importPack(ctx, uri, fix?.lat, fix?.lon)
    }

    val m = map
    val allPois = remember(env, offlinePack) {
        env?.pois.orEmpty() + offlinePack?.places.orEmpty()
    }
    val demoMatchedRefs: Set<String> = remember(showDemoRange, fixKey, allPois) {
        val f = fix
        if (!showDemoRange || f == null || allPois.isEmpty()) emptySet()
        else {
            val area = GeoArea.Circle(GeoPoint(f.lat, f.lon), 500.0)
            val matched = PoiMatcher.match(
                places = allPois,
                registry = demoRegistry,
                requestedCategories = setOf(
                    PoiCategory.SUPERMARKET, PoiCategory.CONVENIENCE,
                    PoiCategory.CAFE, PoiCategory.RESTAURANT, PoiCategory.FAST_FOOD,
                ),
                area = area,
                location = LocationSample(GeoPoint(f.lat, f.lon), f.accuracyM.toDouble()),
                displayMode = if (showPoiNames) PoiDisplayMode.SHOW_NAMES else PoiDisplayMode.ICON_ONLY,
            )
            matched.candidates.mapNotNull { demoRegistry.resolve(it.placeRef)?.osmRef }.toSet()
        }
    }
    // 论坛户外任务优先落到真实 POI：任务文字里的地点词映射成类别，从环境层 + 离线包里挑候选。
    // 首次匹配成功后按任务持久化（POI 标识 + 坐标 + 类别）；之后移动、切后台、进程重启都优先
    // 恢复同一落点，不随 GPS 抖动重选。位置距离检查是独立 Effect（见下），只在跨过 100km 阈值时
    // 触发一次重新匹配；没有可用 POI 时才回退旧的模拟落点。
    val taskPoiCategories: Set<PoiCategory> = remember(activeTask?.postId, activeTask?.task?.poiCategories) {
        activeTask?.task?.poiCategories.orEmpty().mapNotNull { PoiCategory.fromId(it) }.toSet()
    }
    var taskPoiPoint by remember(activeTask?.postId) { mutableStateOf<GeoPoint?>(null) }
    var rematchNonce by remember(activeTask?.postId) { mutableIntStateOf(0) }
    var handledRematchNonce by remember(activeTask?.postId) { mutableIntStateOf(0) }
    var rematchFar by remember(activeTask?.postId) { mutableStateOf(false) }
    LaunchedEffect(activeTask?.postId, taskNeedsTravel, allPois, fix?.lat != null, anchor?.lat != null, rematchNonce) {
        val task = activeTask
        if (task == null || !taskNeedsTravel) { taskPoiPoint = null; return@LaunchedEffect }
        val origin = fix?.let { GeoPoint(it.lat, it.lon) } ?: anchor?.let { GeoPoint(it.lat, it.lon) }
        val saved = TaskTargetStore.load(ctx, task.postId)
        val forceRematch = rematchNonce != handledRematchNonce
        if (!forceRematch && saved != null && saved.categories.toSet() == taskPoiCategories.map { it.id }.toSet()) {
            // 优先按保存的 POI 标识找回同一地点（数据刷新后仍指向它）；找不到就用保存的坐标。
            val fresh = allPois.firstOrNull { it.ref.osmRef == saved.placeRef }
            val point = fresh?.let { p -> origin?.let { MapTaskPlacement.anchorPoint(p, it) } ?: p.geometry.matchPoints.firstOrNull() }
                ?: GeoPoint(saved.lat, saved.lon)
            taskPoiPoint = point
            return@LaunchedEffect
        }
        if (origin == null || allPois.isEmpty()) {
            taskPoiPoint = saved?.let { GeoPoint(it.lat, it.lon) }
            if (forceRematch) handledRematchNonce = rematchNonce
            return@LaunchedEffect
        }
        val pick = MapTaskPlacement.pick(allPois, taskPoiCategories, origin)
        val point = pick?.let { p -> MapTaskPlacement.anchorPoint(p, origin) ?: p.geometry.matchPoints.firstOrNull() }
        if (pick != null && point != null) {
            TaskTargetStore.save(
                ctx, task.postId,
                SavedTaskTarget(pick.ref.osmRef, point.lat, point.lon, pick.displayName, taskPoiCategories.map { it.id }),
            )
            taskPoiPoint = point
        } else {
            // 附近暂时没有可用 POI：保留已有保存落点，没有就回退模拟落点。
            taskPoiPoint = saved?.let { GeoPoint(it.lat, it.lon) }
        }
        handledRematchNonce = rematchNonce
    }
    // 位置变化检查（按约 100m 粒度的 fixKey）：只判断离已保存落点是否超过 100km，跨过阈值时触发一次
    // 重新匹配；Effect 键里包含 fixKey，所以持续移动时也会执行，但不会每次 GPS 更新都重选 POI。
    LaunchedEffect(fixKey, activeTask?.postId, taskNeedsTravel, taskPoiPoint) {
        val f = fix
        val target = taskPoiPoint
        if (activeTask == null || !taskNeedsTravel || f == null || target == null) {
            rematchFar = false
            return@LaunchedEffect
        }
        val far = SpatialMath.distanceM(GeoPoint(f.lat, f.lon), target) > TASK_TARGET_REMATCH_M
        if (far && !rematchFar) {
            rematchFar = true
            rematchNonce++
        } else if (!far) {
            rematchFar = false
        }
    }
    val me: Pt? = if (m != null && fix != null) m.project(fix!!.lat, fix!!.lon) else null
    val anchorWorld: Pt? = if (m != null && anchor != null) {
        m.project(anchor!!.lat, anchor!!.lon)
    } else null
    val taskWorld: Pt? = if (activeTask != null && taskNeedsTravel) {
        taskPoiPoint?.let { p -> m?.let { map -> map.project(p.lat, p.lon) } }
            ?: anchorWorld?.let { Pt(it.x + taskOffset.first, it.y + taskOffset.second) }
    } else null
    val distTask = if (me != null && taskWorld != null) {
        hypot(taskWorld.x - me.x, taskWorld.y - me.y)
    } else null
    val taskRadiusM = (activeTask?.task?.radiusM?.takeIf { it > 0 } ?: ARRIVE_M.toInt()).toFloat()
    // 定位误差容忍：至少 15 米，最多放宽到 80 米；有效范围 = 任务半径 + 误差
    val gpsToleranceM = (fix?.accuracyM ?: 0f).coerceIn(15f, 80f)
    val effectiveRadiusM = taskRadiusM + gpsToleranceM
    val arrived = taskNeedsTravel && distTask != null && distTask <= effectiveRadiusM
    // 到达范围自动计时（持久化）：进入范围就记下时刻，切后台/拍照/杀进程回来继续算；
    // 回到 App 时如果定位仍在范围内，离开的这段时间也算；定位未回来时不当成离开。
    val activeTaskMinutes = activeTask?.task?.minutes
    val fixFresh = fix?.let { it.timeMs >= freshFixAt - 1_000L } ?: false
    val presenceKnown = activeTask != null && resumed &&
        (!taskNeedsTravel || (distTask != null && fixFresh))
    val inRangeNow = activeTask != null && resumed &&
        (!taskNeedsTravel || (distTask != null && fixFresh && distTask <= effectiveRadiusM))
    var rangeElapsedMs by remember(activeTask?.postId) { mutableStateOf(0L) }
    val rangeTargetMs = ((activeTaskMinutes ?: 0) * 60_000L).toLong()
    val timeReady = activeTaskMinutes == null || rangeElapsedMs >= rangeTargetMs
    LaunchedEffect(activeTask?.postId, presenceKnown, inRangeNow) {
        val taskId = activeTask?.postId
        if (taskId == null || activeTaskMinutes == null) {
            rangeElapsedMs = 0L
            return@LaunchedEffect
        }
        if (!presenceKnown) {
            val st = withContext(Dispatchers.IO) { ForumRepository.taskTimer(ctx, taskId) }
            val now = System.currentTimeMillis()
            rangeElapsedMs = st.accumMs + if (st.since > 0L) (now - st.since).coerceAtLeast(0L) else 0L
            return@LaunchedEffect
        }
        if (inRangeNow) {
            while (true) {
                val st = withContext(Dispatchers.IO) {
                    ForumRepository.syncTaskPresence(ctx, taskId, true, System.currentTimeMillis())
                }
                rangeElapsedMs = st.accumMs + if (st.since > 0L) {
                    (System.currentTimeMillis() - st.since).coerceAtLeast(0L)
                } else 0L
                delay(1000L)
            }
        } else {
            // 不在范围：先看有没有正在进行的计时
            val st0 = withContext(Dispatchers.IO) { ForumRepository.taskTimer(ctx, taskId) }
            rangeElapsedMs = st0.accumMs + if (st0.since > 0L) {
                (st0.lastSeen.coerceAtLeast(st0.since) - st0.since).coerceAtLeast(0L)
            } else 0L
            if (st0.since <= 0L) return@LaunchedEffect
            // 宽限期：短暂漂移/离开不算离开；这期间回到范围会取消本 effect 重新开始计时
            delay(RANGE_GRACE_MS)
            val st = withContext(Dispatchers.IO) {
                ForumRepository.syncTaskPresence(ctx, taskId, false, System.currentTimeMillis())
            }
            rangeElapsedMs = st.accumMs
        }
    }

    // 活动任务切换（新接取/完成/隐藏）或离开地图页时，把上一个任务的“在范围内”区间收口。
    // 不收口的话，旧任务重新成为活动任务时 since 还是旧的进入时刻，会把中间的时间一次补算进去。
DisposableEffect(activeTask?.postId) {
        val tid = activeTask?.postId
        onDispose {
            if (tid != null) {
                runCatching {
                    // 不让页面退出的主线程同步等待 IO：用独立协程收口旧任务的时间区间（只按旧 postId 收，不与新任务冲突）。
                    kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.IO).launch {
                        ForumRepository.syncTaskPresence(ctx, tid, false, System.currentTimeMillis())
                    }
                }
            }
        }
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val c = MaterialTheme.colorScheme
        val dark = isSystemInDarkTheme()
        val land = if (dark) Color(0xFF1E1526) else Color(0xFFF6F1EE)
        val greenCol = if (dark) Color(0xFF243B31) else Color(0xFFDCECD6)
        val waterCol = if (dark) Color(0xFF1D3244) else Color(0xFFD4E7F4)
        val minorRoad = if (dark) Color(0xFF3A2E38) else Color(0xFFEBE2DD)
        val majorRoad = if (dark) Color(0xFF4A3A46) else Color(0xFFFFFFFF)
        val markerBg = if (dark) Color(0xFF2B1E38) else Color.White
        val accent = c.primary
        val onAcc = c.onPrimary
        val labelCol = c.onSurfaceVariant
        val taskPinLabel = stringResource(if (arrived) R.string.map_task_pin_arrived else R.string.map_task_pin)
        val openSheet = tappedPoi != null || sheet != null
        val tm = rememberTextMeasurer()
        val poiIcons = rememberPoiIconPainters()
        val camCenterX = if (follow) (me?.x ?: anchorWorld?.x ?: 0f) else freeX
        val camCenterY = if (follow) (me?.y ?: anchorWorld?.y ?: 0f) else freeY
        // When online base map is replaced for a new viewport, freeX/freeY are relative to the
        // old map center. Re-project the saved geographic anchor so the view does not jump.
        LaunchedEffect(m) {
            val mm = m ?: return@LaunchedEffect
            if (!follow) {
                val lat = anchorLat
                val lon = anchorLon
                if (lat != null && lon != null) {
                    val w = mm.project(lat, lon)
                    freeX = w.x; freeY = w.y
                }
            }
        }
        LaunchedEffect(m, camCenterX, camCenterY, zoom) {
            val mm = m ?: return@LaunchedEffect
            val maxPx = with(density) { maxOf(maxWidth.toPx(), maxHeight.toPx()) }
            val radiusM = (maxPx / (2f * zoom) * 1.3f).coerceIn(1200f, 25000f).toDouble()
            val lat = mm.centerLat + camCenterY / RealMap.M_PER_DEG_LAT
            val lon = mm.centerLon + camCenterX / (RealMap.M_PER_DEG_LAT * Math.cos(Math.toRadians(mm.centerLat)))
            if (!follow) { anchorLat = lat; anchorLon = lon }
            OfflinePackStore.queryAround(ctx, lat, lon, radiusM)
            // Also load the online OSM street/building base map for the new viewport.
            // ensureFor is a no-op while another map fetch is running and reuses local cache when covered.
            MapStore.ensureFor(ctx, lat, lon, 3_000)
            // Place/town/village labels are part of the online environment layers, not the POI pack.
            // Refresh them for the viewport too, with a wider radius than the GPS-local 2km default.
            MapEnvironmentStore.ensureFor(ctx, lat, lon, 3_000)
        }

        val hPx = with(LocalDensity.current) { maxHeight.toPx() }

        // 视野跟着模式走：模式视野半径大约占屏幕高度的 42%
        LaunchedEffect(mode, hPx) {
            if (hPx > 0f) {
                zoom = (0.42f * hPx / mode.viewRadiusM).coerceIn(0.05f, 40f)
                follow = true
            }
        }

        // Full-screen map under the overlays; no reserved empty strip at the top/bottom.
        val canvasTop = 0.dp
        val canvasBottom = 0.dp

        Canvas(
            Modifier
                .fillMaxSize()
                .padding(top = canvasTop, bottom = canvasBottom)
                // 双指缩放 + 单指拖动。拖动之后相机就脱开我的位置，
                // 否则地图会一直把我拽回屏幕中心，根本拖不动。
                .pointerInput(fix, anchor) {
                    detectTransformGestures { _, pan, zoomChange, _ ->
                        if (follow) {
                            freeX = me?.x ?: anchorWorld?.x ?: 0f
                            freeY = me?.y ?: anchorWorld?.y ?: 0f
                            // Pinch/pan while following starts from the current (home) position,
                            // never from a stale remote-area anchor.
                            val homeLat = fix?.lat ?: anchor?.lat
                            val homeLon = fix?.lon ?: anchor?.lon
                            if (homeLat != null && homeLon != null) { anchorLat = homeLat; anchorLon = homeLon }
                            follow = false
                        }
                        zoom = (zoom * zoomChange).coerceIn(0.05f, 40f)
                        // pan 是屏幕像素，除以 zoom 换成米；
                        // 屏幕 y 向下、世界 y 向上，所以符号要反
                        freeX -= pan.x / zoom
                        freeY += pan.y / zoom
                    }
                }
                .pointerInput(m, allPois, zoom, follow, freeX, freeY, me) {
                    detectTapGestures { offset ->
                        val mm = m ?: return@detectTapGestures
                        if (allPois.isEmpty()) return@detectTapGestures
                        val camX = if (follow) (me?.x ?: 0f) else freeX
                        val camY = if (follow) (me?.y ?: 0f) else freeY
                        var best: PoiPlace? = null; var bestD = 24.dp.toPx()
                        for (p in allPois) {
                            val anchor = p.geometry.displayAnchor ?: continue
                            val w = mm.project(anchor.lat, anchor.lon)
                            val sx = size.width / 2f + (w.x - camX) * zoom
                            val sy = size.height / 2f - (w.y - camY) * zoom
                            val d = hypot((offset.x - sx).toDouble(), (offset.y - sy).toDouble()).toFloat()
                            if (d < bestD) { bestD = d; best = p }
                        }
                        tappedPoi = best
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
            env?.let { e ->
                drawLanduseAreas(m, e.landuse, c.surfaceVariant.copy(alpha = 0.40f), c.outlineVariant.copy(alpha = 0.30f), ::o, tm, labelCol, zoom)
                drawBuildings(m, e.buildings, c.outlineVariant.copy(alpha = 0.55f), c.surfaceVariant.copy(alpha = 0.45f), ::o, tm, labelCol, zoom)
            }
            drawRoads(m, minorRoad, majorRoad, ::o, zoom, tm, labelCol)
            drawPlaceLabels(m, env?.placeLabels.orEmpty() + offlinePlaceLabels, ::o, tm, labelCol, zoom)
            if (allPois.isNotEmpty()) drawPois(m, allPois, ::o, zoom, tm, if (showPoiNames) PoiDisplayMode.SHOW_NAMES else PoiDisplayMode.ICON_ONLY, labelCol, accent, poiIcons, markerBg, if (showDemoRange) demoMatchedRefs else emptySet())
            if (showDemoRange && me != null) {
                val r = 500f * zoom
                drawCircle(TASK_PIN.copy(alpha = 0.08f), r, o(me))
                drawCircle(TASK_PIN.copy(alpha = 0.55f), r, o(me), style = Stroke(2f))
            }

            // 任务落点：**只有需要出门的模式才画**。
            // 室内任务的"地点"是浴室、床边这种房间内的位置，那不是地图坐标，
            // 画个针在地图上等于告诉用户"去别的地方"，是错的。
        if (taskNeedsTravel) {
            taskWorld?.let { tw ->
                if (activeTask?.task?.placeType == "area") {
                    val r = taskRadiusM * zoom
                    drawCircle(TASK_PIN.copy(alpha = 0.08f), r, o(tw))
                    drawCircle(TASK_PIN.copy(alpha = 0.45f), r, o(tw), style = Stroke(2f))
                }
                drawTaskPin(o(tw), TASK_PIN, arrived, tm, taskPinLabel)
            }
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
        }

        // Top information line: scale + attribution live in the real top bar, not inside the padded Canvas.
        Row(
            Modifier.align(Alignment.TopStart).fillMaxWidth().padding(start = 12.dp, top = 8.dp, end = 12.dp).zIndex(1f),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val barM = niceBar(110f / zoom)
            val barDp = with(LocalDensity.current) { (barM * zoom / this.density).coerceIn(24f, 110f) }.dp
            Column {
                Box(Modifier.width(barDp).height(2.dp).clip(RoundedCornerShape(999.dp)).background(labelCol.copy(alpha = 0.7f)))
                Text(if (barM >= 1000) "${(barM / 1000).toInt()} km" else "${barM.toInt()} m", style = MaterialTheme.typography.labelSmall, color = labelCol.copy(alpha = 0.85f))
            }
            Spacer(Modifier.weight(1f))
            Text("© OSM · ODbL", style = MaterialTheme.typography.labelSmall, color = labelCol.copy(alpha = 0.72f), maxLines = 1)
        }

        // 单一紧凑图层入口；离线包与最近公开点收进图层弹层。
        Column(
            Modifier.align(Alignment.TopEnd).padding(end = 12.dp, top = 46.dp).zIndex(1f),
            horizontalAlignment = Alignment.End,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            RoundBtn(onClick = { sheet = if (sheet == "layers") null else "layers" }) {
                Icon(painterResource(R.drawable.ic_map_layers), contentDescription = stringResource(R.string.map_layers_cd), tint = if (sheet == "layers") accent else c.onSurface, modifier = Modifier.size(22.dp))
            }
        }
        // Thumb-zone primary controls: zoom + locate only.
        if (!openSheet) {
            Column(
                Modifier.align(Alignment.BottomEnd).padding(end = 12.dp, bottom = taskDockHeight + 12.dp + if (envLoading || !envError.isNullOrBlank() || showDemoRange || mapStatus == MapStatus.FETCHING || mapStatus == MapStatus.ERROR) 56.dp else 0.dp).zIndex(2f),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                RoundBtn(onClick = { zoom = (zoom * 1.4f).coerceAtMost(40f) }) {
                    Text("＋", style = MaterialTheme.typography.titleMedium, color = c.onSurface)
                }
                RoundBtn(onClick = { zoom = (zoom / 1.4f).coerceAtLeast(0.05f) }) {
                    Text("－", style = MaterialTheme.typography.titleMedium, color = c.onSurface)
                }
                RoundBtn(onClick = {
                    follow = true
                    LocationSource.resetAnchor()
                    fix?.let { f ->
                        // Register the home viewport synchronously so an in-flight remote tile fetch
                        // cannot replace the map after the user pressed "locate me".
                        MapStore.ensureFor(ctx, f.lat, f.lon, 3_000)
                        MapEnvironmentStore.ensureFor(ctx, f.lat, f.lon, 3_000)
                        OfflinePackStore.queryAround(ctx, f.lat, f.lon, 1_200.0)
                        anchorLat = f.lat; anchorLon = f.lon
                    }
                }) {
                    Icon(painterResource(R.drawable.ic_locate), contentDescription = stringResource(R.string.map_cd_locate), tint = c.onSurface, modifier = Modifier.size(24.dp))
                }
            }
        }
        // 地图页左右边界的手势区：贴屏幕左右两边各一列，从顶到底。
        // 不显示任何按钮；在这一列里左右滑切主页面，上滑呼出底部导航栏。
        // 层级在地图画布之上、图层/缩放/定位按钮与任务卡之下：
        //   - 空白边缘都能滑；
        //   - 这些按钮和任务卡照常可点，不会被这层吃掉。
        if (!openSheet) {
            Box(
                Modifier.align(Alignment.TopStart).width(30.dp).fillMaxHeight()
                    .zIndex(0.5f)
                    .edgePageSwipe(
                        onPrev = { onSwitchTab(-1) },
                        onNext = { onSwitchTab(1) },
                        onSwipeUp = onRevealNav,
                    ),
            )
            Box(
                Modifier.align(Alignment.TopEnd).width(30.dp).fillMaxHeight()
                    .zIndex(0.5f)
                    .edgePageSwipe(
                        onPrev = { onSwitchTab(-1) },
                        onNext = { onSwitchTab(1) },
                        onSwipeUp = onRevealNav,
                    ),
            )
        }
        if (openSheet) {
            Box(Modifier.fillMaxSize().zIndex(4f).background(Color.Black.copy(alpha = 0.25f)).clickable {
                tappedPoi = null; sheet = null
            })
            Surface(
                Modifier.align(Alignment.BottomCenter).fillMaxWidth().heightIn(max = maxHeight * 0.68f).zIndex(5f),
                shape = RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp), color = c.surface, shadowElevation = 12.dp,
            ) {
                Column(Modifier.verticalScroll(rememberScrollState()).padding(start = 20.dp, end = 20.dp, top = 14.dp, bottom = 24.dp)) {
                    Box(Modifier.align(Alignment.CenterHorizontally).width(36.dp).height(4.dp).clip(RoundedCornerShape(999.dp)).background(c.outlineVariant))
                    Spacer(Modifier.height(14.dp))
                    when {
                        tappedPoi != null -> {
                            val poi = tappedPoi!!
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(MapPresentation.detailsLabel(poi), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                                Text(stringResource(R.string.map_close), color = accent, modifier = Modifier.clickable { tappedPoi = null }.padding(8.dp))
                            }
                            if (!poi.brand.isNullOrBlank() && poi.brand != poi.name) {
                                Text(stringResource(R.string.map_detail_brand, poi.brand ?: ""), modifier = Modifier.padding(top = 6.dp), color = c.onSurfaceVariant)
                            }
                            val catLabels = ArrayList<String>()
                            for (cat in poi.categories) catLabels.add(stringResource(poiCategoryLabelRes(cat)))
                            Text(stringResource(R.string.map_detail_category, catLabels.joinToString(" / ")), modifier = Modifier.padding(top = 10.dp), color = c.onSurfaceVariant)
                            val anchor = poi.geometry.displayAnchor
                            val dist = if (anchor != null && fix != null) SpatialMath.distanceM(GeoPoint(fix!!.lat, fix!!.lon), anchor) else null
                            val sourceId = poi.rawTags["source"]
                            val sourceName = when (sourceId) {
                                "foursquare-os-places" -> "Foursquare OS Places"
                                "overture" -> "Overture Places"
                                else -> "OpenStreetMap"
                            }
                            val snapshot = poi.rawTags["snapshot"]?.takeIf { it.isNotBlank() && sourceId != null }
                            Text(stringResource(R.string.map_detail_unknown_hours), modifier = Modifier.padding(top = 10.dp), fontWeight = FontWeight.Medium)
                            Text(stringResource(R.string.map_detail_unknown_note), color = c.onSurfaceVariant)
                            Text(stringResource(R.string.map_detail_distance, dist?.let { fmtM(it.toFloat()) } ?: "—"), modifier = Modifier.padding(top = 10.dp))
                            Text(stringResource(R.string.map_detail_address, poi.address ?: stringResource(R.string.map_detail_not_provided)), modifier = Modifier.padding(top = 4.dp))
                            val compLabel = when (poi.completeness.name) {
                                "COMPLETE" -> stringResource(R.string.map_completeness_complete)
                                "PARTIAL" -> stringResource(R.string.map_completeness_partial)
                                "MINIMAL" -> stringResource(R.string.map_completeness_minimal)
                                else -> stringResource(R.string.map_completeness_unknown)
                            }
                            Text(stringResource(R.string.map_detail_completeness, compLabel), modifier = Modifier.padding(top = 10.dp))
                            Text(stringResource(R.string.map_detail_source_unverified, sourceName) + (snapshot?.let { stringResource(R.string.map_detail_snapshot_suffix, it) } ?: ""), modifier = Modifier.padding(top = 4.dp), color = c.onSurfaceVariant)
                        }
                        sheet == "layers" -> {
                            Text(stringResource(R.string.map_sheet_layers), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                        SheetToggle(stringResource(R.string.map_show_names), showPoiNames) { showPoiNames = !showPoiNames }
                        SheetToggle(stringResource(R.string.map_demo_range), showDemoRange) { showDemoRange = !showDemoRange }
                        offlineStatusText?.let { Text(it, modifier = Modifier.padding(top = 8.dp), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                            Text(stringResource(R.string.map_offline_entry), modifier = Modifier.padding(top = 14.dp).clickable { sheet = "offline" }.padding(vertical = 4.dp), color = accent, fontWeight = FontWeight.SemiBold)
                            if (offlinePack != null) {
                                val f = fix
                                val target = offlinePack?.places?.mapNotNull { p -> p.geometry.displayAnchor?.let { p to it } }
                                    ?.minByOrNull { (_, a) -> if (f != null) SpatialMath.distanceM(GeoPoint(f.lat, f.lon), a) else 0.0 }?.second
                                Text(stringResource(R.string.map_jump_nearest_offline), modifier = Modifier.padding(top = 6.dp).clickable {
                                    val mm = m
                                    if (target != null && mm != null) {
                                        val p = mm.project(target.lat, target.lon)
                                        follow = false; freeX = p.x; freeY = p.y; zoom = 0.6f
                                        sheet = null
                                    }
                                }.padding(vertical = 4.dp), color = accent)
                            }
                            Text(stringResource(R.string.map_legend_title), modifier = Modifier.padding(top = 16.dp), fontWeight = FontWeight.SemiBold)
                            SheetLegendRow(PoiCategory.SUPERMARKET, stringResource(R.string.map_legend_supermarket), poiIcons)
                            SheetLegendRow(PoiCategory.CONVENIENCE, stringResource(R.string.map_legend_convenience), poiIcons)
                            SheetLegendRow(PoiCategory.RESTAURANT, stringResource(R.string.map_legend_restaurant), poiIcons)
                            SheetLegendRow(PoiCategory.CAFE, stringResource(R.string.map_legend_cafe), poiIcons)
                            SheetLegendRow(PoiCategory.PHARMACY, stringResource(R.string.map_legend_pharmacy), poiIcons)
                            SheetLegendRow(PoiCategory.HOTEL, stringResource(R.string.map_legend_hotel), poiIcons)
                            SheetLegendRow(PoiCategory.PARK, stringResource(R.string.map_legend_park), poiIcons)
                            SheetLegendRow(PoiCategory.SCHOOL, stringResource(R.string.map_legend_school), poiIcons)
                            SheetLegendRow(PoiCategory.HOSPITAL, stringResource(R.string.map_legend_hospital), poiIcons)
                            SheetLegendRow(PoiCategory.TRAIN_STATION, stringResource(R.string.map_legend_transit), poiIcons)
                            SheetLegendRow(PoiCategory.PARKING, stringResource(R.string.map_legend_parking), poiIcons)
                            SheetLegendRow(PoiCategory.TOILETS, stringResource(R.string.map_legend_toilets), poiIcons)
                            SheetLegendRow(PoiCategory.LIBRARY, stringResource(R.string.map_legend_library), poiIcons)
                            SheetLegendRow(PoiCategory.MALL, stringResource(R.string.map_legend_mall), poiIcons)
                            SheetLegendRow(PoiCategory.OTHER, stringResource(R.string.map_legend_other), poiIcons)
                            Row(Modifier.padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                                Box(Modifier.size(28.dp).clip(RoundedCornerShape(999.dp)).background(Color(0xFFFF4D94).copy(alpha = 0.16f)).then(Modifier), contentAlignment = Alignment.Center) {
                                    Box(Modifier.size(18.dp).clip(RoundedCornerShape(999.dp)).background(Color(0xFFFF4D94)))
                                }
                                Text(stringResource(R.string.map_legend_candidate), modifier = Modifier.padding(start = 10.dp), color = c.onSurfaceVariant)
                            }
                            Text(stringResource(R.string.map_close), modifier = Modifier.align(Alignment.CenterHorizontally).padding(top = 18.dp).clickable { sheet = null }.padding(8.dp), color = accent)
                        }
                        else -> {
                            Text(stringResource(R.string.map_offline_title), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                            offlineStatusText?.let { Text(it, modifier = Modifier.padding(top = 10.dp), color = MaterialTheme.colorScheme.onSurfaceVariant) }
                            if (offlineStatus == "import_failed" && !offlineImportError.isNullOrBlank()) {
                                Text(stringResource(R.string.map_import_error_prefix, offlineImportError ?: ""), modifier = Modifier.padding(top = 4.dp), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
                            }
                            offlineProgress?.let { p ->
                                Box(Modifier.fillMaxWidth().padding(top = 8.dp).height(6.dp).clip(RoundedCornerShape(999.dp)).background(c.outlineVariant.copy(alpha = 0.45f))) {
                                    Box(Modifier.fillMaxWidth(p.coerceIn(0f, 1f)).height(6.dp).background(accent))
                                }
                            }
                            if (offlineCanCancel) {
                                Text(stringResource(R.string.map_cancel_download), modifier = Modifier.padding(top = 10.dp).clickable { OfflinePackStore.cancelLoad() }.padding(vertical = 4.dp), color = accent, fontWeight = FontWeight.SemiBold)
                            }
                            if (offlineFailed) {
                                Text(stringResource(R.string.map_retry_download), modifier = Modifier.padding(top = 10.dp).clickable { OfflinePackStore.retry(ctx, fix?.lat, fix?.lon) }.padding(vertical = 4.dp), color = accent, fontWeight = FontWeight.SemiBold)
                            }
                            if (offlinePack == null) {
                                Text(stringResource(R.string.map_no_pack), modifier = Modifier.padding(top = 12.dp), color = c.onSurfaceVariant)
                            } else {
                                Text(stringResource(R.string.map_count_nearby, offlinePack!!.count), modifier = Modifier.padding(top = 12.dp), fontWeight = FontWeight.Medium)
                                Text(stringResource(R.string.map_source_info), modifier = Modifier.padding(top = 8.dp), color = c.onSurfaceVariant)
                                val first = offlinePack!!.places.firstOrNull()
                                val snap = first?.rawTags?.get("snapshot")
                                Text(stringResource(R.string.map_snapshot_license, snap ?: stringResource(R.string.map_source_release_fallback)), modifier = Modifier.padding(top = 8.dp), color = c.onSurfaceVariant)
                            }
                            Text(
                                stringResource(R.string.map_import_pack),
                                modifier = Modifier.padding(top = 16.dp).clickable {
                                    offlineImportLauncher.launch(
                                        Intent(Intent.ACTION_OPEN_DOCUMENT)
                                            .addCategory(Intent.CATEGORY_OPENABLE)
                                            .setType("*/*")
                                            .putExtra(
                                                DocumentsContract.EXTRA_INITIAL_URI,
                                                DocumentsContract.buildDocumentUri(
                                                    "com.android.externalstorage.documents",
                                                    "primary:Download",
                                                ),
                                            ),
                                    )
                                }.padding(vertical = 6.dp),
                                color = accent,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                stringResource(R.string.map_cached_packs, offlineCacheInfo.first, String.format(java.util.Locale.US, "%.1f", offlineCacheInfo.second / 1048576.0)),
                                modifier = Modifier.padding(top = 10.dp),
                                fontWeight = FontWeight.Medium,
                                color = c.onSurfaceVariant,
                            )
                            Text(
                                stringResource(R.string.map_cached_packs_note),
                                modifier = Modifier.padding(top = 4.dp),
                                style = MaterialTheme.typography.labelSmall,
                                color = c.onSurfaceVariant,
                            )
                            Text(
                                stringResource(R.string.map_clear_offline_all),
                                modifier = Modifier.padding(top = 8.dp).clickable {
                                    OfflinePackStore.clearOfflinePack(ctx)
                                    val f = fix
                                    if (f != null) OfflinePackStore.load(ctx, f.lat, f.lon) else pendingRedownload = true
                                }.padding(vertical = 6.dp),
                                color = accent,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(stringResource(R.string.map_close), modifier = Modifier.align(Alignment.CenterHorizontally).padding(top = 18.dp).clickable { sheet = null }.padding(8.dp), color = accent)
                        }
                    }
                }
            }
        }

        // 状态提示只在加载中/失败/范围结果需要说明时出现，紧贴任务卡上方；正常离线已加载不常驻。
        val banner = when {
            openSheet -> null
            envLoading -> Triple(stringResource(R.string.map_loading_env), Color(0xFF2D537F), Color(0xFFEEF4FB))
            mapStatus == MapStatus.FETCHING -> Triple(stringResource(R.string.map_loading_base), Color(0xFF2D537F), Color(0xFFEEF4FB))
            mapStatus == MapStatus.ERROR -> Triple(mapError ?: stringResource(R.string.map_base_failed), Color(0xFF8A4F0B), Color(0xFFFFF5E6))
            !envError.isNullOrBlank() -> Triple(stringResource(R.string.map_online_env_retry), Color(0xFF8A4F0B), Color(0xFFFFF5E6))
            showDemoRange && demoMatchedRefs.isEmpty() -> Triple(stringResource(R.string.map_no_candidates_500), Color(0xFF2D537F), Color(0xFFEEF4FB))
            showDemoRange -> Triple(stringResource(R.string.map_candidates_500, demoMatchedRefs.size), Color(0xFF196B47), Color(0xFFEAF6F0))
            else -> null
        }
        banner?.let { (text, fg, bg) ->
            Surface(
                Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(start = 12.dp, end = 12.dp, bottom = taskDockHeight + 8.dp).zIndex(3f).clickable {
                    if (!envError.isNullOrBlank()) MapStore.requestNetworkAgain(ctx, fix?.lat ?: 0.0, fix?.lon ?: 0.0)
                },
                shape = RoundedCornerShape(14.dp), color = bg, border = BorderStroke(1.dp, fg.copy(alpha = 0.22f)),
            ) {
                Text(text, modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp), style = MaterialTheme.typography.labelMedium, color = fg, maxLines = 2)
            }
        }
        // ---- 底部任务卡：跟随论坛里已接取的悬赏，不再使用旧的"今日任务"预设 ----
        if (tappedPoi == null && sheet == null) {
            val taskStatus = when {
                activeTask == null -> ""
                !taskNeedsTravel -> stringResource(R.string.map_task_no_place)
                !hasPerm -> stringResource(R.string.map_task_no_perm)
                fix == null -> stringResource(R.string.map_task_locating)
                mapStatus == MapStatus.FETCHING -> stringResource(R.string.map_task_fetching_map)
                mapStatus == MapStatus.ERROR -> stringResource(R.string.map_task_map_failed)
                arrived -> stringResource(R.string.map_task_arrived)
                else -> stringResource(R.string.map_task_distance_away, fmtM(distTask ?: 0f))
            }
            Surface(
                Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 16.dp, bottom = 48.dp).zIndex(3f)
                    .clickable(enabled = activeTask != null) { taskDetailOpen = true }
                    .onGloballyPositioned { coords ->
                        val h = with(density) { coords.size.height.toDp() }
                        if (h > 0.dp) taskDockHeight = h + 48.dp
                    },
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.surface,
            ) {
                Column(Modifier.padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            stringResource(if (activeTask != null) R.string.map_task_accepted else R.string.map_task_kicker),
                            style = MaterialTheme.typography.labelSmall,
                            color = c.onSurfaceVariant,
                        )
                        Spacer(Modifier.weight(1f))
                        Text(
                            taskStatus,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = if (taskNeedsTravel && arrived) accent else c.onSurfaceVariant,
                        )
                    }
                    if (activeTask == null) {
                        Spacer(Modifier.height(4.dp))
                        Text(stringResource(R.string.map_task_empty_title), style = MaterialTheme.typography.titleSmall)
                        Spacer(Modifier.height(2.dp))
                        Text(
                            stringResource(R.string.map_task_empty_body),
                            style = MaterialTheme.typography.labelSmall,
                            color = c.onSurfaceVariant,
                        )
                    } else {
                        Spacer(Modifier.height(4.dp))
                        Text(
                            activeTask.bountyTitle ?: activeTask.title,
                            style = MaterialTheme.typography.titleSmall,
                            maxLines = 6,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Spacer(Modifier.height(3.dp))
                        val directionText = activeTask.directionName ?: stringResource(R.string.map_task_detail_source)
                        val placeText = stringResource(if (taskNeedsTravel) R.string.map_task_need_travel else R.string.map_task_no_place)
                        val durationText = activeTask.task?.minutes?.let { stringResource(R.string.map_task_duration, it) }
                        // 卡片只留用户一眼要看的：方向、是否要出门、时长。
                        // 点位/范围、到达半径、宽限等细节都放进点开后的任务详情。
                        val meta = listOfNotNull(directionText, placeText, durationText).joinToString(" · ")
                        Text(meta, style = MaterialTheme.typography.labelSmall, color = c.onSurfaceVariant)
                        if (me != null && taskWorld != null && !arrived && taskNeedsTravel) {
                            val ang = Math.toDegrees(
                                atan2((taskWorld.y - me.y).toDouble(), (taskWorld.x - me.x).toDouble())
                            )
                            Spacer(Modifier.height(6.dp))
                            Text(
                                stringResource(R.string.map_task_turn, stringResource(compassRes(ang)), fmtM(distTask ?: 0f)),
                                style = MaterialTheme.typography.labelSmall,
                                color = accent,
                            )
                        }
                        Spacer(Modifier.height(4.dp))
                        Text(
                            stringResource(R.string.map_task_open_detail) + " ›",
                            style = MaterialTheme.typography.labelSmall,
                            color = accent,
                            fontWeight = FontWeight.SemiBold,
                        )
                        val proofKind = activeTask.task?.proofKind ?: "none"
                        // 旧数据里可能残留 video 凭证；任务现在统一只收照片，旧的 video 也按拍照处理。
                        if (proofKind == "photo" || proofKind == "video") {
                            Spacer(Modifier.height(8.dp))
                            // 交照片前先 AI 判定：接口没配好或正在判定时按钮置灰。
                            val judgeReady = ApiPrefs.ready(ctx)
                            val canShoot = (!taskNeedsTravel || arrived) && timeReady && !proofChecking && judgeReady
                            if (activeTaskMinutes != null) {
                                val remainSec = ((rangeTargetMs - rangeElapsedMs) / 1000L).coerceAtLeast(0L).toInt()
                                val clock = "%d:%02d".format(remainSec / 60, remainSec % 60)
                                val timerText = when {
                                    taskNeedsTravel && !arrived ->
                                        stringResource(R.string.map_task_timer_wait_range)
                                    !timeReady -> stringResource(R.string.map_task_timer_running, clock)
                                    else -> stringResource(R.string.map_task_timer_done)
                                }
                                Text(
                                    timerText,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (timeReady) accent else c.onSurfaceVariant,
                                )
                                Spacer(Modifier.height(6.dp))
                            }
                            Surface(
                                onClick = { requestCapture() },
                                enabled = canShoot,
                                modifier = Modifier.fillMaxWidth().height(44.dp),
                                shape = RoundedCornerShape(999.dp),
                                color = if (canShoot) accent else c.surfaceVariant,
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Text(
                                        when {
                                            proofChecking -> stringResource(R.string.map_task_verifying)
                                            !judgeReady -> stringResource(R.string.map_task_need_ai)
                                            canShoot -> stringResource(R.string.map_task_take_photo)
                                            !(!taskNeedsTravel || arrived) -> stringResource(R.string.map_task_arrive_to_photo)
                                            else -> stringResource(R.string.map_task_timer_ing)
                                        },
                                        style = MaterialTheme.typography.labelLarge.copy(
                                            fontSize = 14.sp, lineHeight = 18.sp, fontWeight = FontWeight.SemiBold,
                                        ),
                                        color = if (canShoot) onAcc else c.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                        if (taskNeedsTravel && !hasPerm) {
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
                                Text(stringResource(R.string.map_enable_location), style = MaterialTheme.typography.labelLarge, color = onAcc)
                            }
                        } else if (taskNeedsTravel && mapStatus == MapStatus.ERROR) {
                            Spacer(Modifier.height(6.dp))
                            Text(
                                (mapError ?: stringResource(R.string.map_task_map_failed)) + "　" + stringResource(R.string.map_retry_click),
                                style = MaterialTheme.typography.labelSmall,
                                color = c.error,
                                modifier = Modifier.clickable {
                                    fix?.let { MapStore.requestNetworkAgain(ctx, it.lat, it.lon) }
                                },
                            )
                        }
                    }
                }
            }
        }

    }
    if (taskDetailOpen && activeTask != null) {
        MapTaskDetailSheet(
            task = activeTask,
            onDismiss = { taskDetailOpen = false },
            onComplete = { completeActiveTask() },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MapTaskDetailSheet(task: AcceptedForumTask, onDismiss: () -> Unit, onComplete: () -> Unit) {
    val cs = MaterialTheme.colorScheme
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        val needsTravel = task.task?.let { it.placeMode == "outdoor" || !it.indoor } ?: false
        val radiusM = task.task?.radiusM?.takeIf { it > 0 } ?: ARRIVE_M.toInt()
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = cs.surface,
    ) {
        Column(
            Modifier.fillMaxWidth().heightIn(max = 620.dp).verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp).padding(bottom = 24.dp),
        ) {
            Text(
                stringResource(R.string.map_task_detail_title),
                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
                color = cs.onSurface,
            )
            Spacer(Modifier.height(12.dp))
            Text(
                task.bountyTitle ?: task.task?.instruction?.takeIf { it.isNotBlank() } ?: task.title,
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                color = cs.onSurface,
            )
            val instruction = task.task?.instruction
            if (!instruction.isNullOrBlank() && instruction != task.bountyTitle) {
                Spacer(Modifier.height(4.dp))
                Text(
                    instruction,
                    style = MaterialTheme.typography.bodyMedium.copy(fontSize = 15.sp, lineHeight = 23.sp),
                    color = cs.onSurface,
                )
            }
            Spacer(Modifier.height(8.dp))
            val meta = listOfNotNull(
                stringResource(if (needsTravel) R.string.map_task_need_travel else R.string.map_task_no_place),
                task.task?.minutes?.let { stringResource(R.string.map_task_duration, it) },
            ).joinToString(" · ")
            Text(meta, style = MaterialTheme.typography.labelSmall.copy(fontSize = 13.sp, lineHeight = 19.sp), color = cs.onSurfaceVariant)
            Spacer(Modifier.height(12.dp))
            HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.68f))
            Spacer(Modifier.height(12.dp))
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(cs.surfaceVariant)
                    .padding(horizontal = 14.dp, vertical = 12.dp),
            ) {
                TaskDetailRow(stringResource(R.string.map_task_detail_place), stringResource(if (needsTravel) R.string.map_task_need_travel else R.string.map_task_no_place))
                if (needsTravel) {
                    Spacer(Modifier.height(6.dp))
                    TaskDetailRow(
                        stringResource(R.string.map_task_detail_place_type),
                        stringResource(
                            if (task.task?.placeType == "area") R.string.map_task_place_type_area
                            else R.string.map_task_place_type_point
                        ),
                    )
                    Spacer(Modifier.height(6.dp))
                    TaskDetailRow(
                        stringResource(R.string.map_task_detail_range),
                        stringResource(R.string.map_task_range_value, radiusM),
                    )
                }
                task.task?.minutes?.let { minutes ->
                    Spacer(Modifier.height(6.dp))
                    TaskDetailRow(stringResource(R.string.map_task_detail_duration), stringResource(R.string.map_task_duration, minutes))
                    if (needsTravel) {
                        Spacer(Modifier.height(6.dp))
                        TaskDetailRow(
                            stringResource(R.string.map_task_detail_grace),
                            stringResource(R.string.map_task_grace_value, (RANGE_GRACE_MS / 1000L).toInt()),
                        )
                    }
                }
                Spacer(Modifier.height(6.dp))
                TaskDetailRow(stringResource(R.string.map_task_detail_status), stringResource(R.string.map_task_detail_accepted))
                Spacer(Modifier.height(6.dp))
                TaskDetailRow(stringResource(R.string.map_task_detail_source), stringResource(R.string.fv2_bounty))
            }
            Spacer(Modifier.height(12.dp))
            val proofKind = task.task?.proofKind ?: "none"
            if (proofKind == "photo" || proofKind == "video") {
                Text(
                    stringResource(R.string.map_task_proof_hint_photo),
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 13.sp, lineHeight = 19.sp),
                    color = cs.onSurfaceVariant,
                    modifier = Modifier.fillMaxWidth(),
                )
            } else {
                Surface(
                    onClick = onComplete,
                    modifier = Modifier.fillMaxWidth().height(48.dp),
                    shape = RoundedCornerShape(999.dp),
                    color = cs.primary,
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Text(
                            stringResource(R.string.map_task_mark_complete),
                            style = MaterialTheme.typography.labelLarge.copy(
                                fontSize = 14.sp, lineHeight = 18.sp, fontWeight = FontWeight.SemiBold,
                            ),
                            color = cs.onPrimary,
                        )
                    }
                }
            }
            Spacer(Modifier.height(2.dp))
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.fillMaxWidth().height(48.dp),
            ) {
                Text(stringResource(R.string.map_task_detail_close), color = cs.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun TaskDetailRow(label: String, value: String) {
    val cs = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
        Text(
            label,
            style = MaterialTheme.typography.labelSmall.copy(fontSize = 13.sp, lineHeight = 19.sp),
            color = cs.onSurfaceVariant,
            modifier = Modifier.width(76.dp),
        )
        Text(
            value,
            style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp, lineHeight = 20.sp),
            color = cs.onSurface,
            modifier = Modifier.weight(1f),
        )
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

@Composable
private fun MapToolPill(text: String, accent: Color, c: androidx.compose.material3.ColorScheme, onClick: () -> Unit) {
    Surface(shape = RoundedCornerShape(999.dp), color = c.surface.copy(alpha = 0.96f), shadowElevation = 2.dp, border = BorderStroke(1.dp, c.outlineVariant.copy(alpha = 0.55f)), onClick = onClick) {
        Text(text, modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp), style = MaterialTheme.typography.labelMedium, color = accent, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun rememberPoiIconPainters(): Map<PoiCategory, Painter> {
    val ids = mapOf(
        PoiCategory.SUPERMARKET to R.drawable.ic_poi_supermarket,
        PoiCategory.CONVENIENCE to R.drawable.ic_poi_convenience,
        PoiCategory.RESTAURANT to R.drawable.ic_poi_restaurant,
        PoiCategory.FAST_FOOD to R.drawable.ic_poi_restaurant,
        PoiCategory.DELI to R.drawable.ic_poi_restaurant,
        PoiCategory.SEAFOOD to R.drawable.ic_poi_restaurant,
        PoiCategory.CAFE to R.drawable.ic_poi_cafe,
        PoiCategory.BAKERY to R.drawable.ic_poi_cafe,
        PoiCategory.ICE_CREAM to R.drawable.ic_poi_cafe,
        PoiCategory.BAR to R.drawable.ic_poi_cafe,
        PoiCategory.PUB to R.drawable.ic_poi_cafe,
        PoiCategory.GREENGROCER to R.drawable.ic_poi_supermarket,
        PoiCategory.BUTCHER to R.drawable.ic_poi_supermarket,
        PoiCategory.PHARMACY to R.drawable.ic_poi_pharmacy,
        PoiCategory.HOTEL to R.drawable.ic_poi_hotel,
        PoiCategory.PARK to R.drawable.ic_poi_park,
        PoiCategory.PLAYGROUND to R.drawable.ic_poi_park,
        PoiCategory.STADIUM to R.drawable.ic_poi_park,
        PoiCategory.SPORTS_CENTRE to R.drawable.ic_poi_park,
        PoiCategory.FITNESS_CENTRE to R.drawable.ic_poi_park,
        PoiCategory.ATTRACTION to R.drawable.ic_poi_park,
        PoiCategory.MUSEUM to R.drawable.ic_poi_library,
        PoiCategory.CINEMA to R.drawable.ic_poi_park,
        PoiCategory.SCHOOL to R.drawable.ic_poi_school,
        PoiCategory.UNIVERSITY to R.drawable.ic_poi_school,
        PoiCategory.KINDERGARTEN to R.drawable.ic_poi_school,
        PoiCategory.HOSPITAL to R.drawable.ic_poi_hospital,
        PoiCategory.TRAIN_STATION to R.drawable.ic_poi_transit,
        PoiCategory.SUBWAY to R.drawable.ic_poi_transit,
        PoiCategory.BUS_STOP to R.drawable.ic_poi_transit,
        PoiCategory.FERRY_TERMINAL to R.drawable.ic_poi_transit,
        PoiCategory.PARKING to R.drawable.ic_poi_parking,
        PoiCategory.BICYCLE_PARKING to R.drawable.ic_poi_parking,
        PoiCategory.TOILETS to R.drawable.ic_poi_toilets,
        PoiCategory.LIBRARY to R.drawable.ic_poi_library,
        PoiCategory.MALL to R.drawable.ic_poi_mall,
        PoiCategory.DEPARTMENT_STORE to R.drawable.ic_poi_mall,
        PoiCategory.OTHER_SHOP to R.drawable.ic_poi_mall,
        PoiCategory.CLOTHING to R.drawable.ic_poi_mall,
        PoiCategory.ELECTRONICS to R.drawable.ic_poi_mall,
        PoiCategory.BOOKS to R.drawable.ic_poi_mall,
        PoiCategory.FURNITURE to R.drawable.ic_poi_mall,
        PoiCategory.BEAUTY to R.drawable.ic_poi_mall,
        PoiCategory.HAIRDRESSER to R.drawable.ic_poi_mall,
        PoiCategory.MASSAGE to R.drawable.ic_poi_mall,
        PoiCategory.TRAVEL_AGENCY to R.drawable.ic_poi_transit,
        PoiCategory.COMMUNITY_CENTRE to R.drawable.ic_poi_other,
        PoiCategory.PLACE_OF_WORSHIP to R.drawable.ic_poi_other,
        PoiCategory.POST_OFFICE to R.drawable.ic_poi_other,
        PoiCategory.POLICE to R.drawable.ic_poi_other,
        PoiCategory.GOVERNMENT_OFFICE to R.drawable.ic_poi_other,
        PoiCategory.OFFICE to R.drawable.ic_poi_other,
        PoiCategory.OTHER_AMENITY to R.drawable.ic_poi_other,
        PoiCategory.OTHER_TOURISM to R.drawable.ic_poi_other,
        PoiCategory.OTHER_LEISURE to R.drawable.ic_poi_other,
        PoiCategory.OTHER to R.drawable.ic_poi_other,
    )
    val out = HashMap<PoiCategory, Painter>()
    for ((cat, res) in ids) out[cat] = painterResource(res)
    return out
}

private fun poiCategoryLabelRes(category: PoiCategory?): Int = when (category) {
    PoiCategory.SUPERMARKET, PoiCategory.GREENGROCER, PoiCategory.BUTCHER -> R.string.map_legend_supermarket
    PoiCategory.CONVENIENCE -> R.string.map_legend_convenience
    PoiCategory.RESTAURANT, PoiCategory.FAST_FOOD, PoiCategory.DELI, PoiCategory.SEAFOOD -> R.string.map_legend_restaurant
    PoiCategory.CAFE, PoiCategory.BAR, PoiCategory.PUB, PoiCategory.BAKERY, PoiCategory.ICE_CREAM -> R.string.map_legend_cafe
    PoiCategory.PHARMACY -> R.string.map_legend_pharmacy
    PoiCategory.HOTEL -> R.string.map_legend_hotel
    PoiCategory.PARK, PoiCategory.PLAYGROUND, PoiCategory.STADIUM, PoiCategory.SPORTS_CENTRE,
    PoiCategory.FITNESS_CENTRE, PoiCategory.ATTRACTION, PoiCategory.CINEMA -> R.string.map_legend_park
    PoiCategory.SCHOOL, PoiCategory.UNIVERSITY, PoiCategory.KINDERGARTEN -> R.string.map_legend_school
    PoiCategory.HOSPITAL -> R.string.map_legend_hospital
    PoiCategory.TRAIN_STATION, PoiCategory.SUBWAY, PoiCategory.BUS_STOP,
    PoiCategory.FERRY_TERMINAL, PoiCategory.TRAVEL_AGENCY -> R.string.map_legend_transit
    PoiCategory.PARKING, PoiCategory.BICYCLE_PARKING -> R.string.map_legend_parking
    PoiCategory.TOILETS -> R.string.map_legend_toilets
    PoiCategory.LIBRARY, PoiCategory.MUSEUM -> R.string.map_legend_library
    PoiCategory.MALL, PoiCategory.DEPARTMENT_STORE, PoiCategory.OTHER_SHOP, PoiCategory.CLOTHING,
    PoiCategory.ELECTRONICS, PoiCategory.BOOKS, PoiCategory.FURNITURE, PoiCategory.BEAUTY,
    PoiCategory.HAIRDRESSER, PoiCategory.MASSAGE -> R.string.map_legend_mall
    else -> R.string.map_legend_other
}

private fun poiCategoryColor(category: PoiCategory?): Color = when (category) {
    PoiCategory.SUPERMARKET -> Color(0xFF2F8F6B)
    PoiCategory.CONVENIENCE -> Color(0xFF3B82A6)
    PoiCategory.RESTAURANT, PoiCategory.FAST_FOOD, PoiCategory.DELI, PoiCategory.SEAFOOD -> Color(0xFFD95F43)
    PoiCategory.CAFE, PoiCategory.BAR, PoiCategory.PUB, PoiCategory.BAKERY, PoiCategory.ICE_CREAM -> Color(0xFF9B6444)
    PoiCategory.GREENGROCER, PoiCategory.BUTCHER -> Color(0xFF2F8F6B)
    PoiCategory.PHARMACY -> Color(0xFFC9406E)
    PoiCategory.HOTEL -> Color(0xFF7B5EA7)
    PoiCategory.PARK, PoiCategory.PLAYGROUND, PoiCategory.STADIUM, PoiCategory.SPORTS_CENTRE, PoiCategory.FITNESS_CENTRE, PoiCategory.ATTRACTION -> Color(0xFF4A9A5B)
    PoiCategory.SCHOOL, PoiCategory.UNIVERSITY, PoiCategory.KINDERGARTEN -> Color(0xFF4D74B3)
    PoiCategory.HOSPITAL -> Color(0xFFC84444)
    PoiCategory.TRAIN_STATION, PoiCategory.SUBWAY, PoiCategory.BUS_STOP, PoiCategory.FERRY_TERMINAL, PoiCategory.TRAVEL_AGENCY -> Color(0xFF3578A8)
    PoiCategory.PARKING, PoiCategory.BICYCLE_PARKING -> Color(0xFF5B6C8F)
    PoiCategory.TOILETS -> Color(0xFF2D8B8B)
    PoiCategory.LIBRARY, PoiCategory.MUSEUM -> Color(0xFF8A5E7A)
    PoiCategory.MALL, PoiCategory.DEPARTMENT_STORE, PoiCategory.OTHER_SHOP, PoiCategory.CLOTHING, PoiCategory.ELECTRONICS, PoiCategory.BOOKS, PoiCategory.FURNITURE, PoiCategory.BEAUTY, PoiCategory.HAIRDRESSER, PoiCategory.MASSAGE -> Color(0xFFC74C88)
    else -> Color(0xFF7B6472)
}

@Composable
private fun SheetToggle(title: String, checked: Boolean, onToggle: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(top = 14.dp).clickable(onClick = onToggle), verticalAlignment = Alignment.CenterVertically) {
        Text(title, modifier = Modifier.weight(1f))
        Text(if (checked) stringResource(R.string.map_toggle_on) else stringResource(R.string.map_toggle_off), color = if (checked) Color(0xFFFF4D94) else MaterialTheme.colorScheme.onSurfaceVariant, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun SheetLegendRow(category: PoiCategory, label: String, icons: Map<PoiCategory, Painter>) {
    Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        val catColor = poiCategoryColor(category)
        val painter = icons[category] ?: icons[PoiCategory.OTHER]
        Box(
            Modifier.size(28.dp).clip(RoundedCornerShape(999.dp)).background(MaterialTheme.colorScheme.surface)
                .then(Modifier.border(1.8.dp, catColor, RoundedCornerShape(999.dp))),
            contentAlignment = Alignment.Center,
        ) {
            if (painter != null) {
                Image(
                    painter = painter,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                    colorFilter = ColorFilter.tint(catColor),
                )
            }
        }
        Text(label, modifier = Modifier.padding(start = 10.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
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
    label: String,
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
        label,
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
        // Overpass also returns open river/stream centerlines. Closing and filling them turns
        // a single river into a giant polygon covering the whole viewport. Only fill closed rings.
        val firstWorld = poly.first()
        val lastWorld = poly.last()
        if (hypot((firstWorld.x - lastWorld.x).toDouble(), (firstWorld.y - lastWorld.y).toDouble()) > 4.0) return@forEach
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
    tm: TextMeasurer? = null,
    labelColor: Color = Color.Unspecified,
) {
    var layer = 5
    while (layer >= 0) {
        val col = if (layer <= 1) major else minor
        for (r in m.roads) {
            if (r.layer != layer) continue
            // Energy/render LOD: drop minor service/foot paths when zoomed far out.
            if (zoom < 0.3f && layer >= 5) continue
            if (zoom < 0.18f && layer >= 4) continue
            if (zoom < 0.1f && layer >= 3) continue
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
    if (tm != null && zoom >= 0.25f) {
        var named = 0
        val seenNames = HashSet<String>()
        val placedLabels = ArrayList<Rect>()
        for (r in m.roads) {
            val name = r.name?.trim()?.takeIf { it.isNotEmpty() } ?: continue
            // OSM often maps both directions as separate ways with the same name; label once.
            if (!seenNames.add(name)) continue
            if (r.pts.size < 2 || named >= 18) continue
            val laid = tm.measure(name, TextStyle(color = labelColor, fontSize = 10.sp))
            var placed = false
            for (frac in floatArrayOf(0.5f, 0.35f, 0.65f, 0.2f, 0.8f)) {
                val mid = r.pts[(r.pts.size * frac).toInt().coerceIn(0, r.pts.size - 1)]
                val p = o(mid)
                if (p.x < 20f || p.y < 130f || p.x > size.width - 20f || p.y > size.height - 260f) continue
                val left = p.x - laid.size.width / 2f
                val top = p.y - laid.size.height / 2f
                val box = Rect(left - 6f, top - 4f, left + laid.size.width + 6f, top + laid.size.height + 4f)
                if (placedLabels.any { it.overlaps(box) }) continue
                placedLabels.add(box)
                drawText(laid, topLeft = Offset(left, top))
                placed = true
                break
            }
            if (placed) named++
        }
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

private fun DrawScope.drawBuildings(
    map: RealMap,
    buildings: List<BuildingPlace>,
    stroke: Color,
    fill: Color,
    o: (Pt) -> Offset,
    tm: TextMeasurer? = null,
    labelColor: Color = Color.Unspecified,
    zoom: Float = 1f,
) {
    var drawn = 0
    var named = 0
    for (b in buildings) {
        if (drawn >= 600) break // 单帧绘制上限，避免极端数据量卡死
        for (comp in b.geometry.components) {
            if (comp.outer.size < 3) continue
            try {
                val path = Path().apply {
                    fillType = PathFillType.EvenOdd
                    val first = o(map.project(comp.outer[0].lat, comp.outer[0].lon))
                    moveTo(first.x, first.y)
                    for (i in 1 until comp.outer.size) {
                        val p = o(map.project(comp.outer[i].lat, comp.outer[i].lon)); lineTo(p.x, p.y)
                    }
                    close()
                    for (hole in comp.holes) {
                        if (hole.size < 3) continue
                        val h0 = o(map.project(hole[0].lat, hole[0].lon)); moveTo(h0.x, h0.y)
                        for (i in 1 until hole.size) {
                            val p = o(map.project(hole[i].lat, hole[i].lon)); lineTo(p.x, p.y)
                        }
                        close()
                    }
                }
                drawPath(path, fill)
                drawPath(path, stroke, style = Stroke(1.2f))
                drawn++
                if (tm != null && zoom >= 0.35f && named < 20) {
                    val anchor = b.geometry.displayAnchor ?: continue
                    val p = o(map.project(anchor.lat, anchor.lon))
                    val name = b.name ?: continue
                    if (p.x in 10f..(size.width - 10f) && p.y in 10f..(size.height - 10f)) {
                        val laid = tm.measure(name, TextStyle(color = labelColor, fontSize = 9.sp))
                        drawText(laid, topLeft = Offset(p.x - laid.size.width / 2f, p.y - laid.size.height / 2f))
                        named++
                    }
                }
            } catch (_: Throwable) { /* 单建筑异常不影响整图 */ }
        }
    }
}

private fun DrawScope.drawLanduseAreas(
    map: RealMap,
    areas: List<LanduseArea>,
    fill: Color,
    stroke: Color,
    o: (Pt) -> Offset,
    tm: TextMeasurer? = null,
    labelColor: Color = Color.Unspecified,
    zoom: Float = 1f,
) {
    var drawn = 0
    var named = 0
    for (area in areas) {
        if (drawn >= 180) break
        for (comp in area.geometry.components) {
            if (comp.outer.size < 4) continue
            try {
                val path = Path().apply {
                    fillType = PathFillType.EvenOdd
                    val first = o(map.project(comp.outer[0].lat, comp.outer[0].lon))
                    moveTo(first.x, first.y)
                    for (i in 1 until comp.outer.size) {
                        val p = o(map.project(comp.outer[i].lat, comp.outer[i].lon)); lineTo(p.x, p.y)
                    }
                    close()
                    for (hole in comp.holes) {
                        if (hole.size < 3) continue
                        val h0 = o(map.project(hole[0].lat, hole[0].lon)); moveTo(h0.x, h0.y)
                        for (i in 1 until hole.size) {
                            val p = o(map.project(hole[i].lat, hole[i].lon)); lineTo(p.x, p.y)
                        }
                        close()
                    }
                }
                drawPath(path, if (area.kind == "landuse=residential") fill else fill.copy(alpha = fill.alpha * 0.65f))
                drawPath(path, stroke, style = Stroke(0.8f))
                drawn++
                if (tm != null && zoom >= 0.25f && named < 12) {
                    val anchor = area.geometry.displayAnchor ?: continue
                    val name = area.name ?: continue
                    val p = o(map.project(anchor.lat, anchor.lon))
                    if (p.x in 10f..(size.width - 10f) && p.y in 10f..(size.height - 10f)) {
                        val laid = tm.measure("$name · ${area.kind}", TextStyle(color = labelColor.copy(alpha = 0.8f), fontSize = 9.sp))
                        drawText(laid, topLeft = Offset(p.x - laid.size.width / 2f, p.y - laid.size.height / 2f))
                        named++
                    }
                }
            } catch (_: Throwable) { }
        }
    }
}

private fun DrawScope.drawPlaceLabels(
    map: RealMap,
    labels: List<PlaceLabel>,
    o: (Pt) -> Offset,
    tm: TextMeasurer,
    labelColor: Color,
    zoom: Float,
) {
    if (zoom < 0.18f) return
    var drawn = 0
    val important = setOf("city", "town", "suburb", "quarter", "neighbourhood", "village", "hamlet", "locality")
    for (place in labels.sortedByDescending { if (it.kind in important) 1 else 0 }) {
        if (drawn >= 20) break
        if (place.kind !in important) continue
        val anchor = place.point ?: continue
        val name = place.name ?: continue
        val p = o(map.project(anchor.lat, anchor.lon))
        if (p.x < 20f || p.y < 20f || p.x > size.width - 20f || p.y > size.height - 20f) continue
        val major = place.kind in setOf("city", "town", "suburb", "neighbourhood", "village")
        val style = TextStyle(
            color = labelColor.copy(alpha = 0.78f),
            fontSize = if (major) 12.sp else 10.sp,
            fontWeight = if (major) FontWeight.SemiBold else FontWeight.Normal,
        )
        val laid = tm.measure(name, style)
        drawText(laid, topLeft = Offset(p.x - laid.size.width / 2f, p.y - laid.size.height / 2f))
        drawn++
    }
}

private fun poiGlyph(c: PoiCategory?): String = when (c) {
    PoiCategory.SUPERMARKET -> "超"
    PoiCategory.CONVENIENCE -> "便"
    PoiCategory.MALL -> "商"
    PoiCategory.DEPARTMENT_STORE -> "百"
    PoiCategory.PHARMACY -> "药"
    PoiCategory.RESTAURANT -> "餐"
    PoiCategory.CAFE -> "咖"
    PoiCategory.FAST_FOOD -> "快"
    PoiCategory.SUBWAY -> "地"
    PoiCategory.BUS_STOP -> "公"
    PoiCategory.TRAIN_STATION -> "火"
    PoiCategory.PARKING -> "停"
    PoiCategory.PARK -> "园"
    PoiCategory.TOILETS -> "厕"
    PoiCategory.LIBRARY -> "图"
    PoiCategory.HOSPITAL -> "医"
    PoiCategory.BAKERY -> "包"
    PoiCategory.DELI -> "熟"
    PoiCategory.BUTCHER -> "肉"
    PoiCategory.SEAFOOD -> "渔"
    PoiCategory.GREENGROCER -> "菜"
    PoiCategory.FURNITURE -> "家"
    PoiCategory.CLOTHING -> "衣"
    PoiCategory.ELECTRONICS -> "电"
    PoiCategory.BOOKS -> "书"
    PoiCategory.HAIRDRESSER -> "发"
    PoiCategory.BEAUTY -> "美"
    PoiCategory.MASSAGE -> "按"
    PoiCategory.TRAVEL_AGENCY -> "旅"
    PoiCategory.OTHER_SHOP -> "店"
    PoiCategory.BAR -> "吧"
    PoiCategory.PUB -> "酒"
    PoiCategory.ICE_CREAM -> "冰"
    PoiCategory.FERRY_TERMINAL -> "渡"
    PoiCategory.BICYCLE_PARKING -> "自"
    PoiCategory.COMMUNITY_CENTRE -> "社"
    PoiCategory.PLACE_OF_WORSHIP -> "庙"
    PoiCategory.SCHOOL -> "学"
    PoiCategory.UNIVERSITY -> "大"
    PoiCategory.KINDERGARTEN -> "幼"
    PoiCategory.POST_OFFICE -> "邮"
    PoiCategory.POLICE -> "警"
    PoiCategory.GOVERNMENT_OFFICE -> "政"
    PoiCategory.HOTEL -> "住"
    PoiCategory.MUSEUM -> "博"
    PoiCategory.CINEMA -> "影"
    PoiCategory.ATTRACTION -> "景"
    PoiCategory.SPORTS_CENTRE -> "体"
    PoiCategory.FITNESS_CENTRE -> "健"
    PoiCategory.PLAYGROUND -> "玩"
    PoiCategory.STADIUM -> "场"
    PoiCategory.OFFICE -> "办"
    PoiCategory.OTHER_AMENITY -> "设"
    PoiCategory.OTHER_TOURISM -> "游"
    PoiCategory.OTHER_LEISURE -> "闲"
    PoiCategory.OTHER -> "点"
    null -> "点"
}

private fun DrawScope.drawPois(
    map: RealMap,
    pois: List<PoiPlace>,
    o: (Pt) -> Offset,
    zoom: Float,
    tm: TextMeasurer,
    mode: PoiDisplayMode,
    labelColor: Color,
    iconColor: Color,
    icons: Map<PoiCategory, Painter>,
    markerBg: Color = Color.White,
    highlightRefs: Set<String> = emptySet(),
) {
    // Continuous LOD: zoom maps smoothly to count, marker/icon size, spacing and opacity.
    // Unknown/OTHER categories get a real baseline weight instead of being hard-excluded.
    val t = ((zoom - 0.08f) / (0.9f - 0.08f)).coerceIn(0f, 1f)
    val maxMarkers = (24f + t * 156f).toInt()
    val radius = (4f + t * 10f).dp.toPx()
    val iconPx = (t * 16f).dp.toPx()
    val minGap = (34f - t * 15f).dp.toPx()
    val margin = 20.dp.toPx()
    val safeTop = 96.dp.toPx()
    val safeBottom = size.height - 196.dp.toPx()
    val center = Offset(size.width / 2f, size.height / 2f)
    data class Candidate(val poi: PoiPlace, val p: Offset, val highlighted: Boolean, val weight: Float, val visibility: Float, val tie: Int)
    val candidates = ArrayList<Candidate>()
    for (poi in pois) {
        val anchor = poi.geometry.displayAnchor ?: continue
        val p = o(map.project(anchor.lat, anchor.lon))
        if (p.x < margin || p.x > size.width - margin || p.y < safeTop || p.y > safeBottom) continue
        val cat = poi.primaryCategory
        val weight = poiImportance(cat)
        val start = when { weight >= 0.9f -> 0f; weight >= 0.65f -> 0.06f; else -> 0.18f }
        val visibility = ((t - start) / (1f - start)).coerceIn(0f, 1f)
        val highlighted = highlightRefs.isEmpty() || poi.ref.osmRef in highlightRefs
        // Stable tie-breaker independent of camera pan: prevents icons from swapping in/out
        // when the user pans slightly at the same zoom level.
        val tie = (poi.name + "|" + anchor.lat + "|" + anchor.lon).hashCode()
        candidates += Candidate(poi, p, highlighted, weight, visibility, tie)
    }
    candidates.sortWith(compareByDescending<Candidate> { it.highlighted }.thenByDescending { it.weight }.thenBy { it.tie })
    var drawn = 0
    val placedCenters = ArrayList<Offset>()
    val placedLabels = ArrayList<Rect>()
    val labelLimit = (t * 30f).toInt()
    for (c in candidates) {
        if (drawn >= maxMarkers) break
        // As zoom grows the minimum spacing shrinks smoothly, so more places can coexist.
        if (placedCenters.any { (it - c.p).getDistance() < minGap }) continue
        placedCenters.add(c.p)
        drawn++
        val cat = c.poi.primaryCategory
        val catColor = poiCategoryColor(cat)
        val fade = 0.22f + 0.78f * c.visibility
        val alpha = (if (c.highlighted) 1f else 0.34f) * fade
        val r = radius * (0.78f + 0.22f * c.visibility)
        drawCircle(markerBg.copy(alpha = alpha), r, c.p)
        drawCircle(catColor.copy(alpha = alpha), r, c.p, style = Stroke((1.2f + t * 0.8f).dp.toPx()))
        if (c.highlighted && highlightRefs.isNotEmpty()) drawCircle(iconColor.copy(alpha = 0.75f * fade), r + (2f + t * 2f).dp.toPx(), c.p, style = Stroke(2.2.dp.toPx()))
        val painter = icons[cat] ?: icons[PoiCategory.OTHER]
        if (painter != null && iconPx >= 5.dp.toPx()) {
            val ip = iconPx * (0.65f + 0.35f * c.visibility)
            translate(left = c.p.x - ip / 2f, top = c.p.y - ip / 2f) {
                with(painter) { draw(Size(ip, ip), alpha = alpha, colorFilter = ColorFilter.tint(catColor)) }
            }
        }
        val label = MapPresentation.mapLabel(c.poi, mode)
        if (label != null && drawn <= labelLimit && c.highlighted && c.visibility > 0.55f) {
            val laid = tm.measure(label, TextStyle(color = labelColor.copy(alpha = 0.55f + 0.45f * c.visibility), fontSize = 10.sp))
            val left = c.p.x + r + 3.dp.toPx(); val top = c.p.y - laid.size.height / 2f
            val box = Rect(left - 3f, top - 2f, left + laid.size.width + 3f, top + laid.size.height + 2f)
            if (placedLabels.none { it.overlaps(box) } && box.right < size.width - margin) {
                placedLabels.add(box)
                drawText(laid, topLeft = Offset(left, top))
            }
        }
    }
}

/** Continuous importance weight: essential 1.0, useful 0.72, unknown/detail 0.42 (never zero). */
private fun poiImportance(category: PoiCategory?): Float = when (category) {
    PoiCategory.SUPERMARKET, PoiCategory.CONVENIENCE, PoiCategory.PHARMACY,
    PoiCategory.HOSPITAL, PoiCategory.TRAIN_STATION, PoiCategory.SUBWAY,
    PoiCategory.BUS_STOP, PoiCategory.PARKING, PoiCategory.TOILETS -> 1.0f
    PoiCategory.RESTAURANT, PoiCategory.CAFE, PoiCategory.FAST_FOOD, PoiCategory.HOTEL,
    PoiCategory.MALL, PoiCategory.DEPARTMENT_STORE, PoiCategory.PARK, PoiCategory.SCHOOL,
    PoiCategory.UNIVERSITY, PoiCategory.KINDERGARTEN, PoiCategory.LIBRARY, PoiCategory.MUSEUM,
    PoiCategory.ATTRACTION, PoiCategory.BAKERY, PoiCategory.STADIUM, PoiCategory.SPORTS_CENTRE -> 0.72f
    else -> 0.42f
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

private fun compassRes(deg: Double): Int {
    val names = intArrayOf(R.string.map_dir_e, R.string.map_dir_ne, R.string.map_dir_n, R.string.map_dir_nw, R.string.map_dir_w, R.string.map_dir_sw, R.string.map_dir_s, R.string.map_dir_se)
    val d = ((deg % 360) + 360) % 360
    return names[(((d + 22.5) / 45).toInt()) % 8]
}
