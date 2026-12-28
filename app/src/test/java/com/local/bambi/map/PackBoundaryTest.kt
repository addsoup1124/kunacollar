package com.local.bambi.map

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PackBoundaryTest {

    private fun ring(vararg lonLat: Double): JSONArray {
        val a = JSONArray()
        var i = 0
        while (i < lonLat.size) { a.put(JSONArray().put(lonLat[i]).put(lonLat[i + 1])); i += 2 }
        return a
    }

    private fun polygon(vararg rings: JSONArray): JSONArray {
        val a = JSONArray()
        for (r in rings) a.put(r)
        return a
    }

    private fun entry(id: String, bbox: List<Double>, geom: JSONObject? = null): JSONObject {
        val e = JSONObject().put("id", id).put("bbox", JSONArray(bbox))
        if (geom != null) e.put("geometry", geom)
        return e
    }

    @Test fun polygonContainsPointInsideAndOutside() {
        val square = JSONObject().put("type", "Polygon")
            .put("coordinates", polygon(ring(120.0, 30.0, 121.0, 30.0, 121.0, 31.0, 120.0, 31.0, 120.0, 30.0)))
        assertTrue(PackBoundary.containsPoint(square, 30.5, 120.5))
        assertFalse(PackBoundary.containsPoint(square, 32.0, 120.5))
        assertFalse(PackBoundary.containsPoint(square, 30.5, 119.5))
    }

    @Test fun multipolygonMatchesAnyPart() {
        val p1 = polygon(ring(0.0, 0.0, 1.0, 0.0, 1.0, 1.0, 0.0, 1.0, 0.0, 0.0))
        val p2 = polygon(ring(10.0, 10.0, 11.0, 10.0, 11.0, 11.0, 10.0, 11.0, 10.0, 10.0))
        val mp = JSONObject().put("type", "MultiPolygon").put("coordinates", polygon(p1, p2))
        assertTrue(PackBoundary.containsPoint(mp, 10.5, 10.5))
        assertTrue(PackBoundary.containsPoint(mp, 0.5, 0.5))
        assertFalse(PackBoundary.containsPoint(mp, 5.0, 5.0))
    }

    @Test fun selectionPrefersContainingPolygonOverSmallerNeighborBbox() {
        // Shanghai-like entry: small bbox that also covers a Zhejiang point, but its polygon does not.
        val shanghaiGeom = JSONObject().put("type", "Polygon")
            .put("coordinates", polygon(ring(120.8, 30.7, 121.1, 30.7, 121.1, 31.0, 120.8, 31.0, 120.8, 30.7)))
        val sh = entry("cn_shanghai", listOf(120.0, 30.0, 122.0, 32.0), shanghaiGeom)
        val zhejiangGeom = JSONObject().put("type", "Polygon")
            .put("coordinates", polygon(ring(118.0, 27.0, 123.0, 27.0, 123.0, 33.0, 118.0, 33.0, 118.0, 27.0)))
        val zj = entry("cn_zhejiang", listOf(118.0, 27.0, 123.0, 33.0), zhejiangGeom)
        val packs = JSONArray().put(sh).put(zj)
        // Point inside both bboxes, but only inside Zhejiang's polygon.
        assertEquals("cn_zhejiang", PackBoundary.selectEntry(packs, 30.75, 120.5)?.optString("id"))
        // Point inside Shanghai polygon -> Shanghai wins.
        assertEquals("cn_shanghai", PackBoundary.selectEntry(packs, 30.85, 120.95)?.optString("id"))
    }

    @Test fun legacyManifestWithoutGeometryFallsBackToSmallestBbox() {
        val big = entry("big", listOf(100.0, 20.0, 120.0, 40.0))
        val small = entry("small", listOf(110.0, 25.0, 112.0, 27.0))
        val packs = JSONArray().put(big).put(small)
        assertEquals("small", PackBoundary.selectEntry(packs, 26.0, 111.0)?.optString("id"))
        assertEquals(null, PackBoundary.selectEntry(packs, 10.0, 10.0))
    }
}
