package com.local.bambi.immersive

import android.content.Context
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings

/**
 * 方向锁定（`Settings.System.ACCELEROMETER_ROTATION`）变化记录。
 *
 * 为什么要有这个：之前只有"被取消了"这个现象，但拿不到时间点和上下文，
 * 分不清是控制中心磁贴被点了、某个 App 写了设置、还是系统自己清的。
 * 这里挂一个 ContentObserver，值一变就往 App 日志里写一行：
 *
 *   时间（日志自带）｜ 旧值 -> 新值 ｜ 当时前台是谁 ｜ 是否在播放 ｜ 当前档位
 *
 * 进程活着的时候才记（App 没起来时不注册），但"用着用着就变"那种场景
 * 正好都是进程活着的时候，够用。日志落 `getExternalFilesDir/uniform-log.txt`，
 * 数据线能直接拷出来。
 */
object RotationWatch {

    private var started = false
    private var last: Int? = null

    fun start(ctx: Context) {
        if (started) return
        started = true
        val app = ctx.applicationContext
        val resolver = app.contentResolver

        fun read(): Int? = runCatching {
            Settings.System.getInt(resolver, Settings.System.ACCELEROMETER_ROTATION)
        }.getOrNull()

        last = read()
        runCatching { Uniform.log(app, "方向锁定起点：${describe(last)}") }

        runCatching {
            resolver.registerContentObserver(
                Settings.System.getUriFor(Settings.System.ACCELEROMETER_ROTATION),
                false,
                object : ContentObserver(Handler(Looper.getMainLooper())) {
                    override fun onChange(selfChange: Boolean) {
                        val now = read()
                        val old = last
                        if (now == old) return
                        last = now
                        runCatching {
                            Uniform.log(
                                app,
                                "方向锁定变化：${describe(old)} -> ${describe(now)}" +
                                    "｜前台=${BambiAccessibilityService.lastPackage ?: "?"}" +
                                    "｜播放=${com.local.bambi.player.PlayerEngine.isPlayingNow()}" +
                                    "｜档位=${ImmersivePrefs.mode.name}" +
                                    "｜期=${LockTerm.active}",
                            )
                        }
                    }
                },
            )
        }
    }

    private fun describe(v: Int?): String = when {
        v == null -> "读不到"
        v == 0 -> "锁定(0)"
        v == 1 -> "自动旋转(1)"
        else -> "其它($v)"
    }
}
