package com.local.bambi.lock

import android.content.Context
import android.os.SystemClock
import com.local.bambi.data.DataHealth
import org.json.JSONArray
import org.json.JSONObject

data class LockSession(
    val id: Long,
    val startedAt: Long,
    /** 建立的瞬间：还剩多少毫秒 */
    val remainingAtSync: Long,
    /** 上次对齐时的 elapsedRealtime */
    val syncedAtElapsed: Long,
    /** 同上的墙钟时刻，用于交叉校验 */
    val endAtWall: Long,
    val mode: String,
    val code: String,
    val deviceId: String? = null,
)

data class LockEvent(
    val sessionId: Long,
    val at: Long,
    val type: String,          // LOCK / UNLOCK / EXTEND / SHORTEN / EMERGENCY / TAMPER / HEALTH
    val deltaMs: Long = 0,
    val note: String? = null,
)

/**
 * 锁的持久化。同样用 SharedPreferences + JSON。
 */
class LockStore(ctx: Context) {

    private val appCtx = ctx.applicationContext
    private val sp = ctx.getSharedPreferences("lock", Context.MODE_PRIVATE)

    // ---------------- 当前会话 ----------------

    fun activeSession(): LockSession? {
        val raw = sp.getString("active", null) ?: return null
        return try {
            val o = JSONObject(raw)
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
        } catch (t: Throwable) {
            DataHealth.reportCorrupt(appCtx, "lock", "active", raw, t)
            null
        }
    }

    fun saveSession(s: LockSession) {
        sp.edit().putString(
            "active",
            JSONObject()
                .put("id", s.id)
                .put("startedAt", s.startedAt)
                .put("remainingAtSync", s.remainingAtSync)
                .put("syncedAtElapsed", s.syncedAtElapsed)
                .put("endAtWall", s.endAtWall)
                .put("mode", s.mode)
                .put("code", s.code)
                .put("deviceId", s.deviceId ?: "")
                .toString()
        ).apply()
    }

    /** 进程启动时重新对齐一次（重启后 elapsedRealtime 归零） */
    fun resync(s: LockSession): LockSession {
        val remain = LockClock.remaining(s)
        val synced = s.copy(
            remainingAtSync = remain,
            syncedAtElapsed = SystemClock.elapsedRealtime(),
            endAtWall = System.currentTimeMillis() + remain,
        )
        saveSession(synced)
        return synced
    }

    fun nextId(): Long = sp.getLong("nextId", 1L).also {
        sp.edit().putLong("nextId", it + 1).apply()
    }

    fun closeSession(id: Long, reason: String, note: String?) {
        addEvent(LockEvent(id, System.currentTimeMillis(), reason, 0, note))
        sp.edit().remove("active").apply()
    }

    // ---------------- 账本 ----------------

    fun events(): List<LockEvent> {
        val arr = eventsArray()
        return (0 until arr.length()).mapNotNull { i ->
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

    fun addEvent(e: LockEvent) {
        val arr = eventsArray()
        arr.put(
            JSONObject()
                .put("sessionId", e.sessionId).put("at", e.at)
                .put("type", e.type).put("delta", e.deltaMs)
                .put("note", e.note ?: "")
        )
        sp.edit().putString("events", arr.toString()).apply()
    }

    /** 读事件账本；JSON 损坏时先备份原文（DataHealth），返回空数组不抛异常。 */
    private fun eventsArray(): JSONArray {
        val raw = sp.getString("events", null) ?: return JSONArray()
        return try {
            JSONArray(raw)
        } catch (t: Throwable) {
            DataHealth.reportCorrupt(appCtx, "lock", "events", raw, t)
            JSONArray()
        }
    }

    fun clearEvents() {
        sp.edit().remove("events").apply()
    }

    // ---------------- 冷静期 ----------------

    var cooldownUntil: Long
        get() = sp.getLong("cooldownUntil", 0L)
        set(v) = sp.edit().putLong("cooldownUntil", v).apply()

    // ---------------- 漏听判定水位 ----------------

    var lastEvaluatedEpochDay: Long
        get() = sp.getLong("lastEvaluatedEpochDay", 0L)
        set(v) = sp.edit().putLong("lastEvaluatedEpochDay", v).apply()

    fun clearAll() {
        sp.edit().clear().apply()
    }
}
