package com.local.bambi.player

import com.local.bambi.R

import android.content.Context
import android.content.Intent
import android.content.res.AssetFileDescriptor
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.Build
import android.os.SystemClock
import androidx.core.content.ContextCompat
import com.local.bambi.data.Track
import com.local.bambi.data.UiPrefs
import com.local.bambi.net.AudioStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * 一次队列播完之后怎么办。
 *
 * 之前根本没有这个选项，行为是写死的"播完停止" ——
 * 用户不知道播完会发生什么，也没法让它循环。
 */
enum class LoopMode(private val labelRes: Int) {
    /** 播完最后一条就停 */
    OFF(com.local.bambi.R.string.pe_loop_off),
    /** 反复播当前这一条 */
    ONE(com.local.bambi.R.string.pe_loop_one),
    /** 播完最后一条回到第一条 */
    ALL(com.local.bambi.R.string.pe_loop_all);

    /** 标签要跟着界面语言走，所以取的时候才解析，不走构造函数缓存 */
    val label: String get() = com.local.bambi.i18n.L.s(labelRes)
}

data class PlayerState(
    val dayIndex: Int = 0,
    val queue: List<Track> = emptyList(),
    val index: Int = 0,
    val playing: Boolean = false,
    val prepared: Boolean = false,
    val positionMs: Int = 0,
    val durationMs: Int = 0,
    val speed: Float = 1f,
    val loopMode: LoopMode = LoopMode.OFF,
    val error: String? = null,
) {
    val current: Track? get() = queue.getOrNull(index)
    val progress: Float
        get() = if (durationMs > 0) (positionMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f
}

/**
 * 播放引擎：持有唯一的 MediaPlayer，UI 和 Service 都读它的 StateFlow。
 * 用系统 MediaPlayer + assets.openFd，不需要 Media3。
 */
object PlayerEngine {

    private var app: Context? = null
    private var progress: ProgressStore? = null

    private var mp: MediaPlayer? = null

    /**
     * 播放期间的 WakeLock。
     *
     * 没有它，熄屏进入 Doze 之后 CPU 会被挂起（有些 ROM 上音频会直接断掉），
     * 外部反馈的「iQOO 熄屏后过一会自己退出、音频停止」里，这是必须补的一环。
     */
    private var wakeLock: android.os.PowerManager.WakeLock? = null
    private var afd: AssetFileDescriptor? = null

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var ticker: Job? = null

    private val _state = MutableStateFlow(PlayerState())
    val state: StateFlow<PlayerState> = _state.asStateFlow()

    /** 一整天的曲目全部播完时回调（dayIndex）。由 BambiApp 挂上打卡逻辑。 */
    var onDayFinished: ((Int) -> Unit)? = null

    private var focusRequest: AudioFocusRequest? = null

    /** 上一次暂停是不是"被抢焦点"（来电、别的 App 放音）。 */
    private var pausedByFocus = false

    fun init(ctx: Context) {
        ListenLedger.init(ctx.applicationContext)
        if (app == null) {
            app = ctx.applicationContext
            progress = ProgressStore(ctx.applicationContext)
        }
    }

    // ---------------- 对外操作 ----------------

    fun playQueue(
        dayIndex: Int,
        tracks: List<Track>,
        startIndex: Int,
        planId: String,
        /**
         * true = 「开始今日训练」这类"接着听"的入口：从第一首**没听完的**开始。
         * false = 玩家明确点了某一首（包括第 1 首）：就放那一首。
         *
         * ⚠️ 以前用 `startIndex == 0` 当"自动续播"的信号，结果点列表里的第 1 首
         *    会被改写成"第一首没听完的"，表现为**第一个文件点不动**（被跳去第 2 首）。
         */
        resumeFromUnfinished: Boolean = false,
    ) {
        playT0 = SystemClock.elapsedRealtime()
        app?.let { PlayLog.log(it, "T0 playQueue enter") }
        val ctx = app ?: return
        if (tracks.isEmpty()) return

        fun begin() {
            // 播放进度必须按计划分开存 —— 两套课的 DAY 9 是两条不同的东西，
            // 共用键的话会互相读到对方的"已完成"。
            queuePlanId = planId
            // 单曲进度按"计划 + 轮次"分开存：第二轮不能读到第一轮的"已完成"，
            // 否则第二轮每天放完第一首就会被判"当天完成"。
            queueRound = runCatching {
                (app as? com.local.bambi.BambiApp)?.course(planId)?.round
            }.getOrNull() ?: 1
            // 同一个会话里重复点「开始今日训练」（或点小组件）不该把计时清零，
            // 否则接管屏幕上显示的已播时长会莫名其妙回到 0。
            val sameSession = _state.value.current != null &&
                _state.value.dayIndex == dayIndex && queuePlanId == planId
            if (!sameSession) {
                PlaySessionClock.reset()
                app?.let { PlayLog.log(it, "session start day=$dayIndex plan=$planId (clock reset)") }
            } else {
                app?.let { PlayLog.log(it, "session continue day=$dayIndex plan=$planId (clock kept)") }
            }

            // 「开始今日训练」传的 startIndex 是 0。这一天要是已经听过一部分，
            // 就从**第一首没听完的**接着放，不要把已完成的曲目再从头放一遍。
            //
            // 之前没这一步：中途停下再点开始 = 从第 1 首重放，
            // 已经听完的 4 首白听，玩家只能一口气把整天的 1.5 小时听完，
            // 于是才会有人问"是不是必须一次听完 / 一小时内听完"。
            val resumeAt = if (resumeFromUnfinished) {
                val firstUnfinished = tracks.indexOfFirst {
                    !(progress?.isCompleted(keyOf(dayIndex, it.order)) ?: false)
                }
                if (firstUnfinished >= 0) firstUnfinished else 0
            } else {
                startIndex.coerceIn(0, tracks.lastIndex)
            }

            _state.value = PlayerState(dayIndex = dayIndex, queue = tracks, index = resumeAt)
            startService()
            open(resumeAt)
        }

        // 打开「播放前先连郊狼」时：先把设备连上，连上了才真的开始播放。
        // 不报错、不弹提示 —— 连不上就是没进去，界面上能看到设备状态。
        if (com.local.bambi.immersive.Coyote.autoConnect) {
            if (com.local.bambi.immersive.Coyote.connected) {
                begin()
            } else {
                com.local.bambi.immersive.Coyote.connectForPlayback(ctx) { begin() }
            }
            return
        }
        begin()
    }

    /** 当前队列属于哪套课。所有播放进度的键都要带上它。 */
    private var queuePlanId: String = ""

    /** 当前队列属于哪套课程（编辑导入课程时用来判断“正在播放的是不是它”）。 */
    val playingPlanId: String get() = queuePlanId

    /** 当前队列属于第几轮。进度键也必须带上它（见 ProgressStore.keyOf）。 */
    private var queueRound: Int = 1

    // ---------------- 沉浸模式用的查询 ----------------

    /** 现在是否处于播放状态。沉浸模式的心跳要判这个才决定记不记账。 */
    fun isPlayingNow(): Boolean = _state.value.playing

    /** 当前这一条的进度键（含计划前缀）。没在放的时候返回 null。 */
    fun currentKeyOrNull(): String? {
        val s = _state.value
        val t = s.current ?: return null
        return keyOf(s.dayIndex, t.order)
    }

    private fun keyOf(dayIndex: Int, order: Int) =
        ProgressStore.keyOf(queuePlanId, queueRound, dayIndex, order)

    /**
     * 累计收听时长的存储键，由 App 层提供（形如 `"20day:2"` = 计划:轮次）。
     *
     * 引擎不认识"计划"和"轮次"这两个概念，所以不自己拼键，只管往拿到的键上累加。
     * 返回 null 表示这次不累计。
     */
    var listenKeyProvider: (() -> String?)? = null

    private var listenKey: String? = null
    /** 还没落盘的时长。心跳每 10 秒冲一次，暂停/切曲/停止时也冲。 */
    private var listenPending: Long = 0L
    /** 上一次结算时的单调时钟时刻；0 = 当前没有在计时。 */
    private var listenSettledAt: Long = 0L
    /** 上一次结算时的播放位置（毫秒），用来确认这段是真的在往前走。 */
    private var listenSettledPos: Int = 0
    /** 已播放（isPlaying=true）但还没被播放位置前进「证明」的墙钟时长；缓冲/卡住的会在这里攒着，不算。 */
    private var listenUncreditedWall: Long = 0L

    /** 攒下的墙钟比播放位置前进量多出这么多，就认定中间有一段是缓冲/卡住，只算前进的部分。 */
    private val listenStallToleranceMs = 300L

    /**
     * 结算从 [listenSettledAt] 到现在的**真实播放**时长，累加进 [listenPending]。
     *
     * 旧逻辑只看墙钟：ticker 每 500ms 加一次，既没看 MediaPlayer 是否真的在播，
     * 也会漏掉刚开播的 500ms 和暂停/切曲前的尾段。现在：
     *   * 只认 `MediaPlayer.isPlaying == true`——暂停、被别的 App 抢焦点都不算；
     *   * 用 `currentPosition` 做旁证：先把手上的墙钟攒着（listenUncreditedWall），
     *     只有位置真的前进了，才把「位置前进量对应的墙钟」记进来；
     *     位置没动（缓冲 / 卡住）就一直不记，等恢复后多出来的那段墙钟会被丢掉；
     *   * 位置回报的粒度偶尔慢半拍（攒了 1s 才前进 1s）也不漏：攒够的一次性记。
     *
     * [playingHint] 只在自然播完的回调里传 true：那一刻 MediaPlayer 已经不算 playing 了，
     * 但最后不到 500ms 确实放完了，需要补记。
     */
    private fun settleListening(playingHint: Boolean? = null) {
        val now = SystemClock.elapsedRealtime()
        val prevAt = listenSettledAt
        listenSettledAt = now
        val p = mp ?: return
        val pos = runCatching { p.currentPosition }.getOrDefault(listenSettledPos)
        if (prevAt == 0L) {
            listenSettledPos = pos
            listenUncreditedWall = 0L
            return
        }
        val playing = playingHint ?: runCatching { p.isPlaying }.getOrDefault(false)
        if (!playing) {
            listenSettledPos = pos
            listenUncreditedWall = 0L
            return
        }
        val gap = (now - prevAt).coerceAtLeast(0L)
        if (gap > 0L) listenUncreditedWall += gap
        val advanced = (pos - listenSettledPos).coerceAtLeast(0).toLong()
        if (advanced > 0L) {
            val speed = _state.value.speed.coerceAtLeast(0.25f)
            // 位置前进量折算成墙钟（倍速按实际耗时算）
            val contentWall = (advanced / speed).toLong()
            val credited = if (listenUncreditedWall > contentWall + listenStallToleranceMs) {
                // 攒下的墙钟明显多于前进量 → 中间有缓冲/卡住，只算前进的部分
                contentWall
            } else {
                listenUncreditedWall
            }
            if (credited > 0L) listenPending += credited
            listenUncreditedWall = 0L
            listenSettledPos = pos
        }
    }

    private fun flushListen() {
        settleListening()
        val pending = listenPending
        if (pending <= 0L) return
        listenPending = 0L
        // 单轮统计（通关页的「累计」）保留不变
        val key = listenKey ?: listenKeyProvider?.invoke()?.also { listenKey = it }
        if (key != null) progress?.addListenMs(key, pending)
        // 全局累计：项圈解除门槛用这个数；课程进度重置不会动它
        ListenLedger.add(pending)
    }

    fun toggle() {
        if (locked()) return
        val s = _state.value
        if (!s.prepared) return
        val p = mp ?: return
        if (p.isPlaying) pauseInternal("toggle") else resume()
    }

    /** 约束/支配：播放控制归它，暂停、切歌、拖进度、改倍速、定时、循环全部关掉。 */
    private fun locked(): Boolean =
        com.local.bambi.immersive.ImmersivePrefs.playbackLocked

    /** 玩家按暂停。约束/支配时这个入口是关着的（UI 也不给按钮）。 */

    /** 系统发起的暂停（来电/蓝牙/车机/锁屏）：不受档位限制，必须真的停下。 */
    fun pauseForSystem() { pauseInternal("system") }

    /** 当前这次暂停是不是“被别的 App 抢了音频焦点”。离开判定要用。 */
    fun isPausedByFocus(): Boolean = pausedByFocus

    /**
     * 约束档：拦截页盖住被限制的 App 之后，把被抢走的音频焦点要回来。
     *
     * 只处理“刚被抢焦点”（[pausedByFocus]）这一种暂停 —— 约束档里没有玩家主动暂停。
     * 支配档不调用：那一档的离开判定会把这一段作废，续播没有意义。
     */
    fun resumeAfterBlock() {
        if (com.local.bambi.immersive.ImmersivePrefs.mode !=
            com.local.bambi.immersive.ImmersivePrefs.Mode.IMMERSIVE
        ) return
        val s = _state.value
        if (s.queue.isEmpty() || !s.prepared || s.playing) return
        if (!pausedByFocus) return
        resume()
        // 只有真的重新出声了才清标记；拿不回焦点就留着，等下次 GAIN 自动续播
        if (_state.value.playing) pausedByFocus = false
    }

    fun pause() {
        if (locked()) return
        pauseInternal("ui")
    }

    /**
     * 真正暂停。电话、音频焦点、定时停止走这里 ——
     * 这些不是"玩家想暂停"，所以不受沉浸模式的锁限制。
     *
     * @param reason 触发来源，落到 playback-log.txt。
     *   "息屏后自己暂停了"这类反馈只能靠这个查：是系统发了 PAUSE/STOP（system）、
     *   被别的 App 抢了焦点（focus-loss）、还是我们自己的定时器（sleep-timer）。
     */
    private fun pauseInternal(reason: String) {
        val p = mp ?: return
        // 先在 pause 之前把上次 tick 之后的这一小段结算掉，再暂停（否则 p.isPlaying 已经 false）
        settleListening()
        if (p.isPlaying) p.pause()
        savePosition()
        flushListen()
        listenSettledAt = 0L
        listenUncreditedWall = 0L
        _state.value = _state.value.copy(playing = false)
        stopTicker()
        app?.let { PlayLog.log(it, "pause ($reason) idx=${_state.value.index} playing->false") }
        com.local.bambi.immersive.ImmersiveSession.onPlaybackStopped()
    }

    fun resume() {
        val p = mp ?: return
        if (!_state.value.prepared) return
        // 已经在播还收到 play（媒体会话/车机重复发）：不要重新锚定计时，避免丢掉中间没结算的一小段
        if (_state.value.playing && runCatching { p.isPlaying }.getOrDefault(false)) return
        if (!requestFocus()) return
        p.start()
        // 计时从真正 start 的这一刻开始（旧逻辑会丢掉开播后的第一个 500ms）
        listenSettledAt = SystemClock.elapsedRealtime()
        listenSettledPos = runCatching { p.currentPosition }.getOrDefault(0)
        listenUncreditedWall = 0L
        _state.value = _state.value.copy(playing = true, error = null)
        startTicker()
        com.local.bambi.immersive.ImmersiveSession.onPlaybackStarted()
    }

    fun next() {
        if (locked()) return
        step(+1)
    }

    /** 直接跳到队列里的第 index 条。自由模式点曲目列表用，从这条的开头放。 */
    fun jumpTo(index: Int) {
        if (locked()) return
        val s = _state.value
        if (index in s.queue.indices && index != s.index) open(index, resumeSaved = false)
    }

    fun prev() {
        if (locked()) return
        val s = _state.value
        // 播放超过 5 秒先回到本曲开头，符合常见播放器习惯
        if (s.positionMs > 5000) {
            seekTo(0)
        } else {
            step(-1)
        }
    }

    fun seekTo(ms: Int) {
        if (locked()) return
        val p = mp ?: return
        if (!_state.value.prepared) return
        val d = p.duration.coerceAtLeast(1)
        val t = ms.coerceIn(0, d)
        // 先按旧位置结算，再把锚点移到跳转目标：跳过去的这一段不算收听
        settleListening()
        p.seekTo(t)
        listenSettledAt = SystemClock.elapsedRealtime()
        listenSettledPos = t
        listenUncreditedWall = 0L
        _state.value = _state.value.copy(positionMs = t)
    }

    fun setSpeed(speed: Float) {
        val p = mp ?: return
        // 约束/支配：倍速归 1.0×。
        // 拦在这里而不是只在 UI 藏控件：那条音频 96 分钟，
        // 2 倍速 48 分钟"听"完照样打卡，所谓"每天 95 分钟"就没有约束力了。
        val s = if (locked()) {
            1f
        } else {
            speed.coerceIn(0.5f, 2.0f)
        }
        // 先用旧倍速结算，再改速度并重新锚定（防止跨倍速的这段时间被算错）
        settleListening()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            runCatching {
                p.playbackParams = p.playbackParams.setSpeed(s)
            }
        }
        _state.value = _state.value.copy(speed = s)
        listenSettledAt = SystemClock.elapsedRealtime()
        listenSettledPos = runCatching { p.currentPosition }.getOrDefault(listenSettledPos)
        listenUncreditedWall = 0L
    }

    /** 播完之后：停止 / 单曲循环 / 列表循环 */
    fun setLoopMode(m: LoopMode) {
        if (locked()) return
        _state.value = _state.value.copy(loopMode = m)
    }

    /** 定时停止：minutes 分钟后暂停；0 = 取消 */
    fun setSleepTimer(minutes: Int) {
        if (locked()) return
        sleepAt = if (minutes <= 0) 0L else SystemClock.elapsedRealtime() + minutes * 60_000L
    }

    /**
     * 切进约束档或支配档时，把"只有沉浸档才允许改"的三项收回默认。
     *
     * 为什么必须做：切档后播放页会整块隐藏倍速、定时、循环三个控件，玩家没法改回来。
     * 不收回的后果：
     *   * 沉浸设了 1.5× → 约束带着 1.5× 播一整天（倍速在本档明确禁止，还能把时长压短）；
     *   * 沉浸设了 30 分钟定时 → 约束档到点自动暂停，等于用旧定时器实现了"暂停"；
     *   * 沉浸设了单曲循环 → 约束档一首反复播，永远走不完当天。
     */
    fun enforceLockedDefaults() {
        // 先用旧倍速/旧位置结算，再立刻改成 1×
        settleListening()
        // 正在放的那一首要立刻归位，不能等下一条
        mp?.let { p -> runCatching { p.playbackParams = p.playbackParams.setSpeed(1f) } }
        sleepAt = 0L
        _state.value = _state.value.copy(speed = 1f, loopMode = LoopMode.OFF)
        if (mp != null) {
            listenSettledAt = SystemClock.elapsedRealtime()
            listenSettledPos = runCatching { mp?.currentPosition }.getOrNull() ?: listenSettledPos
            listenUncreditedWall = 0L
        }
    }

    fun sleepRemainingMs(): Long =
        if (sleepAt == 0L) 0L else (sleepAt - SystemClock.elapsedRealtime()).coerceAtLeast(0L)

    fun stop(clearDayProgress: Boolean = true, releaseHold: Boolean = true) {
        // 停止 = 不留播放位置，下次不从"听到一半"的地方接上。
        // 之前这里第一行是 savePosition()，把"停止"当成"暂停"处理了，
        // 结果听完十几秒按停止，下次进来又从十几秒接上。
        // 暂停才保存进度（见 pause()）。
        //
        // 但"位置清掉"还不够 —— 还要看档位：
        //   沉浸 / 约束：保留"哪几首已经听完"，下次「开始今日训练」从第一首没听完的接着听。
        //   支配：**整天的单曲进度一起作废**，下次从第 1 首重来。
        //
        // 为什么支配要不一样：那一档**不给点天数选曲**（见 PlanScreen 的 browseDays），
        // 唯一入口就是「开始今日训练」；如果它还续播，玩家就永远没办法把某一天从头重听一遍。
        // 而且支配档本来就规定"离开就作废、一次听完"，停止视为放弃这一段是自洽的。
        val cur = _state.value
        // 只有支配档才"整天作废"。约束档按停止/返回只作废当前这一首（2026-12-13 用户定）。
        val takeover = com.local.bambi.immersive.ImmersivePrefs.mode ==
            com.local.bambi.immersive.ImmersivePrefs.Mode.FULL
        if (clearDayProgress && takeover && cur.queue.isNotEmpty()) {
            cur.queue.forEach { t ->
                val k = keyOf(cur.dayIndex, t.order)
                progress?.unmarkCompleted(k)
                progress?.clearPosition(k)
            }
        } else {
            cur.current?.let {
                progress?.clearPosition(keyOf(cur.dayIndex, it.order))
            }
        }
        // 停止前把没落盘的收听时长冲掉——这段是真实听过的，要算
        flushListen()

        // 必须走 stopTicker()：它同时 releaseWake()。
        // 之前这里直接 cancel 掉 ticker，WakeLock 就永远不释放了（熄屏播放后会一直占着 CPU）。
        stopTicker()
        runCatching { mp?.stop() }
        runCatching { mp?.release() }
        mp = null
        listenSettledAt = 0L
        listenUncreditedWall = 0L
        runCatching { afd?.close() }
        afd = null
        sleepAt = 0L
        // 会话结束就交还音频焦点。以前从来不放：`dumpsys audio` 里焦点栈顶上
        // 一直挂着 com.local.bambi（gain: GAIN / loss: none），别的 App 以为还有人在放音。
        // 只在这里放，"暂停"不放 —— 暂停后要靠 GAIN 回调自动续播（来电/蓝牙那个逻辑）。
        abandonFocus()
        // 会话结束：接管屏幕的计时归零，下一次播放从 0 重新数
        PlaySessionClock.reset()
        app?.let { PlayLog.log(it, "stop (clock reset)") }
        _state.value = PlayerState()
        // 玩家自己按了停止：这是"结束本次"的唯一出口，期外才把限制还回去。
        // 暂停（来电 / 切后台 / 定时）不传这个参数，限制照旧挂着。
        com.local.bambi.immersive.ImmersiveSession.onPlaybackStopped(releaseHold = releaseHold)
        // 播放停止 → 郊狼归零并断开
        runCatching { com.local.bambi.immersive.Coyote.stopPlayback() }
        app?.let { it.stopService(Intent(it, PlaybackService::class.java)) }
    }

    // ---------------- 内部 ----------------

    private var sleepAt = 0L

    /** 计时打点：从点下开始到首帧，全部落到 playback-log.txt */
    private var playT0 = 0L

    /** 最新播放位置（毫秒）。**不进状态流** —— 每 500ms 发一次状态会让整页重组。 */
    private var lastPos = 0
    private var lastPosPush = 0L


    private fun step(delta: Int) {
        val s = _state.value
        val ni = s.index + delta
        if (ni < 0 || ni >= s.queue.size) {
            if (ni >= s.queue.size) {
                // 队列播完（在最后一首按了下一首）：以前只改 state/停 ticker，mp 还在出声。
                // 走 pauseInternal：真正暂停 + 结算 + 停 ticker，状态与声音才不会脱节。
                pauseInternal("queue-end")
            }
            return
        }
        // 自动进下一条：从这条的开头放，不恢复它上次听到哪儿。
        // 否则你按顺序听，中间有一条以前听过一半，会突然从中间开始。
        open(ni, resumeSaved = false)
    }

    private fun open(index: Int, resumeSaved: Boolean = true) {
        val ctx = app ?: return
        val s = _state.value
        val track = s.queue.getOrNull(index) ?: return

        // 先把**旧那条**的进度落盘。必须在下面对 _state 动手之前做 ——
        // savePosition() 读的是 _state.current，一旦 index 先改了，
        // 就会把旧进度写到新曲目的键上，两条曲目串在一起。
        savePosition()
        flushListen()
        releasePlayer()

        // 立刻把 index 切过去。prepareAsync 是异步的，
        // 不这么做的话点完列表要等一会儿界面才高亮，手感很迟钝。
        _state.value = s.copy(
            index = index, prepared = false, playing = false,
            positionMs = 0, durationMs = 0, error = null,
        )

        app?.let { PlayLog.log(it, "T1 open() state-ready +" + (SystemClock.elapsedRealtime() - playT0) + "ms") }
        app?.let { PlayLog.log(it, "open idx=$index order=${track.order} name=${track.display} resumeSaved=$resumeSaved") }
        val player = MediaPlayer()
        mp = player
        runCatching {
            player.setWakeMode(app ?: ctx, android.os.PowerManager.PARTIAL_WAKE_LOCK)
        }
        player.setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
        )

        try {
            // 优先读已下载到 filesDir 的音频（瘦包走这条），
            // 没有才回退到内置 assets（完整包走这条）。
            val local = AudioStore.fileOf(track.blob)
            if (local.isFile && local.length() > 0) {
                player.setDataSource(local.absolutePath)
            } else {
                val fd = ctx.assets.openFd(track.assetPath)
                afd = fd
                player.setDataSource(fd.fileDescriptor, fd.startOffset, fd.length)
            app?.let { PlayLog.log(it, "T2 setDataSource done +" + (SystemClock.elapsedRealtime() - playT0) + "ms") }
            }
        } catch (e: Exception) {
            _state.value = s.copy(
                index = index, playing = false, prepared = false,
                error = if (AudioStore.hasBundled) {
                    com.local.bambi.i18n.L.s(R.string.pe_cant_open, track.blob, e.javaClass.simpleName)
                } else {
                    com.local.bambi.i18n.L.s(R.string.pe_not_downloaded)
                }
            )
            return
        }

        player.setOnPreparedListener { p ->
            app?.let { PlayLog.log(it, "T3 onPrepared +" + (SystemClock.elapsedRealtime() - playT0) + "ms dur=" + p.duration) }
            afd?.let { runCatching { it.close() } }
            afd = null

            runCatching { p.playbackParams = p.playbackParams.setSpeed(s.speed) }

            val key = keyOf(s.dayIndex, track.order)
            // 只有"接着上次听"的场景才读历史进度。
            // 手动点列表切歌不走这条路 —— 点哪条就该从哪条的开头放。
            val saved = if (resumeSaved) (progress?.positionOf(key) ?: 0) else 0
            val dur = p.duration

            // 关键：跳没跳只算一次，然后 positionMs 直接用这个结果。
            // 原来这里 seek 的条件是三个（含 dur-5000 和已完成），
            // 而 positionMs 的条件只有一个（saved > 3000），
            // 于是会出现"界面显示 1:00、音频实际从 0 播"的错位。
            val doSeek = saved > 3000 && saved < dur - 5000 &&
                !(progress?.isCompleted(key) ?: false)
            if (doSeek) p.seekTo(saved)

            _state.value = _state.value.copy(
                index = index, prepared = true, durationMs = dur,
                positionMs = if (doSeek) saved else 0,
            )

            progress?.bumpPlayCount(key)
            resume()
        }

        player.setOnCompletionListener {
            // 旧播放器的迟到回调：如果已经换了播放器，这次回调必须丢掉，
            // 否则会按旧的 index 再 open 一次，表现为跳歌 / 同一首重放。
            if (mp !== player) return@setOnCompletionListener
            // 自然播完：isPlaying 此刻已是 false，但尾段确实放完了，强制结算这一段
            settleListening(playingHint = true)
            flushListen()
            val st = _state.value
            val key = keyOf(st.dayIndex, track.order)
            // 只有“这一天从没全听完 → 刚全听完”的那一次才触发打卡/通关收尾。
            // 睡眠模式/整队循环第二圈开始所有曲目都已 complete，不能每首结束都重复收尾。
            val wasAllDone = st.queue.isNotEmpty() && st.queue.all {
                progress?.isCompleted(keyOf(st.dayIndex, it.order)) == true
            }
            progress?.markCompleted(key)

            // 这一天所有曲目都播完了吗？是就回调打卡
            val allDone = st.queue.isNotEmpty() && st.queue.all {
                progress?.isCompleted(keyOf(st.dayIndex, it.order)) == true
            }
            if (allDone && !wasAllDone) onDayFinished?.invoke(st.dayIndex)

            // 播完之后的行为由 loopMode 决定，不再写死。
            // 注意 open() 里用的是 s.copy(...)，所以 loopMode 会被保留。
            app?.let {
                PlayLog.log(it, "completion idx=$index order=${track.order} loop=${st.loopMode} sleep=${UiPrefs.sleepLoop} -> ADVANCE")
            }
            if (UiPrefs.sleepLoop && st.queue.isNotEmpty()) {
                // 睡眠模式只做“当天整组曲目循环”：plan loop，不是单曲循环；不碰档位。
                open((index + 1) % st.queue.size)
            } else when (st.loopMode) {
                LoopMode.ONE -> open(index)
                LoopMode.ALL -> if (st.queue.isNotEmpty()) {
                    open((index + 1) % st.queue.size)
                } else {
                    _state.value = st.copy(playing = false)
                    stopTicker()
                }
                LoopMode.OFF -> {
                    val nextIndex = index + 1
                    if (nextIndex < st.queue.size) {
                        open(nextIndex)
                    } else {
                        _state.value = _state.value.copy(
                            playing = false,
                            positionMs = _state.value.durationMs,
                        )
                        stopTicker()
                    }
                }
            }
        }

        player.setOnErrorListener { _, what, extra ->
            flushListen()
            stopTicker()
            _state.value = _state.value.copy(
                playing = false, prepared = false,
                error = com.local.bambi.i18n.L.s(R.string.pe_play_error, what, extra, track.blob)
            )
            true
        }

        player.prepareAsync()
        startService()
    }

    private fun savePosition() {
        val s = _state.value
        val t = s.current ?: return
        if (s.prepared && lastPos > 0) {
            progress?.savePosition(keyOf(s.dayIndex, t.order), lastPos)
        }
    }

    private fun releasePlayer() {
        stopTicker()        // 走统一入口，顺带释放 WakeLock
        flushListen()
        runCatching { mp?.reset() }
        runCatching { mp?.release() }
        mp = null
        listenSettledAt = 0L
        listenUncreditedWall = 0L
        runCatching { afd?.close() }
        afd = null
    }

    /**
     * 播放期间持有 PARTIAL_WAKE_LOCK：熄屏 / Doze 时 CPU 不被挂起，音频才不会断。
     * 只在"真的在播"的时候持有（startTicker/stopTicker 成对调用）。
     */
    private fun acquireWake() {
        val a = app ?: return
        runCatching {
            if (wakeLock == null) {
                val pm = a.getSystemService(Context.POWER_SERVICE) as android.os.PowerManager
                wakeLock = pm.newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "bambi:playback")
                    .apply { setReferenceCounted(false) }
            }
            val w = wakeLock ?: return
            if (!w.isHeld) {
                // 上限 12 小时，防止异常路径下忘记释放一直耗电
                w.acquire(12 * 60 * 60 * 1000L)
                PlayLog.log(a, "wake lock on")
            }
        }
    }

    private fun releaseWake() {
        runCatching {
            val w = wakeLock ?: return
            if (w.isHeld) {
                w.release()
                app?.let { PlayLog.log(it, "wake lock off") }
            }
        }
    }

    private fun startTicker() {
        ticker?.cancel()
        acquireWake()
        // 每次开始播放时重新取一次键：轮次变了键也会变
        listenKey = listenKeyProvider?.invoke()
        ticker = scope.launch {
            var lastSave = 0L
            while (true) {
                delay(500)
                val p = mp ?: break
                if (!_state.value.prepared) continue

                // 结算这一段真正在播放的时间（只认 isPlaying + 播放位置在前进）
                settleListening()

                val nowE = SystemClock.elapsedRealtime()
                val pos = runCatching { p.currentPosition }.getOrDefault(0)
                lastPos = pos
                // 只在每 5 秒推一次状态：界面靠这个值重组，没必要 500ms 刷
                if (nowE - lastPosPush > 5_000L) {
                    lastPosPush = nowE
                    _state.value = _state.value.copy(positionMs = pos)
                    }

                // 每 10 秒落一次盘。否则进程被杀时，进度还停在很久以前
                // （savePosition 平时只在暂停/切曲时调），回来会白听一截。
                if (nowE - lastSave > 10_000) {
                    lastSave = nowE
                    savePosition()
                    flushListen()
                }

                if (sleepAt != 0L && SystemClock.elapsedRealtime() >= sleepAt) {
                    sleepAt = 0L
                    pauseInternal("sleep-timer")
                    break
                }
            }
        }
    }

    private fun stopTicker() {
        ticker?.cancel(); ticker = null
        releaseWake()
    }

    private fun startService() {
        val ctx = app ?: return
        ContextCompat.startForegroundService(ctx, Intent(ctx, PlaybackService::class.java))
    }

    // ---------------- 音频焦点 ----------------

    /** 交还音频焦点。只在"会话真的结束"（stop）时调，暂停不调 —— 见 stop() 里的说明。 */
    private fun abandonFocus() {
        val ctx = app ?: return
        val am = ctx.getSystemService(AudioManager::class.java) ?: return
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                focusRequest?.let { am.abandonAudioFocusRequest(it) }
            } else {
                @Suppress("DEPRECATION")
                am.abandonAudioFocus(null)
            }
        }
        // 焦点已经还了，上一次"被抢焦点"的标记就没意义了；
        // 留着它会让下一次拿到 GAIN 时误以为该自动续播。
        pausedByFocus = false
    }

    private fun requestFocus(): Boolean {
        val ctx = app ?: return false
        val am = ctx.getSystemService(AudioManager::class.java) ?: return true
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val req = focusRequest ?: AudioFocusRequest
                .Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .setWillPauseWhenDucked(true)
                .setOnAudioFocusChangeListener { change ->
                    when (change) {
                        // 来电/别的 App 抢焦点：这里必须让路（电话永远放行）。
                        // 记住是"被抢走"，回来好自动续上 ——
                        // 沉浸及以上用户没有播放键，不自续的话这轮就死在这儿了。
                        AudioManager.AUDIOFOCUS_LOSS,
                        AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                            pausedByFocus = true
                            pauseInternal("focus-loss")
                        }
                        AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                            mp?.setVolume(0.3f, 0.3f)
                        }
                        AudioManager.AUDIOFOCUS_GAIN -> {
                            mp?.setVolume(1f, 1f)
                            if (pausedByFocus) {
                                pausedByFocus = false
                                if (locked()) resume()
                            }
                        }
                    }
                }
                .build()
                .also { focusRequest = it }
            am.requestAudioFocus(req) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        } else {
            @Suppress("DEPRECATION")
            am.requestAudioFocus(null, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN) ==
                AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        }
    }
}
