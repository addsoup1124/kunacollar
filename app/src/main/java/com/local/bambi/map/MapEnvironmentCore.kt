package com.local.bambi.map

import java.util.UUID
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * 地图环境层纯模型与空间能力（不依赖 Android/Compose，供 JVM 测试）。
 * 设计契约见 docs/地图环境层设计.md；OSM 原始标识和精确坐标只留在地图内部，
 * 任务层只拿到本地不透明 PlaceRef 与展示摘要。
 */

enum class OsmType { NODE, WAY, RELATION }

data class OsmObjectRef(
    val osmType: OsmType,
    val osmId: Long,
    val osmVersion: Int = 0,
    val osmTimestamp: String? = null,
    /** 数据来源：osm（默认）或 public-snapshot / fsq / overture 等非 OSM 快照。 */
    val source: String = "osm",
    /** 原始来源里的地点标识；非 OSM 来源用它定位，不再伪装成 OSM node。 */
    val sourceId: String? = null,
) {
    /** 仅地图内部/诊断使用的 OSM 组合标识；不是给任务/论坛的 PlaceRef。 */
    val osmRef: String get() =
        if (source == "osm") "osm:${osmType.name.lowercase()}:$osmId"
        else "$source:${sourceId ?: osmId}"
}

data class GeoPoint(val lat: Double, val lon: Double) {
    fun isValid(): Boolean = lat in -90.0..90.0 && lon in -180.0..180.0 && lat.isFinite() && lon.isFinite()
}

enum class GeometryStatus { COMPLETE, INCOMPLETE, MISSING }
enum class GeometryKind { POINT, POLYGON, MULTIPOLYGON, LINE, MISSING }

/**
 * 一个有效面（multipolygon 的一个连通分量）。洞必须排除；interiorPoint 保证落在有效面内。
 */
data class PolygonComponent(
    val outer: List<GeoPoint>,
    val holes: List<List<GeoPoint>> = emptyList(),
    val interiorPoint: GeoPoint? = null,
    val areaM2: Double = 0.0,
)

data class PlaceGeometry(
    val kind: GeometryKind,
    val status: GeometryStatus,
    val components: List<PolygonComponent> = emptyList(),
    val point: GeoPoint? = null,
    val line: List<GeoPoint> = emptyList(),
    val displayAnchor: GeoPoint? = SpatialMath.bestAnchor(kind, point, components),
) {
    /**
     * 用于范围匹配的位置：点直接使用；面使用各连通分量内部点；不跨分量取整体质心。
     * **只有几何完整（COMPLETE）的对象才参与匹配**——残缺的多边形/多段线可能把不完整的位置
     * 当成可靠位置，与设计契约不符。
     */
    val matchPoints: List<GeoPoint> get() {
        if (status != GeometryStatus.COMPLETE) return emptyList()
        return when (kind) {
            GeometryKind.POINT -> listOfNotNull(point?.takeIf { it.isValid() })
            GeometryKind.POLYGON, GeometryKind.MULTIPOLYGON ->
                components.mapNotNull { it.interiorPoint?.takeIf { p -> p.isValid() } }
            GeometryKind.LINE -> listOfNotNull(SpatialMath.lineMidpoint(line)?.takeIf { it.isValid() })
            GeometryKind.MISSING -> emptyList()
        }
    }
}

