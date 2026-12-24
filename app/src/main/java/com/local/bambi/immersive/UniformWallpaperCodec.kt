package com.local.bambi.immersive

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.media.ExifInterface
import android.os.Build
import android.util.DisplayMetrics
import android.view.WindowManager
import java.io.File

/**
 * 手机制服的壁纸解码 / EXIF 转正 / 按屏幕预裁切（从 Uniform.kt 拆出，行为不变）。
 *
 * 这些函数只依赖 Context、File 与 assets，不读写制服开关状态；调用方仍是 Uniform.apply /
 * setTodayWallpaper / restore。
 */
internal object UniformWallpaperCodec {

    /** 按来源解码：导入的在文件里，内置的在 assets 里。 */
    fun decodeWall(ctx: Context, src: Uniform.WallSource): Bitmap? =
        if (src.isFile) decodeFile(File(Uniform.wallpaperDir(ctx), src.name), Uniform.MAX_DECODE_W)
        else decodeAsset(ctx, "${Uniform.ASSET_DIR}/${src.name}")

    private fun decodeAsset(ctx: Context, path: String): Bitmap? = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        ctx.assets.open(path).use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0) return@runCatching null
        val orientation = runCatching {
            ctx.assets.open(path).use { input ->
                ExifInterface(input).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL,
                )
            }
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sampleFor(bounds.outWidth)
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val raw = ctx.assets.open(path).use { BitmapFactory.decodeStream(it, null, opts) }
        raw?.let { applyExifOrientation(it, orientation) }
    }.getOrNull()

    fun decodeFile(f: File, maxW: Int): Bitmap? = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.absolutePath, bounds)
        if (bounds.outWidth <= 0) return@runCatching null
        val orientation = runCatching {
            ExifInterface(f.absolutePath).getAttributeInt(
                ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL,
            )
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sampleFor(bounds.outWidth, maxW)
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val raw = BitmapFactory.decodeFile(f.absolutePath, opts)
        raw?.let { applyExifOrientation(it, orientation) }
    }.getOrNull()

    /** 按 EXIF 方向把 Bitmap 转正；无方向信息原样返回。 */
    private fun applyExifOrientation(bmp: Bitmap, orientation: Int): Bitmap {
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
        val out = runCatching {
            Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
        }.getOrNull() ?: return bmp
        if (out !== bmp) bmp.recycle()
        return out
    }

    /**
     * 按当前屏幕比例预裁切 + 缩放到屏幕尺寸，再交给 WallpaperManager。
     * 这样不同 ROM 的壁纸服务不再各自决定 centerCrop/贴边；焦点/裁剪元数据优先。
     */
    private fun cropToScreen(ctx: Context, src: Bitmap, spec: WallCrop?, label: String): Bitmap {
        val (sw, sh) = wallpaperTargetSize(ctx)
        val iw = src.width.coerceAtLeast(1)
        val ih = src.height.coerceAtLeast(1)
        var l = 0f; var t = 0f; var r = iw.toFloat(); var b = ih.toFloat()
        spec?.crop?.let { c ->
            if (c.size == 4) {
                l = c[0].coerceIn(0f, 1f) * iw
                t = c[1].coerceIn(0f, 1f) * ih
                r = c[2].coerceIn(0f, 1f) * iw
                b = c[3].coerceIn(0f, 1f) * ih
            }
        }
        if (r - l < 1f || b - t < 1f) {
            l = 0f; t = 0f; r = iw.toFloat(); b = ih.toFloat()
        }
        val rw = r - l
        val rh = b - t
        val targetAspect = sw.toFloat() / sh
        val out = Bitmap.createBitmap(sw, sh, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        val fit = spec?.fit ?: WallCrop.FIT_COVER
        if (fit == WallCrop.FIT_CONTAIN) {
            val scale = minOf(sw / rw, sh / rh)
            val dw = (rw * scale).coerceIn(1f, sw.toFloat())
            val dh = (rh * scale).coerceIn(1f, sh.toFloat())
            canvas.drawColor(android.graphics.Color.BLACK)
            val dx = (sw - dw) / 2f
            val dy = (sh - dh) / 2f
            canvas.drawBitmap(
                src,
                Rect(l.toInt(), t.toInt(), r.toInt(), b.toInt()),
                Rect(dx.toInt(), dy.toInt(), (dx + dw).toInt(), (dy + dh).toInt()),
                paint,
            )
        } else {
            val regionAspect = rw / rh
            val fx = spec?.focusX ?: 0.5f
            val fy = spec?.focusY ?: 0.5f
            val cw: Float
            val ch: Float
            if (regionAspect > targetAspect) {
                cw = (rh * targetAspect).coerceIn(1f, rw)
                ch = rh
            } else {
                cw = rw
                ch = (rw / targetAspect).coerceIn(1f, rh)
            }
            val left = l + (rw - cw) * fx.coerceIn(0f, 1f)
            val top = t + (rh - ch) * fy.coerceIn(0f, 1f)
            canvas.drawBitmap(
                src,
                Rect(left.toInt(), top.toInt(), (left + cw).toInt(), (top + ch).toInt()),
                Rect(0, 0, sw, sh),
                paint,
            )
        }
        Uniform.log(
            ctx,
            "壁纸预裁切[$label]：原=${iw}x$ih 屏幕=${sw}x$sh fit=$fit focus=${spec?.focusX ?: 0.5f},${spec?.focusY ?: 0.5f} crop=${spec?.crop ?: "-"} -> ${out.width}x${out.height}",
        )
        return out
    }

    private fun wallpaperTargetSize(ctx: Context): Pair<Int, Int> {
        val wm = runCatching { ctx.getSystemService(WindowManager::class.java) }.getOrNull()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val b = runCatching { wm?.maximumWindowMetrics?.bounds }.getOrNull()
            if (b != null && b.width() > 0 && b.height() > 0) return b.width() to b.height()
        }
        @Suppress("DEPRECATION")
        val dm = DisplayMetrics()
        runCatching { wm?.defaultDisplay?.getRealMetrics(dm) }
        if (dm.widthPixels > 0 && dm.heightPixels > 0) return dm.widthPixels to dm.heightPixels
        return ctx.resources.displayMetrics.widthPixels to ctx.resources.displayMetrics.heightPixels
    }

    /**
     * 解码 + 预裁切桌面/锁定壁纸；返回的 Bitmap 交给调用方 setBitmap 后回收。
     * 同一来源只解码/裁切一次，锁屏复用桌面结果。
     */
    fun decodeWallpapersForScreen(
        ctx: Context,
        deskAsset: Uniform.WallSource?,
        lockAsset: Uniform.WallSource?,
    ): Pair<Bitmap?, Bitmap?> {
        val deskRaw = deskAsset?.let { decodeWall(ctx, it) }
        val lockRaw = when {
            lockAsset == null -> deskRaw
            lockAsset == deskAsset -> deskRaw
            else -> decodeWall(ctx, lockAsset)
        }
        val deskBmp = deskRaw?.let { cropToScreen(ctx, it, deskAsset?.crop, "桌面") }
        if (deskRaw != null && deskBmp !== deskRaw) deskRaw.recycle()
        val lockBmp = when {
            lockRaw == null -> null
            lockRaw === deskRaw -> deskBmp
            else -> cropToScreen(ctx, lockRaw, lockAsset?.crop, "锁屏").also {
                if (it !== lockRaw) lockRaw.recycle()
            }
        }
        return deskBmp to lockBmp
    }

    private fun sampleFor(width: Int, maxW: Int = Uniform.MAX_DECODE_W): Int {
        var s = 1
        while (width / (s * 2) >= maxW) s *= 2
        return s
    }
}
