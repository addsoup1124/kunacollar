package com.local.bambi.widget

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context

/**
 * 2x2「状态」小组件。
 * 只显示图标 + 状态名 + 一行进度，点整体直接开始今天该听的课。
 */
class BambiWidgetSmall : AppWidgetProvider() {
    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray
    ) {
        WidgetUpdater.refreshSmall(context)
    }
}
