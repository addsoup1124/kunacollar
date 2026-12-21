package com.local.bambi.widget

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import com.local.bambi.player.PlayerEngine

/**
 * Bambi 桌面小组件。
 *
 * 只做两件事：
 *  1. 摆放 / 系统请求更新时渲染
 *  2. 收到播放键点击时切播放/暂停，然后立刻刷新
 *
 * 播放键在没有播放队列时点不动 —— 那是正常状态（还没选过课）。
 * 点卡片本身会打开 App，那种情况交给 PendingIntent 的 Activity 处理。
 */
class BambiWidget : AppWidgetProvider() {

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray
    ) {
        WidgetUpdater.refreshMedium(context)
    }

    override fun onReceive(context: Context, intent: Intent) {
        // 系统深浅色切换后，RemoteViews 里按状态写死的文字颜色不会自己重算；
        // 主动刷新一次，让背景/文字/按钮都按新配色重建。
        if (intent.action == Intent.ACTION_CONFIGURATION_CHANGED) {
            WidgetUpdater.refresh(context)
            return
        }
        super.onReceive(context, intent)
        if (intent.action == ACTION_TOGGLE) {
            val hasQueue = runCatching {
                PlayerEngine.state.value.queue.isNotEmpty()
            }.getOrDefault(false)
            if (hasQueue) {
                runCatching { PlayerEngine.toggle() }
            }
            WidgetUpdater.refreshMedium(context)
        }
    }

    companion object {
        const val ACTION_TOGGLE = "com.local.bambi.widget.TOGGLE"
    }
}
