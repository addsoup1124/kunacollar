package com.local.bambi.data

import org.json.JSONArray
import org.json.JSONObject

/**
 * 课程进度 JSON 的纯编解码（不碰 Context / SharedPreferences，JVM 可单测）。
 *
 * 只负责「原始字符串 → JSON / 缺失 / 损坏」这一层；损坏时由调用方决定
 * DataHealth 备份与兜底值，编码与持久化仍由 CourseRepository 负责。
 */
object CourseCodec {

    sealed interface Parsed<out T> {
        /** key 缺失（全新课程/被重置）——不算损坏。 */
        data object Missing : Parsed<Nothing>
        data class Ok<T>(val value: T) : Parsed<T>
        /** 有原文但解析失败——调用方应备份原文并记录。 */
        data class Corrupt(val error: Throwable) : Parsed<Nothing>
    }

    fun parseObject(raw: String?): Parsed<JSONObject> {
        if (raw == null) return Parsed.Missing
        return try {
            Parsed.Ok(JSONObject(raw))
        } catch (t: Throwable) {
            Parsed.Corrupt(t)
        }
    }

    fun parseArray(raw: String?): Parsed<JSONArray> {
        if (raw == null) return Parsed.Missing
        return try {
            Parsed.Ok(JSONArray(raw))
        } catch (t: Throwable) {
            Parsed.Corrupt(t)
        }
    }
}
