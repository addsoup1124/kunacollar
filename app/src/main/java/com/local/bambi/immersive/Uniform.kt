package com.local.bambi.immersive

import com.local.bambi.R

import android.app.WallpaperManager
import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.media.ExifInterface
import android.net.Uri
import android.os.Build
import android.util.DisplayMetrics
import android.util.Log
import android.view.WindowManager
import com.local.bambi.data.DataHealth
import com.local.bambi.data.LocalDay
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * 手机制服（约束 / 支配的可选项）：把壁纸换成池子里那一张。
 *
 * **壁纸这一层是「池子」**：图在 `assets/uniform/01.jpg … 68.jpg`（完整包才挂 `src/full/assets`），
 * 穿制服时按"今天"挑一张（同一天永远是同一张）。原图直接用，不裁剪、不拼接。
 *
 * ## 还原（v44 重写，重要）
 *
 * 旧版本的做法是"先把原壁纸读出来存成 PNG，读不到就不换"。这条在 **Android 14 起彻底失效**：
 * `WallpaperManager.getDrawable()/getWallpaperFile()` 从 Android 14 开始对第三方应用
 * **一律抛 SecurityException**（官方文档原文："From Android 14, this method should not be used
 * and will always throw a SecurityException"），只有 MANAGE_EXTERNAL_STORAGE 能读——
 * 而那个权限为了换个壁纸去要，完全不值。结果是设备上（Android 16 / HyperOS）永远存不下来、
 * 永远不换，功能看着"没生效"。
 *
 * 所以改成**不依赖读原壁纸**，还原目标按优先级取：
 *
 *  1. `filesDir/uniform/preset.jpg` —— 玩家在设置里自己选的「常驻壁纸」（唯一可靠的还原目标）；
 *  2. `filesDir/uniform/wallpaper.png` —— 旧快照，Android 13 及以下还能抓到时留的，兼容老数据；
 *  3. 都没有 → `wm.clear()` 还原成系统默认壁纸。
 *
 * 是否"穿着"记在 SharedPreferences 的 `applied` 上：只有真穿过才还原，
 * 否则关开关时会把玩家自己的壁纸 clear 掉。
 */
object Uniform {

    /**
     * 一张壁纸的来源：可能在 filesDir/uniform（导入的），也可能在 assets（内置的）。
     *
     * 加导入功能之前只有 assets 一条路径；现在必须区分，
     * 否则对 filesDir 里的图调用 `assets.open(...)` 必然失败。
     */
    data class WallSource(val isFile: Boolean, val name: String, val crop: WallCrop? = null)

    private const val TAG = "BambiUniform"
    internal const val SP = "uniform"
    internal const val DIR = "uniform"
    internal const val ASSET_DIR = "uniform"

    /** 壁纸分级表（0=日常暗示 1=轻色 2=露骨 3=重度），按 001..394 顺序。 */
    internal const val LEVELS_ASSET = "uniform-levels.json"

    /**
     * 两池的分界线：
     *   桌面池 = L0 + L1 + L2（不放到最重的 L3）
     *   锁屏池 = L2 + L3（要露）
     * L2 两池都有，所以两池会重叠，但不是同一张——取图时用了不同 salt。
     */
    internal const val DESK_MAX_LEVEL = 2

    internal const val LOCK_MIN_LEVEL = 2

    /** 常驻壁纸的两张：桌面 / 锁屏。 */
    enum class PresetTarget { DESK, LOCK }

    /** 玩家选的常驻壁纸（桌面）。 */
    internal const val PRESET_DESK = "preset_desk.jpg"

    /** 玩家选的常驻壁纸（锁屏）。 */
    internal const val PRESET_LOCK = "preset_lock.jpg"

    /** 旧版本的单一常驻壁纸，启动时迁移成上面两张。 */
    internal const val PRESET_LEGACY = "preset.jpg"

    /** 旧版本抓的原壁纸快照（Android 13 及以下才可能成功）。 */
    internal const val SNAPSHOT = "wallpaper.png"

