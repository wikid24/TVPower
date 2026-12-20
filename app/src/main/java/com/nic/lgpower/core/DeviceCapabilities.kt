package com.nic.lgpower.core

/**
 * Declarative capability descriptor for every supported device type in TVPower.
 *
 * Centralizes per-ecosystem UI/feature traits so screens ([com.nic.lgpower.MainActivity],
 * [com.nic.lgpower.ui.settings.SettingsActivity], [com.nic.lgpower.devices.pc.PcExperimental],
 * [com.nic.lgpower.quickaccess.QuickAccessPrefs]) query capabilities instead of scattering
 * `isSamsung || isAndroidTv || isRoku` conditionals across the codebase.
 *
 * Adding a new TV brand, streaming box, PC transport, or smart-home ecosystem starts by
 * registering its [DeviceCapabilities] entry here alongside a `devices/<ecosystem>/` package.
 */
data class DeviceCapabilities(
    val type: String,
    val displayLabel: String,
    val shortLabel: String,
    val defaultNamePrefix: String,
    val category: DeviceCategory,
    val supportsPower: Boolean = true,
    val supportsTvNav: Boolean = true,
    val supportsScreenOff: Boolean = false,
    val supportsMediaSkip: Boolean = false,
    val supportsPointerTouchpad: Boolean = false,
    val supportsSwipePad: Boolean = true,
    val supportsExactVolumeSlider: Boolean = false,
    val supportsBrightnessPill: Boolean = false,
    val supportsChannelPill: Boolean = true,
    val supportsNumpad: Boolean = false,
    val supportsAppShortcuts: Boolean = false,
    val supportsAutoHdmiTarget: Boolean = false,
    val supportsWakeOnLan: Boolean = false,
    val defaultAccentColor: Int? = null,
) {
    enum class DeviceCategory {
        TV,
        STREAMING_BOX,
        PC,
        SMART_HOME,
    }

    val isControllableRemote: Boolean get() = category != DeviceCategory.SMART_HOME
    val isTvOrStreamer: Boolean get() = category == DeviceCategory.TV || category == DeviceCategory.STREAMING_BOX
    val isPc: Boolean get() = category == DeviceCategory.PC

    /** Device-accurate long label for the floating pad action (mentions D-Pad for TVs, Keyboard for PCs). */
    val padActionLabel: String get() = when {
        isPc -> "Trackpad & Keyboard"
        supportsPointerTouchpad -> "D-Pad / Touchpad / Swipe Pad"
        else -> "D-Pad / Swipe Pad"
    }

    /** Device-accurate short label for compact widget/notification slots. */
    val padShortLabel: String get() = when {
        isPc -> "Trackpad"
        else -> "Pad"
    }

    companion object {
        val WEBOS = DeviceCapabilities(
            type = TvStore.TYPE_WEBOS,
            displayLabel = "LG TV",
            shortLabel = "LG",
            defaultNamePrefix = "LG TV",
            category = DeviceCategory.TV,
            supportsPower = true,
            supportsTvNav = true,
            supportsScreenOff = true,
            supportsMediaSkip = false,
            supportsPointerTouchpad = true,
            supportsSwipePad = true,
            supportsExactVolumeSlider = true,
            supportsBrightnessPill = true,
            supportsChannelPill = true,
            supportsNumpad = true,
            supportsAppShortcuts = true,
            supportsAutoHdmiTarget = true,
            supportsWakeOnLan = true,
            defaultAccentColor = 0xFFA50034.toInt(),
        )

        val SAMSUNG = DeviceCapabilities(
            type = TvStore.TYPE_SAMSUNG,
            displayLabel = "Samsung TV",
            shortLabel = "Samsung",
            defaultNamePrefix = "Samsung TV",
            category = DeviceCategory.TV,
            supportsPower = true,
            supportsTvNav = true,
            supportsScreenOff = false,
            supportsMediaSkip = false,
            supportsPointerTouchpad = false,
            supportsSwipePad = true,
            supportsExactVolumeSlider = false,
            supportsBrightnessPill = false,
            supportsChannelPill = true,
            supportsNumpad = true,
            supportsAppShortcuts = true,
            supportsAutoHdmiTarget = true,
            supportsWakeOnLan = true,
            defaultAccentColor = 0xFF1428A0.toInt(),
        )

        val ROKU = DeviceCapabilities(
            type = TvStore.TYPE_ROKU,
            displayLabel = "Roku",
            shortLabel = "Roku",
            defaultNamePrefix = "Roku",
            category = DeviceCategory.TV,
            supportsPower = true,
            supportsTvNav = true,
            supportsScreenOff = false,
            supportsMediaSkip = false,
            supportsPointerTouchpad = false,
            supportsSwipePad = true,
            supportsExactVolumeSlider = false,
            supportsBrightnessPill = false,
            supportsChannelPill = true,
            supportsNumpad = true,
            supportsAppShortcuts = true,
            supportsAutoHdmiTarget = true,
            supportsWakeOnLan = true,
            defaultAccentColor = 0xFF662D91.toInt(),
        )

        val SHIELD = DeviceCapabilities(
            type = TvStore.TYPE_SHIELD,
            displayLabel = "NVIDIA Shield",
            shortLabel = "Shield",
            defaultNamePrefix = "NVIDIA Shield",
            category = DeviceCategory.STREAMING_BOX,
            supportsPower = true,
            supportsTvNav = true,
            supportsScreenOff = false,
            supportsMediaSkip = false,
            supportsPointerTouchpad = true,
            supportsSwipePad = true,
            supportsExactVolumeSlider = false,
            supportsBrightnessPill = false,
            supportsChannelPill = true,
            supportsNumpad = true,
            supportsAppShortcuts = true,
            supportsAutoHdmiTarget = false,
            supportsWakeOnLan = false,
            defaultAccentColor = 0xFF76B900.toInt(),
        )

        val ANDROID_TV = DeviceCapabilities(
            type = TvStore.TYPE_ANDROID_TV,
            displayLabel = "Android TV",
            shortLabel = "Android TV",
            defaultNamePrefix = "Android TV",
            category = DeviceCategory.TV,
            supportsPower = true,
            supportsTvNav = true,
            supportsScreenOff = false,
            supportsMediaSkip = false,
            supportsPointerTouchpad = false,
            supportsSwipePad = true,
            supportsExactVolumeSlider = false,
            supportsBrightnessPill = false,
            supportsChannelPill = true,
            supportsNumpad = true,
            supportsAppShortcuts = true,
            supportsAutoHdmiTarget = true,
            supportsWakeOnLan = false,
            defaultAccentColor = 0xFF1A73E8.toInt(),
        )

        val PC_WIFI = DeviceCapabilities(
            type = TvStore.TYPE_WIFI_PC,
            displayLabel = "Wi-Fi PC",
            shortLabel = "PC",
            defaultNamePrefix = "PC",
            category = DeviceCategory.PC,
            supportsPower = true,
            supportsTvNav = false,
            supportsScreenOff = false,
            supportsMediaSkip = true,
            supportsPointerTouchpad = true,
            supportsSwipePad = false,
            supportsExactVolumeSlider = false,
            supportsBrightnessPill = false,
            supportsChannelPill = false,
            supportsNumpad = false,
            supportsAppShortcuts = true,
            supportsAutoHdmiTarget = false,
            supportsWakeOnLan = true,
            defaultAccentColor = 0xFF0078D4.toInt(),
        )

        val PC_BLUETOOTH = DeviceCapabilities(
            type = TvStore.TYPE_BT_PC,
            displayLabel = "Bluetooth PC",
            shortLabel = "BT PC",
            defaultNamePrefix = "PC",
            category = DeviceCategory.PC,
            supportsPower = false,
            supportsTvNav = false,
            supportsScreenOff = false,
            supportsMediaSkip = true,
            supportsPointerTouchpad = true,
            supportsSwipePad = false,
            supportsExactVolumeSlider = false,
            supportsBrightnessPill = false,
            supportsChannelPill = false,
            supportsNumpad = false,
            supportsAppShortcuts = false,
            supportsAutoHdmiTarget = false,
            supportsWakeOnLan = false,
            defaultAccentColor = 0xFF0082FC.toInt(),
        )

        val SMART_HOME = DeviceCapabilities(
            type = TvStore.TYPE_SMART_HOME,
            displayLabel = "Smart Lights",
            shortLabel = "Lights",
            defaultNamePrefix = "Lights",
            category = DeviceCategory.SMART_HOME,
            supportsPower = false,
            supportsTvNav = false,
            supportsScreenOff = false,
            supportsMediaSkip = false,
            supportsPointerTouchpad = false,
            supportsSwipePad = false,
            supportsExactVolumeSlider = false,
            supportsBrightnessPill = false,
            supportsChannelPill = false,
            supportsNumpad = false,
            supportsAppShortcuts = false,
            supportsAutoHdmiTarget = false,
            supportsWakeOnLan = false,
            defaultAccentColor = 0xFFF5A623.toInt(),
        )

        val ALL: List<DeviceCapabilities> = listOf(
            WEBOS, SAMSUNG, ROKU, SHIELD, ANDROID_TV, PC_WIFI, PC_BLUETOOTH, SMART_HOME,
        )

        private val byType: Map<String, DeviceCapabilities> = ALL.associateBy { it.type }

        fun forType(type: String?): DeviceCapabilities = byType[type] ?: WEBOS

        fun forDevice(tv: TvStore.Tv?): DeviceCapabilities = forType(tv?.type)

        /**
         * Distinct visual accent color for compact badges on widgets, notifications, and tiles.
         * Uses the user's custom per-device accent if set, falling back to the device's brand accent.
         */
        fun badgeColor(tv: TvStore.Tv?): Int =
            TvStore.effectiveAccent(tv) ?: forDevice(tv).defaultAccentColor ?: 0xFFA50034.toInt()

        /**
         * Concise device identifier (e.g. "Bedroom · Roku" or "LG C3") that avoids repeating the
         * brand label when the user already included it in the device's name.
         */
        fun compactDeviceTag(tv: TvStore.Tv?): String {
            if (tv == null) return ""
            val name = tv.name.trim()
            val short = forDevice(tv).shortLabel
            if (name.isEmpty()) return short
            if (name.contains(short, ignoreCase = true)) return name
            if (short == "BT PC" && name.contains("PC", ignoreCase = true)) return "$name · BT"
            return "$name · $short"
        }
    }
}
