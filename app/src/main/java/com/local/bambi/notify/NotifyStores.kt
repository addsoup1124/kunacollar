package com.local.bambi.notify

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** 通知时机的持久化。默认准时，跟原来行为一致。 */
object NotifyStores {

    private const val SP = "bambi"

    var timing by mutableStateOf(NotifyPrefs.Timing.EXACT)
        private set

    fun load(ctx: Context) {
        val sp = ctx.getSharedPreferences(SP, Context.MODE_PRIVATE)
        timing = runCatching {
            NotifyPrefs.Timing.valueOf(sp.getString("notify/timing", null) ?: "EXACT")
        }.getOrDefault(NotifyPrefs.Timing.EXACT)
    }

    fun setTiming(ctx: Context, t: NotifyPrefs.Timing) {
        timing = t
        ctx.getSharedPreferences(SP, Context.MODE_PRIVATE)
            .edit().putString("notify/timing", t.name).apply()
    }
}
