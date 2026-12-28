package com.nic.lgpower.devices.common

import android.content.SharedPreferences
import com.nic.lgpower.core.DeviceCapabilities
import com.nic.lgpower.core.TvStore

/**
 * Per-device Volume Passthrough / Separate Volume Target configuration.
 *
 * Lets any controllable remote (e.g. NVIDIA Shield, PC, Kodi, Plex, Jellyfin, Fire TV, Roku)
 * route its Volume pill, Mute button, hardware volume keys, widgets, and QuickPad volume actions
 * to a *different* saved device (such as an LG/Samsung/Sony/Vizio TV or PC).
 *
 * Stored under `volume_target_device_<sourceDeviceId>` so it is automatically included in
 * `.tvpower` backups and cleaned up whenever either the source or target device is removed.
 */
object VolumeTargetLink {

    const val PREF_PREFIX = "volume_target_device_"

    fun getTargetId(prefs: SharedPreferences, sourceDeviceId: String? = TvStore.activeId(prefs)): String? {
        val id = sourceDeviceId?.takeIf { it.isNotBlank() } ?: return null
        return prefs.getString("$PREF_PREFIX$id", null)?.takeIf { it.isNotBlank() }
    }

    fun setTargetId(prefs: SharedPreferences, sourceDeviceId: String, targetDeviceId: String?) {
        if (sourceDeviceId.isBlank()) return
        val ed = prefs.edit()
        if (targetDeviceId.isNullOrBlank() || targetDeviceId == sourceDeviceId) {
            ed.remove("$PREF_PREFIX$sourceDeviceId")
        } else {
            ed.putString("$PREF_PREFIX$sourceDeviceId", targetDeviceId)
        }
        ed.apply()
    }

    /**
     * Resolves the effective device that should receive volume/mute commands when controlling
     * [sourceDevice]. Falls back safely to [sourceDevice] if no target is configured, if the
     * target was deleted, or if the target cannot handle volume commands (e.g. Smart Home).
     */
    fun resolveTarget(prefs: SharedPreferences, sourceDevice: TvStore.Tv): TvStore.Tv {
        val targetId = getTargetId(prefs, sourceDevice.id) ?: return sourceDevice
        if (targetId == sourceDevice.id) return sourceDevice
        val candidate = TvStore.list(prefs).firstOrNull { it.id == targetId } ?: return sourceDevice
        if (!canBeVolumeTarget(candidate)) return sourceDevice
        return candidate
    }

    /** True when [sourceDevice] is actively routing volume/mute to a different saved device. */
    fun isRedirected(prefs: SharedPreferences, sourceDevice: TvStore.Tv?): Boolean {
        sourceDevice ?: return false
        return resolveTarget(prefs, sourceDevice).id != sourceDevice.id
    }

    /** Returns true if [device] supports volume/mute commands as a volume passthrough target. */
    fun canBeVolumeTarget(device: TvStore.Tv?): Boolean {
        device ?: return false
        return !TvStore.isSmartHome(device)
    }

    /**
     * Returns all saved controllable devices eligible as a separate volume target for
     * [excludeDeviceId], sorted with TVs first (most common passthrough destination), then PCs,
     * then streaming boxes & media players.
     */
    fun eligibleTargets(prefs: SharedPreferences, excludeDeviceId: String?): List<TvStore.Tv> =
        TvStore.list(prefs)
            .filter { it.id != excludeDeviceId && canBeVolumeTarget(it) }
            .sortedWith(
                compareBy<TvStore.Tv> { sortRank(it) }
                    .thenBy { it.name.lowercase() },
            )

    private fun sortRank(dev: TvStore.Tv): Int {
        val caps = DeviceCapabilities.forDevice(dev)
        return when {
            caps.category == DeviceCapabilities.DeviceCategory.TV -> 0
            caps.isPc -> 1
            else -> 2
        }
    }

    /**
     * Cleans up [deviceId]'s own volume-target preference AND clears any other saved device
     * that was pointing its volume to the removed [deviceId].
     */
    fun removeForDevice(prefs: SharedPreferences, deviceId: String) {
        if (deviceId.isBlank()) return
        val ed = prefs.edit().remove("$PREF_PREFIX$deviceId")
        val all = prefs.all
        for ((k, v) in all) {
            if (k.startsWith(PREF_PREFIX) && v == deviceId) {
                ed.remove(k)
            }
        }
        ed.apply()
    }
}