/** 首版内部稳定类别（独立于 OSM 原始 tag）。新增类别需更新映射表与测试。 */
enum class PoiCategory(val id: String) {
    SUPERMARKET("shopping.supermarket"),
    CONVENIENCE("shopping.convenience"),
    MALL("shopping.mall"),
    DEPARTMENT_STORE("shopping.department_store"),
    PHARMACY("shopping.pharmacy"),
    RESTAURANT("food.restaurant"),
    CAFE("food.cafe"),
    FAST_FOOD("food.fast_food"),
    SUBWAY("transport.subway"),
    BUS_STOP("transport.bus_stop"),
    TRAIN_STATION("transport.train_station"),
    PARKING("transport.parking"),
    PARK("public.park"),
    TOILETS("public.toilets"),
    LIBRARY("public.library"),
    HOSPITAL("public.hospital"),
    BAKERY("shopping.bakery"),
    DELI("shopping.deli"),
    BUTCHER("shopping.butcher"),
    SEAFOOD("shopping.seafood"),
    GREENGROCER("shopping.greengrocer"),
    FURNITURE("shopping.furniture"),
    CLOTHING("shopping.clothing"),
    ELECTRONICS("shopping.electronics"),
    BOOKS("shopping.books"),
    HAIRDRESSER("shopping.hairdresser"),
    BEAUTY("shopping.beauty"),
    MASSAGE("shopping.massage"),
    TRAVEL_AGENCY("shopping.travel_agency"),
    OTHER_SHOP("shopping.other"),
    BAR("food.bar"),
    PUB("food.pub"),
    ICE_CREAM("food.ice_cream"),
    FERRY_TERMINAL("transport.ferry_terminal"),
    BICYCLE_PARKING("transport.bicycle_parking"),
    COMMUNITY_CENTRE("public.community_centre"),
    PLACE_OF_WORSHIP("public.place_of_worship"),
    SCHOOL("public.school"),
    UNIVERSITY("public.university"),
    KINDERGARTEN("public.kindergarten"),
    POST_OFFICE("public.post_office"),
    POLICE("public.police"),
    GOVERNMENT_OFFICE("public.government_office"),
    HOTEL("tourism.hotel"),
    MUSEUM("tourism.museum"),
    CINEMA("leisure.cinema"),
    ATTRACTION("tourism.attraction"),
    SPORTS_CENTRE("leisure.sports_centre"),
    FITNESS_CENTRE("leisure.fitness_centre"),
    PLAYGROUND("leisure.playground"),
    STADIUM("leisure.stadium"),
    OFFICE("office.other"),
    OTHER_AMENITY("amenity.other"),
    OTHER_TOURISM("tourism.other"),
    OTHER_LEISURE("leisure.other"),
    OTHER("poi.other");

