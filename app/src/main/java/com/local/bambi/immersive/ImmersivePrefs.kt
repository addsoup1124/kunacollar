package com.local.bambi.immersive

import com.local.bambi.R

import android.content.Context
import com.local.bambi.admin.DeviceOwner
import com.local.bambi.player.PlayerEngine
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * 模式（档位）。三档是**包含**关系：沉浸 ⊂ 约束 ⊂ 支配。
 *
 * 沉浸（枚举值 OFF）= 普通音频播放器：播放控制全部可用，可挑天挑歌，下面所有机制都不执行。
 * 约束 = 只把"这一段音频"交出去：锁播放控制，别的照旧。
 * 支配 = 在约束之上把手机交出去：接管屏幕/通知/App/制服，离开即作废。
 *
 * ⚠️ 枚举值 `OFF` 的用户可见名字是「沉浸」，不是"关闭"。
 * 播放控制锁的判定是 `mode != Mode.OFF`，也就是**只有约束/支配才锁**，沉浸不锁。
 *
 * 为什么用档位而不是一堆独立开关：
 * 开关拆散了会拼出互相矛盾的组合（比如"藏进度但没锁倍速"），
 * 玩家自己也会搞不清哪个组合对应哪种关系。档位表达的是**交出多少控制权**，
 * 最后一档才对单独的项目开口子。
 *
 * 用 Compose 的 mutableStateOf 存，是为了设置页改完、播放页立刻跟着变。
 */
object ImmersivePrefs {

    private const val SP = "bambi"
    private const val MODE_COOLDOWN_MS = 24L * 60L * 60L * 1000L
    private const val KEY_MODE_COOLDOWN_UNTIL = "imm/modeCooldownUntil"

    /** 为什么当前不能切到目标档位。 */
    enum class ModeBlock {
        LOCK_TERM,
        COLLAR,
        COOLDOWN,
    }

    enum class Mode(private val labelRes: Int, private val descRes: Int) {
        /** 沉浸：普通音频播放器，只是播放而已。 */
        OFF(R.string.ip_immersive, R.string.ip_immersive_desc),

        /** 约束：播放期这段音频不归你，但离开应用不惩罚。 */
        IMMERSIVE(R.string.ip_restrained, R.string.ip_restrained_desc),

        /** 支配：在约束之上接管手机；离开应用这一段就作废。 */
        FULL(R.string.ip_dom, R.string.ip_dom_desc);

        /**
         * 标签按当前语言取值，**不能**在构造期缓存 —— 英文包里类初始化时
         * 一旦取到中文，整个进程都改不回来（实测过的坑）。
         */
        val label: String get() = com.local.bambi.i18n.L.s(labelRes)
        val desc: String get() = com.local.bambi.i18n.L.s(descRes)
    }

    /**
     * 「约束」和「支配」档是否可用。
     *
     * 两档都依赖"今天该听哪一天"，而那是「计划」课程模式才有的东西；
     * 自由模式没有每日任务，所以只剩「沉浸」一档可开。
     */
    fun dominantAvailable(ctx: android.content.Context): Boolean =
        ctx.getSharedPreferences("course3", android.content.Context.MODE_PRIVATE)
            .getString("global/mode", "COURSE") != "FREE"

    /** 项圈是否真的戴着（Device Owner + setUninstallBlocked 生效）。 */
    fun isCollarWearing(ctx: Context): Boolean = DeviceOwner.isUninstallBlocked(ctx)

    /**
     * 开启项圈前把状态准备到可佩戴：计划模式 + 至少约束档。
     * 已经是约束/支配就保持；在沉浸或自由就自动切到计划 + 约束（默认值）。
     */
    fun prepareCollarMode(ctx: Context) {
        val app = ctx.applicationContext
        if (!dominantAvailable(app)) {
            runCatching {
                com.local.bambi.BambiApp.instance.course.mode = com.local.bambi.data.CourseMode.COURSE
            }
        }
        if (mode == Mode.OFF) {
            setMode(ctx, Mode.IMMERSIVE)
        }
    }

    /** 距离可以降档还有多久；0 = 没有冷却。 */
    fun modeCooldownRemaining(ctx: Context): Long =
        (modeCooldownUntil(ctx) - System.currentTimeMillis()).coerceAtLeast(0L)

    /** 冷却截止的墙钟时刻（毫秒）；0 或已过期 = 无冷却。诊断/排查用。 */
    fun modeCooldownUntil(ctx: Context): Long =
        sp(ctx).getLong(KEY_MODE_COOLDOWN_UNTIL, 0L)

