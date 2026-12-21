package com.local.bambi.immersive

import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Process
import android.provider.Settings

/**
 * 「用量访问」这条独立通道。
 *
 * 为什么需要它：无障碍服务是限制应用的主通道，但它随时可能被系统/玩家关掉，
 * 而 Android **不允许应用自己重新打开**。关掉之后主通道彻底失效 ——
 * 这里用「使用情况访问」（PACKAGE_USAGE_STATS）作为**另一条不相关的权限**，
 * 照样能知道前台是哪个 App，于是限制还能继续生效。
 *
 * 它只能读"哪个应用在前台"，读不到界面内容；和细判定相比只是少了事件推送，
 * 靠轮询补上。
 */
object UsageAccess {

    /** 有没有拿到「使用情况访问」。 */
    fun granted(ctx: Context): Boolean = runCatching {
        val appOps = ctx.getSystemService(AppOpsManager::class.java) ?: return false
        val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            appOps.unsafeCheckOpNoThrow(
                AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), ctx.packageName
            )
        } else {
            @Suppress("DEPRECATION")
            appOps.checkOpNoThrow(
                AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), ctx.packageName
            )
        }
        mode == AppOpsManager.MODE_ALLOWED
    }.getOrDefault(false)

    fun settingsIntent(): Intent =
        Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    /**
     * 最近 [withinMs] 内最后出现在前台的包名。
     *
     * 只回看一个短窗口：限制应用关心的是"现在",不是历史。
     */
    fun lastForeground(ctx: Context, withinMs: Long = 12_000L): String? = runCatching {
        val usm = ctx.getSystemService(UsageStatsManager::class.java) ?: return null
        val now = System.currentTimeMillis()
        val events = usm.queryEvents(now - withinMs, now) ?: return null
        val ev = UsageEvents.Event()
        var last: String? = null
        var lastTs = 0L
        while (events.hasNextEvent()) {
            events.getNextEvent(ev)
            val fg = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ev.eventType == UsageEvents.Event.ACTIVITY_RESUMED
            } else {
                @Suppress("DEPRECATION")
                ev.eventType == UsageEvents.Event.MOVE_TO_FOREGROUND
            }
            if (fg && ev.timeStamp >= lastTs) {
                last = ev.packageName
                lastTs = ev.timeStamp
            }
        }
        last
    }.getOrNull()
}