    companion object {
        fun fromId(id: String): PoiCategory? = entries.firstOrNull { it.id == id }

        /**
         * OSM tags -> 内部类别。建筑用途（building=supermarket）不算超市 POI；
         * 只有明确的 POI 标签才映射。冲突时保留集合，主类别由 [primaryCategory] 固定顺序选。
         */
        fun fromTags(tags: Map<String, String>): Set<PoiCategory> {
            val out = LinkedHashSet<PoiCategory>()
            when (tags["shop"]) {
                "supermarket" -> out += SUPERMARKET
                "convenience" -> out += CONVENIENCE
                "mall" -> out += MALL
                "department_store" -> out += DEPARTMENT_STORE
                "chemist" -> out += PHARMACY
                "bakery" -> out += BAKERY
                "deli" -> out += DELI
                "butcher" -> out += BUTCHER
                "seafood" -> out += SEAFOOD
                "greengrocer" -> out += GREENGROCER
                "furniture" -> out += FURNITURE
                "clothes" -> out += CLOTHING
                "electronics" -> out += ELECTRONICS
                "books" -> out += BOOKS
                "hairdresser" -> out += HAIRDRESSER
                "beauty" -> out += BEAUTY
                "massage" -> out += MASSAGE
                "travel_agency" -> out += TRAVEL_AGENCY
                else -> if (!tags["shop"].isNullOrBlank()) out += OTHER_SHOP
            }
            when (tags["amenity"]) {
                "pharmacy" -> out += PHARMACY
                "restaurant" -> out += RESTAURANT
                "cafe" -> out += CAFE
                "fast_food" -> out += FAST_FOOD
                "bar" -> out += BAR
                "pub" -> out += PUB
                "ice_cream" -> out += ICE_CREAM
                "parking" -> out += PARKING
                "toilets" -> out += TOILETS
                "library" -> out += LIBRARY
                "hospital" -> out += HOSPITAL
                "community_centre" -> out += COMMUNITY_CENTRE
                "place_of_worship" -> out += PLACE_OF_WORSHIP
                "school" -> out += SCHOOL
                "university" -> out += UNIVERSITY
                "kindergarten" -> out += KINDERGARTEN
                "post_office" -> out += POST_OFFICE
                "police" -> out += POLICE
                "ferry_terminal" -> out += FERRY_TERMINAL
                "bicycle_parking" -> out += BICYCLE_PARKING
                "bench", "waste_basket", "drinking_water", "shelter" -> Unit
                else -> if (!tags["amenity"].isNullOrBlank()) out += OTHER_AMENITY
            }
            when (tags["railway"]) {
                "subway_entrance" -> out += SUBWAY
                "station" -> if (tags["station"] == "subway") out += SUBWAY else if (tags["station"] == "train" || tags["station"].isNullOrBlank()) out += TRAIN_STATION
            }
            if (tags["highway"] == "bus_stop" || (tags["public_transport"] == "platform" && tags["bus"] == "yes")) {
                out += BUS_STOP
            }
            if (tags["station"] == "subway") out += SUBWAY
            if (tags["station"] == "train") out += TRAIN_STATION
            if (tags["leisure"] == "park") out += PARK
            if (tags["leisure"] == "fitness_centre") out += FITNESS_CENTRE
            if (tags["leisure"] == "sports_centre") out += SPORTS_CENTRE
            if (tags["leisure"] == "playground") out += PLAYGROUND
            if (tags["leisure"] == "stadium") out += STADIUM
            if (tags["leisure"] == "cinema") out += CINEMA
            if (!tags["leisure"].isNullOrBlank() && out.none { it == PARK || it.id.startsWith("leisure.") }) out += OTHER_LEISURE
            when (tags["tourism"]) {
                "hotel" -> out += HOTEL
                "museum" -> out += MUSEUM
                "attraction" -> out += ATTRACTION
                "viewpoint", "gallery", "zoo", "theme_park", "information" -> out += OTHER_TOURISM
                else -> if (!tags["tourism"].isNullOrBlank()) out += OTHER_TOURISM
            }
            if (!tags["office"].isNullOrBlank()) {
                if (tags["office"] == "government") out += GOVERNMENT_OFFICE else out += OFFICE
            }
            if (!tags["craft"].isNullOrBlank() || !tags["historic"].isNullOrBlank()) out += OTHER
            if (tags["healthcare"] == "hospital") out += HOSPITAL
            return out
        }
    }
}

enum class OperatingStatus { OPEN_BY_HOURS, CLOSED_BY_HOURS, UNKNOWN }
enum class DataCompleteness { COMPLETE, PARTIAL, MINIMAL }
enum class VerificationStatus { UNVERIFIED }

data class PoiPlace(
    val ref: OsmObjectRef,
    val categories: Set<PoiCategory>,
    val name: String? = null,
    val brand: String? = null,
    val geometry: PlaceGeometry,
    val address: String? = null,
    val openingHoursRaw: String? = null,
    val operatingStatus: OperatingStatus = OperatingStatus.UNKNOWN,
    val completeness: DataCompleteness = DataCompleteness.PARTIAL,
    val fetchedAtMs: Long = 0L,
    val buildingOsmRef: String? = null,
    /** 原始 OSM 主标签（如 shop=furniture），用于详情兜底与调试；不用于隐私边界外传。 */
    val rawKind: String? = null,
    /** 原始 tags 完整保留（本地归一化模型），由渲染/任务层按需选择字段。 */
    val rawTags: Map<String, String> = emptyMap(),
) {
    val primaryCategory: PoiCategory? get() = PoiCategory.entries.firstOrNull { it in categories }
    val displayName: String get() = name?.takeIf { it.isNotBlank() } ?: brand?.takeIf { it.isNotBlank() } ?: "未命名地点"
}

