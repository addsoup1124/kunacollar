package com.local.bambi.lock

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** LockStore 的会话/事件 JSON 纯解析测试（JVM）。 */
class LockCodecTest {

    @Test
    fun session_nullIsMissing() {
        assertTrue(LockCodec.parseSession(null) is com.local.bambi.data.CourseCodec.Parsed.Missing)
    }

    @Test
    fun session_validObjectIsParsed() {
        val raw = """{"id":7,"startedAt":100,"remainingAtSync":200,"syncedAtElapsed":300,"endAtWall":400,"mode":"LOCK","code":"123456","deviceId":""}"""
        val p = LockCodec.parseSession(raw)
        assertTrue(p is com.local.bambi.data.CourseCodec.Parsed.Ok)
        val s = (p as com.local.bambi.data.CourseCodec.Parsed.Ok).value
        assertEquals(7L, s.id)
        assertEquals(100L, s.startedAt)
        assertEquals(200L, s.remainingAtSync)
        assertEquals(300L, s.syncedAtElapsed)
        assertEquals(400L, s.endAtWall)
        assertEquals("LOCK", s.mode)
        assertEquals("123456", s.code)
        assertNull(s.deviceId) // 空串 → null
    }

    @Test
    fun session_corruptOrMissingRequiredFieldIsCorrupt() {
        assertTrue(LockCodec.parseSession("{bad") is com.local.bambi.data.CourseCodec.Parsed.Corrupt)
        assertTrue(LockCodec.parseSession("{}") is com.local.bambi.data.CourseCodec.Parsed.Corrupt)
        assertTrue(LockCodec.parseSession("[]") is com.local.bambi.data.CourseCodec.Parsed.Corrupt)
    }

    @Test
    fun events_nullIsMissing() {
        assertTrue(LockCodec.parseEvents(null) is com.local.bambi.data.CourseCodec.Parsed.Missing)
    }

    @Test
    fun events_validArraySkipsNonObjects() {
        val raw = """[{"sessionId":7,"at":100,"type":"LOCK","delta":0,"note":"hi"}, 5]"""
        val p = LockCodec.parseEvents(raw)
        assertTrue(p is com.local.bambi.data.CourseCodec.Parsed.Ok)
        val list = (p as com.local.bambi.data.CourseCodec.Parsed.Ok).value
        assertEquals(1, list.size)
        assertEquals(7L, list[0].sessionId)
        assertEquals(100L, list[0].at)
        assertEquals("LOCK", list[0].type)
        assertEquals("hi", list[0].note)
    }

    @Test
    fun events_emptyArrayIsOk() {
        val p = LockCodec.parseEvents("[]")
        assertTrue(p is com.local.bambi.data.CourseCodec.Parsed.Ok)
        assertTrue((p as com.local.bambi.data.CourseCodec.Parsed.Ok).value.isEmpty())
    }

    @Test
    fun events_corruptOrWrongShapeIsCorrupt() {
        assertTrue(LockCodec.parseEvents("{bad") is com.local.bambi.data.CourseCodec.Parsed.Corrupt)
        assertTrue(LockCodec.parseEvents("{}") is com.local.bambi.data.CourseCodec.Parsed.Corrupt)
        assertTrue(LockCodec.parseEvents("") is com.local.bambi.data.CourseCodec.Parsed.Corrupt)
    }
}
