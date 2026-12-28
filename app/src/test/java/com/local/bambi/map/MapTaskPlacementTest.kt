package com.local.bambi.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MapTaskPlacementTest {
    private val origin = GeoPoint(30.0, 120.0)

    private fun pointPlace(id: Long, cat: PoiCategory, lat: Double, lon: Double, status: GeometryStatus = GeometryStatus.COMPLETE) = PoiPlace(
        OsmObjectRef(OsmType.NODE, id, 1),
        setOf(cat),
        "测试${cat.id}",
        geometry = PlaceGeometry(GeometryKind.POINT, status, point = GeoPoint(lat, lon), displayAnchor = GeoPoint(lat, lon)),
    )

    @Test
    fun picksNearestPoiOfRequestedCategoryWithinDefaultRadius() {
        val near = pointPlace(1, PoiCategory.PARK, 30.001, 120.0)        // ~111m
        val far = pointPlace(2, PoiCategory.PARK, 30.01, 120.0)          // ~1.1km
        val shop = pointPlace(3, PoiCategory.CONVENIENCE, 30.0005, 120.0) // ~56m
        val picked = MapTaskPlacement.pick(listOf(near, far, shop), setOf(PoiCategory.PARK), origin)
        assertEquals(1L, picked?.ref?.osmId)
        // 不指定类别时用默认户外类别，最近的便利店胜出
        val pickedDefault = MapTaskPlacement.pick(listOf(near, far, shop), emptySet(), origin)
        assertEquals(3L, pickedDefault?.ref?.osmId)
    }

    @Test
    fun skipsIncompleteGeometryAndFarPlaces() {
        val incomplete = pointPlace(1, PoiCategory.CONVENIENCE, 30.0005, 120.0, status = GeometryStatus.INCOMPLETE)
        val tooFar = pointPlace(2, PoiCategory.CONVENIENCE, 30.5, 120.0) // ~55km
        assertNull(MapTaskPlacement.pick(listOf(incomplete, tooFar), setOf(PoiCategory.CONVENIENCE), origin))
        // 可通过 maxRadiusM 缩小搜索范围
        val justOutside = pointPlace(3, PoiCategory.CONVENIENCE, 30.005, 120.0) // ~556m
        assertNull(MapTaskPlacement.pick(listOf(justOutside), setOf(PoiCategory.CONVENIENCE), origin, maxRadiusM = 300.0))
        assertTrue(MapTaskPlacement.pick(listOf(justOutside), setOf(PoiCategory.CONVENIENCE), origin, maxRadiusM = 600.0) != null)
    }

    @Test
    fun anchorPointOfLinePoiIsOnPolylineMidpoint() {
        val line = listOf(GeoPoint(30.0, 120.0), GeoPoint(30.0, 120.02))
        val place = PoiPlace(
            OsmObjectRef(OsmType.WAY, 9, 1), setOf(PoiCategory.CONVENIENCE), "线状店",
            geometry = PlaceGeometry(GeometryKind.LINE, GeometryStatus.COMPLETE, line = line),
        )
        val anchor = MapTaskPlacement.anchorPoint(place, origin)!!
        assertEquals(30.0, anchor.lat, 1e-9)
        assertEquals(120.01, anchor.lon, 1e-4)
    }

    @Test
    fun returnsNullWhenNoPoiAvailable() {
        assertNull(MapTaskPlacement.pick(emptyList(), setOf(PoiCategory.PARK), origin))
    }
}
