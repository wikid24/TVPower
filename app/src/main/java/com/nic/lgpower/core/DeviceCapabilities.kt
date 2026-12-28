package com.nic.lgpower.core

/**
 * Declarative capability descriptor for every supported device type in TVPower.
 *
 * Centralizes per-ecosystem UI/feature traits so screens ([com.nic.lgpower.MainActivity],
 * [com.nic.lgpower.ui.settings.SettingsActivity], [com.nic.lgpower.devices.common.TvHdmiLink],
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
    val deviceTypeDescription: String,
    val defaultNamePrefix: String,
    val category: DeviceCategory,
    val hasHostPortAddress: Boolean = false,
    val supportsPower: Boolean = true,
    val supportsTvNav: Boolean = true,
    val supportsInputSwitch: Boolean = false,
    val supportsLiveInputPicker: Boolean = false,
    val supportsKeyboard: Boolean = true,
    val supportsColorButtons: Boolean = false,
    val supportsPictureSound: Boolean = false,
    val supportsAudioOutput: Boolean = false,
    val supportsScreenOff: Boolean = false,
    val supportsMediaSkip: Boolean = false,
    val supportsPointerTouchpad: Boolean = false,
    val supportsAirMouse: Boolean = false,
    val supportsSwipePad: Boolean = true,
    val supportsExactVolumeSlider: Boolean = false,
    val supportsBrightnessPill: Boolean = false,
    val supportsChannelPill: Boolean = true,
    /** Whether Channel +/− buttons are visible by default before the user toggles them in Settings. */
    val channelButtonsDefaultShown: Boolean = supportsChannelPill,
    val supportsNumpad: Boolean = false,
    val supportsAppShortcuts: Boolean = false,
    val supportsAutoHdmiTarget: Boolean = false,
    val supportsWakeOnLan: Boolean = false,
    val supportsStop: Boolean = false,
    val supportsCaptions: Boolean = false,
    val supportsGuide: Boolean = false,
    val supportsSearch: Boolean = false,
    val supportsDedicatedSettings: Boolean = false,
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

    /** Device-accurate long label resource for the floating pad action. */
    @get:androidx.annotation.StringRes
    val padActionLabelRes: Int get() = when {
        isPc -> com.nic.lgpower.R.string.pad_action_pc
        supportsPointerTouchpad -> com.nic.lgpower.R.string.pad_action_pointer
        else -> com.nic.lgpower.R.string.pad_action_swipe
    }

    /** Device-accurate short label resource for compact widget/notification slots. */
    @get:androidx.annotation.StringRes
    val padShortLabelRes: Int get() = when {
        isPc -> com.nic.lgpower.R.string.setup_quick_trackpad
        else -> com.nic.lgpower.R.string.widget_pad_short
    }

    fun padActionLabel(context: android.content.Context): String = context.getString(padActionLabelRes)

    fun padShortLabel(context: android.content.Context): String = context.getString(padShortLabelRes)

    companion object {
        val WEBOS = DeviceCapabilities(
            type = TvStore.TYPE_WEBOS,
            displayLabel = "LG TV",
            shortLabel = "LG",
            deviceTypeDescription = "LG TV (webOS · Wi-Fi)",
            defaultNamePrefix = "LG TV",
            category = DeviceCategory.TV,
            supportsPower = true,
            supportsTvNav = true,
            supportsInputSwitch = true,
            supportsLiveInputPicker = true,
            supportsKeyboard = true,
            supportsColorButtons = true,
            supportsPictureSound = true,
            supportsAudioOutput = true,
            supportsScreenOff = true,
            supportsMediaSkip = false,
            supportsPointerTouchpad = true,
            supportsAirMouse = true,
            supportsSwipePad = true,
            supportsExactVolumeSlider = true,
            supportsBrightnessPill = true,
            supportsChannelPill = true,
            supportsNumpad = true,
            supportsAppShortcuts = true,
            supportsAutoHdmiTarget = true,
            supportsWakeOnLan = true,
            supportsStop = true,
            supportsCaptions = true,
            supportsGuide = true,
            defaultAccentColor = 0xFFA50034.toInt(),
        )

        val SAMSUNG = DeviceCapabilities(
            type = TvStore.TYPE_SAMSUNG,
            displayLabel = "Samsung TV",
            shortLabel = "Samsung",
            deviceTypeDescription = "Samsung Smart TV (Wi-Fi)",
            defaultNamePrefix = "Samsung TV",
            category = DeviceCategory.TV,
            supportsPower = true,
            supportsTvNav = true,
            supportsInputSwitch = true,
            supportsLiveInputPicker = false,
            supportsKeyboard = true,
            supportsColorButtons = true,
            supportsPictureSound = false,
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
            supportsStop = true,
            supportsCaptions = true,
            supportsGuide = true,
            defaultAccentColor = 0xFF1428A0.toInt(),
        )

        val ROKU = DeviceCapabilities(
            type = TvStore.TYPE_ROKU,
            displayLabel = "Roku",
            shortLabel = "Roku",
            deviceTypeDescription = "Roku TV / Device (Wi-Fi)",
            defaultNamePrefix = "Roku",
            category = DeviceCategory.TV,
            supportsPower = true,
            supportsTvNav = true,
            supportsInputSwitch = true,
            supportsLiveInputPicker = true,
            supportsKeyboard = true,
            supportsColorButtons = false,
            supportsPictureSound = false,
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
            supportsSearch = true,
            defaultAccentColor = 0xFF662D91.toInt(),
        )

        val SHIELD = DeviceCapabilities(
            type = TvStore.TYPE_SHIELD,
            displayLabel = "NVIDIA Shield",
            shortLabel = "Shield",
            deviceTypeDescription = "NVIDIA Shield (Wi-Fi)",
            defaultNamePrefix = "NVIDIA Shield",
            category = DeviceCategory.STREAMING_BOX,
            supportsPower = true,
            supportsTvNav = true,
            supportsInputSwitch = false,
            supportsLiveInputPicker = false,
            supportsKeyboard = true,
            supportsColorButtons = false,
            supportsPictureSound = false,
            supportsScreenOff = false,
            supportsMediaSkip = false,
            supportsPointerTouchpad = true,
            supportsAirMouse = true,
            supportsSwipePad = true,
            supportsExactVolumeSlider = false,
            supportsBrightnessPill = false,
            supportsChannelPill = true,
            channelButtonsDefaultShown = false,
            supportsNumpad = false,
            supportsAppShortcuts = true,
            supportsAutoHdmiTarget = false,
            supportsWakeOnLan = false,
            supportsStop = false,
            supportsSearch = false,
            defaultAccentColor = 0xFF76B900.toInt(),
        )

        val ANDROID_TV = DeviceCapabilities(
            type = TvStore.TYPE_ANDROID_TV,
            displayLabel = "Android TV",
            shortLabel = "Android TV",
            deviceTypeDescription = "Android TV / Google TV (Wi-Fi)",
            defaultNamePrefix = "Android TV",
            category = DeviceCategory.TV,
            supportsPower = true,
            supportsTvNav = true,
            supportsInputSwitch = true,
            supportsLiveInputPicker = false,
            supportsKeyboard = true,
            supportsColorButtons = false,
            supportsPictureSound = false,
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
            supportsStop = false,
            supportsGuide = true,
            supportsSearch = false,
            defaultAccentColor = 0xFF1A73E8.toInt(),
        )

        val FIRE_TV = DeviceCapabilities(
            type = TvStore.TYPE_FIRE_TV,
            displayLabel = "Amazon Fire TV",
            shortLabel = "Fire TV",
            deviceTypeDescription = "Amazon Fire TV (Wi-Fi)",
            defaultNamePrefix = "Fire TV",
            category = DeviceCategory.STREAMING_BOX,
            supportsPower = true,
            supportsTvNav = true,
            supportsInputSwitch = false,
            supportsLiveInputPicker = false,
            supportsKeyboard = true,
            supportsColorButtons = false,
            supportsPictureSound = false,
            supportsScreenOff = false,
            supportsMediaSkip = false,
            supportsPointerTouchpad = false,
            supportsSwipePad = true,
            supportsExactVolumeSlider = false,
            supportsBrightnessPill = false,
            supportsChannelPill = true,
            channelButtonsDefaultShown = false,
            supportsNumpad = false,
            supportsAppShortcuts = true,
            supportsAutoHdmiTarget = false,
            supportsWakeOnLan = false,
            supportsStop = false,
            supportsSearch = false,
            supportsDedicatedSettings = true,
            defaultAccentColor = 0xFFFF9900.toInt(),
        )

        val APPLE_TV = DeviceCapabilities(
            type = TvStore.TYPE_APPLE_TV,
            displayLabel = "Apple TV (Beta)",
            shortLabel = "Apple TV",
            deviceTypeDescription = "Apple TV (Beta · Wi-Fi)",
            defaultNamePrefix = "Apple TV",
            category = DeviceCategory.STREAMING_BOX,
            hasHostPortAddress = true,
            supportsPower = true,
            supportsTvNav = true,
            supportsInputSwitch = false,
            supportsLiveInputPicker = false,
            supportsKeyboard = true,
            supportsColorButtons = false,
            supportsPictureSound = false,
            supportsScreenOff = false,
            supportsMediaSkip = true,
            supportsPointerTouchpad = false,
            supportsSwipePad = true,
            supportsExactVolumeSlider = false,
            supportsBrightnessPill = false,
            supportsChannelPill = true,
            channelButtonsDefaultShown = false,
            supportsNumpad = false,
            supportsAppShortcuts = true,
            supportsAutoHdmiTarget = false,
            supportsWakeOnLan = false,
            supportsStop = false,
            supportsGuide = true,
            supportsSearch = true,
            defaultAccentColor = 0xFF8E8E93.toInt(),
        )

        val VIZIO = DeviceCapabilities(
            type = TvStore.TYPE_VIZIO,
            displayLabel = "Vizio TV",
            shortLabel = "Vizio",
            deviceTypeDescription = "Vizio SmartCast TV (Wi-Fi)",
            defaultNamePrefix = "Vizio TV",
            category = DeviceCategory.TV,
            supportsPower = true,
            supportsTvNav = true,
            supportsInputSwitch = true,
            supportsLiveInputPicker = true,
            supportsKeyboard = false,
            supportsColorButtons = false,
            supportsPictureSound = true,
            supportsAudioOutput = true,
            supportsScreenOff = false,
            supportsMediaSkip = false,
            supportsPointerTouchpad = false,
            supportsSwipePad = true,
            supportsExactVolumeSlider = true,
            supportsBrightnessPill = false,
            supportsChannelPill = true,
            supportsNumpad = true,
            supportsAppShortcuts = true,
            supportsAutoHdmiTarget = true,
            supportsWakeOnLan = true,
            supportsCaptions = true,
            defaultAccentColor = 0xFF00ACC1.toInt(),
        )

        val SONY = DeviceCapabilities(
            type = TvStore.TYPE_SONY,
            displayLabel = "Sony Bravia",
            shortLabel = "Sony",
            deviceTypeDescription = "Sony Bravia TV (Wi-Fi)",
            defaultNamePrefix = "Sony TV",
            category = DeviceCategory.TV,
            supportsPower = true,
            supportsTvNav = true,
            supportsInputSwitch = true,
            supportsLiveInputPicker = true,
            supportsKeyboard = true,
            supportsColorButtons = true,
            supportsPictureSound = false,
            supportsAudioOutput = true,
            supportsScreenOff = true,
            supportsMediaSkip = false,
            supportsPointerTouchpad = false,
            supportsSwipePad = true,
            supportsExactVolumeSlider = true,
            supportsBrightnessPill = false,
            supportsChannelPill = true,
            supportsNumpad = true,
            supportsAppShortcuts = true,
            supportsAutoHdmiTarget = true,
            supportsWakeOnLan = true,
            supportsStop = true,
            supportsCaptions = true,
            supportsGuide = true,
            defaultAccentColor = 0xFF3949AB.toInt(),
        )

        val KODI = DeviceCapabilities(
            type = TvStore.TYPE_KODI,
            displayLabel = "Kodi",
            shortLabel = "Kodi",
            deviceTypeDescription = "Kodi Media Center (Wi-Fi)",
            defaultNamePrefix = "Kodi",
            category = DeviceCategory.STREAMING_BOX,
            hasHostPortAddress = true,
            supportsPower = false,
            supportsTvNav = true,
            supportsInputSwitch = false,
            supportsLiveInputPicker = false,
            supportsKeyboard = true,
            supportsColorButtons = false,
            supportsPictureSound = false,
            supportsScreenOff = false,
            supportsMediaSkip = true,
            supportsPointerTouchpad = false,
            supportsSwipePad = true,
            supportsExactVolumeSlider = true,
            supportsBrightnessPill = false,
            supportsChannelPill = false,
            supportsNumpad = false,
            supportsAppShortcuts = true,
            supportsAutoHdmiTarget = false,
            supportsWakeOnLan = false,
            supportsStop = true,
            supportsCaptions = true,
            defaultAccentColor = 0xFF26A69A.toInt(),
        )

        val PLEX = DeviceCapabilities(
            type = TvStore.TYPE_PLEX,
            displayLabel = "Plex",
            shortLabel = "Plex",
            deviceTypeDescription = "Plex Player (Wi-Fi)",
            defaultNamePrefix = "Plex",
            category = DeviceCategory.STREAMING_BOX,
            hasHostPortAddress = true,
            supportsPower = false,
            supportsTvNav = true,
            supportsInputSwitch = false,
            supportsLiveInputPicker = false,
            supportsKeyboard = false,
            supportsColorButtons = false,
            supportsPictureSound = false,
            supportsScreenOff = false,
            supportsMediaSkip = true,
            supportsPointerTouchpad = false,
            supportsSwipePad = true,
            supportsExactVolumeSlider = true,
            supportsBrightnessPill = false,
            supportsChannelPill = false,
            supportsNumpad = false,
            supportsAppShortcuts = true,
            supportsAutoHdmiTarget = false,
            supportsWakeOnLan = false,
            supportsStop = true,
            supportsCaptions = false,
            defaultAccentColor = 0xFFE5A00D.toInt(),
        )

        val JELLYFIN = DeviceCapabilities(
            type = TvStore.TYPE_JELLYFIN,
            displayLabel = "Jellyfin",
            shortLabel = "Jellyfin",
            deviceTypeDescription = "Jellyfin Client (Wi-Fi)",
            defaultNamePrefix = "Jellyfin",
            category = DeviceCategory.STREAMING_BOX,
            hasHostPortAddress = true,
            supportsPower = false,
            supportsTvNav = true,
            supportsInputSwitch = true,
            supportsLiveInputPicker = true,
            supportsKeyboard = true,
            supportsColorButtons = false,
            supportsPictureSound = false,
            supportsScreenOff = false,
            supportsMediaSkip = true,
            supportsPointerTouchpad = false,
            supportsSwipePad = true,
            supportsExactVolumeSlider = true,
            supportsBrightnessPill = false,
            supportsChannelPill = false,
            supportsNumpad = false,
            supportsAppShortcuts = true,
            supportsAutoHdmiTarget = false,
            supportsWakeOnLan = false,
            supportsStop = true,
            supportsCaptions = false,
            supportsDedicatedSettings = true,
            defaultAccentColor = 0xFFAA5CC3.toInt(),
        )

        val PC_WIFI = DeviceCapabilities(
            type = TvStore.TYPE_WIFI_PC,
            displayLabel = "Wi-Fi PC",
            shortLabel = "PC",
            deviceTypeDescription = "PC (Wi-Fi)",
            defaultNamePrefix = "PC",
            category = DeviceCategory.PC,
            supportsPower = true,
            supportsTvNav = false,
            supportsInputSwitch = false,
            supportsLiveInputPicker = false,
            supportsKeyboard = true,
            supportsColorButtons = false,
            supportsPictureSound = false,
            supportsScreenOff = false,
            supportsMediaSkip = true,
            supportsPointerTouchpad = true,
            supportsAirMouse = true,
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
            deviceTypeDescription = "PC (Bluetooth)",
            defaultNamePrefix = "PC",
            category = DeviceCategory.PC,
            supportsPower = false,
            supportsTvNav = false,
            supportsInputSwitch = false,
            supportsLiveInputPicker = false,
            supportsKeyboard = true,
            supportsColorButtons = false,
            supportsPictureSound = false,
            supportsScreenOff = false,
            supportsMediaSkip = true,
            supportsPointerTouchpad = true,
            supportsAirMouse = true,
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
            displayLabel = "Smart Home",
            shortLabel = "Smart Home",
            deviceTypeDescription = "Smart Home (Wi-Fi)",
            defaultNamePrefix = "Smart Home",
            category = DeviceCategory.SMART_HOME,
            supportsPower = false,
            supportsTvNav = false,
            supportsInputSwitch = false,
            supportsLiveInputPicker = false,
            supportsKeyboard = false,
            supportsColorButtons = false,
            supportsPictureSound = false,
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
            WEBOS, SAMSUNG, ROKU, SHIELD, ANDROID_TV,
            FIRE_TV, APPLE_TV, VIZIO, SONY, KODI, PLEX, JELLYFIN,
            PC_WIFI, PC_BLUETOOTH, SMART_HOME,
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
