package com.local.bambi.immersive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 档位 / 课程模式闸门的纯策略测试（JVM）。不读 Context / 设备状态。
 */
class ModeGateTest {

    // ---- 课程模式：计划 ↔ 自由 ----

    @Test
    fun courseToFree_allowedWhenNothingBlocks() {
        assertNull(ImmersivePrefs.courseModeBlockReasonPure(false, true, false, false))
    }

    @Test
    fun courseToFree_collarBeatsCooldown() {
        assertEquals(
            ImmersivePrefs.ModeBlock.COLLAR,
            ImmersivePrefs.courseModeBlockReasonPure(false, true, true, true),
        )
    }

    @Test
    fun courseToFree_cooldownWhenNoCollar() {
        assertEquals(
            ImmersivePrefs.ModeBlock.COOLDOWN,
            ImmersivePrefs.courseModeBlockReasonPure(false, true, false, true),
        )
    }

    @Test
    fun courseToPlan_neverBlockedByCollarOrCooldown() {
        assertNull(ImmersivePrefs.courseModeBlockReasonPure(false, false, true, true))
    }

    @Test
    fun course_lockTermBlocksBothDirections() {
        assertEquals(
            ImmersivePrefs.ModeBlock.LOCK_TERM,
            ImmersivePrefs.courseModeBlockReasonPure(true, true, false, false),
        )
        assertEquals(
            ImmersivePrefs.ModeBlock.LOCK_TERM,
            ImmersivePrefs.courseModeBlockReasonPure(true, false, false, false),
        )
    }

    // ---- 接管档位：沉浸 / 约束 / 支配 ----

    @Test
    fun mode_upgradeAlwaysAllowed() {
        assertNull(
            ImmersivePrefs.modeBlockReasonPure(
                current = ImmersivePrefs.Mode.OFF,
                target = ImmersivePrefs.Mode.FULL,
                lockTermActive = false,
                collarWearing = true,
                cooldownActive = true,
            )
        )
    }

    @Test
    fun mode_downgradeBlockedByCollarBeforeCooldown() {
        assertEquals(
            ImmersivePrefs.ModeBlock.COLLAR,
            ImmersivePrefs.modeBlockReasonPure(
                current = ImmersivePrefs.Mode.FULL,
                target = ImmersivePrefs.Mode.IMMERSIVE,
                lockTermActive = false,
                collarWearing = true,
                cooldownActive = true,
            ),
        )
    }

    @Test
    fun mode_downgradeBlockedByCooldownWhenNoCollar() {
        assertEquals(
            ImmersivePrefs.ModeBlock.COOLDOWN,
            ImmersivePrefs.modeBlockReasonPure(
                current = ImmersivePrefs.Mode.IMMERSIVE,
                target = ImmersivePrefs.Mode.OFF,
                lockTermActive = false,
                collarWearing = false,
                cooldownActive = true,
            ),
        )
    }

    @Test
    fun mode_downgradeAllowedWhenNoCollarAndNoCooldown() {
        assertNull(
            ImmersivePrefs.modeBlockReasonPure(
                current = ImmersivePrefs.Mode.FULL,
                target = ImmersivePrefs.Mode.IMMERSIVE,
                lockTermActive = false,
                collarWearing = false,
                cooldownActive = false,
            )
        )
    }

    @Test
    fun mode_lockTermBlocksAllTargetsExceptFull() {
        assertEquals(
            ImmersivePrefs.ModeBlock.LOCK_TERM,
            ImmersivePrefs.modeBlockReasonPure(
                current = ImmersivePrefs.Mode.FULL,
                target = ImmersivePrefs.Mode.OFF,
                lockTermActive = true,
                collarWearing = false,
                cooldownActive = false,
            ),
        )
        assertNull(
            ImmersivePrefs.modeBlockReasonPure(
                current = ImmersivePrefs.Mode.IMMERSIVE,
                target = ImmersivePrefs.Mode.FULL,
                lockTermActive = true,
                collarWearing = false,
                cooldownActive = false,
            )
        )
    }

    @Test
    fun mode_sameTargetIsNeverBlockedByCooldown() {
        assertNull(
            ImmersivePrefs.modeBlockReasonPure(
                current = ImmersivePrefs.Mode.FULL,
                target = ImmersivePrefs.Mode.FULL,
                lockTermActive = false,
                collarWearing = true,
                cooldownActive = true,
            )
        )
    }
}
