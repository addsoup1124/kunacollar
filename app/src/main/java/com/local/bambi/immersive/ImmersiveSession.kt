package com.local.bambi.immersive

import android.content.Context
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.local.bambi.player.PlayerEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * 档位运行时（三档见 [ImmersivePrefs.Mode]）。
 *
 * 分工：
 *   * 约束档：限制应用、静音通知、手机制服；
 *   * 支配档：在约束之上加“离开判定”。
 *
 * 关键实现约束（都是刻意的）：
 *
 * * **离开 = 离开 bambi**：看 [ForegroundTracker.insideBambi]，不看是哪个 App，
 *   也不看有没有开「接管屏幕」。
 * * **退后台 3 秒落定**（[LEAVE_SETTLE_MS]）；`poll` 的 20 秒只做 `onStop` 没触发时的兜底。
 * * **息屏不算离开**；蜂窝通话/响铃不算离开（[PhoneCall]），微信语音算。
 */
object ImmersiveSession {

    private const val POLL_MS = 3_000L

    /** 离开多久才算数。低于这个值的都当误判。 */
    private const val AWAY_GRACE_MS = 20_000L

    /** 息屏后这段时间内，任何"离开"判定都不算数（等系统把屏幕状态落定）。 */
    private const val SCREEN_OFF_GUARD_MS = 3_000L

    /**
     * 离开判定的落定时间。
     *
     * 退到后台不是立刻判离开，等这么久再看一次：灭屏瞬间屏幕状态在不同 ROM 上落定快慢不一，
     * 太早判会把"锁屏继续听"误判成离开。几秒钟对人没有实际影响。
     */
    private const val LEAVE_SETTLE_MS = 3_000L

    // 2026-12-13：电话/来电不再单独豁免离开判定。
    // 用户口径：“不管是电话还是微信，重点是离开就是要作废”。
    // 电话 App 仍在 Held.NEVER 白名单里（不会被“限制应用”拦），
    // 但“支配档离开 bambi 就作废”按人离开算，不按去了哪个 App 算。

    private var app: Context? = null
    private var ticker: Job? = null
    private var sessionActive = false

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    /** 手机制服的 apply/refresh/restore 统一走这个应用级 IO Scope + 互斥锁，避免快速切档/开关时并发写壁纸。 */
    private val uniformScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val uniformMutex = Mutex()

    /** 现在这一刻算不算"人不在"。UI 要显示状态，所以是 Compose 状态。 */
    var awayNow by mutableStateOf(false)
        private set

    /** 上一次判定到"在离开"的单调时钟。0 = 当前不在离开。 */
    private var awaySince = 0L

    fun init(ctx: Context) {
        if (app == null) app = ctx.applicationContext
        ensureScreenOffReceiver(ctx)
    }

    // ---------------- 息屏竞态 ----------------

    /**
     * 最近一次息屏的单调时刻。
     *
     * 只为一件事：堵"灭屏那一瞬间"的竞态。屏幕已经黑了，但
     * `PowerManager.isInteractive` 还没翻过来（或锁屏界面还没算 locked）时，
     * `onAppLeftForeground` 的 300ms 复核会把"锁屏继续听"误判成离开，把播放停掉 ——
     * 外部反馈的"息屏后音频自己停了"就是这一类。
     * 普通 App 收不到 manifest 版的 ACTION_SCREEN_OFF，只能动态注册。
     */
    @Volatile
    private var lastScreenOffAt = 0L

    private var screenOffReceiver: android.content.BroadcastReceiver? = null

    private fun ensureScreenOffReceiver(ctx: Context) {
        if (screenOffReceiver != null) return
        val r = object : android.content.BroadcastReceiver() {
            override fun onReceive(c: Context?, intent: android.content.Intent?) {
                if (intent?.action == android.content.Intent.ACTION_SCREEN_OFF) {
                    lastScreenOffAt = SystemClock.elapsedRealtime()
                }
            }
        }
        runCatching {
            ctx.applicationContext.registerReceiver(
                r,
                android.content.IntentFilter(android.content.Intent.ACTION_SCREEN_OFF),
            )
        }
        screenOffReceiver = r
    }

    /** 刚刚息屏（屏幕状态可能还没落定）→ 一律不算离开。 */
    private fun justWentScreenOff(): Boolean =
        lastScreenOffAt != 0L &&
            SystemClock.elapsedRealtime() - lastScreenOffAt < SCREEN_OFF_GUARD_MS