data class BuildingPlace(
    val ref: OsmObjectRef,
    val geometry: PlaceGeometry,
    val name: String? = null,
    val buildingKind: String? = null,
    val rawTags: Map<String, String> = emptyMap(),
)

data class ResidentialArea(
    val ref: OsmObjectRef,
    val geometry: PlaceGeometry,
    val name: String? = null,
    val rawTags: Map<String, String> = emptyMap(),
)

data class LanduseArea(
    val ref: OsmObjectRef,
    val geometry: PlaceGeometry,
    val kind: String,
    val name: String? = null,
    val rawTags: Map<String, String> = emptyMap(),
)

data class EntrancePlace(
    val ref: OsmObjectRef,
    val point: GeoPoint,
    val entranceType: String? = null,
    val buildingOsmRef: String? = null,
    val name: String? = null,
    val rawTags: Map<String, String> = emptyMap(),
)

data class PlaceLabel(
    val ref: OsmObjectRef,
    val kind: String,
    val name: String? = null,
    val point: GeoPoint? = null,
    val rawTags: Map<String, String> = emptyMap(),
)

data class IndoorFeature(
    val ref: OsmObjectRef,
    val kind: String,
    val level: String? = null,
    val geometry: PlaceGeometry,
)

enum class PoiDisplayMode { ICON_ONLY, SHOW_NAMES }

sealed interface GeoArea {
    data class Circle(val center: GeoPoint, val radiusM: Double) : GeoArea
    data class Polygon(val outer: List<GeoPoint>, val holes: List<List<GeoPoint>> = emptyList()) : GeoArea
}

data class LocationSample(val point: GeoPoint, val accuracyM: Double)

enum class BoundaryRelation { INSIDE, OUTSIDE, BORDERLINE }

data class CandidateResult(
    val placeRef: String,
    val categories: Set<PoiCategory>,
    val label: String?,
    val distanceM: Double?,
    val boundaryRelation: BoundaryRelation,
    val approximateLocation: Boolean,
)

data class EnvironmentMatch(
    val candidates: List<CandidateResult>,
    val usedLocalSearch: Boolean,
    val uncertainRadius: Boolean,
)

/**
 * 地图内部的不透明引用注册表。PlaceRef 随机生成、不含 osmType/osmId/坐标，
 * 只在本机会话解析回内部对象；任务 DTO 永远只拿 opaque ref。
 */
class PlaceRefRegistry {
    private val toOsm = HashMap<String, OsmObjectRef>()
    private val toToken = HashMap<OsmObjectRef, String>()

    fun tokenFor(ref: OsmObjectRef): String = toToken.getOrPut(ref) {
        // 128-bit 随机 UUID 去掉符号；并非从 OSM ID 推导，不能反查原对象。
        UUID.randomUUID().toString().replace("-", "") + UUID.randomUUID().toString().replace("-", "").take(0)
    }.also { token -> toOsm[token] = ref }

    internal fun resolve(token: String): OsmObjectRef? = toOsm[token]
    fun reset() { toOsm.clear(); toToken.clear() }
}

object MapPresentation {
    /** IconOnly 时地图标签不露出名称/品牌；ShowNames 时显示；详情卡始终可看名称。 */
    fun mapLabel(place: PoiPlace, mode: PoiDisplayMode): String? = when (mode) {
        PoiDisplayMode.ICON_ONLY -> null
        PoiDisplayMode.SHOW_NAMES -> place.displayName
    }

    fun detailsLabel(place: PoiPlace): String = place.displayName
}

object SpatialMath {
    const val M_PER_DEG_LAT = 111_320.0
    private const val EARTH_RADIUS_M = 6_371_000.0

    data class LocalPoint(val x: Double, val y: Double)

    fun project(point: GeoPoint, origin: GeoPoint): LocalPoint {
        val lonDelta = ((point.lon - origin.lon + 540.0) % 360.0) - 180.0
        return LocalPoint(
            lonDelta * M_PER_DEG_LAT * cos(Math.toRadians(origin.lat)),
            (point.lat - origin.lat) * M_PER_DEG_LAT,
        )
    }

