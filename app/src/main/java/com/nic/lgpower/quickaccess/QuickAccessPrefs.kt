package com.nic.lgpower.quickaccess

import android.content.ComponentName
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.service.quicksettings.TileService
import com.nic.lgpower.R
import com.nic.lgpower.core.DeviceCapabilities
import com.nic.lgpower.core.HomeNetworkDetector
import com.nic.lgpower.core.TvStore
import com.nic.lgpower.devices.pc.PcExperimental
import com.nic.lgpower.devices.smarthome.SmartGroup
import com.nic.lgpower.devices.smarthome.SmartHomeStore

/**
 * Shared preferences & pure helper logic for:
 * 1. Android Quick Settings Tiles (Power, Mute, Remote Pad, Smart Lights) — toggleable ON/OFF & configurable per target.
 * 2. Optional Lock-Screen / Notification Mini-Remote — opt-in (OFF by default), configurable target,
 *    customizable buttons (1–5), lock-screen visibility, and persistence.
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
        PREV_TRACK("prev_track", "Previous Track", "Prev", R.drawable.ic_skip_previous),
        PLAY_PAUSE("play_pause", "Play / Pause", "Play", R.drawable.ic_play_pause),
        NEXT_TRACK("next_track", "Next Track", "Next", R.drawable.ic_skip_next),
        OK("ok", "OK / Select", "OK", R.drawable.ic_ok),
        BACK("back", "Back", "Back", R.drawable.ic_android_back),
        HOME("home", "Home", "Home", R.drawable.ic_home),
        UP("up", "Up", "Up", R.drawable.ic_arrow_up),
        DOWN("down", "Down", "Down", R.drawable.ic_arrow_down),
        LEFT("left", "Left", "Left", R.drawable.ic_arrow_left),
        RIGHT("right", "Right", "Right", R.drawable.ic_arrow_right),
        OPEN_PAD("open_pad", "Remote Pad (D-Pad / Swipe Pad / Trackpad)", "Pad", R.drawable.ic_touchpad),
        KEYBOARD("keyboard", "Keyboard", "Type", R.drawable.ic_android_keyboard),
        KEY_SHORTCUTS("key_shortcuts", "Key Shortcuts", "Keys", R.drawable.ic_tune),
        APP_SHORTCUTS("app_shortcuts", "App Shortcuts", "Apps", R.drawable.ic_remote);

        fun isSupportedBy(caps: DeviceCapabilities): Boolean = when (this) {
            POWER -> caps.supportsPower
            OK, BACK, HOME, UP, DOWN, LEFT, RIGHT -> caps.supportsTvNav
            PREV_TRACK, NEXT_TRACK -> caps.supportsMediaSkip
            KEYBOARD, KEY_SHORTCUTS -> caps.isPc
            APP_SHORTCUTS -> caps.supportsAppShortcuts
            MUTE, VOL_DOWN, VOL_UP, PLAY_PAUSE, OPEN_PAD -> true
        }

        fun labelFor(caps: DeviceCapabilities?): String {
            if (caps == null) return label
            return when (this) {
                POWER -> if (caps.isPc) "Sleep / Wake" else label
                OPEN_PAD -> caps.padActionLabel
                APP_SHORTCUTS -> if (caps.isPc) "PC Apps & Games" else "App Shortcuts"
                else -> label
            }
        }

        fun shortLabelFor(caps: DeviceCapabilities?): String {
            if (caps == null) return shortLabel
            return when (this) {
                POWER -> if (caps.isPc) "Sleep" else shortLabel
                OPEN_PAD -> caps.padShortLabel
                else -> shortLabel
            }
        }

        fun iconFor(caps: DeviceCapabilities?): Int {
            if (this == OPEN_PAD && caps != null && !caps.supportsPointerTouchpad && caps.supportsSwipePad) {
                return R.drawable.ic_swipe_pad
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
                POWER, MUTE, VOL_DOWN, VOL_UP, PREV_TRACK, PLAY_PAUSE, NEXT_TRACK,
                OK, BACK, HOME, OPEN_PAD, KEYBOARD, KEY_SHORTCUTS, APP_SHORTCUTS,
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
        APPS("apps", "App Shortcuts");

        fun isSupportedBy(caps: DeviceCapabilities): Boolean = when (this) {
            AUTO -> true
            DPAD -> caps.supportsTvNav
            SWIPE -> caps.supportsSwipePad
            TOUCHPAD -> caps.supportsPointerTouchpad
            KEYBOARD, SHORTCUTS -> caps.isPc
            APPS -> caps.supportsAppShortcuts
        }

        fun labelFor(caps: DeviceCapabilities?): String {
            if (caps == null) return label
            return when (this) {
                TOUCHPAD -> if (caps.isPc) "Trackpad" else "Touchpad"
                APPS -> if (caps.isPc) "PC Apps & Games" else "App Shortcuts"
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

    // Quick Settings Tiles preference keys
    const val KEY_QS_ENABLED = "qs_tiles_enabled"
    const val KEY_QS_POWER_ENABLED = "qs_tile_power_enabled"
    const val KEY_QS_MUTE_ENABLED = "qs_tile_mute_enabled"
    const val KEY_QS_LIGHTS_ENABLED = "qs_tile_lights_enabled"
    const val KEY_QS_PAD_ENABLED = "qs_tile_pad_enabled"
    const val KEY_QS_POWER_TARGET = "qs_tile_power_target_id"
    const val KEY_QS_MUTE_TARGET = "qs_tile_mute_target_id"
    const val KEY_QS_PAD_TARGET = "qs_tile_pad_target_id"
    const val KEY_QS_PAD_MODE = "qs_tile_pad_mode"
    const val KEY_QS_LIGHTS_PROFILE = "qs_tile_lights_profile_id"
    const val KEY_QS_LIGHTS_GROUP = "qs_tile_lights_group_id"

    // Notification Mini-Remote preference keys (OFF by default)
    const val KEY_MINI_ENABLED = "mini_remote_enabled"
    const val KEY_MINI_TARGET = "mini_remote_target_id"
    const val KEY_MINI_LOCKSCREEN = "mini_remote_lockscreen"
    const val KEY_MINI_PERSISTENT = "mini_remote_persistent"
    const val KEY_MINI_BUTTONS = "mini_remote_buttons"
    const val KEY_MINI_SHOW_DPAD = "mini_remote_show_dpad"

    // Shared home-network auto-hide preference (ON by default for zero clutter & battery savings)
    const val KEY_AUTO_HIDE_AWAY = "qa_auto_hide_away"

    // Per-device default in-app navigation pad ("dpad", "touchpad", "swipe") synced across app + widgets + tiles
    const val PREF_DEFAULT_NAV_PAD = "default_nav_pad"
    private const val LEGACY_PREF_PAD_INSTEAD_OF_DPAD = "touchpad_instead_of_dpad"

    fun isAutoHideWhenAway(prefs: SharedPreferences): Boolean =
        prefs.getBoolean(KEY_AUTO_HIDE_AWAY, true)

    fun setAutoHideWhenAway(prefs: SharedPreferences, enabled: Boolean) {
        prefs.edit().putBoolean(KEY_AUTO_HIDE_AWAY, enabled).apply()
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
            val saved = prefs.getString("${PREF_DEFAULT_NAV_PAD}_${device.id}", null)
            return when (saved) {
                PadStartMode.TOUCHPAD.id -> PadStartMode.TOUCHPAD
                PadStartMode.SWIPE.id -> PadStartMode.SWIPE
                PadStartMode.DPAD.id -> PadStartMode.DPAD
                else -> {
                    val legacy = prefs.getBoolean(
                        "${LEGACY_PREF_PAD_INSTEAD_OF_DPAD}_${device.id}",
                        prefs.getBoolean(LEGACY_PREF_PAD_INSTEAD_OF_DPAD, false),
                    )
                    if (legacy) PadStartMode.TOUCHPAD else PadStartMode.DPAD
                }
            }
        }
        val saved = prefs.getString("${PREF_DEFAULT_NAV_PAD}_${device.id}", null)
        val raw = when (saved) {
            PadStartMode.TOUCHPAD.id -> PadStartMode.TOUCHPAD
            PadStartMode.SWIPE.id -> PadStartMode.SWIPE
            PadStartMode.DPAD.id -> PadStartMode.DPAD
            else -> {
                val legacy = prefs.getBoolean(
                    "${LEGACY_PREF_PAD_INSTEAD_OF_DPAD}_${device.id}",
                    prefs.getBoolean(LEGACY_PREF_PAD_INSTEAD_OF_DPAD, false),
                )
                if (legacy) PadStartMode.TOUCHPAD else PadStartMode.DPAD
            }
        }
        return when (raw) {
            PadStartMode.TOUCHPAD -> if (caps.supportsPointerTouchpad) PadStartMode.TOUCHPAD else PadStartMode.DPAD
            PadStartMode.SWIPE -> if (caps.supportsSwipePad) PadStartMode.SWIPE else PadStartMode.DPAD
            else -> PadStartMode.DPAD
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
        PadStartMode.AUTO -> caps?.padShortLabel ?: "Pad"
    }

    fun padModeIcon(mode: PadStartMode): Int = when (mode) {
        PadStartMode.TOUCHPAD -> R.drawable.ic_touchpad
        PadStartMode.SWIPE -> R.drawable.ic_swipe_pad
        PadStartMode.DPAD -> R.drawable.ic_dpad
        PadStartMode.KEYBOARD -> R.drawable.ic_android_keyboard
        PadStartMode.SHORTCUTS -> R.drawable.ic_tune
        PadStartMode.APPS -> R.drawable.ic_remote
        PadStartMode.AUTO -> R.drawable.ic_touchpad
    }

    // ── Quick Settings Tiles getters / setters ──────────────────────────────

    fun isQsTilesEnabled(prefs: SharedPreferences): Boolean =
        prefs.getBoolean(KEY_QS_ENABLED, true)

    fun setQsTilesEnabled(prefs: SharedPreferences, enabled: Boolean) {
        prefs.edit().putBoolean(KEY_QS_ENABLED, enabled).apply()
    }

    fun isQsPowerEnabled(prefs: SharedPreferences): Boolean =
        isQsTilesEnabled(prefs) && prefs.getBoolean(KEY_QS_POWER_ENABLED, true)

    fun isQsPowerTileChecked(prefs: SharedPreferences): Boolean =
        prefs.getBoolean(KEY_QS_POWER_ENABLED, true)

    fun setQsPowerTileChecked(prefs: SharedPreferences, enabled: Boolean) {
        prefs.edit().putBoolean(KEY_QS_POWER_ENABLED, enabled).apply()
    }

    fun isQsMuteEnabled(prefs: SharedPreferences): Boolean =
        isQsTilesEnabled(prefs) && prefs.getBoolean(KEY_QS_MUTE_ENABLED, true)

    fun isQsMuteTileChecked(prefs: SharedPreferences): Boolean =
        prefs.getBoolean(KEY_QS_MUTE_ENABLED, true)

    fun setQsMuteTileChecked(prefs: SharedPreferences, enabled: Boolean) {
        prefs.edit().putBoolean(KEY_QS_MUTE_ENABLED, enabled).apply()
    }

    fun isQsLightsEnabled(prefs: SharedPreferences): Boolean =
        isQsTilesEnabled(prefs) && prefs.getBoolean(KEY_QS_LIGHTS_ENABLED, true)

    fun isQsLightsTileChecked(prefs: SharedPreferences): Boolean =
        prefs.getBoolean(KEY_QS_LIGHTS_ENABLED, true)

    fun setQsLightsTileChecked(prefs: SharedPreferences, enabled: Boolean) {
        prefs.edit().putBoolean(KEY_QS_LIGHTS_ENABLED, enabled).apply()
    }

    fun isQsPadEnabled(prefs: SharedPreferences): Boolean =
        isQsTilesEnabled(prefs) && prefs.getBoolean(KEY_QS_PAD_ENABLED, true)

    fun isQsPadTileChecked(prefs: SharedPreferences): Boolean =
        prefs.getBoolean(KEY_QS_PAD_ENABLED, true)

    fun setQsPadTileChecked(prefs: SharedPreferences, enabled: Boolean) {
        prefs.edit().putBoolean(KEY_QS_PAD_ENABLED, enabled).apply()
    }

    /** Empty string means "Follow active device". */
    fun getQsPadTargetId(prefs: SharedPreferences): String =
        prefs.getString(KEY_QS_PAD_TARGET, "").orEmpty()

    fun setQsPadTargetId(prefs: SharedPreferences, deviceId: String) {
        prefs.edit().putString(KEY_QS_PAD_TARGET, deviceId).apply()
    }

    fun getQsPadMode(prefs: SharedPreferences): PadStartMode =
        PadStartMode.fromId(prefs.getString(KEY_QS_PAD_MODE, null))

    fun setQsPadMode(prefs: SharedPreferences, mode: PadStartMode) {
        prefs.edit().putString(KEY_QS_PAD_MODE, mode.id).apply()
    }

    /** Empty string means "Follow active device". */
    fun getQsPowerTargetId(prefs: SharedPreferences): String =
        prefs.getString(KEY_QS_POWER_TARGET, "").orEmpty()

    fun setQsPowerTargetId(prefs: SharedPreferences, deviceId: String) {
        prefs.edit().putString(KEY_QS_POWER_TARGET, deviceId).apply()
    }

    /** Empty string means "Follow active device". */
    fun getQsMuteTargetId(prefs: SharedPreferences): String =
        prefs.getString(KEY_QS_MUTE_TARGET, "").orEmpty()

    fun setQsMuteTargetId(prefs: SharedPreferences, deviceId: String) {
        prefs.edit().putString(KEY_QS_MUTE_TARGET, deviceId).apply()
    }

    fun getQsLightsProfileId(prefs: SharedPreferences): String =
        prefs.getString(KEY_QS_LIGHTS_PROFILE, "").orEmpty()

    /** Empty string means "All lights in profile". */
    fun getQsLightsGroupId(prefs: SharedPreferences): String =
        prefs.getString(KEY_QS_LIGHTS_GROUP, "").orEmpty()

    fun setQsLightsTarget(prefs: SharedPreferences, profileId: String, groupId: String) {
        prefs.edit()
            .putString(KEY_QS_LIGHTS_PROFILE, profileId)
            .putString(KEY_QS_LIGHTS_GROUP, groupId)
            .apply()
    }

    // ── Notification Mini-Remote getters / setters ──────────────────────────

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

    fun isMiniRemoteLockScreen(prefs: SharedPreferences): Boolean =
        prefs.getBoolean(KEY_MINI_LOCKSCREEN, true)

    fun setMiniRemoteLockScreen(prefs: SharedPreferences, visible: Boolean) {
        prefs.edit().putBoolean(KEY_MINI_LOCKSCREEN, visible).apply()
    }

    fun isMiniRemotePersistent(prefs: SharedPreferences): Boolean =
        prefs.getBoolean(KEY_MINI_PERSISTENT, true)

    fun setMiniRemotePersistent(prefs: SharedPreferences, persistent: Boolean) {
        prefs.edit().putBoolean(KEY_MINI_PERSISTENT, persistent).apply()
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

    /** Resolves `(smartHomeProfile, optionalGroup)` for the Smart Lights Quick Settings tile. */
    fun resolveLightsTarget(prefs: SharedPreferences): Pair<TvStore.Tv?, SmartGroup?> {
        val profiles = TvStore.list(prefs).filter { TvStore.isSmartHome(it) }
        if (profiles.isEmpty()) return null to null
        val prefProfileId = getQsLightsProfileId(prefs)
        val profile = profiles.firstOrNull { it.id == prefProfileId } ?: profiles.first()
        val groupId = getQsLightsGroupId(prefs)
        val group = if (groupId.isBlank()) null
        else SmartHomeStore.loadGroups(prefs, profile.id).firstOrNull { it.id == groupId }
        return profile to group
    }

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

    fun lightsTargetDisplayLabel(prefs: SharedPreferences): String {
        val (profile, group) = resolveLightsTarget(prefs)
        if (profile == null) return "No Smart Lights added"
        return if (group != null) "${group.name} (${profile.name})" else "All lights (${profile.name})"
    }

    fun activeTilesSummary(prefs: SharedPreferences): String {
        val enabled = buildList {
            if (isQsPowerTileChecked(prefs)) add("Power")
            if (isQsMuteTileChecked(prefs)) add("Mute")
            if (isQsPadTileChecked(prefs)) add("Remote Pad")
            if (isQsLightsTileChecked(prefs)) add("Lights")
        }
        return if (enabled.isEmpty()) "None enabled" else enabled.joinToString(", ")
    }

    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }

    /**
     * Enables or disables the 4 Quick Settings [TileService] manifest components to match user
     * preferences, and requests a tile state refresh.
     *
     * When disabling an active tile, we first request a listening update while the service is
     * still enabled so SystemUI immediately greys out any pinned tile to [android.service.quicksettings.Tile.STATE_UNAVAILABLE]
     * ("Disabled") before disabling the component via [PackageManager].
     */
    fun syncTileComponents(context: Context, prefs: SharedPreferences) {
        val appCtx = context.applicationContext
        val pm = appCtx.packageManager
        val specs: List<Pair<Class<out TileService>, () -> Boolean>> = listOf(
            TvPowerTileService::class.java to { isQsPowerEnabled(prefs) },
            TvMuteTileService::class.java to { isQsMuteEnabled(prefs) },
            RemotePadTileService::class.java to { isQsPadEnabled(prefs) },
            LightsToggleTileService::class.java to { isQsLightsEnabled(prefs) },
        )
        for ((cls, isEnabledFn) in specs) {
            val cn = ComponentName(appCtx, cls)
            val enabled = isEnabledFn()
            if (enabled) {
                runCatching {
                    if (pm.getComponentEnabledSetting(cn) != PackageManager.COMPONENT_ENABLED_STATE_ENABLED) {
                        pm.setComponentEnabledSetting(
                            cn,
                            PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                            PackageManager.DONT_KILL_APP,
                        )
                    }
                }
                runCatching { TileService.requestListeningState(appCtx, cn) }
            } else {
                val curState = runCatching { pm.getComponentEnabledSetting(cn) }
                    .getOrDefault(PackageManager.COMPONENT_ENABLED_STATE_DEFAULT)
                if (curState != PackageManager.COMPONENT_ENABLED_STATE_DISABLED) {
                    // Push STATE_UNAVAILABLE ("Disabled") to any already-pinned tile first
                    runCatching { TileService.requestListeningState(appCtx, cn) }
                    mainHandler.postDelayed({
                        if (!isEnabledFn()) {
                            runCatching {
                                pm.setComponentEnabledSetting(
                                    cn,
                                    PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                                    PackageManager.DONT_KILL_APP,
                                )
                            }
                        }
                    }, 350L)
                }
            }
        }
        runCatching { HomeNetworkDetector.syncNetworkMonitor(appCtx, prefs) }
    }

    /**
     * Requests a lightweight SystemUI refresh for currently enabled Quick Settings tiles
     * without toggling `PackageManager` components (so user-pinned tile positions are preserved).
     */
    fun requestTileUpdates(context: Context, prefs: SharedPreferences) {
        val appCtx = context.applicationContext
        val specs = listOf(
            TvPowerTileService::class.java to isQsPowerEnabled(prefs),
            TvMuteTileService::class.java to isQsMuteEnabled(prefs),
            RemotePadTileService::class.java to isQsPadEnabled(prefs),
            LightsToggleTileService::class.java to isQsLightsEnabled(prefs),
        )
        for ((cls, enabled) in specs) {
            if (enabled) {
                runCatching { TileService.requestListeningState(appCtx, ComponentName(appCtx, cls)) }
            }
        }
    }
}