    /** 当前贴在桌面/锁屏上的图是池子里的哪一张（删壁纸包时判断是否要立即换图）。 */
    internal const val KEY_DESK_SRC = "appliedDeskSrc"
    internal const val KEY_LOCK_SRC = "appliedLockSrc"

    /** 存日志的文件名（在 getExternalFilesDir 下，数据线能直接拷出来）。 */
    private const val LOG_NAME = "uniform-log.txt"

    /** 解码上限：1440 宽已经够系统缩放，没必要把 4K 原图整张解进内存。 */
    internal const val MAX_DECODE_W = 1440

    // ---------------- 文件 ----------------

    private fun dir(ctx: Context): File = UniformState.dir(ctx)

    fun presetFile(ctx: Context, target: PresetTarget): File = UniformState.presetFile(ctx, target)

    private fun snapshotFile(ctx: Context): File = UniformState.snapshotFile(ctx)

    fun hasPreset(ctx: Context, target: PresetTarget): Boolean = UniformState.hasPreset(ctx, target)

    /** 还原目标是否有着落（任意一张常驻壁纸或旧快照）。没有的话脱下制服会回到系统默认壁纸。 */
    fun hasBaseline(ctx: Context): Boolean = UniformState.hasBaseline(ctx)

    /** 旧版单张 `preset.jpg` → 桌面 + 锁屏两张；幂等。 */
    fun migratePresets(ctx: Context) = UniformState.migratePresets(ctx)

    private fun applied(ctx: Context): Boolean = UniformState.isApplied(ctx)

    /**
     * 制服**此刻该不该穿着**：已应用 + 当前仍是「约束/支配 + 制服开关开」。
     *
     * 注意不能用它代替 [isApplied]：标志可能因为还原失败被保留/过期，
     * 但"该不该穿着"按当前档位和开关判，才能发现"开关关了制服还在"的坏状态。
     */
    fun uniformShouldBeOn(ctx: Context): Boolean =
        isApplied(ctx) && ImmersivePrefs.active(ImmersivePrefs.holdUniform)

    /**
     * 自愈：制服此刻不该穿着，但系统铃声还挂着制服片段 → 尝试还原。
     * 缺「修改系统设置」时会发一条可点的通知，回到 App 再自动重试。
     */
    fun healPendingSound(ctx: Context): Boolean {
        if (uniformShouldBeOn(ctx)) {
            // 制服还穿着：被动改离的铃声要保持制服片段（壁纸同样保持），脱下时才还原。
            return runCatching { UniformExtras.enforceSoundIfUniformOn(ctx) }.getOrDefault(false)
        }
        return runCatching { UniformExtras.restoreSoundIfPending(ctx) }.getOrDefault(false)
    }
    /** 现在是不是穿着制服。LauncherState 要读它来决定桌面名字。 */
    fun isApplied(ctx: Context): Boolean = UniformState.isApplied(ctx)

    /** 当前这套制服是哪天贴上的（本地日序号）。旧版本没有这个字段 → -1，下次触发时会补换当天壁纸。 */
    fun appliedDay(ctx: Context): Long = UniformState.appliedDay(ctx)

    /** 还穿着，但壁纸不是今天挑的 → 该换成今天的了。 */
    fun isStaleForToday(ctx: Context): Boolean = UniformState.isStaleForToday(ctx)

    private fun setApplied(ctx: Context, v: Boolean) = UniformState.setApplied(ctx, v)

    private fun setAppliedDay(ctx: Context, day: Long) = UniformState.setAppliedDay(ctx, day)

    // ---------------- 穿 / 脱 ----------------

