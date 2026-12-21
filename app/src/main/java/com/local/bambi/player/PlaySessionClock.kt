package com.local.bambi.player

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.setValue

/**
 * 一次播放会话的累计时长。
 *
 * 为什么不在 Composable 里用 `remember`：
 * 接管屏幕是全屏页面，息屏再亮、旋转、切后台回来都可能让 Activity 重建，
 * `remember` 会跟着丢，计时就归零了。之前实测「播了 87 秒，界面显示 00:01」就是这个原因。
 *
 * 放在进程级单例里，重建后还能接着数；
 * 会话边界由 [PlayerEngine.playQueue] / [PlayerEngine.stop] 负责重置。
 */
object PlaySessionClock {

    /** 本次会话已播放的毫秒数。用 Compose 的 State，界面读它就会自动重组。 */
    var elapsedMs by mutableLongStateOf(0L)
        private set

    fun add(deltaMs: Long) {
        if (deltaMs > 0) elapsedMs += deltaMs
    }

    fun reset() {
        elapsedMs = 0L
    }
}
