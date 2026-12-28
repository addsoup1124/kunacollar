package com.local.bambi.map

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * 任务地图落点（POI 目标）的本地持久化。
 *
 * 同一任务首次匹配到真实 POI 后固定下来：保存 POI 标识（source:sourceId）、落点坐标、
 * 显示名和当时的任务类别。之后用户移动、切后台、进程重启都优先恢复同一个落点，
 * 不会因为 GPS 抖动重新选一个店；只有任务类别变化、或离开该区域过远时才重新匹配。
 */
data class SavedTaskTarget(
    val placeRef: String,
    val lat: Double,
    val lon: Double,
    val label: String? = null,
    val categories: List<String> = emptyList(),
)

object TaskTargetStore {
    private const val PREFS = "bambi_task_targets"
    private const val KEY_PREFIX = "target_"

    fun load(ctx: Context, postId: String): SavedTaskTarget? = runCatching {
        val raw = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_PREFIX + postId, null) ?: return null
        val o = JSONObject(raw)
        val lat = o.optDouble("lat", Double.NaN)
        val lon = o.optDouble("lon", Double.NaN)
        if (!GeoPoint(lat, lon).isValid()) return null
        val ref = o.optString("placeRef")
        if (ref.isBlank()) return null
        val cats = o.optJSONArray("categories")?.let { a ->
            (0 until a.length()).mapNotNull { i -> a.optString(i).takeIf { it.isNotBlank() } }
        } ?: emptyList()
        SavedTaskTarget(ref, lat, lon, o.optString("label").takeIf { it.isNotBlank() }, cats)
    }.getOrNull()

    fun save(ctx: Context, postId: String, target: SavedTaskTarget) {
        runCatching {
            val o = JSONObject().apply {
                put("placeRef", target.placeRef)
                put("lat", target.lat)
                put("lon", target.lon)
                put("label", target.label ?: "")
                put("categories", JSONArray(target.categories))
            }
            ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putString(KEY_PREFIX + postId, o.toString()).apply()
        }
    }

    fun clear(ctx: Context, postId: String) {
        runCatching {
            ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().remove(KEY_PREFIX + postId).apply()
        }
    }
}
