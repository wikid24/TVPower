package com.nic.lgpower.quickaccess

import android.content.Context
import android.content.SharedPreferences
import com.nic.lgpower.R
import com.nic.lgpower.core.AppExecutors
import com.nic.lgpower.core.DeviceApp
import com.nic.lgpower.core.DeviceCapabilities
import com.nic.lgpower.core.TvStore
import com.nic.lgpower.devices.pc.PcExperimental
import com.nic.lgpower.ui.widgets.WidgetRenderer

/**
 * Shared preferences & pure helper logic for the optional Lock Screen Remote notification
 * (OFF by default; configurable target, customizable buttons 1–5, optional TV D-Pad,
 * and away-from-home auto-hide) and per-device default navigation pad sync across the app,
 * home-screen widgets, and floating Remote Pad overlay.
 */
object QuickAccessPrefs {

    enum class MiniAction(
        val id: String,
        val label: String,
        val shortLabel: String,
        val iconRes: Int,
    ) {
        POWER("power", "Power", "Power", R.drawable.ic_power),
        MUTE("mute", "Mute", "Mute", R.drawable.ic_android_mute),
        VOL_DOWN("vol_down", "Volume Down", "Vol −", R.drawable.ic_volume_down),
        VOL_UP("vol_up", "Volume Up", "Vol +", R.drawable.ic_volume_up),
        CH_DOWN("ch_down", "Channel Down", "Ch −", R.drawable.ic_channel_down),
        CH_UP("ch_up", "Channel Up", "Ch +", R.drawable.ic_channel_up),
        PREV_TRACK("prev_track", "Previous Track", "Prev", R.drawable.ic_skip_previous),
        REWIND("rewind", "Rewind", "Rew", R.drawable.ic_rewind),
        PLAY_PAUSE("play_pause", "Play / Pause", "Play", R.drawable.ic_play_pause),
        STOP("stop", "Stop", "Stop", R.drawable.ic_media_stop),
        FAST_FORWARD("fast_forward", "Fast Forward", "FF", R.drawable.ic_fast_forward),
        NEXT_TRACK("next_track", "Next Track", "Next", R.drawable.ic_skip_next),
        OK("ok", "OK / Select", "OK", R.drawable.ic_ok),
        BACK("back", "Back", "Back", R.drawable.ic_android_back),
        HOME("home", "Home", "Home", R.drawable.ic_home),
        MENU("menu", "Menu", "Menu", R.drawable.ic_menu),
        INPUT("input", "Input / Source", "Input", R.drawable.ic_input),
        UP("up", "Up", "Up", R.drawable.ic_arrow_up),
        DOWN("down", "Down", "Down", R.drawable.ic_arrow_down),
        LEFT("left", "Left", "Left", R.drawable.ic_arrow_left),
        RIGHT("right", "Right", "Right", R.drawable.ic_arrow_right),
        CAPTIONS("captions", "Closed Captions (CC)", "CC", R.drawable.ic_captions),
        AMBIENT("ambient", "Ambient / Art Mode", "Ambient", R.drawable.ic_picture),
        TV_GUIDE("tv_guide", "TV Guide", "Guide", R.drawable.ic_guide),
        INSTANT_REPLAY("instant_replay", "Instant Replay", "Replay", R.drawable.ic_replay),
        FIND_REMOTE("find_remote", "Find Remote", "Find", R.drawable.ic_find_remote),
        SEARCH("search", "Search", "Search", R.drawable.ic_search),
        DEVICE_SETTINGS("device_settings", "Device Settings", "Settings", R.drawable.ic_settings),
        OPEN_PAD("open_pad", "Remote Pad (D-Pad / Swipe Pad / Trackpad)", "Pad", R.drawable.ic_touchpad),
        KEYBOARD("keyboard", "Keyboard", "Type", R.drawable.ic_android_keyboard),
        KEY_SHORTCUTS("key_shortcuts", "Key Shortcuts", "Keys", R.drawable.ic_tune),
        APP_SHORTCUTS("app_shortcuts", "App Shortcuts", "Apps", R.drawable.ic_apps);

        fun isSupportedBy(caps: DeviceCapabilities): Boolean = when (this) {
            POWER -> caps.supportsPower
            CH_DOWN, CH_UP -> caps.supportsChannelPill
            OK, BACK, HOME, MENU, UP, DOWN, LEFT, RIGHT -> caps.supportsTvNav
            INPUT -> caps.supportsInputSwitch
            PREV_TRACK, NEXT_TRACK -> caps.supportsMediaSkip
            REWIND, FAST_FORWARD -> caps.isTvOrStreamer
            STOP -> caps.supportsStop
            CAPTIONS -> caps.supportsCaptions
            AMBIENT -> caps.type == TvStore.TYPE_SAMSUNG
            TV_GUIDE -> caps.supportsGuide
            INSTANT_REPLAY, FIND_REMOTE -> caps.type == TvStore.TYPE_ROKU
            SEARCH -> caps.supportsSearch
            DEVICE_SETTINGS -> caps.supportsDedicatedSettings
            KEYBOARD -> caps.supportsKeyboard
            KEY_SHORTCUTS -> caps.isPc
            APP_SHORTCUTS -> caps.supportsAppShortcuts
            MUTE, VOL_DOWN, VOL_UP, PLAY_PAUSE, OPEN_PAD -> true
        }

        fun labelFor(caps: DeviceCapabilities?): String {
            if (caps == null) return label
            return when (this) {
                POWER -> if (caps.isPc) "Sleep / Wake" else label
                MENU -> when (caps.type) {
                    TvStore.TYPE_ROKU -> "Options (*)"
                    TvStore.TYPE_SONY -> "Options"
                    TvStore.TYPE_KODI, TvStore.TYPE_PLEX, TvStore.TYPE_JELLYFIN -> "Context Menu"
                    else -> label
                }
                INPUT -> when (caps.type) {
                    TvStore.TYPE_SAMSUNG -> "Source"
                    TvStore.TYPE_JELLYFIN -> "Player"
                    else -> "Input"
                }
                CAPTIONS -> if (caps.type == TvStore.TYPE_KODI) "Subtitles" else label
                OPEN_PAD -> caps.padActionLabel
                APP_SHORTCUTS -> when {
                    caps.isPc -> "PC Apps & Games"
                    caps.type == TvStore.TYPE_KODI -> "Kodi Add-ons"
                    else -> "App Shortcuts"
                }
                else -> label
            }
        }

        fun shortLabelFor(caps: DeviceCapabilities?): String {
            if (caps == null) return shortLabel
            return when (this) {
                POWER -> if (caps.isPc) "Sleep" else shortLabel
                MENU -> when (caps.type) {
                    TvStore.TYPE_ROKU, TvStore.TYPE_SONY -> "Options"
                    else -> shortLabel
                }
                INPUT -> when (caps.type) {
                    TvStore.TYPE_SAMSUNG -> "Source"
                    TvStore.TYPE_JELLYFIN -> "Player"
                    else -> "Input"
                }
                CAPTIONS -> if (caps.type == TvStore.TYPE_KODI) "Subs" else shortLabel
                OPEN_PAD -> caps.padShortLabel
                else -> shortLabel
            }
        }

        fun iconFor(caps: DeviceCapabilities?): Int {
            if (this == OPEN_PAD && caps != null && !caps.supportsPointerTouchpad && caps.supportsSwipePad) {
                return R.drawable.ic_swipe_pad
            }
            if (this == MENU) {
                return com.nic.lgpower.core.RemoteExtraButton.menuIconFor(caps?.type)
            }
            return iconRes
        }

        /** True when tapping this action launches the floating [QuickPadActivity] overlay instead of a headless broadcast. */
        val opensQuickPad: Boolean
            get() = this == OPEN_PAD || this == KEYBOARD || this == KEY_SHORTCUTS || this == APP_SHORTCUTS

        companion object {
            val DEFAULT_BUTTONS: List<MiniAction> = listOf(POWER, MUTE, VOL_DOWN, VOL_UP, PLAY_PAUSE)
            val DEFAULT_PC_BT_BUTTONS: List<MiniAction> = listOf(MUTE, VOL_DOWN, VOL_UP, PLAY_PAUSE, OPEN_PAD)
            /** Curated subset shown in the Mini-Remote button picker (filtered per target device). */
            val PICKER_OPTIONS: List<MiniAction> = listOf(
                POWER, MUTE, VOL_DOWN, VOL_UP, CH_DOWN, CH_UP,
                PREV_TRACK, REWIND, PLAY_PAUSE, STOP, FAST_FORWARD, NEXT_TRACK,
                OK, BACK, HOME, MENU, INPUT,
                CAPTIONS, AMBIENT, TV_GUIDE, INSTANT_REPLAY, FIND_REMOTE, SEARCH, DEVICE_SETTINGS,
                OPEN_PAD, KEYBOARD, KEY_SHORTCUTS, APP_SHORTCUTS,
            )
            const val MAX_BUTTONS = 5

            fun fromId(id: String?): MiniAction? = entries.firstOrNull { it.id == id }

            fun defaultButtonsFor(target: TvStore.Tv?): List<MiniAction> {
                val caps = DeviceCapabilities.forDevice(target)
                return if (target != null && !caps.supportsPower) DEFAULT_PC_BT_BUTTONS else DEFAULT_BUTTONS
            }

            /** Picker options supported by [target] (or by at least one device in [fallbackDevices] when following active). */
            fun pickerOptionsFor(target: TvStore.Tv?, fallbackDevices: List<TvStore.Tv> = emptyList()): List<MiniAction> {
                if (target != null) {
                    val caps = DeviceCapabilities.forDevice(target)
                    return PICKER_OPTIONS.filter { it.isSupportedBy(caps) }
                }
                val capsList = fallbackDevices.map { DeviceCapabilities.forDevice(it) }
                if (capsList.isEmpty()) return PICKER_OPTIONS
                return PICKER_OPTIONS.filter { act -> capsList.any { act.isSupportedBy(it) } }
            }

            /** Filters configured buttons to those actually supported by [target], falling back cleanly. */
            fun effectiveButtonsFor(configured: List<MiniAction>, target: TvStore.Tv?): List<MiniAction> {
                if (target == null) return configured.take(MAX_BUTTONS).ifEmpty { DEFAULT_BUTTONS }
                val caps = DeviceCapabilities.forDevice(target)
                val filtered = configured.filter { it.isSupportedBy(caps) }.distinct().take(MAX_BUTTONS)
                return filtered.ifEmpty { defaultButtonsFor(target) }
            }
        }
    }