    /**
     * 穿上制服。返回给界面看的一句话（空串 = 成功）。
     * 只有全控档 + 开关打开时才动壁纸；其它情况直接返回，不报错。
     */
    @Synchronized
    fun apply(ctx: Context): String {
        if (!ImmersivePrefs.active(ImmersivePrefs.holdUniform)) return ""
        val wm = runCatching { WallpaperManager.getInstance(ctx) }.getOrNull()
            ?: return fail(ctx, com.local.bambi.i18n.L.s(R.string.uf_no_service))

        // 第一次穿、而且没有常驻壁纸：Android 13 及以下顺手把原壁纸抓一份当基线。
        // 14 起必然失败，这不算错误，只是说明还原时会用系统默认壁纸。
        if (!hasBaseline(ctx)) {
            if (snapshotLegacy(ctx)) log(ctx, "已保存原壁纸快照，脱下时还原")
            else log(ctx, "系统禁止读取原壁纸（Android 14+），脱下时还原为常驻壁纸/系统默认")
        }

        val pools = UniformPool.pickPools(ctx)
        val deskAsset = pools.first
        val lockAsset = pools.second
        if (deskAsset == null && lockAsset == null) {
            // 壁纸池为空（瘦包未导入壁纸包）：**不算失败**，只跳过"贴壁纸"这一步。
            // 图标 / 桌面名 / 铃声不依赖壁纸池，照常生效；否则玩家会看到一句
            // 「没有可用壁纸」，而制服其实还能用一半。界面侧已经把开关置灰了，
            // 这里只是给旧状态/异常残留兜底。
            runCatching { LauncherState.rerollWord(ctx) }
            setApplied(ctx, true)
            clearWallpaperIds(ctx)
            clearWallpaperSources(ctx)
            UniformDayAlarm.schedule(ctx)
            runCatching { UniformExtras.apply(ctx) }
            log(ctx, "壁纸池为空：跳过壁纸，只应用图标/桌面名/铃声")
            return ""
        }
        val (deskBmp, lockBmp) = UniformWallpaperCodec.decodeWallpapersForScreen(ctx, deskAsset, lockAsset)
        if (deskBmp == null && lockBmp == null) return fail(ctx, com.local.bambi.i18n.L.s(R.string.uf_decode_failed))

        return try {
            UniformWallpaperWriter.setWallpaper(wm, deskBmp, lockBmp)
            rememberWallpaperIds(ctx, wm)
            rememberWallpaperSources(ctx, deskAsset, lockAsset)
            if (deskBmp != null && deskBmp !== lockBmp) deskBmp.recycle()
            if (lockBmp != null && lockBmp !== deskBmp) lockBmp.recycle()
// 每穿一次抽一个词：这一整套（待调教/使用中/已调教）都用同一个词
            com.local.bambi.immersive.LauncherState.rerollWord(ctx)
            setApplied(ctx, true)
            UniformDayAlarm.schedule(ctx)
            // 身份层：桌面图标 / 名称 / 系统铃声（失败只记日志，不影响壁纸）
            runCatching { UniformExtras.apply(ctx) }
            // 场景音效：制服锁（只在非播放期响起）
            runCatching { TriggerSound.play(ctx, TriggerSound.UNIFORM_LOCK) }
            log(ctx, "已穿上：桌面=$deskAsset 锁屏=$lockAsset")
            ""
        } catch (t: Throwable) {
            deskBmp?.recycle()
            if (lockBmp !== deskBmp) lockBmp?.recycle()
            fail(ctx, com.local.bambi.i18n.L.s(R.string.uf_set_failed, t.javaClass.simpleName + (t.message?.let { " $it" } ?: "")))
        }
    }

    /**
     * 还穿着、但已经是新的一天：只把壁纸换成"今天"的那张。
     *
     * 不重抽桌面词、不重写图标/桌面名/铃声、不响"穿上"音效 —— 那些是"穿一次"的身份层，
     * 每日轮换只动壁纸（同一天多次调用是幂等的：appliedDay 已经是今天就直接返回）。
     */
    @Synchronized
    fun refreshWallpaperForToday(ctx: Context): Boolean {
        if (!uniformShouldBeOn(ctx) || !isStaleForToday(ctx)) return false
        val ok = setTodayWallpaper(ctx, "每日换壁纸")
        runCatching { UniformExtras.enforceSoundIfUniformOn(ctx) }
        return ok
    }

