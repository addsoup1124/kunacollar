package com.local.bambi.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.security.SecureRandom

/** 本轮安全工具：有界 UTF-8 读取与 6 位密码学随机码。 */
class SecurityGuardsTest {

    @Test
    fun readUtf8Limited_exactlyFourMiB_isAllowed() {
        val limit = SecurityGuards.MAX_MANIFEST_BYTES
        assertEquals(4 * 1024 * 1024, limit)
        val data = ByteArray(limit) { 'a'.code.toByte() }
        val text = SecurityGuards.readUtf8Limited(ByteArrayInputStream(data), limit)
        assertEquals(limit, text?.length)
        assertTrue(text!!.all { it == 'a' })
    }

    @Test
    fun readUtf8Limited_oneByteOverLimit_returnsNull() {
        val limit = SecurityGuards.MAX_MANIFEST_BYTES
        val data = ByteArray(limit + 1) { 'a'.code.toByte() }
        assertNull(SecurityGuards.readUtf8Limited(ByteArrayInputStream(data), limit))
    }

    @Test
    fun readUtf8Limited_smallInputsAndMultibyteUtf8_decodeCorrectly() {
        val text = "{\"name\":\"测试 pack\"}\n"
        val bytes = text.toByteArray(Charsets.UTF_8)
        assertEquals(text, SecurityGuards.readUtf8Limited(ByteArrayInputStream(bytes), bytes.size))
        assertNull(SecurityGuards.readUtf8Limited(ByteArrayInputStream(bytes), bytes.size - 1))
        assertEquals("", SecurityGuards.readUtf8Limited(ByteArrayInputStream(ByteArray(0)), 0))
        assertNull(SecurityGuards.readUtf8Limited(ByteArrayInputStream(byteArrayOf(1)), 0))
    }

    @Test
    fun readUtf8Limited_apiResponseLimitIsFourMiB() {
        assertEquals(4 * 1024 * 1024, SecurityGuards.MAX_API_RESPONSE_BYTES)
        assertEquals(1024, SecurityGuards.MAX_GUARD_BYTES)
    }

    @Test
    fun nextSixDigitCode_usesSecureRandomInclusiveRange() {
        val low = object : SecureRandom() {
            var bound = -1
            override fun nextInt(bound: Int): Int {
                this.bound = bound
                return 0
            }
        }
        assertEquals("100000", SecurityGuards.nextSixDigitCode(low))
        assertEquals(900000, low.bound)

        val high = object : SecureRandom() {
            override fun nextInt(bound: Int): Int = bound - 1
        }
        assertEquals("999999", SecurityGuards.nextSixDigitCode(high))
    }

    @Test
    fun sanitizeFileNameSegment_keepsOnlySafeAsciiAndBoundsLength() {
        assertEquals("imp-safe_1-a", SecurityGuards.sanitizeFileNameSegment("imp-safe_1-a"))
        assertEquals("a_b_c", SecurityGuards.sanitizeFileNameSegment("../a/b:c/"))
        assertEquals("item", SecurityGuards.sanitizeFileNameSegment("../../", fallback = "item"))
        assertEquals(64, SecurityGuards.sanitizeFileNameSegment("a".repeat(100)).length)
    }

    @Test
    fun validateHttpsChatEndpoint_acceptsOnlyCleanHttpsUrls() {
        assertEquals(
            "https://api.example.com/v1/chat/completions",
            SecurityGuards.validateHttpsChatEndpoint(" https://api.example.com/v1/ "),
        )
        assertEquals(
            "https://api.example.com/v1/chat/completions",
            SecurityGuards.validateHttpsChatEndpoint("HTTPS://api.example.com/v1/chat/completions"),
        )
        assertNull(SecurityGuards.validateHttpsChatEndpoint("http://api.example.com/v1"))
        assertNull(SecurityGuards.validateHttpsChatEndpoint("https:///v1"))
        assertNull(SecurityGuards.validateHttpsChatEndpoint("https://user:pass@api.example.com/v1"))
        assertNull(SecurityGuards.validateHttpsChatEndpoint("https://api.example.com/v1?key=1"))
        assertNull(SecurityGuards.validateHttpsChatEndpoint("https://api.example.com/v1#frag"))
        assertNull(SecurityGuards.validateHttpsChatEndpoint(""))
    }

    @Test
    fun detectImageFormat_usesMagicBytesNotFileName() {
        assertEquals(
            SecurityGuards.ImageFormat("jpg", "image/jpeg"),
            SecurityGuards.detectImageFormat(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte())),
        )
        assertEquals(
            SecurityGuards.ImageFormat("png", "image/png"),
            SecurityGuards.detectImageFormat(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)),
        )
        val webp = "RIFF1234WEBP".toByteArray()
        assertEquals(SecurityGuards.ImageFormat("webp", "image/webp"), SecurityGuards.detectImageFormat(webp))
        assertEquals(SecurityGuards.ImageFormat("gif", "image/gif"), SecurityGuards.detectImageFormat("GIF89a".toByteArray()))
        assertNull(SecurityGuards.detectImageFormat("not an image".toByteArray()))
        assertNull(SecurityGuards.detectImageFormat(ByteArray(0)))
    }
}
