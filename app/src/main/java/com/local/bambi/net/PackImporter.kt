package com.local.bambi.net

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.StatFs
import android.provider.OpenableColumns
import com.local.bambi.R
import com.local.bambi.data.CourseRepository
import com.local.bambi.data.DataHealth
import com.local.bambi.data.Plan
import com.local.bambi.i18n.L
import com.local.bambi.data.PlanLoader
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

/**
 * 导入「用户自己的音频包」。
 *
 * 设计稿：`docs/外部导入-设计方案.md`（模板、校验、解压器的坑、导入后的编辑器）。
 *
 * 核心事实：`PlayerEngine.open()` 取音频的顺序是
 *   1) filesDir/blobs/<名字>   ← 优先（瘦包下载走这里）
 *   2) assets/blobs/<名字>     ← 内置包
 * 所以只要把导入的音频按同样命名放进 filesDir/blobs，并生成一份与
 * 与 assets 里的课程表同构，播放/打卡/接管/锁定期全链路零改动。
 *
 * 三个步骤：
 *   stage()   解压到 blob（按内容 SHA-1 命名，天然去重）+ 读时长 + 套模板 → 待确认的结构
 *   commit()  写课程表 JSON + 元数据
 *   rollback() 放弃时删掉这次新写进去的 blob（不碰已有文件）
 *
 * **不设文件大小/数量上限**（用户明确要求）：只有模板结构校验、路径安全、
 * 重名条目、磁盘空间这四类"有实际后果"的检查。
 */
object PackImporter {

    /** 导入模板。界面上先选它，再选文件；程序不做任何自动推断。 */
    enum class Template {
        /**
         * 自动识别（默认）。按包内结构判断该用哪个模板：
         * 有 pack.json → MANIFEST；有「文件夹 = 天」的层级 → MULTI_DAY；
         * 平铺 → 看名字有没有集数 → ONE_AUDIO_PER_DAY，否则 SINGLE_DAY。
         * 界面在确认页显示识别结果，玩家可以「换一种」覆盖。
         */
        AUTO,

        /** 多日计划：一级大文件夹 = 课程名，二级 = 每天，三级 = 音频 */
        MULTI_DAY,

        /** 单日计划：选多个音频（或平铺 zip），全部放进第 1 天 */
        SINGLE_DAY,

        /** 每个音频一天（分集） */
        ONE_AUDIO_PER_DAY,

        /** 按清单：完全按 pack.json */
        MANIFEST,
    }

    data class StagedTrack(
        val order: Int,
        val display: String,
        val file: String,
        val blob: String,
        val sizeBytes: Long,
        val durationMs: Long,
    )

    data class StagedDay(val title: String, val tracks: List<StagedTrack>)

    /** stage() 的结果：成功时 days 是待写盘的结构，失败时 error 是给界面看的一句话。 */
    data class Staged(
        val ok: Boolean,
        val error: String? = null,
        val planName: String = "",
        val description: String = "",
        /** 被剥掉的外层包装目录名（有就拿来当课程名） */
        val wrapper: String? = null,
        val days: List<StagedDay> = emptyList(),
        val sourceLabel: String = "",
        /** 本次实际新写入的 blob（rollback 用；已存在的没算进来） */
        val writtenBlobs: List<String> = emptyList(),
        val ignoredFiles: Int = 0,
        val existingPlanId: String? = null,
        /** pack.json 里声明的资源包类型：audio / uniform */
        val kind: String = KIND_AUDIO,
        /** 官方包声明的 id（内置课程 id）；不是官方包就是 null */
        val packId: String? = null,
        /** 官方包标记。只有官方包才会覆盖内置课程表 */
        val official: Boolean = false,
        /** 官方包版本号（pack.json 的 version，仅显示用） */
        val packVersion: String = "",
        /** 自动识别出来的模板（只有 AUTO 导入时有值，界面用来显示"识别为…"） */
        val detected: Template? = null,
    ) {
        val trackCount: Int get() = days.sumOf { it.tracks.size }

        /**
         * **实际要落盘的字节数**：按唯一 blob 算，不是按曲次累加。
         *
         * 20 天计划有 132 个曲次但只有 43 个唯一音频（同一首在第 1/3/7/… 天重复出现），
         * 曲次累加会得到 2.2 GB，而真正写进 filesDir 的只有 842 MB。界面必须显示后者，
         * 否则玩家会以为我们塞了一堆没用的东西。
         */
        val totalBytes: Long
            get() = days.asSequence()
                .flatMap { it.tracks.asSequence() }
                .groupBy { it.blob }
                .values
                .sumOf { group -> group.first().sizeBytes }
        val totalMs: Long get() = days.sumOf { d -> d.tracks.sumOf { it.durationMs } }

        /**
         * 这次导入应该落到哪个 planId。
         *
         * 官方音频包写内置 id（`20day` / `20day-en` / `slavedoll9`），PlanLoader 的
         * 「导入同 id 覆盖内置」会让切换器里只有一套，进度键不变；其余一律 `imp-*`。
         */
        val targetPlanId: String?
            get() = if (official && packId != null && packId in BUILTIN_PLAN_IDS) packId else null
    }

    /** 已导入课程的元数据（列表页 / 删除 / blob 引用回收用）。 */
    data class Meta(
        val planId: String,
        val name: String,
        val days: Int,
        val tracks: Int,
        val bytes: Long,
        val importedAt: Long,
        val source: String,
        val blobs: List<String>,
    )

    internal val AUDIO_EXT = setOf("mp3", "m4a", "aac", "ogg", "flac", "wav")
    internal const val MF = "pack.json"
    private const val MAX_WRAPPER_STRIP = 8

