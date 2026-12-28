package com.local.bambi.map

import org.json.JSONArray
import org.json.JSONObject

/** 一层的原始解析结果（尚未写缓存）。 */
data class ParsedEnvironment(
    val buildings: List<BuildingPlace>,
    val pois: List<PoiPlace>,
    val residential: List<ResidentialArea>,
    val entrances: List<EntrancePlace>,
    val landuse: List<LanduseArea> = emptyList(),
    val placeLabels: List<PlaceLabel> = emptyList(),
)

/**
 * Overpass JSON（out meta geom）→ normalized environment。
 * 保留 node/way/relation 三类；只持久化 version/timestamp 等实现所需元数据，
 * 忽略 uid/user 等贡献者字段。几何不可靠时保留标签但标记 MISSING/INCOMPLETE。
 */
object MapEnvironmentParser {
    private fun ref(type: String, id: Long, e: JSONObject): OsmObjectRef {
        val t = when (type.lowercase()) {
            "node" -> OsmType.NODE
            "way" -> OsmType.WAY
            else -> OsmType.RELATION
        }
        return OsmObjectRef(
            osmType = t,
            osmId = id,
            osmVersion = e.optInt("version", 0),
            osmTimestamp = e.optString("timestamp").takeIf { it.isNotBlank() },
        )
    }

    private fun readPoint(o: JSONObject): GeoPoint? =
        if (o.has("lat") && o.has("lon")) GeoPoint(o.optDouble("lat"), o.optDouble("lon")).takeIf { it.isValid() } else null

    private fun readGeometryArray(arr: JSONArray?): List<GeoPoint> {
        if (arr == null) return emptyList()
        val out = ArrayList<GeoPoint>()
        for (i in 0 until arr.length()) out.add(readPoint(arr.optJSONObject(i) ?: continue) ?: continue)
        return out
    }

    private fun isClosed(line: List<GeoPoint>): Boolean =
        line.size >= 4 && line.first().lat == line.last().lat && line.first().lon == line.last().lon

    private fun wayGeometry(e: JSONObject): PlaceGeometry {
        val geom = readGeometryArray(e.optJSONArray("geometry"))
        if (geom.size < 2) return PlaceGeometry(GeometryKind.MISSING, GeometryStatus.MISSING)
        if (isClosed(geom)) {
            val comp = SpatialMath.polygonComponent(geom.dropLast(1))
            if (comp != null) {
                return PlaceGeometry(
                    GeometryKind.POLYGON, GeometryStatus.COMPLETE, listOf(comp),
                    displayAnchor = SpatialMath.bestAnchor(GeometryKind.POLYGON, null, listOf(comp)),
                )
            }
        }
        val line = if (isClosed(geom)) geom.dropLast(1) + geom.first() else geom
        return PlaceGeometry(GeometryKind.LINE, GeometryStatus.COMPLETE, line = line, displayAnchor = SpatialMath.lineMidpoint(line))
    }

    private fun ringFromMember(member: JSONObject): List<GeoPoint> = readGeometryArray(member.optJSONArray("geometry"))

    /**
     * 把 relation 的 way 成员片段拼成若干闭环（multipolygon 可能有多段外环/内环）。
     * 每个闭环首尾点相同；无法闭合的片段计入 incomplete，不会抛出。
     */
    private fun assembleRings(segments: List<List<GeoPoint>>): Pair<List<List<GeoPoint>>, Boolean> {
        val open = segments.filter { it.size >= 2 }.map { ArrayList(it) }.toMutableList()
        val rings = ArrayList<List<GeoPoint>>()
        var incomplete = false
        while (open.isNotEmpty()) {
            val ring = open.removeAt(0)
            while (!same(ring.first(), ring.last())) {
                var attached = false
                for (i in open.indices) {
                    val s = open[i]
                    when {
                        same(s.first(), ring.last()) -> { ring.addAll(s.drop(1)); open.removeAt(i); attached = true }
                        same(s.last(), ring.last()) -> { ring.addAll(s.reversed().drop(1)); open.removeAt(i); attached = true }
                        same(s.last(), ring.first()) -> { ring.addAll(0, s.dropLast(1)); open.removeAt(i); attached = true }
                        same(s.first(), ring.first()) -> { ring.addAll(0, s.reversed().dropLast(1)); open.removeAt(i); attached = true }
                        else -> continue
                    }
                    break
                }
                if (!attached) break
            }
            if (same(ring.first(), ring.last()) && ring.size >= 4) rings += ring else incomplete = true
        }
        return rings to incomplete
    }

    private fun same(a: GeoPoint, b: GeoPoint) = a.lat == b.lat && a.lon == b.lon

