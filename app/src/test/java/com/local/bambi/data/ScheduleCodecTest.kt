package com.local.bambi.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 提醒时间表 JSON 纯解析测试（JVM）。 */
class ScheduleCodecTest {

    @Test
    fun nullIsMissing() {
        assertTrue(ScheduleCodec.parse(null) is CourseCodec.Parsed.Missing)
    }

    @Test
    fun emptyArrayIsOk() {
        val p = ScheduleCodec.parse("[]")
        assertTrue(p is CourseCodec.Parsed.Ok)
        assertTrue((p as CourseCodec.Parsed.Ok).value.isEmpty())
    }

    @Test
    fun validArrayIsParsed() {
        val raw = """[{"id":1,"hour":22,"minute":30,"enabled":false,"mask":31},{"id":2,"hour":7,"minute":5}]"""
        val p = ScheduleCodec.parse(raw)
        assertTrue(p is CourseCodec.Parsed.Ok)
        val list = (p as CourseCodec.Parsed.Ok).value
        assertEquals(2, list.size)
        assertEquals(1L, list[0].id)
        assertEquals(22, list[0].hour)
        assertEquals(30, list[0].minute)
        assertEquals(false, list[0].enabled)
        assertEquals(31, list[0].weekdaysMask)
        assertEquals(2L, list[1].id)
        assertEquals(7, list[1].hour)
        assertEquals(true, list[1].enabled) // 缺省 true
        assertEquals(0b1111111, list[1].weekdaysMask) // 缺省每天
    }

    @Test
    fun malformedJsonIsCorrupt() {
        assertTrue(ScheduleCodec.parse("{not json") is CourseCodec.Parsed.Corrupt)
        assertTrue(ScheduleCodec.parse("") is CourseCodec.Parsed.Corrupt)
    }

    @Test
    fun wrongShapeOrNonObjectItemIsCorrupt() {
        assertTrue(ScheduleCodec.parse("{}") is CourseCodec.Parsed.Corrupt)
        assertTrue(ScheduleCodec.parse("[1]") is CourseCodec.Parsed.Corrupt)
        assertTrue(ScheduleCodec.parse("[not-json]") is CourseCodec.Parsed.Corrupt)
    }
}
