package com.nic.lgpower

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews

class OkButtonWidget : AppWidgetProvider() {

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray
    ) {
        appWidgetIds.forEach { updateWidget(context, appWidgetManager, it) }
    }

    companion object {
        // LG NEC OK/Enter button: address=0x04, command=0x44
        // Stored as bit-reversed bytes: 0x20 DF 22 DD
        val LG_OK_PATTERN: IntArray = LGPowerWidget.buildNecPattern(0x20DF22DDL)

        fun updateWidget(context: Context, appWidgetManager: AppWidgetManager, widgetId: Int) {
            val views = RemoteViews(context.packageName, R.layout.widget_ok_layout)
            val intent = Intent(context, IrActivity::class.java)
                .putExtra(IrActivity.EXTRA_PATTERN, LG_OK_PATTERN)
            views.setOnClickPendingIntent(
                R.id.widget_ok_root,
                LGPowerWidget.activityPendingIntent(context, 2, intent),
            )
            appWidgetManager.updateAppWidget(widgetId, views)
        }
    }
}
