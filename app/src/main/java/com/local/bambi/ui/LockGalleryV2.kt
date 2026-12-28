package com.local.bambi.ui

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import com.local.bambi.R
import com.local.bambi.lock.LockGallery
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/*
 * 锁 · 展览柜（v2）。
 *
 * 只重做展示层：沿用 LockGallery 的留档、缩略图、查看、导出、删除数据逻辑。
 * 色面关系与计划 / 设置 / 论坛一致：页面腮红底，展览柜是一张白色圆角卡，
 * 照片格子才是视觉主角；空态使用新的风格化空画廊插画。
 */
@Composable
fun LockGallerySectionV2(
    planId: String,
    round: Int,
    totalDays: Int,
    passedDays: Set<Int>,
    version: Int,
    onChanged: () -> Unit,
) {
    val ctx = LocalContext.current
    val cs = MaterialTheme.colorScheme
    val shots = remember(version, planId, round) { LockGallery.forRound(ctx, planId, round) }
    val archived = remember(version) { LockGallery.archived(ctx) }
    // 同一天可能验证通过多次：按天分组，格子显示最新一张 + 张数角标，点开可翻看当天全部照片。
    val byDay = remember(shots) { shots.groupBy { it.day } }
    var viewingShots by remember { mutableStateOf<List<LockGallery.Shot>>(emptyList()) }
    var viewingIndex by remember { mutableIntStateOf(0) }
    var exportChoice by remember { mutableStateOf<LockGallery.Shot?>(null) }
    var confirmDelete by remember { mutableStateOf<LockGallery.Shot?>(null) }

    // 旧数据兜底：已经进入新一轮、但上一轮及更早的照片还没归档的，开展览柜时自动补归档，
    // 这样老照片不会因为 round 变了就再也看不到。
    LaunchedEffect(planId, round) {
        val moved = withContext(Dispatchers.IO) {
            runCatching { LockGallery.archiveRoundsBefore(ctx, planId, round) }.getOrDefault(0)
        }
        if (moved > 0) onChanged()
    }

    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(cs.surface).padding(18.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(R.string.gl_title),
                style = MaterialTheme.typography.titleSmall.copy(
                    fontSize = 16.sp,
                    lineHeight = 23.sp,
                    fontWeight = FontWeight.SemiBold,
                ),
                color = cs.onSurface,
                modifier = Modifier.weight(1f),
            )
            Box(
                Modifier.clip(RoundedCornerShape(999.dp)).background(cs.primaryContainer)
                    .padding(horizontal = 10.dp, vertical = 4.dp),
            ) {
                Text(
                    stringResource(R.string.gl_count, shots.size, totalDays),
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontSize = 12.sp,
                        lineHeight = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                    ),
                    color = cs.onPrimaryContainer,
                )
            }
        }
        Spacer(Modifier.height(4.dp))
        Text(
            stringResource(R.string.gl_used, glSize(LockGallery.usedBytes(ctx))),
            style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp, lineHeight = 16.sp),
            color = cs.onSurfaceVariant,
        )
        Spacer(Modifier.height(14.dp))

        if (shots.isEmpty() && archived.isEmpty()) {
            Column(
                Modifier.fillMaxWidth().padding(vertical = 6.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Image(
                    painter = painterResource(R.drawable.lock_v2_empty_gallery),
                    contentDescription = null,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.size(168.dp),
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    stringResource(R.string.gl_empty),
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 14.sp, lineHeight = 21.sp),
                    color = cs.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(horizontal = 8.dp),
                )
            }
        } else {
            val days = (1..totalDays.coerceAtLeast(1)).toList()
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                days.chunked(3).forEach { rowDays ->
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        rowDays.forEach { day ->
                            val dayShots = byDay[day].orEmpty()
                            GalleryCellV2(
                                day = day,
                                shots = dayShots,
                                hadCheckin = day in passedDays,
                                onClick = {
                                    if (dayShots.isNotEmpty()) {
                                        viewingShots = dayShots
                                        viewingIndex = 0
                                    }
                                },
                                modifier = Modifier.weight(1f),
                            )
                        }
                        repeat(3 - rowDays.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }

            if (archived.isNotEmpty()) {
                Spacer(Modifier.height(16.dp))
                Text(
                    stringResource(R.string.gl_archived),
                    style = MaterialTheme.typography.titleSmall.copy(
                        fontSize = 16.sp,
                        lineHeight = 23.sp,
                        fontWeight = FontWeight.SemiBold,
                    ),
                    color = cs.onSurface,
                )
                archived.entries.forEach { (batch, list) ->
                    Spacer(Modifier.height(8.dp))
                    val rounds = list.map { it.round }.distinct()
                    Text(
                        if (rounds.size == 1) {
                            stringResource(R.string.gl_archive_batch_round, rounds.first(), batch, list.size)
                        } else {
                            stringResource(R.string.gl_archive_batch, batch, list.size)
                        },
                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 13.sp, lineHeight = 18.sp),
                        color = cs.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(6.dp))
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        list.chunked(4).forEach { rowShots ->
                            Row(
                                Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                rowShots.forEach { shot ->
                                    ArchiveCellV2(
                                        shot = shot,
                                        onClick = { viewingShots = listOf(shot); viewingIndex = 0 },
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                                repeat(4 - rowShots.size) { Spacer(Modifier.weight(1f)) }
                            }
                        }
                    }
                }
            }
        }
    }

    val viewingShot = viewingShots.getOrNull(viewingIndex)
    if (viewingShot != null) {
        val shot = viewingShot
        val multiple = viewingShots.size > 1
        BambiDialog(
            title = stringResource(R.string.gl_view_title, shot.day, formatShotTime(shot.shotAt)) +
                if (multiple) " · ${viewingIndex + 1}/${viewingShots.size}" else "",
            onDismissRequest = { viewingShots = emptyList() },
            content = {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    val bmp = remember(shot.file) { LockGallery.fullImage(ctx, shot) }
                    Box(
                        Modifier.fillMaxWidth().height(260.dp).clip(RoundedCornerShape(14.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (bmp != null) {
                            Image(
                                bitmap = bmp.asImageBitmap(),
                                contentDescription = "DAY ${shot.day}",
                                contentScale = ContentScale.Fit,
                                modifier = Modifier.fillMaxSize(),
                            )
                        } else {
                            Icon(
                                painterResource(R.drawable.ic_lock_v2_verified),
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f),
                                modifier = Modifier.size(32.dp),
                            )
                        }
                    }
                    if (multiple) {
                        Row(
                            Modifier.fillMaxWidth().padding(top = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            TextButton(
                                onClick = { if (viewingIndex > 0) viewingIndex-- },
                                enabled = viewingIndex > 0,
                            ) { Text(stringResource(R.string.gl_prev)) }
                            Text(
                                stringResource(R.string.gl_photo_index, viewingIndex + 1, viewingShots.size),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            TextButton(
                                onClick = { if (viewingIndex < viewingShots.lastIndex) viewingIndex++ },
                                enabled = viewingIndex < viewingShots.lastIndex,
                            ) { Text(stringResource(R.string.gl_next)) }
                        }
                    }
                    Spacer(Modifier.height(2.dp))
                    TextButton(onClick = { viewingShots = emptyList(); exportChoice = shot }) {
                        Text(stringResource(R.string.gl_share))
                    }
                }
            },
            actions = {
                BambiDialogPrimaryButton(stringResource(R.string.imp_ok), onClick = { viewingShots = emptyList() })
                Spacer(Modifier.height(4.dp))
                BambiDialogSecondaryButton(
                    stringResource(R.string.imp_delete),
                    onClick = { confirmDelete = shot },
                    tint = MaterialTheme.colorScheme.error,
                )
            },
        )
    }

    exportChoice?.let { shot ->
        BambiDialog(
            title = stringResource(R.string.gl_share_title),
            onDismissRequest = { exportChoice = null },
            content = {
                Text(
                    stringResource(R.string.gl_share_body),
                    style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp, lineHeight = 22.sp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            },
            actions = {
                // 更隐私友好的选项成为主操作；两种导出都保留，原有行为不变。
                BambiDialogPrimaryButton(stringResource(R.string.gl_share_strip), onClick = {
                    exportChoice = null
                    shareExported(ctx, shot, stripMetadata = true)
                })
                Spacer(Modifier.height(4.dp))
                BambiDialogSecondaryButton(stringResource(R.string.gl_share_keep), onClick = {
                    exportChoice = null
                    shareExported(ctx, shot, stripMetadata = false)
                })
                BambiDialogSecondaryButton(stringResource(R.string.imp_cancel), onClick = { exportChoice = null })
            },
        )
    }

    confirmDelete?.let { shot ->
        BambiDialog(
            title = stringResource(R.string.gl_del_title),
            onDismissRequest = { confirmDelete = null },
            content = {
                Text(
                    stringResource(R.string.gl_del_body),
                    style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp, lineHeight = 22.sp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            },
            actions = {
                BambiDialogPrimaryButton(stringResource(R.string.imp_delete), destructive = true, onClick = {
                    LockGallery.delete(ctx, shot)
                    confirmDelete = null
                    val remaining = viewingShots.filter { it.file != shot.file }
                    viewingShots = remaining
                    viewingIndex = viewingIndex.coerceIn(0, (remaining.size - 1).coerceAtLeast(0))
                    onChanged()
                })
                Spacer(Modifier.height(4.dp))
                BambiDialogSecondaryButton(stringResource(R.string.imp_cancel), onClick = { confirmDelete = null })
            },
        )
    }
}

@Composable
private fun GalleryCellV2(
    day: Int,
    shots: List<LockGallery.Shot>,
    hadCheckin: Boolean,
    onClick: () -> Unit,
    modifier: Modifier,
) {
    val ctx = LocalContext.current
    val cs = MaterialTheme.colorScheme
    val shot = shots.firstOrNull()
    Box(
        modifier.aspectRatio(1f).clip(RoundedCornerShape(14.dp))
            .background(if (shot != null) cs.surfaceVariant else cs.surfaceVariant.copy(alpha = 0.55f))
            .clickable(enabled = shot != null, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        if (shot != null) {
            val bmp = remember(shot.file) { LockGallery.thumbnail(ctx, shot) }
            if (bmp != null) {
                Image(
                    bitmap = bmp.asImageBitmap(),
                    contentDescription = "DAY $day",
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            }
            Box(
                Modifier.align(Alignment.BottomStart).padding(6.dp).clip(RoundedCornerShape(6.dp))
                    .background(cs.scrim.copy(alpha = 0.72f)).padding(horizontal = 6.dp, vertical = 2.dp),
            ) {
                Text(
                    "DAY $day",
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontSize = 12.sp,
                        lineHeight = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                    ),
                    color = Color.White,
                )
            }
            if (shots.size > 1) {
                Box(
                    Modifier.align(Alignment.TopEnd).padding(6.dp).clip(RoundedCornerShape(6.dp))
                        .background(cs.scrim.copy(alpha = 0.72f)).padding(horizontal = 6.dp, vertical = 2.dp),
                ) {
                    Text(
                        stringResource(R.string.gl_photos_count, shots.size),
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontSize = 11.sp,
                            lineHeight = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                        ),
                        color = Color.White,
                    )
                }
            }
        } else {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    "DAY $day",
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp, lineHeight = 16.sp),
                    color = cs.onSurfaceVariant.copy(alpha = 0.68f),
                )
                if (hadCheckin) {
                    Spacer(Modifier.height(4.dp))
                    Icon(
                        painterResource(R.drawable.ic_lock_v2_verified),
                        contentDescription = null,
                        tint = cs.primary.copy(alpha = 0.55f),
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun ArchiveCellV2(shot: LockGallery.Shot, onClick: () -> Unit, modifier: Modifier) {
    val ctx = LocalContext.current
    val cs = MaterialTheme.colorScheme
    Box(
        modifier.aspectRatio(1f).clip(RoundedCornerShape(12.dp)).background(cs.surfaceVariant)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        val bmp = remember(shot.file) { LockGallery.thumbnail(ctx, shot) }
        if (bmp != null) {
            Image(
                bitmap = bmp.asImageBitmap(),
                contentDescription = "DAY ${shot.day}",
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        }
        Box(
            Modifier.align(Alignment.BottomStart).padding(4.dp).clip(RoundedCornerShape(5.dp))
                .background(cs.scrim.copy(alpha = 0.72f)).padding(horizontal = 5.dp, vertical = 1.dp),
        ) {
            Text(
                "DAY ${shot.day}",
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp, lineHeight = 16.sp),
                color = Color.White,
            )
        }
    }
}

private fun formatShotTime(ms: Long): String =
    SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(ms))

private fun shareExported(ctx: Context, shot: LockGallery.Shot, stripMetadata: Boolean) {
    val file = LockGallery.exportForShare(ctx, shot, stripMetadata)
    if (file == null) {
        Toast.makeText(ctx, R.string.gl_export_failed, Toast.LENGTH_SHORT).show()
        return
    }
    runCatching {
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", file)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = com.local.bambi.lock.LockPhotoExport.formatOf(file).mimeType
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newRawUri("photo", uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        ctx.startActivity(Intent.createChooser(send, ctx.getString(R.string.gl_share_title)))
    }.onFailure {
        Toast.makeText(ctx, R.string.gl_export_failed, Toast.LENGTH_SHORT).show()
    }
}

private fun glSize(bytes: Long): String = when {
    bytes >= 1024L * 1024 * 1024 -> String.format("%.2f GB", bytes / 1024.0 / 1024 / 1024)
    bytes >= 1024L * 1024 -> String.format("%.1f MB", bytes / 1024.0 / 1024)
    bytes >= 1024 -> String.format("%.0f KB", bytes / 1024.0)
    else -> "$bytes B"
}