    /** 今天同一张制服壁纸：真正解码并写入，记录壁纸 ID，供手动被换掉后的恢复判断。 */
    @Synchronized
    private fun setTodayWallpaper(ctx: Context, tag: String): Boolean {
        if (!uniformShouldBeOn(ctx)) return false
        if (!hasWallPool(ctx)) return false
        val wm = runCatching { WallpaperManager.getInstance(ctx) }.getOrNull() ?: return false
        val pools = UniformPool.pickPools(ctx)
        val deskAsset = pools.first
        val lockAsset = pools.second
        if (deskAsset == null && lockAsset == null) return false
        val (deskBmp, lockBmp) = UniformWallpaperCodec.decodeWallpapersForScreen(ctx, deskAsset, lockAsset)
        if (deskBmp == null && lockBmp == null) {
            log(ctx, "$tag 失败：解码失败")
            return false
        }
        return try {
            UniformWallpaperWriter.setWallpaper(wm, deskBmp, lockBmp)
            rememberWallpaperIds(ctx, wm)
            rememberWallpaperSources(ctx, deskAsset, lockAsset)
            if (deskBmp != null && deskBmp !== lockBmp) deskBmp.recycle()
            if (lockBmp != null && lockBmp !== deskBmp) lockBmp.recycle()
            setAppliedDay(ctx, LocalDay.today())
            UniformDayAlarm.schedule(ctx)
            log(ctx, "$tag：桌面=$deskAsset 锁屏=$lockAsset")
            true
        } catch (t: Throwable) {
            deskBmp?.recycle()
            if (lockBmp !== deskBmp) lockBmp?.recycle()
            log(ctx, "$tag 失败：${t.javaClass.simpleName} ${t.message}")
            false
        }
    }

    private fun clearWallpaperIds(ctx: Context) = UniformState.clearWallpaperIds(ctx)

    private fun rememberWallpaperSources(ctx: Context, desk: WallSource?, lock: WallSource?) =
        UniformState.rememberWallpaperSources(ctx, desk, lock)

    private fun clearWallpaperSources(ctx: Context) = UniformState.clearWallpaperSources(ctx)

    /**
     * 壁纸包删除后调用：不脱下制服，也不把手机壁纸还原成常驻壁纸/系统默认。
     * 如果当前桌面/锁屏用的图属于刚删的包（或旧数据没记住来源），立刻按今天的规则
     * 从剩余启用包里重新选一张贴上去。没有其它可用壁纸时保持现状，不改系统壁纸。
     * @param removedHashes 被删包清单里的文件（内容寻址文件名）
     */
    @Synchronized
    fun retargetAfterWallPackRemoved(ctx: Context, removedHashes: Collection<String>): Boolean {
        if (!uniformShouldBeOn(ctx) || removedHashes.isEmpty()) return false
        val sp = ctx.getSharedPreferences(SP, Context.MODE_PRIVATE)
        val deskSrc = sp.getString(KEY_DESK_SRC, null)
        val lockSrc = sp.getString(KEY_LOCK_SRC, null)
        val known = deskSrc != null || lockSrc != null
        val usesRemoved = (deskSrc != null && deskSrc in removedHashes) ||
            (lockSrc != null && lockSrc in removedHashes)
        if (known && !usesRemoved) return false
        if (!hasWallPool(ctx)) return false
        return setTodayWallpaper(ctx, "壁纸包删除后换壁纸")
    }

    /** 我们贴完壁纸后系统给的壁纸 ID；用户手动换壁纸后这两个 ID 会变。 */
    private fun rememberWallpaperIds(ctx: Context, wm: WallpaperManager) =
        UniformState.rememberWallpaperIds(ctx, wm)

    private fun wallpaperIdsChanged(ctx: Context, wm: WallpaperManager): Boolean =
        UniformState.wallpaperIdsChanged(ctx, wm)

