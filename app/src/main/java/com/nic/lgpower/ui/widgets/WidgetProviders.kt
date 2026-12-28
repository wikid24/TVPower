package com.nic.lgpower.ui.widgets

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.SizeF
import android.view.View
import android.widget.RemoteViews
import com.nic.lgpower.R
import com.nic.lgpower.core.AppExecutors
import com.nic.lgpower.core.AppPrefs
import com.nic.lgpower.core.DeviceCapabilities
import com.nic.lgpower.core.TvStore
import com.nic.lgpower.core.network.HomeNetworkDetector
import com.nic.lgpower.devices.pc.BluetoothHidClient
import com.nic.lgpower.devices.pc.PcShortcutStore
import com.nic.lgpower.core.cache.AppIconCache
import com.nic.lgpower.devices.pc.WifiPcClient
import com.nic.lgpower.devices.smarthome.SmartHomeStore
import com.nic.lgpower.quickaccess.BluetoothWidgetService
import com.nic.lgpower.quickaccess.QuickAccessPrefs
import com.nic.lgpower.ui.quickpad.QuickPadActivity
import com.nic.lgpower.ui.theme.IconRenderer

private fun AppWidgetProvider.runWidgetAsync(block: () -> Unit) {
    val pending = runCatching { goAsync() }.getOrNull()
    if (pending == null) {
        block()
        return
    }
    val finished = java.util.concurrent.atomic.AtomicBoolean(false)
    val mainHandler = Handler(Looper.getMainLooper())
    val finishGuard = Runnable {
        if (finished.compareAndSet(false, true)) {
            runCatching { pending.finish() }
        }
    }
    // Always release BroadcastReceiver before Android's 10s ANR limit even if multiple LAN probes stall
    mainHandler.postDelayed(finishGuard, 8_000L)
    AppExecutors.forDevice("__widget_refresh__") {
        try {
            block()
        } finally {
            mainHandler.removeCallbacks(finishGuard)
            finishGuard.run()
        }
    }
}

/**
 * 1×1 / 2×1 reconfigurable single-tap action widget (Device command, App shortcut,
 * Smart Lights toggle/scene, or Open Remote).
 */
class QuickActionWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        val appCtx = context.applicationContext
        val ids = appWidgetIds.copyOf()
        runWidgetAsync {
            val prefs = AppPrefs.get(appCtx)
            HomeNetworkDetector.syncNetworkMonitor(appCtx, prefs)
            ids.forEach { WidgetRenderer.updateQuickAction(appCtx, appWidgetManager, it) }
        }
    }

    override fun onAppWidgetOptionsChanged(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int,
        newOptions: Bundle,
    ) {
        val appCtx = context.applicationContext
        val optsCopy = Bundle(newOptions)
        runWidgetAsync {
            WidgetRenderer.updateQuickAction(appCtx, appWidgetManager, appWidgetId, optsCopy)
        }
    }

    override fun onDeleted(context: Context, appWidgetIds: IntArray) {
        val prefs = AppPrefs.get(context)
        appWidgetIds.forEach { WidgetConfigStore.delete(prefs, it) }
        HomeNetworkDetector.syncNetworkMonitor(context, prefs)
    }
}

/**
 * 4×1 / 4×2 reconfigurable multi-button home-screen remote bar (1–5 customizable buttons).
 */
class MiniRemoteWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        val appCtx = context.applicationContext
        val ids = appWidgetIds.copyOf()
        runWidgetAsync {
            val prefs = AppPrefs.get(appCtx)
            HomeNetworkDetector.syncNetworkMonitor(appCtx, prefs)
            ids.forEach { WidgetRenderer.updateMiniRemote(appCtx, appWidgetManager, it) }
        }
    }

    override fun onAppWidgetOptionsChanged(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int,
        newOptions: Bundle,
    ) {
        val appCtx = context.applicationContext
        val optsCopy = Bundle(newOptions)
        runWidgetAsync {
            WidgetRenderer.updateMiniRemote(appCtx, appWidgetManager, appWidgetId, optsCopy)
        }
    }

    override fun onDeleted(context: Context, appWidgetIds: IntArray) {
        val prefs = AppPrefs.get(context)
        appWidgetIds.forEach { WidgetConfigStore.delete(prefs, it) }
        HomeNetworkDetector.syncNetworkMonitor(context, prefs)
    }
}

/**
 * 3×3 / 4×3 reconfigurable home-screen D-Pad widget with OK, Back, Home, Volume,
 * optional Power/Mute/Play row, and a 1-tap Swipe/Trackpad overlay button.
 */
class DpadRemoteWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        val appCtx = context.applicationContext
        val ids = appWidgetIds.copyOf()
        runWidgetAsync {
            val prefs = AppPrefs.get(appCtx)
            HomeNetworkDetector.syncNetworkMonitor(appCtx, prefs)
            ids.forEach { WidgetRenderer.updateDpadRemote(appCtx, appWidgetManager, it) }
        }
    }

    override fun onAppWidgetOptionsChanged(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int,
        newOptions: Bundle,
    ) {
        val appCtx = context.applicationContext
        val optsCopy = Bundle(newOptions)
        runWidgetAsync {
            WidgetRenderer.updateDpadRemote(appCtx, appWidgetManager, appWidgetId, optsCopy)
        }
    }

    override fun onDeleted(context: Context, appWidgetIds: IntArray) {
        val prefs = AppPrefs.get(context)
        appWidgetIds.forEach { WidgetConfigStore.delete(prefs, it) }
        HomeNetworkDetector.syncNetworkMonitor(context, prefs)
    }
}