    enum class PadStartMode(val id: String, val label: String) {
        AUTO("auto", "Match in-app remote"),
        DPAD("dpad", "D-Pad"),
        SWIPE("swipe", "Swipe Pad"),
        TOUCHPAD("touchpad", "Touchpad / Trackpad"),
        KEYBOARD("keyboard", "Keyboard"),
        SHORTCUTS("shortcuts", "Key Shortcuts"),
        APPS("apps", "App Shortcuts"),
        INPUTS("inputs", "Input Source");

        fun isSupportedBy(caps: DeviceCapabilities): Boolean = when (this) {
            AUTO -> true
            DPAD -> caps.supportsTvNav
            SWIPE -> caps.supportsSwipePad
            TOUCHPAD -> caps.supportsPointerTouchpad
            KEYBOARD -> caps.supportsKeyboard
            SHORTCUTS -> caps.isPc
            APPS -> caps.supportsAppShortcuts
            INPUTS -> caps.supportsLiveInputPicker
        }

        fun labelFor(caps: DeviceCapabilities?): String {
            if (caps == null) return label
            return when (this) {
                TOUCHPAD -> if (caps.isPc) "Trackpad" else "Touchpad"
                APPS -> when {
                    caps.isPc -> "PC Apps & Games"
                    caps.type == TvStore.TYPE_KODI -> "Kodi Add-ons"
                    else -> "App Shortcuts"
                }
                else -> label
            }
        }