    // ---------------- 播放期生命周期 ----------------

    /**
     * 播放开始（或换曲）。由 PlayerEngine 的 resume() 调用。
     *
     * 约束/支配都进这里：约束负责「限制应用 / 静音通知 / 手机制服」，
     * 支配再加「离开判定」。具体开哪些见 [reconcile]。
     */
    fun onPlaybackStarted() {
        val ctx = app ?: return
        // 沉浸档什么都不跑（普通播放器）
        if (ImmersivePrefs.mode == ImmersivePrefs.Mode.OFF) return
        ensureSession()
        reconcile(ctx)
    }

    /** 起一段会话：复位离开状态。已经是 active 就不动。 */
    private fun ensureSession() {
        if (sessionActive) return
        sessionActive = true
        awaySince = 0L
        awayNow = false
    }

    /**
     * 按当前档位和开关「对账」：该开的开、该关的关。幂等。
     *
     * 调用点：
     *   * 播放开始（[onPlaybackStarted]）
     *   * 约束 ⇄ 支配 换档（`ImmersivePrefs.setMode`）
     *
     * 分工：
     *   * **支配专属**：离开判定 / 轮询
     *   * **约束及以上**：限制应用、静音通知、手机制服
     */
    fun reconcile(ctx: Context) {
        val mode = ImmersivePrefs.mode
        if (mode == ImmersivePrefs.Mode.OFF) {
            shutdown()
            // 兜底：OFF 不该扣着任何 App（正常路径 setMode 已经 release 过）
            runCatching { Held.release(ctx) }
            return
        }
        val playing = PlayerEngine.isPlayingNow()

        // ---- 支配专属：离开判定 ----
        if (mode == ImmersivePrefs.Mode.FULL) {
            if (playing) startPolling(ctx) else stopPolling()
        } else {
            // 从支配降下来：停轮询，清掉离开状态
            stopPolling()
            awayNow = false
            awaySince = 0L
        }

        // ---- 约束及以上：限制应用（2026-12-13 起与支配共用）----
        // 它只负责"拦住"，不负责离开判定和播放进度；所以这里只开/关扣住状态。
        if (ImmersivePrefs.active(ImmersivePrefs.holdApps)) {
            if (playing) runCatching { Held.begin(ctx) }
        } else {
            runCatching { Held.release(ctx) }
        }

        // ---- 约束及以上：静音通知（没在播放就不占着勿扰）----
        if (ImmersivePrefs.active(ImmersivePrefs.muteNotifications) && playing) {
            runCatching { QuietHour.start(ctx) }
        } else {
            runCatching { QuietHour.stop(ctx) }
        }

        // ---- 约束及以上：手机制服 ----
        // 还没穿 → 穿；已经穿着但壁纸是昨天的 → 只按"今天"重贴一次壁纸（不重抽词/重写图标铃声）。
        // 同一天内不重贴：每次都解码大图 + 写系统壁纸，主线程上就是"卡一下"。
        if (ImmersivePrefs.active(ImmersivePrefs.holdUniform) &&
            (!Uniform.isApplied(ctx) || Uniform.isStaleForToday(ctx))) {
            scheduleUniformSync(ctx.applicationContext)
        } else if (!ImmersivePrefs.active(ImmersivePrefs.holdUniform) && Uniform.isApplied(ctx)) {
            // 开关已经关了、制服还挂在身上（还原失败过）→ 趁对账时再试一次
            scheduleUniformSync(ctx.applicationContext)
        }
    }

    /**
     * 单飞调度手机制服同步：同一个 IO Scope + Mutex 串行；普通同步在锁内重新读取当前开关/档位，
     * 避免排队期间用户已经关掉制服却仍执行旧 apply。forceRestore 用于 shutdown 的立即还原语义。
     */
    private fun scheduleUniformSync(appCtx: Context, forceRestore: Boolean = false) {
        uniformScope.launch {
            uniformMutex.withLock {
                runCatching {
                    if (forceRestore) {
                        if (!LockTerm.active) Uniform.restore(appCtx)
                    } else if (ImmersivePrefs.active(ImmersivePrefs.holdUniform)) {
                        if (Uniform.isApplied(appCtx)) {
                            if (Uniform.isStaleForToday(appCtx)) Uniform.refreshWallpaperForToday(appCtx)
                        } else Uniform.apply(appCtx)
                    } else if (Uniform.isApplied(appCtx)) {
                        Uniform.restore(appCtx)
                    }
                }
            }
        }
    }

