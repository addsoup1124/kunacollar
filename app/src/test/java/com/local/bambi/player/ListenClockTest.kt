package com.local.bambi.player

import org.junit.Assert.assertEquals
import org.junit.Test

/** 累计收听时长纯计时器（JVM）：播放确认、倍速折算、缓冲剔除、锚点/落盘。 */
class ListenClockTest {

    @Test
    fun firstSettleOnlyAnchors_thenAdvancingPositionCreditsWallTime() {
        val c = ListenClock()
        c.settle(now = 1_000L, positionMs = 500, playing = true, speed = 1f)
        assertEquals(0L, c.pending)
        assertEquals(500, c.lastPosition)

        c.settle(now = 1_500L, positionMs = 1_000, playing = true, speed = 1f)
        assertEquals(500L, c.pending)
        assertEquals(1_000, c.lastPosition)
    }

    @Test
    fun notPlayingNeverCreditsAndResetsUncreditedWall() {
        val c = ListenClock()
        c.anchor(now = 1_000L, positionMs = 0)
        // 未在播放：即便位置变了也不记，并重置攒下的墙钟
        c.settle(now = 1_500L, positionMs = 100, playing = false, speed = 1f)
        assertEquals(0L, c.pending)
        c.settle(now = 2_000L, positionMs = 200, playing = true, speed = 1f)
        assertEquals(100L, c.pending)
    }

    @Test
    fun pausedPeriodBetweenSettlesIsNotCounted() {
        val c = ListenClock()
        c.anchor(now = 1_000L, positionMs = 0)
        c.settle(now = 1_500L, positionMs = 500, playing = true, speed = 1f)
        c.settle(now = 3_000L, positionMs = 500, playing = false, speed = 1f) // 1.5s 暂停
        c.settle(now = 4_000L, positionMs = 1_000, playing = true, speed = 1f)
        // 第一段 500 + 第二段 500 = 1000，暂停的 1.5s 不算
        assertEquals(1_000L, c.pending)
    }

    @Test
    fun stallOnlyCreditsPositionAdvance_droppingBufferedWallTime() {
        val c = ListenClock()
        c.anchor(now = 1_000L, positionMs = 0)
        c.settle(now = 2_000L, positionMs = 0, playing = true, speed = 1f) // 1s 位置没动
        c.settle(now = 2_500L, positionMs = 200, playing = true, speed = 1f) // 只前进了 200ms
        // 攒了 1.5s 墙钟，明显多于 200ms 前进量 + 300ms 容差 → 只记 200ms
        assertEquals(200L, c.pending)
        assertEquals(200, c.lastPosition)
    }

    @Test
    fun latePositionReportCreditsWholeAccumulatedWallTime() {
        val c = ListenClock()
        c.anchor(now = 1_000L, positionMs = 0)
        c.settle(now = 1_500L, positionMs = 0, playing = true, speed = 1f)   // 先攒 500ms
        c.settle(now = 2_000L, positionMs = 1_000, playing = true, speed = 1f) // 位置一次前进 1s
        // 攒的 1000ms 未超过 1000+300 → 全记
        assertEquals(1_000L, c.pending)
    }

    @Test
    fun speedIsConvertedToWallClockTime() {
        val c = ListenClock()
        c.anchor(now = 1_000L, positionMs = 0)
        // 2 倍速：1 秒墙钟，播放位置前进 2 秒 → 记 1 秒
        c.settle(now = 2_000L, positionMs = 2_000, playing = true, speed = 2f)
        assertEquals(1_000L, c.pending)

        val slow = ListenClock()
        slow.anchor(now = 1_000L, positionMs = 0)
        // 2 倍速但位置只前进 1 秒（有缓冲）→ 只认 0.5 秒
        slow.settle(now = 2_000L, positionMs = 1_000, playing = true, speed = 2f)
        assertEquals(500L, slow.pending)
    }

    @Test
    fun nullPositionOnlyAdvancesClock_leavingPositionAndPendingUnchanged() {
        val c = ListenClock()
        c.anchor(now = 1_000L, positionMs = 500)
        c.settle(now = 2_000L, positionMs = null, playing = true, speed = 1f)
        assertEquals(0L, c.pending)
        assertEquals(500, c.lastPosition)
        // 下一次有播放器时，gap 从上一次 null-settle 的 2000 起算
        c.settle(now = 2_500L, positionMs = 1_000, playing = true, speed = 1f)
        assertEquals(500L, c.pending)
    }

    @Test
    fun anchorAndClearAnchorRebehaveAsPlayerPauseResume() {
        val c = ListenClock()
        c.anchor(now = 1_000L, positionMs = 0)
        c.settle(now = 1_500L, positionMs = 500, playing = true, speed = 1f)
        assertEquals(500L, c.pending)

        // 暂停：清锚点，下次 settle 视为新一段（不补记暂停期间）
        c.clearAnchor()
        c.settle(now = 5_000L, positionMs = 800, playing = true, speed = 1f)
        assertEquals(500L, c.pending)
        assertEquals(800, c.lastPosition)

        // 重新锚定到跳转后的位置：从新位置起算
        c.anchor(now = 6_000L, positionMs = 5_000)
        c.settle(now = 6_400L, positionMs = 5_400, playing = true, speed = 1f)
        assertEquals(900L, c.pending)
    }

    @Test
    fun drainReturnsPendingAndClearsIt() {
        val c = ListenClock()
        c.anchor(now = 1_000L, positionMs = 0)
        c.settle(now = 2_000L, positionMs = 1_000, playing = true, speed = 1f)
        assertEquals(1_000L, c.drain())
        assertEquals(0L, c.pending)
        assertEquals(0L, c.drain())
    }
}
