package com.local.bambi.immersive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 手机制服目标态纯函数决策的单测（不依赖 Android 运行时）。 */
class UniformPolicyTest {

    private fun target(
        lockedTerm: Boolean = false,
        holdUniform: Boolean = true,
        applied: Boolean = false,
        restorePending: Boolean = false,
        dayReleased: Boolean = false,
        stale: Boolean = false,
    ) = UniformPolicy.target(lockedTerm, holdUniform, applied, restorePending, dayReleased, stale)

    // ---------------- 期外：正常穿着 / 跨天 / 开关 ----------------

    @Test fun constraint_notWorn_shouldApply() {
        assertEquals(UniformAction.APPLY, target(applied = false))
    }

    @Test fun constraint_wornToday_shouldIdle() {
        assertEquals(UniformAction.IDLE, target(applied = true))
    }

    @Test fun constraint_wornStale_shouldRefresh() {
        assertEquals(UniformAction.REFRESH, target(applied = true, stale = true))
    }

    @Test fun switchOff_worn_shouldRestore() {
        assertEquals(UniformAction.RESTORE, target(holdUniform = false, applied = true))
    }

    @Test fun switchOff_notWorn_shouldIdle() {
        assertEquals(UniformAction.IDLE, target(holdUniform = false, applied = false))
    }

    // ---------------- 期外：听完释放 / 待还原 ----------------

    @Test fun dayReleased_worn_shouldRestoreNotRefresh() {
        // 听完当天：即使壁纸是今天的（stale=false），也必须脱下
        assertEquals(UniformAction.RESTORE, target(applied = true, dayReleased = true, stale = false))
        assertEquals(UniformAction.RESTORE, target(applied = true, dayReleased = true, stale = true))
    }

    @Test fun dayReleased_notWorn_shouldNotReapply() {
        // 听完自动脱下后（含睡眠模式继续循环）：开关仍开、未穿着，也不能重穿
        assertEquals(UniformAction.IDLE, target(applied = false, dayReleased = true))
    }

    @Test fun restorePending_wornOrNot_alwaysRestoreFirst() {
        assertEquals(UniformAction.RESTORE, target(applied = true, restorePending = true))
        assertEquals(UniformAction.RESTORE, target(applied = false, restorePending = true))
        // 即使同时标记已释放/开关已关，仍是先完成还原
        assertEquals(UniformAction.RESTORE, target(applied = true, restorePending = true, dayReleased = true))
        assertEquals(UniformAction.RESTORE, target(holdUniform = false, applied = true, restorePending = true))
    }

    @Test fun restoreFailed_keepsAppliedAndPending_shouldRetryRestore() {
        // restore 失败 catch 里 applied=true + pending=true：不能当成普通穿着 IDLE/REFRESH
        assertEquals(UniformAction.RESTORE, target(applied = true, restorePending = true, stale = true))
    }

    @Test fun newDayAfterFailedRestore_notReleased_shouldApplyAfterRestore() {
        // 新的一天/新一轮：旧释放键不再命中 -> dayReleased=false，未穿着 -> 应补穿
        assertEquals(UniformAction.APPLY, target(applied = false, dayReleased = false))
    }

    // ---------------- 锁定期 ----------------

    @Test fun lockedTerm_notWorn_shouldRewearRegardlessOfMarkers() {
        // 锁定期内待还原/已释放残留不能拦住穿着：不信任 applied，必须强制完整重穿
        assertEquals(
            UniformAction.REWEAR,
            target(lockedTerm = true, applied = false, restorePending = true, dayReleased = true),
        )
    }

    @Test fun lockedTerm_worn_shouldIdleOrRefresh() {
        // applied=true 且没有任何不完整迹象 → IDLE；快照过期 → REFRESH
        assertEquals(UniformAction.IDLE, target(lockedTerm = true, applied = true))
        assertEquals(UniformAction.REFRESH, target(lockedTerm = true, applied = true, stale = true))
        // 但存在待还原 / 已释放（可能是还原失败后的半状态）时不能信任 applied，必须强制完整重穿两面壁纸
        assertEquals(UniformAction.REWEAR, target(lockedTerm = true, applied = true, restorePending = true))
        assertEquals(UniformAction.REWEAR, target(lockedTerm = true, applied = true, dayReleased = true))
    }

    @Test fun lockedTerm_neverRestoresEvenIfSwitchOff() {
        // 锁定期内整期强制穿着：不产生 RESTORE（且 Uniform.restore 本身也会拒绝）
        assertEquals(UniformAction.IDLE, target(lockedTerm = true, holdUniform = false, applied = true))
    }

    // ---------------- 还原成功后补穿判定 ----------------

    private fun reapply(
        lockedTerm: Boolean = false,
        holdUniform: Boolean = true,
        applied: Boolean = false,
        restorePending: Boolean = false,
        dayReleased: Boolean = false,
    ) = UniformPolicy.shouldReapplyAfterRestore(lockedTerm, holdUniform, applied, restorePending, dayReleased)

    @Test fun reapply_newQueueDay_allowed() {
        assertTrue(reapply())
    }

    @Test fun reapply_sameReleasedDay_forbidden() {
        assertFalse(reapply(dayReleased = true))
    }

    @Test fun reapply_pendingStillPresent_forbidden() {
        assertFalse(reapply(restorePending = true))
    }

    @Test fun reapply_switchOff_forbidden() {
        assertFalse(reapply(holdUniform = false))
    }

    @Test fun reapply_lockedTerm_forbidden() {
        assertFalse(reapply(lockedTerm = true))
    }

    @Test fun reapply_alreadyWorn_forbidden() {
        assertFalse(reapply(applied = true))
    }
}