    /**
     * 播放停下。由 PlayerEngine 的两条路径调用：暂停（[pauseInternal]）和停止（[stop]）。
     *
     * @param releaseHold 只有**玩家自己按停止**才传 true。
     *   暂停、来电、切出去停在后台都不算 —— 那些情况下限制要一直挂着，
     *   否则"划走一下"就能把锁绕过去。期外没有码这层，唯一的口子就是停止按钮。
     */
    fun onPlaybackStopped(releaseHold: Boolean = false) {
        // 已经因为“被抢焦点”停过一次（sessionActive=false）之后，玩家再按停止
        // 仍然要把限制放回去 —— 所以 releaseHold=true 不能被上面的 early-return 吃掉。
        if (!sessionActive && !releaseHold) return
        sessionActive = false
        stopPolling()
        awayNow = false
        awaySince = 0L

        val ctx = app
        if (ctx != null) {
            // 手机那层还回去。**壁纸不在这里还** ——
            // 手机制服：当天音频完整走完才还原（可能在第二天），停了不还原。
            runCatching { QuietHour.stop(ctx) }
            // 期外：只有"按了停止"才把限制还回去；暂停 / 切后台一直扣着。
            // 期内：整期一直扣着，连停止也不放。
            if (releaseHold && !LockTerm.active) runCatching { Held.release(ctx) }
        }
    }

    /**
     * 玩家把模式关掉/换档：立刻停掉所有运行时接管。
     * 不解扣住的 App（那是 [Held] 的事）。
     */
    fun shutdown() {
        stopPolling()
        awayNow = false
        awaySince = 0L
        sessionActive = false
        val ctx = app ?: return
        runCatching { QuietHour.stop(ctx) }
        // 还原壁纸要解码原图 + 写系统壁纸，主线程做就是"切档卡一下"。
        // 唯一的一次还原放在这里、丢 IO；调用方（ImmersivePrefs.setMode）不再重复调。
        if (!LockTerm.active) {
            val appCtx = ctx.applicationContext
            scheduleUniformSync(appCtx, forceRestore = true)
        }
        runCatching { Coyote.stopPlayback() }
    }

    private fun startPolling(ctx: Context) {
        if (ticker?.isActive == true) return
        ticker = scope.launch {
            while (true) {
                delay(POLL_MS)
                // 一次异常不能把这条心跳带走：协程死了 sessionActive 还是 true，
                // onPlaybackStarted 就再也不会重新起它，之后整段播放都不会再判离开
                // （表现就是"离开没反应"，而且日志里什么都没有）。
                runCatching { poll(ctx) }.onFailure { e ->
                    com.local.bambi.player.PlayLog.log(
                        ctx, "poll error: ${e.javaClass.simpleName}: ${e.message}"
                    )
                }
            }
        }
    }

    private fun stopPolling() {
        ticker?.cancel()
        ticker = null
    }

    private fun poll(ctx: Context) {
        // 离开判定只在「支配」档做：约束档离开不作废，所以整段直接跳过。
        if (ImmersivePrefs.mode != ImmersivePrefs.Mode.FULL) return
        if (!PlayerEngine.isPlayingNow()) {
            // 没在放就不记账
            awaySince = 0L
            awayNow = false
            return
        }

        val away = ForegroundTracker.isAwayNow(ctx)
        awayNow = away

        if (!away) {
            awaySince = 0L
            return
        }

        // 来电 / 通话中不算离开：这是系统强制，玩家没得选。
        // 只认蜂窝通话；微信语音不算（用户口径：微信也算离开）。
        if (PhoneCall.inCall(ctx)) {
            awaySince = 0L
            awayNow = false
            return
        }

        // 刚息屏：屏幕状态可能还没落定，这一拍不算离开
        if (justWentScreenOff()) {
            awaySince = 0L
            awayNow = false
            return
        }

        val pkg = if (ForegroundTracker.hasFineGrained()) {
            ForegroundTracker.currentForegroundPackage()
        } else {
            null
        }

        val nowE = SystemClock.elapsedRealtime()
        if (awaySince == 0L) {
            awaySince = nowE
            com.local.bambi.player.PlayLog.log(
                ctx, "away start pkg=${pkg ?: "-"} fine=${ForegroundTracker.hasFineGrained()}"
            )
            return
        }
        val awayFor = nowE - awaySince

        // 接管屏幕（漩涡界面）罩着播放页：界面不在了，这一段立刻作废，不等宽限。
        // 没有接管屏幕时留 [AWAY_GRACE_MS]，挡掉误触 Home / 下拉通知栏那种一两秒的抖动。
        val grace = if (ImmersivePrefs.full(ImmersivePrefs.holdScreen)) 0L else AWAY_GRACE_MS
        if (awayFor < grace) return

        awaySince = 0L

        // 作废不该表现为"回来还在漩涡上、计时却归零"那种半截状态。
        //
        // clearDayProgress = false：已经听完的那几首不清掉 —— 走开一次就把整天
        // 白听太重了，当前这首重放、已听完的保留。
        runCatching {
            com.local.bambi.player.PlayLog.log(
                ctx, "away confirmed -> void (away=${awayFor}ms)"
            )
            com.local.bambi.player.PlayerEngine.stop(clearDayProgress = false, releaseHold = false)
        }
    }

