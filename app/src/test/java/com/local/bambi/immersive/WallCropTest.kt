package com.local.bambi.immersive

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WallCropTest {

    @Test
    fun parsesFocusFitCropAndRoundTrips() {
        val o = JSONObject()
            .put("focusX", 0.7)
            .put("focusY", 0.2)
            .put("fit", "contain")
            .put("crop", JSONArray(listOf(0.1, 0.05, 0.9, 0.95)))
        val c = WallCrop.parse(o)!!
        assertEquals(0.7f, c.focusX, 0.0001f)
        assertEquals(0.2f, c.focusY, 0.0001f)
        assertEquals(WallCrop.FIT_CONTAIN, c.fit)
        assertEquals(listOf(0.1f, 0.05f, 0.9f, 0.95f), c.crop)
        val back = WallCrop.parse(c.toJson())!!
        assertEquals(c.focusX, back.focusX, 0.0001f)
        assertEquals(c.fit, back.fit)
        assertEquals(c.crop, back.crop)
    }

    @Test
    fun emptyOrMissingObjectIsNull() {
        assertNull(WallCrop.parse(null))
        assertNull(WallCrop.parse(JSONObject()))
    }

    @Test
    fun outOfRangeFocusClampsAndUnknownFitFallsBackCover() {
        val c = WallCrop.parse(JSONObject().put("focusX", 9.0).put("focusY", -2.0).put("fit", "stretch"))!!
        assertEquals(1f, c.focusX, 0.0001f)
        assertEquals(0f, c.focusY, 0.0001f)
        assertEquals(WallCrop.FIT_COVER, c.fit)
    }

    @Test
    fun invalidCropIsIgnored() {
        val c = WallCrop.parse(JSONObject().put("crop", JSONArray(listOf(0.9, 0.1, 0.2, 0.8))))!!
        assertNull(c.crop)
        val c2 = WallCrop.parse(JSONObject().put("crop", JSONArray(listOf(0.1, 0.2))))!!
        assertNull(c2.crop)
    }
}
