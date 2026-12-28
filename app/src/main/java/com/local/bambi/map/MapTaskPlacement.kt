package com.local.bambi.map

/**
 * 论坛户外任务的本机落点：从地图环境层 / 离线包里的真实 POI 中挑最近的匹配候选。
 * 纯逻辑（不依赖 Android），供 MapScreen 使用并可做 JVM 测试。
 *
 * 只有在没有任何可用 POI（没环境数据、没离线包、或附近没有匹配类别）时，
 * 地图页才回退到按帖子 id 生成的模拟落点。
 */
object MapTaskPlacement {
    /** 任务没有指定具体类别时的默认户外候选类别（商店、餐饮、交通、公园等公共地点）。 */
    val DEFAULT_CATEGORIES: Set<PoiCategory> = setOf(
        PoiCategory.CONVENIENCE, PoiCategory.SUPERMARKET, PoiCategory.CAFE,
        PoiCategory.RESTAURANT, PoiCategory.PARK, PoiCategory.MALL,
        PoiCategory.SUBWAY, PoiCategory.BUS_STOP, PoiCategory.TOILETS,
    )

    const val DEFAULT_SEARCH_RADIUS_M = 3000.0

    /**
     * 在 places 中挑一个离 origin 最近、类别匹配、几何完整（matchPoints 非空）且不超过
     * maxRadiusM 的 POI。requestedCategories 为空时用 [DEFAULT_CATEGORIES]。
     */
    fun pick(
        places: List<PoiPlace>,
        requestedCategories: Set<PoiCategory>,
        origin: GeoPoint,
        maxRadiusM: Double = DEFAULT_SEARCH_RADIUS_M,
    ): PoiPlace? {
        val cats = requestedCategories.ifEmpty { DEFAULT_CATEGORIES }
        return places.asSequence()
            .filter { place -> place.geometry.matchPoints.isNotEmpty() && place.categories.any { it in cats } }
            .mapNotNull { place ->
                val d = place.geometry.matchPoints.minOf { SpatialMath.distanceM(origin, it) }
                if (d <= maxRadiusM) place to d else null
            }
            .minByOrNull { it.second }
            ?.first
    }

    /** 选中 POI 的落点：其 matchPoints 中离 origin 最近的那个（面为内部点、线为长度中点）。 */
    fun anchorPoint(place: PoiPlace, origin: GeoPoint): GeoPoint? =
        place.geometry.matchPoints.minByOrNull { SpatialMath.distanceM(origin, it) }
}
