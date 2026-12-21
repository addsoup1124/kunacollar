package com.local.bambi.immersive

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONObject

/**
 * 「刺激时间轴」：提前算好的响度包络，播放时按位置读。
 *
 * 由 `tools/stim_timeline.mjs` 离线生成（ffmpeg 解码 → 每 0.5 秒 RMS），
 * 打进 `assets/stim/timeline.json`。**不抓手机音频**（抓不到），只回放提前算好的曲线。
 *
 * 每格两个数：
 *  - level 0–100：这一格的响度
 *  - kind  0/1/2：静默 / 说话 / 强语气
 */
object Timeline {

    var ready by mutableStateOf(false)
        private set

    private var stepMs = 500
    private val cache = HashMap<String, Pair<IntArray, IntArray>>()

    /** blob → "level,level,...|kind,kind,..." */
    private var raw: Map<String, String> = emptyMap()

    fun load(ctx: Context) {
        if (raw.isNotEmpty()) return
        runCatching {
            val txt = ctx.assets.open("stim/timeline.json").bufferedReader().use { it.readText() }
            val o = JSONObject(txt)
            stepMs = o.optInt("stepMs", 500)
            val arr = o.getJSONArray("tracks")
            val m = HashMap<String, String>(arr.length() * 2)
            for (i in 0 until arr.length()) {
                val line = arr.getString(i)
                val bar = line.indexOf('|')
                if (bar > 0) m[line.substring(0, bar)] = line.substring(bar + 1)
            }
            raw = m
            ready = true
        }
    }

    /** 返回 (level 0..100, kind 0/1/2)；没有这条音频的曲线返回 null。 */
    fun at(blob: String, posMs: Int): Pair<Int, Int>? {
        val data = cache[blob] ?: run {
            val line = raw[blob] ?: return null
            val bar = line.indexOf('|')
            if (bar <= 0) return null
            val lv = line.substring(0, bar).split(',').mapNotNull { it.toIntOrNull() }.toIntArray()
            val kd = line.substring(bar + 1).split(',').mapNotNull { it.toIntOrNull() }.toIntArray()
            val pair = lv to kd
            cache[blob] = pair
            pair
        }
        val lv = data.first
        if (lv.isEmpty()) return null
        val idx = (posMs / stepMs).coerceIn(0, lv.size - 1)
        val kind = if (idx < data.second.size) data.second[idx] else 1
        return lv[idx] to kind
    }
}
