package com.local.bambi.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * ApiClient 响应体 4 MiB 上限：走真实的 executeChat 路径（成功响应流 / 错误响应流），
 * 覆盖恰好 4 MiB 允许、超出报错、流关闭、连接断开与请求构造未被本轮改动破坏。
 */
class ApiClientBoundsTest {

    private class TrackingInputStream(data: ByteArray) : ByteArrayInputStream(data) {
        var closed = false
        override fun close() {
            closed = true
            super.close()
        }
    }

    private class TrackingOutputStream : ByteArrayOutputStream() {
        var closed = false
        override fun close() {
            closed = true
            super.close()
        }
    }

    private class FakeHttpConnection(url: URL) : HttpURLConnection(url) {
        var code: Int = 200
        var successBody: TrackingInputStream? = null
        var errorBody: TrackingInputStream? = null
        val requestOut = TrackingOutputStream()
        val headers = LinkedHashMap<String, String>()
        private var methodValue = "GET"
        var followRedirectsValue: Boolean? = null
        var disconnected = false
        var inputOpened = false
        var errorOpened = false

        override fun disconnect() {
            disconnected = true
        }

        override fun usingProxy(): Boolean = false

        override fun connect() = Unit

        override fun getResponseCode(): Int = code

        override fun getInputStream(): InputStream {
            inputOpened = true
            return successBody ?: throw java.io.IOException("no success stream")
        }

        override fun getErrorStream(): InputStream? {
            errorOpened = true
            return errorBody
        }

        override fun getOutputStream(): OutputStream = requestOut

        override fun setRequestMethod(method: String) {
            methodValue = method
        }

        override fun getRequestMethod(): String = methodValue

        override fun setRequestProperty(key: String, value: String) {
            headers[key] = value
        }

        override fun getRequestProperty(key: String): String? = headers[key]

        override fun setInstanceFollowRedirects(follow: Boolean) {
            followRedirectsValue = follow
        }

        override fun getInstanceFollowRedirects(): Boolean = followRedirectsValue ?: true
    }

    private fun jsonResponse(content: String): String =
        "{\"choices\":[{\"message\":{\"content\":\"$content\"}}]}"

    private fun call(
        conn: FakeHttpConnection,
        tooLargeMessage: (Int) -> String = { code -> "too-large-$code" },
        redirectMessage: (Int) -> String = { code -> "redirect-$code" },
    ): String = ApiClient.executeChat(
        url = "https://example.invalid/v1/chat/completions",
        key = "test-key",
        body = "{\"model\":\"test\",\"messages\":[]}",
        timeoutMs = 12345,
        openConnection = { conn },
        tooLargeMessage = tooLargeMessage,
        redirectMessage = redirectMessage,
    )

    @Test
    fun successResponse_smallJson_returnsContentClosesStreamsAndBuildsRequest() {
        val conn = FakeHttpConnection(URL("https://example.invalid/v1/chat/completions")).apply {
            code = 200
            successBody = TrackingInputStream(jsonResponse("hello").toByteArray(Charsets.UTF_8))
            errorBody = TrackingInputStream("unused".toByteArray())
        }
        val text = call(conn)
        assertEquals("hello", text)
        assertTrue(conn.inputOpened)
        assertTrue(conn.successBody!!.closed)
        assertFalse(conn.errorOpened)
        assertFalse(conn.errorBody!!.closed)
        assertTrue(conn.requestOut.closed)
        assertEquals("{\"model\":\"test\",\"messages\":[]}", conn.requestOut.toString(Charsets.UTF_8.name()))
        assertEquals("POST", conn.requestMethod)
        assertEquals(12345, conn.connectTimeout)
        assertEquals(12345, conn.readTimeout)
        assertTrue(conn.doOutput)
        assertEquals("application/json; charset=utf-8", conn.getRequestProperty("Content-Type"))
        assertEquals("Bearer test-key", conn.getRequestProperty("Authorization"))
        assertEquals(false, conn.followRedirectsValue)
        assertTrue(conn.disconnected)
    }