    /**
     * 主界面退到后台时调（[com.local.bambi.ui.MainActivity.onStop]）。
     *
     * 支配档的判定只有一件事：**人还在不在 bambi 里**。
     * 按 Home / 多任务 / 切到别的 App / 打开被限制的 App（随后被拦截页盖住）都属于离开。
     * 「接管屏幕」只决定界面形态，不再是这条判定的前提（2026-12-13 用户口径：
     * 判断是一回事，后果是另一回事）。
     *
     * **晚 [LEAVE_SETTLE_MS] 再判**，而不是立刻判：
     * 1. 息屏也会走 onStop，而灭屏那一下 `PowerManager.isInteractive` 在不同 ROM 上
     *    落定得快慢不一 —— 早判会把"锁屏继续听"误判成离开（外部反馈的"息屏后自己停了"）。
     * 2. 3 秒的宽限对人没有实际影响：几秒钟内做不了别的操作，回来也立刻恢复。
     *
     * 除了时间，还有两道兜底：`ACTION_SCREEN_OFF` 时间戳（[justWentScreenOff]）和
     * 复核时的"屏幕亮着且已解锁"。三者取并集 —— 只要有一项不满足就不算离开。
     */
    fun onAppLeftForeground(ctx: Context) {
        if (ImmersivePrefs.mode != ImmersivePrefs.Mode.FULL) return
        // 用“队列还在”判有没有播放会话，不用“正在出声”：
        // 被别的 App 抢焦点时会先暂停（sessionActive 会变 false），
        // 但人确实已经离开了 bambi —— 不能因为音频不出声就放过这次离开。
        if (PlayerEngine.state.value.queue.isEmpty()) return
        // 但“这一天的音频已经播完/已经被停掉”不算：那时 session 已收尾，
        // 队列还挂在界面上只是显示用。只有“在播”或“刚被抢焦点”才判。
        if (!PlayerEngine.isPlayingNow() && !PlayerEngine.isPausedByFocus()) return
        val app = ctx.applicationContext
        scope.launch {
            delay(LEAVE_SETTLE_MS)
            if (PlayerEngine.state.value.queue.isEmpty()) return@launch
            if (!PlayerEngine.isPlayingNow() && !PlayerEngine.isPausedByFocus()) return@launch
            // 又回到 bambi（主界面/提醒页）→ 不算离开。
            // 拦截页不算：那说明玩家已经去了被限制的 App。
            if (ForegroundTracker.insideBambi) return@launch
            // 刚息屏（屏幕状态可能还没落定）→ 不算离开。息屏继续听是刻意保留的。
            if (justWentScreenOff()) return@launch
            // 息屏不算离开（能听着睡），这条是刻意保留的
            if (!ForegroundTracker.isScreenInteractiveUnlocked(app)) return@launch
            // 来电 / 通话中不算离开（系统强制，玩家没得选）；微信语音不算
            if (PhoneCall.inCall(app)) return@launch
            com.local.bambi.player.PlayLog.log(app, "onStop -> 离开 bambi：这一段作废")
            runCatching {
                com.local.bambi.player.PlayerEngine.stop(clearDayProgress = false, releaseHold = false)
            }
        }
    }
}
