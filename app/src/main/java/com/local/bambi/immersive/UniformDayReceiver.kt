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
                runCatching { UniformQueue.onDailyRefresh(app) }
                runCatching { UniformDayAlarm.reschedule(app) }
            } finally {
                runCatching { pending.finish() }
            }
        }.start()
    }
}
