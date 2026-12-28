package com.local.bambi.map

import org.json.JSONObject

data class DecodedEnvironmentEnvelope(
    val layer: EnvironmentLayer,
    val queryVersion: Int,
    val fetchedAtMs: Long,
    val responseJson: String,
)

/**
 * v2 环境层缓存信封的纯 JVM 编解码/校验（不依赖 Android Context）。
 * 只有 schemaVersion=2、层一致、queryVersion 一致且响应为合法 JSON 才接受；
 * 其它一律返回 null，由 MapEnvironmentStore 当缓存 miss 处理。
 */
object MapEnvironmentCacheCodec {
    const val SCHEMA_VERSION = 2
    private const val SCHEMA_KEY = "schemaVersion"

    fun encode(
        layer: EnvironmentLayer,
        centerLat: Double,
        centerLon: Double,
        radiusM: Int,
        fetchedAtMs: Long,
        sanitizedJson: String,
    ): String = JSONObject().apply {
        put(SCHEMA_KEY, SCHEMA_VERSION)
        put("layer", layer.id)
        put("queryVersion", layer.queryVersion)
        put("center", org.json.JSONArray().put(centerLat).put(centerLon))
        put("radiusM", radiusM)
        put("fetchedAt", fetchedAtMs)
        put("attribution", "© OpenStreetMap contributors (ODbL)")
        put("responseJson", sanitizedJson)
    }.toString()

    fun decode(expectedLayer: EnvironmentLayer, text: String): DecodedEnvironmentEnvelope? = runCatching {
        val doc = JSONObject(text)
        if (doc.optInt(SCHEMA_KEY, -1) != SCHEMA_VERSION) return null
        if (doc.optString("layer") != expectedLayer.id) return null
        val qv = doc.optInt("queryVersion", -1)
        if (qv != expectedLayer.queryVersion) return null
        val response = doc.optString("responseJson")
        if (response.isBlank()) return null
        // 至少确认响应是带 elements 数组的合法 Overpass JSON 对象。
        val root = JSONObject(response)
        if (root.optJSONArray("elements") == null) return null
        DecodedEnvironmentEnvelope(expectedLayer, qv, doc.optLong("fetchedAt", 0L), response)
    }.getOrNull()
}
