package com.local.bambi.lock

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

class LockVerifyAndPhotoTimeTest {

    @Test
    fun parseVerdict_handlesBooleanTrueStringTrueUncertainAndFalse() {
        val v1 = LockVerify.parseVerdict("""{"wearing": true, "reason": "清晰可见"}""")
        assertTrue(v1.ok)
        assertFalse(v1.uncertain)
        assertEquals("清晰可见", v1.reason)

        val v2 = LockVerify.parseVerdict("""```json\n{"wearing": "true", "reason": "ok"}\n```""")
        assertTrue(v2.ok)
        assertFalse(v2.uncertain)

        val v3 = LockVerify.parseVerdict("""{"wearing": "uncertain", "reason": "光线暗"}""")
        assertFalse(v3.ok)
        assertTrue(v3.uncertain)
        assertEquals("光线暗", v3.reason)

        val v4 = LockVerify.parseVerdict("""{"wearing": false, "reason": "未佩戴"}""")
        assertFalse(v4.ok)
        assertFalse(v4.uncertain)
        assertEquals("未佩戴", v4.reason)
    }

    @Test
    fun parseVerdict_extractsJsonWithSurroundingText() {
        val raw = """判定如下：{"wearing": true, "reason": "锁定正常"} 完毕。"""
        val v = LockVerify.parseVerdict(raw)
        assertTrue(v.ok)
        assertEquals("锁定正常", v.reason)
    }

    @Test
    fun parseExifDate_respectsOffsetAndRejectsInvalidInput() {
        val method = PhotoTime::class.java.getDeclaredMethod(
            "parseExifDate",
            String::class.java,
            String::class.java,
        ).apply { isAccessible = true }

        val msUtc = method.invoke(PhotoTime, "2026:12:25 10:00:00", "+00:00") as Long?
        val msPlus8 = method.invoke(PhotoTime, "2026:12:25 18:00:00", "+08:00") as Long?
        assertNotNull(msUtc)
        assertEquals(msUtc, msPlus8)
        assertEquals(
            "2026-12-25T10:00:00Z",
            DateTimeFormatter.ISO_INSTANT.format(Instant.ofEpochMilli(msUtc!!).atOffset(ZoneOffset.UTC)),
        )

        val msNoOffset = method.invoke(PhotoTime, "2026:12:25 10:00:00", null) as Long?
        assertNotNull(msNoOffset)

        assertNull(method.invoke(PhotoTime, "2026:13:99 99:00:00", "+08:00"))
        assertNull(method.invoke(PhotoTime, "not-a-date", null))
    }
}
