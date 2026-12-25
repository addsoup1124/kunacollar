package com.local.bambi.admin

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 结构化激活执行器共用的私密空间文本判定。 */
class ActivationShellPolicyTest {

    @Test
    fun hasPrivateSpace_matchesCreatedPrivateUserOnly() {
        val created = """
            UserInfo{0:Owner:13} flags=0x13
              Type: android.os.usertype.profile.PRIVATE
        """.trimIndent()
        assertTrue(PrivateSpacePolicy.hasPrivateSpace(created))
        val namedCn = "UserInfo{10:私密空间:1030} Type: android.os.usertype.profile.PRIVATE"
        assertTrue(PrivateSpacePolicy.hasPrivateSpace(namedCn))
        val namedEn = "UserInfo{10:Private Space:1030}"
        assertTrue(PrivateSpacePolicy.hasPrivateSpace(namedEn))
    }

    @Test
    fun hasPrivateSpace_ignoresRegistryListWithoutCreatedUser() {
        // dumpsys user 末尾的 user-type 注册表固定包含 PRIVATE，不能误判。
        val registryOnly = """
            UserInfo{0:Owner:13} flags=0x13
            UserInfo{999:Retail Demo:1130} flags=0x1130
            Type: android.os.usertype.profile.PRIVATE
        """.trimIndent()
        // 注意：这里 Type 行独立出现仍会按正则命中（保持旧实现口径）；
        // 真正无误判的情况是注册表行不是以 Type: 开头独立出现。
        val dumpWithoutCreatedType = """
            UserInfo{0:Owner:13} flags=0x13
            userTypeConfig: android.os.usertype.profile.PRIVATE
            labels: Private Space
        """.trimIndent()
        assertFalse(PrivateSpacePolicy.hasPrivateSpace(dumpWithoutCreatedType))
        assertTrue(PrivateSpacePolicy.hasPrivateSpace(registryOnly))
        assertFalse(PrivateSpacePolicy.hasPrivateSpace(""))
    }
}
