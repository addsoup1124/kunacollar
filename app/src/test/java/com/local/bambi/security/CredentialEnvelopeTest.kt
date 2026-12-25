package com.local.bambi.security

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Keystore 密文信封格式的纯 JVM 测试（不依赖 AndroidKeyStore）。 */
class CredentialEnvelopeTest {

    @Test
    fun sealAndParse_roundTripsExactIvAndCiphertext() {
        val iv = ByteArray(12) { it.toByte() }
        val ct = ByteArray(37) { (it * 7 + 3).toByte() }
        val sealed = CredentialEnvelope.seal(iv, ct)
        assertEquals(true, sealed.startsWith("v1:"))
        val parsed = CredentialEnvelope.parse(sealed)
        assertArrayEquals(iv, parsed!!.first)
        assertArrayEquals(ct, parsed.second)
    }

    @Test
    fun seal_rejectsBadIvOrEmptyCiphertext() {
        var threw = false
        try {
            CredentialEnvelope.seal(ByteArray(11), byteArrayOf(1))
        } catch (e: IllegalArgumentException) {
            threw = true
        }
        assertEquals(true, threw)
        threw = false
        try {
            CredentialEnvelope.seal(ByteArray(12), ByteArray(0))
        } catch (e: IllegalArgumentException) {
            threw = true
        }
        assertEquals(true, threw)
    }

    @Test
    fun parse_rejectsWrongVersionMalformedBase64ShortIvAndEmptyCiphertext() {
        val iv = ByteArray(12) { 1 }
        val good = CredentialEnvelope.seal(iv, byteArrayOf(1, 2, 3))
        assertNull(CredentialEnvelope.parse(good.replaceFirst("v1:", "v2:")))
        assertNull(CredentialEnvelope.parse("v1:not*base64:AAAA"))
        assertNull(CredentialEnvelope.parse("v1:@@@@:AAAA"))
        assertNull(CredentialEnvelope.parse("v1:" + CredentialEnvelope.seal(ByteArray(12), byteArrayOf(1)).split(":")[1] + ":"))
        assertNull(CredentialEnvelope.parse("v1:AAAA:AAAA"))
        assertNull(CredentialEnvelope.parse(""))
    }
}
