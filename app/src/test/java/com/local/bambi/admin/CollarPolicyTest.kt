package com.local.bambi.admin

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 项圈关闭阶梯的纯策略测试（JVM）。只碰 Collar 的常量/纯函数，不读设备状态。
 */
class CollarPolicyTest {

    private val hour = 3_600_000L

    @Test
    fun thresholds_firstRemovalIsFree() {
        assertEquals(0L, Collar.requiredMsForClose(1))
    }

    @Test
    fun thresholds_secondIs20h() {
        assertEquals(20 * hour, Collar.requiredMsForClose(2))
    }

    @Test
    fun thresholds_thirdIs80h() {
        assertEquals(80 * hour, Collar.requiredMsForClose(3))
    }

    @Test
    fun thresholds_unknownOrLaterIsImpossible() {
        assertEquals(Long.MAX_VALUE, Collar.requiredMsForClose(0))
        assertEquals(Long.MAX_VALUE, Collar.requiredMsForClose(4))
    }

    @Test
    fun decode_legacyPermanentAndCounts() {
        val decode = Collar::class.java.getDeclaredMethod(
            "decode", Int::class.javaPrimitiveType, Boolean::class.javaPrimitiveType
        ).apply { isAccessible = true }
        fun d(closes: Int, permanent: Boolean): Collar.State =
            decode.invoke(Collar, closes, permanent) as Collar.State

        // 旧版 closes>=4 → Permanent；permanent=true → Permanent
        assertEquals(Collar.Phase.Permanent, d(4, false).phase)
        assertEquals(Collar.Phase.Permanent, d(2, true).phase)
        // 普通次数保留；越界向下夹到 0..3
        assertEquals(2, d(2, false).closes)
        assertEquals(0, d(-5, false).closes)
        assertEquals(3, d(99, false).closes)
    }

    @Test
    fun stronger_prefersPermanentThenHigherCount() {
        val stronger = Collar::class.java.getDeclaredMethod(
            "stronger", Collar.State::class.java, Collar.State::class.java
        ).apply { isAccessible = true }
        fun s(a: Collar.State, b: Collar.State): Collar.State =
            stronger.invoke(Collar, a, b) as Collar.State

        val c1 = Collar.State(Collar.Phase.Counted(1))
        val c3 = Collar.State(Collar.Phase.Counted(3))
        val perm = Collar.State(Collar.Phase.Permanent)
        assertEquals(3, s(c1, c3).closes)
        assertEquals(Collar.Phase.Permanent, s(c3, perm).phase)
        assertEquals(Collar.Phase.Permanent, s(perm, c1).phase)
    }

    @Test
    fun mergeSources_untrustedGuardCannotPromoteToPermanent() {
        val c0 = Collar.State(Collar.Phase.Counted(0))
        val c1 = Collar.State(Collar.Phase.Counted(1))
        val c2 = Collar.State(Collar.Phase.Counted(2))
        val perm = Collar.State(Collar.Phase.Permanent)

        // 公共下载目录的 guard 即使为 Permanent，也不能在 local/sys 均非永久或缺失时锁死为 Permanent
        assertEquals(c0, Collar.mergeSources(local = null, guard = perm, sys = null))
        assertEquals(c1, Collar.mergeSources(local = c1, guard = perm, sys = null))
        assertEquals(c2, Collar.mergeSources(local = c1, guard = perm, sys = c2))

        // 非永久次数仍可从 guard 恢复（保留防 pm clear 的辅助作用）
        assertEquals(c2, Collar.mergeSources(local = null, guard = c2, sys = null))
        assertEquals(c2, Collar.mergeSources(local = c1, guard = c2, sys = null))

        // 可信来源（local / sys）为 Permanent 时仍然保持单向终态
        assertEquals(perm, Collar.mergeSources(local = perm, guard = c0, sys = null))
        assertEquals(perm, Collar.mergeSources(local = c0, guard = null, sys = perm))
    }
}
