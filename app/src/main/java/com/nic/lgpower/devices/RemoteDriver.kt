package com.nic.lgpower.devices

import android.content.Context
import android.content.SharedPreferences
import com.nic.lgpower.core.DeviceCapabilities
import com.nic.lgpower.core.TvStore
import com.nic.lgpower.quickaccess.QuickAccessPrefs
import com.nic.lgpower.quickaccess.QuickActionExecutor

/**
 * Unified driver contract for controllable remote-control ecosystems (LG webOS, Samsung Tizen,
 * Roku ECP, NVIDIA Shield / Android TV, Wi-Fi PC, Bluetooth PC).
 *
 * Adding a new TV or streaming platform starts by adding its [DeviceCapabilities] descriptor
 * and registering a [RemoteDriver] in [RemoteDriverRegistry].
 */
interface RemoteDriver {
    val supportedTypes: Set<String>

    fun executeAction(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
        action: QuickAccessPrefs.MiniAction,
        deadlineMs: Long = 0L,
    ): QuickActionExecutor.ActionOutcome

    fun launchApp(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
        appId: String,
        appTitle: String = "",
    ): QuickActionExecutor.ActionOutcome
}

/**
 * Registry resolving any saved [TvStore.Tv] type to its [RemoteDriver].
 */
object RemoteDriverRegistry {

    private val defaultDriver = object : RemoteDriver {
        override val supportedTypes: Set<String> = DeviceCapabilities.ALL
            .filter { it.isControllableRemote }
            .map { it.type }
            .toSet()

        override fun executeAction(
            context: Context,
            prefs: SharedPreferences,
            target: TvStore.Tv,
            action: QuickAccessPrefs.MiniAction,
            deadlineMs: Long,
        ): QuickActionExecutor.ActionOutcome =
            QuickActionExecutor.executeActionForTarget(context, prefs, target, action, deadlineMs)

        override fun launchApp(
            context: Context,
            prefs: SharedPreferences,
            target: TvStore.Tv,
            appId: String,
            appTitle: String,
        ): QuickActionExecutor.ActionOutcome =
            QuickActionExecutor.executeLaunchApp(context, prefs, target, appId, appTitle)
    }

    private val driversByType = HashMap<String, RemoteDriver>().apply {
        defaultDriver.supportedTypes.forEach { put(it, defaultDriver) }
    }

    fun register(driver: RemoteDriver) {
        synchronized(driversByType) {
            driver.supportedTypes.forEach { driversByType[it] = driver }
        }
    }

    fun forDevice(device: TvStore.Tv?): RemoteDriver? {
        val type = device?.type ?: return null
        return synchronized(driversByType) { driversByType[type] }
    }
}