    fun unproject(local: LocalPoint, origin: GeoPoint): GeoPoint = GeoPoint(
        origin.lat + local.y / M_PER_DEG_LAT,
        origin.lon + local.x / (M_PER_DEG_LAT * cos(Math.toRadians(origin.lat))),
    )

    fun distanceM(a: GeoPoint, b: GeoPoint): Double {
        val dLat = Math.toRadians(b.lat - a.lat)
        val dLon = Math.toRadians(b.lon - a.lon)
        val h = kotlin.math.sin(dLat / 2) * kotlin.math.sin(dLat / 2) +
            cos(Math.toRadians(a.lat)) * cos(Math.toRadians(b.lat)) *
            kotlin.math.sin(dLon / 2) * kotlin.math.sin(dLon / 2)
        return EARTH_RADIUS_M * 2 * kotlin.math.atan2(sqrt(h), sqrt(1 - h))
    }

    private fun signedArea(points: List<LocalPoint>): Double {
        var s = 0.0
        for (i in points.indices) {
            val a = points[i]; val b = points[(i + 1) % points.size]
            s += a.x * b.y - b.x * a.y
        }
        return s / 2.0
    }

    private fun centroid(points: List<LocalPoint>): LocalPoint? {
        val area = signedArea(points)
        if (abs(area) < 1e-9) return null
        var cx = 0.0; var cy = 0.0
        for (i in points.indices) {
            val a = points[i]; val b = points[(i + 1) % points.size]
            val cross = a.x * b.y - b.x * a.y
            cx += (a.x + b.x) * cross; cy += (a.y + b.y) * cross
        }
        return LocalPoint(cx / (6 * area), cy / (6 * area))
    }

    /** 射线法；边界点也视为在区域内。holes 中任一包含则排除。 */
    fun localContains(points: List<LocalPoint>, p: LocalPoint): Boolean {
        if (points.size < 3) return false
        if (onBoundary(points, p)) return true
        var inside = false
        for (i in 0 until points.size) {
            val a = points[i]; val b = points[(i + 1) % points.size]
            val intersect = ((a.y > p.y) != (b.y > p.y)) &&
                (p.x < (b.x - a.x) * (p.y - a.y) / (b.y - a.y) + a.x)
            if (intersect) inside = !inside
        }
        return inside
    }

    private fun onBoundary(points: List<LocalPoint>, p: LocalPoint, eps: Double = 1e-8): Boolean =
        points.indices.any { i -> distanceToSegment(p, points[i], points[(i + 1) % points.size]) <= eps }

    private fun distanceToSegment(p: LocalPoint, a: LocalPoint, b: LocalPoint): Double {
        val dx = b.x - a.x; val dy = b.y - a.y
        val len2 = dx * dx + dy * dy
        if (len2 < 1e-12) return sqrt((p.x - a.x) * (p.x - a.x) + (p.y - a.y) * (p.y - a.y))
        val t = (((p.x - a.x) * dx + (p.y - a.y) * dy) / len2).coerceIn(0.0, 1.0)
        val qx = a.x + t * dx; val qy = a.y + t * dy
        return sqrt((p.x - qx) * (p.x - qx) + (p.y - qy) * (p.y - qy))
    }

    fun polygonAreaM2(outer: List<GeoPoint>): Double {
        val origin = GeoPoint(outer.firstOrNull()?.lat ?: 0.0, outer.firstOrNull()?.lon ?: 0.0)
        return abs(signedArea(outer.map { project(it, origin) }))
    }

