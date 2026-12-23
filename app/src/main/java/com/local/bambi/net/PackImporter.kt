package com.local.bambi.net

import android.content.Context
import android.content.Intent
import android.media.MediaMetadataRetriever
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
import java.security.MessageDigest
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

    private val AUDIO_EXT = setOf("mp3", "m4a", "aac", "ogg", "flac", "wav")
    private const val MF = "pack.json"
    private const val MAX_WRAPPER_STRIP = 8

    /** pack.json 的 kind */
    const val KIND_AUDIO = "audio"
    const val KIND_UNIFORM = "uniform"

    /** 内置课程 id：官方音频包只能写这三个（其余 id 一律按自定义处理） */
    val BUILTIN_PLAN_IDS = setOf("20day", "20day-en", "slavedoll9")

    /** 导入前的空间余量系数：zip 副本 + 解压后的音频，峰值约 2.2 倍 */
    private const val SPACE_FACTOR = 2.2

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
    private fun mb(bytes: Long): String {
        val b = bytes.coerceAtLeast(0)
        return if (b >= 1_073_741_824L) "%.1f GB".format(b / 1_073_741_824.0)
        else "%.1f MB".format(b / 1_048_576.0)
    }

    private fun plansDir(ctx: Context) = PlanLoader.importedDir(ctx)
    private fun metaDir(ctx: Context) = File(ctx.filesDir, "imported/meta").also { it.mkdirs() }

    /** 读持久化 JSON：读取失败/解析失败都进 DataHealth（损坏原文备份），调用方拿 null 跳过。 */
    private fun readJsonObject(ctx: Context, f: File, store: String, key: String): JSONObject? {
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
        val copy = copyUri(ctx, uri, cacheFile, onProgress, shouldStop)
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
                    val n = normalizeName(e.name) ?: return@mapNotNull null
                    if (n.endsWith("/") || n.isBlank() || isJunk(n)) return@mapNotNull null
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

            val audio = entries.filter { extOf(it.first) in AUDIO_EXT }
            val ignored = entries.size - audio.size
            if (audio.isEmpty()) return Staged(false, L.s(R.string.imp_err_no_audio, AUDIO_EXT.joinToString("/")))

            val planNameDefault = srcName.substringBeforeLast('.', srcName)
            val hasManifest = entries.any { fileNameOf(it.first).equals(MF, true) }
            val effective = if (template == Template.AUTO) {
                inferTemplate(audio.map { it.first }, hasManifest)
            } else {
                template
            }
            val result = when (effective) {
                Template.MULTI_DAY -> stageMultiDay(
                    ctx, audio, planNameDefault, srcName, ignored, zip, onProgress, shouldStop,
                )
                Template.SINGLE_DAY -> stageSingleDay(
                    ctx, audio, planNameDefault, srcName, ignored, zip, onProgress, shouldStop,
                )
                Template.ONE_AUDIO_PER_DAY -> stagePerAudioDay(
                    ctx, audio, planNameDefault, srcName, ignored, zip, onProgress, shouldStop,
                )
                Template.MANIFEST -> stageManifest(
                    ctx, audio, planNameDefault, srcName, ignored, zip, onProgress, shouldStop,
                )
                Template.AUTO -> stageSingleDay(
                    ctx, audio, planNameDefault, srcName, ignored, zip, onProgress, shouldStop,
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

    /**
     * 按包内结构猜模板。规则自上而下，命中即止：
     *
     *  1. 有 `pack.json` → MANIFEST（唯一确定的结构）
     *  2. 剥掉「所有人共用的外层包装目录」后，音频还带子目录 → MULTI_DAY（顶层目录 = 一天）
     *  3. 平铺，且多数名字带集数标记、首数 ≥ 3 → ONE_AUDIO_PER_DAY
     *  4. 其余 → SINGLE_DAY（全放一天，最保守：猜成"多天"比猜成"一天"更难收拾）
     */
    fun inferTemplate(audioNames: List<String>, hasManifest: Boolean): Template {
        if (hasManifest) return Template.MANIFEST
        val stripped = peelWrapper(audioNames)
        if (stripped.any { it.contains('/') }) return Template.MULTI_DAY
        val episodeLike = stripped.count { looksLikeEpisode(it) }
        return if (stripped.size >= 3 && episodeLike * 2 >= stripped.size) {
            Template.ONE_AUDIO_PER_DAY
        } else {
            Template.SINGLE_DAY
        }
    }

    /** 所有人同属一个目录时剥掉那一层（最多 8 层）；剥完只剩文件名就停。 */
    private fun peelWrapper(names: List<String>): List<String> {
        var cur = names
        var guard = 0
        while (guard++ < MAX_WRAPPER_STRIP) {
            val tops = cur.map { topUnitOf(it) }.distinct()
            if (tops.size != 1) break
            val only = tops.first()
            if (only.isBlank() || !cur.all { it.startsWith("$only/") }) break
            val next = cur.map { it.removePrefix("$only/") }
            if (next.none { it.contains('/') }) break   // 已经到「天」这一层
            cur = next
        }
        return cur
    }

    /** 「第 3 集」「EP03」「S01E02」「03 - 标题」这类集数标记。 */
    private val EPISODE_PATTERNS = listOf(
        Regex("第\\s*\\d+\\s*[集话回期节]"),
        Regex("(?i)(?:^|[^a-z])(?:ep|e)\\s*\\d{1,3}(?:[^0-9]|$)"),
        Regex("(?i)s\\d{1,2}\\s*e\\d{1,3}"),
        Regex("^\\d{1,3}(?:[\\s._-]|$)"),
    )

    private fun looksLikeEpisode(path: String): Boolean {
        val name = stNameOf(path)
        return EPISODE_PATTERNS.any { it.containsMatchIn(name) }
    }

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
    ): Staged {
        // 剥外层包装：所有条目同属一个目录就剥一层（最多 8 层），剥下来的名字当课程名
        var wrapped = audio
        var wrapper: String? = null
        var guard = 0
        while (guard++ < MAX_WRAPPER_STRIP) {
            val units = wrapped.map { topUnitOf(it.first) }.distinct()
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
        wrapped.forEach { p -> grouped.getOrPut(topUnitOf(p.first)) { mutableListOf() }.add(p) }
        if (grouped.isEmpty()) return Staged(false, L.s(R.string.imp_err_no_day_dirs))

        val total = wrapped.size
        var done = 0
        val written = mutableListOf<String>()
        val days = mutableListOf<StagedDay>()
        for ((dayName, files) in grouped) {
            val sorted = files.sortedWith(Comparator { a, b -> naturalCompare(fileNameOf(a.first), fileNameOf(b.first)) })
            val tracks = mutableListOf<StagedTrack>()
            var order = 1
            for ((name, entry) in sorted) {
                if (shouldStop()) return rollbackAndFail(ctx, written, L.s(R.string.imp_err_cancelled))
                onProgress(L.s(R.string.imp_progress_extract_named, dayName), done, total)
                val st = writeBlob(ctx, zip, entry, name, order, written)
                    ?: return rollbackAndFail(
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
    ): Staged {
        val nested = audio.firstOrNull { it.first.contains("/") }
        if (nested != null) {
            return Staged(false, L.s(R.string.imp_err_single_nested, topUnitOf(nested.first)))
        }
        val sorted = audio.sortedWith(Comparator { a, b -> naturalCompare(fileNameOf(a.first), fileNameOf(b.first)) })
        val written = mutableListOf<String>()
        val tracks = mutableListOf<StagedTrack>()
        var order = 1
        for ((name, entry) in sorted) {
            if (shouldStop()) return rollbackAndFail(ctx, written, L.s(R.string.imp_err_cancelled))
            onProgress(L.s(R.string.imp_progress_extracting), order - 1, sorted.size)
            val st = writeBlob(ctx, zip, entry, name, order, written)
                ?: return rollbackAndFail(ctx, written, L.s(R.string.imp_err_write_failed, name))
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
    ): Staged {
        val nested = audio.firstOrNull { it.first.contains("/") }
        if (nested != null) {
            return Staged(false, L.s(R.string.imp_err_per_audio_nested, topUnitOf(nested.first)))
        }
        val sorted = audio.sortedWith(Comparator { a, b -> naturalCompare(fileNameOf(a.first), fileNameOf(b.first)) })
        val written = mutableListOf<String>()
        val days = mutableListOf<StagedDay>()
        for ((idx, item) in sorted.withIndex()) {
            if (shouldStop()) return rollbackAndFail(ctx, written, L.s(R.string.imp_err_cancelled))
            onProgress(L.s(R.string.imp_progress_extracting), idx, sorted.size)
            val st = writeBlob(ctx, zip, item.second, item.first, 1, written)
                ?: return rollbackAndFail(ctx, written, L.s(R.string.imp_err_write_failed, item.first))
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
    ): Staged {
        val manifestEntry = zip.entries().asSequence()
            .firstOrNull { fileNameOf(normalizeName(it.name) ?: "").equals(MF, true) }
            ?: return Staged(false, L.s(R.string.imp_err_no_pack_json))
        val manifestPath = normalizeName(manifestEntry.name) ?: MF
        // pack.json 可能在某个外层包装目录里；里面的 file 是相对它所在目录的
        val manifestBase = manifestPath.substringBeforeLast('/', "")

        val json = runCatching {
            val text = zip.getInputStream(manifestEntry).bufferedReader(Charsets.UTF_8).use { it.readText() }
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
                val rel = normalizeName(t.optString("file"))
                    ?: return Staged(false, L.s(R.string.imp_err_track_bad_path, i + 1, j + 1))
                val match = audio.firstOrNull {
                    it.first.equals(rel, true) ||
                        (manifestBase.isNotEmpty() && it.first.equals("$manifestBase/$rel", true))
                } ?: return Staged(false, L.s(R.string.imp_err_missing_file, rel, i + 1))
                if (shouldStop()) return rollbackAndFail(ctx, written, L.s(R.string.imp_err_cancelled))
                onProgress(L.s(R.string.imp_progress_extract_day, i + 1), done, total)
                val display = t.optString("display").ifBlank { stNameOf(rel) }
                val st = writeBlob(ctx, zip, match.second, rel, order, written, display)
                    ?: return rollbackAndFail(ctx, written, L.s(R.string.imp_err_write_failed, rel))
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
     *
     * 界面只开一个「选择文件」，选到的东西决定走哪条 —— 模板仍然是先选的。
     */
    suspend fun stageUris(
        ctx: Context,
        uris: List<Uri>,
        template: Template,
        onProgress: (String, Int, Int) -> Unit = { _, _, _ -> },
        shouldStop: () -> Boolean = { false },
    ): Staged {
        if (uris.isEmpty()) return Staged(false, L.s(R.string.imp_err_no_files))
        val names = uris.mapIndexed { i, uri ->
            displayName(ctx, uri) ?: fallbackName(ctx, uri, i)
        }
        val zips = uris.filterIndexed { i, _ ->
            looksLikeZip(ctx, uris[i], names[i], runCatching { ctx.contentResolver.getType(uris[i]) }.getOrNull())
        }
        if (zips.isNotEmpty() && zips.size != uris.size) {
            return Staged(false, L.s(R.string.imp_err_one_zip))
        }
        if (zips.size > 1) return Staged(false, L.s(R.string.imp_err_one_zip))
        if (zips.size == 1) return stage(ctx, zips.first(), template, onProgress, shouldStop)
        // 全是音频文件
        val notAudio = names.filter { extOf(it) !in AUDIO_EXT }
        if (notAudio.isNotEmpty()) return Staged(false, L.s(R.string.imp_err_only_audio, notAudio.first()))
        // 直接选的音频没有目录结构，AUTO 只能落在「单日 / 每音频一天」之间
        val effective = if (template == Template.AUTO) inferTemplate(names, false) else template
        if (effective == Template.MULTI_DAY || effective == Template.MANIFEST) {
            return Staged(false, L.s(R.string.imp_err_needs_zip))
        }
        val result = stageAudioFiles(ctx, uris, names, effective, onProgress, shouldStop)
        return if (template == Template.AUTO) result.copy(detected = effective) else result
    }

    /** 某些文件来源（QQ / 微信 / 下载管理器）不返回 DISPLAY_NAME：按 MIME 给一个带正确扩展名的名字。 */
    private fun fallbackName(ctx: Context, uri: Uri, index: Int): String {
        val mime = runCatching { ctx.contentResolver.getType(uri) }.getOrNull().orEmpty().lowercase()
        val ext = when (mime) {
            "application/zip", "application/x-zip-compressed", "application/x-zip" -> "zip"
            "audio/mpeg", "audio/mp3", "audio/x-mpeg" -> "mp3"
            "audio/mp4", "audio/m4a", "audio/x-m4a" -> "m4a"
            "audio/aac", "audio/x-aac" -> "aac"
            "audio/ogg", "application/ogg" -> "ogg"
            "audio/flac", "audio/x-flac" -> "flac"
            "audio/wav", "audio/x-wav", "audio/wave" -> "wav"
            else -> uri.lastPathSegment?.substringAfterLast('.')?.takeIf { it.length in 1..5 } ?: "bin"
        }
        return "file-${index + 1}.$ext"
    }

    /**
     * 判断这个 Uri 是不是 zip：优先看扩展名与 MIME，最后偷看前 4 字节的 zip 魔数。
     * 部分文件选择器会给 zip 标成 application/octet-stream 且名字不带 .zip。
     */
    private fun looksLikeZip(ctx: Context, uri: Uri, name: String, mime: String?): Boolean {
        if (name.endsWith(".zip", true) || name.endsWith(".zipx", true)) return true
        if (!mime.isNullOrBlank() && mime.lowercase().contains("zip")) return true
        return runCatching {
            ctx.contentResolver.openInputStream(uri)?.use { input ->
                val b = ByteArray(4)
                val n = input.read(b)
                n >= 4 && b[0] == 0x50.toByte() && b[1] == 0x4B.toByte() &&
                    ((b[2].toInt() == 3 && b[3].toInt() == 4) ||
                        (b[2].toInt() == 5 && b[3].toInt() == 6) ||
                        (b[2].toInt() == 7 && b[3].toInt() == 8))
            } ?: false
        }.getOrDefault(false)
    }

    /** 直接选多个音频：不解压，逐个落 blob。 */
    private suspend fun stageAudioFiles(
        ctx: Context,
        uris: List<Uri>,
        names: List<String>,
        template: Template,
        onProgress: (String, Int, Int) -> Unit,
        shouldStop: () -> Boolean,
    ): Staged {
        val order = uris.indices.sortedWith(Comparator { a, b -> naturalCompare(names[a], names[b]) })
        val written = mutableListOf<String>()
        val firstName = names[order.first()]
        val planName = firstName.substringBeforeLast('.', firstName).ifBlank { L.s(R.string.imp_default_name) }
        val days = mutableListOf<StagedDay>()
        var idx = 0
        for (i in order) {
            if (shouldStop()) return rollbackAndFail(ctx, written, L.s(R.string.imp_err_cancelled))
            onProgress(L.s(R.string.imp_progress_reading, names[i]), idx, order.size)
            val st = writeBlobFrom(ctx, names[i], 1, written) {
                ctx.contentResolver.openInputStream(uris[i])
                    ?: throw java.io.IOException(L.s(R.string.imp_err_unreadable))
            } ?: return rollbackAndFail(ctx, written, L.s(R.string.imp_err_read_failed, names[i]))
            if (template == Template.ONE_AUDIO_PER_DAY) {
                days.add(StagedDay(st.display, listOf(st)))
            } else {
                // 单日计划：全部进第 1 天
                if (days.isEmpty()) days.add(StagedDay("", listOf(st)))
                else days[0] = days[0].copy(tracks = days[0].tracks + st.copy(order = days[0].tracks.size + 1))
            }
            idx++
        }
        onProgress(L.s(R.string.imp_progress_done), order.size, order.size)
        return Staged(
            ok = true,
            planName = planName,
            days = days,
            sourceLabel = firstName,
            writtenBlobs = written,
            existingPlanId = existingPlanFor(ctx, planName, firstName),
        )
    }

    /** 对外：给界面拿文件名用。 */
    fun displayName(ctx: Context, uri: Uri): String? = queryName(ctx, uri)

    /** 编辑器「添加曲目」的结果：tracks 是要追加的曲目，written 是本次新写出的 blob（未保存就退出时要删）。 */
    data class AudioAddResult(val tracks: List<StagedTrack>, val written: List<String>)

    /**
     * 编辑器「添加曲目」：把用户从手机里选的一组音频（mp3/m4a/aac/ogg/flac/wav）直接写成
     * content-addressed blob 并读时长。不新建课程、不改课程表；调用方把 tracks 追加到某一天，
     * 点保存后才写进 plan.json。失败时回滚本次新写入的 blob。
     */
    suspend fun importAudioTracks(ctx: Context, uris: List<Uri>): Result<AudioAddResult> {
        if (uris.isEmpty()) return Result.failure(IllegalStateException(L.s(R.string.imp_err_no_files)))
        val names = uris.mapIndexed { i, uri ->
            displayName(ctx, uri) ?: run {
                val mime = runCatching { ctx.contentResolver.getType(uri) }.getOrNull().orEmpty().lowercase()
                val ext = when (mime) {
                    "audio/mpeg", "audio/mp3", "audio/x-mpeg" -> "mp3"
                    "audio/mp4", "audio/m4a", "audio/x-m4a" -> "m4a"
                    "audio/aac", "audio/x-aac" -> "aac"
                    "audio/ogg", "application/ogg" -> "ogg"
                    "audio/flac", "audio/x-flac" -> "flac"
                    "audio/wav", "audio/x-wav", "audio/wave" -> "wav"
                    else -> "bin"
                }
                "audio-${i + 1}.$ext"
            }
        }
        val bad = names.firstOrNull { extOf(it) !in AUDIO_EXT }
        if (bad != null) return Result.failure(IllegalStateException(L.s(R.string.imp_err_only_audio, bad)))
        val order = uris.indices.sortedWith(Comparator { a, b -> naturalCompare(names[a], names[b]) })
        val written = mutableListOf<String>()
        val tracks = mutableListOf<StagedTrack>()
        for (i in order) {
            val st = try {
                writeBlobFrom(ctx, names[i], tracks.size + 1, written) {
                    ctx.contentResolver.openInputStream(uris[i])
                        ?: throw java.io.IOException(L.s(R.string.imp_err_unreadable))
                }
            } catch (t: Throwable) {
                rollback(ctx, written)
                return Result.failure(t)
            }
            if (st == null) {
                rollback(ctx, written)
                return Result.failure(IllegalStateException(L.s(R.string.imp_err_read_failed, names[i])))
            }
            tracks.add(st)
        }
        return Result.success(AudioAddResult(tracks, written))
    }


    /**
     * 把一个 zip 条目写成 content-addressed 的 blob，并读时长。
     *
     * @param written 出参：本次新写入的 blob（已存在的不入列，回滚时不该删）
     * @return 失败返回 null
     */
    private fun writeBlob(
        ctx: Context,
        zip: ZipFile,
        entry: ZipEntry,
        entryName: String,
        order: Int,
        written: MutableList<String>,
        displayOverride: String? = null,
    ): StagedTrack? = writeBlobFrom(ctx, entryName, order, written, displayOverride) {
        zip.getInputStream(entry)
    }

    /**
     * 把一条音频写成 content-addressed 的 blob，并读时长。
     *
     * @param written 出参：本次新写入的 blob（已存在的不入列，回滚时不该删）
     * @return 失败返回 null
     */
    private fun writeBlobFrom(
        ctx: Context,
        entryName: String,
        order: Int,
        written: MutableList<String>,
        displayOverride: String? = null,
        open: () -> java.io.InputStream,
    ): StagedTrack? {
        val ext = extOf(entryName).ifEmpty { "mp3" }
        val md = MessageDigest.getInstance("SHA-1")
        val tmp = File(AudioStore.blobDir, ".tmp-${System.nanoTime()}")
        var size = 0L
        try {
            open().use { input ->
                FileOutputStream(tmp).use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        md.update(buf, 0, n)
                        out.write(buf, 0, n)
                        size += n
                    }
                }
            }
        } catch (t: Throwable) {
            tmp.delete()
            return null
        }
        if (size <= 0) {
            tmp.delete()
            return null
        }
        val hash = md.digest().joinToString("") { "%02x".format(it) }.take(16)
        val blob = "$hash.$ext"
        val dest = AudioStore.fileOf(blob)
        if (dest.isFile && dest.length() == size) {
            tmp.delete()   // 已有同样内容：去重
        } else {
            if (!tmp.renameTo(dest)) {
                // 跨卷/占用时 rename 会失败：退化成复制
                runCatching {
                    tmp.copyTo(dest, overwrite = true)
                    tmp.delete()
                }.onFailure { tmp.delete(); return null }
            }
            written.add(blob)
        }
        val durationMs = durationOf(dest)
        val display = displayOverride?.ifBlank { null } ?: stNameOf(entryName)
        return StagedTrack(
            order = order,
            display = display,
            file = entryName,
            blob = blob,
            sizeBytes = size,
            durationMs = durationMs,
        )
    }

    private fun durationOf(f: File): Long = runCatching {
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(f.absolutePath)
            r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        } finally {
            runCatching { r.release() }
        }
    }.getOrDefault(0L)

    private fun rollbackAndFail(ctx: Context, written: List<String>, msg: String): Staged {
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

    /**
     * 导入壁纸包：**内容寻址**，文件名 = `<sha1 前 16 位>.<ext>`。
     *
     * 为什么不是「按原名存、同名覆盖」：
     *  - 壁纸包会越来越大，新版包和旧版包、不同包之间**大量重复**（同一张图换个名字/换个包再发一次）。
     *    内容寻址天然去重：同一份图只落一个文件，重复的直接跳过。
     *  - 换版本时不用「同名覆盖」这种脆弱规则：新版包引用了哪些图由清单说了算，
     *    旧清单里有、新清单里没有、**且别的包也没引用**的图才会被删掉。
     *
     * 每个包一份清单：`filesDir/uniform/_packs/<packKey>.json`
     * `packKey` 优先取 pack.json 的 `id`，没有就用 `uniform`（界面只有一个壁纸包分区）。
     *
     * 保留名（`preset_desk` / `preset_lock` / `preset` / `wallpaper.png` / `bell.mp3`）一律不收。
     * 空间检查与音频包同口径：算这次导入自己要写的空间（cache 副本 + 解压到 filesDir 的图）。
     */
    suspend fun importWallpapers(
        ctx: Context,
        uri: Uri,
        onProgress: (String, Int, Int) -> Unit = { _, _, _ -> },
        shouldStop: () -> Boolean = { false },
    ): WallpaperResult {
        cleanupCache(ctx)

        onProgress(L.s(R.string.imp_progress_check_space), 0, 1)
        val zipSize = runCatching {
            ctx.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length }
        }.getOrNull()?.takeIf { it > 0 } ?: querySize(ctx, uri) ?: -1L
        if (zipSize > 0) {
            val need = (zipSize * SPACE_FACTOR).toLong()
            val free = runCatching { StatFs(ctx.filesDir.absolutePath).availableBytes }.getOrDefault(Long.MAX_VALUE)
            if (free < need) {
                return WallpaperResult(false, L.s(R.string.imp_err_space, mb(need), mb(free)))
            }
        }

        val cacheFile = File(ctx.cacheDir, "wall-${System.currentTimeMillis()}.zip")
        val copyErrors = mutableListOf<Throwable>()
        copyUri(ctx, uri, cacheFile, onProgress, shouldStop, copyErrors)?.let { err ->
            val free = runCatching { StatFs(ctx.cacheDir.absolutePath).availableBytes }.getOrDefault(-1L)
            val why = if (copyErrors.isEmpty()) "openInputStream returned null"
            else copyErrors.joinToString("; ") { it.toString() }
            return WallpaperResult(
                false, err,
                detail = "copy to cache failed: $why; cacheFree=$free; zipSize=$zipSize",
            )
        }
        val opened = openZipWithCharset(cacheFile)
        if (opened == null) {
            cacheFile.delete()
            return WallpaperResult(false, L.s(R.string.imp_err_not_zip))
        }
        val zip = opened.first
        try {
            val entries = zip.entries().asSequence()
                .filter { !it.isDirectory }
                .mapNotNull { e ->
                    val n = normalizeName(e.name) ?: return@mapNotNull null
                    if (isJunk(n)) return@mapNotNull null
                    n to e
                }
                .filter { extOf(it.first) in WALL_EXT }
                .toList()
            if (entries.isEmpty()) return WallpaperResult(false, L.s(R.string.imp_err_no_images))

            // pack.json 可选：有就取 id / version / name
            val meta = readUniformMeta(zip)
            var packKey = meta?.id?.takeIf { it.isNotBlank() } ?: "uniform"
            // 没有 pack.json id 的壁纸包：第一次用 uniform；再导入一包就给独立 key，按包并存
            if (meta?.id.isNullOrBlank() && readUniformManifest(ctx, packKey).isNotEmpty()) {
                packKey = "uniform-${System.currentTimeMillis()}"
            }
            val keepEnabled = readUniformManifestEnabled(ctx, packKey)

            val dest = com.local.bambi.immersive.Uniform.wallpaperDir(ctx)
            val oldHashes = readUniformManifest(ctx, packKey)
            var copied = 0
            var skipped = 0
            var failed = 0
            var bytes = 0L
            val newHashes = LinkedHashSet<String>()

            for ((i, p) in entries.withIndex()) {
                if (shouldStop()) return WallpaperResult(false, L.s(R.string.imp_err_cancelled), copied, skipped, 0, bytes, packKey)
                onProgress(L.s(R.string.imp_progress_wallpaper), i, entries.size)
                val origName = fileNameOf(p.first)
                if (com.local.bambi.immersive.Uniform.isReservedWallpaperName(origName)) {
                    skipped++
                    continue
                }
                val written = writeWallpaperHashed(zip, p.second, dest) ?: run {
                    failed++
                    skipped++
                    continue
                }
                val (hashName, created) = written
                val isNewInPack = newHashes.add(hashName)
                if (created) {
                    copied++          // 真正新写到磁盘上的
                    bytes += File(dest, hashName).length()
                } else if (!isNewInPack) {
                    skipped++         // 同一个包内部就有重复
                } else {
                    // 内容已在池子里：不算新增、也不算失败
                    skipped++
                }
            }

            // 一个图都没读出来（常见：加密 zip / 下载未完成 / 内容不是图片）：
            // 不能写空清单并假装成功 —— 必须把真实原因报给用户和诊断日志。
            if (newHashes.isEmpty()) {
                return WallpaperResult(
                    ok = false,
                    error = L.s(R.string.imp_err_wall_none_written, failed),
                    copied = 0,
                    skipped = skipped,
                    removed = 0,
                    bytes = 0L,
                    packKey = packKey,
                    failed = failed,
                )
            }

            // 写清单（覆盖这套包的旧清单）
            writeUniformManifest(ctx, packKey, newHashes.toList(), meta, keepEnabled)

            // 旧清单有、新清单没有、别的包也没引用的 → 删掉
            var removed = 0
            val stillReferenced = allUniformManifestHashes(ctx) - newHashes
            (oldHashes - newHashes).forEach { h ->
                if (h !in stillReferenced) {
                    if (runCatching { File(dest, h).delete() }.getOrDefault(false)) removed++
                }
            }

            onProgress(L.s(R.string.imp_progress_done), entries.size, entries.size)
            return WallpaperResult(true, null, copied, skipped, removed, bytes, packKey, failed)
        } finally {
            runCatching { zip.close() }
            cacheFile.delete()
        }
    }

    /** 资源管理页用：选中的是不是一张壁纸图片（按名字后缀或 MIME）。 */
    fun isWallpaperImageUri(ctx: Context, uri: Uri): Boolean {
        val name = runCatching { displayName(ctx, uri) }.getOrNull().orEmpty()
        if (extOf(name) in WALL_EXT) return true
        val mime = runCatching { ctx.contentResolver.getType(uri) }.getOrNull()?.lowercase().orEmpty()
        return mime == "image/jpeg" || mime == "image/jpg" || mime == "image/png" || mime == "image/webp"
    }

    /**
     * 导入一张或多张零散的壁纸图片（不要求 zip）。
     *
     * [packKey] 指向已有壁纸包 → 把图片追加到那个包；packKey 为空 / 找不到 →
     * 用 [packName]（空则用默认名）新建一个壁纸包。图片仍按内容寻址落盘，天然去重。
     */
    suspend fun importWallpaperImages(
        ctx: Context,
        uris: List<Uri>,
        packKey: String?,
        packName: String?,
        onProgress: (String, Int, Int) -> Unit = { _, _, _ -> },
        shouldStop: () -> Boolean = { false },
    ): WallpaperResult {
        if (uris.isEmpty()) return WallpaperResult(false, L.s(R.string.imp_err_no_files))
        cleanupCache(ctx)
        val dest = com.local.bambi.immersive.Uniform.wallpaperDir(ctx)
        val existing = listWallPacks(ctx).firstOrNull { it.packKey == packKey }
        val key = existing?.packKey ?: "custom-${System.currentTimeMillis()}"
        val mf = File(packsDir(ctx), "${safeKey(key)}.json")
        val o = if (existing != null) {
            readJsonObject(ctx, mf, "wallpack", mf.name) ?: JSONObject()
        } else JSONObject()
        val hashes = LinkedHashSet<String>()
        o.optJSONArray("hashes")?.let { a -> for (i in 0 until a.length()) hashes.add(a.optString(i)) }

        var copied = 0
        var skipped = 0
        var failed = 0
        var bytes = 0L
        val copyErrors = mutableListOf<Throwable>()

        uris.forEachIndexed { index, uri ->
            if (shouldStop()) {
                return WallpaperResult(false, L.s(R.string.imp_err_cancelled), copied, skipped, 0, bytes, key, failed)
            }
            onProgress(L.s(R.string.imp_progress_wallpaper), index, uris.size)
            val srcName = runCatching { displayName(ctx, uri) }.getOrNull()
                ?: uri.lastPathSegment ?: "wallpaper-$index"
            val mime = runCatching { ctx.contentResolver.getType(uri) }.getOrNull()?.lowercase().orEmpty()
            val ext = extOf(srcName).takeIf { it in WALL_EXT } ?: when (mime) {
                "image/jpeg", "image/jpg" -> "jpg"
                "image/png" -> "png"
                "image/webp" -> "webp"
                else -> ""
            }
            if (ext.isEmpty()) { failed++; return@forEachIndexed }

            val tmp = File(ctx.cacheDir, "wallimg-${System.currentTimeMillis()}-$index.tmp")
            val copiedErr = copyUri(ctx, uri, tmp, { _, _, _ -> }, { shouldStop() }, copyErrors)
            if (copiedErr != null) {
                tmp.delete()
                failed++
                return@forEachIndexed
            }
            if (tmp.length() <= 0L) {
                tmp.delete()
                failed++
                return@forEachIndexed
            }
            val md = MessageDigest.getInstance("SHA-1")
            try {
                tmp.inputStream().use { input ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        md.update(buf, 0, n)
                    }
                }
            } catch (t: Throwable) {
                tmp.delete()
                failed++
                return@forEachIndexed
            }
            val hash = md.digest().joinToString("") { "%02x".format(it) }.take(16)
            val fileName = "$hash.$ext"
            val target = File(dest, fileName)
            if (target.isFile && target.length() == tmp.length()) {
                tmp.delete()
                if (!hashes.add(fileName)) skipped++
            } else {
                if (!tmp.renameTo(target)) {
                    val movedOk = runCatching { tmp.copyTo(target, overwrite = true); true }.getOrDefault(false)
                    tmp.delete()
                    if (!movedOk) {
                        failed++
                        return@forEachIndexed
                    }
                }
                copied++
                bytes += target.length()
                hashes.add(fileName)
            }
        }

        if (hashes.isEmpty()) {
            return WallpaperResult(
                false, L.s(R.string.imp_err_wall_none_written, failed),
                0, skipped, 0, 0L, key, failed,
                detail = copyErrors.joinToString("; ") { it.toString() }.takeIf { it.isNotBlank() },
            )
        }
        if (existing == null) {
            o.put("id", "")
            o.put("name", packName?.trim().orEmpty().ifEmpty { L.s(R.string.res_wall_single_default) })
            o.put("version", "")
            o.put("enabled", true)
        }
        if (!o.has("enabled")) o.put("enabled", true)
        o.put("packKey", key)
        o.put("importedAt", System.currentTimeMillis())
        o.put("hashes", JSONArray(hashes))
        val wrote = runCatching { mf.writeText(o.toString(), Charsets.UTF_8); true }.getOrDefault(false)
        if (!wrote) {
            return WallpaperResult(
                false, L.s(R.string.imp_err_write_failed, "wallpaper"),
                copied, skipped, 0, bytes, key, failed,
            )
        }
        return WallpaperResult(true, null, copied, skipped, 0, bytes, key, failed)
    }

    private data class UniformMeta(val id: String?, val name: String?, val version: String?)

    private fun readUniformMeta(zip: ZipFile): UniformMeta? = runCatching {
        val e = zip.entries().asSequence()
            .firstOrNull { fileNameOf(normalizeName(it.name) ?: "").equals(MF, true) } ?: return null
        val text = zip.getInputStream(e).bufferedReader(Charsets.UTF_8).use { it.readText() }
        val o = JSONObject(text)
        if (o.optString("kind", KIND_UNIFORM) != KIND_UNIFORM) return null
        UniformMeta(
            id = o.optString("id").ifBlank { null },
            name = o.optString("name").ifBlank { null },
            version = o.optString("version").ifBlank { null },
        )
    }.getOrNull()

    private fun packsDir(ctx: Context) =
        File(com.local.bambi.immersive.Uniform.wallpaperDir(ctx), "_packs").apply { runCatching { mkdirs() } }

    private fun safeKey(k: String): String = k.replace(Regex("[^A-Za-z0-9_.-]"), "_").take(48)

    private fun readUniformManifest(ctx: Context, packKey: String): Set<String> {
        val f = File(packsDir(ctx), "${safeKey(packKey)}.json")
        if (!f.exists()) return emptySet()
        val o = readJsonObject(ctx, f, "wallpack", f.name) ?: return emptySet()
        val a = o.optJSONArray("hashes") ?: return emptySet()
        return (0 until a.length()).map { a.optString(it) }.toSet()
    }

    private fun writeUniformManifest(
        ctx: Context,
        packKey: String,
        hashes: List<String>,
        meta: UniformMeta?,
        enabled: Boolean = true,
    ) {
        runCatching {
            val o = JSONObject()
                .put("packKey", packKey)
                .put("id", meta?.id ?: "")
                .put("name", meta?.name ?: "")
                .put("version", meta?.version ?: "")
                .put("importedAt", System.currentTimeMillis())
                .put("enabled", enabled)
                .put("hashes", JSONArray(hashes))
            File(packsDir(ctx), "${safeKey(packKey)}.json").writeText(o.toString(), Charsets.UTF_8)
        }
    }

    private fun allUniformManifestHashes(ctx: Context): Set<String> {
        val files = packsDir(ctx).listFiles { f -> f.isFile && f.name.endsWith(".json") } ?: return emptySet()
        return files.flatMap { f ->
            val o = readJsonObject(ctx, f, "wallpack", f.name) ?: return@flatMap emptyList<String>()
            val a = o.optJSONArray("hashes") ?: return@flatMap emptyList<String>()
            (0 until a.length()).map { a.optString(it) }
        }.toSet()
    }

    private fun readUniformManifestEnabled(ctx: Context, packKey: String): Boolean {
        val f = File(packsDir(ctx), "${safeKey(packKey)}.json")
        if (!f.exists()) return true
        val o = readJsonObject(ctx, f, "wallpack", f.name) ?: return true
        return o.optBoolean("enabled", true)
    }

    /** 资源管理页用：每个壁纸包的 key/名字/张数/占用/是否启用。 */
    data class WallPack(
        val packKey: String,
        val name: String,
        val version: String,
        val importedAt: Long,
        val enabled: Boolean,
        val hashes: List<String>,
        val bytes: Long,
    )

    fun listWallPacks(ctx: Context): List<WallPack> {
        val dest = com.local.bambi.immersive.Uniform.wallpaperDir(ctx)
        val files = runCatching {
            packsDir(ctx).listFiles { f -> f.isFile && f.name.endsWith(".json") }
        }.getOrNull() ?: return emptyList()
        return files.mapNotNull { f ->
            val o = readJsonObject(ctx, f, "wallpack", f.name) ?: return@mapNotNull null
            val a = o.optJSONArray("hashes") ?: JSONArray()
            val hashes = (0 until a.length()).map { a.optString(it) }
                .filter { it.isNotBlank() }.distinct()
            WallPack(
                packKey = o.optString("packKey").ifBlank { f.name.removeSuffix(".json") },
                name = o.optString("name"),
                version = o.optString("version"),
                importedAt = o.optLong("importedAt", 0L),
                enabled = o.optBoolean("enabled", true),
                hashes = hashes,
                bytes = hashes.sumOf { h -> File(dest, h).length() },
            )
        }.sortedByDescending { it.importedAt }
    }

    /** 启用/停用某个壁纸包；只改清单里的 enabled，不删文件。 */
    fun setWallPackEnabled(ctx: Context, packKey: String, enabled: Boolean): Boolean {
        val f = File(packsDir(ctx), "${safeKey(packKey)}.json")
        if (!f.isFile) return false
        val o = readJsonObject(ctx, f, "wallpack", f.name) ?: return false
        return runCatching {
            o.put("enabled", enabled)
            f.writeText(o.toString(), Charsets.UTF_8)
            true
        }.getOrDefault(false)
    }

    /** 只删一个壁纸包；共享给其它包的图不删，没有任何包再引用时才删图。 */
    fun deleteWallPack(ctx: Context, packKey: String): Int {
        val f = File(packsDir(ctx), "${safeKey(packKey)}.json")
        if (!f.isFile) return 0
        val old = readUniformManifest(ctx, packKey)
        if (!f.delete()) return 0
        val dest = com.local.bambi.immersive.Uniform.wallpaperDir(ctx)
        val still = allUniformManifestHashes(ctx)
        var n = 0
        old.filter { it !in still }.forEach { h ->
            if (runCatching { File(dest, h).delete() }.getOrDefault(false)) n++
        }
        // 删掉最后一个带清单的包后，旧版没有清单的散图也一并清掉，避免它们又变成池子
        val anyManifest = packsDir(ctx).listFiles { x -> x.isFile && x.name.endsWith(".json") }
            ?.isNotEmpty() == true
        if (!anyManifest) {
            dest.listFiles()?.forEach { x ->
                if (x.isFile && !com.local.bambi.immersive.Uniform.isReservedWallpaperName(x.name) &&
                    extOf(x.name) in WALL_EXT
                ) {
                    if (runCatching { x.delete() }.getOrDefault(false)) n++
                }
            }
        }
        return n
    }

    /**
     * 把一张图按内容写成 `<sha1-16>.<ext>`。
     * 返回 `(文件名, 是否真的新写了一份)`：内容已在池子里时复用原文件，不重复写盘。
     */
    private fun writeWallpaperHashed(zip: ZipFile, entry: ZipEntry, dest: File): Pair<String, Boolean>? {
        val ext = extOf(entry.name).ifEmpty { "jpg" }
        val md = MessageDigest.getInstance("SHA-1")
        val tmp = File(dest, ".tmp-${System.nanoTime()}")
        try {
            zip.getInputStream(entry).use { input ->
                FileOutputStream(tmp).use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        md.update(buf, 0, n)
                        out.write(buf, 0, n)
                    }
                }
            }
        } catch (t: Throwable) {
            tmp.delete()
            return null
        }
        if (tmp.length() <= 0L) {
            tmp.delete()
            return null
        }
        val hash = md.digest().joinToString("") { "%02x".format(it) }.take(16)
        val name = "$hash.$ext"
        val target = File(dest, name)
        var created = false
        if (target.isFile && target.length() == tmp.length()) {
            tmp.delete()          // 内容已经有了：去重
        } else if (tmp.renameTo(target)) {
            created = true
        } else {
            runCatching { tmp.copyTo(target, overwrite = true); tmp.delete() }
                .onFailure { tmp.delete(); return null }
            created = true
        }
        return name to created
    }

    /**
     * 老版本装的是 `001.jpg` 这种**按原名**存的图（394 张）。
     * 迁移成内容寻址：算哈希改名；同内容的多份合成一份。只做一次，失败不影响使用
     * （池子扫的是"目录下所有图片"，两种命名都能被抽到）。
     */
    fun migrateWallpapersToHashed(ctx: Context): Int {
        val dest = com.local.bambi.immersive.Uniform.wallpaperDir(ctx)
        val hashed = Regex("^[0-9a-f]{16}\\.[A-Za-z0-9]+$")
        var moved = 0
        dest.listFiles()?.forEach { f ->
            if (!f.isFile) return@forEach
            if (!hashed.matches(f.name)) {
                if (extOf(f.name) !in WALL_EXT) return@forEach
                if (com.local.bambi.immersive.Uniform.isReservedWallpaperName(f.name)) return@forEach
                val md = MessageDigest.getInstance("SHA-1")
                runCatching {
                    f.inputStream().use { input ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            val n = input.read(buf)
                            if (n <= 0) break
                            md.update(buf, 0, n)
                        }
                    }
                }
                val hash = md.digest().joinToString("") { "%02x".format(it) }.take(16)
                val target = File(dest, "$hash.${extOf(f.name)}")
                if (target.exists()) {
                    f.delete()          // 同内容已有一份
                } else if (f.renameTo(target)) {
                    moved++
                }
            }
        }
        return moved
    }

    /** 删除壁纸池：删清单 + 清单引用的图 + 老式按名存的图；保留常驻壁纸与快照。 */
    fun deleteWallpapers(ctx: Context): Int {
        val dest = com.local.bambi.immersive.Uniform.wallpaperDir(ctx)
        val refs = allUniformManifestHashes(ctx)
        var n = 0
        refs.forEach { h ->
            if (runCatching { File(dest, h).delete() }.getOrDefault(false)) n++
        }
        packsDir(ctx).listFiles()?.forEach { it.delete() }
        // 兜底：清单存在之前留下的按名文件
        dest.listFiles()?.forEach { f ->
            if (f.isFile && !com.local.bambi.immersive.Uniform.isReservedWallpaperName(f.name) &&
                extOf(f.name) in WALL_EXT
            ) {
                if (runCatching { f.delete() }.getOrDefault(false)) n++
            }
        }
        return n
    }

    private val WALL_EXT = setOf("jpg", "jpeg", "png", "webp")

    // ==========================================================
    // planId / 工具
    // ==========================================================

    private val BUILTIN_IDS = setOf("20day", "20day-en", "slavedoll9")

    /**
     * 生成 planId：`imp-<slug>`。
     *
     * 必须有确定性 —— 同一个包再导入要落到同一个 id（覆盖更新、进度保留）。
     * 中文名没法塞进文件名/键名，直接取名字的 SHA-1 前 8 位。
     */
    fun planIdFor(name: String, existing: Set<String> = emptySet()): String {
        val slug = name.lowercase()
            .map { if (it in 'a'..'z' || it in '0'..'9') it else '-' }
            .joinToString("")
            .replace(Regex("-+"), "-")
            .trim('-')
            .take(24)
        val base = if (slug.length >= 2) "imp-$slug" else "imp-" + shortHash(name)
        if (base !in BUILTIN_IDS && base !in existing) return base
        var i = 2
        while ("$base-$i" in existing) i++
        return "$base-$i"
    }

    /** 已存在同名导入课程时返回它的 planId（界面用来问"覆盖还是新建"）。 */
    private fun existingPlanFor(ctx: Context, name: String, source: String): String? {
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

    private fun shortHash(s: String): String =
        MessageDigest.getInstance("SHA-1").digest(s.toByteArray())
            .joinToString("") { "%02x".format(it) }.take(8)

    private fun normalizeName(raw: String): String? {
        if (raw.isBlank()) return null
        var n = raw.replace('\\', '/').trim()
        while (n.startsWith("./")) n = n.substring(2)
        n = n.trimStart('/')
        if (n.isBlank()) return null
        if (n.contains("..")) return null
        return n
    }

    /** macOS/Windows 打 zip 时塞进来的垃圾条目，不是用户的内容。 */
    private fun isJunk(path: String): Boolean {
        val segs = path.split('/')
        if (segs.firstOrNull()?.equals("__MACOSX", true) == true) return true
        if (segs.any { it.startsWith(".") }) return true
        val f = fileNameOf(path).lowercase()
        return f == "thumbs.db" || f == "desktop.ini"
    }

    private fun topUnitOf(path: String): String {
        val i = path.indexOf('/')
        return if (i < 0) path else path.substring(0, i)
    }

    private fun fileNameOf(path: String): String = path.substringAfterLast('/')

    private fun extOf(path: String): String = path.substringAfterLast('.', "").lowercase()

    private fun stNameOf(path: String): String = fileNameOf(path).substringBeforeLast('.', fileNameOf(path))

    /** 自然排序：2 在 10 前面。 */
    private fun naturalCompare(a: String, b: String): Int {
        var i = 0
        var j = 0
        while (i < a.length && j < b.length) {
            val ca = a[i]
            val cb = b[j]
            if (ca.isDigit() && cb.isDigit()) {
                var x = i
                while (x < a.length && a[x].isDigit()) x++
                var y = j
                while (y < b.length && b[y].isDigit()) y++
                val na = a.substring(i, x).trimStart('0').ifEmpty { "0" }
                val nb = b.substring(j, y).trimStart('0').ifEmpty { "0" }
                val c = if (na.length != nb.length) na.length - nb.length else na.compareTo(nb)
                if (c != 0) return c
                i = x
                j = y
            } else {
                val c = ca.lowercaseChar().compareTo(cb.lowercaseChar())
                if (c != 0) return c
                i++
                j++
            }
        }
        return (a.length - i) - (b.length - j)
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
    private fun querySize(ctx: Context, uri: Uri): Long? = runCatching {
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

    private fun copyUri(
        ctx: Context,
        uri: Uri,
        dest: File,
        onProgress: (String, Int, Int) -> Unit,
        shouldStop: () -> Boolean,
        errors: MutableList<Throwable>? = null,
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
                    }
                }
            }
            null
        } catch (t: Throwable) {
            dest.delete()
            errors?.add(t)
            L.s(R.string.imp_err_unreadable)
        }
    }

    private fun openZipWithCharset(file: File): Pair<ZipFile, java.nio.charset.Charset?>? {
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
