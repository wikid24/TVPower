package com.nic.lgpower

import android.app.Activity
import android.app.Application
import android.os.Bundle
import com.nic.lgpower.core.AppExecutors
import com.nic.lgpower.core.AppPrefs
import com.nic.lgpower.core.HeadlessIdleReaper
import com.nic.lgpower.core.TvStore
import com.nic.lgpower.core.network.HomeNetworkDetector
import com.nic.lgpower.devices.pc.BluetoothHidClient
import com.nic.lgpower.devices.pc.BluetoothPcDriver
import com.nic.lgpower.quickaccess.BluetoothWidgetService
import com.nic.lgpower.quickaccess.NotificationMiniRemote
import com.nic.lgpower.ui.widgets.WidgetConnectionStatus

/**
 * Application entry point providing uniform foreground/background tracking across every Activity
 * (including Settings, TvDetail, Setup, WidgetConfig, and QuickPad) so [HeadlessIdleReaper]
 * always keeps sockets warm while any screen is visible and reaps them after leaving the app.
 *
 * Also observes process-wide [BluetoothHidClient] state transitions so Bluetooth PC home-screen
 * widget connection dots stay accurate across app switches and launcher pages.
 */
class TvPowerApp : Application() {

    override fun onCreate() {
        super.onCreate()
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityStarted(activity: Activity) {
                HeadlessIdleReaper.onUiStarted(activity)
            }

            override fun onActivityStopped(activity: Activity) {
                HeadlessIdleReaper.onUiStopped(activity)
            }

            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
            override fun onActivityResumed(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        })

        val appCtx = applicationContext
        val startupPrefs = AppPrefs.get(appCtx)
        // Purge stale backup export/share temp files and postponed/cancelled update APKs,
        // preserving any APK actively awaiting REQUEST_INSTALL_PACKAGES across process restart.
        val pendingUpdateApkName = com.nic.lgpower.core.update.AppUpdater
            .getPendingInstallVersion(startupPrefs)
            ?.let { com.nic.lgpower.core.update.AppUpdater.apkFileNameForVersion(it) }
        AppExecutors.io {
            com.nic.lgpower.core.SettingsBackup.purgeShareTempFiles(appCtx)
            runCatching {
                java.io.File(appCtx.cacheDir, "updates").listFiles()?.forEach { file ->
                    if (pendingUpdateApkName == null || file.name != pendingUpdateApkName) {
                        file.delete()
                    }
                }
            }
        }
        BluetoothPcDriver.isExternalSessionHeld = { BluetoothWidgetService.isHoldingConnection() }
        // Re-register lightweight lock-screen & home-network monitors after OS process restarts
        NotificationMiniRemote.syncLockScreenMonitor(appCtx, startupPrefs)
        HomeNetworkDetector.syncNetworkMonitor(appCtx, startupPrefs)

        // BluetoothHidDevice was added in API 28; attach widget-dot observer lazily when
        // BluetoothHidClient is first initialized (avoids spawning BT threads for non-BT users).
        if (BluetoothHidClient.isSupported()) {
            BluetoothHidClient.setOnInstanceCreated { bt ->
                bt.addStateListener { state ->
                    when (state) {
                        is BluetoothHidClient.State.Connected -> {
                            AppExecutors.io {
                                val prefs = AppPrefs.get(appCtx)
                                TvStore.list(prefs)
                                    .filter { TvStore.isBtPc(it) }
                                    .forEach { dev ->
                                        val matches = dev.bluetoothAddress.isNotBlank() &&
                                            dev.bluetoothAddress.equals(state.address, ignoreCase = true)
                                        WidgetConnectionStatus.recordResult(appCtx, dev.id, connected = matches)
                                    }
                            }
                        }
                        BluetoothHidClient.State.Disconnected,
                        BluetoothHidClient.State.BluetoothOff,
                        BluetoothHidClient.State.NeedsPermission,
                        BluetoothHidClient.State.Unsupported,
                        is BluetoothHidClient.State.NotPaired -> {
                            AppExecutors.io {
                                val prefs = AppPrefs.get(appCtx)
                                TvStore.list(prefs)
                                    .filter { TvStore.isBtPc(it) }
                                    .forEach { dev ->
                                        WidgetConnectionStatus.recordResult(appCtx, dev.id, connected = false)
                                    }
                            }
                        }
                        BluetoothHidClient.State.Connecting -> Unit
                    }
                }
            }
        }
    }
}
