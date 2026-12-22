package com.local.bambi.data

/**
 * 课程闸门的纯策略（不依赖 Context / SharedPreferences，可直接 JVM 单测）。
 *
 * CourseRepository 负责从存储读出 mode / completed / todayCheckedIn / firstIncomplete，
 * 再把这些事实交给这里判定；这样「什么时候能听 / 能打卡 / 显示锁头」的规则
 * 不会再和存储代码缠在一起。
 */
object CourseGate {

    /**
     * 界面上这天显示成「解锁」还是「锁住」。
     *
     * 通关之后课程模式里所有天都放开（见 [canPlay]），但界面仍按这里的规则显示锁头：
     * 只有「该听的那天」和已完成的天不显示锁头。
     */
    fun isUnlocked(
        mode: CourseMode,
        completed: Boolean,
        dayIndex: Int,
        firstIncomplete: Int?,
    ): Boolean {
        if (mode == CourseMode.FREE) return true
        if (completed) return true
        val target = firstIncomplete ?: return true
        return dayIndex == target
    }

    /** 这天能不能打开来听：自由模式或通关过 → 放开；否则跟 [isUnlocked] 一样。 */
    fun canPlay(
        mode: CourseMode,
        completedRound: Boolean,
        unlocked: Boolean,
    ): Boolean = mode == CourseMode.FREE || completedRound || unlocked

    /**
     * 听完这一天算不算打卡。
     * 计划模式：已记过的不重复记；今天已经打过卡就不记；只认同「第一个未完成的天」。
     * 自由模式：都算。
     */
    fun canCheckIn(
        mode: CourseMode,
        completed: Boolean,
        todayCheckedIn: Boolean,
        dayIndex: Int,
        firstIncomplete: Int?,
    ): Boolean {
        if (mode == CourseMode.FREE) return true
        if (completed) return false
        if (todayCheckedIn) return false
        val target = firstIncomplete ?: return false
        return dayIndex == target
    }

    /**
     * 今天该显示/提醒哪一天（课程页与提醒文案用）：
     *   - 可用天列表为空（异常课程表）→ 1；
     *   - 还有未完成的天 → 第一个未完成；
     *   - 全部完成 → 最后一天（与抽取前 `firstIncomplete ?: avail.last()` 一致）。
     */
    fun dueDay(availableDays: List<Int>, firstIncomplete: Int?): Int {
        if (availableDays.isEmpty()) return 1
        return firstIncomplete ?: availableDays.last()
    }
}
