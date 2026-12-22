package com.local.bambi.lock

import com.local.bambi.data.CourseCodec
import org.json.JSONArray
import org.json.JSONObject

/**
 * LockStore 的 JSON 纯解析（不碰 Context / SharedPreferences）。
 *   - parseSession：active 会话（缺字段/非对象 → Corrupt，交给调用方备份）；
 *   - parseEvents / decodeEvents：事件账本（非 object 的元素跳过，与旧行为一致）。
 */
object LockCodec {

    fun parseSession(raw: String?): CourseCodec.Parsed<LockSession> {
        if (raw == null) return CourseCodec.Parsed.Missing
        return try {
            val o = JSONObject(raw)
            CourseCodec.Parsed.Ok(
                LockSession(
                    id = o.getLong("id"),
                    startedAt = o.getLong("startedAt"),
                    remainingAtSync = o.getLong("remainingAtSync"),
                    syncedAtElapsed = o.getLong("syncedAtElapsed"),
                    endAtWall = o.getLong("endAtWall"),
                    mode = o.getString("mode"),
                    code = o.optString("code", ""),
                    deviceId = o.optString("deviceId").takeIf { it.isNotBlank() },
                )
            )
        } catch (t: Throwable) {
            CourseCodec.Parsed.Corrupt(t)
        }
    }

    fun parseEvents(raw: String?): CourseCodec.Parsed<List<LockEvent>> {
        val arr = when (val p = CourseCodec.parseArray(raw)) {
            CourseCodec.Parsed.Missing -> return CourseCodec.Parsed.Missing
            is CourseCodec.Parsed.Corrupt -> return CourseCodec.Parsed.Corrupt(p.error)
            is CourseCodec.Parsed.Ok -> p.value
        }
        return CourseCodec.Parsed.Ok(decodeEvents(arr))
    }

    fun decodeEvents(arr: JSONArray): List<LockEvent> = (0 until arr.length()).mapNotNull { i ->
        arr.optJSONObject(i)?.let {
            LockEvent(
                sessionId = it.optLong("sessionId"),
                at = it.optLong("at"),
                type = it.optString("type"),
                deltaMs = it.optLong("delta"),
                note = it.optString("note").takeIf { s -> s.isNotBlank() },
            )
        }
    }
}
