package com.local.bambi.forum

import java.util.Random
import kotlin.math.exp

/** 一条偏好信号：方向 + 权重 + 发生时间。点赞/收藏/留言/隐藏等由仓库从 DB 算出。 */
data class ForumAffinitySignal(
    val directionId: String?,
    val weight: Float,
    val at: Long,
)

/**
 * 后台偏好画像（纯逻辑）。
 *
 * - 只影响抽样权重，不做过滤；
 * - 高权重方向也受份额上限、不连发、探索率约束；
 * - 屏蔽方向是硬排除，优先级高于偏好。
 */
object ForumPreferencePolicy {
    const val WINDOW = 20
    /** 最近 WINDOW 条里同一主方向最多 7 条 = 35% */
    const val MAX_SAME_PRIMARY = 7
    const val EXPLORATION_RATE = 0.20f
    const val AFFINITY_DECAY_DAYS = 14.0
    const val AFFINITY_GAIN = 0.35f

    /**
     * 生成候选方向权重。返回只包含"本次允许被抽到"的方向。
     * recentDirections 按时间倒序（最新在前）。
     */
    fun candidateWeights(
        directions: List<ForumDirection>,
        signals: List<ForumAffinitySignal>,
        recentDirections: List<String>,
        blockedDirections: Set<String>,
        now: Long,
        resetAt: Long = 0L,
        personalizationEnabled: Boolean = true,
    ): Map<String, Float> {
        val base = directions.filter { it.id !in blockedDirections && it.postTypes.isNotEmpty() }
        if (base.isEmpty()) return emptyMap()

        val recent = recentDirections.take(WINDOW)
        val lastDirection = recent.firstOrNull()
        val counts = recent.groupingBy { it }.eachCount()

        val capped = base.filter { (counts[it.id] ?: 0) < MAX_SAME_PRIMARY && it.id != lastDirection }
        val pool = capped.ifEmpty {
            base.filter { it.id != lastDirection }.ifEmpty { base }
        }

        val affinity = HashMap<String, Float>()
        if (personalizationEnabled) {
            for (s in signals) {
                val id = s.directionId ?: continue
                if (resetAt > 0L && s.at <= resetAt) continue
                val ageDays = ((now - s.at).coerceAtLeast(0L)) / 86_400_000.0
                val decayed = s.weight * exp(-ageDays / AFFINITY_DECAY_DAYS).toFloat()
                affinity[id] = (affinity[id] ?: 0f) + decayed
            }
        }
        return pool.associate { d ->
            val a = (affinity[d.id] ?: 0f).coerceIn(-5f, 8f)
            val factor = (1f + a * AFFINITY_GAIN).coerceIn(0.15f, 4f)
            d.id to (d.weight * factor)
        }
    }

    /**
     * 抽主方向：默认按亲和权重，留 20% 探索（从非最高权重方向里均匀抽）。
     * 传入同一种子/ Random 时结果可复现，便于测试。
     */
    fun chooseDirection(
        directions: List<ForumDirection>,
        signals: List<ForumAffinitySignal>,
        recentDirections: List<String>,
        blockedDirections: Set<String>,
        now: Long,
        rng: Random,
        resetAt: Long = 0L,
        personalizationEnabled: Boolean = true,
    ): ForumDirection? {
        val weights = candidateWeights(
            directions, signals, recentDirections, blockedDirections, now, resetAt, personalizationEnabled,
        )
        if (weights.isEmpty()) return null
        val byId = directions.associateBy { it.id }
        val candidates = weights.keys.mapNotNull { byId[it] }
        if (candidates.isEmpty()) return null

        val explore = rng.nextFloat() < EXPLORATION_RATE
        if (explore) {
            val maxW = weights.values.maxOrNull() ?: 0f
            val nonTop = candidates.filter { (weights[it.id] ?: 0f) < maxW }
            val pool = nonTop.ifEmpty { candidates }
            return pool[rng.nextInt(pool.size)]
        }
        val total = candidates.sumOf { (weights[it.id] ?: 0f).toDouble() }
        if (total <= 0.0) return candidates[rng.nextInt(candidates.size)]
        var r = rng.nextDouble() * total
        for (d in candidates) {
            r -= (weights[d.id] ?: 0f).toDouble()
            if (r <= 0.0) return d
        }
        return candidates.last()
    }

    /** 在方向允许的帖子类型里，优先补最近出现最少的那一类，避免被偏好全变成同一种。 */
    fun chooseKind(direction: ForumDirection, recentKinds: List<ForumKind>, rng: Random): ForumKind {
        val allowed = direction.postTypes.ifEmpty { ForumKind.entries }
        val recent = recentKinds.take(8)
        val counts = ForumKind.entries.associateWith { k -> recent.count { it == k } }
        val min = allowed.minOf { counts[it] ?: 0 }
        val pool = allowed.filter { (counts[it] ?: 0) == min }
        return pool[rng.nextInt(pool.size)]
    }
}
