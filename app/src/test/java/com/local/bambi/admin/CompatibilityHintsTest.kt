package com.local.bambi.admin

import org.junit.Assert.assertTrue
import org.junit.Test

/** 厂商提示只做参考，不把未验证机型说成支持。 */
class CompatibilityHintsTest {

    @Test
    fun xiaomiFamilyGetsUsbSecurityHint() {
        assertTrue(CompatibilityHints.forDevice("Xiaomi", "Redmi").contains("USB调试（安全设置）"))
        assertTrue(CompatibilityHints.forDevice("Xiaomi", "POCO").contains("小米"))
    }

    @Test
    fun colorOsFamilyGetsPrivateModeAdvice() {
        val hint = CompatibilityHints.forDevice("OPPO", "OnePlus")
        assertTrue(hint.contains("ColorOS"))
        assertTrue(hint.contains("PO"))
    }

    @Test
    fun huaweiAndHonorAreGroupedAndUnverified() {
        assertTrue(CompatibilityHints.forDevice("HUAWEI", "HONOR").contains("未验证"))
    }

    @Test
    fun nubiaHintDoesNotClaimAutoSuccess() {
        val hint = CompatibilityHints.forDevice("nubia", "REDMAGIC")
        assertTrue(hint.contains("未确认"))
        assertTrue(hint.contains("failureStage"))
    }

    @Test
    fun unknownVendorFallsBackSafely() {
        val hint = CompatibilityHints.forDevice("Acme", "WonderPhone")
        assertTrue(hint.contains("尚未验证"))
    }

    @Test
    fun nullManufacturerDoesNotCrash() {
        assertTrue(CompatibilityHints.forDevice(null, null).contains("尚未验证"))
    }
}
