package com.local.bambi.immersive

import android.content.Context
import android.graphics.Bitmap
import android.app.WallpaperManager
import java.io.File

/**
 * 手机制服的本地状态与文件（从 Uniform.kt 拆出，行为不变）：
 * 常驻壁纸文件与迁移、applied/appliedDay 偏好、壁纸 ID/来源的记录与变更判断。
 * 对外 API 仍由 Uniform 委托暴露。
 */
internal object UniformState {

    fun dir(ctx: Context): File = File(ctx.filesDir, Uniform.DIR).apply { runCatching { mkdirs() } }

    fun presetFile(ctx: Context, target: Uniform.PresetTarget): File =
        File(dir(ctx), if (target == Uniform.PresetTarget.DESK) Uniform.PRESET_DESK else Uniform.PRESET_LOCK)

    fun snapshotFile(ctx: Context): File = File(dir(ctx), Uniform.SNAPSHOT)

    fun hasPreset(ctx: Context, target: Uniform.PresetTarget): Boolean =
        presetFile(ctx, target).let { it.exists() && it.length() > 0 }

    fun hasBaseline(ctx: Context): Boolean =
        hasPreset(ctx, Uniform.PresetTarget.DESK) || hasPreset(ctx, Uniform.PresetTarget.LOCK) ||
            snapshotFile(ctx).exists()

    /**
     * 旧版单张 `preset.jpg` → 桌面 + 锁屏两张。迁移时两张都复制（保持老行为），幂等。
     */
    fun migratePresets(ctx: Context) {
        runCatching {
            val legacy = File(dir(ctx), Uniform.PRESET_LEGACY)
            if (!legacy.isFile || legacy.length() == 0L) return@runCatching
            val desk = presetFile(ctx, Uniform.PresetTarget.DESK)
            val lock = presetFile(ctx, Uniform.PresetTarget.LOCK)
            if (!desk.exists()) legacy.copyTo(desk, overwrite = true)
            if (!lock.exists()) legacy.copyTo(lock, overwrite = true)
            legacy.delete()
            Uniform.log(ctx, "旧常驻壁纸已迁移为桌面/锁屏两张")
        }
    }

    fun isApplied(ctx: Context): Boolean =
        ctx.getSharedPreferences(Uniform.SP, Context.MODE_PRIVATE).getBoolean("applied", false)

    fun appliedDay(ctx: Context): Long =
        ctx.getSharedPreferences(Uniform.SP, Context.MODE_PRIVATE).getLong("appliedDay", -1L)

    fun isStaleForToday(ctx: Context): Boolean =
        isApplied(ctx) && appliedDay(ctx) != com.local.bambi.data.LocalDay.today()

    fun setApplied(ctx: Context, v: Boolean) {
        val e = ctx.getSharedPreferences(Uniform.SP, Context.MODE_PRIVATE).edit().putBoolean("applied", v)
        if (v) {
            e.putLong("appliedDay", com.local.bambi.data.LocalDay.today())
        } else {
            e.remove("appliedDay")
            e.remove("appliedDeskId")
            e.remove("appliedLockId")
            e.remove(Uniform.KEY_DESK_SRC)
            e.remove(Uniform.KEY_LOCK_SRC)
        }
        e.apply()
    }

    fun setAppliedDay(ctx: Context, day: Long) {
        ctx.getSharedPreferences(Uniform.SP, Context.MODE_PRIVATE).edit().putLong("appliedDay", day).apply()
    }

    fun clearWallpaperIds(ctx: Context) {
        ctx.getSharedPreferences(Uniform.SP, Context.MODE_PRIVATE).edit()
            .remove("appliedDeskId")
            .remove("appliedLockId")
            .apply()
    }

    fun rememberWallpaperSources(ctx: Context, desk: Uniform.WallSource?, lock: Uniform.WallSource?) {
        ctx.getSharedPreferences(Uniform.SP, Context.MODE_PRIVATE).edit()
            .putString(Uniform.KEY_DESK_SRC, desk?.name)
            .putString(Uniform.KEY_LOCK_SRC, lock?.name)
            .apply()
    }

    fun clearWallpaperSources(ctx: Context) {
        ctx.getSharedPreferences(Uniform.SP, Context.MODE_PRIVATE).edit()
            .remove(Uniform.KEY_DESK_SRC)
            .remove(Uniform.KEY_LOCK_SRC)
            .apply()
    }

    /** 我们贴完壁纸后系统给的壁纸 ID；用户手动换壁纸后这两个 ID 会变。 */
    fun rememberWallpaperIds(ctx: Context, wm: WallpaperManager) {
        val deskId = runCatching { wm.getWallpaperId(WallpaperManager.FLAG_SYSTEM) }.getOrDefault(0)
        val lockId = runCatching { wm.getWallpaperId(WallpaperManager.FLAG_LOCK) }.getOrDefault(0)
        ctx.getSharedPreferences(Uniform.SP, Context.MODE_PRIVATE).edit()
            .putInt("appliedDeskId", deskId)
            .putInt("appliedLockId", lockId)
            .apply()
        Uniform.log(ctx, "壁纸 ID 已记录：桌面=$deskId 锁屏=$lockId")
    }

    fun wallpaperIdsChanged(ctx: Context, wm: WallpaperManager): Boolean {
        val sp = ctx.getSharedPreferences(Uniform.SP, Context.MODE_PRIVATE)
        val savedDesk = sp.getInt("appliedDeskId", -1)
        val savedLock = sp.getInt("appliedLockId", -1)
        if (savedDesk == -1 && savedLock == -1) return true // 旧版本/刚升级：没有记录，补贴一次
        val nowDesk = runCatching { wm.getWallpaperId(WallpaperManager.FLAG_SYSTEM) }.getOrDefault(0)
        val nowLock = runCatching { wm.getWallpaperId(WallpaperManager.FLAG_LOCK) }.getOrDefault(0)
        val deskChanged = savedDesk > 0 && nowDesk != savedDesk
        val lockChanged = savedLock > 0 && nowLock != savedLock
        return deskChanged || lockChanged
    }
}
