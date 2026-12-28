package com.local.bambi.forum

import java.util.Random

/**
 * 自动回复选人规则：
 * - 回复人永远不能是原帖作者（不能出现"自己用同一名字在下面当路人回帖"）；
 * - 尽量不和上一条回复同一个人，避免一条帖子下连续刷同一个角色；
 * - 除原帖作者外没有别人可回复时返回 null（宁可不生成，也不自导自演）。
 */
object ForumReplyPolicy {
    fun pickAuthor(
        characters: List<ForumCharacter>,
        postAuthorId: String,
        lastCommentAuthorId: String?,
        rng: Random,
    ): ForumCharacter? {
        val others = characters.filter { it.id != postAuthorId }
        if (others.isEmpty()) return null
        val notLast = others.filter { it.id != lastCommentAuthorId }
        val pool = notLast.ifEmpty { others }
        return pool[rng.nextInt(pool.size)]
    }

    /**
     * 用户留言之后，是否有人来回、多久后来。
     * 回复某条留言（点名）只是更容易被注意到，不是必回；普通留言更可能没人理。
     * 返回 null 表示这次没有安排回复。
     */
    fun nextUserReplyDelay(targeted: Boolean, rng: Random): Long? {
        return if (targeted) {
            if (rng.nextFloat() < 0.60f) 60_000L + rng.nextInt(5 * 60_000) else null
        } else {
            if (rng.nextFloat() < 0.55f) 90_000L + rng.nextInt(10 * 60_000) else null
        }
    }
}
