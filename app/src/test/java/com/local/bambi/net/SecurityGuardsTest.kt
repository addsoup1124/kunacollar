package com.local.bambi.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.security.SecureRandom

class SecurityGuardsTest {

    @Test
    fun readUtf8Limited_readsWithinAndExactLimit() {
        val sample = "hello 你好"
        val bytes = sample.toByteArray(Charsets.UTF_8)
        assertEquals(sample, SecurityGuards.readUtf8Limited(ByteArrayInputStream(bytes), bytes.size))
        assertEquals(sample, SecurityGuards.readUtf8Limited(ByteArrayInputStream(bytes), bytes.size + 10))
        assertEquals("", SecurityGuards.readUtf8Limited(ByteArrayInputStream(ByteArray(0)), 0))
    }

    @Test
    fun readUtf8Limited_rejectsOversizedInput() {
        val bytes = ByteArray(1025) { 'a'.code.toByte() }
        assertNull(SecurityGuards.readUtf8Limited(ByteArrayInputStream(bytes), 1024))
    }

    @Test
    fun validateHttpsChatEndpoint_acceptsValidHttpsAndAppendsPath() {
        assertEquals(
            "https://api.example.com/v1/chat/completions",
            SecurityGuards.validateHttpsChatEndpoint("https://api.example.com/v1"),
        )
        assertEquals(
            "https://api.example.com/v1/chat/completions",
            SecurityGuards.validateHttpsChatEndpoint("  https://api.example.com/v1/  "),
        )
        assertEquals(
            "https://api.example.com/custom/chat/completions",
            SecurityGuards.validateHttpsChatEndpoint("https://api.example.com/custom/chat/completions"),
        )
    }

    @Test
    fun validateHttpsChatEndpoint_rejectsInsecureOrMalformedUrls() {
        assertNull(SecurityGuards.validateHttpsChatEndpoint(""))
        assertNull(SecurityGuards.validateHttpsChatEndpoint("http://api.example.com/v1"))
        assertNull(SecurityGuards.validateHttpsChatEndpoint("file:///etc/passwd"))
        assertNull(SecurityGuards.validateHttpsChatEndpoint("https://user:pass@api.example.com/v1"))
        assertNull(SecurityGuards.validateHttpsChatEndpoint("https:///v1"))
        assertNull(SecurityGuards.validateHttpsChatEndpoint("not a url"))
    }

    @Test
    fun sanitizeFileNameSegment_stripsPathSeparatorsAndTraversal() {
        assertEquals("plan_20day", SecurityGuards.sanitizeFileNameSegment("plan/20day"))
        assertEquals("etc_passwd", SecurityGuards.sanitizeFileNameSegment("../../etc/passwd"))
        assertEquals("fallback", SecurityGuards.sanitizeFileNameSegment("///...", "fallback"))
        assertTrue(SecurityGuards.sanitizeFileNameSegment("a".repeat(200)).length <= 64)
    }

    @Test
    fun nextSixDigitCode_alwaysSixDigitsInRange() {
        val rnd = SecureRandom()
        repeat(100) {
            val code = SecurityGuards.nextSixDigitCode(rnd)
            assertEquals(6, code.length)
            val n = code.toInt()
            assertTrue(n in 100000..999999)
        }
    }
}