    /**
     * 课程模式切换的闸门：
     *   - 锁定期进行中：锁定期本身把课程固定在计划模式（硬锁）；
     *   - 自由 → 计划是升档，除锁定期外不拦（不受项圈/冷却影响）；
     *   - 计划 → 自由会降成沉浸，戴项圈或冷却中必须锁住。
     */
    fun courseModeBlockReason(ctx: Context, targetFree: Boolean): ModeBlock? =
        courseModeBlockReasonPure(
            lockTermActive = LockTerm.active,
            targetFree = targetFree,
            collarWearing = isCollarWearing(ctx),
            cooldownActive = modeCooldownRemaining(ctx) > 0L,
        )

    /**
     * [courseModeBlockReason] 的纯策略版本（JVM 可测）：
     * 锁定期最容易挡住（计划→自由也算）；只挡降档；先项圈后冷却。
     */
    internal fun courseModeBlockReasonPure(
        lockTermActive: Boolean,
        targetFree: Boolean,
        collarWearing: Boolean,
        cooldownActive: Boolean,
    ): ModeBlock? {
        if (lockTermActive) return ModeBlock.LOCK_TERM
        if (!targetFree) return null
        if (collarWearing) return ModeBlock.COLLAR
        if (cooldownActive) return ModeBlock.COOLDOWN
        return null
    }

    /** 冷却中或戴着项圈时，计划 → 自由会降成沉浸，必须锁住。 */
    fun courseDowngradeBlocked(ctx: Context): Boolean =
        courseModeBlockReason(ctx, targetFree = true) != null

    private fun rank(m: Mode): Int = when (m) {
        Mode.OFF -> 0
        Mode.IMMERSIVE -> 1
        Mode.FULL -> 2
    }

    /** 当前能不能切到 target；不能则返回原因。升档永远允许（升档本身会重新开始 24h 冷却）。 */
    fun modeBlockReason(ctx: Context, target: Mode): ModeBlock? =
        modeBlockReasonPure(
            current = mode,
            target = target,
            lockTermActive = LockTerm.active,
            collarWearing = isCollarWearing(ctx),
            cooldownActive = modeCooldownRemaining(ctx) > 0L,
        )

    /**
     * [modeBlockReason] 的纯策略版本（JVM 可测）：
     *   - 锁定期内除「支配」外都不能切；
     *   - 升档永远允许；
     *   - 降档先看项圈（COLLAR），再看 24h 冷却（COOLDOWN）。
     */
    internal fun modeBlockReasonPure(
        current: Mode,
        target: Mode,
        lockTermActive: Boolean,
        collarWearing: Boolean,
        cooldownActive: Boolean,
    ): ModeBlock? {
        if (lockTermActive && target != Mode.FULL) return ModeBlock.LOCK_TERM
        if (rank(target) < rank(current)) {
            if (collarWearing) return ModeBlock.COLLAR
            if (cooldownActive) return ModeBlock.COOLDOWN
        }
        return null
    }

    var mode by mutableStateOf(Mode.OFF)
        private set

    // ---------------- 全控档的细分开关 ----------------
    // 勾了才执行；全不勾就等于com.local.bambi.i18n.L.s(R.string.ip_immersive)。

    /** 接管屏幕：播放期黑屏，只留一个停止。 */
    var holdScreen by mutableStateOf(true)
        private set

    /** 静音通知：播放期其余通知全部静音，来电一律放行。 */
    var muteNotifications by mutableStateOf(true)
        private set

    /** 扣住 App：勾选的那些 App 播放期打不开。 */
    var holdApps by mutableStateOf(true)

    /** 走完才给码：当天音频完整走完，6 位码才亮出来，输入才把 App 拿回来。 */
    var requireCode by mutableStateOf(true)
        private set

    /** 手机制服：把壁纸（后续还有通知音/名字）换成它给的那套。 */
    var holdUniform by mutableStateOf(false)

    /** 场景音效：穿脱制服 / 结算 / 锁定期 / 提醒时的触发词提示音。播放期间永不发声。 */
    /**
     * 是否响提示音（穿脱制服、结算时）。
     *
     * v5.51 起不再单独暴露开关：它跟着「手机制服」走。
     * 留下的这个状态只是为了让 TriggerSound 有个统一判断点，
     * UI 上已经用 holdUniform 代替，见 ImmersiveSettings。
     */
    val sceneSounds: Boolean
        get() = holdUniform

    /** 全控档里被扣住的 App 包名。 */
    var heldPackages by mutableStateOf<Set<String>>(emptySet())
        private set

    /** 模式开着（沉浸及以上）。 */
    val on: Boolean get() = mode != Mode.OFF

    /**
     * 播放控制归它：不能暂停、切歌、拖进度、改倍速、设定时、改循环。
     *
     * **只有约束/支配生效**；沉浸档（OFF）是普通播放器，这条为 false。
     * 判定写的是 `!= OFF`：`OFF` 是「沉浸」，别读成"关闭"。
     */
    val playbackLocked: Boolean get() = mode != Mode.OFF

