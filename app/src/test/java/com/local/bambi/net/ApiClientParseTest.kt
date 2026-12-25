package com.local.bambi.net

import org.junit.Assert.assertEquals
import org.junit.Test

class ApiClientParseTest {

    private val parseContentMethod = ApiClient::class.java.getDeclaredMethod(
        "parseContent",
        String::class.java,
    ).apply { isAccessible = true }

    private val serverMessageMethod = ApiClient::class.java.getDeclaredMethod(
        "serverMessage",
        String::class.java,
    ).apply { isAccessible = true }

    @Test
    fun parseContent_supportsStringAndArrayContent() {
        val strResp = """{"choices":[{"message":{"content":"hello world"}}]}"""
        assertEquals("hello world", parseContentMethod.invoke(ApiClient, strResp))

        val arrResp = """{"choices":[{"message":{"content":[{"type":"text","text":"part1-"},{"type":"text","text":"part2"}]}}]}"""
        assertEquals("part1-part2", parseContentMethod.invoke(ApiClient, arrResp))
    }

    @Test
    fun serverMessage_extractsNestedAndTopLevelMessageOrTruncatesRaw() {
        val nested = """{"error":{"message":"invalid key"}}"""
        assertEquals("invalid key", serverMessageMethod.invoke(ApiClient, nested))

        val top = """{"message":"rate limited"}"""
        assertEquals("rate limited", serverMessageMethod.invoke(ApiClient, top))

        val longRaw = "x".repeat(500)
        assertEquals(300, (serverMessageMethod.invoke(ApiClient, longRaw) as String).length)
    }
}
