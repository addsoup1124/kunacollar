package com.local.bambi.lock

import android.content.Context
import android.os.SystemClock
import java.util.concurrent.TimeUnit

/**
 * 贞操锁 / 禁欲模块的引擎。
 *
 * 现在只挂 SoftLockDriver（纯软件计时），BLE 驱动是空壳。
 *
 * 写死的安全约束（不可关闭）：
 *   1. 紧急解锁任何模式下无条件立即生效
 *   2. 紧急解锁后 24 小时冷静期，期间不能重新上锁
 *   3. 锁定期硬上限 72 小时，coerceAtMost 卡死，UI 没有突破入口
 *   4. 倒计时用单调时钟，改系统时间绕不过去；墙钟跳变记 TAMPER
 */
class ChastityEngine(val store: LockStore, ctx: Context) {

    val softDriver = SoftLockDriver(ctx, store)

    // ---------------- 常量 ----------------

    companion object {
        val HARD_CAP_MS = TimeUnit.HOURS.toMillis(72)
        val COOLDOWN_MS = TimeUnit.HOURS.toMillis(24)
        val PER_DAY_MS = TimeUnit.HOURS.toMillis(2)
        val PER_MANUAL_MS = TimeUnit.HOURS.toMillis(1)
        val MISS_PENALTY = TimeUnit.HOURS.toMillis(4)
        val MISS_STREAK_BONUS = TimeUnit.HOURS.toMillis(12)
    }

    // ---------------- 状态 ----------------

    /** 三态读取：None / Active / Corrupt（损坏不能当成已解锁）。 */
    fun status(): LockStore.SessionState = store.sessionState()

    fun active(): LockSession? = (status() as? LockStore.SessionState.Active)?.session

    fun isLocked(): Boolean = status() is LockStore.SessionState.Active

    fun remainingMs(): Long = active()?.let { LockClock.remaining(it) } ?: 0L

    fun endAtWall(): Long = active()?.let {
        System.currentTimeMillis() + LockClock.remaining(it)
    } ?: 0L

    /** 解锁码：只在锁定期结束后才允许展示 */
    fun revealedCode(): String? {
        val s = active() ?: return storeLastCode()
        return if (LockClock.remaining(s) <= 0) s.code else null
    }

    private var lastCode: String? = null
    fun storeLastCodeCache(c: String?) { lastCode = c }
    private fun storeLastCode(): String? = lastCode

    fun cooldownRemainingMs(): Long = (store.cooldownUntil - System.currentTimeMillis()).coerceAtLeast(0)

    // ---------------- 操作 ----------------

    /** 开始一个锁定期。hours 会被硬上限夹住。 */
    fun start(hours: Int, mode: String = "SOFT"): Boolean {
        if (cooldownRemainingMs() > 0) return false
        // 损坏的 active 记录不是「未锁定」：不允许开新锁覆盖它（首次锁/紧急处理仍可走自己的入口）。
        if (store.sessionState() !== LockStore.SessionState.None) return false

        val wanted = TimeUnit.HOURS.toMillis(hours.toLong()).coerceIn(TimeUnit.MINUTES.toMillis(10), HARD_CAP_MS)
        val now = System.currentTimeMillis()
        val id = store.nextId()
        val code = SoftLockDriver.newCode()

        val s = LockSession(
            id = id,
            startedAt = now,
            remainingAtSync = wanted,
            syncedAtElapsed = SystemClock.elapsedRealtime(),
            endAtWall = now + wanted,
            mode = mode,
            code = code,
        )
        return store.saveSessionAndEvent(
            s,
            LockEvent(id, now, "LOCK", wanted, "开始锁定期 ${hours}h"),
        )
    }

    /** 按毫秒增减剩余时间，永远被硬上限夹住 */
    fun applyDelta(deltaMs: Long, note: String, type: String = if (deltaMs >= 0) "EXTEND" else "SHORTEN") {
        val s = store.activeSession() ?: return
        val remain = LockClock.remaining(s)
        val newRemain = (remain + deltaMs).coerceAtLeast(0).coerceAtMost(HARD_CAP_MS)

        val now = System.currentTimeMillis()
        val updated = s.copy(
            remainingAtSync = newRemain,
            syncedAtElapsed = SystemClock.elapsedRealtime(),
            endAtWall = now + newRemain,
        )
        store.saveSessionAndEvent(updated, LockEvent(s.id, now, type, deltaMs, note))

        if (newRemain <= 0) {
            lastCode = s.code
            store.closeSession(s.id, "TIMEOUT", "到期自动解锁")
        }
    }

    fun onDayCompleted(dayIndex: Int, manual: Boolean) {
        val amount = if (manual) PER_MANUAL_MS else PER_DAY_MS
        applyDelta(-amount, "完成 DAY $dayIndex${if (manual) "（手动打卡）" else ""}")
    }

    fun onDayMissed(dayIndex: Int, streak: Int) {
        var penalty = MISS_PENALTY
        if (streak >= 3) penalty += MISS_STREAK_BONUS
        applyDelta(penalty, "漏听 DAY $dayIndex（连续漏听 $streak 天）")
    }

    /** 无条件紧急解锁 */
    fun emergencyRelease(note: String?) {
        val s = store.activeSession()
        val now = System.currentTimeMillis()
        if (s != null) {
            lastCode = s.code
            store.closeSession(s.id, "EMERGENCY", note ?: "紧急解锁")
        }
        store.addEvent(LockEvent(s?.id ?: 0L, now, "EMERGENCY", 0, note))
        store.cooldownUntil = now + COOLDOWN_MS
    }

    /**
     * 检查单调时钟有没有被时间改动影响，顺便把该扣的时间扣掉。
     * 每次进程启动、每次进锁页面调用。
     */
    fun evaluate() {
        val s = store.activeSession() ?: return

        if (LockClock.tampered(s)) {
            store.addEvent(
                LockEvent(s.id, System.currentTimeMillis(), "TAMPER", 0, "检测到墙钟异常，已按单调时钟计")
            )
            store.resync(s)
        }

        val corrected = store.resync(s)
        if (LockClock.remaining(corrected) <= 0) {
            lastCode = corrected.code
            store.closeSession(corrected.id, "TIMEOUT", "到期自动解锁")
        }
    }

    /**
     * 漏听判定：把上次评估水位到今天之间、没有打卡的日子都算成漏听。
     * 不重复扣——水位会被推进。
     */
    fun evaluateMissedDays(checkedInEpochDays: Set<Long>) {
        if (store.activeSession() == null) return
        val today = com.local.bambi.data.LocalDay.today()
        val from = store.lastEvaluatedEpochDay
        if (from == 0L) {
            store.lastEvaluatedEpochDay = today - 1
            return
        }
        if (today - from < 2) return

        var streak = 0
        var cursor = from + 1
        while (cursor < today) {
            if (!checkedInEpochDays.contains(cursor)) {
                streak++
                onDayMissed(0, streak)
            } else {
                streak = 0
            }
            cursor++
        }
        store.lastEvaluatedEpochDay = today - 1
    }

    fun resetAll() {
        store.clearAll()
        lastCode = null
    }
}
