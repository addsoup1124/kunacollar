package com.local.bambi.map

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MapEnvironmentParserTest {

    private fun latLon(lat: Double, lon: Double) = JSONArray().put(lat).put(lon)
    private fun point(lat: Double, lon: Double) = JSONObject().put("lat", lat).put("lon", lon)
    private fun geom(vararg p: Pair<Double, Double>): JSONArray {
        val a = JSONArray()
        for ((lat, lon) in p) a.put(point(lat, lon))
        return a
    }
    private fun tags(vararg kv: Pair<String, String>) = JSONObject().apply { for ((k, v) in kv) put(k, v) }
    private fun root(vararg e: JSONObject): String = JSONObject().put("elements", JSONArray().also { a -> e.forEach { a.put(it) } }).toString()
    private fun node(id: Long, lat: Double, lon: Double, tags: JSONObject) = JSONObject()
        .put("type", "node").put("id", id).put("lat", lat).put("lon", lon).put("version", 2)
        .put("timestamp", "2026-12-21T08:00:00Z").put("uid", 999).put("user", "secret-contributor").put("tags", tags)
    private fun way(id: Long, closed: Boolean, tags: JSONObject): JSONObject {
        val g = if (closed) geom(0.0 to 0.0, 0.0 to 1.0, 1.0 to 1.0, 1.0 to 0.0, 0.0 to 0.0)
        else geom(0.0 to 0.0, 0.0 to 1.0)
        return JSONObject().put("type", "way").put("id", id).put("version", 3)
            .put("timestamp", "2026-12-20T10:00:00Z").put("geometry", g).put("tags", tags)
    }

    @Test
    fun nodePoi_keepsMetaMappingAndUnknownOperatingStatus() {
        val raw = root(node(101, 27.78, 120.449, tags(
            "shop" to "supermarket", "name" to "社区超市", "brand" to "测试品牌",
            "opening_hours" to "Mo-Su 08:00-22:00", "addr:street" to "测试路", "addr:housenumber" to "1号",
        )))
        val p = MapEnvironmentParser.parse(raw, 1234L)
        assertEquals(1, p.pois.size)
        val poi = p.pois.single()
        assertEquals(OsmType.NODE, poi.ref.osmType)
        assertEquals(101L, poi.ref.osmId)
        assertEquals(2, poi.ref.osmVersion)
        assertEquals("2026-12-21T08:00:00Z", poi.ref.osmTimestamp)
        assertEquals(setOf(PoiCategory.SUPERMARKET), poi.categories)
        assertEquals("社区超市", poi.name)
        assertEquals("测试品牌", poi.brand)
        assertEquals("测试路 1号", poi.address)
        assertEquals("Mo-Su 08:00-22:00", poi.openingHoursRaw)
        assertEquals(OperatingStatus.UNKNOWN, poi.operatingStatus)
        assertEquals(GeometryKind.POINT, poi.geometry.kind)
        assertEquals(1234L, poi.fetchedAtMs)
    }

    @Test
    fun buildingSupermarket_isBuildingNotPoi() {
        val raw = root(way(201, closed = true, tags = tags("building" to "supermarket", "name" to "楼体")))
        val p = MapEnvironmentParser.parse(raw)
        assertEquals(1, p.buildings.size)
        assertTrue(p.pois.isEmpty())
        assertEquals(GeometryKind.POLYGON, p.buildings.single().geometry.kind)
        assertTrue(p.buildings.single().geometry.components.single().interiorPoint!!.isValid())
    }

    @Test
    fun wayPoiAndResidentialAndEntrance_parseNormally() {
        val raw = root(
            way(301, true, tags("shop" to "mall", "name" to "测试商场")),
            way(302, true, tags("landuse" to "residential", "name" to "测试小区")),
            node(401, 27.78, 120.449, tags("entrance" to "main")),
        )
        val p = MapEnvironmentParser.parse(raw)
        val mall = p.pois.single()
        assertEquals(setOf(PoiCategory.MALL), mall.categories)
        assertEquals(GeometryKind.POLYGON, mall.geometry.kind)
        assertNotNull(mall.geometry.matchPoints.firstOrNull())
        assertEquals(1, p.residential.size)
        assertEquals("测试小区", p.residential.single().name)
        assertEquals(1, p.landuse.size)
        assertEquals("landuse=residential", p.landuse.single().kind)
        assertEquals(1, p.entrances.size)
        assertEquals("main", p.entrances.single().entranceType)
    }

    @Test
    fun unknownShop_isPreservedAsGenericPoiWithRawKind() {
        val p = MapEnvironmentParser.parse(root(node(701, 27.78, 120.449, tags("shop" to "some_unknown_shop", "name" to "小店"))))
        val poi = p.pois.single()
        assertEquals(setOf(PoiCategory.OTHER_SHOP), poi.categories)
        assertEquals("shop=some_unknown_shop", poi.rawKind)
        assertEquals("小店", poi.name)
        assertEquals("some_unknown_shop", poi.rawTags["shop"])
        assertEquals("小店", poi.rawTags["name"])
        // 只有街具类 amenity 被排除，不把长椅当店铺。
        val bench = MapEnvironmentParser.parse(root(node(702, 27.78, 120.449, tags("amenity" to "bench"))))
        assertTrue(bench.pois.isEmpty())
    }

    @Test
    fun naturalAndLeisurePolygons_areRetainedAsLanduseAreasWithRawTags() {
        val raw = root(
            way(801, true, tags("natural" to "wood", "name" to "测试树林")),
            way(802, true, tags("leisure" to "park", "name" to "测试公园")),
        )
        val p = MapEnvironmentParser.parse(raw)
        assertTrue(p.landuse.any { it.kind == "natural=wood" && it.name == "测试树林" && it.rawTags["natural"] == "wood" })
        assertTrue(p.landuse.any { it.kind == "leisure=park" && it.name == "测试公园" && it.rawTags["leisure"] == "park" })
    }

    @Test
    fun placeNodes_arePreservedAsPlaceLabels() {
        val p = MapEnvironmentParser.parse(root(node(901, 27.78, 120.449, tags("place" to "neighbourhood", "name" to "测试街区"))))
        val place = p.placeLabels.single()
        assertEquals("neighbourhood", place.kind)
        assertEquals("测试街区", place.name)
        assertEquals("neighbourhood", place.rawTags["place"])
        assertNotNull(place.point)
    }

    @Test
    fun relationMultipolygon_twoOuterComponentsAreIndependent() {
        val relation = JSONObject().put("type", "relation").put("id", 501).put("version", 7)
            .put("timestamp", "2026-12-19T09:00:00Z")
            .put("tags", tags("shop" to "mall", "name" to "多块商场"))
            .put("members", JSONArray().apply {
                put(JSONObject().put("type", "way").put("role", "outer").put("geometry", geom(0.0 to 0.0, 0.0 to 1.0, 1.0 to 1.0, 1.0 to 0.0, 0.0 to 0.0)))
                put(JSONObject().put("type", "way").put("role", "outer").put("geometry", geom(5.0 to 5.0, 5.0 to 6.0, 6.0 to 6.0, 6.0 to 5.0, 5.0 to 5.0)))
            })
        val p = MapEnvironmentParser.parse(root(relation))
        val poi = p.pois.single()
        assertEquals(GeometryKind.MULTIPOLYGON, poi.geometry.kind)
        assertEquals(GeometryStatus.COMPLETE, poi.geometry.status)
        assertEquals(2, poi.geometry.components.size)
        assertEquals(2, poi.geometry.matchPoints.size)
        // 两个内点分别落在两个面上，不取跨区域中点。
        assertTrue(poi.geometry.components[0].interiorPoint!!.lat in 0.0..1.0)
        assertTrue(poi.geometry.components[1].interiorPoint!!.lat in 5.0..6.0)
    }

    @Test
    fun incompleteGeometry_isMarkedNotFabricated() {
        val relation = JSONObject().put("type", "relation").put("id", 502).put("version", 1)
            .put("timestamp", "2026-12-19T09:00:00Z")
            .put("tags", tags("shop" to "mall", "name" to "残缺关系"))
            .put("members", JSONArray().apply {
                put(JSONObject().put("type", "way").put("role", "outer").put("geometry", geom(0.0 to 0.0, 0.0 to 1.0, 1.0 to 1.0)))
            })
        val p = MapEnvironmentParser.parse(root(relation))
        val poi = p.pois.single()
        assertEquals(GeometryStatus.INCOMPLETE, poi.geometry.status)
        assertTrue(poi.geometry.matchPoints.isEmpty())
    }

    @Test
    fun relationOuterRingSplitAcrossWays_isAssembledComplete() {
        val relation = JSONObject().put("type", "relation").put("id", 503).put("version", 1)
            .put("timestamp", "2026-12-19T09:00:00Z")
            .put("tags", tags("shop" to "mall", "name" to "分段商场"))
            .put("members", JSONArray().apply {
                // 一个外环被拆成 4 个 way（A→B→C→D→A），必须拼接成一个闭环才算完整。
                put(JSONObject().put("type", "way").put("role", "outer").put("geometry", geom(0.0 to 0.0, 0.0 to 1.0)))
                put(JSONObject().put("type", "way").put("role", "outer").put("geometry", geom(0.0 to 1.0, 1.0 to 1.0)))
                put(JSONObject().put("type", "way").put("role", "outer").put("geometry", geom(1.0 to 1.0, 1.0 to 0.0)))
                put(JSONObject().put("type", "way").put("role", "outer").put("geometry", geom(1.0 to 0.0, 0.0 to 0.0)))
            })
        val p = MapEnvironmentParser.parse(root(relation))
        val poi = p.pois.single()
        assertEquals(GeometryKind.MULTIPOLYGON, poi.geometry.kind)
        assertEquals(GeometryStatus.COMPLETE, poi.geometry.status)
        assertEquals(1, poi.geometry.components.size)
        assertEquals(1, poi.geometry.matchPoints.size)
        assertTrue(poi.geometry.matchPoints.single().lat in 0.0..1.0)
        assertTrue(poi.geometry.matchPoints.single().lon in 0.0..1.0)
    }

    @Test
    fun relationMissingOuterSegment_staysIncompleteAndCannotMatch() {
        val relation = JSONObject().put("type", "relation").put("id", 504).put("version", 1)
            .put("tags", tags("shop" to "mall", "name" to "缺一段商场"))
            .put("members", JSONArray().apply {
                put(JSONObject().put("type", "way").put("role", "outer").put("geometry", geom(0.0 to 0.0, 0.0 to 1.0)))
                put(JSONObject().put("type", "way").put("role", "outer").put("geometry", geom(0.0 to 1.0, 1.0 to 1.0)))
            })
        val p = MapEnvironmentParser.parse(root(relation))
        val poi = p.pois.single()
        assertEquals(GeometryStatus.INCOMPLETE, poi.geometry.status)
        assertTrue(poi.geometry.matchPoints.isEmpty())
    }

    @Test
    fun sanitizerRemovesContributorFieldsButKeepsMetaAndGeometry() {
        val raw = root(node(601, 1.0, 2.0, tags("shop" to "convenience", "name" to "A")))
        val sanitized = MapEnvironmentFetcher.sanitizeOverpassJson(raw)
        assertFalse(sanitized.contains("\"uid\""))
        assertFalse(sanitized.contains("\"user\""))
        assertFalse(sanitized.contains("secret-contributor"))
        val element = JSONObject(sanitized).getJSONArray("elements").getJSONObject(0)
        assertEquals(2, element.getInt("version"))
        assertEquals("2026-12-21T08:00:00Z", element.getString("timestamp"))
        assertTrue(element.has("lat"))
    }

    @Test
    fun layeredQueries_requestMetaGeometryAndAllOsmTypesWhereNeeded() {
        val buildingQ = MapEnvironmentFetcher.buildQuery(EnvironmentLayer.BUILDINGS, 27.78, 120.449, 2000)
        assertTrue(buildingQ.contains("way[\"building\"]"))
        assertTrue(buildingQ.contains("relation[\"building\"]"))
        assertTrue(buildingQ.contains("out meta geom;"))
        val shopQ = MapEnvironmentFetcher.buildQuery(EnvironmentLayer.POI_SHOPS_FOOD_HEALTH, 27.78, 120.449, 2000)
        assertTrue(shopQ.contains("nwr[\"shop\"]"))
        assertTrue(shopQ.contains("nwr[\"amenity\"]"))
        assertTrue(shopQ.contains("nwr[\"tourism\"]"))
        assertTrue(shopQ.contains("nwr[\"office\"]"))
        val transportQ = MapEnvironmentFetcher.buildQuery(EnvironmentLayer.POI_TRANSPORT_PUBLIC, 27.78, 120.449, 2000)
        assertTrue(transportQ.contains("nwr[\"railway\""))
        assertTrue(transportQ.contains("bus_stop"))
        assertTrue(transportQ.contains("nwr[\"leisure\"]"))
        val resQ = MapEnvironmentFetcher.buildQuery(EnvironmentLayer.RESIDENTIAL, 27.78, 120.449, 2000)
        assertTrue(resQ.contains("nwr[\"landuse\"]") && resQ.contains("nwr[\"natural\"]") && resQ.contains("nwr[\"leisure\"]") && resQ.contains("nwr[\"place\"]"))
        assertTrue(resQ.contains("out meta geom;"))
    }
}