        companion object {
            fun fromId(id: String?): PadStartMode = entries.firstOrNull { it.id == id } ?: AUTO

            fun optionsFor(target: TvStore.Tv?, fallbackDevices: List<TvStore.Tv> = emptyList()): List<PadStartMode> {
                if (target != null) {
                    val caps = DeviceCapabilities.forDevice(target)
                    return entries.filter { it.isSupportedBy(caps) }
                }
                val capsList = fallbackDevices.map { DeviceCapabilities.forDevice(it) }
                if (capsList.isEmpty()) return entries.toList()
                return entries.filter { mode -> capsList.any { mode.isSupportedBy(it) } }
            }
        }
    }

    // Lock Screen Remote preference keys (OFF by default)
    const val KEY_MINI_ENABLED = "mini_remote_enabled"
    const val KEY_MINI_TARGET = "mini_remote_target_id"
    const val KEY_MINI_BUTTONS = "mini_remote_buttons"
    const val KEY_MINI_SHOW_DPAD = "mini_remote_show_dpad"

    // Shared home-network auto-hide preference (ON by default for zero clutter & battery savings)
    const val KEY_AUTO_HIDE_AWAY = "qa_auto_hide_away"

    // Persistent Bluetooth HID widget bridge (ON by default when using Bluetooth PC widgets for ~10ms taps)
    const val KEY_KEEP_BT_WIDGET_CONNECTED = "bt_widget_keep_connected"

