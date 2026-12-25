package com.local.bambi.map

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.Locale
import java.util.zip.GZIPOutputStream

class MapLogicTest {

    @Test
    fun keyOfAndParseKey_workUnderCommaDecimalLocale() {
        val prev = Locale.getDefault()
        try {
            Locale.setDefault(Locale.GERMANY)
            val key = MapStore.keyOf(-33.8688, 151.2093, 12000)
            assertEquals("m33.8688_151.2093_r12000.json", key)
            val parsed = MapStore.parseKey(key)
            assertNotNull(parsed)
            assertEquals(-33.8688, parsed!!.first, 0.0001)
            assertEquals(151.2093, parsed.second, 0.0001)
            assertEquals(12000, parsed.third)
        } finally {
            Locale.setDefault(prev)
        }
    }

    @Test
    fun parseKey_rejectsInvalidNames() {
        assertNull(MapStore.parseKey("bad.json"))
        assertNull(MapStore.parseKey("31,2304_121,4737_r12000.json"))
        assertNull(MapStore.parseKey("31.2304_121.4737_r0.json"))
    }

    @Test
    fun isValidCoord_checksBoundsAndFinite() {
        assertTrue(MapFetcher.isValidCoord(31.23, 121.47))
        assertTrue(MapFetcher.isValidCoord(-90.0, -180.0))
        assertFalse(MapFetcher.isValidCoord(91.0, 0.0))
        assertFalse(MapFetcher.isValidCoord(0.0, 181.0))
        assertFalse(MapFetcher.isValidCoord(Double.NaN, 0.0))
        assertFalse(MapFetcher.isValidCoord(0.0, Double.POSITIVE_INFINITY))
    }

    @Test
    fun readUtf8Limited_rejectsOversizedPayload() {
        val ok = ByteArrayInputStream("abc".toByteArray(Charsets.UTF_8))
        assertEquals("abc", MapFetcher.readUtf8Limited(ok, 3))
        val over = ByteArrayInputStream("abcd".toByteArray(Charsets.UTF_8))
        assertNull(MapFetcher.readUtf8Limited(over, 3))
    }

    @Test
    fun compact_separatesWaterwaysFromWaterPolygons() {
        val raw = """
            {
              "elements": [
                {
                  "type": "way",
                  "tags": { "waterway": "river" },
                  "geometry": [
                    { "lat": 31.20, "lon": 121.40 },
                    { "lat": 31.21, "lon": 121.41 }
                  ]
                },
                {
                  "type": "way",
                  "tags": { "natural": "water" },
                  "geometry": [
                    { "lat": 31.20, "lon": 121.40 },
                    { "lat": 31.20, "lon": 121.41 },
                    { "lat": 31.21, "lon": 121.41 }
                  ]
                }
              ]
            }
        """.trimIndent()
        val packed = MapFetcher.compact(raw, 31.20, 121.40, 12000)
        val json = JSONObject(packed)
        assertEquals(1, json.getJSONArray("water").length())
        assertEquals(1, json.getJSONArray("waterways").length())

        val map = RealMap.parse(packed)
        assertEquals(1, map.water.size)
        assertEquals(1, map.waterways.size)
        assertEquals(2, map.waterways[0].size)
    }

    @Test(expected = IllegalStateException::class)
    fun compact_rejectsRemarkWithEmptyElements() {
        val raw = """{"elements":[],"remark":"runtime error: Query timed out"}"""
        MapFetcher.compact(raw, 31.20, 121.40, 12000)
    }

    @Test(expected = IllegalStateException::class)
    fun compact_rejectsCompletelyEmptyMap() {
        val raw = """{"elements":[]}"""
        MapFetcher.compact(raw, 31.20, 121.40, 12000)
    }

    @Test
    fun realMapParse_supportsLegacyCacheWithoutWaterways() {
        val legacy = """
            {
              "center": [31.20, 121.40],
              "radiusM": 12000,
              "roads": [
                { "w": 8, "l": 3, "p": [[31.20, 121.40], [31.21, 121.41]] }
              ],
              "water": [],
              "green": []
            }
        """.trimIndent()
        val map = RealMap.parse(legacy)
        assertEquals(1, map.roads.size)
        assertTrue(map.waterways.isEmpty())
    }

