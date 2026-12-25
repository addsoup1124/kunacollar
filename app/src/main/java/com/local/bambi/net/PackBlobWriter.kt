package com.local.bambi.net

import android.media.MediaMetadataRetriever
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

/**
 * 资源包导入的音频 blob 写入（从 PackImporter.kt 拆出，逻辑原样）：
 * 内容寻址落盘、去重、读时长、组装 StagedTrack。
 */
internal object PackBlobWriter {

    /** 从 zip 条目写入一条音频 blob。 */
    fun writeBlob(
        zip: ZipFile,
        entry: ZipEntry,
        entryName: String,
        order: Int,
        written: MutableList<String>,
        displayOverride: String? = null,
        space: ImportSpaceGuard? = null,
    ): PackImporter.StagedTrack? = writeBlobFrom(entryName, order, written, displayOverride, space) {
        zip.getInputStream(entry)
    }

    /**
     * 把一条音频写成 content-addressed 的 blob，并读时长。
     *
     * @param written 出参：本次新写入的 blob（已存在的不入列，回滚时不该删）
     * @return 失败返回 null
     */
    fun writeBlobFrom(
        entryName: String,
        order: Int,
        written: MutableList<String>,
        displayOverride: String? = null,
        space: ImportSpaceGuard? = null,
        destDir: File = AudioStore.blobDir,
        open: () -> InputStream,
    ): PackImporter.StagedTrack? {
        val ext = PackNaming.extOf(entryName).ifEmpty { "mp3" }
        val md = MessageDigest.getInstance("SHA-1")
        // 整次导入共用一个空间守卫；直接调用本函数时也要有一次开始检查（并检查每个新临时文件写入前）。
        val guard = space ?: ImportSpaceGuard().also { it.start(destDir) }
        val tmp = File(destDir, ".tmp-${System.nanoTime()}")
        var size = 0L
        try {
            guard.beforeNewFile(destDir)
            open().use { input ->
                FileOutputStream(tmp).use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        md.update(buf, 0, n)
                        out.write(buf, 0, n)
                        size += n
                        // 累计数由 guard 跨文件保存：多个各自不足 16 MiB 的文件合计超过 16 MiB 也会检查。
                        guard.onBytesWritten(n.toLong(), destDir)
                    }
                }
            }
        } catch (e: InsufficientSpaceException) {
            // 空间不足要中止整次导入（调用方回滚已写 blob），不能当成单个文件失败悄悄继续。
            tmp.delete()
            throw e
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
        val dest = File(destDir, blob)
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
        val display = displayOverride?.ifBlank { null } ?: PackNaming.stNameOf(entryName)
        return PackImporter.StagedTrack(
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
}
