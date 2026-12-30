package com.local.bambi.immersive

import java.util.concurrent.atomic.AtomicLong

/**
 * 手机制服队列的「最新意图代号」（纯 Kotlin，JVM 可测）：
 *  * 每次提交任务（穿戴/对账/还原/整日收尾/前后台）调用 [submit] 取新代号；
 *  * 异步任务拿到执行锁后用 [isLatest] 校验自己的代号，过期就丢弃，不能覆盖其后提交的用户操作；
 *  * 阻塞式入口（syncBlocking / restoreBlocking）提交后立即在锁内执行，本身不会过期。
 */
internal class UniformIntentGate {
    private val generation = AtomicLong(0L)

    fun submit(): Long = generation.incrementAndGet()

    fun isLatest(token: Long): Boolean = token == generation.get()
}
