package com.local.bambi.lock

import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import com.local.bambi.net.SecurityGuards
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream

/**
 * 锁打卡的照片档案（「展览柜」）。
 *
 * 流程：
 *   1. 拍照 / 相册选图后，先把**原图字节**缓存到 `cacheDir/lock-pending/`（只是我们自己的
 *      一份副本，相册里的原图完全不动）
 *   2. 判定通过 → 移进 `filesDir/lock-gallery/` 并登记一条元数据
 *   3. 判定没过（或用户取消）→ 缓存删掉，不留痕
 *
 * 一个文件一张：`<planId>_<round>_<day>_<at>.jpg`（时间戳保证同一天重拍不覆盖）。
 * 元数据存 SharedPreferences（`lock-gallery`），字段少，不引数据库。
 *
 * **重置进度不清照片**：`archiveAll()` 把现有照片整体挪进 `lock-gallery/archive/<时间戳>/`，
 * 元数据追加 `archived=true`。展览柜里归档区单独一栏，永远不会被清掉。
 */
object LockGallery {

    private const val SP = "lock-gallery"
    private const val KEY_META = "meta"

    /** 一条打卡照片记录。 */
    data class Shot(
        val planId: String,
        val round: Int,
        val day: Int,
        /** 验证通过的时间 */
        val at: Long,
        /** 实际拍摄时间（从 EXIF 读到的那一个），读不到就= at */
        val shotAt: Long,
        val file: String,
        val archived: Boolean = false,
        /** 归档批次（归档目录名）；未归档为 null */
        val archiveBatch: String? = null,
    )

    private fun sp(ctx: Context) = ctx.getSharedPreferences(SP, Context.MODE_PRIVATE)
    private fun rootDir(ctx: Context) = File(ctx.filesDir, "lock-gallery").also { it.mkdirs() }
    private fun cacheDir(ctx: Context) = File(ctx.cacheDir, "lock-pending").also { it.mkdirs() }

    // ---------------- 缓存（判定前） ----------------