    // Per-device default in-app navigation pad ("dpad", "touchpad", "swipe") synced across app + widgets
    const val PREF_DEFAULT_NAV_PAD = "default_nav_pad"
    private const val LEGACY_PREF_PAD_INSTEAD_OF_DPAD = "touchpad_instead_of_dpad"

    fun isAutoHideWhenAway(prefs: SharedPreferences): Boolean =
        prefs.getBoolean(KEY_AUTO_HIDE_AWAY, true)

    fun setAutoHideWhenAway(prefs: SharedPreferences, enabled: Boolean) {
        prefs.edit().putBoolean(KEY_AUTO_HIDE_AWAY, enabled).apply()
    }

    fun isKeepBtWidgetConnected(prefs: SharedPreferences): Boolean =
        prefs.getBoolean(KEY_KEEP_BT_WIDGET_CONNECTED, true)

    fun setKeepBtWidgetConnected(prefs: SharedPreferences, enabled: Boolean) {
        prefs.edit().putBoolean(KEY_KEEP_BT_WIDGET_CONNECTED, enabled).apply()
    }

    /**
     * Resolves the user's preferred in-app navigation pad for [device]:
     * - **PC (normal layout):** [PadStartMode.TOUCHPAD] (Trackpad)
     * - **PC (Couch Mode) / TVs / Streamers:** per-device saved `default_nav_pad` (`dpad`, `touchpad`, `swipe`),
     *   falling back to legacy `touchpad_instead_of_dpad` or `dpad`, always validated against [DeviceCapabilities].
     */
    fun getInAppPreferredPadMode(prefs: SharedPreferences, device: TvStore.Tv?): PadStartMode {
        if (device == null) return PadStartMode.DPAD
        val caps = DeviceCapabilities.forDevice(device)
        if (caps.isPc) {
            if (!PcExperimental.isCouchMode(prefs, device.id)) return PadStartMode.TOUCHPAD
            return readSavedOrLegacyPadMode(prefs, device.id)
        }
        return when (readSavedOrLegacyPadMode(prefs, device.id)) {
            PadStartMode.TOUCHPAD -> if (caps.supportsPointerTouchpad) PadStartMode.TOUCHPAD else PadStartMode.DPAD
            PadStartMode.SWIPE -> if (caps.supportsSwipePad) PadStartMode.SWIPE else PadStartMode.DPAD
            else -> PadStartMode.DPAD
        }
    }

    private fun readSavedOrLegacyPadMode(prefs: SharedPreferences, deviceId: String): PadStartMode {
        val saved = prefs.getString("${PREF_DEFAULT_NAV_PAD}_$deviceId", null)
        return when (saved) {
            PadStartMode.TOUCHPAD.id -> PadStartMode.TOUCHPAD
            PadStartMode.SWIPE.id -> PadStartMode.SWIPE
            PadStartMode.DPAD.id -> PadStartMode.DPAD
            else -> {
                val legacy = prefs.getBoolean(
                    "${LEGACY_PREF_PAD_INSTEAD_OF_DPAD}_$deviceId",
                    prefs.getBoolean(LEGACY_PREF_PAD_INSTEAD_OF_DPAD, false),
                )
                if (legacy) PadStartMode.TOUCHPAD else PadStartMode.DPAD
            }
        }
    }

