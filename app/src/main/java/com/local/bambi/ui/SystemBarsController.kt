package com.local.bambi.ui

import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

/**
 * 主界面收起系统导航栏（从 MainActivity.kt 拆出，行为不变）：
 * 保留状态栏，只隐藏导航栏；必须 400ms 去抖，避免 hide 触发的 inset 变化形成循环（§12.48）。
 */
internal class SystemBarsController {
    private var lastHideAt = 0L

    fun apply(activity: ComponentActivity) {
        val now = SystemClock.elapsedRealtime()
        if (now - lastHideAt < 400) return
        lastHideAt = now
        WindowCompat.getInsetsController(activity.window, activity.window.decorView).apply {
            systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.navigationBars())
        }
    }
}
