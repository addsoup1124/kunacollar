package com.local.bambi.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MapEnvironmentCacheCodecTest {

    private val response = """{"elements":[{"type":"node","id":1,"lat":27.78,"lon":120.449,"tags":{"shop":"convenience","name":"A"}}]}"""

    @Test
    fun encodeDecode_roundTripsValidEnvelope() {
        val text = MapEnvironmentCacheCodec.encode(EnvironmentLayer.BUILDINGS, 27.78, 120.449, 2000, 1234L, response)
        assertTrue(text.contains("\"schemaVersion\":2"))
        assertTrue(text.contains("OpenStreetMap"))
        val decoded = MapEnvironmentCacheCodec.decode(EnvironmentLayer.BUILDINGS, text)
        assertNotNull(decoded)
        assertEquals(EnvironmentLayer.BUILDINGS, decoded!!.layer)
        assertEquals(1, decoded.queryVersion)
        assertEquals(1234L, decoded.fetchedAtMs)
        assertEquals(response, decoded.responseJson)
    }

    @Test
    fun decode_rejectsWrongLayerOrOldQueryVersionOrBadSchema() {
        val text = MapEnvironmentCacheCodec.encode(EnvironmentLayer.POI_SHOPS_FOOD_HEALTH, 1.0, 2.0, 2000, 10L, response)
        assertNull(MapEnvironmentCacheCodec.decode(EnvironmentLayer.BUILDINGS, text))
        assertNull(MapEnvironmentCacheCodec.decode(EnvironmentLayer.POI_SHOPS_FOOD_HEALTH, text.replace("\"schemaVersion\":2", "\"schemaVersion\":1")))
        assertNull(MapEnvironmentCacheCodec.decode(EnvironmentLayer.POI_SHOPS_FOOD_HEALTH, text.replace("\"queryVersion\":2", "\"queryVersion\":1")))
        assertNull(MapEnvironmentCacheCodec.decode(EnvironmentLayer.POI_SHOPS_FOOD_HEALTH, text.replace("\"queryVersion\":2", "\"queryVersion\":99")))
    }

    @Test
    fun decode_rejectsCorruptOrResponseWithoutElements() {
        assertNull(MapEnvironmentCacheCodec.decode(EnvironmentLayer.BUILDINGS, "{not json"))
        val noElements = MapEnvironmentCacheCodec.encode(EnvironmentLayer.BUILDINGS, 1.0, 2.0, 2000, 1L, """{"remark":"error"}""")
        assertNull(MapEnvironmentCacheCodec.decode(EnvironmentLayer.BUILDINGS, noElements))
        val blank = MapEnvironmentCacheCodec.encode(EnvironmentLayer.BUILDINGS, 1.0, 2.0, 2000, 1L, "")
        assertNull(MapEnvironmentCacheCodec.decode(EnvironmentLayer.BUILDINGS, blank))
    }
}
