package com.local.bambi.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.local.bambi.BambiApp
import com.local.bambi.R
import com.local.bambi.net.ImportDiag
import com.local.bambi.net.PackImporter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 导入音频包（规格 `docs/导入与资源管理-UI设计需求.md` §3.2）。
 *
 * **不给玩家选模板**：结构由 [PackImporter.inferTemplate] 自动识别
 * （2026-12-13 用户明确要求 —— 选模板是程序的活，不该推给玩家）。
 *
 *   PICK    选文件（zip 或多个音频）
 *   CONFIRM 显示课程名 / N 天 M 首 / 大小 / 时长；官方包只读名字 + 官方徽标
 *   RESULT  成功或失败，一句话
 *
 * 进度是覆盖层，可取消；取消后不留半包。
 */
@Composable
fun ImportScreen(
    onBack: () -> Unit,
    onEdit: (planId: String) -> Unit,
) {
    val ctx = LocalContext.current
    val app = ctx.applicationContext as BambiApp
    val scope = rememberCoroutineScope()

    // 进来就直接拉系统文件选择器，不再给一个"选择文件"的中间页
    // （2026-12-13 用户要求：资源管理里已经有「导入音频包」按钮了）
    // 2 = 确认，3 = 结果
    var step by remember { mutableStateOf(2) }
    var staged by remember { mutableStateOf<PackImporter.Staged?>(null) }
    var busy by remember { mutableStateOf(false) }
    var progressText by remember { mutableStateOf("") }
    var progressDone by remember { mutableStateOf(0) }
    var progressTotal by remember { mutableStateOf(0) }
    var cancelFlag by remember { mutableStateOf(false) }
    var draftName by remember { mutableStateOf("") }
    var overwrite by remember { mutableStateOf(true) }
    var resultOk by remember { mutableStateOf(false) }
    var resultTitle by remember { mutableStateOf("") }
    var resultBody by remember { mutableStateOf("") }
    var committed by remember { mutableStateOf(false) }

    // 离开页面时，没落成课程的 blob 要删掉（否则选完文件直接返回会留一堆垃圾音频）
    DisposableEffect(Unit) {
        onDispose {
            if (!committed) staged?.let { PackImporter.rollback(ctx, it.writtenBlobs) }
            PackImporter.cleanupCache(ctx)
        }
    }

    fun run(uris: List<android.net.Uri>) {
        if (uris.isEmpty()) return
        staged = null
        busy = true
        cancelFlag = false
        progressText = ""
        progressDone = 0
        progressTotal = 0
        val sourceName = runCatching {
            PackImporter.displayName(ctx, uris.first()) ?: uris.first().lastPathSegment ?: "input"
        }.getOrDefault("input")
        scope.launch {
            val outcome = runCatching {
                withContext(Dispatchers.IO) {
                    PackImporter.stageUris(
                        ctx = ctx,
                        uris = uris,
                        template = PackImporter.Template.AUTO,
                        onProgress = { text, d, n ->
                            progressText = text
                            progressDone = d
                            progressTotal = n
                        },
                        shouldStop = { cancelFlag },
                    )
                }
            }
            busy = false
            val res = outcome.getOrElse { t ->
                ImportDiag.failed(
                    ctx, "audio", sourceName, "stage",
                    "${t.javaClass.simpleName}: ${t.message ?: ""}", t,
                )
                resultOk = false
                resultTitle = ctx.getString(R.string.imp_error)
                resultBody = ctx.getString(
                    R.string.imp_err_unexpected,
                    "${t.javaClass.simpleName}: ${t.message ?: ""}".take(300),
                )
                step = 3
                return@launch
            }
            if (!res.ok) {
                PackImporter.rollback(ctx, res.writtenBlobs)
                ImportDiag.failed(
                    ctx, "audio", sourceName, "stage",
                    res.error ?: "stage failed (no message)",
                )
                resultOk = false
                resultTitle = ctx.getString(R.string.imp_error)
                resultBody = res.error ?: ""
                step = 3
            } else {
                ImportDiag.succeeded(
                    ctx, "audio", sourceName,
                    "detected=${res.detected?.name ?: "-"} days=${res.days.size} tracks=${res.trackCount} " +
                        "bytes=${res.totalBytes} blobs=${res.writtenBlobs.size}",
                )
                staged = res
                draftName = res.planName
                overwrite = res.targetPlanId != null || res.existingPlanId != null
                step = 2
            }
        }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isEmpty()) {
            onBack()
        } else {
            PackImporter.takeReadPermission(ctx, uris)
            run(uris)
        }
    }
    // 鸿蒙 / 定制系统可能没有处理 OPEN_DOCUMENT 的选择器，或只认 */*；准备一个 GetContent 兜底。
    val singlePicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri == null) {
            onBack()
        } else {
            PackImporter.takeReadPermission(ctx, listOf(uri))
            run(listOf(uri))
        }
    }

    // 只在第一次组合时拉一次选择器
    var pickerLaunched by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (!pickerLaunched) {
            pickerLaunched = true
            val attempts = listOf<() -> Unit>(
                { picker.launch(arrayOf("*/*")) },
                { picker.launch(arrayOf("application/zip", "application/x-zip-compressed", "audio/*")) },
                { singlePicker.launch("*/*") },
            )
            var launched = false
            for (attempt in attempts) {
                try {
                    attempt()
                    launched = true
                    break
                } catch (_: Exception) {
                    // 试下一个入口
                }
            }
            if (!launched) {
                resultOk = false
                resultTitle = ctx.getString(R.string.res_no_file_picker)
                resultBody = ctx.getString(R.string.res_no_file_picker_body)
                step = 3
            }
        }
    }

    Box(Modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = 16.dp, end = 16.dp, top = 14.dp,
                bottom = 24.dp + LocalNavInset.current,
            ),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                PageHeader(
                    title = stringResource(
                        if (step == 2) R.string.imp_confirm_title else R.string.res_import_audio
                    ),
                    onBack = {
                        staged?.let { PackImporter.rollback(ctx, it.writtenBlobs) }
                        staged = null
                        onBack()
                    },
                )
            }

            when (step) {
                // ---------------- 确认 ----------------
                2 -> {
                    val s = staged
                    if (s == null) {
                        item { Text(stringResource(R.string.imp_error)) }
                    } else {
                        item {
                            AppCard {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Column(Modifier.weight(1f)) {
                                        if (s.official) {
                                            Text(
                                                s.planName.ifBlank { s.packId ?: "" },
                                                style = MaterialTheme.typography.titleSmall,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        } else {
                                            OutlinedTextField(
                                                value = draftName,
                                                onValueChange = { draftName = it },
                                                label = { Text(stringResource(R.string.imp_name)) },
                                                singleLine = true,
                                                modifier = Modifier.fillMaxWidth(),
                                            )
                                        }
                                        Spacer(Modifier.height(8.dp))
                                        Text(
                                            stringResource(
                                                R.string.imp_confirm_meta,
                                                s.days.size, s.trackCount,
                                                impSize(s.totalBytes), impDuration(s.totalMs),
                                            ),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                                if (s.packVersion.isNotBlank()) {
                                    Spacer(Modifier.height(6.dp))
                                    Text(
                                        "v${s.packVersion}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }

                        if (!s.official && s.existingPlanId != null) {
                            item {
                                AppCard {
                                    Text(
                                        stringResource(R.string.imp_exists, draftName),
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                    Spacer(Modifier.height(6.dp))
                                    ChoiceRow(overwrite, stringResource(R.string.imp_overwrite)) { overwrite = true }
                                    ChoiceRow(!overwrite, stringResource(R.string.imp_as_new)) { overwrite = false }
                                }
                            }
                        }

                        item {
                            Button(
                                onClick = {
                                    val planId = when {
                                        s.targetPlanId != null -> s.targetPlanId!!
                                        overwrite && s.existingPlanId != null -> s.existingPlanId!!
                                        else -> PackImporter.nextFreePlanId(ctx, draftName.ifBlank { s.planName })
                                    }
                                    if (com.local.bambi.player.PlayerEngine.playingPlanId == planId) {
                                        runCatching { com.local.bambi.player.PlayerEngine.stop(false, false) }
                                    }
                                    val ok = PackImporter.commit(
                                        ctx = ctx,
                                        planId = planId,
                                        name = if (s.official) s.planName else draftName.ifBlank { s.planName },
                                        description = s.description,
                                        days = s.days,
                                        sourceLabel = s.sourceLabel,
                                    )
                                    if (ok) {
                                        committed = true
                                        app.reloadPlans()
                                        ImportDiag.succeeded(
                                            ctx, "audio", s.sourceLabel.ifBlank { sourceNameOf(s) },
                                            "commit planId=$planId days=${s.days.size} tracks=${s.trackCount}",
                                        )
                                        resultOk = true
                                        resultTitle = ctx.getString(R.string.imp_done_short)
                                        resultBody = ctx.getString(
                                            R.string.imp_done,
                                            if (s.official) s.planName else draftName.ifBlank { s.planName },
                                            s.days.size, s.trackCount,
                                        )
                                        staged = null
                                        step = 3
                                    } else {
                                        ImportDiag.failed(
                                            ctx, "audio", s.sourceLabel.ifBlank { sourceNameOf(s) },
                                            "commit", "commit failed planId=$planId",
                                        )
                                        resultOk = false
                                        resultTitle = ctx.getString(R.string.imp_error)
                                        resultBody = ctx.getString(R.string.imp_commit_failed)
                                        step = 3
                                    }
                                },
                                modifier = Modifier.fillMaxWidth().height(50.dp),
                                shape = RoundedCornerShape(999.dp),
                            ) {
                                Text(
                                    if (s.official) stringResource(R.string.imp_update_apply)
                                    else stringResource(R.string.imp_start)
                                )
                            }
                        }
                        item {
                            TextButton(
                                onClick = {
                                    PackImporter.rollback(ctx, s.writtenBlobs)
                                    staged = null
                                    onBack()
                                },
                                modifier = Modifier.fillMaxWidth(),
                            ) { Text(stringResource(R.string.imp_cancel)) }
                        }
                    }
                }

                // ---------------- 结果 ----------------
                else -> {
                    item {
                        AppCard(highlighted = resultOk) {
                            Text(
                                resultTitle,
                                style = MaterialTheme.typography.titleSmall,
                                color = if (resultOk) MaterialTheme.colorScheme.onSurface
                                else MaterialTheme.colorScheme.error,
                            )
                            Spacer(Modifier.height(6.dp))
                            Text(resultBody, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    item {
                        Button(
                            onClick = onBack,
                            modifier = Modifier.fillMaxWidth().height(50.dp),
                            shape = RoundedCornerShape(999.dp),
                        ) { Text(stringResource(R.string.imp_ok)) }
                    }
                }
            }
        }

        // ---------------- 进度覆盖层 ----------------
        if (busy) {
            Surface(
                color = MaterialTheme.colorScheme.background.copy(alpha = 0.94f),
                modifier = Modifier.fillMaxSize(),
            ) {
                Column(
                    Modifier.fillMaxSize().padding(24.dp),
                    verticalArrangement = Arrangement.Center,
                ) {
                    Text(stringResource(R.string.imp_progress_title), style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(14.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(10.dp))
                        Text(
                            progressText.ifBlank { stringResource(R.string.imp_staging) },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (progressTotal > 0) {
                        Spacer(Modifier.height(12.dp))
                        ThinProgress(progressDone.toFloat() / progressTotal.toFloat())
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "$progressDone / $progressTotal",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.height(20.dp))
                    OutlinedButton(
                        onClick = { cancelFlag = true },
                        modifier = Modifier.fillMaxWidth().height(46.dp),
                        shape = RoundedCornerShape(999.dp),
                    ) { Text(stringResource(R.string.imp_cancel)) }
                }
            }
        }
    }

    // 编辑器入口不在这里（统一从资源管理的课程行点进去），参数留着是为以后加「导入后直接编辑」
    @Suppress("UNUSED_EXPRESSION")
    onEdit
}

private fun sourceNameOf(s: PackImporter.Staged): String =
    s.sourceLabel.ifBlank { s.planName.ifBlank { "audio" } }

@Composable
private fun ChoiceRow(selected: Boolean, title: String, onPick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable { onPick() },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        androidx.compose.material3.RadioButton(selected = selected, onClick = onPick)
        Text(title, fontSize = 13.sp)
    }
}

private fun impSize(bytes: Long): String = when {
    bytes >= 1024L * 1024 * 1024 -> String.format("%.2f GB", bytes / 1024.0 / 1024 / 1024)
    bytes >= 1024L * 1024 -> String.format("%.1f MB", bytes / 1024.0 / 1024)
    bytes >= 1024 -> String.format("%.0f KB", bytes / 1024.0)
    else -> "$bytes B"
}

private fun impDuration(ms: Long): String {
    val min = (ms + 59_999L) / 60_000L
    return when {
        min <= 0 -> "—"
        min < 60 -> com.local.bambi.i18n.L.s(R.string.dur_min, min)
        min % 60 == 0L -> com.local.bambi.i18n.L.s(R.string.dur_hour, (min / 60).toInt())
        else -> com.local.bambi.i18n.L.s(R.string.dur_hour_min, (min / 60).toInt(), (min % 60).toInt())
    }
}
