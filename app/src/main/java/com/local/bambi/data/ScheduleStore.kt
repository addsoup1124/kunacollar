package com.local.bambi.data

import com.local.bambi.R

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

data class Reminder(
    val id: Long,
    val hour: Int,
    val minute: Int,
    val enabled: Boolean = true,
    val weekdaysMask: Int = 0b1111111,   // bit0 = 周一
    val label: String = "",
) {
    /** 界面上显示的名字：没存就按当前语言给默认那个 */
    val displayLabel: String get() = label.ifBlank { com.local.bambi.i18n.L.s(R.string.sc_session) }

    fun timeText(): String = "%02d:%02d".format(hour, minute)

    fun weekdayText(): String {
        if (weekdaysMask == 0b1111111) return com.local.bambi.i18n.L.s(R.string.sc_daily)
        if (weekdaysMask == 0b0011111) return com.local.bambi.i18n.L.s(R.string.sc_weekdays)
        if (weekdaysMask == 0b1100000) return com.local.bambi.i18n.L.s(R.string.sc_weekend)
        val names = listOf(com.local.bambi.i18n.L.s(R.string.sc_mon), com.local.bambi.i18n.L.s(R.string.sc_tue), com.local.bambi.i18n.L.s(R.string.sc_wed), com.local.bambi.i18n.L.s(R.string.sc_thu), com.local.bambi.i18n.L.s(R.string.sc_fri), com.local.bambi.i18n.L.s(R.string.sc_sat), com.local.bambi.i18n.L.s(R.string.sc_sun))
        val on = names.filterIndexed { i, _ -> (weekdaysMask shr i) and 1 == 1 }
        // 德语 / 巴西葡语用「前缀 + 逗号分隔的星期缩写」；中文「周一三五」与日语保持无分隔拼接。
        val lang = com.local.bambi.i18n.LocalePrefs.lang(com.local.bambi.BambiApp.instance)
        val sep = if (lang == com.local.bambi.i18n.LocalePrefs.Lang.DE ||
            lang == com.local.bambi.i18n.LocalePrefs.Lang.PT
        ) ", " else ""
        return if (on.isEmpty()) com.local.bambi.i18n.L.s(R.string.sc_daily) else com.local.bambi.i18n.L.s(R.string.sc_all) + on.joinToString(sep)
    }
}

/**
 * 提醒时间表。M3 先用 SharedPreferences + JSON，M4 换 Room。
 */
class ScheduleStore(ctx: Context) {

    private val appCtx = ctx.applicationContext
    private val sp = ctx.getSharedPreferences("schedules", Context.MODE_PRIVATE)

    fun all(): List<Reminder> {
        val raw = sp.getString(KEY, null)
        return when (val parsed = ScheduleCodec.parse(raw)) {
            CourseCodec.Parsed.Missing -> default()
            is CourseCodec.Parsed.Ok -> parsed.value
            is CourseCodec.Parsed.Corrupt -> {
                // 损坏的原文先备份；这里只返回默认列表，不 save——否则默认值会把现场覆盖掉。
                DataHealth.reportCorrupt(appCtx, "schedules", KEY, raw ?: "", parsed.error)
                defaultList()
            }
        }
    }

    fun save(list: List<Reminder>) {
        val arr = JSONArray()
        list.forEach { r ->
            arr.put(
                JSONObject()
                    .put("id", r.id).put("hour", r.hour).put("minute", r.minute)
                    .put("enabled", r.enabled).put("mask", r.weekdaysMask)
            )
        }
        sp.edit().putString(KEY, arr.toString()).apply()
    }

    fun add(hour: Int, minute: Int): List<Reminder> {
        val list = all().toMutableList()
        val id = (list.maxOfOrNull { it.id } ?: 0L) + 1
        list.add(Reminder(id = id, hour = hour, minute = minute))
        save(list)
        return list
    }

    fun remove(id: Long): List<Reminder> {
        val list = all().filterNot { it.id == id }
        save(list)
        return list
    }

    fun toggle(id: Long, enabled: Boolean): List<Reminder> {
        val list = all().map { if (it.id == id) it.copy(enabled = enabled) else it }
        save(list)
        return list
    }

    fun updateTime(id: Long, hour: Int, minute: Int): List<Reminder> {
        val list = all().map { if (it.id == id) it.copy(hour = hour, minute = minute) else it }
        save(list)
        return list
    }

    private fun default(): List<Reminder> {
        val d = defaultList()
        save(d)
        return d
    }

    private fun defaultList(): List<Reminder> = listOf(Reminder(id = 1L, hour = 22, minute = 0))

    private companion object {
        const val KEY = "list"
    }
}
