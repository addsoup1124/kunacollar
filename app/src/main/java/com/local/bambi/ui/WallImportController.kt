package com.local.bambi.ui

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.local.bambi.R
import com.local.bambi.net.ImportDiag
import com.local.bambi.net.PackImporter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 壁纸包导入的任务控制器。
 *
 * 不能把导入放在 ResourcePage 的 rememberCoroutineScope 里：资源页嵌在设置子页的
 * LazyColumn item 里，返回上一页、切页签、旋转或系统回收 Activity 都会让 composition 离开，
 * 从而取消正在进行的导入（用户诊断里的
 * LeftCompositionCancellationException: The coroutine scope left the composition）。
 * 这里改用进程级 scope + 共享状态：页面离开了导入也继续，回来还能看到进度/结果。
 */
internal object WallImportController {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val main = Handler(Looper.getMainLooper())

    var busy by mutableStateOf(false)
        private set
    var done by mutableIntStateOf(0)
        private set
    var total by mutableIntStateOf(0)
        private set
    var message by mutableStateOf<String?>(null)
        private set

    /** 每成功导入一次 +1；资源页把它当 remember 的 key 重新读磁盘。 */
    var dataVersion by mutableIntStateOf(0)
        private set

    fun showMessage(text: String?) {
        message = text
    }

    /** 删除/启停包之后调用，让列表重新从磁盘读。 */
    fun bumpDataVersion() {
        dataVersion++
    }

    fun startZip(context: Context, uri: Uri) {
        if (busy) return
        val ctx = context.applicationContext
        busy = true
        done = 0
        total = 0
        message = null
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
                            main.post { done = d; total = n }
                        },
                    )
                }
            }
            busy = false
            val res = outcome.getOrElse { t ->
                val brief = "${t.javaClass.simpleName}: ${t.message ?: ""}"
                ImportDiag.failed(ctx, "uniform", sourceName, "wall", brief, t)
                message = ctx.getString(R.string.imp_err_unexpected, brief.take(300))
                return@launch
            }
            if (res.ok) {
                ImportDiag.succeeded(
                    ctx, "uniform", sourceName,
                    "copied=${res.copied} skipped=${res.skipped} failed=${res.failed} " +
                        "removed=${res.removed} bytes=${res.bytes} pack=${res.packKey}",
                )
                dataVersion++
            } else {
                ImportDiag.failed(
                    ctx, "uniform", sourceName, "wall",
                    (res.error ?: "wall import failed (no message)") +
                        (res.detail?.let { " | $it" } ?: ""),
                )
                message = res.error ?: ctx.getString(R.string.imp_error)
            }
        }
    }

    fun startImages(context: Context, uris: List<Uri>, packKey: String?, packName: String?) {
        if (busy || uris.isEmpty()) return
        val ctx = context.applicationContext
        busy = true
        done = 0
        total = uris.size
        message = null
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
                    PackImporter.importWallpaperImages(
                        ctx, uris, packKey, packName,
                        onProgress = { _, d, n ->
                            main.post { done = d; total = n }
                        },
                    )
                }
            }
            busy = false
            val res = outcome.getOrElse { t ->
                val brief = "${t.javaClass.simpleName}: ${t.message ?: ""}"
                ImportDiag.failed(ctx, "uniform", sourceName, "wall", brief, t)
                message = ctx.getString(R.string.imp_err_unexpected, brief.take(300))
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
                message = ctx.getString(R.string.res_wall_single_added, nm)
                dataVersion++
            } else {
                ImportDiag.failed(
                    ctx, "uniform", sourceName, "wall",
                    (res.error ?: "wall image import failed") +
                        (res.detail?.let { " | $it" } ?: ""),
                )
                message = res.error ?: ctx.getString(R.string.imp_error)
            }
        }
    }
}
