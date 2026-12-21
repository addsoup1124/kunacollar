package com.local.bambi.player

import android.content.Context
import android.content.SharedPreferences

/**
 * 播放进度记忆。M2 先用 SharedPreferences，M4 换 Room。
 * key = "day:order"
 */
class ProgressStore(ctx: Context) {

    private val sp: SharedPreferences =
        ctx.getSharedPreferences("progress", Context.MODE_PRIVATE)

    fun positionOf(key: String): Int = sp.getInt("pos:$key", 0)

    fun savePosition(key: String, ms: Int) {
        sp.edit().putInt("pos:$key", ms).apply()
    }

    fun markCompleted(key: String) {
        sp.edit().putBoolean("done:$key", true).putInt("pos:$key", 0).apply()
    }

    /**
     * 把"已完成"撤回来。沉浸模式的停表补时要用：
     * 这一首听着的时候人离开过，那它就不算听完，得重放。
     */
    fun unmarkCompleted(key: String) {
        sp.edit().putBoolean("done:$key", false).apply()
    }

    fun isCompleted(key: String): Boolean = sp.getBoolean("done:$key", false)

    fun playCount(key: String): Int = sp.getInt("cnt:$key", 0)

    fun bumpPlayCount(key: String) {
        sp.edit().putInt("cnt:$key", playCount(key) + 1).apply()
    }

    fun clearPosition(key: String) {
        sp.edit().remove("pos:$key").apply()
    }

    /**
     * 一次性迁移：把"加轮次之前"存的单曲进度复制成带轮次的键。
     *
     * 以前的键是 `计划:天:序号`（没有轮次），5.69 改成 `计划:轮次:天:序号` 之后，
     * 旧数据读不到，表现为"当时正在听的那一天一首都没听、从第 1 首重来"。
     *
     * 规则（刻意保守）：
     *   * 只补**新键不存在**的条目，绝不覆盖新数据；
     *   * 只迁移到第 1 轮 —— 旧键分不清是哪一轮写的，第 2 轮以后复制过去反而会污染；
     *   * 只认 done / pos / cnt 三种键，`listen:` 本来就不受影响。
     *
     * @return 迁移了多少条
     */
    fun migrateLegacyRoundKeys(planId: String): Int {
        val snapshot = sp.all
        val e = sp.edit()
        var moved = 0
        for ((rawKey, value) in snapshot) {
            val prefix = when {
                rawKey.startsWith("done:") -> "done:"
                rawKey.startsWith("pos:") -> "pos:"
                rawKey.startsWith("cnt:") -> "cnt:"
                else -> continue
            }
            val key = rawKey.removePrefix(prefix)
            if (!key.startsWith("$planId:")) continue
            val rest = key.removePrefix("$planId:")
            val parts = rest.split(":")
            // 旧键 rest = "天:序号"（2 段）；新键 rest = "轮次:天:序号"（3 段）
            if (parts.size != 2) continue
            val target = "$prefix$planId:1:${parts[0]}:${parts[1]}"
            if (snapshot.containsKey(target)) continue
            when (value) {
                is Boolean -> e.putBoolean(target, value)
                is Int -> e.putInt(target, value)
                else -> continue
            }
            moved++
        }
        if (moved > 0) e.apply()
        return moved
    }

    // ---------------- 累计收听时长 ----------------

    /**
     * 累计收听的**实际播放时长**（毫秒）。
     *
     * 存的是墙钟时间，不是"内容时长"：
     *   * 倍速播放照实际耗时算（1.5 倍速听 30 分钟就是 30 分钟）
     *   * 重复听会累加 —— 这套内容本来就建议前面几天多听几轮
     *   * 拖进度条来回跳不会虚增，因为跟的是播放时长而不是播放位置
     *
     * 打卡和这个数是**两套独立的记录**：重听已完成的天不会重复打卡，
     * 但时长照加。
     */
    fun listenMs(key: String): Long = sp.getLong("listen:$key", 0L)

    fun addListenMs(key: String, delta: Long) {
        if (delta <= 0) return
        sp.edit().putLong("listen:$key", listenMs(key) + delta).apply()
    }

    companion object {
        /**
         * 单曲的键。**必须带 planId。**
         *
         * 原来这里是 `"$dayIndex:$order"`，没有计划前缀，于是两套课共用同一格：
         *   20 天计划的 DAY 9  ->  "9:1" "9:2" ...
         *   Slavedoll 的 DAY 9 ->  "9:1" "9:2" ...   完全撞上
         *
         * 结果：在 20 天计划里听过 DAY 9 之后，切到 Slavedoll 听 DAY 9，
         * 引擎读到的"已完成"是另一套课留下的，一天刚点开就被判成整组听完，
         * onDayFinished 提前触发，通关判定也就永远等不到正确的时机。
         *
         * 打卡记录（CourseRepository）本来就是按计划分开的，
         * 播放进度不分开的话两套数据对不上。
         */
        /**
         * 单曲的键。**必须带 planId 和轮次。**
         *
         * 不带轮次的后果：第一轮把某天 6 首都标记成已完成之后，第二轮再听这天，
         * 第一首一放完"当天所有曲目都播完了"就成立，打卡、锁定期推进、制服还原
         * 全都会提前触发 —— 一天的 1.5 小时只剩一首歌。
         * 打卡记录（CourseRepository）本来就是按轮次分的，播放进度也必须分。
         */
        fun keyOf(planId: String, round: Int, dayIndex: Int, order: Int) =
            "$planId:$round:$dayIndex:$order"

        /** 累计时长的键：按 计划 + 轮次 分开，这样"本轮听了多久"能单独取 */
        fun listenKeyOf(planId: String, round: Int) = "$planId:$round"
    }
}
