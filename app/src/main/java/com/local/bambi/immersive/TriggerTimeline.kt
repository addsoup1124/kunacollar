package com.local.bambi.immersive

import android.content.Context
import org.json.JSONObject

/**
 * 触发词时间轴。
 *
 * 内容来自 `assets/trigger-timeline.json`，是离线用 faster-whisper 转录 49 条音轨、
 * 再匹配 Bambi Sleep 相关短语得到的（见 `docs/接管屏幕-触发词跟随音频-计划.md`）。
 *
 * 运行时只做一件事：给定「哪条音轨」和「播到第几毫秒」，回答「此刻该显示哪个词」。
 * 不做任何识别，纯查表，二分查找。
 */
object TriggerTimeline {

    private const val ASSET = "trigger-timeline.json"

    /** 一条音轨的全部区间，按开始时间升序，互不重叠。 */
    private class Track(val starts: FloatArray, val ends: FloatArray, val texts: Array<String>)

    @Volatile
    private var loaded = false

    @Volatile
    private var map: Map<String, Track> = emptyMap()

    private fun ensure(ctx: Context) {
        if (loaded) return
        synchronized(this) {
            if (loaded) return
            val parsed = runCatching {
                val text = ctx.assets.open(ASSET).bufferedReader().use { it.readText() }
                val root = JSONObject(text)
                val trig = root.getJSONObject("triggers")
                val tracks = root.getJSONObject("tracks")
                val out = HashMap<String, Track>()
                val names = tracks.keys()
                while (names.hasNext()) {
                    val blob = names.next()
                    val arr = tracks.getJSONArray(blob)
                    val n = arr.length()
                    if (n == 0) continue
                    val s = FloatArray(n)
                    val e = FloatArray(n)
                    val t = arrayOfNulls<String>(n)
                    for (i in 0 until n) {
                        val o = arr.getJSONObject(i)
                        s[i] = o.getDouble("s").toFloat()
                        e[i] = o.getDouble("e").toFloat()
                        val key = o.getString("key")
                        t[i] = if (trig.has(key)) trig.getString(key) else key.uppercase()
                    }
                    out[blob] = Track(s, e, t.map { it ?: "" }.toTypedArray())
                }
                out
            }.getOrElse { emptyMap() }
            map = parsed
            loaded = true
        }
    }

    /**
     * 此刻该显示的触发词；没有就返回 null。
     * @param blob 当前音轨的 blob 文件名（如 `664a2332eabf9652.mp3`）
     * @param positionMs 当前播放位置
     */
    fun displayFor(ctx: Context, blob: String?, positionMs: Int): String? {
        if (blob == null) return null
        ensure(ctx)
        val track = map[blob] ?: return null
        if (track.starts.isEmpty()) return null

        val sec = positionMs / 1000f
        // 找最后一个 start <= sec
        var lo = 0
        var hi = track.starts.size - 1
        var hit = -1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (track.starts[mid] <= sec) {
                hit = mid
                lo = mid + 1
            } else {
                hi = mid - 1
            }
        }
        if (hit < 0) return null
        return if (sec <= track.ends[hit]) track.texts[hit] else null
    }

    /** 该音轨总共有多少个触发事件（诊断用）。 */
    fun eventCount(ctx: Context, blob: String?): Int {
        if (blob == null) return 0
        ensure(ctx)
        return map[blob]?.starts?.size ?: 0
    }
}
