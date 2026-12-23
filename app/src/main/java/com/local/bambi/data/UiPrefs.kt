package com.local.bambi.data

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * 界面开关。
 *
 * 「论坛」「地图」「锁」这三个页签默认**关闭**，关闭时不出现在悬浮导航栏里。
 * 用户想要就去设置里打开 —— 一装上就摆五个页签太满，而且这三个都是可选玩法。
 *
 * 用 Compose 的 mutableStateOf 存，是为了改完之后导航栏能立刻跟着变，
 * 不用手动通知谁刷新。
 */
object UiPrefs {

    private const val SP = "bambi"

    var showForum by mutableStateOf(false)
        private set
    var showMap by mutableStateOf(false)
        private set
    var showLock by mutableStateOf(false)
        private set
    /** 计划页头部是否显示「累计被使用」；默认开，喜欢简洁的用户可在 设置→界面 关掉。 */
    var showUsedTotal by mutableStateOf(true)
        private set
    /** 睡眠模式：当天队列播完后自动循环当天计划，直到手动停止/关闭开关。 */
    var sleepLoop by mutableStateOf(false)
        private set

    /** 启动时读一次 */
    fun load(ctx: Context) {
        val sp = ctx.getSharedPreferences(SP, Context.MODE_PRIVATE)
        showForum = sp.getBoolean("ui/forum", false)
        showMap = sp.getBoolean("ui/map", false)
        showLock = sp.getBoolean("ui/lock", false)
        showUsedTotal = sp.getBoolean("ui/used_total", true)
        sleepLoop = sp.getBoolean("play/sleep_loop", false)
    }

    fun setForum(ctx: Context, on: Boolean) {
        showForum = on
        ctx.getSharedPreferences(SP, Context.MODE_PRIVATE)
            .edit().putBoolean("ui/forum", on).apply()
    }

    fun setMap(ctx: Context, on: Boolean) {
        showMap = on
        ctx.getSharedPreferences(SP, Context.MODE_PRIVATE)
            .edit().putBoolean("ui/map", on).apply()
    }

    fun setLock(ctx: Context, on: Boolean) {
        showLock = on
        ctx.getSharedPreferences(SP, Context.MODE_PRIVATE)
            .edit().putBoolean("ui/lock", on).apply()
    }

    fun setShowUsedTotal(ctx: Context, on: Boolean) {
        showUsedTotal = on
        ctx.getSharedPreferences(SP, Context.MODE_PRIVATE)
            .edit().putBoolean("ui/used_total", on).apply()
    }

    fun setSleepLoop(ctx: Context, on: Boolean) {
        sleepLoop = on
        ctx.getSharedPreferences(SP, Context.MODE_PRIVATE)
            .edit().putBoolean("play/sleep_loop", on).apply()
    }
}
