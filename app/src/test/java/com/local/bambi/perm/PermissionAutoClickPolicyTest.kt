package com.local.bambi.perm

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 无障碍辅助点击权限弹窗的严格白名单策略测试。 */
class PermissionAutoClickPolicyTest {

    private val validTexts = listOf("Allow bambi to send you notifications?", "While using the app", "Don't allow")

    @Test
    fun allowLabels_areExactPositiveWhitelist_multiLanguage() {
        for (label in listOf("Allow", "While using the app", "Only this time", "允许", "仅在使用该应用时允许",
            "仅限这一次", "許可", "アプリの使用中のみ許可", "Zulassen", "Nur während der Nutzung der App zulassen",
            "Permitir", "Permitir apenas desta vez")) {
            assertTrue(label, PermissionAutoClickPolicy.isAllowLabel(label))
        }
        for (deny in listOf("Don't allow", "不允许", "拒絕", "許可しない", "Nicht zulassen", "Não permitir", "")) {
            assertFalse(deny, PermissionAutoClickPolicy.isAllowLabel(deny))
        }
        // 不是精确文案/过长句子不点。
        assertFalse(PermissionAutoClickPolicy.isAllowLabel("Allow bambi to send notifications?"))
    }

    @Test
    fun onlyKnownPermissionControllers_andOwnAppMarkerAndCollarState() {
        for (pkg in listOf("com.android.permissioncontroller", "com.google.android.permissioncontroller",
            "com.android.packageinstaller")) {
            assertTrue(PermissionAutoClickPolicy.isPermissionController(pkg))
        }
        assertFalse(PermissionAutoClickPolicy.isPermissionController("com.android.settings"))
        assertFalse(PermissionAutoClickPolicy.isPermissionController("com.local.bambi"))
        assertFalse(PermissionAutoClickPolicy.isPermissionController(null))

        assertTrue(PermissionAutoClickPolicy.mentionsOwnApp(validTexts, listOf("bambi", "com.local.bambi")))
        assertFalse(PermissionAutoClickPolicy.mentionsOwnApp(listOf("Allow Telegram to access camera?", "Allow"), listOf("bambi")))
    }

    @Test
    fun shouldAutoClick_requiresEveryGuardIncludingRequestWindowAndCooldown() {
        val pkg = "com.android.permissioncontroller"
        fun ok(
            p: String? = pkg,
            texts: List<String> = validTexts,
            ownerOrTerm: Boolean = true,
            autopilot: Boolean = false,
            awaiting: Boolean = true,
            now: Long = 10_000L,
            last: Long = 0L,
        ) = PermissionAutoClickPolicy.shouldAutoClick(p, texts, listOf("bambi", "com.local.bambi"), ownerOrTerm, autopilot, awaiting, now, last)

        assertTrue(ok())
        assertFalse(ok(p = "com.android.settings"))
        assertFalse(ok(texts = listOf("Allow Telegram to access camera?", "Allow")))
        assertFalse(ok(texts = listOf("Allow bambi to do something?", "Don't allow")))
        assertFalse(ok(ownerOrTerm = false, autopilot = false))
        assertTrue(ok(ownerOrTerm = false, autopilot = true))
        assertFalse(ok(awaiting = false))
        assertFalse("1.5s 内不重复点击", ok(now = 11_000L, last = 10_000L))
        assertTrue("满 1.5s 可再点", ok(now = 11_500L, last = 10_000L))
    }

    @Test
    fun requestTracker_hasBoundedWindow() {
        PermissionRequestTracker.clear()
        assertFalse(PermissionRequestTracker.isAwaiting(1_000L))
        PermissionRequestTracker.mark(nowElapsedMs = 1_000L, windowMs = 1_000L)
        assertTrue(PermissionRequestTracker.isAwaiting(1_000L))
        assertTrue(PermissionRequestTracker.isAwaiting(2_000L))
        assertFalse(PermissionRequestTracker.isAwaiting(2_001L))
        PermissionRequestTracker.clear()
        assertFalse(PermissionRequestTracker.isAwaiting(1_500L))
    }
}
