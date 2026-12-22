package com.local.bambi.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

enum class CourseMode { COURSE, FREE }

/**
 * 天数被锁住的原因。
 *
 * 只给结构、不给文案 —— 文案要跟着界面语言走，数据层拿不到 Context，
 * 写死中文在英文版里就会漏出中文。
 */
enum class LockReason {
    /** 通关过：能听，但这一轮不记账 */
    LISTEN_ONLY,

    /** 本轮已经全部走完 */
    ROUND_DONE,

    /** 还没轮到这天，得先完成前面的 */
    NEED_DAY,
}

data class DayRecord(val at: Long, val auto: Boolean)

data class CheckIn(
    val planId: String,
    val round: Int,
    val dayIndex: Int,
    val epochDay: Long,
    val at: Long,
    val auto: Boolean,
)

/**
 * 课程与轮次。**每套课程一个实例**，所有状态按 planId 分命名空间存，
 * 所以切换课程不会串进度。
 *
 * 状态机：
 *   COURSE  第 N 天需要 1..N-1 全部完成才解锁；走完最后一天 → 本轮完成
 *   FREE    不锁，自由挑选
 *   已完成的天任何时候都能重听——重听没有副作用，不需要开关或许可
 *
 * 存储用 SharedPreferences + JSON。数据量很小（几十天 × 几轮），
 * 等真需要关系查询了再换 Room。
 */
class CourseRepository(ctx: Context, val planId: String) {

    private val appCtx = ctx.applicationContext
    private val sp = ctx.getSharedPreferences("course3", Context.MODE_PRIVATE)
    private fun k(name: String) = "$planId/$name"

    // ---------------- 轮次 / 模式 ----------------

    var round: Int
        get() = sp.getInt(k("round"), 1)
        private set(v) = sp.edit().putInt(k("round"), v).apply()

    /**
     * 解锁模式是**全局设置**，用不带 planId 前缀的键。
     *
     * 之前把它放在按课程分开的命名空间里（"$planId/mode"），
     * 结果是：在 20 天计划里设成自由模式，Slavedoll 那套读不到，还是严格。
     * 我用同一个 CourseRepository 装了两套课程，却忘了模式本该是应用级偏好。
     * 轮次、完成记录、打卡该按课程分开，模式不该。
     */
    var mode: CourseMode
        get() {
            migrateLegacyMode()
            return runCatching { CourseMode.valueOf(sp.getString(KEY_MODE, "COURSE")!!) }
                .getOrDefault(CourseMode.COURSE)
        }
        set(v) = sp.edit().putString(KEY_MODE, v.name).apply()

    /** 老版本把 mode 存在各课程自己的命名空间下，迁移一次到全局键 */
    private fun migrateLegacyMode() {
        if (sp.contains(KEY_MODE)) return
        val legacyKey = sp.all.keys.firstOrNull { it.endsWith("/mode") } ?: return
        val v = sp.getString(legacyKey, null) ?: return
        sp.edit().putString(KEY_MODE, v).apply()
    }

    /**
     * 开新一轮。
     *
     * **只把轮次 +1，不碰模式。**
     * 模式和轮次是两条独立的路径：
     *   课程模式走完一轮 -> 下一轮还是课程模式（锁头可听、只按顺序打卡）
     *   自由模式走完一轮 -> 下一轮还是自由模式（全解锁、听什么都打卡）
     * 之前这里会强制写回 COURSE，等于把自由模式的用户踢回严格模式。
     */
    fun startNewRound() {
        synchronized(WRITE_LOCK) { round += 1 }
    }

    /** 只清这套课程的记录，别的课程和全局模式都不受影响 */
    fun resetAll() {
        synchronized(WRITE_LOCK) {
            val e = sp.edit()
            for (key in sp.all.keys) {
                if (key.startsWith("$planId/")) e.remove(key)
            }
            e.apply()
        }
    }

    // ---------------- 完成记录 ----------------

    private fun doneKey(dayIndex: Int, r: Int = round): String = "$r:$dayIndex"

    fun isDayCompleted(dayIndex: Int, r: Int = round): Boolean =
        doneMap().has(doneKey(dayIndex, r))