    /**
     * 制服还穿着、也没跨天，但用户手动把桌面/锁屏壁纸换掉了 → 重新贴回今天这张。
     * 不重抽词、不重换铃声/图标、不改 appliedDay；由前台检查、壁纸变更广播和 10 秒轮询触发。
     */
    @Synchronized
    fun enforceWallpaperIfChanged(ctx: Context): Boolean {
        if (!uniformShouldBeOn(ctx) || isStaleForToday(ctx)) return false
        val wm = runCatching { WallpaperManager.getInstance(ctx) }.getOrNull() ?: return false
        if (!wallpaperIdsChanged(ctx, wm)) return false
        log(ctx, "检测到壁纸被手动更换，恢复制服壁纸")
        return setTodayWallpaper(ctx, "恢复制服壁纸")
    }

    /**
     * App 启动 / 回前台时调用：还穿着且壁纸是昨天的 → 后台换成今天的；
     * 顺便补排明天零点的闹钟（装完更新/进程被杀后，AlarmManager 里的链可能丢了）。
     */
    fun onAppForeground(ctx: Context) {
        // 维护/测试用：仅 DEBUG 构建响应外部文件 uniform-force-day（把 appliedDay 回退一天，
        // 强制走一次「跨天重贴壁纸」并验证日志；文件随即删除）。Release 包构建期常量 DEBUG=false，
        // 整段不会执行，外部应用无法通过放置同名文件触发布局/壁纸操作。
        if (com.local.bambi.BuildConfig.DEBUG) {
            runCatching {
                val f = java.io.File(ctx.getExternalFilesDir(null), "uniform-force-day")
                if (f.exists()) {
                    f.delete()
                    setAppliedDay(ctx, LocalDay.today() - 1)
                }
            }
        }
        runCatching { UniformDayAlarm.reschedule(ctx) }
        if (!uniformShouldBeOn(ctx)) return
        val appCtx = ctx.applicationContext
        Thread {
            runCatching {
                // 旧版把铃声片段留在公共 Ringtones；穿着制服升级后迁移到 Android/media/<包名>/
                UniformExtras.migrateLegacySoundIfNeeded(appCtx)
                if (isStaleForToday(appCtx)) refreshWallpaperForToday(appCtx)
                else enforceWallpaperIfChanged(appCtx)
            }
        }.start()
    }

