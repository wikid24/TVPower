package com.nic.lgpower.ui.main

import android.content.SharedPreferences
import com.nic.lgpower.core.DeviceCapabilities
import com.nic.lgpower.core.TvStore
import com.nic.lgpower.devices.pc.PcExperimental

/**
 * Immutable snapshot of the active remote control mode derived from [TvStore.active] +
 * [DeviceCapabilities] + PC Couch Mode preference.
 *
 * Replaces eight scattered mutable boolean flags on [MainActivity], guaranteeing that
 * mutually exclusive device modes (e.g. `samsungMode` vs `pcMode` vs `smartHomeMode`) can
 * never drift out of sync during in-place device switches.
 */
internal data class ActiveDeviceMode(
    val device: TvStore.Tv?,
    val caps: DeviceCapabilities,
    val isCouchMode: Boolean,
) {
    val isSamsung: Boolean get() = TvStore.isSamsung(device)
    val isRoku: Boolean get() = TvStore.isRoku(device)
    val isShieldFamily: Boolean get() = TvStore.isAndroidTvFamily(device)
    val isAndroidTv: Boolean get() = TvStore.isAndroidTv(device)
    val isPc: Boolean get() = TvStore.isPc(device)
    val isWifiPc: Boolean get() = TvStore.isWifiPc(device)
    val isSmartHome: Boolean get() = TvStore.isSmartHome(device)
    val hasPointerTouchpad: Boolean get() = !isSamsung && !isAndroidTv && !isRoku

    companion object {
        val EMPTY = ActiveDeviceMode(
            device = null,
            caps = DeviceCapabilities.WEBOS,
            isCouchMode = false,
        )

        fun from(prefs: SharedPreferences, device: TvStore.Tv? = TvStore.active(prefs)): ActiveDeviceMode {
            val caps = DeviceCapabilities.forDevice(device)
            val isPc = TvStore.isPc(device)
            val couch = isPc && PcExperimental.isCouchMode(prefs, device?.id)
            return ActiveDeviceMode(device = device, caps = caps, isCouchMode = couch)
        }
    }
}
