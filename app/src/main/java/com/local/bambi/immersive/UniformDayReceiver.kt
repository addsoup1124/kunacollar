package com.local.bambi.immersive

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * 每天 00:00:05 的「换今日壁纸」闹钟。
 *
 * 只有手机制服还穿着时 Uniform.refreshWallpaperForToday() 才会动手；
 * 换完后接着排下一天。解码/写壁纸可能要一两秒，所以用 goAsync + 后台线程，不堵广播主线程。
 */
class UniformDayReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent?) {
        val app = ctx.applicationContext
        val pending = goAsync()
        Thread {
            try {
                runCatching { Uniform.refreshWallpaperForToday(app) }
                runCatching { Uniform.rescheduleDayAlarm(app) }
            } finally {
                runCatching { pending.finish() }
            }
        }.start()
    }
}
