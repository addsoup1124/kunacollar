package com.local.bambi.immersive

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import com.local.bambi.BambiApp
import com.local.bambi.player.PlayerEngine

/**
 * 桌面名字的**实时状态**。
 *
 * Android 不允许运行时改 label，所以准备了四个 activity-alias，
 * 每个 alias 一个名字 + 一个图标，靠启用/禁用切换：
 *
 *   制服关              -> LauncherNormal        bambi        （原图标）
 *   制服开 + 播放中      -> LauncherUniformUsing   母狗使用中    （口球）
 *   制服开 + 未播放      -> LauncherUniformIdle    母狗待调教    （项圈）
 *   制服开 + 锁定期已听完 -> LauncherUniformDone    母狗已调教    （镣铐）
 *
 * **只在 App 退到后台时才切**：切 alias 会让系统认为"这个入口被移除/新增"，
 * 在前台切有可能影响当前任务。而桌面名字本来就只有 App 不在前台时才看得见。
 *
 * **防抖 90 秒**：暂停→继续这类抖动不该切两次；每次切换都要写 PackageManager
 * 并让桌面刷新，代价不低。
 *
 * 状态存在 PackageManager 里（系统级），进程被杀、重启手机都不会丢；
 * 应用启动时会按真实状态对齐一次，防止上次被强杀留下过期名字。
 */
object LauncherState {

    private const val NORMAL = "com.local.bambi.ui.LauncherNormal"

    /**
     * 名字词池：一次穿着期里只用一个词，三种状态共用。
     * 词在 Uniform.apply() 时抽一次并持久化，重新穿上才会换。
     */
    private val WORDS = listOf("", "Slut", "Urinal", "Slave")
    private val STATES = listOf("Idle", "Using", "Done")

    private fun alias(word: Int, state: Int): String =
        "com.local.bambi.ui.LauncherUniform" + WORDS[word.coerceIn(0, 3)] + STATES[state.coerceIn(0, 2)]

    private const val SP = "launcher_state"

    fun currentWord(ctx: Context): Int =
        ctx.applicationContext.getSharedPreferences(SP, Context.MODE_PRIVATE)
            .getInt("word", 0).coerceIn(0, 3)

    fun rerollWord(ctx: Context) {
        val w = (0..3).random()
        ctx.applicationContext.getSharedPreferences(SP, Context.MODE_PRIVATE)
            .edit().putInt("word", w).apply()
    }

    private fun ALL(ctx: Context): List<String> {
        val out = mutableListOf(NORMAL)
        for (w in 0..3) for (s in 0..2) out.add(alias(w, s))
        return out
    }

    /** 状态稳定多久之后才真正切换（毫秒）。 */
    private const val SETTLE_MS = 90_000L

    /** 启动时的观察窗口：没 Activity 上来才对齐（毫秒）。 */
    private const val INIT_DELAY_MS = 5_000L

    private val handler = Handler(Looper.getMainLooper())
    private var pending: Runnable? = null

    /** 有没有"必须立刻对齐"的变更在等着（穿/脱制服）。 */
    @Volatile private var pendingImmediate = false

    /**
     * App 是否在前台。
     *
     * **默认 false**：进程可能是被广播/服务拉起来的，那时没有任何 Activity 在前台。
     * 如果默认 true，这种启动方式下名字永远不会切（踩过：广播开制服后 alias 不动）。
     */
    @Volatile private var foreground = false

    /** 上次真正切到哪个 alias，用来避免重复写。 */
    private var current: String? = null

    fun init(ctx: Context) {
        runCatching { current = readCurrent(ctx) }
        // 启动时先别立刻切：可能马上就要拉起 Activity。
        // 给 5 秒窗口，期间有 Activity 上前台就会被 onForeground 取消；
        // 没有 Activity（广播/服务拉起）才真正对齐一次。
        pendingImmediate = true
        schedule(ctx, immediate = false, delayMs = INIT_DELAY_MS)
    }

    fun onForeground() {
        foreground = true
        cancel()
    }

    fun onBackground(ctx: Context) {
        foreground = false
        // 退到后台：有立刻对齐的需求就马上做，否则等状态稳定
        schedule(ctx, immediate = pendingImmediate)
    }

    /** 播放状态变化时调用；已经在后台才需要重新计时。 */
    fun onPlaybackChanged(ctx: Context) {
        if (!foreground) schedule(ctx, immediate = false)
    }

    /** 穿/脱制服后调用：这是明确的用户操作，标记为立刻对齐。 */
    fun onUniformChanged(ctx: Context) {
        pendingImmediate = true
        if (!foreground) schedule(ctx, immediate = true)
    }

    /**
     * 立刻对齐，**不等防抖**。
     *
     * 用在"用户明确换档 / 脱下制服 / 锁定期结束"这种场景。
     *
     * **但 App 在前台时只打标记、不真的切**：
     * 切 alias 会把当前这个 alias 一起禁用，而正在运行的任务正是用这个 alias 起的
     * （launcher 的 baseIntent 指向它）—— 系统会直接把这个任务整个移除
     * （logcat：`RecentTasks.cleanupDisabledPackageTasksLocked` -> `removetask`），
     * 表现就是"点一下开关被弹回桌面、再进 App 整页重新加载"。
     * 标记留在 [pendingImmediate]，退到后台那一下由 [onBackground] 立刻切，
     * 玩家在软件里的时候永远不会被打断。
     */
    fun forceSync(ctx: Context) {
        cancel()
        pendingImmediate = true
        if (foreground) return
        pendingImmediate = false
        runCatching { applyNow(ctx) }
    }

