package com.local.bambi.player

/**
 * 累计收听时长的纯计时器（从 PlayerEngine 的 settleListening / listenPending 等抽出，JVM 可测）。
 *
 * 规则与旧代码一致：
 *  - 只认「正在播放」（MediaPlayer.isPlaying）的墙钟时长；暂停/抢焦点不算；
 *  - 用播放位置前进做旁证：先把墙钟攒进 uncreditedWall，位置真的前进了才按
 *    「位置前进量 / 倍速」折算墙钟记入 pending；
 *  - 位置没动（缓冲/卡住）时墙钟一直攒着不记；恢复后攒得明显多于前进量（超出
 *    [stallToleranceMs]）就只认前进的那部分，差值（缓冲时长）丢弃；
 *  - positionMs 传 null 表示当前没有播放器：只推进 settledAt，其余状态不变（与旧 mp ?: return 一致）。
 */
internal class ListenClock(private val stallToleranceMs: Long = 300L) {

    /** 还没落盘的时长。心跳每 10 秒冲一次，暂停/切曲/停止时也冲。 */
    var pending: Long = 0L
        private set

    /** 上一次结算时的单调时钟时刻；0 = 当前没有在计时。 */
    private var settledAt: Long = 0L

    /** 上一次结算时的播放位置（毫秒），用来确认这段是真的在往前走。 */
    private var settledPos: Int = 0

    /** 已播放但还没被播放位置前进「证明」的墙钟时长；缓冲/卡住的会在这里攒着，不算。 */
    private var uncreditedWall: Long = 0L

    /** 上一次确认的播放位置（毫秒）；播放器读位置失败时用作回退。 */
    val lastPosition: Int get() = settledPos

    /**
     * 结算从上次 [settle] 到 now 的真实播放时长，累加进 [pending]。
     * [positionMs] 为 null 表示没有播放器；否则以它和 [lastPosition] 的差确认是否真的在前进。
     * [playing] 为 true 表示在播（自然播完回调可强制传 true）；[speed] 取至少 0.25×。
     */
    fun settle(now: Long, positionMs: Int?, playing: Boolean, speed: Float) {
        val prevAt = settledAt
        settledAt = now
        val pos = positionMs ?: return
        if (prevAt == 0L) {
            settledPos = pos
            uncreditedWall = 0L
            return
        }
        if (!playing) {
            settledPos = pos
            uncreditedWall = 0L
            return
        }
        val gap = (now - prevAt).coerceAtLeast(0L)
        if (gap > 0L) uncreditedWall += gap
        val advanced = (pos - settledPos).coerceAtLeast(0).toLong()
        if (advanced > 0L) {
            val sp = speed.coerceAtLeast(0.25f)
            val contentWall = (advanced / sp).toLong()
            val credited = if (uncreditedWall > contentWall + stallToleranceMs) {
                // 攒下的墙钟明显多于前进量 → 中间有缓冲/卡住，只算前进的部分
                contentWall
            } else {
                uncreditedWall
            }
            if (credited > 0L) pending += credited
            uncreditedWall = 0L
            settledPos = pos
        }
    }

    /** 播放/跳转/改倍速后重新锚定：从 now、位置 [positionMs] 起算。 */
    fun anchor(now: Long, positionMs: Int) {
        settledAt = now
        settledPos = positionMs
        uncreditedWall = 0L
    }

    /** 暂停/停止/释放播放器后取消锚点（未落盘的 pending 保留给调用方 flush）。 */
    fun clearAnchor() {
        settledAt = 0L
        uncreditedWall = 0L
    }

    /** 取出并清空待落盘时长。 */
    fun drain(): Long {
        val v = pending
        pending = 0L
        return v
    }
}
