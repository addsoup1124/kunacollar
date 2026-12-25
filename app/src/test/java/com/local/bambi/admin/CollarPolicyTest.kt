package com.local.bambi.admin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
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

    private fun counted(n: Int) = Collar.State(Collar.Phase.Counted(n))
    private val permanent = Collar.State(Collar.Phase.Permanent)

    @Test
    fun mergeSources_noTrustedSources_usesGuardButCapsBelowFinalWear() {
        // 伪造 permanent=1 / closes=3 的 guard 不能单独触发 FinalWear 或 Permanent。
        assertEquals(Collar.Phase.Counted(2), Collar.mergeSources(null, permanent, null).phase)
        assertEquals(Collar.Phase.Counted(2), Collar.mergeSources(null, counted(3), null).phase)
        assertEquals(Collar.Phase.Counted(1), Collar.mergeSources(null, counted(1), null).phase)
        assertEquals(Collar.Phase.Counted(0), Collar.mergeSources(null, null, null).phase)
    }

    @Test
    fun mergeSources_anyTrustedSource_ignoresForgedGuard() {
        // 本地/系统任一可信记录存在时完全忽略 guard。
        assertEquals(0, Collar.mergeSources(counted(0), permanent, null).closes)
        assertFalse(Collar.mergeSources(counted(0), permanent, null).permanent)
        assertEquals(1, Collar.mergeSources(null, counted(3), counted(1)).closes)
        assertFalse(Collar.mergeSources(null, permanent, counted(1)).permanent)
        assertEquals(2, Collar.mergeSources(counted(2), counted(0), counted(1)).closes)
        val trustedFinal = Collar.mergeSources(counted(3), counted(0), null)
        assertEquals(Collar.Phase.Counted(3), trustedFinal.phase)
        assertTrue(trustedFinal.isFinalWear)
        assertEquals(Collar.Phase.Permanent, Collar.mergeSources(counted(0), counted(0), permanent).phase)
    }
}
