package com.local.bambi.data

import java.time.LocalDate

/**
 * 「今天是哪一天」——**按设备本地时区算**。
 *
 * 之前项目里有四处都在用这个写法：
 *
 *     System.currentTimeMillis() / TimeUnit.DAYS.toMillis(1)
 *
 * 前半段没问题（`System.currentTimeMillis()` 就是手机的系统时间），
 * 坏在后面的除法：它算出来的是 **UTC 的天**，没有把设备时区算进去。
 * 中国是 UTC+8，于是"换天"的时刻落在**本地早上 8 点**：
 *
 *     1 月 1 日 23:00 听  ->  算作 1 月 1 日   ✓
 *     1 月 2 日 01:00 听  ->  还算作 1 月 1 日  ✗
 *
 * 后果：晚上听一次、凌晨再听一次会被当成同一天，连续天数不涨，
 * "今天已打卡"也会判断错。而这套内容恰恰是睡前听的，正好踩在这个坑上。
 *
 * `LocalDate.now()` 用的就是设备时区，`toEpochDay()` 给出本地日历日的序号，
 * 正好是需要的语义。minSdk 26，java.time 可用。
 */
object LocalDay {

    /** 今天（本地时区）的日序号。同一天内任何时刻调用都返回同一个值。 */
    fun today(): Long = LocalDate.now().toEpochDay()

    /** 当前时区（照片时间判定等地方要用同一个时区）。 */
    fun zone(): java.time.ZoneId = java.time.ZoneId.systemDefault()
}
