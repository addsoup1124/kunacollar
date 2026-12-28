package com.local.bambi.lock

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 本机锁判定的诊断记录，随现有「设置 → 系统 → 诊断」导出。
 *
 * 只记录：时间、模型版本、概率、三档结论、通过阈值、画面亮度/清晰度统计。
 * 刻意不记录：照片/缩略图、像素、文件路径、EXIF、账号、设备标识。
 * 用户主动导出后，我们只能看到这些数字，拿不到真实照片。
 */
object LockModelDiag {
    private const val SP = "lock-model-diag"
    private const val KEY_EVENTS = "events"
    private const val MAX_EVENTS = 60
    private val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)

    fun record(ctx: Context, probability: Float, quality: LocalLockVerifier.Quality) {
        runCatching {
            val sp = ctx.applicationContext.getSharedPreferences(SP, Context.MODE_PRIVATE)
            val old = JSONArray(sp.getString(KEY_EVENTS, "[]"))
            val event = JSONObject()
                .put("t", System.currentTimeMillis())
                .put("p", (probability * 1000f).toInt() / 1000.0)
                .put("d", LocalLockPolicy.decide(probability).name.lowercase(Locale.US))
                .put("b", quality.brightness)
                .put("s", quality.sharpness)
            val next = JSONArray()
            val start = (old.length() + 1 - MAX_EVENTS).coerceAtLeast(0)
            for (i in start until old.length()) next.put(old.get(i))
            next.put(event)
            sp.edit().putString(KEY_EVENTS, next.toString()).apply()
        }
    }

    /** 诊断报告里的「锁打卡本机判定」段。不含照片，也不含任何文件路径。 */
    fun summary(ctx: Context): String = buildString {
        appendLine("模型: ${LocalLockPolicy.MODEL_VERSION}  输入 ${LocalLockPolicy.INPUT_SIZE}x${LocalLockPolicy.INPUT_SIZE}")
        appendLine("阈值: pass>=${LocalLockPolicy.PASS_THRESHOLD} retry>=${LocalLockPolicy.RETRY_THRESHOLD} (以下=not_worn)")
        appendLine("隐私: 仅时间/概率/结论/亮度/清晰度统计；不含照片、缩略图、像素、路径、EXIF、账号、设备标识。")
        val arr = runCatching {
            JSONArray(ctx.applicationContext.getSharedPreferences(SP, Context.MODE_PRIVATE).getString(KEY_EVENTS, "[]"))
        }.getOrElse { JSONArray() }
        if (arr.length() == 0) {
            appendLine("判定记录: 暂无")
            return@buildString
        }
        var pass = 0
        var retry = 0
        var fail = 0
        for (i in 0 until arr.length()) {
            when (arr.optJSONObject(i)?.optString("d")) {
                "worn" -> pass++
                "uncertain" -> retry++
                else -> fail++
            }
        }
        appendLine("判定记录: ${arr.length()} 条（最多保留 $MAX_EVENTS 条） worn=$pass uncertain=$retry not_worn=$fail")
        for (i in 0 until arr.length()) {
            val e = arr.optJSONObject(i) ?: continue
            val t = fmt.format(Date(e.optLong("t")))
            appendLine("$t  p=${e.optDouble("p", 0.0)}  ${e.optString("d")}  brightness=${e.optInt("b")}  sharpness=${e.optInt("s")}")
        }
    }
}