    /**
     * Persists the user's preferred in-app navigation pad for [deviceId], keeping legacy
     * `touchpad_instead_of_dpad_<id>` synchronized for backward compatibility.
     */
    fun setInAppPreferredPadMode(prefs: SharedPreferences, deviceId: String, mode: PadStartMode) {
        if (deviceId.isBlank()) return
        val normalized = when (mode) {
            PadStartMode.TOUCHPAD -> PadStartMode.TOUCHPAD
            PadStartMode.SWIPE -> PadStartMode.SWIPE
            else -> PadStartMode.DPAD
        }
        prefs.edit()
            .putString("${PREF_DEFAULT_NAV_PAD}_$deviceId", normalized.id)
            .putBoolean("${LEGACY_PREF_PAD_INSTEAD_OF_DPAD}_$deviceId", normalized == PadStartMode.TOUCHPAD)
            .apply()
    }

    /**
     * Resolves which overlay pad mode the secondary pad button on a D-Pad widget or expanded D-Pad
     * notification should open (honors Swipe Pad / Touchpad preference; when in-app default is
     * D-Pad, opens the device's primary touch surface since the user is already on a D-Pad).
     */
    fun preferredOverlayPadForDpadWidget(prefs: SharedPreferences, device: TvStore.Tv?): PadStartMode {
        val preferred = getInAppPreferredPadMode(prefs, device)
        if (preferred == PadStartMode.SWIPE || preferred == PadStartMode.TOUCHPAD) return preferred
        val caps = DeviceCapabilities.forDevice(device)
        return when {
            caps.supportsPointerTouchpad -> PadStartMode.TOUCHPAD
            caps.supportsSwipePad -> PadStartMode.SWIPE
            else -> PadStartMode.DPAD
        }
    }

    fun padModeFullLabel(mode: PadStartMode, caps: DeviceCapabilities?): String = when (mode) {
        PadStartMode.TOUCHPAD -> if (caps?.isPc == true) "Trackpad" else "Touchpad"
        PadStartMode.SWIPE -> "Swipe Pad"
        PadStartMode.DPAD -> "D-Pad"
        else -> mode.labelFor(caps)
    }

    fun padModeShortLabel(mode: PadStartMode, caps: DeviceCapabilities?): String = when (mode) {
        PadStartMode.TOUCHPAD -> if (caps?.isPc == true) "Trackpad" else "Touchpad"
        PadStartMode.SWIPE -> "Swipe"
        PadStartMode.DPAD -> "D-Pad"
        PadStartMode.KEYBOARD -> "Type"
        PadStartMode.SHORTCUTS -> "Keys"
        PadStartMode.APPS -> "Apps"
        PadStartMode.INPUTS -> "Input"
        PadStartMode.AUTO -> caps?.padShortLabel ?: "Pad"
    }

    fun padModeIcon(mode: PadStartMode): Int = when (mode) {
        PadStartMode.TOUCHPAD -> R.drawable.ic_touchpad
        PadStartMode.SWIPE -> R.drawable.ic_swipe_pad
        PadStartMode.DPAD -> R.drawable.ic_dpad
        PadStartMode.KEYBOARD -> R.drawable.ic_android_keyboard
        PadStartMode.SHORTCUTS -> R.drawable.ic_tune
        PadStartMode.APPS -> R.drawable.ic_remote
        PadStartMode.INPUTS -> R.drawable.ic_input
        PadStartMode.AUTO -> R.drawable.ic_touchpad
    }

    // ── Lock Screen Remote getters / setters ────────────────────────────────

    fun isMiniRemoteEnabled(prefs: SharedPreferences): Boolean =
        prefs.getBoolean(KEY_MINI_ENABLED, false)

    fun setMiniRemoteEnabled(prefs: SharedPreferences, enabled: Boolean) {
        prefs.edit().putBoolean(KEY_MINI_ENABLED, enabled).apply()
    }

    /** Empty string means "Follow active device". */
    fun getMiniRemoteTargetId(prefs: SharedPreferences): String =
        prefs.getString(KEY_MINI_TARGET, "").orEmpty()

    fun setMiniRemoteTargetId(prefs: SharedPreferences, deviceId: String) {
        prefs.edit().putString(KEY_MINI_TARGET, deviceId).apply()
    }

    fun getMiniRemoteButtons(prefs: SharedPreferences): List<MiniAction> =
        parseMiniButtons(prefs.getString(KEY_MINI_BUTTONS, null))

