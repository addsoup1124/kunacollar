package com.local.bambi.admin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.SecureRandom

/** 激活期间 user_setup_complete 的原始值解析、恢复命令与校验口径（JVM）。 */
class SetupRecoveryPolicyTest {

    @Test
    fun normalizeOriginal_acceptsOnlyOneZeroOrNull() {
        assertEquals("1", SetupRecoveryPolicy.normalizeOriginal("1\n"))
        assertEquals("0", SetupRecoveryPolicy.normalizeOriginal(" 0 \r\n"))
        assertEquals("null", SetupRecoveryPolicy.normalizeOriginal("null\n"))
        assertEquals("1", SetupRecoveryPolicy.normalizeOriginal("warning: foo\n1\n"))
        assertNull(SetupRecoveryPolicy.normalizeOriginal(""))
        assertNull(SetupRecoveryPolicy.normalizeOriginal("2"))
        assertNull(SetupRecoveryPolicy.normalizeOriginal("error: not found"))
    }

    @Test
    fun restoreSettingCommand_restoresOriginalInsteadOfAssumingOne() {
        assertEquals("settings put secure user_setup_complete 1", SetupRecoveryPolicy.restoreSettingCommand("1"))
        assertEquals("settings put secure user_setup_complete 0", SetupRecoveryPolicy.restoreSettingCommand("0"))
        assertEquals("settings delete secure user_setup_complete", SetupRecoveryPolicy.restoreSettingCommand("null"))
        var threw = false
        try {
            SetupRecoveryPolicy.restoreSettingCommand("2")
        } catch (e: IllegalStateException) {
            threw = true
        }
        assertTrue(threw)
    }

    @Test
    fun restoreCommand_runsRefreshAndVerificationRequiresBothRcZero() {
        val helper = "/data/local/tmp/bambi-owner-0123456789abcdef01234567.jar"
        val cmd0 = SetupRecoveryPolicy.restoreCommand("0", helper)
        assertTrue(cmd0.contains("settings put secure user_setup_complete 0"))
        assertTrue(cmd0.contains("CLASSPATH=$helper app_process /system/bin RefreshSetup 0"))
        assertTrue(cmd0.contains("BAMBI_RC_SETUP1=\$?"))
        assertTrue(cmd0.contains("BAMBI_RC_REFRESH1=\$?"))
        val cmdNull = SetupRecoveryPolicy.restoreCommand("null", helper)
        assertTrue(cmdNull.contains("settings delete secure user_setup_complete"))
        assertFalse(cmdNull.contains("user_setup_complete 1"))

        assertTrue(SetupRecoveryPolicy.restoreVerified("x\nBAMBI_RC_SETUP1=0\nBAMBI_RC_REFRESH1=0\n"))
        assertFalse(SetupRecoveryPolicy.restoreVerified("BAMBI_RC_SETUP1=0\nBAMBI_RC_REFRESH1=1"))
        assertFalse(SetupRecoveryPolicy.restoreVerified("BAMBI_RC_SETUP1=1\nBAMBI_RC_REFRESH1=0"))
        assertFalse(SetupRecoveryPolicy.restoreVerified("BAMBI_RC_SETUP1=0"))
        // 只在前面出现过 0、恢复步骤实际输出 1 时不能误判成功。
        assertFalse(SetupRecoveryPolicy.restoreVerified("BAMBI_RC_SETUP1=1 BAMBI_RC_REFRESH1=0x"))
    }

    @Test
    fun helperRemotePath_isRandomAndSafeForShell() {
        val a = SetupRecoveryPolicy.newHelperRemotePath()
        val b = SetupRecoveryPolicy.newHelperRemotePath()
        val regex = Regex("^/data/local/tmp/bambi-owner-[0-9a-f]{24}\\.jar$")
        assertTrue(a, regex.matches(a))
        assertTrue(b, regex.matches(b))
        assertNotEquals(a, b)
        // 注入自定义字节也必须仍是纯十六进制路径（无 shell 元字符）。
        val zero = object : SecureRandom() {
            override fun nextBytes(bytes: ByteArray) = bytes.fill(0)
        }
        assertEquals(
            "/data/local/tmp/bambi-owner-000000000000000000000000.jar",
            SetupRecoveryPolicy.newHelperRemotePath(zero),
        )
    }

    @Test
    fun manualAdbCommands_useOriginalValueOrDelete() {
        assertEquals(
            "adb shell settings put secure user_setup_complete 1\nadb reboot",
            SetupRecoveryPolicy.manualAdbCommands("1"),
        )
        assertEquals(
            "adb shell settings put secure user_setup_complete 0\nadb reboot",
            SetupRecoveryPolicy.manualAdbCommands("0"),
        )
        assertEquals(
            "adb shell settings delete secure user_setup_complete\nadb reboot",
            SetupRecoveryPolicy.manualAdbCommands("null"),
        )
    }

    @Test
    fun manualRestoreVerified_onlyWhenCurrentMatchesSavedOriginal() {
        assertTrue(SetupRecoveryPolicy.manualRestoreVerified("1", "1"))
        assertTrue(SetupRecoveryPolicy.manualRestoreVerified("0", "0"))
        assertTrue(SetupRecoveryPolicy.manualRestoreVerified("null", null))
        assertTrue(SetupRecoveryPolicy.manualRestoreVerified("null", "null"))
        // 仍是 0 或原值为 1 当前还是 0：不能误清标记
        assertFalse(SetupRecoveryPolicy.manualRestoreVerified("1", "0"))
        assertFalse(SetupRecoveryPolicy.manualRestoreVerified("0", "1"))
        assertFalse(SetupRecoveryPolicy.manualRestoreVerified("null", "1"))
        // 损坏/未知值不清标记
        assertFalse(SetupRecoveryPolicy.manualRestoreVerified(null, "1"))
        assertFalse(SetupRecoveryPolicy.manualRestoreVerified("1", "garbage"))
        assertFalse(SetupRecoveryPolicy.manualRestoreVerified("garbage", "1"))
    }

    @Test
    fun retry_preservesSavedOriginalInsteadOfOverwritingWithZero() {
        assertEquals("1", SetupRecoveryPolicy.originalForRetry("0", "1"))
        assertEquals("null", SetupRecoveryPolicy.originalForRetry("0", "null"))
        assertEquals("0", SetupRecoveryPolicy.originalForRetry("0", null))
        assertEquals("1", SetupRecoveryPolicy.originalForRetry("garbage", "1"))
        assertEquals(null, SetupRecoveryPolicy.originalForRetry("garbage", null))
        assertEquals(null, SetupRecoveryPolicy.originalForRetry("1", "garbage"))
    }

    @Test
    fun manualRestoreVerifiedAfterRead_distinguishesReadFailureFromNullValue() {
        assertTrue(SetupRecoveryPolicy.manualRestoreVerifiedAfterRead("null", Result.success(null)))
        assertTrue(SetupRecoveryPolicy.manualRestoreVerifiedAfterRead("1", Result.success("1")))
        assertFalse(SetupRecoveryPolicy.manualRestoreVerifiedAfterRead("null", Result.success("1")))
        assertFalse(SetupRecoveryPolicy.manualRestoreVerifiedAfterRead("null", Result.failure(RuntimeException("read failed"))))
        assertFalse(SetupRecoveryPolicy.manualRestoreVerifiedAfterRead("1", Result.failure(RuntimeException("read failed"))))
    }
}