    /** 全控档里的某一项现在是否生效。 */
    fun full(flag: Boolean): Boolean = mode == Mode.FULL && flag

    /**
     * 约束及以上（含支配）且这个开关开着。
     *
     * 给「约束档也能开」的功能用：**手机制服、静音通知**。
     * 支配专属的（接管屏幕 / 限制应用 / 离开记账 / 走完给码）仍然用 [full]。
     */
    fun active(flag: Boolean): Boolean = mode != Mode.OFF && flag

    fun load(ctx: Context) {
        val sp = ctx.getSharedPreferences(SP, Context.MODE_PRIVATE)
        mode = runCatching { Mode.valueOf(sp.getString("imm/mode", "OFF") ?: "OFF") }
            .getOrDefault(Mode.OFF)
        // 自由课程模式下只剩「沉浸」：以前开在约束/支配的，启动时落回沉浸。
        // 但戴项圈或档位冷却中不能借“启动时兜底”偷偷降档。
        val directLowerBlocked = DeviceOwner.isUninstallBlocked(ctx) ||
            sp.getLong(KEY_MODE_COOLDOWN_UNTIL, 0L) > System.currentTimeMillis()
        if (!dominantAvailable(ctx) && mode != Mode.OFF && !directLowerBlocked) {
            mode = Mode.OFF
            sp.edit().putString("imm/mode", Mode.OFF.name).apply()
        }
        holdScreen = sp.getBoolean("imm/full/holdScreen", true)
        muteNotifications = sp.getBoolean("imm/full/mute", true)
        holdApps = sp.getBoolean("imm/full/apps", true)
        requireCode = sp.getBoolean("imm/full/code", true)
        holdUniform = sp.getBoolean("imm/full/uniform", false)
        // 壁纸池为空（瘦包还没导入壁纸包）时「手机制服」不可用：
        // 开关强制关掉，避免停在一个点不动的开着状态（规格 §3.6）。
        // 池子存在（导入过壁纸包 / 完整包内置）时什么都不做。
        if (holdUniform && !runCatching { Uniform.hasWallPool(ctx) }.getOrDefault(true)) {
            holdUniform = false
            sp.edit().putBoolean("imm/full/uniform", false).apply()
        }
        heldPackages = runCatching {
            sp.getStringSet("imm/full/held", emptySet())?.toSet() ?: emptySet()
        }.getOrDefault(emptySet())
        // 第一次打开「限制应用」的默认名单：自动选娱乐类，通讯/系统由 Held.NEVER 排除。
        // 只做一次（defaultsInit），之后用户自己清空就尊重用户。
        if (holdApps && heldPackages.isEmpty() && !sp.getBoolean("imm/full/defaultsInit", false)) {
            runCatching {
                heldPackages = Held.suggested(ctx).toSet()
                sp.edit()
                    .putStringSet("imm/full/held", heldPackages)
                    .putBoolean("imm/full/defaultsInit", true)
                    .apply()
            }
        }
        // 顺手把无障碍的开关状态读进来，判定路径就不用每次去查 Settings
        runCatching { BambiAccessibilityService.refreshEnabled(ctx) }
    }


    /**
     * 状态自愈：自由模式没有「今天该听」，支配档的接管/锁定期全靠它。
     * 「自由 + 支配」这个组合一出现，启动时就会在依赖当前天的那条路径上崩掉，
     * 而且崩之前状态已经存盘 —— 表现为"从此每次启动都崩，只能清数据"。
     * 所以每次启动都夹一次：自由模式下档位不高于「约束」。
     */
    fun sanitizeForFree(ctx: Context, free: Boolean) {
        if (!free) return
        if (mode != Mode.OFF) {
            setMode(ctx, Mode.OFF)
        }
    }

