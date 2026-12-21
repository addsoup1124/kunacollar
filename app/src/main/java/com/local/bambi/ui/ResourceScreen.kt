package com.local.bambi.ui

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.local.bambi.R
import com.local.bambi.immersive.Uniform
import com.local.bambi.net.AudioStore
import com.local.bambi.net.ImportDiag
import com.local.bambi.net.PackImporter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 资源管理（§12.34 / 规格 `docs/导入与资源管理-UI设计需求.md` §3.1）。
 *
 * 一页两段，不做 tab：音频包在上、壁纸包在下 —— 做成两个 tab 的话，
 * 玩家很可能永远看不到「壁纸包」这一段，而手机制服又依赖它。
 *
 * 硬性：同一屏只有一个实心主按钮。音频包没装时主按钮在音频区；
 * 装了之后主按钮让给壁纸区（壁纸没装时）。
 */
@Composable
fun ResourcePage(
    version: Int,
    importEnabled: Boolean,
    onOpenAudioImport: (() -> Unit)?,
    onEditPlan: (String) -> Unit,
    onChanged: () -> Unit,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()

    val imported = remember(version) { runCatching { PackImporter.list(ctx) }.getOrDefault(emptyList()) }
    val bundled = AudioStore.hasBundled
    val wallCount = remember(version) { Uniform.installedWallpaperCount(ctx) }
    val builtinWalls = remember(version) { Uniform.builtinWallpaperCount(ctx) }
    val wallBytes = remember(version) { Uniform.installedWallpaperBytes(ctx) }
    val wallPacks = remember(version) { runCatching { PackImporter.listWallPacks(ctx) }.getOrDefault(emptyList()) }
    // 导入按钮的主/次样式只由「有没有安装过壁纸」决定，不随某个包的启用开关变色。
    val hasInstalledWalls = wallPacks.isNotEmpty() || wallCount > 0 || builtinWalls > 0

    // ---- 壁纸包导入状态 ----
    var wallPicking by remember { mutableStateOf(false) }
    var wallBusy by remember { mutableStateOf(false) }
    var wallDone by remember { mutableStateOf(0) }
    var wallTotal by remember { mutableStateOf(0) }
    var wallMessage by remember { mutableStateOf<String?>(null) }
    // 选中的是零散图片（一张/多张）时先停下来，弹「加入哪个壁纸包 / 新建」的选择框。
    var wallPendingImages by remember { mutableStateOf<List<Uri>>(emptyList()) }
    var wallNewPackName by remember { mutableStateOf("") }

    val main = Handler(Looper.getMainLooper())

    fun runWallImport(uri: Uri) {
        // 单张图片不是 zip（GetContent 回退入口可能走进来）：改成选包弹窗。
        if (PackImporter.isWallpaperImageUri(ctx, uri)) {
            wallPendingImages = listOf(uri)
            wallNewPackName = ""
            return
        }
        wallBusy = true
        wallDone = 0
        wallTotal = 0
        wallMessage = null
        val sourceName = runCatching {
            PackImporter.displayName(ctx, uri) ?: uri.lastPathSegment ?: "input"
        }.getOrDefault("input")
        scope.launch {
            val outcome = runCatching {
                withContext(Dispatchers.IO) {
                    // 老版本按原名存的图先迁移成内容寻址（同内容自动合并），只做一次，失败不影响使用
                    runCatching { PackImporter.migrateWallpapersToHashed(ctx) }
                    PackImporter.importWallpapers(
                        ctx, uri,
                        onProgress = { _, d, n ->
                            main.post { wallDone = d; wallTotal = n }
                        },
                    )
                }
            }
            wallBusy = false
            val res = outcome.getOrElse { t ->
                val brief = "${t.javaClass.simpleName}: ${t.message ?: ""}"
                ImportDiag.failed(ctx, "uniform", sourceName, "wall", brief, t)
                wallMessage = ctx.getString(R.string.imp_err_unexpected, brief.take(300))
                return@launch
            }
            if (res.ok) {
                ImportDiag.succeeded(
                    ctx, "uniform", sourceName,
                    "copied=${res.copied} skipped=${res.skipped} failed=${res.failed} " +
                        "removed=${res.removed} bytes=${res.bytes} pack=${res.packKey}",
                )
            } else {
                ImportDiag.failed(
                    ctx, "uniform", sourceName, "wall",
                    res.error ?: "wall import failed (no message)",
                )
            }
            // 成功不额外提示：上面那一行「已安装 · N 张 · X MB」本身就是结果，
            // 再报「新增几张 / 跳过几张重复」是给开发者看的，玩家不需要（2026-12-13 用户定）。
            wallMessage = if (res.ok) null else (res.error ?: ctx.getString(R.string.imp_error))
            if (res.ok) onChanged()
        }
    }

    fun runWallImageImport(uris: List<Uri>, packKey: String?, packName: String?) {
        wallBusy = true
        wallDone = 0
        wallTotal = uris.size
        wallMessage = null
        val sourceName = runCatching {
            if (uris.size == 1) {
                PackImporter.displayName(ctx, uris[0]) ?: uris[0].lastPathSegment ?: "input"
            } else {
                "${uris.size} images"
            }
        }.getOrDefault("input")
        scope.launch {
            val outcome = runCatching {
                withContext(Dispatchers.IO) {
                    PackImporter.importWallpaperImages(ctx, uris, packKey, packName)
                }
            }
            wallBusy = false
            val res = outcome.getOrElse { t ->
                val brief = "${t.javaClass.simpleName}: ${t.message ?: ""}"
                ImportDiag.failed(ctx, "uniform", sourceName, "wall", brief, t)
                wallMessage = ctx.getString(R.string.imp_err_unexpected, brief.take(300))
                return@launch
            }
            if (res.ok) {
                ImportDiag.succeeded(
                    ctx, "uniform", sourceName,
                    "images=${uris.size} pack=${res.packKey} copied=${res.copied} skipped=${res.skipped} " +
                        "failed=${res.failed} bytes=${res.bytes}",
                )
                val pack = runCatching {
                    PackImporter.listWallPacks(ctx).firstOrNull { it.packKey == res.packKey }
                }.getOrNull()
                val nm = pack?.name?.takeIf { it.isNotBlank() }
                    ?: packName?.takeIf { it.isNotBlank() }
                    ?: ctx.getString(R.string.res_wall_single_default)
                wallMessage = ctx.getString(R.string.res_wall_single_added, nm)
                onChanged()
            } else {
                ImportDiag.failed(ctx, "uniform", sourceName, "wall", res.error ?: "wall image import failed")
                wallMessage = res.error ?: ctx.getString(R.string.imp_error)
            }
        }
    }

    fun handleWallPicked(uris: List<Uri>) {
        if (uris.isEmpty()) return
        val images = uris.filter { PackImporter.isWallpaperImageUri(ctx, it) }
        when {
            // 一张 / 多张零散图片 → 选包弹窗（加入已有包或新建）。
            images.size == uris.size -> {
                wallPendingImages = images
                wallNewPackName = ""
            }
            // 单个 zip（或其它无法识别的文件）走原来的 zip 导入路径。
            uris.size == 1 -> runWallImport(uris[0])
            // zip 和图片混选：说清楚规则，不做猜测（哪个才是“包”说不清）。
            else -> wallMessage = ctx.getString(R.string.imp_err_wall_mixed)
        }
    }

    val wallPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris -> handleWallPicked(uris) }
    // 鸿蒙 / 定制系统可能没有处理 OPEN_DOCUMENT 的文件选择器，或只认 */*：
    // 依次回退 OpenDocument(*/*) → GetContent(*/*)，都不行时给明确提示。
    val wallContentPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri -> if (uri != null) handleWallPicked(listOf(uri)) }

    fun launchWallPicker() {
        val attempts = listOf<() -> Unit>(
            { wallPicker.launch(arrayOf("*/*")) },
            { wallPicker.launch(arrayOf("application/zip", "application/octet-stream")) },
            { wallContentPicker.launch("*/*") },
        )
        for (attempt in attempts) {
            try {
                attempt()
                return
            } catch (_: Exception) {
                // 试下一个入口
            }
        }
        wallMessage = ctx.getString(R.string.res_no_file_picker_body)
    }

    // ---- 删除确认 ----
    var deletePlanId by remember { mutableStateOf<String?>(null) }
    var deleteWalls by remember { mutableStateOf(false) }
    var deletePackKey by remember { mutableStateOf<String?>(null) }

    Column {
        // ================= 音频包 =================
        SectionHeader(stringResource(R.string.res_audio_section))

        AppCard {
            if (bundled) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        stringResource(R.string.res_builtin_audio),
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.weight(1f),
                    )
                }
            } else if (imported.isEmpty()) {
                Text(
                    stringResource(R.string.res_empty_audio),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }

            imported.forEachIndexed { i, m ->
                if (i > 0 || bundled) {
                    Spacer(Modifier.height(10.dp))
                }
                Row(
                    Modifier.fillMaxWidth().clickable { onEditPlan(m.planId) },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                m.name,
                                style = MaterialTheme.typography.bodyMedium,
                                maxLines = 1,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                        }
                        Text(
                            "${m.days} · ${m.tracks} · ${mb(PackImporter.actualBytes(m))}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    TextButton(onClick = { deletePlanId = m.planId }) {
                        Text(
                            stringResource(R.string.s_delete),
                            fontSize = 13.sp,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    TextButton(onClick = { onEditPlan(m.planId) }) {
                        Text(stringResource(R.string.imp_edit), fontSize = 13.sp)
                    }
                }
            }

            if (importEnabled && onOpenAudioImport != null) {
                Spacer(Modifier.height(12.dp))
                // 没装任何音频包时这是全屏唯一的主按钮
                if (!bundled && imported.isEmpty()) {
                    Button(
                        onClick = onOpenAudioImport,
                        modifier = Modifier.fillMaxWidth().height(50.dp),
                        shape = RoundedCornerShape(999.dp),
                    ) { Text(stringResource(R.string.res_import_audio)) }
                } else {
                    OutlinedButton(
                        onClick = onOpenAudioImport,
                        modifier = Modifier.fillMaxWidth().height(50.dp),
                        shape = RoundedCornerShape(999.dp),
                    ) { Text(stringResource(R.string.res_import_audio)) }
                }

            }
        }

        Spacer(Modifier.height(14.dp))

        // ================= 壁纸包 =================
        SectionHeader(stringResource(R.string.res_wall_section))

        AppCard {
            if (wallPacks.isNotEmpty()) {
                wallPacks.forEachIndexed { i, p ->
                    if (i > 0) {
                        HorizontalDivider(
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
                            modifier = Modifier.padding(vertical = 6.dp),
                        )
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f).padding(end = 6.dp)) {
                            Text(
                                p.name.ifBlank {
                                    if (p.packKey == "uniform") stringResource(R.string.res_wall_section) else p.packKey
                                },
                                style = MaterialTheme.typography.bodyMedium,
                                maxLines = 1,
                            )
                            Text(
                                stringResource(R.string.res_wall_pack_meta, p.hashes.size, mb(p.bytes)) + " · " +
                                    stringResource(if (p.enabled) R.string.res_wall_enabled else R.string.res_wall_disabled),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(
                            checked = p.enabled,
                            onCheckedChange = { on ->
                                runCatching { if (Uniform.isApplied(ctx)) Uniform.restore(ctx) }
                                runCatching { PackImporter.setWallPackEnabled(ctx, p.packKey, on) }
                                onChanged()
                            },
                        )
                        TextButton(onClick = { deletePackKey = p.packKey }) {
                            Text(
                                stringResource(R.string.s_delete),
                                fontSize = 13.sp,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                    }
                }
            } else {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            if (wallCount > 0 || builtinWalls > 0) {
                                stringResource(
                                    R.string.res_wall_installed,
                                    if (wallCount > 0) wallCount else builtinWalls,
                                    mb(if (wallCount > 0) wallBytes else 0L),
                                )
                            } else {
                                stringResource(R.string.res_wall_none)
                            },
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                    if (wallCount > 0) {
                        TextButton(onClick = { deleteWalls = true }) {
                            Text(
                                stringResource(R.string.s_delete),
                                fontSize = 13.sp,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(12.dp))
            // 2026-12-13 用户定：音频包与壁纸包**各自独立**，所以两段各给一个实心主按钮，
            // 「一屏只有一个主按钮」这条不适用于本页（规格 §3.1 已同步修改）。
            if (!hasInstalledWalls) {
                Button(
                    onClick = { launchWallPicker() },
                    modifier = Modifier.fillMaxWidth().height(50.dp),
                    shape = RoundedCornerShape(999.dp),
                ) { Text(stringResource(R.string.res_import_wall)) }
            } else {
                OutlinedButton(
                    onClick = { launchWallPicker() },
                    modifier = Modifier.fillMaxWidth().height(50.dp),
                    shape = RoundedCornerShape(999.dp),
                ) { Text(stringResource(R.string.res_import_wall)) }
            }
        }

        // ---- 壁纸导入进度 ----
        if (wallBusy || wallMessage != null) {
            Spacer(Modifier.height(14.dp))
            AppCard {
                if (wallBusy) {
                    Text(stringResource(R.string.res_importing), style = MaterialTheme.typography.bodyMedium)
                    Spacer(Modifier.height(10.dp))
                    if (wallTotal > 0) {
                        ThinProgress(wallDone.toFloat() / wallTotal.toFloat())
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "$wallDone / $wallTotal",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                } else {
                    Text(wallMessage ?: "", style = MaterialTheme.typography.bodyMedium)
                }
            }
        }

        Spacer(Modifier.height(60.dp))
    }

    // ---- 删除课程 ----
    deletePlanId?.let { id ->
        AlertDialog(
            onDismissRequest = { deletePlanId = null },
            title = { Text(stringResource(R.string.res_del_audio_title)) },
            text = { Text(stringResource(R.string.res_del_audio_body)) },
            confirmButton = {
                TextButton(onClick = {
                    runCatching { PackImporter.delete(ctx, id) }
                    deletePlanId = null
                    onChanged()
                }) { Text(stringResource(R.string.s_delete), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { deletePlanId = null }) { Text(stringResource(R.string.s_cancel)) }
            },
        )
    }

    // ---- 删除壁纸包 ----
    deletePackKey?.let { key ->
        AlertDialog(
            onDismissRequest = { deletePackKey = null },
            title = { Text(stringResource(R.string.res_del_wall_pack_title)) },
            text = { Text(stringResource(R.string.res_del_wall_pack_body)) },
            confirmButton = {
                TextButton(onClick = {
                    runCatching { if (Uniform.isApplied(ctx)) Uniform.restore(ctx) }
                    runCatching { PackImporter.deleteWallPack(ctx, key) }
                    deletePackKey = null
                    onChanged()
                }) { Text(stringResource(R.string.s_delete), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { deletePackKey = null }) { Text(stringResource(R.string.s_cancel)) }
            },
        )
    }
    if (deleteWalls) {
        AlertDialog(
            onDismissRequest = { deleteWalls = false },
            title = { Text(stringResource(R.string.res_del_wall_title)) },
            text = { Text(stringResource(R.string.res_del_wall_body)) },
            confirmButton = {
                TextButton(onClick = {
                    deleteWalls = false
                    runCatching {
                        // 先还原制服，再删池子 —— 否则已穿状态会指向不存在的图
                        if (Uniform.isApplied(ctx)) Uniform.restore(ctx)
                        PackImporter.deleteWallpapers(ctx)
                    }
                    onChanged()
                }) { Text(stringResource(R.string.s_delete), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { deleteWalls = false }) { Text(stringResource(R.string.s_cancel)) }
            },
        )
    }

    // ---- 零散壁纸图片（一张 / 多张）：选包（已有 / 新建） ----
    val pendingWalls = wallPendingImages
    if (pendingWalls.isNotEmpty()) {
        WallPackPickerDialog(
            packs = wallPacks,
            newName = wallNewPackName,
            onNewName = { wallNewPackName = it },
            onPick = { p ->
                wallPendingImages = emptyList()
                runWallImageImport(pendingWalls, p.packKey, null)
            },
            onCreate = {
                val nm = wallNewPackName.trim()
                wallPendingImages = emptyList()
                runWallImageImport(pendingWalls, null, nm)
            },
            onDismiss = { wallPendingImages = emptyList() },
        )
    }
}

/**
 * 壁纸选包弹窗：与应用的「项圈」弹窗同一套卡片样式
 * （22dp 圆角、主色小标签、胶囊主按钮、次要文字按钮）。
 */
@Composable
private fun WallPackPickerDialog(
    packs: List<PackImporter.WallPack>,
    newName: String,
    onNewName: (String) -> Unit,
    onPick: (PackImporter.WallPack) -> Unit,
    onCreate: () -> Unit,
    onDismiss: () -> Unit,
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier
                .padding(horizontal = 20.dp)
                .fillMaxWidth(0.88f)
                .widthIn(max = 460.dp),
            shape = RoundedCornerShape(22.dp),
            color = MaterialTheme.colorScheme.surface,
        ) {
            Column(Modifier.fillMaxWidth().padding(22.dp)) {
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
                        stringResource(R.string.res_wall_section),
                        fontSize = 11.sp,
                        lineHeight = 16.sp,
                        letterSpacing = 1.2.sp,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                Spacer(Modifier.height(12.dp))
                Text(
                    stringResource(R.string.res_wall_single_title),
                    fontSize = 20.sp,
                    lineHeight = 27.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    stringResource(R.string.res_wall_single_body),
                    fontSize = 14.sp,
                    lineHeight = 22.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (packs.isNotEmpty()) {
                    Spacer(Modifier.height(14.dp))
                    Text(
                        stringResource(R.string.res_wall_single_existing),
                        fontSize = 11.sp,
                        lineHeight = 16.sp,
                        letterSpacing = 0.8.sp,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Spacer(Modifier.height(6.dp))
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .heightIn(max = 200.dp)
                            .verticalScroll(rememberScrollState()),
                    ) {
                        packs.forEachIndexed { i, p ->
                            if (i > 0) Spacer(Modifier.height(8.dp))
                            Surface(
                                onClick = { onPick(p) },
                                shape = RoundedCornerShape(14.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                            ) {
                                Row(
                                    Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 13.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        p.name.ifBlank {
                                            if (p.packKey == "uniform") stringResource(R.string.res_wall_section)
                                            else p.packKey
                                        },
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                    Spacer(Modifier.width(10.dp))
                                    Text(
                                        stringResource(R.string.res_wall_pack_meta, p.hashes.size, "")
                                            .trimEnd(' ', '·'),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        "›",
                                        fontSize = 16.sp,
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                }
                            }
                        }
                    }
                }
                Spacer(Modifier.height(16.dp))
                Text(
                    stringResource(R.string.res_wall_single_new),
                    fontSize = 11.sp,
                    lineHeight = 16.sp,
                    letterSpacing = 0.8.sp,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.primary,
                )
                Spacer(Modifier.height(6.dp))
                OutlinedTextField(
                    value = newName,
                    onValueChange = onNewName,
                    label = { Text(stringResource(R.string.res_wall_single_name)) },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(16.dp))
                Button(
                    onClick = onCreate,
                    modifier = Modifier.fillMaxWidth().height(50.dp),
                    shape = RoundedCornerShape(999.dp),
                ) {
                    Text(
                        stringResource(R.string.res_wall_single_create),
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                    )
                }
                TextButton(
                    onClick = onDismiss,
                    modifier = Modifier.fillMaxWidth().height(44.dp),
                ) {
                    Text(
                        stringResource(R.string.s_cancel),
                        fontSize = 14.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}


/** 计划页「还没有音频」时的导入引导卡（替换原来的联网下载卡）。 */
@Composable
fun AudioImportCard(
    onImport: (() -> Unit)?,
    onResources: (() -> Unit)?,
) {
    AppCard {
        Text(
            stringResource(R.string.res_no_audio_title),
            style = MaterialTheme.typography.titleSmall,
        )
        if (onImport != null) {
            Spacer(Modifier.height(14.dp))
            Button(
                onClick = onImport,
                modifier = Modifier.fillMaxWidth().height(50.dp),
                shape = RoundedCornerShape(999.dp),
            ) { Text(stringResource(R.string.res_import_audio)) }
        }
        if (onResources != null) {
            Spacer(Modifier.height(6.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                TextButton(onClick = onResources) {
                    Text(stringResource(R.string.res_title), fontSize = 13.sp)
                }
            }
        }
    }
}

private fun mb(bytes: Long): String {
    val b = bytes.coerceAtLeast(0)
    return if (b >= 1_073_741_824L) "%.1f GB".format(b / 1_073_741_824.0)
    else "%.1f MB".format(b / 1_048_576.0)
}

/** 给设置首页/音频页算摘要用。 */
fun resourceWallpaperSummary(ctx: Context): String {
    val n = Uniform.installedWallpaperCount(ctx) + Uniform.builtinWallpaperCount(ctx)
    return if (n > 0) "$n" else ""
}
