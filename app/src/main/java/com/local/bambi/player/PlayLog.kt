package com.local.bambi.player

import android.content.Context
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 播放链路日志。
 *
 * 为什么单独一个文件：播放是"出了问题只能靠回忆"的那类 bug ——
 * 单曲重复、跳歌、打卡不触发，全靠"当时点了几下"说不清。
 * 这里把**每次切换曲目 / 每次播完的判定依据**落到
 * `Android/data/<pkg>/files/playback-log.txt`，插电脑或文件管理器就能取出来。
 *
 * 只记决策，不记音频内容；超过 128 KB 自动清空重来。
 */
object PlayLog {

    private const val TAG = "BambiPlay"
    private const val NAME = "playback-log.txt"

    fun log(ctx: Context, msg: String) {
        Log.i(TAG, msg)
        runCatching {
            val base = ctx.getExternalFilesDir(null) ?: return@runCatching
            base.mkdirs()
            val f = File(base, NAME)
            if (f.exists() && f.length() > 128_000) f.delete()
            val ts = SimpleDateFormat("MM-dd HH:mm:ss", Locale.US).format(Date())
            f.appendText("$ts  $msg\n")
        }
    }
}