    /**
     * 把这一张的原始字节缓存一份。
     *
     * @return 缓存文件；写失败返回 null（此时调用方仍然可以继续判定，只是不留档）
     */
    fun cachePending(ctx: Context, uri: Uri): File? {
        return runCatching {
            val out = File(cacheDir(ctx), "pending-${System.currentTimeMillis()}.jpg")
            ctx.contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(out).use { output -> input.copyTo(output, 256 * 1024) }
            } ?: return null
            out.takeIf { it.isFile && it.length() > 0 }
        }.getOrNull()
    }

    /** 判定没过 / 用户取消：把缓存删掉。 */
    fun dropPending(cached: File?) {
        cached?.let { runCatching { it.delete() } }
    }

    /** 进程被杀之类留下的缓存，启动或进页面时清一次。 */
    fun sweepCache(ctx: Context) {
        runCatching {
            cacheDir(ctx).listFiles()?.forEach { it.delete() }
        }
    }

    // ---------------- 落档（判定通过后） ----------------

    /**
     * 判定通过：把缓存移进档案区并登记。
     *
     * @param cached  [cachePending] 返回的文件；为 null 时直接从 uri 重新读一次
     * @return 存下来的文件名；失败返回 null（不影响打卡本身）
     */
    fun keep(
        ctx: Context,
        cached: File?,
        uri: Uri,
        planId: String,
        round: Int,
        day: Int,
        shotAt: Long,
    ): String? {
        val at = System.currentTimeMillis()
        val root = rootDir(ctx)
        val tmp = File(root, ".keep-$at.tmp")

        val name = runCatching {
            if (cached != null && cached.isFile) {
                cached.copyTo(tmp, overwrite = true)
                cached.delete()
            } else {
                // 没有缓存（写入失败过）：从 uri 再读一次
                ctx.contentResolver.openInputStream(uri)?.use { input ->
                    FileOutputStream(tmp).use { output -> input.copyTo(output, 256 * 1024) }
                } ?: throw IllegalStateException("no input stream")
            }
            if (!tmp.isFile || tmp.length() <= 0L) throw IllegalStateException("empty temp file")
            val ext = com.local.bambi.net.SecurityGuards.detectImageFormat(tmp)?.extension ?: "jpg"
            val finalName = LockFileNaming.shotFileName(planId, round, day, at, extension = ext)
            val dest = File(root, finalName)
            if (!tmp.renameTo(dest)) {
                tmp.copyTo(dest, overwrite = true)
                tmp.delete()
            }
            finalName
        }.getOrNull()

        if (name == null) {
            runCatching { tmp.delete() }
            return null
        }

        append(
            Shot(
                planId = planId,
                round = round,
                day = day,
                at = at,
                shotAt = if (shotAt > 0) shotAt else at,
                file = name,
            ),
            ctx,
        )
        return name
    }

    // ---------------- 读 ----------------

    /** 全部记录（新的在前）。 */
    fun all(ctx: Context): List<Shot> {
        val raw = sp(ctx).getString(KEY_META, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                val f = o.optString("file")
                if (f.isBlank()) return@mapNotNull null
                Shot(
                    planId = o.optString("plan"),
                    round = o.optInt("round", 1),
                    day = o.optInt("day", 0),
                    at = o.optLong("at"),
                    shotAt = o.optLong("shotAt"),
                    file = f,
                    archived = o.optBoolean("archived", false),
                    archiveBatch = o.optString("batch").takeIf { it.isNotBlank() },
                )
            }.sortedByDescending { it.at }
        }.getOrDefault(emptyList())
    }

    /** 某个批次（本轮）的记录，按天升序，给展览柜排格子用。 */
    fun forRound(ctx: Context, planId: String, round: Int): List<Shot> =
        all(ctx)
            .filter { !it.archived && it.planId == planId && it.round == round }
            .sortedBy { it.day }

    /** 归档区：按批次分组，新的批次在前。 */
    fun archived(ctx: Context): Map<String, List<Shot>> =
        all(ctx)
            .filter { it.archived }
            .groupBy { it.archiveBatch ?: "unknown" }
            .toSortedMap(compareByDescending { it })

    /** 照片实际路径。 */
    fun fileOf(ctx: Context, shot: Shot): File? {
        val dir = if (shot.archived) {
            File(File(rootDir(ctx), "archive"), shot.archiveBatch ?: "")
        } else rootDir(ctx)
        return File(dir, shot.file).takeIf { it.isFile }
    }

    /** 读缩略图（降采样，避免大图 OOM）。 */
    fun thumbnail(ctx: Context, shot: Shot, targetPx: Int = 480): Bitmap? {
        val f = fileOf(ctx, shot) ?: return null
        return runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(f.absolutePath, bounds)
            if (bounds.outWidth <= 0) return null
            var sample = 1
            while (bounds.outWidth / sample > targetPx || bounds.outHeight / sample > targetPx) sample *= 2
            BitmapFactory.decodeFile(
                f.absolutePath,
                BitmapFactory.Options().apply { inSampleSize = sample },
            )
        }.getOrNull()
    }

    /** 原图（全屏查看用）。 */
    fun fullImage(ctx: Context, shot: Shot): Bitmap? {
        val f = fileOf(ctx, shot) ?: return null
        return runCatching {
            BitmapFactory.decodeFile(f.absolutePath, BitmapFactory.Options().apply {
                inSampleSize = 1
            })
        }.getOrNull()
    }

    /**
     * 导出归档照片供用户主动分享（原图不修改）。[stripMetadata]=false 保留原始 EXIF/GPS；
     * true 则重编码为不含设备/GPS/拍摄时间的 JPEG。输出在 cacheDir/lock-export/，由分享方临时读取。
     */
    fun exportForShare(ctx: Context, shot: Shot, stripMetadata: Boolean): File? {
        val src = fileOf(ctx, shot) ?: return null
        val dir = File(ctx.cacheDir, "lock-export").apply { mkdirs() }
        // 清理以前导出的临时副本，避免缓存长期堆积（原图不在 cache）。
        dir.listFiles()?.forEach { runCatching { it.delete() } }
        val base = SecurityGuards.sanitizeFileNameSegment(shot.file.substringBeforeLast('.'), "photo")
        val suffix = if (stripMetadata) "noexif" else "original"
        val ext = if (stripMetadata) "jpg" else LockPhotoExport.formatOf(src).extension
        val dest = File(dir, "${base}_${System.currentTimeMillis()}_$suffix.$ext")
        val mode = if (stripMetadata) LockPhotoExport.MODE_STRIP else LockPhotoExport.MODE_KEEP
        if (!LockPhotoExport.export(src, dest, mode)) {
            runCatching { dest.delete() }
            return null
        }
        return dest
    }

    // ---------------- 删 ----------------

    /** 删单张（用户要求允许）。 */
    fun delete(ctx: Context, shot: Shot) {
        runCatching { fileOf(ctx, shot)?.delete() }
        write(all(ctx).filterNot { shotKey(it) == shotKey(shot) }, ctx)
    }

    /** 记录身份（不只看文件名：不同计划/轮次/时间的历史记录可能重名，不能一起删/归档）。 */
    private fun shotKey(s: Shot): String = "${s.file}|${s.planId}|${s.round}|${s.day}|${s.at}"

    // ---------------- 归档（重置进度时用） ----------------

    /**
     * 重置进度时调用：**不删照片**，整体挪进 `archive/<批次>/`。
     *
     * @return 归档了多少张
     */
    fun archiveAll(ctx: Context, planId: String? = null): Int {
        val list = all(ctx)
        val target = if (planId == null) list.filter { !it.archived } else
            list.filter { !it.archived && it.planId == planId }
        return archiveShots(ctx, target)
    }

    /** 一轮打完、开新一轮时：把这一轮的照片整体归档，之后在展览柜「往期存档」里还能看。 */
    fun archiveRound(ctx: Context, planId: String, round: Int): Int {
        val target = all(ctx).filter { !it.archived && it.planId == planId && it.round == round }
        return archiveShots(ctx, target)
    }

    /** 兜底：旧数据里已经开了新一轮、但上一轮及更早的照片还没归档的，一并挪进往期存档。 */
    fun archiveRoundsBefore(ctx: Context, planId: String, currentRound: Int): Int {
        val target = all(ctx).filter { !it.archived && it.planId == planId && it.round < currentRound }
        return archiveShots(ctx, target)
    }

    private fun archiveShots(ctx: Context, target: List<Shot>): Int {
        if (target.isEmpty()) return 0

        val batch = java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.US)
            .format(java.util.Date())
        val batchDir = File(File(rootDir(ctx), "archive"), batch).also { it.mkdirs() }

        var moved = 0
        val movedKeys = HashSet<String>()
        target.forEach { s ->
            val src = File(rootDir(ctx), s.file)
            if (!src.isFile) return@forEach
            val dst = File(batchDir, s.file)
            runCatching {
                if (!src.renameTo(dst)) {
                    src.copyTo(dst, overwrite = true)
                    src.delete()
                }
            }.onSuccess { movedKeys += shotKey(s) }
            moved++
        }

        val updated = all(ctx).map { s ->
            if (shotKey(s) in movedKeys) s.copy(archived = true, archiveBatch = batch) else s
        }
        write(updated, ctx)
        return moved
    }

    // ---------------- 内部 ----------------

    private fun append(shot: Shot, ctx: Context) {
        write(all(ctx) + shot, ctx)
    }

    private fun write(list: List<Shot>, ctx: Context) {
        val arr = JSONArray()
        list.forEach { s ->
            arr.put(
                JSONObject()
                    .put("plan", s.planId)
                    .put("round", s.round)
                    .put("day", s.day)
                    .put("at", s.at)
                    .put("shotAt", s.shotAt)
                    .put("file", s.file)
                    .put("archived", s.archived)
                    .put("batch", s.archiveBatch ?: ""),
            )
        }
        runCatching { sp(ctx).edit().putString(KEY_META, arr.toString()).apply() }
    }

    /** 已用空间（字节），设置页/展览柜显示用。 */
    fun usedBytes(ctx: Context): Long = runCatching {
        rootDir(ctx).walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }.getOrDefault(0L)
}
