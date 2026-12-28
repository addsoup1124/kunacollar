package com.local.bambi.map

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 底层闭环：Overpass JSON → 清洗 → v2 codec → parser → PoiMatcher/PlaceRef → 展示语义。 */
class MapEnvironmentPipelineTest {

    private val lat = 27.7800
    private val lon = 120.4495

    private fun rawOverpass(): String {
        val elements = JSONArray()
        elements.put(JSONObject()
            .put("type", "node").put("id", 2001).put("lat", lat + 0.00005).put("lon", lon + 0.00008)
            .put("version", 2).put("timestamp", "2026-12-21T08:00:00Z").put("uid", 888).put("user", "contributor")
            .put("tags", JSONObject().put("shop", "supermarket").put("name", "社区超市").put("brand", "测试超市")))
        elements.put(JSONObject()
            .put("type", "node").put("id", 2002).put("lat", lat + 0.0030).put("lon", lon + 0.0030)
            .put("version", 1).put("timestamp", "2026-12-21T08:00:00Z")
            .put("tags", JSONObject().put("shop", "convenience").put("name", "远处便利店")))
        elements.put(JSONObject()
            .put("type", "node").put("id", 2003).put("lat", lat - 0.00012).put("lon", lon - 0.00010)
            .put("version", 1).put("timestamp", "2026-12-21T08:00:00Z")
            .put("tags", JSONObject().put("amenity", "cafe").put("name", "街角咖啡")))
        return JSONObject().put("elements", elements).toString()
    }

    @Test
    fun overpassThroughSanitizedCacheCodecParserAndMatcher_closesLoop() {
        val raw = rawOverpass()
        val sanitized = MapEnvironmentFetcher.sanitizeOverpassJson(raw)
        assertFalse(sanitized.contains("\"uid\""))
        assertFalse(sanitized.contains("contributor"))
        val envelope = MapEnvironmentCacheCodec.encode(EnvironmentLayer.POI_SHOPS_FOOD_HEALTH, lat, lon, 2000, 555L, sanitized)
        val decoded = MapEnvironmentCacheCodec.decode(EnvironmentLayer.POI_SHOPS_FOOD_HEALTH, envelope)
        assertNotNull(decoded)
        val parsed = MapEnvironmentParser.parse(decoded!!.responseJson, decoded.fetchedAtMs)
        assertEquals(3, parsed.pois.size)

        val registry = PlaceRefRegistry()
        val match = PoiMatcher.match(
            places = parsed.pois,
            registry = registry,
            requestedCategories = setOf(PoiCategory.SUPERMARKET, PoiCategory.CONVENIENCE, PoiCategory.CAFE),
            area = GeoArea.Circle(GeoPoint(lat, lon), 500.0),
            location = LocationSample(GeoPoint(lat, lon), 15.0),
            displayMode = PoiDisplayMode.ICON_ONLY,
        )
        // 500m 内只有 社区超市 + 街角咖啡；远处便利店约 450m 也在范围内，具体按距离断言。
        assertEquals(3, match.candidates.size)
        assertTrue(match.candidates.all { it.label == null })
        assertTrue(match.candidates.all { it.placeRef.length >= 32 })
        assertTrue(match.candidates.none { it.placeRef.contains("2001") || it.placeRef.contains("2002") })
        assertTrue(match.candidates.all { it.distanceM != null && it.distanceM!! > 0.0 })
        val names = match.candidates.map { c -> registry.resolve(c.placeRef)?.osmId }.toSet()
        assertEquals(setOf(2001L, 2002L, 2003L), names)
        val showLabels = PoiMatcher.match(parsed.pois, registry, setOf(PoiCategory.CAFE), area = GeoArea.Circle(GeoPoint(lat, lon), 500.0), displayMode = PoiDisplayMode.SHOW_NAMES)
        assertEquals(listOf("街角咖啡"), showLabels.candidates.map { it.label })
    }

    @Test
    fun legacyBaseJson_stillParsesForOldCacheCompatibility() {
        val old = JSONObject()
            .put("center", JSONArray().put(lat).put(lon))
            .put("radiusM", 12000)
            .put("attribution", "© OpenStreetMap contributors (ODbL)")
            .put("roads", JSONArray().put(JSONObject().put("w", 8.0).put("l", 3).put("p", JSONArray()
                .put(JSONArray().put(lat).put(lon - 0.001)).put(JSONArray().put(lat).put(lon + 0.001)))))
            .put("water", JSONArray())
            .put("green", JSONArray())
        val map = RealMap.parse(old.toString())
        assertEquals(1, map.roads.size)
        assertEquals(8.0f, map.roads.single().widthM, 0.001f)
        assertEquals(3, map.roads.single().layer)
        val p = map.project(lat, lon + 0.001)
        assertTrue(p.x > 0f)
    }

    @Test
    fun baseCompactNowKeepsRoadName_andLegacyCacheWithoutNameStaysValid() {
        val raw = JSONObject().put("elements", JSONArray().put(JSONObject()
            .put("type", "way").put("id", 9001)
            .put("geometry", JSONArray().put(JSONObject().put("lat", lat).put("lon", lon - 0.001))
                .put(JSONObject().put("lat", lat).put("lon", lon + 0.001)))
            .put("tags", JSONObject().put("highway", "residential").put("name", "测试路").put("ref", "X001").put("bridge", "yes").put("surface", "asphalt"))))
        val compact = MapFetcher.compact(raw.toString(), lat, lon, 12000)
        val parsed = RealMap.parse(compact)
        assertEquals("测试路", parsed.roads.single().name)
        assertEquals("X001", parsed.roads.single().ref)
        assertTrue(parsed.roads.single().bridge)
        assertEquals("asphalt", parsed.roads.single().surface)
    }
}