    /** pack.json 的 kind */
    const val KIND_AUDIO = "audio"
    const val KIND_UNIFORM = "uniform"

    /** 内置课程 id：官方音频包只能写这三个（其余 id 一律按自定义处理） */
    val BUILTIN_PLAN_IDS = setOf("20day", "20day-en", "slavedoll9")

    /** 导入前的空间余量系数：zip 副本 + 解压后的音频，峰值约 2.2 倍 */
    internal const val SPACE_FACTOR = 2.2

    /**
     * 这批天里**真正要落盘**的字节数：同一个 blob 只算一次。
     *
     * 内置 20 天计划有 132 个曲次、43 个唯一音频（同一首在第 1/3/7/… 天重复出现）。
     * 按曲次累加会得到 2.27 GB，而实际只写 842 MB —— 差的那 1.4 GB 是重复计数，
     * 不是真的多存了东西。
     */
    private fun uniqueBytes(days: List<StagedDay>): Long =
        days.asSequence().flatMap { it.tracks.asSequence() }
            .distinctBy { it.blob }
            .sumOf { it.sizeBytes }

    /** 给界面看的大小文案：< 1 GB 用 MB（1 位小数），否则用 GB。 */
    internal fun mb(bytes: Long): String {
        val b = bytes.coerceAtLeast(0)
        return if (b >= 1_073_741_824L) "%.1f GB".format(b / 1_073_741_824.0)
        else "%.1f MB".format(b / 1_048_576.0)
    }

    /** 导入磁盘保护触发时的用户文案（保留余量阈值 + 探测到的可用空间）。 */
    internal fun spaceError(e: InsufficientSpaceException): String =
        L.s(R.string.imp_err_space, mb(e.requiredBytes), mb(e.freeBytes))

    private fun plansDir(ctx: Context) = PlanLoader.importedDir(ctx)
    private fun metaDir(ctx: Context) = File(ctx.filesDir, "imported/meta").also { it.mkdirs() }

    /** 读持久化 JSON：读取失败/解析失败都进 DataHealth（损坏原文备份），调用方拿 null 跳过。 */
    internal fun readJsonObject(ctx: Context, f: File, store: String, key: String): JSONObject? {
        val raw = try {
            f.readText(Charsets.UTF_8)
        } catch (t: Throwable) {
            DataHealth.reportReadFailed(store, key, "${t.javaClass.simpleName}: ${t.message}")
            return null
        }
        return try {
            JSONObject(raw)
        } catch (t: Throwable) {
            DataHealth.reportCorrupt(ctx, store, key, raw, t)
            null
        }
    }

    // ==========================================================
    // 列表 / 删除
    // ==========================================================

    fun list(ctx: Context): List<Meta> {
        val dir = metaDir(ctx)
        return (dir.listFiles { f -> f.isFile && f.name.endsWith(".json") } ?: emptyArray())
            .mapNotNull { f ->
                val o = readJsonObject(ctx, f, "packmeta", f.name) ?: return@mapNotNull null
                Meta(
                    planId = o.optString("planId"),
                    name = o.optString("name"),
                    days = o.optInt("days"),
                    tracks = o.optInt("tracks"),
                    bytes = o.optLong("bytes"),
                    importedAt = o.optLong("importedAt"),
                    source = o.optString("source"),
                    blobs = o.optJSONArray("blobs")?.let { a ->
                        (0 until a.length()).map { a.optString(it) }
                    } ?: emptyList(),
                )
            }
            .sortedByDescending { it.importedAt }
    }

    /** 这套课程是不是已经装过（导入目录里有它的课程表）。界面用来区分「首次导入」和「覆盖更新」。 */
    fun isInstalled(ctx: Context, planId: String): Boolean =
        File(plansDir(ctx), "$planId.json").exists()

    /**
     * 这套课程**实际占盘**多少字节：按磁盘上真实存在的 blob 文件累加。
     *
     * 不信任 meta 里存的 `bytes`：早期版本按"曲次"累加，20 天计划会被写成 2.2 GB
     * （132 曲次 / 43 唯一音频），而实际只有 842 MB。老数据不用迁移，读的时候重算即可。
     */
    fun actualBytes(meta: Meta): Long {
        val live = meta.blobs.mapNotNull { b -> runCatching { AudioStore.fileOf(b) }.getOrNull() }
            .filter { it.exists() }
            .sumOf { it.length() }
        return if (live > 0) live else meta.bytes
    }

    /** 删除导入课程：课程表 + 元数据 + 该课程独占的 blob + 打卡进度。 */
    fun delete(ctx: Context, planId: String) {
        val planFile = File(plansDir(ctx), "$planId.json")
        val metaFile = File(metaDir(ctx), "$planId.json")
        val meta = list(ctx).firstOrNull { it.planId == planId }
        planFile.delete()
        metaFile.delete()
        // 打卡进度：用户明确要求删除课程时一并删掉
        runCatching { CourseRepository(ctx, planId).resetAll() }
        // blob 回收：只删「这套课程引用过、且别的课程都不引用」的
        //
        // ⚠️ 顺序很重要：先把 app.plans 刷新掉再算引用集合。
        // 原来先算 stillUsed 再 reloadPlans —— 那会儿 app.plans 里还有这套课自己，
        // 它的 blob 全被算成"仍在使用"，结果一个都删不掉，空间永远不释放。
        (ctx.applicationContext as? com.local.bambi.BambiApp)?.reloadPlans()
        val stillUsed = planBlobRefs(ctx)
        (meta?.blobs ?: emptyList()).forEach { b ->
            if (b.isNotBlank() && b !in stillUsed) runCatching { AudioStore.fileOf(b).delete() }
        }
    }

