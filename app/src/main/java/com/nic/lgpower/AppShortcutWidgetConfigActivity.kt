package com.nic.lgpower

import android.app.Activity
import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.ImageView
import android.widget.ListView
import android.widget.TextView

class AppShortcutWidgetConfigActivity : Activity() {

    private var widgetId = AppWidgetManager.INVALID_APPWIDGET_ID

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setResult(RESULT_CANCELED)

        widgetId = runCatching {
            intent?.getIntExtra(
                AppWidgetManager.EXTRA_APPWIDGET_ID,
                AppWidgetManager.INVALID_APPWIDGET_ID,
            ) ?: AppWidgetManager.INVALID_APPWIDGET_ID
        }.getOrDefault(AppWidgetManager.INVALID_APPWIDGET_ID)

        if (widgetId == AppWidgetManager.INVALID_APPWIDGET_ID) { finish(); return }
        val widgetInfo = AppWidgetManager.getInstance(this).getAppWidgetInfo(widgetId)
        if (widgetInfo?.provider?.packageName != packageName) { finish(); return }

        setContentView(R.layout.activity_shortcut_widget_config)
        SystemBars.applyTo(this, findViewById(android.R.id.content), ThemeManager.getActiveTheme(this).windowBg)

        val client = WebOsClient(this)
        val shortcuts = client.loadShortcuts()

        val list = findViewById<ListView>(R.id.shortcut_list)
        list.adapter = ShortcutPickerAdapter(this, client, shortcuts)
        list.setOnItemClickListener { _, _, position, _ ->
            val prefs = getSharedPreferences("shortcut_widgets", MODE_PRIVATE)
            prefs.edit().putInt("slot_$widgetId", position).apply()

            val manager = AppWidgetManager.getInstance(this)
            AppShortcutWidget.updateWidget(this, manager, widgetId)

            setResult(RESULT_OK, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId))
            finish()
        }
    }

    private class ShortcutPickerAdapter(
        private val context: Context,
        private val client: WebOsClient,
        private val apps: List<WebOsClient.TvApp>
    ) : BaseAdapter() {

        override fun getCount() = apps.size
        override fun getItem(pos: Int) = apps[pos]
        override fun getItemId(pos: Int) = pos.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val view = convertView ?: LayoutInflater.from(context)
                .inflate(R.layout.item_shortcut_picker, parent, false)

            val app = apps[position]
            view.findViewById<TextView>(R.id.picker_label).text = app.title

            val iconView = view.findViewById<ImageView>(R.id.picker_icon)
            AppExecutors.io {
                val circle = client.loadCachedIcon(app.id)?.let { IconRenderer.toCircle(it, cacheKey = app.id) }
                    ?: IconRenderer.makeLetterCircle(app.title, bgColor = 0xFF555577.toInt(), size = 96)
                (context as Activity).runOnUiThread { iconView.setImageBitmap(circle) }
            }

            return view
        }
    }
}
