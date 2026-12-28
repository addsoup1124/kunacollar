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
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import com.local.bambi.R
import com.local.bambi.lock.LockGallery
import java.text.SimpleDateFormat
import java.util.Locale

/**
 * 「展览柜」：锁打卡的照片墙。
 *
 *   ┌──────────────────────────────────┐
 *   │ 本轮                    7/20      │
 *   │ 连续 3 天 · 占用 1.2 MB           │
 *   ├────────┬────────┬────────┤
 *   │  DAY 1 │  DAY 2 │  DAY 3 │
 *   │ [照片]  │ [照片]  │ [照片]  │
 *   │ 11-21  │ 11-22  │ 11-23  │
 *   ├────────┼────────┼────────┤
 *   │  DAY 4 │  DAY 5 │  DAY 6 │
 *   │ [照片]  │ [空格]  │ [空格]  │
 *   └────────┴────────┴────────┘
 *
 * 点一格看大图，大图里可以删掉这一张。归档区（重置进度前的）单独一栏。
 */
@Composable
fun LockGallerySection(
    planId: String,
    round: Int,
    totalDays: Int,
    passedDays: Set<Int>,
    version: Int,
    onChanged: () -> Unit,
) {
    val ctx = LocalContext.current
    val shots = remember(version, planId, round) { LockGallery.forRound(ctx, planId, round) }
    val archived = remember(version) { LockGallery.archived(ctx) }
    val byDay = remember(shots) { shots.associateBy { it.day } }
    var viewing by remember { mutableStateOf<LockGallery.Shot?>(null) }
    var exportChoice by remember { mutableStateOf<LockGallery.Shot?>(null) }
    var confirmDelete by remember { mutableStateOf<LockGallery.Shot?>(null) }

    Column(Modifier.fillMaxWidth()) {
        // 头部统计
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(R.string.gl_title),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
            )
            Spacer(Modifier.weight(1f))
            Text(
                stringResource(R.string.gl_count, shots.size, totalDays),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.height(2.dp))
        Text(
            stringResource(R.string.gl_used, glSize(LockGallery.usedBytes(ctx))),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(10.dp))

        // 网格：天数从 1 排到 totalDays
        val days = (1..totalDays.coerceAtLeast(1)).toList()
        LazyVerticalGrid(
            columns = GridCells.Fixed(3),
            modifier = Modifier.fillMaxWidth().height(gridHeight(days.size)),
            userScrollEnabled = false,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(days, key = { it }) { d ->
                val shot = byDay[d]
                GalleryCell(
                    day = d,
                    shot = shot,
                    hadCheckin = d in passedDays,
                    onClick = { shot?.let { viewing = it } },
                )
            }
        }

        // 归档区
        if (archived.isNotEmpty()) {
            Spacer(Modifier.height(16.dp))
            Text(
                stringResource(R.string.gl_archived),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
            )
            Spacer(Modifier.height(4.dp))
            archived.entries.forEach { (batch, list) ->
                Text(
                    stringResource(R.string.gl_archive_batch, batch, list.size),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 4.dp),
                )
                LazyVerticalGrid(
                    columns = GridCells.Fixed(4),
                    modifier = Modifier.fillMaxWidth().height(gridHeight(list.size, cell = 78.dp, perRow = 4)),
                    userScrollEnabled = false,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    items(list, key = { it.file }) { s ->
                        Box(
                            Modifier
                                .aspectRatio(1f)
                                .clip(RoundedCornerShape(10.dp))
                                .background(MaterialTheme.colorScheme.surfaceVariant)
                                .clickable { viewing = s },
                        ) {
                            val bmp = remember(s.file) { LockGallery.thumbnail(ctx, s) }
                            if (bmp != null) {
                                Image(
                                    bitmap = bmp.asImageBitmap(),
                                    contentDescription = "DAY ${s.day}",
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize(),
                                )
                            }
                        }
                    }
                }
            }
        }

        // 空状态
        if (shots.isEmpty() && archived.isEmpty()) {
            Spacer(Modifier.height(10.dp))
            Text(
                stringResource(R.string.gl_empty),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.outline,
            )
        }
    }

    // ---- 大图 ----
    viewing?.let { s ->
        BambiDialog(
            title = stringResource(
                R.string.gl_view_title,
                s.day,
                SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(java.util.Date(s.shotAt)),
            ),
            onDismissRequest = { viewing = null },
            content = {
                val bmp = remember(s.file) { LockGallery.fullImage(ctx, s) }
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .height(420.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant),
                    ) {
                        if (bmp != null) {
                            Image(
                                bitmap = bmp.asImageBitmap(),
                                contentDescription = "DAY ${s.day}",
                                contentScale = ContentScale.Fit,
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                    }
                    TextButton(onClick = { viewing = null; exportChoice = s }) {
                        Text(stringResource(R.string.gl_share))
                    }
                }
            },
            actions = { _ ->
                BambiDialogPrimaryButton(stringResource(R.string.imp_ok), onClick = { viewing = null })
                Spacer(Modifier.height(4.dp))
                BambiDialogSecondaryButton(
                    stringResource(R.string.imp_delete),
                    onClick = { confirmDelete = s },
                    tint = MaterialTheme.colorScheme.error,
                )
            },
        )
    }

    // ---- 分享 / 导出：保留原始 EXIF 或移除敏感元数据（仅生成缓存副本，归档原图不动）----
    exportChoice?.let { s ->
        BambiDialog(
            title = stringResource(R.string.gl_share_title),
            onDismissRequest = { exportChoice = null },
            content = {
                Text(
                    stringResource(R.string.gl_share_body),
                    fontSize = 13.sp,
                    lineHeight = 21.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            },
            actions = { _ ->
                BambiDialogPrimaryButton(stringResource(R.string.gl_share_keep), onClick = {
                    exportChoice = null
                    shareExported(ctx, s, stripMetadata = false)
                })
                Spacer(Modifier.height(4.dp))
                BambiDialogSecondaryButton(
                    stringResource(R.string.gl_share_strip),
                    onClick = {
                        exportChoice = null
                        shareExported(ctx, s, stripMetadata = true)
                    },
                    tint = MaterialTheme.colorScheme.primary,
                )
                BambiDialogSecondaryButton(stringResource(R.string.imp_cancel), onClick = { exportChoice = null })
            },
        )
    }

    // ---- 删单张 ----
    confirmDelete?.let { s ->
        BambiDialog(
            title = stringResource(R.string.gl_del_title),
            onDismissRequest = { confirmDelete = null },
            content = {
                Text(
                    stringResource(R.string.gl_del_body),
                    fontSize = 13.sp,
                    lineHeight = 21.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            },
            actions = { _ ->
                BambiDialogPrimaryButton(stringResource(R.string.imp_delete), destructive = true, onClick = {
                    LockGallery.delete(ctx, s)
                    confirmDelete = null
                    viewing = null
                    onChanged()
                })
                Spacer(Modifier.height(4.dp))
                BambiDialogSecondaryButton(stringResource(R.string.imp_cancel), onClick = { confirmDelete = null })
            },
        )
    }
}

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

/** 一格：有照片显示照片，没有就按有没有打过卡显示不同占位。 */
@Composable
private fun GalleryCell(
    day: Int,
    shot: LockGallery.Shot?,
    hadCheckin: Boolean,
    onClick: () -> Unit,
) {
    val ctx = LocalContext.current
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(enabled = shot != null) { onClick() },
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .clip(RoundedCornerShape(12.dp))
                .background(
                    if (shot != null) MaterialTheme.colorScheme.surfaceVariant
                    else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
                ),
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
            } else {
                Text(
                    if (hadCheckin) "—" else "·",
                    fontSize = 18.sp,
                    color = MaterialTheme.colorScheme.outline,
                )
            }
        }
        Spacer(Modifier.height(3.dp))
        Text(
            "DAY $day",
            fontSize = 10.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.fillMaxWidth(),
        )
        if (shot != null) {
            Text(
                SimpleDateFormat("MM-dd", Locale.getDefault()).format(java.util.Date(shot.shotAt)),
                fontSize = 9.sp,
                textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.outline,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

/** 网格高度：3 列、每格约 118dp 高（图 + 两行字），按行数算总高。 */
/** 网格总高：3 列、每格 [cell] + 8dp 行距，按行数算（LazyVerticalGrid 必须有确定高度）。 */
private fun gridHeight(count: Int, cell: androidx.compose.ui.unit.Dp = 118.dp, perRow: Int = 3) =
    cell * ((count + perRow - 1) / perRow).coerceAtLeast(1) + 8.dp * (((count + perRow - 1) / perRow) - 1).coerceAtLeast(0)

private fun glSize(bytes: Long): String = when {
    bytes >= 1024L * 1024 * 1024 -> String.format("%.2f GB", bytes / 1024.0 / 1024 / 1024)
    bytes >= 1024L * 1024 -> String.format("%.1f MB", bytes / 1024.0 / 1024)
    bytes >= 1024 -> String.format("%.0f KB", bytes / 1024.0)
    else -> "$bytes B"
}