    fun setMode(ctx: Context, m: Mode) {
        // 自由课程模式只有「沉浸」一档：约束/支配都依赖"今天该听哪天"，
        // 自由模式没有每日任务，开了也没意义。
        val actual = if (!dominantAvailable(ctx) && m != Mode.OFF) Mode.OFF else m
        // 锁定期固定在支配；戴项圈/升档后的 24h 冷却内不能降档。这里也是绕过界面时的最后一道闸。
        if (modeBlockReason(ctx, actual) != null) return
        val changed = actual != mode
        mode = actual
        val editor = sp(ctx).edit().putString("imm/mode", actual.name)
        if (changed) {
            editor.putLong(KEY_MODE_COOLDOWN_UNTIL, System.currentTimeMillis() + MODE_COOLDOWN_MS)
        }
        editor.apply()
        // 切进约束档或支配档：把只有沉浸档才允许改的三项收回默认（倍速 1.0×、定时停止、循环模式播完停）。
        // 界面上这三样在约束档和支配档里整块隐藏，不收回来玩家就再也改不掉，
        // 而它们会实实在在影响本档行为（1.5× 听完一天、定时器在约束档里当暂停用、单曲循环永远走不完当天）。
        if (actual != Mode.OFF) {
            runCatching { PlayerEngine.enforceLockedDefaults() }
        }
        // 切回沉浸 = 把所有运行时接管收干净：静音、制服、轮询、扣住的 App、桌面名字。
        if (actual == Mode.OFF) {
            runCatching { ImmersiveSession.shutdown() }
            runCatching { Held.release(ctx) }
            if (!LockTerm.active) {
                runCatching { LauncherState.forceSync(ctx) }
            }
        } else {
            // 约束 ⇄ 支配：按新档位对账。
            // **不能**再无条件 shutdown —— 制服、静音现在是约束/支配共用的，
            // 那样会把「支配→约束」时还该穿着的制服脱掉。
            runCatching { ImmersiveSession.reconcile(ctx) }
        }
        // 切档后让通知栏/锁屏按新档位重画：约束档与支配档要撤掉所有播放按钮，沉浸档要装回来。
        // 队列还在 = 有播放会话（播放中或暂停），这时通知已经存在，重画才安全；
        // 没会话时不去 startService（会平白拉起一个服务，还可能撞后台限制）。
        if (PlayerEngine.state.value.queue.isNotEmpty()) {
            runCatching {
                ctx.applicationContext.startService(
                    android.content.Intent(ctx, com.local.bambi.player.PlaybackService::class.java)
                        .setAction(com.local.bambi.player.PlaybackService.ACTION_REFRESH)
                )
            }
        }
    }

    fun setHoldScreen(ctx: Context, on: Boolean) {
        holdScreen = on
        put(ctx, "imm/full/holdScreen", on)
    }

    fun setMuteNotifications(ctx: Context, on: Boolean) {
        muteNotifications = on
        put(ctx, "imm/full/mute", on)
        // 正在播放时立刻生效/停止，不用等下一首歌（约束/支配都能开这项）
        runCatching { ImmersiveSession.reconcile(ctx) }
    }

    fun setHoldApps(ctx: Context, on: Boolean) {
        holdApps = on
        put(ctx, "imm/full/apps", on)
        // 播放中开/关都立刻生效：开=马上扣住，关=马上放回
        runCatching { ImmersiveSession.reconcile(ctx) }
    }


    fun setRequireCode(ctx: Context, on: Boolean) {
        requireCode = on
        put(ctx, "imm/full/code", on)
    }

    /**
     * 手机制服开关。**打开就立刻穿上**（不等下一次播放）——否则玩家开了开关看不到任何变化，
     * 分不清是没生效还是没到时候。关掉立刻还原。
     *
     * @return 给界面看的一句话（空串 = 一切正常）
     */
    fun setHoldUniform(ctx: Context, on: Boolean): String {
        holdUniform = on
        put(ctx, "imm/full/uniform", on)
        if (!on) {
            runCatching { Uniform.restore(ctx) }
            return ""
        }
        if (mode == Mode.OFF) return com.local.bambi.i18n.L.s(R.string.uf_need_level)
        return runCatching { Uniform.apply(ctx) }
            .getOrElse { com.local.bambi.i18n.L.s(R.string.uf_set_failed_generic, it.message ?: it.javaClass.simpleName) }
    }

    /**
     * 只写开关，**不立刻穿上**。
     *
     * 给「开始锁定期」用：那边自己会调一次 [Uniform.apply]。原来两处都调，
     * 等于把"解码壁纸 + 写系统壁纸 + 换铃声 + 切桌面名"整做两遍，
     * 全在主线程上 —— 点一下"1 天"要卡好几秒，看着就是"点了没反应"。
     */
    fun setHoldUniformPref(ctx: Context, on: Boolean) {
        holdUniform = on
        put(ctx, "imm/full/uniform", on)
    }

    /** 勾/取消一个被扣住的 App。 */
    fun setHeldPackage(ctx: Context, pkg: String, on: Boolean) {
        heldPackages = if (on) heldPackages + pkg else heldPackages - pkg
        sp(ctx).edit()
            .putStringSet("imm/full/held", heldPackages)
            .putBoolean("imm/full/defaultsInit", true)
            .apply()
    }

    /** 一次替换整份名单（默认娱乐 App / 重置都走这个）。 */
    fun setHeldPackages(ctx: Context, pkgs: Set<String>) {
        heldPackages = pkgs
        sp(ctx).edit()
            .putStringSet("imm/full/held", heldPackages)
            .putBoolean("imm/full/defaultsInit", true)
            .apply()
    }

    private fun sp(ctx: Context) = ctx.getSharedPreferences(SP, Context.MODE_PRIVATE)

    private fun put(ctx: Context, key: String, on: Boolean) {
        sp(ctx).edit().putBoolean(key, on).apply()
    }
}
