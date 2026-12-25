package com.local.bambi.lock

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import java.io.File
import java.io.FileOutputStream

/**
 * 归档照片导出/分享的两种口径：
 *  - [MODE_KEEP]：原字节直接复制，保留拍摄时间/设备/GPS 等 EXIF（留档原图本身永不改动）；
 *  - [MODE_STRIP]：重新解码并按 EXIF 方向转正后编码为 JPEG，输出不携带任何 EXIF 元数据。
 *
 * 注意：上传给 AI 判定走的 [com.local.bambi.net.ApiClient.loadJpeg] 本来就是 BitmapFactory→JPEG
 * 重编码，不复制原始 EXIF；这里的脱敏仅用于用户主动导出/分享。
 */
internal object LockPhotoExport {
    const val MODE_KEEP = "keep"
    const val MODE_STRIP = "strip"

    fun export(source: File, dest: File, mode: String): Boolean {
        if (!source.isFile || source.length() <= 0L) return false
        dest.parentFile?.mkdirs()
        return when (mode) {
            MODE_KEEP -> runCatching {
                source.copyTo(dest, overwrite = true)
                dest.isFile && dest.length() > 0L
            }.getOrDefault(false)
            MODE_STRIP -> stripExif(source, dest)
            else -> false
        }
    }

    private fun stripExif(source: File, dest: File): Boolean {
        val bitmap = runCatching { BitmapFactory.decodeFile(source.absolutePath) }.getOrNull() ?: return false
        val orientation = runCatching {
            ExifInterface(source.absolutePath).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL,
            )
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
        val oriented = applyOrientation(bitmap, orientation)
        return try {
            FileOutputStream(dest).use { out ->
                oriented.compress(Bitmap.CompressFormat.JPEG, 95, out)
            }
            dest.isFile && dest.length() > 0L
        } catch (t: Throwable) {
            dest.delete()
            false
        } finally {
            if (!oriented.isRecycled) oriented.recycle()
            if (oriented !== bitmap && !bitmap.isRecycled) bitmap.recycle()
        }
    }

    private fun applyOrientation(bmp: Bitmap, orientation: Int): Bitmap {
        if (orientation == ExifInterface.ORIENTATION_NORMAL ||
            orientation == ExifInterface.ORIENTATION_UNDEFINED
        ) return bmp
        val m = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> m.setScale(-1f, 1f)
            ExifInterface.ORIENTATION_ROTATE_180 -> m.setRotate(180f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> {
                m.setRotate(180f); m.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                m.setRotate(90f); m.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_ROTATE_90 -> m.setRotate(90f)
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                m.setRotate(-90f); m.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_ROTATE_270 -> m.setRotate(-90f)
            else -> return bmp
        }
        return runCatching {
            Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
        }.getOrDefault(bmp)
    }
}
