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

    /**
     * 「听完当天训练后应脱下制服」的持久待办。
     *
     * 不能只靠一次性的 IO 协程：写完训练时屏幕可能已熄灭、系统可能拒绝写壁纸、进程也可能马上被杀。
     * 只要还原还没成功，这个标记就必须保留，让前台恢复 / 对账 / 启动自愈继续重试还原，
     * 并阻止任何路径因为「开关还开着」把制服重新穿回去。用 commit() 保证先落盘再异步还原。
     */
    fun isRestorePending(ctx: Context): Boolean =
        ctx.getSharedPreferences(Uniform.SP, Context.MODE_PRIVATE).getBoolean("restorePending", false)

    /** @return commit() 是否成功写入磁盘 */
    fun setRestorePending(ctx: Context, v: Boolean): Boolean {
        val e = ctx.getSharedPreferences(Uniform.SP, Context.MODE_PRIVATE).edit()
        if (v) e.putBoolean("restorePending", true) else e.remove("restorePending")
        return e.commit()
    }

    /**
     * 「听完当天训练后已经脱下制服」的队列日键（[com.local.bambi.player.PlayerEngine.currentDayKey]）。
     *
     * 睡眠模式/整队循环会在听完后继续循环同一天的队列；在换天/换轮/换计划、
     * 用户主动重开开关或进入锁定期之前，这个记录阻止 reconcile / apply 把制服重新穿上。
     */
    fun releasedDayKey(ctx: Context): String =
        ctx.getSharedPreferences(Uniform.SP, Context.MODE_PRIVATE).getString("releasedDayKey", "") ?: ""

    /** @return commit() 是否成功写入磁盘 */
    fun setReleasedDayKey(ctx: Context, key: String): Boolean {
        val e = ctx.getSharedPreferences(Uniform.SP, Context.MODE_PRIVATE).edit()
        if (key.isEmpty()) e.remove("releasedDayKey") else e.putString("releasedDayKey", key)
        return e.commit()
    }

    /** 一次 commit 原子写入「今日已释放日键」与「待还原」标记，避免听完收尾中途被杀留下半状态。 */
    fun setDayFinished(ctx: Context, releasedKey: String, pendingRestore: Boolean): Boolean {
        val e = ctx.getSharedPreferences(Uniform.SP, Context.MODE_PRIVATE).edit()
        if (releasedKey.isNotEmpty()) e.putString("releasedDayKey", releasedKey) else e.remove("releasedDayKey")
        if (pendingRestore) e.putBoolean("restorePending", true) else e.remove("restorePending")
        return e.commit()
    }

    // ---------------- 持久事件队列（听完当天 / 锁定期结束） ----------------
    //
    // 事件在调用线程同步 append 落盘（只写事件本身，不读写 applied/pending 等状态，因此不会与 worker 上正在执行的
    // 穿戴/还原互相穿插）；真正的状态读取、标记写入与壁纸操作全部由单线程 worker 按 FIFO 消费。
    // 进程在消费前被杀，事件仍在磁盘上，下次启动由 AppStartup 重新排队处理。

    internal const val KEY_PENDING_EVENTS = "pendingEvents"
    /** 主事件队列 append 失败时的独立持久兜底槽（同一份 prefs 的另一个 key，两个槽按序号归并消费）。 */
    internal const val KEY_FALLBACK_EVENTS = "pendingFallbackEvents"

    @Synchronized
    fun appendUniformEvent(ctx: Context, key: String, event: String): Boolean {
        val sp = ctx.getSharedPreferences(Uniform.SP, Context.MODE_PRIVATE)
        val cur = sp.getString(key, "") ?: ""
        val next = if (cur.isEmpty()) event else cur + "\n" + event
        return sp.edit().putString(key, next).commit()
    }

    @Synchronized
    fun peekUniformEvent(ctx: Context, key: String): String? =
        (ctx.getSharedPreferences(Uniform.SP, Context.MODE_PRIVATE)
            .getString(key, "") ?: "")
            .lineSequence().firstOrNull { it.isNotEmpty() }

    @Synchronized
    fun removeUniformEvent(ctx: Context, key: String, expected: String): Boolean {
        val sp = ctx.getSharedPreferences(Uniform.SP, Context.MODE_PRIVATE)
        val lines = (sp.getString(key, "") ?: "")
            .lineSequence().filter { it.isNotEmpty() }.toMutableList()
        if (lines.isEmpty() || lines[0] != expected) return false
        lines.removeAt(0)
        return sp.edit().putString(key, lines.joinToString("\n")).commit()
    }

    /** 磁盘上排队事件的最大序号（旧版无序号事件和损坏事件按 0 计；没有事件返回 0），供队列续号与划定重放边界。 */
    @Synchronized
    fun maxUniformEventSeq(ctx: Context, key: String): Long =
        (ctx.getSharedPreferences(Uniform.SP, Context.MODE_PRIVATE)
            .getString(key, "") ?: "")
            .lineSequence()
            .filter { it.isNotEmpty() }
            .map { UniformQueueEvents.seqOf(it) }
            .maxOrNull() ?: 0L

    // ---------------- 意图水位 + 预写意图记录（崩溃一致性） ----------------
    // 具名意图执行前先写 pendingIntent（预写日志）；成功后同一次 commit 清记录并推进 intentBarrierSeq。
    // 若在“实际操作成功、水位还没提交”之间进程被杀，磁盘上仍有 pendingIntent，重启先幂等恢复该意图再提交水位。

    private const val KEY_INTENT_BARRIER = "intentBarrierSeq"
    private const val KEY_PENDING_INTENT = "pendingIntent"

    fun intentBarrierSeq(ctx: Context): Long =
        ctx.getSharedPreferences(Uniform.SP, Context.MODE_PRIVATE).getLong(KEY_INTENT_BARRIER, 0L)

    /** 未完成的意图预写记录；没有为空串。 */
    fun pendingIntentRecord(ctx: Context): String =
        ctx.getSharedPreferences(Uniform.SP, Context.MODE_PRIVATE).getString(KEY_PENDING_INTENT, "") ?: ""

    /** 执行具名意图前写入预写记录。@return commit 是否成功；失败时把内存镜像回滚为原值（不留下未落盘的“幽灵记录”）。 */
    fun beginIntent(ctx: Context, record: String): Boolean {
        val sp = ctx.getSharedPreferences(Uniform.SP, Context.MODE_PRIVATE)
        val prev = sp.getString(KEY_PENDING_INTENT, "") ?: ""
        val ok = sp.edit().putString(KEY_PENDING_INTENT, record).commit()
        if (!ok) sp.edit().putString(KEY_PENDING_INTENT, prev).apply()
        return ok
    }

    /**
     * 意图成功完成：同一次 commit 里清除预写记录并推进水位（只增不减）。
     * 要么二者都没落盘（记录仍在，重启先恢复该意图），要么一起落盘——不存在“操作已成功但水位尚未落盘”的可见中间态。
     */
    fun completeIntent(ctx: Context, seq: Long): Boolean {
        val sp = ctx.getSharedPreferences(Uniform.SP, Context.MODE_PRIVATE)
        val prevRecord = sp.getString(KEY_PENDING_INTENT, "") ?: ""
        val prevBarrier = sp.getLong(KEY_INTENT_BARRIER, 0L)
        val next = maxOf(prevBarrier, seq)
        val ok = sp.edit()
            .putString(KEY_PENDING_INTENT, "")
            .putLong(KEY_INTENT_BARRIER, next)
            .commit()
        if (!ok) {
            // commit 失败时 SharedPreferences 的内存镜像可能已被改动（记录被清、水位前移）：
            // 立刻恢复旧值，保证后续 pendingIntentRecord() 仍读到旧记录，恢复屏障会继续重试而不是误判已清除。
            sp.edit()
                .putString(KEY_PENDING_INTENT, prevRecord)
                .putLong(KEY_INTENT_BARRIER, prevBarrier)
                .apply()
        }
        return ok
    }

    /** 意图执行失败：只清除预写记录、不推进水位。commit 失败时恢复内存镜像，让恢复屏障继续看到旧记录并重试。 */
    fun abortIntent(ctx: Context): Boolean {
        val sp = ctx.getSharedPreferences(Uniform.SP, Context.MODE_PRIVATE)
        val prevRecord = sp.getString(KEY_PENDING_INTENT, "") ?: ""
        val ok = sp.edit().putString(KEY_PENDING_INTENT, "").commit()
        if (!ok) sp.edit().putString(KEY_PENDING_INTENT, prevRecord).apply()
        return ok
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
