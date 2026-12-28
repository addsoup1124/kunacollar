package com.local.bambi.forum

import kotlin.math.exp
import kotlin.math.ln

/**
 * 热度：互动量对数压缩 + 72 小时时间衰减。
 * 只在读取/刷新时计算，不写回帖子；收藏是私人数据，不计入公共热度。
 */
object ForumHotness {
    private const val DECAY_HOURS = 72.0

    fun score(
        likes: Int,
        replyCount: Int,
        acceptedBountyCount: Int,
        createdAt: Long,
        now: Long,
    ): Double {
        val engagement = likes.coerceAtLeast(0) +
            3.0 * replyCount.coerceAtLeast(0) +
            2.0 * acceptedBountyCount.coerceAtLeast(0)
        val ageHours = ((now - createdAt).coerceAtLeast(0L)) / 3_600_000.0
        return ln(1.0 + engagement) * exp(-ageHours / DECAY_HOURS)
    }
}
