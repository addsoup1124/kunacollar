package com.local.bambi.player

import android.content.Context
import android.content.SharedPreferences

/**
 * 全局累计收听时长（毫秒）。
 *
 * 和按「计划:轮次」存的单轮时长分开存放：
 *   * 单轮时长在通关页显示「累计」，点「重置进度」时会被一起清掉；
 *   * 这个全局总数是项圈解除门槛的唯一依据，重置课程进度 / 刷新轮次都不能动它。
 *
 * 写入入口只有 [PlayerEngine.flushListen]（它只累加真实播放的时间）。
 * [resetForTest] / [addForTest] 只给隐藏的测试解码头用。
 */
object ListenLedger {

    private const val PREFS = "bambi_listening"
    private const val KEY_TOTAL = "total_ms"
    private const val KEY_SEEDED = "seeded_v1"
    private const val KEY_ROUNDS = "rounds_completed"
    private const val KEY_ROUNDS_SEEDED = "rounds_seeded_v1"

    private val lock = Any()
    private var sp: SharedPreferences? = null
    /** 落盘专用单线程队列：commit() 是阻塞 IO，不能放在主线程（暂停/切换/生命周期的调用方）。 */
    private val flushExecutor = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
        Thread(r, "bambi-listen-flush").apply { isDaemon = true }
    }

    /**
     * 进程内初始化一次。
     *
     * 升级迁移：老版本只把时长按「计划:轮次」记在 progress 的 `listen:*` 里。
     * 第一次跑新版本时把这些分项加总作为全局总数的起点（只做一次，之后重置进度也不受影响）。
     * 迁移本身放在 init 里做是幂等的：seeded_v1 写完就不再扫 progress。
     */
    fun init(ctx: Context) {
        synchronized(lock) {
            if (sp != null) return
            val app = ctx.applicationContext
            val p = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            sp = p
            if (!p.getBoolean(KEY_SEEDED, false)) {
                val sum = runCatching {
                    val all = app.getSharedPreferences("progress", Context.MODE_PRIVATE).all
                    all.entries.sumOf { (k, v) ->
                        if (k.startsWith("listen:") && v is Long) v else 0L
                    }
                }.getOrDefault(0L)
                p.edit()
                    .putLong(KEY_TOTAL, p.getLong(KEY_TOTAL, 0L) + sum.coerceAtLeast(0L))
                    .putBoolean(KEY_SEEDED, true)
                    .apply()
            }
        }
    }

    fun totalMs(): Long = synchronized(lock) {
        sp?.getLong(KEY_TOTAL, 0L) ?: 0L
    }

    /**
     * 终身完整完成轮次（跨课程、跨轮次；清空某门课进度不会清零）。
     * 给桌面学生证的 XP 用；旧数据第一次升级时由 [seedCompletedRounds] 按已有轮次补种。
     */
    fun completedRounds(): Int = synchronized(lock) {
        sp?.getInt(KEY_ROUNDS, 0) ?: 0
    }

    /** 只在 syncRoundComplete 把一轮推进到下一轮时调用一次。 */
    fun addCompletedRound() {
        synchronized(lock) {
            val p = sp ?: return
            p.edit().putInt(KEY_ROUNDS, p.getInt(KEY_ROUNDS, 0) + 1).apply()
        }
    }

    /**
     * 一次性给旧用户补种：读各课程当前 round-1 作为历史完成轮次。
     * 只认第一次升级后的值，之后即使重置课程进度也不动它。
     */
    fun seedCompletedRounds(count: Int) {
        synchronized(lock) {
            val p = sp ?: return
            if (p.getBoolean(KEY_ROUNDS_SEEDED, false)) return
            p.edit()
                .putInt(KEY_ROUNDS, maxOf(p.getInt(KEY_ROUNDS, 0), count.coerceAtLeast(0)))
                .putBoolean(KEY_ROUNDS_SEEDED, true)
                .apply()
        }
    }

    /** 只由播放引擎在真实播放后调用。 */
    fun add(deltaMs: Long) {
        if (deltaMs <= 0L) return
        synchronized(lock) {
            val p = sp ?: return
            // Memory-fast path; PlayerEngine periodically calls flush() for durable writes.
            p.edit().putLong(KEY_TOTAL, p.getLong(KEY_TOTAL, 0L) + deltaMs).apply()
        }
    }

    /** Force queued listen-time writes to disk (pause/stop/track-change and every 30s while playing). */
    fun flush() {
        val p = synchronized(lock) { sp } ?: return
        // 队列串行执行、顺序落盘；add() 的 apply() 已先更新内存，commit 写到的也是最新累计值。
        flushExecutor.execute { runCatching { p.edit().commit() } }
    }

    // ---------------- 仅隐藏测试面板使用 ----------------

    fun resetForTest() {
        synchronized(lock) {
            sp?.edit()?.putLong(KEY_TOTAL, 0L)?.apply()
        }
    }
}