    fun polygonComponent(outer: List<GeoPoint>, holes: List<List<GeoPoint>> = emptyList()): PolygonComponent? {
        if (outer.size < 3) return null
        val origin = GeoPoint(outer[0].lat, outer[0].lon)
        val o = outer.map { project(it, origin) }
        val hs = holes.filter { it.size >= 3 }.map { h -> h.map { project(it, origin) } }
        val area = abs(signedArea(o))
        if (area < 1e-6) return null
        val interior = interiorPointLocal(o, hs)?.let { unproject(it, origin) } ?: return null
        return PolygonComponent(outer, holes.filter { it.size >= 3 }, interior, area)
    }

    /** 保证在有效面内（不在洞内）的内部点；凹多边形质心在外部时逐扫描线找最长有效区间中点。 */
    private fun interiorPointLocal(outer: List<LocalPoint>, holes: List<List<LocalPoint>>): LocalPoint? {
        val c = centroid(outer)
        if (c != null && containsPolygonLocal(outer, holes, c)) return c
        val minY = outer.minOf { it.y }; val maxY = outer.maxOf { it.y }
        if (maxY - minY < 1e-9) return null
        val steps = 32
        for (step in 1 until steps) {
            val y = minY + (maxY - minY) * step / steps
            val xs = ArrayList<Double>()
            fun addRing(r: List<LocalPoint>) {
                for (i in r.indices) {
                    val a = r[i]; val b = r[(i + 1) % r.size]
                    if ((a.y > y) == (b.y > y)) continue
                    xs += a.x + (y - a.y) * (b.x - a.x) / (b.y - a.y)
                }
            }
            addRing(outer); holes.forEach(::addRing)
            xs.sort()
            var best: LocalPoint? = null; var bestLen = 0.0
            var i = 0
            while (i + 1 < xs.size) {
                val mid = LocalPoint((xs[i] + xs[i + 1]) / 2.0, y)
                if (containsPolygonLocal(outer, holes, mid)) {
                    val len = abs(xs[i + 1] - xs[i])
                    if (len > bestLen) { bestLen = len; best = mid }
                }
                i += 2
            }
            if (best != null) return best
        }
        return null
    }

    private fun containsPolygonLocal(outer: List<LocalPoint>, holes: List<List<LocalPoint>>, p: LocalPoint): Boolean {
        if (!localContains(outer, p)) return false
        return holes.none { localContains(it, p) && !onBoundary(it, p) }
    }

    fun contains(area: GeoArea, point: GeoPoint): Boolean = when (area) {
        is GeoArea.Circle -> distanceM(area.center, point) <= area.radiusM
        is GeoArea.Polygon -> containsPolygon(area, point)
    }

    fun containsPolygon(area: GeoArea.Polygon, point: GeoPoint): Boolean {
        if (area.outer.size < 3) return false
        val origin = area.outer[0]
        val o = area.outer.map { project(it, origin) }
        val hs = area.holes.filter { it.size >= 3 }.map { h -> h.map { project(it, origin) } }
        return containsPolygonLocal(o, hs, project(point, origin))
    }

    fun distanceToCircleBoundaryMeters(area: GeoArea.Circle, point: GeoPoint): Double =
        abs(distanceM(area.center, point) - area.radiusM)

    fun distanceToPolygonBoundaryMeters(area: GeoArea.Polygon, point: GeoPoint): Double {
        if (area.outer.size < 3) return Double.POSITIVE_INFINITY
        val origin = area.outer[0]
        val p = project(point, origin)
        fun ringDist(ring: List<GeoPoint>): Double {
            val l = ring.map { project(it, origin) }
            return l.indices.minOfOrNull { i -> distanceToSegment(p, l[i], l[(i + 1) % l.size]) } ?: Double.POSITIVE_INFINITY
        }
        return (listOf(ringDist(area.outer)) + area.holes.filter { it.size >= 3 }.map(::ringDist)).minOrNull() ?: Double.POSITIVE_INFINITY
    }

