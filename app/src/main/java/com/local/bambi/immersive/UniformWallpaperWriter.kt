package com.local.bambi.immersive

import android.app.WallpaperManager
import android.graphics.Bitmap
import android.graphics.Rect

/**
 * 手机制服向系统 WallpaperManager 写入壁纸（从 Uniform.kt 拆出，行为不变）：
 * 穿上/每日轮换时桌面与锁屏分开设；还原时各设各的、缺的一侧清成系统默认。
 */
internal object UniformWallpaperWriter {

    /**
     * 桌面和锁屏分开设：桌面 = 露的那张，锁屏 = 保守的那张；两张一样时合并成一次调用。
     */
    fun setWallpaper(wm: WallpaperManager, desk: Bitmap?, lock: Bitmap?) {
        val d = desk ?: lock ?: return
        val l = lock ?: desk ?: return
        if (d === l) {
            wm.setBitmap(d, Rect(0, 0, d.width, d.height), true, WallpaperManager.FLAG_SYSTEM or WallpaperManager.FLAG_LOCK)
        } else {
            wm.setBitmap(d, Rect(0, 0, d.width, d.height), true, WallpaperManager.FLAG_SYSTEM)
            wm.setBitmap(l, Rect(0, 0, l.width, l.height), true, WallpaperManager.FLAG_LOCK)
        }
    }

    /**
     * 还原用：桌面和锁屏**各设各的**，哪边没有就清成系统默认。
     * 不能复用 [setWallpaper]：它缺一边时会拿另一边顶上 —— 玩家明确只选了锁屏常驻壁纸，桌面就该回系统默认。
     */
    fun setWallpaperSeparate(wm: WallpaperManager, desk: Bitmap?, lock: Bitmap?) {
        fun setOne(bmp: Bitmap, flags: Int) {
            // 与穿着时一致：给完整的可见区域（一些 ROM 对 null crop hint 的还原写入处理不稳定）。
            wm.setBitmap(bmp, Rect(0, 0, bmp.width, bmp.height), true, flags)
        }
        if (desk != null && desk === lock) {
            setOne(desk, WallpaperManager.FLAG_SYSTEM or WallpaperManager.FLAG_LOCK)
            return
        }
        if (desk != null) {
            setOne(desk, WallpaperManager.FLAG_SYSTEM)
        } else {
            wm.clear(WallpaperManager.FLAG_SYSTEM)
        }
        if (lock != null) {
            setOne(lock, WallpaperManager.FLAG_LOCK)
        } else {
            wm.clear(WallpaperManager.FLAG_LOCK)
        }
    }
}