    private fun applyNow(ctx: Context): Boolean {
        val want = desired(ctx)
        if (want == current) return true
        setAlias(ctx, want)
        current = want
        Uniform.log(ctx, "桌面名字(立即) -> " + labelOf(want))
        return true
    }


    // ---------------- 内部 ----------------

    private fun cancel() {
        pending?.let { handler.removeCallbacks(it) }
        pending = null
    }

    private fun schedule(ctx: Context, immediate: Boolean, delayMs: Long = SETTLE_MS) {
        cancel()
        val app = ctx.applicationContext
        val r = Runnable {
            val done = runCatching { apply(app) }.getOrDefault(false)
            // 只有真跑过 apply 才清标记：如果因为前台被跳过，留到退后台时再做
            if (done) pendingImmediate = false
        }
        pending = r
        if (immediate) handler.post(r) else handler.postDelayed(r, delayMs)
    }

    /** 现在应该用哪个 alias？ */
    private fun desired(ctx: Context): String {
        // vivo/iQOO 的 OriginOS、荣耀 MagicOS 等系统：禁用旧 alias 时桌面会把快捷方式一起删掉，
        // 新 alias 又不会自动补到桌面，用户只看到"桌面应用被删除、实际还在"。
        // 目前只在小米/Redmi/POCO 的桌面上确认过 alias 切换不丢图标；其他系统一律保持 Bambi
        // 普通图标（安全默认），不再按品牌一个个补，避免漏掉荣耀等新机型。
        if (launcherIconIsFragile(ctx)) return NORMAL
        // 与铃声/壁纸守卫共用同一“正式穿着”语义：还原失败留下 restorePending 时
        // 不再把桌面名/图标当成仍穿着制服。
        if (!Uniform.isFormallyWorn(ctx)) return NORMAL
        val word = currentWord(ctx)
        if (PlayerEngine.isPlayingNow()) return alias(word, 1)
        // 没在播放：锁定期内 + 今天已经听完 -> 已调教；否则待调教
        val doneToday = runCatching {
            LockTerm.active && BambiApp.instance.course.todayCheckedIn()
        }.getOrDefault(false)
        return if (doneToday) alias(word, 2) else alias(word, 0)
    }

    private fun launcherIconIsFragile(ctx: Context): Boolean {
        val id = (Build.MANUFACTURER + " " + Build.BRAND).lowercase()
        val verifiedSafe = id.contains("xiaomi") || id.contains("redmi") || id.contains("poco")
        return !verifiedSafe
    }

    /** @return 是否真的执行了对齐（前台被跳过时返回 false） */
    private fun apply(ctx: Context): Boolean {
        if (foreground) return false            // 前台不切
        // **播放中不切**：切 alias 会让系统移除当前任务（cleanupDisabledPackageTasksLocked），
        // 在 vivo/iQOO 这类系统上会连带把进程 / 前台服务一起清掉 ——
        // 外部反馈的「熄屏后过一会儿自己退出、音频停止」正好落在 SETTLE_MS（90 秒）之后。
        // 名字晚对齐一会儿无所谓，播放断了才是大事；下次播放状态变化 / 再退后台会重试。
        if (PlayerEngine.isPlayingNow()) {
            Uniform.log(ctx, "桌面名字：播放中，跳过这次切换")
            return false
        }
        val want = desired(ctx)
        if (want == current) return true
        setAlias(ctx, want)
        current = want
        Uniform.log(ctx, "桌面名字 -> " + labelOf(want))
        return true
    }

    private fun labelOf(a: String): String {
        if (a == NORMAL) return "bambi"
        val words = listOf("母狗", "荡妇", "便器", "奴隶")
        val states = listOf("待调教", "使用中", "已调教")
        for (w in 0..3) for (s in 0..2) if (alias(w, s) == a) return words[w] + states[s]
        return a
    }

    private fun setAlias(ctx: Context, target: String) {
        val pm = ctx.packageManager
        // 先启用目标，再禁用其他：中间不会出现"桌面上没有图标"
        pm.setComponentEnabledSetting(
            ComponentName(ctx.packageName, target),
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
            PackageManager.DONT_KILL_APP,
        )
        for (a in ALL(ctx)) {
            if (a == target) continue
            pm.setComponentEnabledSetting(
                ComponentName(ctx.packageName, a),
                PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                PackageManager.DONT_KILL_APP,
            )
        }
    }

    private fun readCurrent(ctx: Context): String? {
        val pm = ctx.packageManager
        var sawDefault = false
        for (a in ALL(ctx)) {
            val state = runCatching {
                pm.getComponentEnabledSetting(ComponentName(ctx.packageName, a))
            }.getOrDefault(PackageManager.COMPONENT_ENABLED_STATE_DEFAULT)
            when (state) {
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED -> return a
                PackageManager.COMPONENT_ENABLED_STATE_DEFAULT -> sawDefault = true
            }
        }
        // 一次都没切过 = 全在 manifest 默认状态。manifest 里只有 LauncherNormal 默认启用。
        return if (sawDefault) NORMAL else null
    }
}