    @Test
    fun successResponse_exactlyFourMiB_isAllowed() {
        val limit = SecurityGuards.MAX_API_RESPONSE_BYTES
        val prefix = "{\"choices\":[{\"message\":{\"content\":\""
        val suffix = "\"}}]}"
        val payloadLen = limit - prefix.toByteArray(Charsets.UTF_8).size - suffix.toByteArray(Charsets.UTF_8).size
        val json = prefix + "a".repeat(payloadLen) + suffix
        assertEquals(limit, json.toByteArray(Charsets.UTF_8).size)

        val conn = FakeHttpConnection(URL("https://example.invalid/v1/chat/completions")).apply {
            code = 200
            successBody = TrackingInputStream(json.toByteArray(Charsets.UTF_8))
        }
        val content = call(conn)
        assertEquals(payloadLen, content.length)
        assertTrue(conn.successBody!!.closed)
        assertTrue(conn.disconnected)
    }

    @Test
    fun successResponse_overFourMiB_throwsApiErrorAndClosesStream() {
        val conn = FakeHttpConnection(URL("https://example.invalid/v1/chat/completions")).apply {
            code = 200
            successBody = TrackingInputStream(ByteArray(SecurityGuards.MAX_API_RESPONSE_BYTES + 1) { 'a'.code.toByte() })
        }
        try {
            call(conn)
            fail("expected ApiError for oversized success response")
        } catch (e: ApiClient.ApiError) {
            assertEquals("too-large-200", e.message)
        }
        assertTrue(conn.successBody!!.closed)
        assertFalse(conn.errorOpened)
        assertTrue(conn.requestOut.closed)
        assertTrue(conn.disconnected)
    }

    @Test
    fun errorResponse_smallJson_throwsServerMessageUsesErrorStreamAndClosesIt() {
        val conn = FakeHttpConnection(URL("https://example.invalid/v1/chat/completions")).apply {
            code = 400
            successBody = TrackingInputStream(jsonResponse("never").toByteArray())
            errorBody = TrackingInputStream("{\"error\":{\"message\":\"bad request\"}}".toByteArray(Charsets.UTF_8))
        }
        try {
            call(conn)
            fail("expected ApiError for HTTP 400")
        } catch (e: ApiClient.ApiError) {
            assertEquals("HTTP 400：bad request", e.message)
        }
        assertFalse(conn.inputOpened)
        assertFalse(conn.successBody!!.closed)
        assertTrue(conn.errorOpened)
        assertTrue(conn.errorBody!!.closed)
        assertTrue(conn.requestOut.closed)
        assertTrue(conn.disconnected)
    }

    @Test
    fun errorResponse_overFourMiB_throwsApiErrorAndClosesErrorStream() {
        val conn = FakeHttpConnection(URL("https://example.invalid/v1/chat/completions")).apply {
            code = 502
            successBody = TrackingInputStream(jsonResponse("never").toByteArray())
            errorBody = TrackingInputStream(ByteArray(SecurityGuards.MAX_API_RESPONSE_BYTES + 1) { 'e'.code.toByte() })
        }
        try {
            call(conn)
            fail("expected ApiError for oversized error response")
        } catch (e: ApiClient.ApiError) {
            assertNotNull(e.message)
            assertEquals("too-large-502", e.message)
        }
        assertFalse(conn.inputOpened)
        assertTrue(conn.errorOpened)
        assertTrue(conn.errorBody!!.closed)
        assertTrue(conn.requestOut.closed)
        assertTrue(conn.disconnected)
    }

    @Test
    fun redirectResponse_3xxIsRejectedWithoutFollowingOrReadingBody() {
        for (code in listOf(301, 302, 303, 307, 308)) {
            val conn = FakeHttpConnection(URL("https://example.invalid/v1/chat/completions")).apply {
                this.code = code
                successBody = TrackingInputStream("<html>redirect body</html>".toByteArray())
                errorBody = TrackingInputStream("error redirect body".toByteArray())
            }
            try {
                call(conn)
                fail("expected ApiError for HTTP $code")
            } catch (e: ApiClient.ApiError) {
                assertEquals("redirect-$code", e.message)
            }
            assertEquals(false, conn.followRedirectsValue)
            assertFalse("3xx 不应读取成功流", conn.inputOpened)
            assertFalse("3xx 不应读取错误流", conn.errorOpened)
            assertFalse(conn.successBody!!.closed)
            assertFalse(conn.errorBody!!.closed)
            assertTrue(conn.requestOut.closed)
            assertTrue(conn.disconnected)
        }
    }

}