    /** 所有课程（内置 + 导入）引用到的 blob 集合。 */
    private fun planBlobRefs(ctx: Context): Set<String> {
        val app = ctx.applicationContext as? com.local.bambi.BambiApp
        val all = app?.plans ?: PlanLoader.loadAll(ctx)
        return all.flatMap { p -> p.days.flatMap { d -> d.tracks.map { it.blob } } }.toSet()
    }

    // ==========================================================
    // stage：解压 + 套模板
    // ==========================================================

    /**
     * @param onProgress (阶段文案, 已完成, 总数)
     * @param shouldStop  返回 true 时中止（界面取消按钮用）
     */
    suspend fun stage(
        ctx: Context,
        uri: Uri,
        template: Template,
        onProgress: (String, Int, Int) -> Unit = { _, _, _ -> },
        shouldStop: () -> Boolean = { false },
    ): Staged {
        cleanupCache(ctx)

        // 整次导入共用一个空间守卫：开始检查一次；每个新文件写入前检查；累计每 16 MiB 再检查。
        // 注意：32 MiB 是周期保护线，不是最终余量的严格保证。
        val space = ImportSpaceGuard()
        try {
            space.start(AudioStore.blobDir)
        } catch (e: InsufficientSpaceException) {
            return Staged(false, spaceError(e))
        }

        // 0) 空间检查：zip 副本 + 解压后的音频，峰值约 2.2 倍。
        // 拿不到大小（某些 content provider 不给 length）时跳过，不因为查不到就拒绝导入。
        onProgress(L.s(R.string.imp_progress_check_space), 0, 1)
        val zipSize = runCatching {
            ctx.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length }
        }.getOrNull() ?: -1L
        if (zipSize > 0) {
            val need = (zipSize * SPACE_FACTOR).toLong()
            val free = runCatching { StatFs(ctx.filesDir.absolutePath).availableBytes }.getOrDefault(Long.MAX_VALUE)
            if (free < need) {
                return Staged(
                    false,
                    L.s(R.string.imp_err_space, mb(need), mb(free)),
                )
            }
        }

        // 1) 先把 content URI 落成缓存文件：ZipFile 需要随机读
        val srcName = queryName(ctx, uri)
            ?: uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
            ?: "input"
        onProgress(L.s(R.string.imp_progress_prepare), 0, 1)
        val cacheFile = File(ctx.cacheDir, "import-${System.currentTimeMillis()}.zip")
        try {
            space.beforeNewFile(ctx.cacheDir)
        } catch (e: InsufficientSpaceException) {
            return Staged(false, spaceError(e))
        }
        val copy = try {
            copyUri(ctx, uri, cacheFile, onProgress, shouldStop, onBytes = { n ->
                space.onBytesWritten(n, ctx.cacheDir)
            })
        } catch (e: InsufficientSpaceException) {
            cacheFile.delete()
            return Staged(false, spaceError(e))
        }
        if (copy != null) return Staged(false, copy)

