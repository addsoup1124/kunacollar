package com.local.bambi.map

import org.json.JSONArray
import org.json.JSONObject

/**
 * Pure pack-selection helpers for static offline-pack manifests.
 *
 * v3 manifests carry a simplified province polygon per entry (`geometry`, GeoJSON lon/lat).
 * Selection prefers the polygon that actually contains the user's location, so a point in
 * Zhejiang near Shanghai is never taken by Shanghai simply because Shanghai's rectangular
 * bbox is smaller. If no polygon matches (old manifests without geometry, or locations
 * outside all polygons), fall back to the legacy smallest-bbox rule.
 */
object PackBoundary {

    fun containsPoint(geometry: JSONObject?, lat: Double, lon: Double): Boolean {
        if (geometry == null) return false
        val coords = geometry.optJSONArray("coordinates") ?: return false
        return when (geometry.optString("type")) {
            "Polygon" -> polygonContains(coords, lat, lon)
            "MultiPolygon" -> {
                for (i in 0 until coords.length()) {
                    val poly = coords.optJSONArray(i) ?: continue
                    if (polygonContains(poly, lat, lon)) return true
                }
                false
            }
            else -> false
        }
    }

    private fun polygonContains(rings: JSONArray, lat: Double, lon: Double): Boolean {
        var inside = false
        for (r in 0 until rings.length()) {
            val ring = rings.optJSONArray(r) ?: continue
            if (ringContains(ring, lat, lon)) inside = !inside
        }
        return inside
    }

    private fun ringContains(ring: JSONArray, lat: Double, lon: Double): Boolean {
        val n = ring.length()
        if (n < 3) return false
        var inside = false
        var j = n - 1
        for (i in 0 until n) {
            val pi = ring.optJSONArray(i)
            val pj = ring.optJSONArray(j)
            if (pi != null && pj != null) {
                // GeoJSON coordinates are [lon, lat]
                val xi = pi.optDouble(0)
                val yi = pi.optDouble(1)
                val xj = pj.optDouble(0)
                val yj = pj.optDouble(1)
                if (!xi.isNaN() && !yi.isNaN() && !xj.isNaN() && !yj.isNaN()) {
                    val crosses = (yi > lat) != (yj > lat)
                    if (crosses && lon < (xj - xi) * (lat - yi) / (yj - yi) + xi) inside = !inside
                }
            }
            j = i
        }
        return inside
    }

    fun bboxArea(entry: JSONObject): Double? {
        val b = entry.optJSONArray("bbox") ?: return null
        if (b.length() < 4) return null
        val xmin = b.optDouble(0); val ymin = b.optDouble(1)
        val xmax = b.optDouble(2); val ymax = b.optDouble(3)
        if (xmin.isNaN() || ymin.isNaN() || xmax.isNaN() || ymax.isNaN()) return null
        return (xmax - xmin) * (ymax - ymin)
    }

    fun bboxContains(entry: JSONObject, lat: Double, lon: Double): Boolean {
        val b = entry.optJSONArray("bbox") ?: return false
        if (b.length() < 4) return false
        return lon >= b.optDouble(0) && lon <= b.optDouble(2) && lat >= b.optDouble(1) && lat <= b.optDouble(3)
    }

    /** Pick the pack entry for a location. Polygon containment wins; bbox is a legacy fallback. */
    fun selectEntry(packs: JSONArray, lat: Double?, lon: Double?): JSONObject? {
        if (packs.length() == 0 || lat == null || lon == null) return null
        var bestPoly: JSONObject? = null
        var bestPolyArea = Double.MAX_VALUE
        var bestBbox: JSONObject? = null
        var bestBboxArea = Double.MAX_VALUE
        for (i in 0 until packs.length()) {
            val e = packs.optJSONObject(i) ?: continue
            val area = bboxArea(e) ?: continue
            val geometry = e.optJSONObject("geometry")
            if (geometry != null) {
                if (containsPoint(geometry, lat, lon) && area < bestPolyArea) {
                    bestPolyArea = area; bestPoly = e
                }
            }
            if (bboxContains(e, lat, lon) && area < bestBboxArea) {
                bestBboxArea = area; bestBbox = e
            }
        }
        return bestPoly ?: bestBbox
    }
}
