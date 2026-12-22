package com.local.bambi.lock

import android.content.Context
import android.os.SystemClock
import com.local.bambi.data.CourseCodec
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

    /**
     * 三态会话状态：损坏的 active JSON 不能和「没有锁定」混为一谈。
     * Corrupt 时上层可走紧急处理，但不能显示普通已解锁，也不能自动清除原文。
     */
    sealed interface SessionState {
        data object None : SessionState
        data class Active(val session: LockSession) : SessionState
        data object Corrupt : SessionState
    }

    // ---------------- 当前会话 ----------------

    fun sessionState(): SessionState {
        val raw = sp.getString("active", null)
        return when (val parsed = LockCodec.parseSession(raw)) {
            CourseCodec.Parsed.Missing -> SessionState.None
            is CourseCodec.Parsed.Ok -> SessionState.Active(parsed.value)
            is CourseCodec.Parsed.Corrupt -> {
                DataHealth.reportCorrupt(appCtx, "lock", "active", raw ?: "", parsed.error)
                SessionState.Corrupt
            }
        }
    }

    fun activeSession(): LockSession? =
        (sessionState() as? SessionState.Active)?.session

    private fun sessionJson(s: LockSession): String = JSONObject()
        .put("id", s.id)
        .put("startedAt", s.startedAt)
        .put("remainingAtSync", s.remainingAtSync)
        .put("syncedAtElapsed", s.syncedAtElapsed)
        .put("endAtWall", s.endAtWall)
        .put("mode", s.mode)
        .put("code", s.code)
        .put("deviceId", s.deviceId ?: "")
        .toString()

    private fun eventJson(e: LockEvent): JSONObject = JSONObject()
        .put("sessionId", e.sessionId).put("at", e.at)
        .put("type", e.type).put("delta", e.deltaMs)
        .put("note", e.note ?: "")

    fun saveSession(s: LockSession) {
        sp.edit().putString("active", sessionJson(s)).apply()
    }

    /**
     * 会话与事件在同一次 edit/commit 里写（ChastityEngine.start / applyDelta 用），
     * 避免「会话写了、事件没写」这种半成功状态。
     */
    fun saveSessionAndEvent(s: LockSession, e: LockEvent): Boolean {
        return try {
            val arr = eventsArray()
            arr.put(eventJson(e))
            val ok = sp.edit()
                .putString("active", sessionJson(s))
                .putString("events", arr.toString())
                .commit()
            if (!ok) DataHealth.reportWriteFailed("lock", "active+events", "SharedPreferences.commit() = false")
            ok
        } catch (t: Throwable) {
            DataHealth.reportWriteFailed("lock", "active+events", "${t.javaClass.simpleName}: ${t.message}")
            false
        }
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
        try {
            val arr = eventsArray()
            arr.put(eventJson(LockEvent(id, System.currentTimeMillis(), reason, 0, note)))
            // 追加结束事件 + 移除 active 在同一次 commit 里。
            val ok = sp.edit()
                .putString("events", arr.toString())
                .remove("active")
                .commit()
            if (!ok) DataHealth.reportWriteFailed("lock", "events+active(close)", "SharedPreferences.commit() = false")
        } catch (t: Throwable) {
            DataHealth.reportWriteFailed("lock", "events+active(close)", "${t.javaClass.simpleName}: ${t.message}")
        }
    }

    // ---------------- 账本 ----------------

    fun events(): List<LockEvent> {
        val raw = sp.getString("events", null)
        return when (val parsed = LockCodec.parseEvents(raw)) {
            CourseCodec.Parsed.Missing -> emptyList()
            is CourseCodec.Parsed.Ok -> parsed.value
            is CourseCodec.Parsed.Corrupt -> {
                DataHealth.reportCorrupt(appCtx, "lock", "events", raw ?: "", parsed.error)
                emptyList()
            }
        }
    }

    fun addEvent(e: LockEvent) {
        val arr = eventsArray()
        arr.put(eventJson(e))
        sp.edit().putString("events", arr.toString()).apply()
    }

    /** 读事件账本；JSON 损坏时先备份原文（DataHealth），返回空数组不抛异常。 */
    private fun eventsArray(): JSONArray {
        val raw = sp.getString("events", null)
        return when (val parsed = CourseCodec.parseArray(raw)) {
            CourseCodec.Parsed.Missing -> JSONArray()
            is CourseCodec.Parsed.Ok -> parsed.value
            is CourseCodec.Parsed.Corrupt -> {
                DataHealth.reportCorrupt(appCtx, "lock", "events", raw ?: "", parsed.error)
                JSONArray()
            }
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
