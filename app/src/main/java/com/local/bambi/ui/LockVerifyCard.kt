package com.local.bambi.ui

import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.local.bambi.R
import androidx.core.content.FileProvider
import com.local.bambi.BambiApp
import com.local.bambi.lock.LockVerify
import com.local.bambi.net.ApiPrefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import java.io.File

/**
 * 「锁」页里的打卡验证卡。
 *
 * 只在「锁打卡」开关打开时出现（开关的可见性由调用方判）。
 * 流程：拍照 / 相册选图 → 压成 JPEG → 交给 API 判定是否真的戴着 →
 * 通过就补打卡；报错不当作"没戴"，只提示重试。
 */
@Composable
fun LockVerifyCheckinCard(ctx: Context, enabled: Boolean, onChanged: () -> Unit = {}) {
    if (!enabled) return

    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    var okColor by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf(LockVerify.pending(ctx)) }
    var passed by remember { mutableStateOf(LockVerify.todayPassed(ctx)) }
    var cameraUri by remember { mutableStateOf<Uri?>(null) }
    // 拍照时我们自己建的那个文件：EXIF / MediaStore 都读不到时间时用它兜底
    var cameraFile by remember { mutableStateOf<File?>(null) }
    var tick by remember { mutableStateOf(0) }
    val scope = rememberCoroutineScope()
    val localReady = com.local.bambi.lock.LocalLockVerifier.isReady(ctx)
    val apiReady = ApiPrefs.ready(ctx)
    val judgeReady = localReady || apiReady

    // 从系统相机/相册回来时可能状态变了，重新读一遍
    val lifecycle = LocalLifecycleOwner.current
    DisposableEffect(lifecycle) {
        val obs = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                pending = LockVerify.pending(ctx)
                passed = LockVerify.todayPassed(ctx)
                tick++
            }
        }
        lifecycle.lifecycle.addObserver(obs)
        onDispose { lifecycle.lifecycle.removeObserver(obs) }
    }
    @Suppress("UNUSED_EXPRESSION")
    tick

    /**
     * 先用**程序**判这张照片是不是今天拍的，通过后才交给 API 判内容。
     *
     * 分工：
     *   · 时间 / 日期 —— 程序读 EXIF 或 MediaStore 自己算（API 看不到、也不该看）
     *   · 画面里有没有戴着 —— API 做内容识别
     * 时间不对就直接拦下，一个 token 都不花。
     */
    fun applyVerdict(uri: Uri) {
        status = null
        okColor = false

        val timeCheck = com.local.bambi.lock.PhotoTime.check(ctx, uri, cameraFile)
        when (timeCheck) {
            is com.local.bambi.lock.PhotoTime.Check.Ok -> Unit
            is com.local.bambi.lock.PhotoTime.Check.WrongDay -> {
                status = ctx.getString(
                    R.string.v_time_wrong_day,
                    com.local.bambi.lock.PhotoTime.format(timeCheck.shotAt),
                )
                return
            }
            is com.local.bambi.lock.PhotoTime.Check.TooOld -> {
                status = ctx.getString(
                    R.string.v_time_too_old,
                    com.local.bambi.lock.PhotoTime.format(timeCheck.shotAt),
                )
                return
            }
            com.local.bambi.lock.PhotoTime.Check.Unknown -> {
                status = ctx.getString(R.string.v_time_unknown)
                return
            }
        }

        busy = true
        // 先缓存一份原图副本（相册里的原图完全不动）。判定通过就留档，没过就删。
        val pendingFile = com.local.bambi.lock.LockGallery.cachePending(ctx, uri)

        scope.launch {
            val outcome = runCatching {
                val bytes = withContext(Dispatchers.IO) { LockVerify.loadJpeg(ctx, uri) }
                LockVerify.verify(ctx, bytes).getOrThrow()
            }
            outcome.fold(
                onSuccess = { v ->
                    if (v.ok) {
                        // 先记"今天该听的那一天"通过；如果有 pending 那天，也一并记上
                        LockVerify.todayTarget(ctx)?.let { (planId, round, day) ->
                            LockVerify.markPassed(ctx, planId, round, day)
                        }
                        LockVerify.pending(ctx)?.let { p ->
                            LockVerify.markPassed(ctx, p.planId, p.round, p.day)
                        }
                        // 留档：把这次的照片存进展览柜（不影响打卡结果）
                        val shotAtMs = (timeCheck as? com.local.bambi.lock.PhotoTime.Check.Ok)?.shotAt ?: 0L
                        withContext(Dispatchers.IO) {
                            LockVerify.pending(ctx)?.let { pp ->
                                com.local.bambi.lock.LockGallery.keep(
                                    ctx, pendingFile, uri, pp.planId, pp.round, pp.day, shotAtMs,
                                )
                            } ?: run {
                                // 没有 pending（直接补今天的卡）时，按今天该听的那天记
                                LockVerify.todayTarget(ctx)?.let { (pid, rd, dy) ->
                                    com.local.bambi.lock.LockGallery.keep(
                                        ctx, pendingFile, uri, pid, rd, dy, shotAtMs,
                                    )
                                }
                            }
                        }
                        val completed = LockVerify.completePending(ctx)
                        okColor = true
                        status = if (completed) {
                            val base = ctx.getString(R.string.v_pass_done)
                            val term = com.local.bambi.immersive.LockTerm
                            when {
                                // 锁定期里“打卡成功”不等于解锁：把放行码/解除码直接告诉用户
                                term.active && term.codeReady ->
                                    base + "\n" + ctx.getString(R.string.v_pass_term_code, term.code)
                                term.active && term.dailyCodeReady ->
                                    base + "\n" + ctx.getString(R.string.v_pass_daily_code, term.dailyCode)
                                else -> base
                            }
                        } else ctx.getString(R.string.v_pass_reason, v.reason)
                        onChanged()
                    } else {
                        okColor = false
                        // 没通过：清掉这次缓存的副本
                        com.local.bambi.lock.LockGallery.dropPending(pendingFile)
                        status = (if (v.uncertain) ctx.getString(R.string.v_unclear) else ctx.getString(R.string.v_fail)) + v.reason
                    }
                },
                onFailure = { e ->
                    okColor = false
                    // 请求失败/超时也不能把这次的原图副本留在 cacheDir/lock-pending。
                    com.local.bambi.lock.LockGallery.dropPending(pendingFile)
                    // API 报错 ≠ 没戴：不判失败，只提示重试
                    status = ctx.getString(R.string.v_service_down, e.message ?: ctx.getString(R.string.v_unknown_error))
                },
            )
            busy = false
            pending = LockVerify.pending(ctx)
            passed = LockVerify.todayPassed(ctx)
        }
    }

    val pickImage = rememberLauncherForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri ->
        // 相册选图：cameraFile 不能参与判定（那个文件是上一次拍照留下的）
        if (uri != null) {
            cameraFile = null
            applyVerdict(uri)
        }
    }

    val takePicture = rememberLauncherForActivityResult(
        ActivityResultContracts.TakePicture()
    ) { success ->
        val uri = cameraUri
        if (success && uri != null) applyVerdict(uri)
        else if (!busy) status = ctx.getString(R.string.v_cancelled)
    }

    fun launchCamera() {
        val file = File(ctx.cacheDir, "lock-verify-${System.currentTimeMillis()}.jpg")
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", file)
        cameraUri = uri
        cameraFile = file
        takePicture.launch(uri)
    }

    val askCamera = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) launchCamera() else status = ctx.getString(R.string.v_no_camera)
    }

    val cs = MaterialTheme.colorScheme
    val pendingNow = pending
    val activeStatus = passed || pendingNow != null
    val statusLabel = when {
        passed -> stringResource(R.string.v_today_pass)
        pendingNow != null -> stringResource(R.string.v_pending)
        else -> stringResource(R.string.v_unverified)
    }
    val statusBackground = if (activeStatus) cs.primaryContainer else cs.surfaceVariant
    val statusColor = if (activeStatus) cs.onPrimaryContainer else cs.onSurfaceVariant
    val description = when {
        pendingNow != null -> stringResource(R.string.v_pending_note, pendingNow.day)
        passed -> stringResource(R.string.v_done_today)
        else -> stringResource(R.string.v_not_yet)
    }
    val actionsEnabled = !busy && judgeReady

    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(cs.surface).padding(18.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            LockEmblemBadge(44.dp, 24.dp)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        stringResource(R.string.v_title),
                        style = MaterialTheme.typography.titleSmall.copy(
                            fontSize = 16.sp,
                            lineHeight = 23.sp,
                            fontWeight = FontWeight.SemiBold,
                        ),
                        color = cs.onSurface,
                    )
                    Spacer(Modifier.width(8.dp))
                    Row(
                        Modifier.clip(RoundedCornerShape(999.dp)).background(statusBackground)
                            .padding(horizontal = 9.dp, vertical = 3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (passed) {
                            Icon(
                                painterResource(R.drawable.ic_lock_v2_verified),
                                contentDescription = null,
                                tint = statusColor,
                                modifier = Modifier.size(13.dp),
                            )
                            Spacer(Modifier.width(4.dp))
                        }
                        Text(
                            statusLabel,
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontSize = 12.sp,
                                lineHeight = 16.sp,
                                fontWeight = FontWeight.SemiBold,
                            ),
                            color = statusColor,
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        Text(
            description,
            style = MaterialTheme.typography.bodySmall.copy(fontSize = 14.sp, lineHeight = 21.sp),
            color = cs.onSurfaceVariant,
        )

        if (apiReady) {
            Spacer(Modifier.height(10.dp))
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                    .background(if (localReady) cs.surfaceVariant else cs.errorContainer)
                    .padding(10.dp),
                verticalAlignment = Alignment.Top,
            ) {
                Icon(
                    Icons.Filled.Info,
                    contentDescription = null,
                    tint = if (localReady) cs.onSurfaceVariant else cs.onErrorContainer,
                    modifier = Modifier.padding(top = 2.dp).size(16.dp),
                )
                Spacer(Modifier.width(7.dp))
                Text(
                    stringResource(if (localReady) R.string.v_api_second_check else R.string.v_api_fallback),
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp, lineHeight = 19.sp),
                    color = if (localReady) cs.onSurfaceVariant else cs.onErrorContainer,
                )
            }
        }

        if (!judgeReady) {
            Spacer(Modifier.height(10.dp))
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(cs.errorContainer)
                    .padding(10.dp),
                verticalAlignment = Alignment.Top,
            ) {
                Icon(
                    Icons.Filled.Info,
                    contentDescription = null,
                    tint = cs.onErrorContainer,
                    modifier = Modifier.padding(top = 2.dp).size(16.dp),
                )
                Spacer(Modifier.width(7.dp))
                Text(
                    stringResource(R.string.v_no_judge),
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp, lineHeight = 19.sp),
                    color = cs.onErrorContainer,
                )
            }
        }

        Spacer(Modifier.height(16.dp))
        Button(
            onClick = { askCamera.launch(android.Manifest.permission.CAMERA) },
            enabled = actionsEnabled,
            modifier = Modifier.fillMaxWidth().height(50.dp),
            shape = RoundedCornerShape(999.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = cs.primary,
                contentColor = cs.onPrimary,
                disabledContainerColor = cs.surfaceVariant,
                disabledContentColor = cs.onSurfaceVariant.copy(alpha = 0.55f),
            ),
            contentPadding = PaddingValues(0.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (busy) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        color = cs.onSurfaceVariant,
                        strokeWidth = 2.dp,
                    )
                } else {
                    Icon(
                        painterResource(R.drawable.ic_lock_v2_camera),
                        contentDescription = null,
                        modifier = Modifier.size(20.dp),
                    )
                }
                Text(
                    stringResource(if (busy) R.string.v_checking else R.string.v_take_photo),
                    style = MaterialTheme.typography.labelLarge.copy(
                        fontSize = 14.sp,
                        lineHeight = 18.sp,
                        fontWeight = FontWeight.SemiBold,
                    ),
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        Box(
            Modifier.fillMaxWidth().height(48.dp).clip(RoundedCornerShape(999.dp))
                .border(1.dp, cs.outlineVariant, RoundedCornerShape(999.dp))
                .clickable(enabled = actionsEnabled, role = Role.Button) { pickImage.launch("image/*") },
            contentAlignment = Alignment.Center,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    painterResource(R.drawable.ic_lock_v2_gallery),
                    contentDescription = null,
                    tint = if (actionsEnabled) cs.onSurface else cs.onSurfaceVariant.copy(alpha = 0.5f),
                    modifier = Modifier.size(20.dp),
                )
                Text(
                    stringResource(R.string.v_pick_gallery),
                    style = MaterialTheme.typography.labelLarge.copy(fontSize = 14.sp, lineHeight = 18.sp),
                    color = if (actionsEnabled) cs.onSurface else cs.onSurfaceVariant.copy(alpha = 0.5f),
                )
            }
        }

        val message = status
        if (message != null) {
            Spacer(Modifier.height(12.dp))
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
                    .background(if (okColor) cs.primaryContainer else cs.errorContainer)
                    .padding(12.dp),
                verticalAlignment = Alignment.Top,
            ) {
                if (okColor) {
                    Icon(
                        painterResource(R.drawable.ic_lock_v2_verified),
                        contentDescription = null,
                        tint = cs.onPrimaryContainer,
                        modifier = Modifier.padding(top = 2.dp).size(18.dp),
                    )
                } else {
                    Icon(
                        Icons.Filled.Info,
                        contentDescription = null,
                        tint = cs.onErrorContainer,
                        modifier = Modifier.padding(top = 2.dp).size(18.dp),
                    )
                }
                Spacer(Modifier.width(8.dp))
                Text(
                    message,
                    style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp, lineHeight = 21.sp),
                    color = if (okColor) cs.onPrimaryContainer else cs.onErrorContainer,
                )
            }
        }
    }
}

/** 给别处（例如计划页）判断要不要提示"还差戴锁验证"。 */
fun lockVerifyGateActive(ctx: Context): Boolean =
    (ctx.applicationContext as? BambiApp)?.let { LockVerify.requiredForCheckin(ctx) } ?: false
