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
 *
 * 记录的生命周期跟任务本身走：任务完成时保留（供回顾已完成任务的地点），
 * 删除帖子/清空论坛/重新接取时清除；`prune` 兜底只清理已不在任务库（accepted=1）里的孤儿记录。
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

    /** 清空所有任务目标（清空论坛等场景）。 */
    fun clearAll(ctx: Context) {
        runCatching {
            ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().clear().apply()
        }
    }

    /**
     * 清理孤儿记录：只保留仍处于「已接取」状态的任务目标（含已完成，供回顾查看地点）。
     * 删除帖子/清空论坛时由调用方即时清理；这里作为兜底，也覆盖旧版本留下的历史记录。
     */
    fun prune(ctx: Context, keepPostIds: Set<String>) {
        runCatching {
            val prefs = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val stale = prefs.all.keys.filter { it.startsWith(KEY_PREFIX) && it.removePrefix(KEY_PREFIX) !in keepPostIds }
            if (stale.isNotEmpty()) {
                val e = prefs.edit()
                stale.forEach { e.remove(it) }
                e.apply()
            }
        }
    }
}
