package com.local.bambi.perm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 权限兜底纯策略：只允许通知哪些缺项、何时检查、冷却与变化重提醒。 */
class PermissionHealPolicyTest {

    @Test
    fun healKind_onlyAccessibilityIsAutoRestorable() {
        assertEquals(PermissionHealPolicy.HealKind.AUTO_ACCESSIBILITY, PermissionHealPolicy.healKind("a11y"))
        assertEquals(PermissionHealPolicy.HealKind.UNSUPPORTED, PermissionHealPolicy.healKind("camera"))
        assertEquals(PermissionHealPolicy.HealKind.MANUAL_SETTINGS, PermissionHealPolicy.healKind("overlay"))
        assertEquals(PermissionHealPolicy.HealKind.MANUAL_SETTINGS, PermissionHealPolicy.healKind(null))
    }

    @Test
    fun shouldCheck_onlyWhenWearingOrLimiting() {
        assertTrue(PermissionHealPolicy.shouldCheck(ownerOrTerm = true, holdAppsOn = false))
        assertTrue(PermissionHealPolicy.shouldCheck(ownerOrTerm = false, holdAppsOn = true))
        assertTrue(PermissionHealPolicy.shouldCheck(ownerOrTerm = true, holdAppsOn = true))
        assertFalse(PermissionHealPolicy.shouldCheck(ownerOrTerm = false, holdAppsOn = false))
    }

    @Test
    fun isNotifiable_skipsRefusedLockAndNoIntent_andRequiresRelevantState() {
        // 通知/勿扰/悬浮窗等有设置入口的提醒类，佩戴中可提醒。
        assertTrue(PermissionHealPolicy.isNotifiable("remind", refused = false, hasSettingsIntent = true, ownerOrTerm = true, holdAppsOn = false))
        assertTrue(PermissionHealPolicy.isNotifiable("control", refused = false, hasSettingsIntent = true, ownerOrTerm = true, holdAppsOn = false))
        // 用户拒绝过 / 没设置入口 / 相机分组 / 无关状态都不提醒。
        assertFalse(PermissionHealPolicy.isNotifiable("control", refused = true, hasSettingsIntent = true, ownerOrTerm = true, holdAppsOn = true))
        assertFalse(PermissionHealPolicy.isNotifiable("control", refused = false, hasSettingsIntent = false, ownerOrTerm = true, holdAppsOn = true))
        assertFalse(PermissionHealPolicy.isNotifiable("lock", refused = false, hasSettingsIntent = true, ownerOrTerm = true, holdAppsOn = true))
        assertFalse(PermissionHealPolicy.isNotifiable("control", refused = false, hasSettingsIntent = true, ownerOrTerm = false, holdAppsOn = false))
        // 仅限制应用开启（未戴项圈）时也可提醒 note：这里按策略返回 true。
        assertTrue(PermissionHealPolicy.isNotifiable("remind", refused = false, hasSettingsIntent = true, ownerOrTerm = false, holdAppsOn = true))
    }

    @Test
    fun shouldNotify_emptyNever_firstAlways_thenCooldownAndChangedSet() {
        val now = 1_000_000_000L
        val h = 3_600_000L
        assertFalse(PermissionHealPolicy.shouldNotify(now, 0L, emptySet(), emptySet()))
        assertTrue(PermissionHealPolicy.shouldNotify(now, 0L, setOf("overlay"), emptySet()))
        assertFalse(PermissionHealPolicy.shouldNotify(now + h, now, setOf("overlay"), setOf("overlay")))
        assertTrue(PermissionHealPolicy.shouldNotify(now + 12 * h, now, setOf("overlay"), setOf("overlay")))
        // 新缺失项出现：即便在冷却内也立即提醒一次。
        assertTrue(PermissionHealPolicy.shouldNotify(now + h, now, setOf("overlay", "dnd"), setOf("overlay")))
        // 缺失项减少（用户已自己开回几项）仍按冷却不轰炸；到 12h 再统一提醒。
        assertFalse(PermissionHealPolicy.shouldNotify(now + h, now, setOf("dnd"), setOf("overlay", "dnd")))
    }
}