    fun recordOf(dayIndex: Int, r: Int = round): DayRecord? {
        val o = doneMap().optJSONObject(doneKey(dayIndex, r)) ?: return null
        return DayRecord(o.optLong("at"), o.optBoolean("auto"))
    }

    fun markDayCompleted(dayIndex: Int, auto: Boolean) {
        synchronized(WRITE_LOCK) {
            if (isDayCompleted(dayIndex)) return
            val now = System.currentTimeMillis()
            val m = doneMap()
            m.put(
                doneKey(dayIndex),
                JSONObject().put("at", now).put("auto", auto)
            )

            val epochDay = LocalDay.today()
            val arr = checkInArray()
            arr.put(
                JSONObject()
                    .put("round", round).put("day", dayIndex)
                    .put("epochDay", epochDay).put("at", now).put("auto", auto)
            )
            // done 与 checkins 必须在同一次 edit/commit 里写，避免只写成功一半。
            val ok = sp.edit()
                .putString(k("done"), m.toString())
                .putString(k("checkins"), arr.toString())
                .commit()
            if (!ok) {
                DataHealth.reportWriteFailed("course3", "${k("done")},${k("checkins")}", "SharedPreferences.commit() = false")
            }
        }
    }

    private fun doneMap(): JSONObject {
        val raw = sp.getString(k("done"), null)
        return when (val parsed = CourseCodec.parseObject(raw)) {
            CourseCodec.Parsed.Missing -> JSONObject()
            is CourseCodec.Parsed.Ok -> parsed.value
            is CourseCodec.Parsed.Corrupt -> {
                // 原文先备份（DataHealth），这次先当空对象让界面能开；下一次写入不会丢证据。
                DataHealth.reportCorrupt(appCtx, "course3", k("done"), raw ?: "", parsed.error)
                JSONObject()
            }
        }
    }

    private fun checkInArray(): JSONArray {
        val raw = sp.getString(k("checkins"), null)
        return when (val parsed = CourseCodec.parseArray(raw)) {
            CourseCodec.Parsed.Missing -> JSONArray()
            is CourseCodec.Parsed.Ok -> parsed.value
            is CourseCodec.Parsed.Corrupt -> {
                DataHealth.reportCorrupt(appCtx, "course3", k("checkins"), raw ?: "", parsed.error)
                JSONArray()
            }
        }
    }

    // ---------------- 解锁判定 ----------------

    /** 当前轮里，第一个还没完成的天（null 表示这一轮全部走完） */
    fun firstIncomplete(availableDays: List<Int>): Int? =
        availableDays.firstOrNull { !isDayCompleted(it) }

    fun isRoundComplete(availableDays: List<Int>): Boolean =
        availableDays.isNotEmpty() && availableDays.all { isDayCompleted(it) }

    fun completedCount(availableDays: List<Int>): Int =
        availableDays.count { isDayCompleted(it) }

    /**
     * 这天在界面上显示成**解锁**还是**锁住**。
     *
     * 注意这只是 UI 判定，跟"能不能听"不是一回事：
     * 通关之后的课程模式里，锁住的天**照样能听**（见 [canPlay]），
     * 锁头在那儿表示的是"听了不打卡"。
     */
    fun isUnlocked(dayIndex: Int, availableDays: List<Int>): Boolean {
        return CourseGate.isUnlocked(
            mode = mode,
            completed = isDayCompleted(dayIndex),
            dayIndex = dayIndex,
            firstIncomplete = firstIncomplete(availableDays),
        )
    }

    /**
     * 这套课有没有**通关过**（走完过一整轮）。
     *
     * 通关过之后课程模式里所有天都放开来听（见 [canPlay]），
     * 但界面仍然显示锁头，打卡也仍然只认"该听的那天"。
     */
    val hasCompletedRound: Boolean
        get() = sp.getBoolean(k("everCompleted"), false)

    fun markRoundCompleted() {
        sp.edit().putBoolean(k("everCompleted"), true).apply()
    }

    /**
     * 「这一轮刚走完，但通关页还没给用户看过」—— 存的是轮次号，0 表示没有。
     *
     * **必须持久化。** 听的时候屏幕多半是黑的，进程随时可能被系统回收；
     * 只放在内存里的话，第二天打开 App 就什么都看不到了。
     */
    var pendingRoundComplete: Int
        get() = sp.getInt(k("pendingComplete"), 0)
        set(v) = sp.edit().putInt(k("pendingComplete"), v).apply()

