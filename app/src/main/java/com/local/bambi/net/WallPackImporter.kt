package com.local.bambi.net

import android.content.Context
import android.net.Uri
import android.os.StatFs
import com.local.bambi.R
import com.local.bambi.i18n.L
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

/**
 * 壁纸包导入/清单/迁移/删除（从 PackImporter.kt 拆出，逻辑与命名保持原样）。
 * 对外入口仍在 PackImporter（委托到这里）；纯命名工具在 PackNaming。
 */
internal object WallPackImporter {

    private val WALL_EXT = setOf("jpg", "jpeg", "png", "webp")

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
    ): PackImporter.WallpaperResult {
        PackImporter.cleanupCache(ctx)

        // 整次导入共用一个空间守卫（累计计数跨文件、不在每个图片开头清零）。
        val space = ImportSpaceGuard()
        try {
            space.start(ctx.filesDir)
        } catch (e: InsufficientSpaceException) {
            return PackImporter.WallpaperResult(
                ok = false,
                error = PackImporter.spaceError(e),
                detail = "insufficient free space before wallpaper import: free=${e.freeBytes}; required=${e.requiredBytes}",
            )
        }

        onProgress(L.s(R.string.imp_progress_check_space), 0, 1)
        val zipSize = runCatching {
            ctx.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length }
        }.getOrNull()?.takeIf { it > 0 } ?: PackImporter.querySize(ctx, uri) ?: -1L
        if (zipSize > 0) {
            val need = (zipSize * PackImporter.SPACE_FACTOR).toLong()
            val free = runCatching { StatFs(ctx.filesDir.absolutePath).availableBytes }.getOrDefault(Long.MAX_VALUE)
            if (free < need) {
                return PackImporter.WallpaperResult(false, L.s(R.string.imp_err_space, PackImporter.mb(need), PackImporter.mb(free)))
            }
        }

        val cacheFile = File(ctx.cacheDir, "wall-${System.currentTimeMillis()}.zip")
        val copyErrors = mutableListOf<Throwable>()
        try {
            space.beforeNewFile(ctx.cacheDir)
        } catch (e: InsufficientSpaceException) {
            return PackImporter.WallpaperResult(
                ok = false,
                error = PackImporter.spaceError(e),
                detail = "insufficient free space before copying zip to cache: free=${e.freeBytes}; required=${e.requiredBytes}",
            )
        }
        val copyErr = try {
            PackImporter.copyUri(
                ctx, uri, cacheFile, onProgress, shouldStop, copyErrors,
                onBytes = { n -> space.onBytesWritten(n, ctx.cacheDir) },
            )
        } catch (e: InsufficientSpaceException) {
            cacheFile.delete()
            return PackImporter.WallpaperResult(
                ok = false,
                error = PackImporter.spaceError(e),
                detail = "insufficient free space while copying zip to cache: free=${e.freeBytes}; required=${e.requiredBytes}",
            )
        }
        if (copyErr != null) {
            val err = copyErr
            val free = runCatching { StatFs(ctx.cacheDir.absolutePath).availableBytes }.getOrDefault(-1L)
            val why = if (copyErrors.isEmpty()) "openInputStream returned null"
            else copyErrors.joinToString("; ") { it.toString() }
            return PackImporter.WallpaperResult(
                false, err,
                detail = "copy to cache failed: $why; cacheFree=$free; zipSize=$zipSize",
            )
        }
        val opened = PackImporter.openZipWithCharset(cacheFile)
        if (opened == null) {
            cacheFile.delete()
            return PackImporter.WallpaperResult(false, L.s(R.string.imp_err_not_zip))
        }
        val zip = opened.first
        try {
            val entries = zip.entries().asSequence()
                .filter { !it.isDirectory }
                .mapNotNull { e ->
                    val n = PackNaming.normalizeName(e.name) ?: return@mapNotNull null
                    if (PackNaming.isJunk(n)) return@mapNotNull null
                    n to e
                }
                .filter { PackNaming.extOf(it.first) in WALL_EXT }
                .toList()
            if (entries.isEmpty()) return PackImporter.WallpaperResult(false, L.s(R.string.imp_err_no_images))

            // pack.json 可选：有就取 id / version / name
            val meta = readUniformMeta(zip)
            val cropsByHash = LinkedHashMap<String, com.local.bambi.immersive.WallCrop>()
            var packKey = meta?.id?.takeIf { it.isNotBlank() } ?: "uniform"
            // 没有 pack.json id 的壁纸包：第一次用 uniform；再导入一包就给独立 key，按包并存
            if (meta?.id.isNullOrBlank() && readUniformManifest(ctx, packKey).isNotEmpty()) {
                packKey = "uniform-${System.currentTimeMillis()}"
            }
            val keepEnabled = readUniformManifestEnabled(ctx, packKey)

            val dest = com.local.bambi.immersive.Uniform.wallpaperDir(ctx)
            val oldHashes = readUniformManifest(ctx, packKey)
            // 回滚保护：旧清单（含其它包）已经引用的文件即使被本次覆盖，也不能在失败清理时删掉。
            val hashesReferencedBefore = allUniformManifestHashes(ctx)
            var copied = 0
            var skipped = 0
            var failed = 0
            var bytes = 0L
            val newHashes = LinkedHashSet<String>()
            val createdInThisImport = ArrayList<File>()

            for ((i, p) in entries.withIndex()) {
                if (shouldStop()) return PackImporter.WallpaperResult(false, L.s(R.string.imp_err_cancelled), copied, skipped, 0, bytes, packKey)
                onProgress(L.s(R.string.imp_progress_wallpaper), i, entries.size)
                val origName = PackNaming.fileNameOf(p.first)
                if (com.local.bambi.immersive.Uniform.isReservedWallpaperName(origName)) {
                    skipped++
                    continue
                }
                val written = try {
                    writeWallpaperHashed(zip, p.second, dest, space)
                } catch (e: InsufficientSpaceException) {
                    // 中止整次导入：删掉本次已落盘的图片，旧清单/旧壁纸不受影响。
                    createdInThisImport
                        .filter { it.name !in hashesReferencedBefore }
                        .forEach { runCatching { it.delete() } }
                    return PackImporter.WallpaperResult(
                        ok = false,
                        error = PackImporter.spaceError(e),
                        copied = 0,
                        skipped = skipped,
                        removed = 0,
                        bytes = 0L,
                        packKey = packKey,
                        failed = failed,
                        detail = "insufficient space while extracting wallpaper: free=${e.freeBytes}; " +
                            "required=${e.requiredBytes}; rolledBack=${createdInThisImport.size}",
                    )
                }
                if (written == null) {
                    failed++
                    skipped++
                    continue
                }
                val (hashName, created) = written
                meta?.cropFor(p.first)?.let { cropsByHash[hashName] = it }
                val isNewInPack = newHashes.add(hashName)
                if (created) {
                    copied++          // 真正新写到磁盘上的
                    bytes += File(dest, hashName).length()
                    createdInThisImport.add(File(dest, hashName))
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
                return PackImporter.WallpaperResult(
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
            writeUniformManifest(ctx, packKey, newHashes.toList(), meta, keepEnabled, cropsByHash)

            // 旧清单有、新清单没有、别的包也没引用的 → 删掉
            var removed = 0
            val stillReferenced = allUniformManifestHashes(ctx) - newHashes
            (oldHashes - newHashes).forEach { h ->
                if (h !in stillReferenced) {
                    if (runCatching { File(dest, h).delete() }.getOrDefault(false)) removed++
                }
            }

            onProgress(L.s(R.string.imp_progress_done), entries.size, entries.size)
            return PackImporter.WallpaperResult(true, null, copied, skipped, removed, bytes, packKey, failed)
        } finally {
            runCatching { zip.close() }
            cacheFile.delete()
        }
    }

    /** 资源管理页用：选中的是不是一张壁纸图片（按名字后缀或 MIME）。 */
    fun isWallpaperImageUri(ctx: Context, uri: Uri): Boolean {
        val name = runCatching { PackImporter.displayName(ctx, uri) }.getOrNull().orEmpty()
        if (PackNaming.extOf(name) in WALL_EXT) return true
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
    ): PackImporter.WallpaperResult {
        if (uris.isEmpty()) return PackImporter.WallpaperResult(false, L.s(R.string.imp_err_no_files))
        PackImporter.cleanupCache(ctx)
        val dest = com.local.bambi.immersive.Uniform.wallpaperDir(ctx)
        val space = ImportSpaceGuard()
        try {
            space.start(dest)
        } catch (e: InsufficientSpaceException) {
            return PackImporter.WallpaperResult(
                ok = false,
                error = PackImporter.spaceError(e),
                detail = "insufficient free space before wallpaper import: free=${e.freeBytes}; required=${e.requiredBytes}",
            )
        }
        val existing = listWallPacks(ctx).firstOrNull { it.packKey == packKey }
        val key = existing?.packKey ?: "custom-${System.currentTimeMillis()}"
        val mf = File(packsDir(ctx), "${safeKey(key)}.json")
        val o = if (existing != null) {
            PackImporter.readJsonObject(ctx, mf, "wallpack", mf.name) ?: JSONObject()
        } else JSONObject()
        val hashes = LinkedHashSet<String>()
        o.optJSONArray("hashes")?.let { a -> for (i in 0 until a.length()) hashes.add(a.optString(i)) }

        var copied = 0
        var skipped = 0
        var failed = 0
        var bytes = 0L
        val copyErrors = mutableListOf<Throwable>()
        val createdInThisImport = ArrayList<File>()

        uris.forEachIndexed { index, uri ->
            if (shouldStop()) {
                return PackImporter.WallpaperResult(false, L.s(R.string.imp_err_cancelled), copied, skipped, 0, bytes, key, failed)
            }
            onProgress(L.s(R.string.imp_progress_wallpaper), index, uris.size)
            val srcName = runCatching { PackImporter.displayName(ctx, uri) }.getOrNull()
                ?: uri.lastPathSegment ?: "wallpaper-$index"
            val mime = runCatching { ctx.contentResolver.getType(uri) }.getOrNull()?.lowercase().orEmpty()
            val ext = PackNaming.extOf(srcName).takeIf { it in WALL_EXT } ?: when (mime) {
                "image/jpeg", "image/jpg" -> "jpg"
                "image/png" -> "png"
                "image/webp" -> "webp"
                else -> ""
            }
            if (ext.isEmpty()) { failed++; return@forEachIndexed }

            try {
                space.beforeNewFile(dest)
            } catch (e: InsufficientSpaceException) {
                createdInThisImport.forEach { runCatching { it.delete() } }
                return PackImporter.WallpaperResult(
                    ok = false,
                    error = PackImporter.spaceError(e),
                    copied = 0,
                    skipped = skipped,
                    removed = 0,
                    bytes = 0L,
                    packKey = key,
                    failed = failed,
                    detail = "insufficient space while importing wallpaper images: free=${e.freeBytes}; " +
                        "required=${e.requiredBytes}; rolledBack=${createdInThisImport.size}",
                )
            }
            val tmp = File(ctx.cacheDir, "wallimg-${System.currentTimeMillis()}-$index.tmp")
            val copiedErr = try {
                PackImporter.copyUri(
                    ctx, uri, tmp, { _, _, _ -> }, { shouldStop() }, copyErrors,
                    onBytes = { n -> space.onBytesWritten(n, dest) },
                )
            } catch (e: InsufficientSpaceException) {
                tmp.delete()
                createdInThisImport.forEach { runCatching { it.delete() } }
                return PackImporter.WallpaperResult(
                    ok = false,
                    error = PackImporter.spaceError(e),
                    copied = 0,
                    skipped = skipped,
                    removed = 0,
                    bytes = 0L,
                    packKey = key,
                    failed = failed,
                    detail = "insufficient space while importing wallpaper images: free=${e.freeBytes}; " +
                        "required=${e.requiredBytes}; rolledBack=${createdInThisImport.size}",
                )
            }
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
            val existedBefore = target.exists()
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
                if (!existedBefore) createdInThisImport.add(target)
            }
        }

        if (hashes.isEmpty()) {
            return PackImporter.WallpaperResult(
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
            return PackImporter.WallpaperResult(
                false, L.s(R.string.imp_err_write_failed, "wallpaper"),
                copied, skipped, 0, bytes, key, failed,
            )
        }
        return PackImporter.WallpaperResult(true, null, copied, skipped, 0, bytes, key, failed)
    }

    private data class UniformMeta(
        val id: String?,
        val name: String?,
        val version: String?,
        val wallpapers: JSONObject?,
    ) {
        /** 按原相对路径或文件名查裁剪元数据（pack.json 的 wallpapers 对象）。 */
        fun cropFor(path: String): com.local.bambi.immersive.WallCrop? {
            val w = wallpapers ?: return null
            val o = w.optJSONObject(path) ?: w.optJSONObject(path.substringAfterLast('/')) ?: return null
            return com.local.bambi.immersive.WallCrop.parse(o)
        }
    }

    private fun readUniformMeta(zip: ZipFile): UniformMeta? = runCatching {
        val e = zip.entries().asSequence()
            .firstOrNull { PackNaming.fileNameOf(PackNaming.normalizeName(it.name) ?: "").equals(PackImporter.MF, true) } ?: return null
        // pack.json 有界读取：超过 4 MiB 视为没有可用元数据，只按普通图片包导入，不 OOM。
        val text = zip.getInputStream(e).use { input ->
            SecurityGuards.readUtf8Limited(input, SecurityGuards.MAX_MANIFEST_BYTES)
        } ?: return null
        val o = JSONObject(text)
        if (o.optString("kind", PackImporter.KIND_UNIFORM) != PackImporter.KIND_UNIFORM) return null
        UniformMeta(
            id = o.optString("id").ifBlank { null },
            name = o.optString("name").ifBlank { null },
            version = o.optString("version").ifBlank { null },
            wallpapers = o.optJSONObject("wallpapers"),
        )
    }.getOrNull()

    private fun packsDir(ctx: Context) =
        File(com.local.bambi.immersive.Uniform.wallpaperDir(ctx), "_packs").apply { runCatching { mkdirs() } }

    private fun safeKey(k: String): String = k.replace(Regex("[^A-Za-z0-9_.-]"), "_").take(48)

    private fun readUniformManifest(ctx: Context, packKey: String): Set<String> {
        val f = File(packsDir(ctx), "${safeKey(packKey)}.json")
        if (!f.exists()) return emptySet()
        val o = PackImporter.readJsonObject(ctx, f, "wallpack", f.name) ?: return emptySet()
        val a = o.optJSONArray("hashes") ?: return emptySet()
        return (0 until a.length()).map { a.optString(it) }.toSet()
    }

    private fun writeUniformManifest(
        ctx: Context,
        packKey: String,
        hashes: List<String>,
        meta: UniformMeta?,
        enabled: Boolean = true,
        crops: Map<String, com.local.bambi.immersive.WallCrop> = emptyMap(),
    ) {
        runCatching {
            val cropsObj = JSONObject()
            crops.forEach { (k, v) -> cropsObj.put(k, v.toJson()) }
            val o = JSONObject()
                .put("packKey", packKey)
                .put("id", meta?.id ?: "")
                .put("name", meta?.name ?: "")
                .put("version", meta?.version ?: "")
                .put("importedAt", System.currentTimeMillis())
                .put("enabled", enabled)
                .put("hashes", JSONArray(hashes))
                .put("crops", cropsObj)
            File(packsDir(ctx), "${safeKey(packKey)}.json").writeText(o.toString(), Charsets.UTF_8)
        }
    }

    private fun allUniformManifestHashes(ctx: Context): Set<String> {
        val files = packsDir(ctx).listFiles { f -> f.isFile && f.name.endsWith(".json") } ?: return emptySet()
        return files.flatMap { f ->
            val o = PackImporter.readJsonObject(ctx, f, "wallpack", f.name) ?: return@flatMap emptyList<String>()
            val a = o.optJSONArray("hashes") ?: return@flatMap emptyList<String>()
            (0 until a.length()).map { a.optString(it) }
        }.toSet()
    }

    private fun readUniformManifestEnabled(ctx: Context, packKey: String): Boolean {
        val f = File(packsDir(ctx), "${safeKey(packKey)}.json")
        if (!f.exists()) return true
        val o = PackImporter.readJsonObject(ctx, f, "wallpack", f.name) ?: return true
        return o.optBoolean("enabled", true)
    }

    /** 资源管理页用：每个壁纸包的 key/名字/张数/占用/是否启用。 */
    fun listWallPacks(ctx: Context): List<PackImporter.WallPack> {
        val dest = com.local.bambi.immersive.Uniform.wallpaperDir(ctx)
        val files = runCatching {
            packsDir(ctx).listFiles { f -> f.isFile && f.name.endsWith(".json") }
        }.getOrNull() ?: return emptyList()
        return files.mapNotNull { f ->
            val o = PackImporter.readJsonObject(ctx, f, "wallpack", f.name) ?: return@mapNotNull null
            val a = o.optJSONArray("hashes") ?: JSONArray()
            val hashes = (0 until a.length()).map { a.optString(it) }
                .filter { it.isNotBlank() }.distinct()
            PackImporter.WallPack(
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
        val o = PackImporter.readJsonObject(ctx, f, "wallpack", f.name) ?: return false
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
                    PackNaming.extOf(x.name) in WALL_EXT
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
    private fun writeWallpaperHashed(
        zip: ZipFile,
        entry: ZipEntry,
        dest: File,
        space: ImportSpaceGuard,
    ): Pair<String, Boolean>? {
        val ext = PackNaming.extOf(entry.name).ifEmpty { "jpg" }
        val md = MessageDigest.getInstance("SHA-1")
        // 每个新文件写入前检查（抛 InsufficientSpaceException 时由导入循环中止整个导入）。
        space.beforeNewFile(dest)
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
                        space.onBytesWritten(n.toLong(), dest)
                    }
                }
            }
        } catch (e: InsufficientSpaceException) {
            tmp.delete()
            throw e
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
                if (PackNaming.extOf(f.name) !in WALL_EXT) return@forEach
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
                val target = File(dest, "$hash.${PackNaming.extOf(f.name)}")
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
                PackNaming.extOf(f.name) in WALL_EXT
            ) {
                if (runCatching { f.delete() }.getOrDefault(false)) n++
            }
        }
        return n
    }
}
