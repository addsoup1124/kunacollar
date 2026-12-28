package com.local.bambi.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 用真实 Overpass 响应（已移除贡献者字段，测试资源见 resources/map/）验证底层解析/匹配。
 * 数据 © OpenStreetMap contributors, ODbL。
 */
class MapEnvironmentRealFixtureTest {

    private fun fixture(name: String): String =
        javaClass.getResourceAsStream("/map/$name")!!.bufferedReader(Charsets.UTF_8).use { it.readText() }

    @Test
    fun realWenzhouBuildings_wayAndHoleRelationParseCorrectly() {
        val parsed = MapEnvironmentParser.parse(fixture("real_buildings_wenzhou.json"), 999L)
        assertEquals(3, parsed.buildings.size)
        val ways = parsed.buildings.filter { it.ref.osmType == OsmType.WAY }
        val rel = parsed.buildings.single { it.ref.osmType == OsmType.RELATION }
        assertEquals(2, ways.size)
        assertTrue(ways.all { it.geometry.kind == GeometryKind.POLYGON && it.geometry.status == GeometryStatus.COMPLETE })
        assertTrue(ways.any { it.name == "温州市税务局" })
        assertTrue(ways.any { it.name == "温州市财政局" })
        // 真实 building relation：outer + inner(洞)，解析为单个面的有效分量。
        assertEquals(OsmType.RELATION, rel.ref.osmType)
        assertEquals(6813571L, rel.ref.osmId)
        assertEquals(GeometryKind.MULTIPOLYGON, rel.geometry.kind)
        assertEquals(GeometryStatus.COMPLETE, rel.geometry.status)
        assertEquals(1, rel.geometry.components.size)
        val comp = rel.geometry.components.single()
        assertEquals(1, comp.holes.size)
        assertNotNull(comp.interiorPoint)
        assertTrue(SpatialMath.contains(GeoArea.Polygon(comp.outer, comp.holes), comp.interiorPoint!!))
        // 洞内点不应当判为在建筑有效面内（洞中心用内环顶点均值近似即可）。
        val hole = comp.holes.single()
        val holeCenter = GeoPoint(hole.map { it.lat }.average(), hole.map { it.lon }.average())
        assertFalse(SpatialMath.contains(GeoArea.Polygon(comp.outer, comp.holes), holeCenter))
        assertTrue(rel.ref.osmVersion > 0 && !rel.ref.osmTimestamp.isNullOrBlank())
    }

    @Test
    fun realShanghaiShops_firstVersionMappingHitsExpectedAndUnmappedExcluded() {
        val parsed = MapEnvironmentParser.parse(fixture("real_shops_shanghai.json"), 777L)
        // 22 个真实 node 全部保留并命中扩展类别：餐饮/咖啡/便利店/快餐 + bakery/deli/travel_agency。
        assertEquals(22, parsed.pois.size)
        assertEquals(13, parsed.pois.count { PoiCategory.RESTAURANT in it.categories })
        assertEquals(3, parsed.pois.count { PoiCategory.CAFE in it.categories })
        assertEquals(2, parsed.pois.count { PoiCategory.CONVENIENCE in it.categories })
        assertEquals(1, parsed.pois.count { PoiCategory.FAST_FOOD in it.categories })
        assertEquals(1, parsed.pois.count { PoiCategory.BAKERY in it.categories })
        assertEquals(1, parsed.pois.count { PoiCategory.DELI in it.categories })
        assertEquals(1, parsed.pois.count { PoiCategory.TRAVEL_AGENCY in it.categories })
        assertTrue(parsed.pois.any { it.name == "星巴克" })
        assertTrue(parsed.pois.any { it.name == "Alldays" })
        assertTrue(parsed.pois.all { it.ref.osmType == OsmType.NODE && it.ref.osmId > 0 })
        assertTrue(parsed.pois.all { it.geometry.kind == GeometryKind.POINT && it.geometry.status == GeometryStatus.COMPLETE })
        assertTrue(parsed.pois.all { it.geometry.matchPoints.single().isValid() })
        assertTrue(parsed.pois.all { !it.ref.osmTimestamp.isNullOrBlank() && it.ref.osmVersion > 0 })
        assertTrue(parsed.pois.all { it.operatingStatus == OperatingStatus.UNKNOWN })

        val registry = PlaceRefRegistry()
        val area = GeoArea.Circle(GeoPoint(31.2304, 121.4737), 250.0)
        val match = PoiMatcher.match(
            places = parsed.pois,
            registry = registry,
            requestedCategories = setOf(PoiCategory.RESTAURANT, PoiCategory.CAFE, PoiCategory.CONVENIENCE, PoiCategory.FAST_FOOD),
            area = area,
            location = LocationSample(GeoPoint(31.2304, 121.4737), 25.0),
            displayMode = PoiDisplayMode.ICON_ONLY,
        )
        // 任务只要求四类时，通用兜底类别不混入候选；真实命中仍为 19 个。
        assertEquals(19, match.candidates.size)
        assertTrue(match.candidates.all { it.label == null })
        assertTrue(match.candidates.all { it.placeRef.length >= 32 })
        assertTrue(match.candidates.none { it.placeRef.contains("106600") })
        assertTrue(match.candidates.all { it.distanceM != null && it.distanceM!! <= 250.0 })
        // 仅餐厅类别过滤应得到 13 个真实候选。
        val onlyRestaurants = PoiMatcher.match(parsed.pois, registry, setOf(PoiCategory.RESTAURANT), area = area, displayMode = PoiDisplayMode.SHOW_NAMES)
        assertEquals(13, onlyRestaurants.candidates.size)
        assertTrue(onlyRestaurants.candidates.all { it.label != null })
    }
}
