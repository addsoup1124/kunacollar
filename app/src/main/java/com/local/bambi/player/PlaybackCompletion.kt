package com.local.bambi.player

/**
 * 单曲自然播完后的下一首索引。返回 null = 整队播完，停止。
 *
 * 纯函数方便 JVM 测试；真正播放/计数副作用仍在 PlayerEngine。
 * 睡眠模式优先于手动循环模式：始终整组计划循环（不是单曲循环）。
 */
internal fun nextIndexAfterCompletion(
    index: Int,
    queueSize: Int,
    loopMode: LoopMode,
    sleepLoop: Boolean,
): Int? {
    if (queueSize <= 0 || index !in 0 until queueSize) return null
    if (sleepLoop) return (index + 1) % queueSize
    return when (loopMode) {
        LoopMode.ONE -> index
        LoopMode.ALL -> (index + 1) % queueSize
        LoopMode.OFF -> if (index + 1 < queueSize) index + 1 else null
    }
}
