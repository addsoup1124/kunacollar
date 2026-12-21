package com.local.bambi.lock

import android.content.Context
import android.os.SystemClock
import java.security.SecureRandom

/**
 * 纯软件计时锁：不碰任何硬件，只维护"锁定期"。
 *
 * 计时口径：
 *   - 主口径是 SystemClock.elapsedRealtime()（单调时钟），改系统时间绕不过去
 *   - 同时用墙钟做交叉校验，发现墙钟往回跳就记一笔 TAMPER
 *   - 重启后 elapsedRealtime 归零，所以进程启动时会重新对齐一次
 *     （代价：重启期间不计入锁定期，这个取舍是有意的，宁可少锁不要多锁）
 */
class SoftLockDriver(private val ctx: Context, private val store: LockStore) : ChastityDriver {

    override val id = "soft"
    override val displayName = "软件锁"
    override val controlsHardware = false

    override suspend fun lock(): Boolean {
        // 软件锁没有"立刻上锁"的物理动作，锁定期由 ChastityEngine.start() 建立
        return true
    }

    override suspend fun unlock(): Boolean {
        val s = store.activeSession() ?: return true
        store.closeSession(s.id, "UNLOCK", null)
        return true
    }

    override suspend fun status(): DriverStatus =
        if (store.activeSession() != null) DriverStatus.LOCKED else DriverStatus.UNLOCKED

    override suspend fun battery(): Int? = null

    companion object {
        /** 生成 6 位解锁码。只在锁定期结束后才展示给用户。 */
        fun newCode(): String {
            val r = SecureRandom()
            return (100000 + r.nextInt(900000)).toString()
        }
    }
}

/** 供界面用的剩余时间计算，独立出来方便单元测试 */
object LockClock {

    /** 返回剩余毫秒；已过期返回 0 */
    fun remaining(session: LockSession): Long {
        val wallNow = System.currentTimeMillis()
        val sinceSync = SystemClock.elapsedRealtime() - session.syncedAtElapsed
        val byElapsed = session.remainingAtSync - sinceSync
        val byWall = session.endAtWall - wallNow
        // 墙钟比单调时钟走得快 = 用户把时间往前调了，取较小的（更保守）
        return maxOf(0L, minOf(byElapsed, byWall))
    }

    /** 墙钟被明显改动的迹象 */
    fun tampered(session: LockSession, toleranceMs: Long = 90_000L): Boolean {
        val wallNow = System.currentTimeMillis()
        val sinceSync = SystemClock.elapsedRealtime() - session.syncedAtElapsed
        val byElapsed = session.remainingAtSync - sinceSync
        val byWall = session.endAtWall - wallNow
        return wallByElapsedDelta(byWall, byElapsed) > toleranceMs
    }

    private fun wallByElapsedDelta(a: Long, b: Long): Long = kotlin.math.abs(a - b)
}
