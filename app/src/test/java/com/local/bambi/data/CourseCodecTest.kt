package com.local.bambi.data

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 课程进度 JSON 的纯编解码测试（JVM，不需要 Android）。 */
class CourseCodecTest {

    @Test
    fun parseObject_missingKeyIsNotCorrupt() {
        assertTrue(CourseCodec.parseObject(null) is CourseCodec.Parsed.Missing)
    }

    @Test
    fun parseObject_validJsonRoundTrips() {
        val parsed = CourseCodec.parseObject("""{"1:2":{"at":1700000000000,"auto":true}}""")
        assertTrue(parsed is CourseCodec.Parsed.Ok)
        val o = (parsed as CourseCodec.Parsed.Ok).value
        assertEquals(1700000000000L, o.getJSONObject("1:2").getLong("at"))
        assertEquals(true, o.getJSONObject("1:2").getBoolean("auto"))
    }

    @Test
    fun parseObject_emptyObjectIsOk() {
        val parsed = CourseCodec.parseObject("{}")
        assertTrue(parsed is CourseCodec.Parsed.Ok)
        assertEquals(0, (parsed as CourseCodec.Parsed.Ok).value.length())
    }

    @Test
    fun parseObject_corruptReturnsCorruptNotMissing() {
        assertTrue(CourseCodec.parseObject("{not json") is CourseCodec.Parsed.Corrupt)
        assertTrue(CourseCodec.parseObject("") is CourseCodec.Parsed.Corrupt)
        assertTrue(CourseCodec.parseObject("[]") is CourseCodec.Parsed.Corrupt)
    }

    @Test
    fun parseArray_missingKeyIsNotCorrupt() {
        assertTrue(CourseCodec.parseArray(null) is CourseCodec.Parsed.Missing)
    }

    @Test
    fun parseArray_validJsonRoundTrips() {
        val parsed = CourseCodec.parseArray("""[{"round":1,"day":2,"epochDay":20810,"at":123,"auto":true}]""")
        assertTrue(parsed is CourseCodec.Parsed.Ok)
        val a = (parsed as CourseCodec.Parsed.Ok).value as JSONArray
        assertEquals(1, a.length())
        val o = a.getJSONObject(0)
        assertEquals(1, o.getInt("round"))
        assertEquals(2, o.getInt("day"))
        assertEquals(20810L, o.getLong("epochDay"))
    }

    @Test
    fun parseArray_emptyArrayIsOk() {
        val parsed = CourseCodec.parseArray("[]")
        assertTrue(parsed is CourseCodec.Parsed.Ok)
        assertEquals(0, (parsed as CourseCodec.Parsed.Ok).value.length())
    }

    @Test
    fun parseArray_corruptReturnsCorruptNotMissing() {
        assertTrue(CourseCodec.parseArray("{not array") is CourseCodec.Parsed.Corrupt)
        assertTrue(CourseCodec.parseArray("") is CourseCodec.Parsed.Corrupt)
        assertTrue(CourseCodec.parseArray("{}") is CourseCodec.Parsed.Corrupt)
    }

    @Test
    fun validDocumentStillSerializes() {
        // 确认测试用的 org.json 真能正常序列化（避免 returnDefaultValues 之类掩盖问题）
        val o = JSONObject().put("x", 1)
        assertEquals("{\"x\":1}", o.toString())
    }
}
