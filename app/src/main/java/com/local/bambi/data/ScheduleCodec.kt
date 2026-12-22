package com.local.bambi.data

import org.json.JSONArray

/**
 * 提醒时间表（SharedPreferences "schedules" → key "list"）的纯 JSON 解析。
 * 不碰 Context；损坏由调用方 DataHealth 备份并回退默认列表（不写回）。
 */
object ScheduleCodec {

    fun parse(raw: String?): CourseCodec.Parsed<List<Reminder>> {
        if (raw == null) return CourseCodec.Parsed.Missing
        return try {
            val arr = JSONArray(raw)
            val list = (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                Reminder(
                    id = o.optLong("id"),
                    hour = o.optInt("hour"),
                    minute = o.optInt("minute"),
                    enabled = o.optBoolean("enabled", true),
                    weekdaysMask = o.optInt("mask", 0b1111111),
                    label = "",
                )
            }
            CourseCodec.Parsed.Ok(list)
        } catch (t: Throwable) {
            CourseCodec.Parsed.Corrupt(t)
        }
    }
}