    /** 折线按长度的中点（落在折线上），不是首尾两点的几何中点。 */
    fun lineMidpoint(line: List<GeoPoint>): GeoPoint? {
        if (line.isEmpty()) return null
        if (line.size == 1) return line[0]
        var total = 0.0
        for (i in 0 until line.size - 1) total += distanceM(line[i], line[i + 1])
        if (total <= 0.0) return line[0]
        val half = total / 2.0
        var walked = 0.0
        for (i in 0 until line.size - 1) {
            val d = distanceM(line[i], line[i + 1])
            if (d > 0.0 && walked + d >= half) {
                val t = ((half - walked) / d).coerceIn(0.0, 1.0)
                return GeoPoint(
                    line[i].lat + (line[i + 1].lat - line[i].lat) * t,
                    line[i].lon + (line[i + 1].lon - line[i].lon) * t,
                )
            }
            walked += d
        }
        return line.last()
    }

    fun bestAnchor(kind: GeometryKind, point: GeoPoint?, components: List<PolygonComponent>): GeoPoint? = when (kind) {
        GeometryKind.POINT -> point
        GeometryKind.POLYGON, GeometryKind.MULTIPOLYGON ->
            components.maxByOrNull { it.areaM2 }?.interiorPoint ?: components.firstOrNull()?.interiorPoint
        GeometryKind.LINE -> null
        GeometryKind.MISSING -> null
    }
}

object PoiMatcher {
    const val DEFAULT_LOCAL_RADIUS_M = 1000.0
    const val LOW_ACCURACY_M = 100.0

    /**
     * 按任务条件匹配候选。area 非空时严格使用任务范围；为空时才用本地当前位置。
     * 不返回精确坐标/OSM ID；distanceM 只用于距离摘要。
     */
    fun match(
        places: List<PoiPlace>,
        registry: PlaceRefRegistry,
        requestedCategories: Set<PoiCategory>,
        area: GeoArea? = null,
        location: LocationSample? = null,
        localRadiusM: Double = DEFAULT_LOCAL_RADIUS_M,
        displayMode: PoiDisplayMode = PoiDisplayMode.ICON_ONLY,
        nowMs: Long? = null,
    ): EnvironmentMatch {
        val effectiveArea = area ?: location?.let { GeoArea.Circle(it.point, localRadiusM) }
            ?: return EnvironmentMatch(emptyList(), usedLocalSearch = true, uncertainRadius = false)
        val accuracy = location?.accuracyM ?: 0.0
        val uncertainRadius = area == null && accuracy > LOW_ACCURACY_M
        val candidates = ArrayList<CandidateResult>()
        for (place in places) {
            if (requestedCategories.isNotEmpty() && place.categories.none { it in requestedCategories }) continue
            val points = place.geometry.matchPoints
            if (points.isEmpty()) continue
            val inside = points.any { SpatialMath.contains(effectiveArea, it) }
            if (!inside && area == null) continue
            if (!inside) continue
            val borderline = points.any { p ->
                val bd = when (effectiveArea) {
                    is GeoArea.Circle -> SpatialMath.distanceToCircleBoundaryMeters(effectiveArea, p)
                    is GeoArea.Polygon -> SpatialMath.distanceToPolygonBoundaryMeters(effectiveArea, p)
                }
                accuracy > 0 && bd <= accuracy
            }
            // 距离先取候选点到用户的直线距离；任务没有定位时不计算。
            val dist = location?.let { loc ->
                points.minOfOrNull { p -> SpatialMath.distanceM(loc.point, p) }
            }
            val token = registry.tokenFor(place.ref)
            candidates += CandidateResult(
                placeRef = token,
                categories = place.categories,
                label = MapPresentation.mapLabel(place, displayMode),
                distanceM = dist,
                boundaryRelation = if (borderline) BoundaryRelation.BORDERLINE else BoundaryRelation.INSIDE,
                approximateLocation = uncertainRadius || borderline,
            )
        }
        return EnvironmentMatch(
            candidates = candidates.sortedBy { it.distanceM ?: Double.MAX_VALUE },
            usedLocalSearch = area == null,
            uncertainRadius = uncertainRadius,
        )
    }
}
