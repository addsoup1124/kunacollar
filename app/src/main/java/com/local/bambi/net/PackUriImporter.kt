package com.local.bambi.net

import android.content.Context
import android.net.Uri
import com.local.bambi.R
import com.local.bambi.i18n.L

/**
 * 多选/散选音频入口的 staging（从 PackImporter.kt 拆出，逻辑原样）：
 * zip/音频判定、文件名兜底、直接多选音频落 blob。对外 PackImporter.stageUris / importAudioTracks 委托到这里。
 */
internal object PackUriImporter {

    /**
     * 多选入口：1 个 zip 走解压；多个音频文件直接落 blob；混选报错。
     *
     * 界面只开一个「选择文件」，选到的东西决定走哪条 —— 模板仍然是先选的。
     */
    suspend fun stageUris(
        ctx: Context,
        uris: List<Uri>,
        template: PackImporter.Template,
        onProgress: (String, Int, Int) -> Unit = { _, _, _ -> },
        shouldStop: () -> Boolean = { false },
    ): PackImporter.Staged {
        if (uris.isEmpty()) return PackImporter.Staged(false, L.s(R.string.imp_err_no_files))
        val names = uris.mapIndexed { i, uri ->
            PackImporter.displayName(ctx, uri) ?: fallbackName(ctx, uri, i)
        }
        val zips = uris.filterIndexed { i, _ ->
            looksLikeZip(ctx, uris[i], names[i], runCatching { ctx.contentResolver.getType(uris[i]) }.getOrNull())
        }
        if (zips.isNotEmpty() && zips.size != uris.size) {
            return PackImporter.Staged(false, L.s(R.string.imp_err_one_zip))
        }
        if (zips.size > 1) return PackImporter.Staged(false, L.s(R.string.imp_err_one_zip))
        if (zips.size == 1) return PackImporter.stage(ctx, zips.first(), template, onProgress, shouldStop)
        // 全是音频文件
        val notAudio = names.filter { PackNaming.extOf(it) !in PackImporter.AUDIO_EXT }
        if (notAudio.isNotEmpty()) return PackImporter.Staged(false, L.s(R.string.imp_err_only_audio, notAudio.first()))
        // 直接选的音频没有目录结构，AUTO 只能落在「单日 / 每音频一天」之间
        val effective = if (template == PackImporter.Template.AUTO) PackImporter.inferTemplate(names, false) else template
        if (effective == PackImporter.Template.MULTI_DAY || effective == PackImporter.Template.MANIFEST) {
            return PackImporter.Staged(false, L.s(R.string.imp_err_needs_zip))
        }
        val result = stageAudioFiles(ctx, uris, names, effective, onProgress, shouldStop)
        return if (template == PackImporter.Template.AUTO) result.copy(detected = effective) else result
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
        template: PackImporter.Template,
        onProgress: (String, Int, Int) -> Unit,
        shouldStop: () -> Boolean,
    ): PackImporter.Staged {
        val order = uris.indices.sortedWith(Comparator { a, b -> PackNaming.naturalCompare(names[a], names[b]) })
        val written = mutableListOf<String>()
        val firstName = names[order.first()]
        val planName = firstName.substringBeforeLast('.', firstName).ifBlank { L.s(R.string.imp_default_name) }
        val days = mutableListOf<PackImporter.StagedDay>()
        val space = ImportSpaceGuard()
        try {
            space.start(AudioStore.blobDir)
        } catch (e: InsufficientSpaceException) {
            return PackImporter.Staged(false, PackImporter.spaceError(e))
        }
        var idx = 0
        for (i in order) {
            if (shouldStop()) return PackImporter.rollbackAndFail(ctx, written, L.s(R.string.imp_err_cancelled))
            onProgress(L.s(R.string.imp_progress_reading, names[i]), idx, order.size)
            val st = try {
                PackBlobWriter.writeBlobFrom(names[i], 1, written, space = space) {
                    ctx.contentResolver.openInputStream(uris[i])
                        ?: throw java.io.IOException(L.s(R.string.imp_err_unreadable))
                }
            } catch (e: InsufficientSpaceException) {
                return PackImporter.rollbackAndFail(ctx, written, PackImporter.spaceError(e))
            }
            if (st == null) {
                return PackImporter.rollbackAndFail(ctx, written, L.s(R.string.imp_err_read_failed, names[i]))
            }
            if (template == PackImporter.Template.ONE_AUDIO_PER_DAY) {
                days.add(PackImporter.StagedDay(st.display, listOf(st)))
            } else {
                // 单日计划：全部进第 1 天
                if (days.isEmpty()) days.add(PackImporter.StagedDay("", listOf(st)))
                else days[0] = days[0].copy(tracks = days[0].tracks + st.copy(order = days[0].tracks.size + 1))
            }
            idx++
        }
        onProgress(L.s(R.string.imp_progress_done), order.size, order.size)
        return PackImporter.Staged(
            ok = true,
            planName = planName,
            days = days,
            sourceLabel = firstName,
            writtenBlobs = written,
            existingPlanId = PackImporter.existingPlanFor(ctx, planName, firstName),
        )
    }

    /**
     * 编辑器「添加曲目」：把用户从手机里选的一组音频（mp3/m4a/aac/ogg/flac/wav）直接写成
     * content-addressed blob 并读时长。不新建课程、不改课程表；调用方把 tracks 追加到某一天，
     * 点保存后才写进 plan.json。失败时回滚本次新写入的 blob。
     */
    suspend fun importAudioTracks(ctx: Context, uris: List<Uri>): Result<PackImporter.AudioAddResult> {
        if (uris.isEmpty()) return Result.failure(IllegalStateException(L.s(R.string.imp_err_no_files)))
        val names = uris.mapIndexed { i, uri ->
            PackImporter.displayName(ctx, uri) ?: run {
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
        val bad = names.firstOrNull { PackNaming.extOf(it) !in PackImporter.AUDIO_EXT }
        if (bad != null) return Result.failure(IllegalStateException(L.s(R.string.imp_err_only_audio, bad)))
        val order = uris.indices.sortedWith(Comparator { a, b -> PackNaming.naturalCompare(names[a], names[b]) })
        val written = mutableListOf<String>()
        val tracks = mutableListOf<PackImporter.StagedTrack>()
        val space = ImportSpaceGuard()
        try {
            space.start(AudioStore.blobDir)
        } catch (e: InsufficientSpaceException) {
            return Result.failure(IllegalStateException(PackImporter.spaceError(e)))
        }
        for (i in order) {
            val st = try {
                PackBlobWriter.writeBlobFrom(names[i], tracks.size + 1, written, space = space) {
                    ctx.contentResolver.openInputStream(uris[i])
                        ?: throw java.io.IOException(L.s(R.string.imp_err_unreadable))
                }
            } catch (e: InsufficientSpaceException) {
                PackImporter.rollback(ctx, written)
                return Result.failure(IllegalStateException(PackImporter.spaceError(e)))
            } catch (t: Throwable) {
                PackImporter.rollback(ctx, written)
                return Result.failure(t)
            }
            if (st == null) {
                PackImporter.rollback(ctx, written)
                return Result.failure(IllegalStateException(L.s(R.string.imp_err_read_failed, names[i])))
            }
            tracks.add(st)
        }
        return Result.success(PackImporter.AudioAddResult(tracks, written))
    }
}