    @Test
    fun buildQuery_containsCoordsRadiusAndRequiredLayers() {
        val q = MapFetcher.buildQuery(31.23, 121.47, 5000)
        assertTrue(q.contains("around:5000,31.23,121.47"))
        assertTrue(q.contains("way[\"highway\""))
        assertTrue(q.contains("way[\"waterway\"]"))
        assertTrue(q.contains("way[\"natural\"=\"water\"]"))
        assertTrue(q.contains("out geom qt;"))
        assertFalse(q.contains("footway"))

        val full = MapFetcher.buildQuery(31.23, 121.47, 2500, light = false)
        assertTrue(full.contains("around:2500,31.23,121.47"))
        assertTrue(full.contains("footway"))
        assertTrue(full.contains("residential"))
    }

    @Test
    fun compact_mapsRoadsAndGreenAndIgnoresUnknownHighwayOrNodes() {
        val raw = """
            {
              "elements": [
                { "type": "node", "lat": 31.20, "lon": 121.40 },
                {
                  "type": "way",
                  "tags": { "highway": "primary" },
                  "geometry": [
                    { "lat": 31.20, "lon": 121.40 },
                    { "lat": 31.201, "lon": 121.401 }
                  ]
                },
                {
                  "type": "way",
                  "tags": { "highway": "unknown_road_type" },
                  "geometry": [
                    { "lat": 31.20, "lon": 121.40 },
                    { "lat": 31.202, "lon": 121.402 }
                  ]
                },
                {
                  "type": "way",
                  "tags": { "leisure": "park" },
                  "geometry": [
                    { "lat": 31.20, "lon": 121.40 },
                    { "lat": 31.20, "lon": 121.41 },
                    { "lat": 31.21, "lon": 121.41 }
                  ]
                }
              ]
            }
        """.trimIndent()
        val map = RealMap.parse(MapFetcher.compact(raw, 31.20, 121.40, 12000))
        assertEquals(1, map.roads.size)
        assertEquals(1, map.roads[0].layer)
        assertEquals(18f, map.roads[0].widthM, 0.01f)
        assertEquals(1, map.green.size)
        assertTrue(map.water.isEmpty())
        assertTrue(map.waterways.isEmpty())
    }

    @Test
    fun project_mapsEastNorthMetersCorrectly() {
        val map = RealMap(
            centerLat = 0.0,
            centerLon = 0.0,
            radiusM = 12000f,
            attribution = "test",
            roads = emptyList(),
            water = emptyList(),
            green = emptyList(),
        )
        val east = map.project(0.0, 0.01)
        val north = map.project(0.01, 0.0)
        assertEquals(1113.2f, east.x, 1.0f)
        assertEquals(0f, east.y, 0.1f)
        assertEquals(0f, north.x, 0.1f)
        assertEquals(1113.2f, north.y, 1.0f)
    }

    @Test
    fun haversine_returnsZeroForSamePointAndApproxDegreeDistance() {
        val m = MapStore::class.java.getDeclaredMethod(
            "haversine",
            Double::class.javaPrimitiveType,
            Double::class.javaPrimitiveType,
            Double::class.javaPrimitiveType,
            Double::class.javaPrimitiveType,
        ).apply { isAccessible = true }
        val same = m.invoke(MapStore, 31.2, 121.4, 31.2, 121.4) as Double
        val oneDegLat = m.invoke(MapStore, 0.0, 0.0, 1.0, 0.0) as Double
        assertEquals(0.0, same, 0.01)
        assertEquals(111_195.0, oneDegLat, 300.0)
    }

    @Test
    fun openDecodedStream_decodesGzipAndEnforcesBound() {
        val payload = "{\"elements\":[]}".repeat(200)
        val compressed = ByteArrayOutputStream().use { bos ->
            GZIPOutputStream(bos).use { it.write(payload.toByteArray(Charsets.UTF_8)) }
            bos.toByteArray()
        }
        val ok = MapFetcher.openDecodedStream(ByteArrayInputStream(compressed), "gzip").use {
            MapFetcher.readUtf8Limited(it, payload.length + 16)
        }
        assertEquals(payload, ok)

        // 模拟高压缩比 gzip 炸弹：解压后超过上限必须立刻返回 null
        val rejected = MapFetcher.openDecodedStream(ByteArrayInputStream(compressed), "gzip").use {
            MapFetcher.readUtf8Limited(it, 64)
        }
        assertNull(rejected)

        // 非 gzip 内容原样透传
        val plain = MapFetcher.openDecodedStream(ByteArrayInputStream("ok".toByteArray()), null).use {
            MapFetcher.readUtf8Limited(it, 16)
        }
        assertEquals("ok", plain)
    }
}