    /**
     * 脱下制服，把壁纸还回去。只有真穿着才动，避免误 clear 掉玩家自己的壁纸。
     * @return 是否真的还原了
     */
    fun restore(ctx: Context): Boolean {
        // 铃声先独立处理：即使「制服穿着」标志已经丢了（上次还原失败被提前清掉），
        // 只要系统里还挂着 bambi-* 片段也要还原 —— 否则就是"制服关了、通知音还是制服的"。
        runCatching { UniformExtras.restoreSoundIfPending(ctx) }

        if (!applied(ctx)) {
            runCatching { LauncherState.onUniformChanged(ctx) }
            return false
        }
        val wm = runCatching { WallpaperManager.getInstance(ctx) }.getOrNull() ?: return false

        // 桌面 / 锁屏各找各的还原目标：
        //   桌面：preset_desk → 旧快照 → 系统默认
        //   锁屏：preset_lock → preset_desk（没单独设就跟着桌面）→ 旧快照 → 系统默认
        val snapshot = snapshotFile(ctx).takeIf { it.exists() && it.length() > 0 }
        val deskPreset = presetFile(ctx, PresetTarget.DESK).takeIf { it.exists() && it.length() > 0 }
        val lockPreset = presetFile(ctx, PresetTarget.LOCK).takeIf { it.exists() && it.length() > 0 }
        val deskFile = deskPreset ?: snapshot
        val lockFile = lockPreset ?: deskPreset ?: snapshot
        // 先落状态再调身份层：LauncherState 要读到 applied=false 才知道该切回 bambi。
        setApplied(ctx, false)
        UniformDayAlarm.cancel(ctx)
        runCatching { UniformExtras.restore(ctx) }
        // 场景音效：脱下时说 safe and secure
        runCatching { TriggerSound.play(ctx, TriggerSound.SAFE_AND_SECURE) }
        return try {
            if (deskFile != null || lockFile != null) {
                val deskBmp = deskFile?.let { UniformWallpaperCodec.decodeFile(it, MAX_DECODE_W) }
                val lockBmp = when {
                    lockFile == null -> null
                    lockFile == deskFile -> deskBmp
                    else -> UniformWallpaperCodec.decodeFile(lockFile, MAX_DECODE_W)
                }
                UniformWallpaperWriter.setWallpaperSeparate(wm, deskBmp, lockBmp)
                if (deskBmp != null && deskBmp !== lockBmp) deskBmp.recycle()
                lockBmp?.recycle()
                log(
                    ctx,
                    "已脱下，还原为 桌面=${deskFile?.name ?: "系统默认"} 锁屏=${lockFile?.name ?: "系统默认"}",
                )
            } else {
                // 没有可用的原壁纸：回系统默认，比"一直穿着脱不掉"好
                wm.clear(WallpaperManager.FLAG_SYSTEM)
                wm.clear(WallpaperManager.FLAG_LOCK)
                log(ctx, "已脱下，还原为系统默认壁纸（没有可用的原壁纸）")
            }
            true
        } catch (t: Throwable) {
            // 还原失败（系统拒绝写壁纸等）：把 applied 立回去。
            // 否则标志已经是 false，以后再叫 restore 会直接 early-return，
            // 制服就永远卡在身上 —— 正是"切到约束了制服还在"的成因之一。
            setApplied(ctx, true)
            UniformDayAlarm.schedule(ctx)
            log(ctx, "还原失败：${t.javaClass.simpleName} ${t.message}")
            false
        }
    }