    private fun relationGeometry(e: JSONObject, fetchedAtMs: Long): PlaceGeometry {
        val members = e.optJSONArray("members") ?: return PlaceGeometry(GeometryKind.MISSING, GeometryStatus.MISSING)
        val outers = ArrayList<List<GeoPoint>>(); val inners = ArrayList<List<GeoPoint>>()
        for (i in 0 until members.length()) {
            val m = members.optJSONObject(i) ?: continue
            if (m.optString("type") != "way") continue
            val geo = ringFromMember(m)
            if (geo.size < 2) continue
            when (m.optString("role", "outer")) {
                "inner" -> inners += geo
                else -> outers += geo
            }
        }
        if (outers.isEmpty()) return PlaceGeometry(GeometryKind.MISSING, GeometryStatus.MISSING)
        val (outerRings, outerIncomplete) = assembleRings(outers)
        val (innerRings, innerIncomplete) = assembleRings(inners)
        var incomplete = outerIncomplete || innerIncomplete
        val components = ArrayList<PolygonComponent>()
        val assignedInner = BooleanArray(innerRings.size)
        for (ring in outerRings) {
            val outer = ring.dropLast(1)
            val area = GeoArea.Polygon(outer)
            val holes = ArrayList<List<GeoPoint>>()
            for (j in innerRings.indices) {
                if (!assignedInner[j] && SpatialMath.contains(area, innerRings[j].first())) {
                    assignedInner[j] = true
                    holes += innerRings[j].dropLast(1)
                }
            }
            val comp = SpatialMath.polygonComponent(outer, holes)
            if (comp != null) components += comp else incomplete = true
        }
        // 没有落到任何外环里的内环说明几何不完整，不能当作完整关系。
        if (assignedInner.any { !it }) incomplete = true
        if (components.isEmpty()) return PlaceGeometry(GeometryKind.MULTIPOLYGON, GeometryStatus.INCOMPLETE)
        val status = if (incomplete) GeometryStatus.INCOMPLETE else GeometryStatus.COMPLETE
        return PlaceGeometry(
            GeometryKind.MULTIPOLYGON, status, components,
            displayAnchor = SpatialMath.bestAnchor(GeometryKind.MULTIPOLYGON, null, components),
        )
    }

    private fun geometryOf(e: JSONObject, type: OsmType, fetchedAtMs: Long): PlaceGeometry = when (type) {
        OsmType.NODE -> {
            val p = readPoint(e) ?: return PlaceGeometry(GeometryKind.MISSING, GeometryStatus.MISSING)
            PlaceGeometry(GeometryKind.POINT, GeometryStatus.COMPLETE, point = p, displayAnchor = p)
        }
        OsmType.WAY -> wayGeometry(e)
        OsmType.RELATION -> relationGeometry(e, fetchedAtMs)
    }

    fun parse(raw: String, fetchedAtMs: Long = System.currentTimeMillis()): ParsedEnvironment {
        val root = JSONObject(raw)
        val els = root.optJSONArray("elements") ?: JSONArray()
        val buildings = ArrayList<BuildingPlace>()
        val pois = ArrayList<PoiPlace>()
        val residential = ArrayList<ResidentialArea>()
        val entrances = ArrayList<EntrancePlace>()
        val landuse = ArrayList<LanduseArea>()
        val placeLabels = ArrayList<PlaceLabel>()
        for (i in 0 until els.length()) {
            val e = els.optJSONObject(i) ?: continue
            val t = e.optString("type")
            val id = e.optLong("id", -1L)
            if (id < 0) continue
            val r = ref(t, id, e)
            val tagsObj = e.optJSONObject("tags") ?: JSONObject()
            val tags = HashMap<String, String>()
            for (k in tagsObj.keys()) tags[k] = tagsObj.optString(k)
            val geom = geometryOf(e, r.osmType, fetchedAtMs)
            val name = tags["name"]?.takeIf { it.isNotBlank() }

            if (tags["building"] != null) {
                buildings += BuildingPlace(r, geom, name, tags["building"]?.takeIf { it != "yes" }, tags)
            }
            val cats = PoiCategory.fromTags(tags)
            if (cats.isNotEmpty()) {
                val brand = tags["brand"]?.takeIf { it.isNotBlank() }
                val address = listOfNotNull(tags["addr:street"], tags["addr:housenumber"]).joinToString(" ").takeIf { it.isNotBlank() }
                val complete = name != null && geom.matchPoints.isNotEmpty()
                val completeness = when {
                    geom.matchPoints.isEmpty() -> DataCompleteness.MINIMAL
                    complete -> DataCompleteness.COMPLETE
                    else -> DataCompleteness.PARTIAL
                }
                pois += PoiPlace(
                    ref = r, categories = cats, name = name, brand = brand, geometry = geom,
                    address = address, openingHoursRaw = tags["opening_hours"]?.takeIf { it.isNotBlank() },
                    operatingStatus = OperatingStatus.UNKNOWN, completeness = completeness, fetchedAtMs = fetchedAtMs,
                    rawKind = listOf("shop", "amenity", "tourism", "leisure", "office", "healthcare", "railway", "highway")
                        .firstNotNullOfOrNull { key -> tags[key]?.takeIf { it.isNotBlank() }?.let { "$key=$it" } },
                    rawTags = tags,
                )
            }
            val areaKind = when {
                tags["landuse"] != null -> "landuse=${tags["landuse"]}"
                tags["natural"] != null -> "natural=${tags["natural"]}"
                tags["leisure"] != null && geom.components.isNotEmpty() -> "leisure=${tags["leisure"]}"
                else -> null
            }
            if (areaKind != null && geom.components.isNotEmpty()) {
                val area = LanduseArea(r, geom, areaKind, name, tags)
                landuse += area
                if (tags["landuse"] == "residential") residential += ResidentialArea(r, geom, name, tags)
            }
            if (tags["entrance"] != null) {
                val p = geom.point ?: geom.displayAnchor ?: continue
                entrances += EntrancePlace(r, p, tags["entrance"], tags["building:part"].takeIf { it != null }, name, tags)
            }
            if (tags["place"] != null && name != null) {
                val p = geom.point ?: geom.displayAnchor ?: continue
                placeLabels += PlaceLabel(r, tags["place"]!!, name, p, tags)
            }
        }
        return ParsedEnvironment(buildings, pois, residential, entrances, landuse, placeLabels)
    }
}
