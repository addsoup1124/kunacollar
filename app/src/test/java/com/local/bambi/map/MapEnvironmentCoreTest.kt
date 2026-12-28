package com.local.bambi.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MapEnvironmentCoreTest {

    private fun pt(lon: Double, lat: Double) = GeoPoint(lat = lat, lon = lon)

    @Test
    fun categoryMapping_distinguishesBuildingUseFromPoi() {
        assertTrue(PoiCategory.fromTags(mapOf("building" to "supermarket")).isEmpty())
        assertEquals(setOf(PoiCategory.SUPERMARKET), PoiCategory.fromTags(mapOf("shop" to "supermarket")))
        assertEquals(setOf(PoiCategory.FURNITURE), PoiCategory.fromTags(mapOf("shop" to "furniture")))
        assertEquals(setOf(PoiCategory.OTHER_SHOP), PoiCategory.fromTags(mapOf("shop" to "some_unknown_shop")))
        assertEquals(setOf(PoiCategory.OTHER_AMENITY), PoiCategory.fromTags(mapOf("amenity" to "some_unknown_amenity")))
        assertEquals(setOf(PoiCategory.MUSEUM), PoiCategory.fromTags(mapOf("tourism" to "museum")))
        assertEquals(setOf(PoiCategory.SCHOOL), PoiCategory.fromTags(mapOf("amenity" to "school")))
        assertEquals(setOf(PoiCategory.PHARMACY), PoiCategory.fromTags(mapOf("amenity" to "pharmacy")))
        assertEquals(setOf(PoiCategory.SUBWAY), PoiCategory.fromTags(mapOf("railway" to "subway_entrance")))
        assertEquals(setOf(PoiCategory.BUS_STOP), PoiCategory.fromTags(mapOf("highway" to "bus_stop")))
        assertTrue(PoiCategory.fromTags(mapOf("amenity" to "bench")).isEmpty())
    }

    @Test
    fun concavePolygon_interiorPointStaysInside() {
        // U 形：整体质心落在开口处，必须用面内点而不是质心。
        val u = listOf(pt(0.0, 0.0), pt(4.0, 0.0), pt(4.0, 4.0), pt(3.0, 4.0), pt(3.0, 1.0), pt(1.0, 1.0), pt(1.0, 4.0), pt(0.0, 4.0))
        val comp = SpatialMath.polygonComponent(u)
        assertNotNull(comp)
        assertNotNull(comp!!.interiorPoint)
        assertTrue(SpatialMath.contains(GeoArea.Polygon(u), comp.interiorPoint!!))
        assertTrue(comp.areaM2 > 0.0)
    }

    @Test
    fun polygonWithHole_interiorPointIsNotInHole_andHoleExcludedFromMatch() {
        val outer = listOf(pt(0.0, 0.0), pt(10.0, 0.0), pt(10.0, 10.0), pt(0.0, 10.0))
        val hole = listOf(pt(3.0, 3.0), pt(7.0, 3.0), pt(7.0, 7.0), pt(3.0, 7.0))
        val comp = SpatialMath.polygonComponent(outer, listOf(hole))
        assertNotNull(comp?.interiorPoint)
        assertTrue(SpatialMath.contains(GeoArea.Polygon(outer, listOf(hole)), comp!!.interiorPoint!!))
        assertFalse(SpatialMath.contains(GeoArea.Polygon(outer, listOf(hole)), pt(5.0, 5.0)))
        assertTrue(SpatialMath.contains(GeoArea.Polygon(outer, listOf(hole)), pt(1.0, 1.0)))
    }

    @Test
    fun multipolygon_componentsAreIndependent_andMatchUsesAnyComponent() {
        val islandA = SpatialMath.polygonComponent(listOf(pt(0.0, 0.0), pt(2.0, 0.0), pt(2.0, 2.0), pt(0.0, 2.0)))!!
        val islandB = SpatialMath.polygonComponent(listOf(pt(20.0, 0.0), pt(22.0, 0.0), pt(22.0, 2.0), pt(20.0, 2.0)))!!
        val geom = PlaceGeometry(GeometryKind.MULTIPOLYGON, GeometryStatus.COMPLETE, listOf(islandA, islandB), displayAnchor = SpatialMath.bestAnchor(GeometryKind.MULTIPOLYGON, null, listOf(islandA, islandB)))
        assertEquals(2, geom.matchPoints.size)
        val place = PoiPlace(OsmObjectRef(OsmType.RELATION, 99, 3, "2026-01-01T00:00:00Z"), setOf(PoiCategory.PARK), "双岛公园", geometry = geom)
        val registry = PlaceRefRegistry()
        val onlyNearB = SpatialMath.polygonComponent(listOf(pt(19.0, 1.0), pt(23.0, 1.0), pt(23.0, 3.0), pt(19.0, 3.0)))!!
        val result = PoiMatcher.match(listOf(place), registry, setOf(PoiCategory.PARK), area = GeoArea.Polygon(onlyNearB.outer))
        assertEquals(1, result.candidates.size)
        assertFalse(result.usedLocalSearch)
        // 展点只取一个锚点也不能等于另一座岛的匹配结果；anchors 两个都在各自面内。
        assertTrue(SpatialMath.contains(GeoArea.Polygon(islandA.outer), islandA.interiorPoint!!))
        assertTrue(SpatialMath.contains(GeoArea.Polygon(islandB.outer), islandB.interiorPoint!!))
    }

    @Test
    fun placeRef_isOpaqueAndDoesNotLeakOsmIdentity() {
        val ref = OsmObjectRef(OsmType.NODE, 123456, 7, "2026-01-01T00:00:00Z")
        val registry = PlaceRefRegistry()
        val token = registry.tokenFor(ref)
        assertEquals(ref, registry.resolve(token))
        assertNotEquals(ref.osmRef, token)
        assertFalse(token.contains("123456"))
        assertFalse(token.contains("node"))
        assertEquals(token, registry.tokenFor(ref.copy(osmVersion = 7)))
        val another = PlaceRefRegistry().tokenFor(ref)
        assertNotEquals(token, another) // 随机、本地作用域，不是 OSM ID 的可逆编码
    }

    @Test
    fun displayMode_iconOnlyHidesLabelButDetailsKeepName() {
        val place = makePlace(1, lat = 1000.0, lon = 0.0)
        place.displayName
        assertEquals(null, MapPresentation.mapLabel(place, PoiDisplayMode.ICON_ONLY))
        assertEquals("测试店", MapPresentation.mapLabel(place, PoiDisplayMode.SHOW_NAMES))
        assertEquals("测试店", MapPresentation.detailsLabel(place))
    }

    @Test
    fun aroundPlayer_usesLocalRadiusAndLowAccuracyMarksApprox() {
        val near = makePlace(1, lat = 30.005, lon = 120.0) // 约 556m
        val far = makePlace(2, lat = 30.02, lon = 120.0)   // 约 2.2km
        val registry = PlaceRefRegistry()
        val loc = LocationSample(GeoPoint(30.0, 120.0), accuracyM = 150.0)
        val result = PoiMatcher.match(listOf(near, far), registry, setOf(PoiCategory.CONVENIENCE), location = loc)
        assertEquals(1, result.candidates.size)
        assertTrue(result.usedLocalSearch)
        assertTrue(result.uncertainRadius)
        assertTrue(result.candidates[0].approximateLocation)
        assertTrue((result.candidates[0].distanceM ?: 0.0) > 400.0)
        // 精确范围时严格按范围；任务中心不被当前位置替换
        val explicit = PoiMatcher.match(listOf(near, far), PlaceRefRegistry(), setOf(PoiCategory.CONVENIENCE), area = GeoArea.Circle(GeoPoint(30.02, 120.0), 300.0), location = loc)
        assertEquals(1, explicit.candidates.size)
        assertFalse(explicit.usedLocalSearch)
        assertEquals(listOf(1L, 2L).size, 2)
    }

    @Test
    fun missingGeometry_isNotMatched_andOperationalStatusDefaultsUnknown() {
        val noGeom = PoiPlace(OsmObjectRef(OsmType.NODE, 3), setOf(PoiCategory.CAFE), "无坐标", geometry = PlaceGeometry(GeometryKind.MISSING, GeometryStatus.MISSING))
        assertEquals(OperatingStatus.UNKNOWN, noGeom.operatingStatus)
        val res = PoiMatcher.match(listOf(noGeom), PlaceRefRegistry(), setOf(PoiCategory.CAFE), area = GeoArea.Circle(GeoPoint(30.0, 120.0), 5000.0))
        assertTrue(res.candidates.isEmpty())
    }

    @Test
    fun incompleteGeometry_isNotMatchedEvenWithComponents() {
        val island = SpatialMath.polygonComponent(listOf(pt(0.0, 0.0), pt(2.0, 0.0), pt(2.0, 2.0), pt(0.0, 2.0)))!!
        val geom = PlaceGeometry(GeometryKind.MULTIPOLYGON, GeometryStatus.INCOMPLETE, listOf(island), displayAnchor = island.interiorPoint)
        assertTrue(geom.matchPoints.isEmpty())
        val place = PoiPlace(OsmObjectRef(OsmType.RELATION, 100, 1), setOf(PoiCategory.MALL), "残缺商场", geometry = geom)
        val res = PoiMatcher.match(listOf(place), PlaceRefRegistry(), setOf(PoiCategory.MALL), area = GeoArea.Circle(GeoPoint(1.0, 1.0), 5000.0))
        assertTrue(res.candidates.isEmpty())
    }

    @Test
    fun lineMidpoint_isHalfLengthOnPolylineNotEndpointAverage() {
        // L 形折线：首尾中点是 (1,1)，不在折线上；沿长度一半的点是拐角 (0,2)。
        val line = listOf(GeoPoint(0.0, 0.0), GeoPoint(0.0, 2.0), GeoPoint(2.0, 2.0))
        val mid = SpatialMath.lineMidpoint(line)!!
        assertEquals(0.0, mid.lat, 1e-9)
        assertEquals(2.0, mid.lon, 1e-9)
        // 空/单点
        assertEquals(null, SpatialMath.lineMidpoint(emptyList()))
        assertEquals(line[0], SpatialMath.lineMidpoint(listOf(line[0])))
        // 折线匹配只用这个落在折线上的中点
        val geom = PlaceGeometry(GeometryKind.LINE, GeometryStatus.COMPLETE, line = line)
        assertEquals(listOf(mid), geom.matchPoints)
    }

    private fun makePlace(id: Long, lat: Double, lon: Double): PoiPlace = PoiPlace(
        OsmObjectRef(OsmType.NODE, id, 1),
        setOf(PoiCategory.CONVENIENCE),
        "测试店",
        geometry = PlaceGeometry(GeometryKind.POINT, GeometryStatus.COMPLETE, point = GeoPoint(lat, lon)),
    )
}