    /** 界面里「常驻壁纸」选了图之后调这里：按目标（桌面/锁屏）存一份，脱下制服时用它还原。 */
    fun setPreset(ctx: Context, uri: Uri, target: PresetTarget): String {
        return try {
            val bmp = ctx.contentResolver.openInputStream(uri).use { input ->
                if (input == null) return com.local.bambi.i18n.L.s(R.string.uf_cant_read)
                // 先量尺寸，再按需采样解码
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeStream(input, null, bounds)
                if (bounds.outWidth <= 0) return com.local.bambi.i18n.L.s(R.string.uf_cant_open)
                var sample = 1
                while (bounds.outWidth / (sample * 2) >= MAX_DECODE_W) sample *= 2
                val opts = BitmapFactory.Options().apply { inSampleSize = sample }
                ctx.contentResolver.openInputStream(uri).use { again ->
                    if (again == null) return com.local.bambi.i18n.L.s(R.string.uf_cant_read)
                    BitmapFactory.decodeStream(again, null, opts)
                }
            } ?: return com.local.bambi.i18n.L.s(R.string.uf_cant_open)

            val f = presetFile(ctx, target)
            f.parentFile?.mkdirs()
            f.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 92, it) }
            val w = bmp.width
            val h = bmp.height
            bmp.recycle()
            log(ctx, "常驻壁纸(${if (target == PresetTarget.DESK) "桌面" else "锁屏"})已保存：${w}x$h")
            ""
        } catch (t: Throwable) {
            fail(ctx, com.local.bambi.i18n.L.s(R.string.uf_save_failed, t.message ?: t.javaClass.simpleName))
        }
    }

    fun clearPreset(ctx: Context, target: PresetTarget): Boolean =
        runCatching { presetFile(ctx, target).delete() }.getOrDefault(false)

    // ---------------- 内部 ----------------

    /** 壁纸池目录（filesDir/uniform）。导入壁纸包时写这里；界面统计也读这里。 */
    fun wallpaperDir(ctx: Context): File = dir(ctx)

    /** 导入壁纸包时用来跳过保留名（常驻壁纸 / 快照 / 铃声）。 */
    fun isReservedWallpaperName(n: String): Boolean = isReservedName(n)

    /** 是不是有壁纸池可用（导入的或内置的）。空池时「手机制服」整项置灰，见 §12.34 第 6 步。 */
    fun hasWallPool(ctx: Context): Boolean = runCatching { UniformPool.wallPool(ctx).isNotEmpty() }.getOrDefault(false)

    /** 已导入的壁纸张数（filesDir/uniform，不含常驻壁纸/快照/铃声）。 */
    fun installedWallpaperCount(ctx: Context): Int = runCatching {
        dir(ctx).listFiles()
            ?.count { it.isFile && isImageName(it.name) && !isReservedName(it.name) } ?: 0
    }.getOrDefault(0)

    /** 已导入壁纸占用的字节数。 */
    fun installedWallpaperBytes(ctx: Context): Long = runCatching {
        dir(ctx).listFiles()
            ?.filter { it.isFile && isImageName(it.name) && !isReservedName(it.name) }
            ?.sumOf { it.length() } ?: 0L
    }.getOrDefault(0L)

    /** 内置壁纸张数（assets/uniform）。瘦包里是 0。 */
    fun builtinWallpaperCount(ctx: Context): Int = runCatching {
        ctx.assets.list(ASSET_DIR)?.count { isImageName(it) && !isReservedName(it) } ?: 0
    }.getOrDefault(0)

    internal fun isImageName(n: String) =
        n.endsWith(".jpg", true) || n.endsWith(".jpeg", true) ||
            n.endsWith(".png", true) || n.endsWith(".webp", true)

    /**
     * 不是池子图片的保留文件名（用户选的常驻壁纸、旧版单张常驻壁纸、还原快照、制服铃声）。
     * **漏一个就会被当池子图抽走** —— 所以三个常驻壁纸名都要列。
     */
    internal fun isReservedName(n: String) =
        n.equals(PRESET_DESK, true) || n.equals(PRESET_LOCK, true) ||
            n.equals(PRESET_LEGACY, true) || n.equals(SNAPSHOT, true) || n.equals("bell.mp3", true)

    /**
     * Android 13 及以下才可能成功：把当前壁纸画成 PNG 存一份。
     * Android 14 起系统一律抛 SecurityException，这里吞掉并返回 false。
     */
    private fun snapshotLegacy(ctx: Context): Boolean = runCatching {
        val wm = WallpaperManager.getInstance(ctx) ?: return@runCatching false
        val d = wm.drawable ?: return@runCatching false
        val w = d.intrinsicWidth.coerceAtLeast(1)
        val h = d.intrinsicHeight.coerceAtLeast(1)
        val s = (MAX_DECODE_W.toFloat() / w).coerceAtMost(1f)
        val bw = (w * s).toInt().coerceAtLeast(1)
        val bh = (h * s).toInt().coerceAtLeast(1)
        val bmp = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        d.setBounds(0, 0, bw, bh)
        d.draw(c)
        val f = snapshotFile(ctx)
        f.parentFile?.mkdirs()
        f.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bmp.recycle()
        true
    }.getOrDefault(false)

    private fun fail(ctx: Context, msg: String): String {
        log(ctx, "FAIL $msg")
        return msg
    }

    /**
     * 落两处：logcat（连着设备能直接看）+ getExternalFilesDir 下的文本（数据线/文件管理器能拷）。
     * 之前这块一行日志都没有，功能不生效时完全查不出原因。
     */
    fun log(ctx: Context, msg: String) {
        Log.i(TAG, msg)
        runCatching {
            val base = ctx.getExternalFilesDir(null) ?: return@runCatching
            base.mkdirs()
            val f = File(base, LOG_NAME)
            if (f.exists() && f.length() > 64_000) f.delete()
            val ts = SimpleDateFormat("MM-dd HH:mm:ss", Locale.US).format(Date())
            f.appendText("$ts  $msg\n")
        }
    }
}
