package com.local.bambi.immersive

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * 每天 00:00:05 的「换今日壁纸」闹钟。
 *
 * 只有手机制服还穿着且壁纸不是今天的才会换；通过 UniformQueue 的单线程 worker 执行（避免与穿戴/还原并发写壁纸）。
 * 换完后接着排下一天。
 */
class UniformDayReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent?) {
        val app = ctx.applicationContext
        val pending = goAsync()
        Thread {
            try {
                val done = runCatching { UniformQueue.onDailyRefresh(app) }.getOrNull()
                runCatching { UniformDayAlarm.reschedule(app) }
                // 等 worker 上的换壁纸真正执行完（成功或失败）后再结束广播；只入队就 finish 的话，
                // 系统可能在壁纸还没写之前回收进程，这次零点换壁纸就丢了。
                runCatching { done?.get() }
            } finally {
                runCatching { pending.finish() }
            }
        }.start()
    }
}