    /**
     * 这天**能不能打开来听**。
     *
     * 课程模式通关过一次之后，本课所有天都放开 —— 用户可以回头随便听，
     * 但界面还是锁头的样子，打卡也只认该听的那天。
     * 这是跟自由模式的区别：自由模式连打卡一起放开。
     */
    fun canPlay(dayIndex: Int, availableDays: List<Int>): Boolean {
        return CourseGate.canPlay(
            mode = mode,
            completedRound = hasCompletedRound,
            unlocked = isUnlocked(dayIndex, availableDays),
        )
    }

    /**
     * 这一天听完算不算打卡。
     *
     * **必须跟 [isUnlocked] / [canPlay] 分开判断。**
     * 课程模式通关后所有天都能听，但只有"该听的那天"会记账 ——
     * 听别的天属于回味，听多久都不推进进度。
     * 自由模式两个都放开（能听、也能打卡）。
     */
    fun canCheckIn(dayIndex: Int, availableDays: List<Int>): Boolean {
        return CourseGate.canCheckIn(
            mode = mode,
            completed = isDayCompleted(dayIndex),
            todayCheckedIn = todayCheckedIn(),
            dayIndex = dayIndex,
            firstIncomplete = firstIncomplete(availableDays),
        )
    }

    fun lockReason(dayIndex: Int, availableDays: List<Int>): LockReason? {
        if (isUnlocked(dayIndex, availableDays)) return null
        if (mode == CourseMode.FREE) return null
        // 通关过：锁头在这儿的意思是"这一轮还没轮到这天"——
        // 可以听，只是不记账。文案要跟能听这件事对上，不能还说"先完成 DAY X"。
        if (hasCompletedRound) return LockReason.LISTEN_ONLY
        return if (firstIncomplete(availableDays) == null) LockReason.ROUND_DONE else LockReason.NEED_DAY
    }

    /** 下一条该听的天。界面拼"先完成 DAY N"时要用。 */
    fun nextDayToDo(availableDays: List<Int>): Int? = firstIncomplete(availableDays)

    // ---------------- 连续天数 ----------------

    fun checkIns(): List<CheckIn> {
        val arr = checkInArray()
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            CheckIn(
                planId = planId,
                round = o.optInt("round"),
                dayIndex = o.optInt("day"),
                epochDay = o.optLong("epochDay"),
                at = o.optLong("at"),
                auto = o.optBoolean("auto"),
            )
        }
    }

    /** 今天（本地时区）。之前这里是除以一天的毫秒数，算出来是 UTC 的天。 */
    private fun todayEpochDay(): Long = LocalDay.today()

    /** 连续打卡天数（今天没打但从昨天往回连续，也算，避免白天显示成 0） */
    fun streak(): Int {
        val days = checkIns().map { it.epochDay }.toSortedSet()
        if (days.isEmpty()) return 0
        val today = todayEpochDay()
        var cursor = if (days.contains(today)) today
        else if (days.contains(today - 1)) today - 1
        else return 0
        var n = 0
        while (days.contains(cursor)) {
            n++
            cursor--
        }
        return n
    }

    fun todayCheckedIn(): Boolean = checkIns().any { it.epochDay == todayEpochDay() }

    /**
     * 本轮从第一次打卡到最后一次打卡，跨了几个**日历天**。
     *
     * 跟 "连续天数" 是两个不同的量：
     *   计划 20 天、用时 20 天  ->  一天没断
     *   计划 20 天、用时 27 天  ->  中间断了 7 天
     * 用户不需要看"断几天"这句话，两个数字一对比就出来了。
     */
    fun roundUsedDays(r: Int = round): Int? {
        val days = checkIns().filter { it.round == r }.map { it.epochDay }
        if (days.isEmpty()) return null
        return (days.max() - days.min() + 1).toInt()
    }

    companion object {
        /** 全局解锁模式的存储键。⚠️ 不带 planId 前缀，两套课程共用。 */
        private const val KEY_MODE = "global/mode"

        /** 跨实例共享的写锁：同一个课程的读取-修改-写回不能交错。 */
        private val WRITE_LOCK = Any()
    }
}