    fun setMiniRemoteButtons(prefs: SharedPreferences, actions: List<MiniAction>) {
        prefs.edit().putString(KEY_MINI_BUTTONS, serializeMiniButtons(actions)).apply()
    }

    fun isMiniRemoteShowDpad(prefs: SharedPreferences): Boolean =
        prefs.getBoolean(KEY_MINI_SHOW_DPAD, false)

    fun setMiniRemoteShowDpad(prefs: SharedPreferences, show: Boolean) {
        prefs.edit().putBoolean(KEY_MINI_SHOW_DPAD, show).apply()
    }

    // ── Pure helpers (unit-testable) ────────────────────────────────────────

    fun parseMiniButtons(raw: String?): List<MiniAction> {
        if (raw.isNullOrBlank()) return MiniAction.DEFAULT_BUTTONS
        val parsed = raw.split(',')
            .mapNotNull { MiniAction.fromId(it.trim()) }
            .distinct()
            .take(MiniAction.MAX_BUTTONS)
        return parsed.ifEmpty { MiniAction.DEFAULT_BUTTONS }
    }

    fun serializeMiniButtons(actions: List<MiniAction>): String {
        val clean = actions.distinct().take(MiniAction.MAX_BUTTONS).ifEmpty { MiniAction.DEFAULT_BUTTONS }
        return clean.joinToString(",") { it.id }
    }

    /**
     * Resolves a controllable TV/PC target device from [devices] without mutating active prefs.
     * Priority:
     * 1. Explicit [configuredTargetId] if present and still saved.
     * 2. Currently active device [activeId] if it is a controllable TV or PC.
     * 3. First controllable TV or PC in [devices].
     */
    fun resolveControllableDevice(
        devices: List<TvStore.Tv>,
        activeId: String?,
        configuredTargetId: String,
    ): TvStore.Tv? {
        val controllable = devices.filter { !TvStore.isSmartHome(it) }
        if (controllable.isEmpty()) return null
        if (configuredTargetId.isNotBlank()) {
            controllable.firstOrNull { it.id == configuredTargetId }?.let { return it }
        }
        if (!activeId.isNullOrBlank()) {
            controllable.firstOrNull { it.id == activeId }?.let { return it }
        }
        return controllable.firstOrNull()
    }

    fun resolveControllableDevice(prefs: SharedPreferences, configuredTargetId: String): TvStore.Tv? =
        resolveControllableDevice(TvStore.list(prefs), TvStore.activeId(prefs), configuredTargetId)

    fun controllableDevices(prefs: SharedPreferences): List<TvStore.Tv> =
        TvStore.list(prefs).filter { !TvStore.isSmartHome(it) }

    fun targetDisplayLabel(prefs: SharedPreferences, configuredTargetId: String): String {
        if (configuredTargetId.isBlank()) {
            val active = resolveControllableDevice(prefs, "")
            return if (active != null) "Follow active (${active.name})" else "Follow active device"
        }
        val dev = TvStore.list(prefs).firstOrNull { it.id == configuredTargetId }
        return dev?.name ?: "Follow active device"
    }

    /**
     * Loads saved app shortcuts for [target] (Wi-Fi PC pinned apps, per-device TV shortcuts, or
     * LG webOS fallback shortcuts) from a single canonical JSON parser shared by widgets & overlays.
     */
    @Suppress("UNUSED_PARAMETER")
    fun loadSavedAppShortcuts(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv?,
    ): List<DeviceApp> {
        val dev = target ?: TvStore.active(prefs) ?: return emptyList()
        return com.nic.lgpower.devices.RemoteDriverRegistry.forDevice(dev)
            ?.loadShortcuts(context, dev)
            .orEmpty()
    }

    /**
     * Single entry point to call whenever the active device, device name, or per-device pad changes:
     * refreshes Lock Screen Remote and all home-screen widgets off the UI thread.
     */
    fun notifyActiveDeviceChanged(context: Context, prefs: SharedPreferences) {
        val appCtx = context.applicationContext
        AppExecutors.io { NotificationMiniRemote.sync(appCtx, prefs) }
        WidgetRenderer.refreshAllAsync(appCtx)
    }
}
