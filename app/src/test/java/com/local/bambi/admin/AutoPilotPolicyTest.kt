package com.local.bambi.admin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoPilotPolicyTest {

    private val allow = listOf("允许", "Allow", "Allow all the time", "始终允许")
    private val deny = listOf("不允许", "Don't allow", "Deny", "取消", "Cancel")

    @Test
    fun trustedWindowsAreSettingsSecurityOrPermission() {
        assertTrue(AutoPilotPolicy.isTrustedAutomationWindow("com.android.settings"))
        assertTrue(AutoPilotPolicy.isTrustedAutomationWindow("com.miui.securitycenter"))
        assertTrue(AutoPilotPolicy.isTrustedAutomationWindow("com.lbe.security.miui"))
        assertTrue(AutoPilotPolicy.isTrustedAutomationWindow("com.oplus.securitypermission"))
        assertTrue(AutoPilotPolicy.isTrustedAutomationWindow("com.vivo.permissionmanager"))
        assertTrue(AutoPilotPolicy.isTrustedAutomationWindow("com.huawei.systemmanager"))
        assertTrue(AutoPilotPolicy.isTrustedAutomationWindow("com.google.android.permissioncontroller"))
        assertTrue(AutoPilotPolicy.isTrustedAutomationWindow("android"))
        assertFalse(AutoPilotPolicy.isTrustedAutomationWindow("com.tencent.mm"))
        assertFalse(AutoPilotPolicy.isTrustedAutomationWindow(null))
    }

    @Test
    fun trustedWindowsRejectThirdPartyPackagesContainingSettingsSecurityOrPermission() {
        assertFalse(AutoPilotPolicy.isTrustedAutomationWindow("com.evil.settings"))
        assertFalse(AutoPilotPolicy.isTrustedAutomationWindow("com.example.security"))
        assertFalse(AutoPilotPolicy.isTrustedAutomationWindow("com.attacker.permission"))
        assertFalse(AutoPilotPolicy.isTrustedAutomationWindow("com.android.settings.fake"))
        assertFalse(AutoPilotPolicy.isTrustedAutomationWindow("evil.com.android.settings"))
        assertFalse(AutoPilotPolicy.isTrustedAutomationWindow("com.tencent.mm.security"))
        assertFalse(AutoPilotPolicy.isTrustedAutomationWindow(""))
    }

    @Test
    fun allowLabelAcceptsAllowAndRejectsContainingVariants() {
        assertTrue(AutoPilotPolicy.isAllowLabel("允许", allow, deny))
        assertTrue(AutoPilotPolicy.isAllowLabel("始终允许", allow, deny))
        assertFalse(AutoPilotPolicy.isAllowLabel("不允许", allow, deny))
        assertFalse(AutoPilotPolicy.isAllowLabel("不允许后台运行", allow, deny))
        assertFalse(AutoPilotPolicy.isAllowLabel("取消", allow, deny))
    }

    @Test
    fun allowLabelRequiresExactCaseInsensitiveMatch() {
        assertTrue(AutoPilotPolicy.isAllowLabel("allow", allow, deny))
        assertFalse(AutoPilotPolicy.isAllowLabel("allow once maybe", allow, deny))
    }

    @Test
    fun pairingCodeAcceptsSixDigitsAndLooseFormat() {
        assertEquals("123456", AutoPilotPolicy.pairingCodeFromText("123456"))
        assertEquals("654321", AutoPilotPolicy.pairingCodeFromText("配对码：654-321"))
        assertEquals("123456", AutoPilotPolicy.pairingCodeFromText(" 123 456 "))
    }

    @Test
    fun pairingCodeRejectsSevenDigitsAndNonCodeText() {
        assertNull(AutoPilotPolicy.pairingCodeFromText("1234567"))
        assertNull(AutoPilotPolicy.pairingCodeFromText("没有配对码"))
        assertNull(AutoPilotPolicy.pairingCodeFromText(""))
    }
}
