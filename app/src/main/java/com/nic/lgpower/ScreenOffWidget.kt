package com.nic.lgpower

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews

class ScreenOffWidget : AppWidgetProvider() {

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray
    ) {
        appWidgetIds.forEach { updateWidget(context, appWidgetManager, it) }
    }

    companion object {
        fun updateWidget(context: Context, appWidgetManager: AppWidgetManager, widgetId: Int) {
            val views = RemoteViews(context.packageName, R.layout.widget_screen_off_layout)
            val pi = LGPowerWidget.activityPendingIntent(context, 1, Intent(context, ScreenOffActivity::class.java))
            views.setOnClickPendingIntent(R.id.widget_screen_off_root, pi)
            appWidgetManager.updateAppWidget(widgetId, views)
        }
    }
}
