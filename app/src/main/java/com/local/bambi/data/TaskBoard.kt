package com.local.bambi.data

import kotlin.math.cos
import kotlin.math.sin

/**
 * 一条生成出来的任务。
 *
 * [offsetXM] / [offsetYM] 是它在地图上的落点，单位**米**，
 * 相对地图锚点（第一次定位到的位置）。距离上限由玩法模式决定，
 * 所以不会出现"内容是室内、却要求你走四百米"这种事。
 */
data class GenTask(
    val epochDay: Long,
    val mode: PlayMode,
    val seq: Int,
    val title: String,
    val body: String,
    val tags: List<String>,
    val place: PlaceKind,
    val durationMin: Int,
    val offsetXM: Float,
    val offsetYM: Float,
) {
    val durationText: String
        get() = when {
            durationMin <= 0 -> ""
            durationMin < 60 -> com.local.bambi.i18n.L.s(com.local.bambi.R.string.dur_min, durationMin)
            durationMin % 60 == 0 -> com.local.bambi.i18n.L.s(com.local.bambi.R.string.dur_hour, durationMin / 60)
            else -> com.local.bambi.i18n.L.s(com.local.bambi.R.string.dur_hour_min, durationMin / 60, durationMin % 60)
        }

    val distanceM: Float get() = kotlin.math.hypot(offsetXM, offsetYM)
}

/**
 * 任务板：**纯程序生成**。
 *
 * 种子 = 日期 + 玩法模式，所以：
 *   * 同一天同一模式 → 永远是那一条
 *   * 换个模式 → 同一时间也是另一条（内容是跟着模式走的）
 *
 * 历史只从「首次使用那天」开始，不像之前那样一装就凭空铺出十天。
 */
object TaskBoard {

    private class Rng(seed: Long) {
        private var s = seed
        fun next(): Long {
            s += -0x61c8864680b583ebL
            var z = s
            z = (z xor (z ushr 30)) * -0x40a7b892e31b1a47L
            z = (z xor (z ushr 27)) * -0x6b2fb644ecceee15L
            return z xor (z ushr 31)
        }
        fun int(n: Int): Int = ((next() ushr 1) % n).toInt()
        fun range(from: Int, to: Int): Int = from + int(to - from + 1)
        fun f(lo: Float, hi: Float): Float =
            lo + (next() ushr 11).toFloat() / (1L shl 53).toFloat() * (hi - lo)
        fun <T> pick(l: List<T>): T = l[int(l.size)]
    }

    /** 今天（本地时区）。早先这里是除以一天的毫秒数，算出来是 UTC 的天。 */
    fun todayEpochDay(): Long = LocalDay.today()

    fun forEpochDay(epochDay: Long, mode: PlayMode): GenTask {
        // 日期和模式一起进种子：换模式 = 换一条完全不同的任务
        val rng = Rng(epochDay * -0x61c8864680b583ebL + mode.ordinal * 0x9E3779B97F4A7C15UL.toLong())

        val act = rng.pick(TaskLib.acts(mode))
        val places = TaskLib.places(mode)
        val kinds = TaskLib.placeKinds(mode)
        val pi = rng.int(places.size)
        val extra = rng.pick(TaskLib.EXTRAS)

        val tagA = rng.pick(TaskLib.TAGS)
        var tagB = rng.pick(TaskLib.TAGS)
        if (tagB == tagA) tagB = TaskLib.TAGS[(TaskLib.TAGS.indexOf(tagA) + 1) % TaskLib.TAGS.size]

        // 落点距离受模式上限约束：
        //   室内/楼道 0（不产生落点）／小区 ≤400 ／外出 ≤2500
        val maxD = mode.maxDistanceM
        val ox: Float
        val oy: Float
        if (maxD <= 0) {
            ox = 0f; oy = 0f
        } else {
            val ang = rng.f(0f, (2 * Math.PI).toFloat())
            val rad = rng.f(maxD * 0.35f, maxD.toFloat())
            ox = cos(ang) * rad
            oy = sin(ang) * rad
        }

        // 正文只有三块：做什么、在哪做、附加条件。不写开场白也不写收尾。
        //
        // 「在哪做」分两种，而且这个区分是**必须的**：
        //
        //   不需要出门（室内/楼道）
        //       place 是房间里的位置，写"在浴室完成"没问题。
        //
        //   需要出门（小区/外出）
        //       绝对不能写"地点：地下车库最里面那排"这种话 ——
        //       App 根本不知道你那儿有没有车库、有没有电梯。
        //       之前就是这么写的，结果生成出"电梯口站着"，而用户楼里没有电梯。
        //       现在改成指向地图上那个**真实落点**，方向和距离都是从落点算出来的。
        val body = buildString {
            append(act.text).append("\n\n")
            if (mode.needsTravel) {
                val dist = kotlin.math.hypot(ox, oy)
                val deg = Math.toDegrees(kotlin.math.atan2(oy.toDouble(), ox.toDouble()))
                append("地点：地图上标出的那一点，从你现在的位置出发")
                append(if (dist >= 1000) "约 %.1f 公里".format(dist / 1000f) else "约 ${dist.toInt()} 米")
                append("，朝${compassOf(deg)}方向走。\n\n")
            } else {
                append("在").append(places[pi]).append("完成。\n\n")
            }
            append(extra)
        }

        return GenTask(
            epochDay = epochDay,
            mode = mode,
            seq = (epochDay % 10000).toInt(),
            title = act.title,
            body = body,
            tags = listOf(tagA, tagB),
            place = kinds[pi],
            durationMin = act.minutes,
            offsetXM = ox,
            offsetYM = oy,
        )
    }

    /**
     * 从首次使用那天到今天，按时间倒序。
     * 第一天用的话就只有一条 —— 不会凭空多出"历史"。
     */
    fun history(today: Long, firstDay: Long, mode: PlayMode): List<GenTask> {
        val from = if (firstDay <= 0L) today else firstDay
        val out = ArrayList<GenTask>()
        var d = today
        while (d >= from && out.size < 60) {
            out.add(forEpochDay(d, mode))
            d--
        }
        return out
    }

    /** 角度转八方位中文名。跟地图上用的那套一致。 */
    private fun compassOf(deg: Double): String {
        val names = listOf("东", "东北", "北", "西北", "西", "西南", "南", "东南")
        val d = ((deg % 360) + 360) % 360
        return names[(((d + 22.5) / 45).toInt()) % 8]
    }
}
