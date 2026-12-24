package com.local.bambi.immersive

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * 壁纸包可选裁剪提示（pack.json 的 wallpapers 字段）。
 *
 *  - focusX / focusY：0..1，裁切时保留的焦点（0.5 = 居中；越大越靠右/下）。
 *  - fit：cover（铺满，默认）或 contain（完整显示，上下/左右黑边）。
 *  - crop：[left, top, right, bottom]（0..1，相对原图）；给出时先限定到这块区域再按 fit 处理。
 *
 * 没有元数据时按旧的居中 cover 处理。
 */
data class WallCrop(
    val focusX: Float = 0.5f,
    val focusY: Float = 0.5f,
    val fit: String = FIT_COVER,
    val crop: List<Float>? = null,
) {
    companion object {
        const val FIT_COVER = "cover"
        const val FIT_CONTAIN = "contain"

        fun parse(o: JSONObject?): WallCrop? {
            if (o == null) return null
            if (!o.has("focusX") && !o.has("focusY") && !o.has("fit") && !o.has("crop")) return null
            val fx = o.optDouble("focusX", 0.5).let {
                if (it.isFinite()) it.toFloat().coerceIn(0f, 1f) else 0.5f
            }
            val fy = o.optDouble("focusY", 0.5).let {
                if (it.isFinite()) it.toFloat().coerceIn(0f, 1f) else 0.5f
            }
            val fit = o.optString("fit", FIT_COVER).trim().lowercase(Locale.ROOT)
                .let { if (it == FIT_CONTAIN) FIT_CONTAIN else FIT_COVER }
            val arr = o.optJSONArray("crop")
            var crop: List<Float>? = null
            if (arr != null && arr.length() == 4) {
                val v = (0 until 4).map { arr.optDouble(it, Double.NaN).toFloat() }
                if (v.all { it.isFinite() }) {
                    val l = v[0].coerceIn(0f, 1f)
                    val t = v[1].coerceIn(0f, 1f)
                    val r = v[2].coerceIn(0f, 1f)
                    val b = v[3].coerceIn(0f, 1f)
                    if (r > l && b > t) crop = listOf(l, t, r, b)
                }
            }
            return WallCrop(fx, fy, fit, crop)
        }
    }

    fun toJson(): JSONObject {
        val o = JSONObject()
            .put("focusX", focusX.toDouble())
            .put("focusY", focusY.toDouble())
            .put("fit", fit)
        crop?.let {
            val a = JSONArray()
            it.forEach { v -> a.put(v.toDouble()) }
            o.put("crop", a)
        }
        return o
    }
}