        // 2) 打开 zip（编码探测：UTF-8 → 名字乱码则换 GBK）
        val opened = openZipWithCharset(cacheFile)
        if (opened == null) {
            cacheFile.delete()
            return Staged(false, L.s(R.string.imp_err_not_zip))
        }
        val zip = opened.first
        try {
            val entries = zip.entries().asSequence()
                .filter { !it.isDirectory }
                .toList()
                .mapNotNull { e ->
                    val n = PackNaming.normalizeName(e.name) ?: return@mapNotNull null
                    if (n.endsWith("/") || n.isBlank() || PackNaming.isJunk(n)) return@mapNotNull null
                    Pair(n, e)
                }

            if (entries.isEmpty()) return Staged(false, L.s(R.string.imp_err_empty_zip))

            // 重名条目：会静默丢文件，直接拒绝
            val dup = entries.groupBy { it.first.lowercase() }.filter { it.value.size > 1 }.keys
            if (dup.isNotEmpty()) {
                return Staged(false, L.s(R.string.imp_err_dup_name, dup.first()))
            }

            // 路径安全
            entries.firstOrNull { it.first.contains("..") || it.first.startsWith("/") || it.first.contains(":") }
                ?.let { return Staged(false, L.s(R.string.imp_err_bad_path, it.first)) }

            val audio = entries.filter { PackNaming.extOf(it.first) in AUDIO_EXT }
            val ignored = entries.size - audio.size
            if (audio.isEmpty()) return Staged(false, L.s(R.string.imp_err_no_audio, AUDIO_EXT.joinToString("/")))

            val planNameDefault = srcName.substringBeforeLast('.', srcName)
            val hasManifest = entries.any { PackNaming.fileNameOf(it.first).equals(MF, true) }
            val effective = if (template == Template.AUTO) {
                inferTemplate(audio.map { it.first }, hasManifest)
            } else {
                template
            }
            val result = when (effective) {
                Template.MULTI_DAY -> stageMultiDay(
                    ctx, audio, planNameDefault, srcName, ignored, zip, onProgress, shouldStop, space,
                )
                Template.SINGLE_DAY -> stageSingleDay(
                    ctx, audio, planNameDefault, srcName, ignored, zip, onProgress, shouldStop, space,
                )
                Template.ONE_AUDIO_PER_DAY -> stagePerAudioDay(
                    ctx, audio, planNameDefault, srcName, ignored, zip, onProgress, shouldStop, space,
                )
                Template.MANIFEST -> stageManifest(
                    ctx, audio, planNameDefault, srcName, ignored, zip, onProgress, shouldStop, space,
                )
                Template.AUTO -> stageSingleDay(
                    ctx, audio, planNameDefault, srcName, ignored, zip, onProgress, shouldStop, space,
                )
            }
            return if (template == Template.AUTO) result.copy(detected = effective) else result
        } finally {
            runCatching { zip.close() }
            cacheFile.delete()
        }
    }

    // ==========================================================
    // 自动识别（Template.AUTO）
    // ==========================================================

    /** 按包内结构猜模板（纯逻辑在 PackTemplates，保留对外入口）。 */
    fun inferTemplate(audioNames: List<String>, hasManifest: Boolean): Template =
        PackTemplates.inferTemplate(audioNames, hasManifest)

    /** 多日计划：一级大文件夹 = 课程名，二级 = 每天，三级 = 音频。 */
    private suspend fun stageMultiDay(
        ctx: Context,
        audio: List<Pair<String, ZipEntry>>,
        planNameDefault: String,
        srcName: String,
        ignored: Int,
        zip: ZipFile,
        onProgress: (String, Int, Int) -> Unit,
        shouldStop: () -> Boolean,
        space: ImportSpaceGuard,
    ): Staged {
        // 剥外层包装：所有条目同属一个目录就剥一层（最多 8 层），剥下来的名字当课程名
        var wrapped = audio
        var wrapper: String? = null
        var guard = 0
        while (guard++ < MAX_WRAPPER_STRIP) {
            val units = wrapped.map { PackNaming.topUnitOf(it.first) }.distinct()
            if (units.size != 1) break
            val only = units.first()
            if (!wrapped.any { it.first.startsWith("$only/") }) break
            val stripped = wrapped.map { Pair(it.first.removePrefix("$only/"), it.second) }
            // 剥完一层后如果里面已经没有目录了，说明这一层其实就是「天」文件夹，不是包装
            if (stripped.none { it.first.contains('/') }) break
            wrapper = only            // 多重包装时取最内层（离天最近的那层）当课程名
            wrapped = stripped
        }

        // 剥完还带根级音频 → 说明混放了，模板结构不成立
        val stray = wrapped.filter { !it.first.contains("/") }
        if (stray.isNotEmpty()) {
            return Staged(false, L.s(R.string.imp_err_multi_stray, stray.size))
        }

        // 按顶层目录分组 = 每天
        val grouped = LinkedHashMap<String, MutableList<Pair<String, ZipEntry>>>()
        wrapped.forEach { p -> grouped.getOrPut(PackNaming.topUnitOf(p.first)) { mutableListOf() }.add(p) }
        if (grouped.isEmpty()) return Staged(false, L.s(R.string.imp_err_no_day_dirs))

        val total = wrapped.size
        var done = 0
        val written = mutableListOf<String>()
        val days = mutableListOf<StagedDay>()
        for ((dayName, files) in grouped) {
            val sorted = files.sortedWith(Comparator { a, b -> PackNaming.naturalCompare(PackNaming.fileNameOf(a.first), PackNaming.fileNameOf(b.first)) })
            val tracks = mutableListOf<StagedTrack>()
            var order = 1
            for ((name, entry) in sorted) {
                if (shouldStop()) return rollbackAndFail(ctx, written, L.s(R.string.imp_err_cancelled))
                onProgress(L.s(R.string.imp_progress_extract_named, dayName), done, total)
                val st = try {
                    PackBlobWriter.writeBlob(zip, entry, name, order, written, space = space)
                } catch (e: InsufficientSpaceException) {
                    return rollbackAndFail(ctx, written, spaceError(e))
                }
                if (st == null) return rollbackAndFail(
                        ctx, written, L.s(R.string.imp_err_write_failed, name),
                )
                tracks.add(st)
                order++
                done++
            }
            if (tracks.isEmpty()) {
                return rollbackAndFail(ctx, written, L.s(R.string.imp_err_day_empty, dayName))
            }
            days.add(StagedDay(dayName, tracks))
        }
        onProgress(L.s(R.string.imp_progress_done), total, total)

        val name = wrapper ?: planNameDefault
        return Staged(
            ok = true,
            planName = name,
            wrapper = wrapper,
            days = days,
            sourceLabel = srcName,
            writtenBlobs = written,
            ignoredFiles = ignored,
            existingPlanId = existingPlanFor(ctx, name, srcName),
        )
    }

    /** 单日计划：所有音频进第 1 天。 */
    private suspend fun stageSingleDay(
        ctx: Context,
        audio: List<Pair<String, ZipEntry>>,
        planNameDefault: String,
        srcName: String,
        ignored: Int,
        zip: ZipFile,
        onProgress: (String, Int, Int) -> Unit,
        shouldStop: () -> Boolean,
        space: ImportSpaceGuard,
    ): Staged {
        val nested = audio.firstOrNull { it.first.contains("/") }
        if (nested != null) {
            return Staged(false, L.s(R.string.imp_err_single_nested, PackNaming.topUnitOf(nested.first)))
        }
        val sorted = audio.sortedWith(Comparator { a, b -> PackNaming.naturalCompare(PackNaming.fileNameOf(a.first), PackNaming.fileNameOf(b.first)) })
        val written = mutableListOf<String>()
        val tracks = mutableListOf<StagedTrack>()
        var order = 1
        for ((name, entry) in sorted) {
            if (shouldStop()) return rollbackAndFail(ctx, written, L.s(R.string.imp_err_cancelled))
            onProgress(L.s(R.string.imp_progress_extracting), order - 1, sorted.size)
            val st = try {
                PackBlobWriter.writeBlob(zip, entry, name, order, written, space = space)
            } catch (e: InsufficientSpaceException) {
                return rollbackAndFail(ctx, written, spaceError(e))
            } ?: return rollbackAndFail(ctx, written, L.s(R.string.imp_err_write_failed, name))
            tracks.add(st)
            order++
        }
        onProgress(L.s(R.string.imp_progress_done), sorted.size, sorted.size)
        return Staged(
            ok = true,
            planName = planNameDefault,
            days = listOf(StagedDay("", tracks)),
            sourceLabel = srcName,
            writtenBlobs = written,
            ignoredFiles = ignored,
            existingPlanId = existingPlanFor(ctx, planNameDefault, srcName),
        )
    }

    /** 每个音频一天（分集）。 */
    private suspend fun stagePerAudioDay(
        ctx: Context,
        audio: List<Pair<String, ZipEntry>>,
        planNameDefault: String,
        srcName: String,
        ignored: Int,
        zip: ZipFile,
        onProgress: (String, Int, Int) -> Unit,
        shouldStop: () -> Boolean,
        space: ImportSpaceGuard,
    ): Staged {
        val nested = audio.firstOrNull { it.first.contains("/") }
        if (nested != null) {
            return Staged(false, L.s(R.string.imp_err_per_audio_nested, PackNaming.topUnitOf(nested.first)))
        }
        val sorted = audio.sortedWith(Comparator { a, b -> PackNaming.naturalCompare(PackNaming.fileNameOf(a.first), PackNaming.fileNameOf(b.first)) })
        val written = mutableListOf<String>()
        val days = mutableListOf<StagedDay>()
        for ((idx, item) in sorted.withIndex()) {
            if (shouldStop()) return rollbackAndFail(ctx, written, L.s(R.string.imp_err_cancelled))
            onProgress(L.s(R.string.imp_progress_extracting), idx, sorted.size)
            val st = try {
                PackBlobWriter.writeBlob(zip, item.second, item.first, 1, written, space = space)
            } catch (e: InsufficientSpaceException) {
                return rollbackAndFail(ctx, written, spaceError(e))
            } ?: return rollbackAndFail(ctx, written, L.s(R.string.imp_err_write_failed, item.first))
            days.add(StagedDay(st.display, listOf(st)))
        }
        onProgress(L.s(R.string.imp_progress_done), sorted.size, sorted.size)
        return Staged(
            ok = true,
            planName = planNameDefault,
            days = days,
            sourceLabel = srcName,
            writtenBlobs = written,
            ignoredFiles = ignored,
            existingPlanId = existingPlanFor(ctx, planNameDefault, srcName),
        )
    }

    /** 按清单：完全按 pack.json。 */
    private suspend fun stageManifest(
        ctx: Context,
        audio: List<Pair<String, ZipEntry>>,
        planNameDefault: String,
        srcName: String,
        ignored: Int,
        zip: ZipFile,
        onProgress: (String, Int, Int) -> Unit,
        shouldStop: () -> Boolean,
        space: ImportSpaceGuard,
    ): Staged {
        val manifestEntry = zip.entries().asSequence()
            .firstOrNull { PackNaming.fileNameOf(PackNaming.normalizeName(it.name) ?: "").equals(MF, true) }
            ?: return Staged(false, L.s(R.string.imp_err_no_pack_json))
        val manifestPath = PackNaming.normalizeName(manifestEntry.name) ?: MF
        // pack.json 可能在某个外层包装目录里；里面的 file 是相对它所在目录的
        val manifestBase = manifestPath.substringBeforeLast('/', "")

        val json = runCatching {
            // pack.json 有界读取：超过 4 MiB 直接按无效清单处理（高压缩比 zip 不能让清单撑爆内存）。
            val text = zip.getInputStream(manifestEntry).use { input ->
                SecurityGuards.readUtf8Limited(input, SecurityGuards.MAX_MANIFEST_BYTES)
            } ?: return@runCatching null
            JSONObject(text)
        }.getOrNull() ?: return Staged(false, L.s(R.string.imp_err_json))

        val schema = json.optInt("schema", 1)
        if (schema > 1) return Staged(false, L.s(R.string.imp_err_schema, schema))

        // 资源包元信息：kind / official / id / version
        //   kind=uniform 是壁纸包，走资源管理里的壁纸导入，不该从音频入口进来
        val kind = json.optString("kind", KIND_AUDIO).ifBlank { KIND_AUDIO }
        if (kind == KIND_UNIFORM) {
            return Staged(false, L.s(R.string.imp_err_is_wallpaper))
        }
        if (kind != KIND_AUDIO) return Staged(false, L.s(R.string.imp_err_unknown_kind, kind))

        // 只有声明了 official=true 且 id 是内置课程 id 的包才覆盖内置课程表；
        // 用户自己打的包即使写了 official 也不认（见 docs/资源包拆分与导入收尾-交接.md §3.3）
        val official = json.optBoolean("official", false)
        val declaredId = json.optString("id").ifBlank { null }
        val packId = if (official && declaredId in BUILTIN_PLAN_IDS) declaredId else null
        val packVersion = json.optString("version")

        val name = json.optString("name").ifBlank { planNameDefault }
        val desc = json.optString("description")
        val daysArr = json.optJSONArray("days") ?: JSONArray()
        if (daysArr.length() == 0) return Staged(false, L.s(R.string.imp_err_no_days))

        val total = audio.size
        val written = mutableListOf<String>()
        var done = 0
        val days = mutableListOf<StagedDay>()

        for (i in 0 until daysArr.length()) {
            val d = daysArr.optJSONObject(i) ?: continue
            val title = d.optString("title")
            val tracksArr = d.optJSONArray("tracks") ?: return Staged(false, L.s(R.string.imp_err_day_no_tracks, i + 1))
            val tracks = mutableListOf<StagedTrack>()
            var order = 1
            for (j in 0 until tracksArr.length()) {
                val t = tracksArr.optJSONObject(j) ?: continue
                val rel = PackNaming.normalizeName(t.optString("file"))
                    ?: return Staged(false, L.s(R.string.imp_err_track_bad_path, i + 1, j + 1))
                val match = audio.firstOrNull {
                    it.first.equals(rel, true) ||
                        (manifestBase.isNotEmpty() && it.first.equals("$manifestBase/$rel", true))
                } ?: return Staged(false, L.s(R.string.imp_err_missing_file, rel, i + 1))
                if (shouldStop()) return rollbackAndFail(ctx, written, L.s(R.string.imp_err_cancelled))
                onProgress(L.s(R.string.imp_progress_extract_day, i + 1), done, total)
                val display = t.optString("display").ifBlank { PackNaming.stNameOf(rel) }
                val st = try {
                    PackBlobWriter.writeBlob(zip, match.second, rel, order, written, display, space)
                } catch (e: InsufficientSpaceException) {
                    return rollbackAndFail(ctx, written, spaceError(e))
                } ?: return rollbackAndFail(ctx, written, L.s(R.string.imp_err_write_failed, rel))
                tracks.add(st)
                order++
                done++
            }
            if (tracks.isEmpty()) return rollbackAndFail(ctx, written, L.s(R.string.imp_err_day_no_audio, i + 1))
            days.add(StagedDay(title, tracks))
        }
        onProgress(L.s(R.string.imp_progress_done), total, total)
        return Staged(
            ok = true,
            planName = name,
            description = desc,
            days = days,
            sourceLabel = srcName,
            writtenBlobs = written,
            ignoredFiles = ignored,
            existingPlanId = packId ?: existingPlanFor(ctx, name, srcName),
            kind = kind,
            packId = packId,
            official = official,
            packVersion = packVersion,
        )
    }

    /**
     * 多选入口：1 个 zip 走解压；多个音频文件直接落 blob；混选报错。
     * 逻辑在 PackUriImporter（本入口保留兼容）。
     */
    suspend fun stageUris(
        ctx: Context,
        uris: List<Uri>,
        template: Template,
        onProgress: (String, Int, Int) -> Unit = { _, _, _ -> },
        shouldStop: () -> Boolean = { false },
    ): PackImporter.Staged = PackUriImporter.stageUris(ctx, uris, template, onProgress, shouldStop)

    /** 对外：给界面拿文件名用。 */
    fun displayName(ctx: Context, uri: Uri): String? = queryName(ctx, uri)

    /** 编辑器「添加曲目」的结果：tracks 是要追加的曲目，written 是本次新写出的 blob（未保存就退出时要删）。 */
    data class AudioAddResult(val tracks: List<StagedTrack>, val written: List<String>)

    suspend fun importAudioTracks(ctx: Context, uris: List<Uri>): Result<AudioAddResult> =
        PackUriImporter.importAudioTracks(ctx, uris)

    /**
     * 把一个 zip 条目写成 content-addressed 的 blob，并读时长。
     *
     * @param written 出参：本次新写入的 blob（已存在的不入列，回滚时不该删）
     * @return 失败返回 null
     */
    internal fun rollbackAndFail(ctx: Context, written: List<String>, msg: String): Staged {
        rollback(ctx, written)
        return Staged(false, msg)
    }

    /** 放弃这次导入：删掉本次新写的 blob（不碰任何已存在的文件）。 */
    fun rollback(ctx: Context, written: List<String>) {
        val used = planBlobRefs(ctx)
        written.forEach { b -> if (b !in used) runCatching { AudioStore.fileOf(b).delete() } }
        ctx.cacheDir.listFiles { f -> f.name.startsWith("import-") && f.name.endsWith(".zip") }
            ?.forEach { runCatching { it.delete() } }
    }

    // ==========================================================
    // commit：写课程表
    // ==========================================================

    /** 把 stage 出来的结构落成课程（同 planId 覆盖 = 更新，进度保留到调用方决定）。 */
    fun commit(
        ctx: Context,
        planId: String,
        name: String,
        description: String,
        days: List<StagedDay>,
        sourceLabel: String,
    ): Boolean {
        if (days.isEmpty()) return false
        if (days.any { it.tracks.isEmpty() }) return false
        val planJson = buildPlanJson(planId, name, description, days)
        val planFile = File(plansDir(ctx), "$planId.json")
        val tmp = File(plansDir(ctx), "$planId.json.tmp")
        return runCatching {
            tmp.writeText(planJson, Charsets.UTF_8)
            if (!tmp.renameTo(planFile)) {
                planFile.writeText(planJson, Charsets.UTF_8)
                tmp.delete()
            }
            writeMeta(ctx, planId, name, days.size, days.sumOf { it.tracks.size },
                uniqueBytes(days), sourceLabel,
                days.flatMap { d -> d.tracks.map { it.blob } }.distinct())
            (ctx.applicationContext as? com.local.bambi.BambiApp)?.reloadPlans()
            true
        }.getOrDefault(false)
    }

    /** 编辑器保存：直接用现有 Plan 的结构（改名/调层级都在这里落盘）。 */
    fun savePlan(
        ctx: Context,
        plan: Plan,
        name: String,
        description: String,
        days: List<PlanDay>,
        clearProgress: Boolean,
    ): Boolean {
        if (days.isEmpty() || days.any { it.tracks.isEmpty() }) return false
        val staged = days.map { d ->
            StagedDay(
                d.title,
                d.tracks.mapIndexed { i, t ->
                    StagedTrack(i + 1, t.display, t.file, t.blob, t.sizeBytes, t.durationMs)
                },
            )
        }
        val planId = plan.id
        val json = buildPlanJson(planId, name, description, staged, durations = days)
        val planFile = File(plansDir(ctx), "$planId.json")
        val tmp = File(plansDir(ctx), "$planId.json.tmp")
        val ok = runCatching {
            tmp.writeText(json, Charsets.UTF_8)
            if (!tmp.renameTo(planFile)) {
                planFile.writeText(json, Charsets.UTF_8)
                tmp.delete()
            }
            true
        }.getOrDefault(false)
        if (!ok) return false
        if (clearProgress) runCatching { CourseRepository(ctx, planId).resetAll() }
        val meta = list(ctx).firstOrNull { it.planId == planId }
        writeMeta(
            ctx, planId, name, staged.size, staged.sumOf { it.tracks.size },
            uniqueBytes(staged),
            meta?.source ?: "", staged.flatMap { d -> d.tracks.map { it.blob } }.distinct(),
            importedAt = meta?.importedAt ?: System.currentTimeMillis(),
        )
        // 结构变了以后，没人引用的旧 blob 顺手回收
        val used = planBlobRefs(ctx)
        (meta?.blobs ?: emptyList()).forEach { b -> if (b !in used) runCatching { AudioStore.fileOf(b).delete() } }
        (ctx.applicationContext as? com.local.bambi.BambiApp)?.reloadPlans()
        return true
    }

    /** 编辑器里的一天（可编辑结构）。 */
    data class PlanDay(val title: String, val tracks: List<PlanTrack>)
    data class PlanTrack(
        val display: String,
        val file: String,
        val blob: String,
        val sizeBytes: Long,
        val durationMs: Long,
    )

    private fun buildPlanJson(
        planId: String,
        name: String,
        description: String,
        days: List<StagedDay>,
        durations: List<PlanDay>? = null,
    ): String {
        val root = JSONObject()
        root.put("id", planId)
        root.put("name", name)
        root.put("description", description)
        root.put("installed", true)
        root.put("imported", true)
        val tracksTotal = days.sumOf { it.tracks.size }
        val bytesTotal = days.sumOf { d -> d.tracks.sumOf { it.sizeBytes } }
        root.put("totalFiles", tracksTotal)
        root.put("totalBytes", bytesTotal)
        root.put("uniqueBlobs", days.flatMap { d -> d.tracks.map { it.blob } }.distinct().size)
        // uniqueBytes 才是真正占盘的大小（曲次累加会把重复曲目重复计一次）
        root.put("uniqueBytes", uniqueBytes(days))
        val daysArr = JSONArray()
        days.forEachIndexed { di, d ->
            val dj = JSONObject()
            dj.put("dayIndex", di + 1)
            dj.put("folder", "")
            dj.put("title", d.title)
            val ms = durations?.getOrNull(di)?.tracks?.sumOf { it.durationMs }
                ?: d.tracks.sumOf { it.durationMs }
            dj.put("durationMin", ((ms + 59_999L) / 60_000L).toInt())
            dj.put("available", true)
            val ta = JSONArray()
            d.tracks.forEachIndexed { ti, t ->
                val tj = JSONObject()
                tj.put("order", ti + 1)
                tj.put("sessionNo", ti + 1)
                tj.put("name", t.display)
                tj.put("display", t.display)
                tj.put("file", t.file)
                tj.put("blob", t.blob)
                    tj.put("size", t.sizeBytes)
                    // 每首的实测时长也存下来：编辑器/详情页要显示它，而且导出的课程表
                    // 不该再靠"标称时长"（自定义课程根本没有标称值）。
                    tj.put("duration", t.durationMs)
                    ta.put(tj)
            }
            dj.put("tracks", ta)
            daysArr.put(dj)
        }
        root.put("days", daysArr)
        return root.toString()
    }

    private fun writeMeta(
        ctx: Context,
        planId: String,
        name: String,
        days: Int,
        tracks: Int,
        bytes: Long,
        source: String,
        blobs: List<String>,
        importedAt: Long = System.currentTimeMillis(),
    ) {
        runCatching {
            val o = JSONObject()
                .put("planId", planId)
                .put("name", name)
                .put("days", days)
                .put("tracks", tracks)
                .put("bytes", bytes)
                .put("importedAt", importedAt)
                .put("source", source)
                .put("blobs", JSONArray(blobs))
            File(metaDir(ctx), "$planId.json").writeText(o.toString(), Charsets.UTF_8)
        }
    }

    // ==========================================================
    // 壁纸包
    // ==========================================================

    data class WallpaperResult(
        val ok: Boolean,
        val error: String? = null,
        /** 这次真正新写入的图（内容没见过的） */
        val copied: Int = 0,
        /** 内容已经在池子里的图（重复，直接跳过） */
        val skipped: Int = 0,
        /** 这套包的新版本不再引用、且别的包也没用，因而删掉的图 */
        val removed: Int = 0,
        val bytes: Long = 0,
        val packKey: String = "",
        /** 读取失败的条目数（加密 / 损坏 / 不是图片）。 */
        val failed: Int = 0,
        /** 排查用明细（异常原文 / 可用空间等）；只进 ImportDiag，不展示给玩家。 */
        val detail: String? = null,
    )


    suspend fun importWallpapers(
        ctx: Context,
        uri: Uri,
        onProgress: (String, Int, Int) -> Unit = { _, _, _ -> },
        shouldStop: () -> Boolean = { false },
    ): WallpaperResult = WallPackImporter.importWallpapers(ctx, uri, onProgress, shouldStop)

    fun isWallpaperImageUri(ctx: Context, uri: Uri): Boolean = WallPackImporter.isWallpaperImageUri(ctx, uri)

    suspend fun importWallpaperImages(
        ctx: Context,
        uris: List<Uri>,
        packKey: String?,
        packName: String?,
        onProgress: (String, Int, Int) -> Unit = { _, _, _ -> },
        shouldStop: () -> Boolean = { false },
    ): WallpaperResult = WallPackImporter.importWallpaperImages(ctx, uris, packKey, packName, onProgress, shouldStop)

    fun listWallPacks(ctx: Context): List<WallPack> = WallPackImporter.listWallPacks(ctx)

    fun setWallPackEnabled(ctx: Context, packKey: String, enabled: Boolean): Boolean =
        WallPackImporter.setWallPackEnabled(ctx, packKey, enabled)

    fun deleteWallPack(ctx: Context, packKey: String): Int = WallPackImporter.deleteWallPack(ctx, packKey)

    fun migrateWallpapersToHashed(ctx: Context): Int = WallPackImporter.migrateWallpapersToHashed(ctx)

    fun deleteWallpapers(ctx: Context): Int = WallPackImporter.deleteWallpapers(ctx)

    data class WallPack(
        val packKey: String,
        val name: String,
        val version: String,
        val importedAt: Long,
        val enabled: Boolean,
        val hashes: List<String>,
        val bytes: Long,
    )

    // ==========================================================
    // planId / 工具
    // ==========================================================

    /** planId 生成（纯逻辑在 PackNaming，保留对外入口）。 */
    fun planIdFor(name: String, existing: Set<String> = emptySet()): String = PackNaming.planIdFor(name, existing)

    /** 已存在同名导入课程时返回它的 planId（界面用来问"覆盖还是新建"）。 */
    internal fun existingPlanFor(ctx: Context, name: String, source: String): String? {
        // 同一个来源文件 + 同名 → 就是"再导入同一个包"，默认覆盖那一份（进度保留）
        list(ctx).firstOrNull { it.name == name && it.source == source }?.let { return it.planId }
        val id = planIdFor(name)
        return if (File(plansDir(ctx), "$id.json").isFile) id else null
    }

    fun nextFreePlanId(ctx: Context, name: String): String {
        val existing = (plansDir(ctx).listFiles() ?: emptyArray())
            .filter { it.name.endsWith(".json") }
            .map { it.name.removeSuffix(".json") }
            .toSet()
        return planIdFor(name, existing)
    }

    // ==========================================================
    // 文件 / zip 基础设施
    // ==========================================================

    private fun queryName(ctx: Context, uri: Uri): String? = runCatching {
        ctx.contentResolver.query(uri, null, null, null, null)?.use { c ->
            val idx = c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
            if (idx >= 0 && c.moveToFirst()) c.getString(idx) else null
        }
    }.getOrNull()?.takeIf { it.isNotBlank() }

    /** 某些 provider 的 AssetFileDescriptor.length 拿不到（-1），退一步问 OpenableColumns.SIZE。 */
    internal fun querySize(ctx: Context, uri: Uri): Long? = runCatching {
        ctx.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { c ->
            val idx = c.getColumnIndex(OpenableColumns.SIZE)
            if (idx >= 0 && c.moveToFirst() && !c.isNull(idx)) c.getLong(idx) else null
        }
    }.getOrNull()?.takeIf { it > 0 }

    /**
     * OpenDocument 系选择器返回的 URI 可以持久保留读权限；取一下，Activity 重建后也还能读。
     * GetContent 等来源不支持持久授权，失败就忽略（当次读取靠临时授权）。
     */
    fun takeReadPermission(ctx: Context, uris: List<Uri>) {
        uris.forEach { uri ->
            runCatching {
                ctx.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        }
    }

    internal fun copyUri(
        ctx: Context,
        uri: Uri,
        dest: File,
        onProgress: (String, Int, Int) -> Unit,
        shouldStop: () -> Boolean,
        errors: MutableList<Throwable>? = null,
        onBytes: ((Long) -> Unit)? = null,
    ): String? {
        return try {
            ctx.contentResolver.openInputStream(uri).use { input ->
                if (input == null) {
                    errors?.add(IllegalStateException("openInputStream returned null"))
                    return L.s(R.string.imp_err_unreadable)
                }
                FileOutputStream(dest).use { out ->
                    val buf = ByteArray(256 * 1024)
                    var total = 0L
                    while (true) {
                        if (shouldStop()) return L.s(R.string.imp_err_cancelled)
                        val n = input.read(buf)
                        if (n <= 0) break
                        out.write(buf, 0, n)
                        total += n
                        onBytes?.invoke(n.toLong())
                    }
                }
            }
            null
        } catch (e: InsufficientSpaceException) {
            dest.delete()
            throw e
        } catch (t: Throwable) {
            dest.delete()
            errors?.add(t)
            L.s(R.string.imp_err_unreadable)
        }
    }

    internal fun openZipWithCharset(file: File): Pair<ZipFile, java.nio.charset.Charset?>? {
        val utf8 = runCatching { ZipFile(file, Charsets.UTF_8) }.getOrNull()
        if (utf8 != null) {
            val bad = runCatching {
                utf8.entries().asSequence().any { it.name.contains('\uFFFD') }
            }.getOrDefault(false)
            if (!bad) return Pair(utf8, null)
            runCatching { utf8.close() }
        }
        val gbk = runCatching { ZipFile(file, java.nio.charset.Charset.forName("GBK")) }.getOrNull()
        return if (gbk != null) Pair(gbk, java.nio.charset.Charset.forName("GBK")) else null
    }

    /** 启动/导入前清掉上次中断残留的缓存 zip（只动 cacheDir 里我们自己的）。 */
    fun cleanupCache(ctx: Context) {
        runCatching {
            ctx.cacheDir.listFiles { f ->
                (f.name.startsWith("import-") || f.name.startsWith("wall-")) && f.name.endsWith(".zip")
            }
                ?.forEach { it.delete() }
        }
    }
}
