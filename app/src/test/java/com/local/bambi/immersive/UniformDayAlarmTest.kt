package com.local.bambi.immersive

import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Calendar

/** 制服每日零点闹钟的时间计算（JVM，按默认时区构造期望值，不依赖设备）。 */
class UniformDayAlarmTest {

    private fun local(
        year: Int, month: Int, day: Int,
        hour: Int, minute: Int, second: Int, millis: Int = 0,
    ): Long = Calendar.getInstance().apply {
        set(year, month - 1, day, hour, minute, second)
        set(Calendar.MILLISECOND, millis)
    }.timeInMillis

    @Test
    fun nextDayStart_isTomorrowAtFiveSecondsAfterMidnight() {
        val now = local(2026, 12, 24, 15, 30, 45, 123)
        assertEquals(
            local(2026, 12, 25, 0, 0, 5),
            UniformDayAlarm.nextDayStartMs(now),
        )
    }

    @Test
    fun nextDayStart_rollsOverMonthAndYearBoundaries() {
        // 跨年
        assertEquals(
            local(2027, 1, 1, 0, 0, 5),
            UniformDayAlarm.nextDayStartMs(local(2026, 12, 31, 23, 59, 59, 999)),
        )
        // 跨月
        assertEquals(
            local(2026, 3, 1, 0, 0, 5),
            UniformDayAlarm.nextDayStartMs(local(2026, 2, 28, 12, 0, 0)),
        )
    }

    @Test
    fun nextDayStart_justAfterMidnightStillTargetsFollowingDay() {
        assertEquals(
            local(2026, 12, 25, 0, 0, 5),
            UniformDayAlarm.nextDayStartMs(local(2026, 12, 24, 0, 0, 0)),
        )
    }
}
