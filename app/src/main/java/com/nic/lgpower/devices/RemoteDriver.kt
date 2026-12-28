package com.nic.lgpower.devices

import android.content.Context
import android.content.SharedPreferences
import com.nic.lgpower.core.CommandResult
import com.nic.lgpower.core.DeviceApp
import com.nic.lgpower.core.TvStore
import com.nic.lgpower.devices.androidtv.AndroidTvDriver
import com.nic.lgpower.devices.appletv.AppleTvDriver
import com.nic.lgpower.devices.firetv.FireTvDriver
import com.nic.lgpower.devices.jellyfin.JellyfinDriver
import com.nic.lgpower.devices.kodi.KodiDriver
import com.nic.lgpower.devices.pc.BluetoothPcDriver
import com.nic.lgpower.devices.pc.WifiPcDriver
import com.nic.lgpower.devices.plex.PlexDriver
import com.nic.lgpower.devices.roku.RokuDriver
import com.nic.lgpower.devices.samsung.SamsungDriver
import com.nic.lgpower.devices.sony.SonyDriver
import com.nic.lgpower.devices.vizio.VizioDriver
import com.nic.lgpower.devices.webos.WebOsDriver

/** Discrete headless/quick-access remote actions dispatched to any [RemoteDriver]. */
enum class RemoteAction {
    POWER,
    MUTE,
    VOL_DOWN,
    VOL_UP,
    CH_DOWN,
    CH_UP,
    PREV_TRACK,
    REWIND,
    PLAY_PAUSE,
    STOP,
    FAST_FORWARD,
    NEXT_TRACK,
    OK,
    BACK,
    HOME,
    MENU,
    INPUT,
    UP,
    DOWN,
    LEFT,
    RIGHT,
    CAPTIONS,
    AMBIENT,
    TV_GUIDE,
    INSTANT_REPLAY,
    FIND_REMOTE,
    SEARCH,
    DEVICE_SETTINGS,
    OPEN_PAD,
    KEYBOARD,
    KEY_SHORTCUTS,
    APP_SHORTCUTS,
}

/** Result of executing a [RemoteAction] or launching an app on a [RemoteDriver]. */
data class ActionOutcome(
    val ok: Boolean,
    val deviceName: String? = null,
    val message: String? = null,
    val wolSent: Boolean = false,
)

/** Live volume and mute snapshot returned by drivers that support reading exact volume state. */
data class VolumeSnapshot(
    val volume: Int,
    val muted: Boolean,
)

/** Selectable TV setting entry (such as an audio output terminal or preset). */
data class SettingOption(
    val id: String,
    val label: String,
    val isCurrent: Boolean = false,
)

/**
 * Live reachability, audio, and Now Playing telemetry returned by periodic-poll drivers
 * (Samsung, Roku, Fire TV, Vizio, Sony, Kodi, Plex, Jellyfin).
 */
data class LiveDeviceSnapshot(
    val status: RemoteDriver.ProbeStatus,
    val volume: VolumeSnapshot? = null,
    val nowPlaying: com.nic.lgpower.devices.media.MediaNowPlaying? = null,
    val tracksNowPlaying: Boolean = false,
    val nextPollDelayMs: Long = 4_000L,
    val discoveredMac: String? = null,
)

/** Discrete live-remote keys dispatched from the main remote UI across all TV ecosystems. */
enum class RemoteKey {
    UP,
    DOWN,
    LEFT,
    RIGHT,
    OK,
    HOME,
    BACK,
    BACK_LONG,
    MENU,
    MENU_LONG,
    VOL_UP,
    VOL_DOWN,
    MUTE,
    CH_UP,
    CH_DOWN,
    RED,
    GREEN,
    YELLOW,
    BLUE,
    REWIND,
    PLAY,
    PAUSE,
    PLAY_PAUSE,
    FAST_FORWARD,
    STOP,
    CAPTIONS,
    INFO,
    OSD,
    AUDIO_TRACK,
    EXIT,
    GUIDE,
    AMBIENT,
    INSTANT_REPLAY,
    FIND_REMOTE,
    SEARCH,
    DEVICE_SETTINGS,
}

/** Discrete non-digit keys on the TV Numpad overlay. */
enum class NumpadKey {
    LIST,
    DASH,
    CH_UP,
    CH_DOWN,
    GUIDE,
    INFO,
    CC,
    EXIT,
    ENTER,
    LIVE_TV,
}

/**
 * Device-agnostic driver contract for every controllable remote-control ecosystem
 * (LG webOS, Samsung Tizen, Roku ECP, NVIDIA Shield / Android TV, Fire TV, Vizio, Sony, Kodi,
 * Wi-Fi PC, Bluetooth PC).
 *
 * Adding a new TV or streaming brand requires only implementing this interface inside
 * `devices/<brand>/`, registering it in [RemoteDriverRegistry], and adding its
 * [com.nic.lgpower.core.DeviceCapabilities] entry — widgets, Lock Screen Remote, Numpad,
 * Floating Pad, and connection dots pick it up automatically.
 */
interface RemoteDriver {
    val supportedTypes: Set<String>

    /** Executes a discrete remote action (Power, Vol, Mute, D-Pad, Media, Back/Home/Menu/Input). */
    fun executeAction(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
        action: RemoteAction,
        deadlineMs: Long = 0L,
    ): ActionOutcome

    /** Sends a live remote key press from the in-app remote screen. */
    fun sendRemoteKey(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
        key: RemoteKey,
    ): CommandResult = CommandResult.Success

    /** Sends text input to a focused field on the target TV, streaming box, or media center. */
    fun sendText(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
        text: String,
    ): CommandResult = CommandResult.Error("Text input is not supported on ${target.name}")

    /** Toggles power on the target device (used by the live remote Power button). */
    fun togglePower(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
    ): CommandResult = CommandResult.Success

    /** Returns live external inputs (e.g. HDMI 1–4) plus an optional error message. */
    fun listInputs(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
    ): Pair<List<com.nic.lgpower.core.DeviceInputSource>, String?> = emptyList<com.nic.lgpower.core.DeviceInputSource>() to null

    /** Switches the target TV to [inputId], or triggers the native Input/Source key when [inputId] is blank. */
    fun switchInput(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
        inputId: String = "",
    ): CommandResult = CommandResult.Success

    /** Lists launchable apps / channels / add-ons available on the target device. */
    fun listApps(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
    ): Pair<List<DeviceApp>, String?> = emptyList<DeviceApp>() to null

    /** Sends a numeric digit (0..9) on devices supporting a numpad. */
    fun sendDigit(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
        digit: Int,
    ): CommandResult = CommandResult.Error("Numpad is not supported on ${target.name}")

    /** Sends a non-digit TV numpad key (Guide, Info, CC, Exit, Channel List, Live TV, etc.). */
    fun sendNumpadKey(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
        key: NumpadKey,
    ): CommandResult = CommandResult.Error("Numpad key is not supported on ${target.name}")

    /** Launches an installed app or game by ecosystem-specific [appId]. */
    fun launchApp(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
        appId: String,
        appTitle: String = "",
    ): ActionOutcome =
        ActionOutcome(false, target.name, "App launching isn't supported on ${target.name}")

    /** Typed reason attached to [ProbeStatus] so UI layers can render localized guidance. */
    enum class ProbeReason {
        ACCEPT_ADB_PROMPT,
        REPAIR_APPLE_TV,
        CHECK_JELLYFIN_LOGIN,
        NO_JELLYFIN_PLAYER,
        CHECK_KODI_LOGIN,
        OPEN_PLEX_PLAYER,
    }

    /** Outcome of a live reachability / pairing probe for floating remote panels. */
    sealed class ProbeStatus {
        data object Connected : ProbeStatus()
        data class NeedsPairing(val reason: ProbeReason? = null) : ProbeStatus()
        data class Disconnected(val reason: ProbeReason? = null) : ProbeStatus()
    }

    /** Sets exact volume (0..100) on devices with [com.nic.lgpower.core.DeviceCapabilities.supportsExactVolumeSlider]. */
    fun setVolume(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
        level: Int,
    ): CommandResult = CommandResult.Success

    /** Reads the live volume & mute state on devices that expose it (null when unsupported or unreachable). */
    fun getVolumeState(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
    ): VolumeSnapshot? = null

    /** Blanks or restores the TV display panel while keeping audio playing (on drivers with `supportsScreenOff`). */
    fun setScreenOff(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
        off: Boolean,
    ): CommandResult = CommandResult.Error("Screen Off isn't supported on ${target.name}")

    /** Headless Screen Off action for widgets (toggles on TVs that expose current panel state, otherwise blanks). */
    fun toggleScreenOff(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
    ): CommandResult = setScreenOff(context, prefs, target, off = true)

    /** Lists selectable audio output options on drivers with `supportsAudioOutput`. */
    fun listAudioOutputs(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
    ): List<SettingOption> = emptyList()

    /** Switches the active audio output on drivers with `supportsAudioOutput`. */
    fun setAudioOutput(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
        outputId: String,
    ): CommandResult = CommandResult.Error("Audio output switching isn't supported on ${target.name}")

    /** Lists selectable picture presets on drivers with dynamic picture lists (e.g. Vizio SmartCast). */
    fun listPictureModes(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
    ): List<SettingOption> = emptyList()

    /** Switches the active picture preset on drivers with `supportsPictureSound`. */
    fun setPictureMode(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
        modeId: String,
    ): CommandResult = CommandResult.Error("Picture mode switching isn't supported on ${target.name}")

    /** Lists selectable sound presets on drivers with dynamic sound mode lists (e.g. Vizio EQ). */
    fun listSoundModes(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
    ): List<SettingOption> = emptyList()

    /** Switches the active sound preset on drivers with `supportsPictureSound`. */
    fun setSoundMode(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
        modeId: String,
    ): CommandResult = CommandResult.Error("Sound mode switching isn't supported on ${target.name}")

    /**
     * Polls live reachability, volume, and Now Playing state for periodic-poll drivers.
     * Push/WebSocket drivers (LG webOS, Shield/Android TV, Wi-Fi/BT PC) return `null` and keep
     * their dedicated real-time socket listeners.
     */
    fun pollLiveState(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
    ): LiveDeviceSnapshot? = null

    /**
     * Switches a linked TV to [hdmiId] (e.g. `"HDMI_1"`), returning `(ok, switched, message)`.
     * `ok == true && !switched` indicates the TV was already on that HDMI input.
     */
    fun switchLinkedHdmi(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
        hdmiId: String,
    ): Triple<Boolean, Boolean, String> =
        Triple(false, false, "Auto-switch not supported on ${TvStore.deviceTypeLabel(target.type)}")

    /** Probes live connectivity / pairing status for QuickPad and floating overlays. */
    fun probeStatus(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
        forceReconnect: Boolean = false,
    ): ProbeStatus = if (hasLiveSession(context, target)) ProbeStatus.Connected else ProbeStatus.Disconnected()

    /** Releases any warm idle sockets/sessions held by this driver when backgrounded or reaped. */
    fun disconnectIdle(context: Context) = Unit

    /** Loads saved pinned app shortcuts scoped to [target]. */
    fun loadShortcuts(context: Context, target: TvStore.Tv): List<DeviceApp> = emptyList()

    /** Fast 0 ms check returning true when an active warm session is already open for [target]. */
    fun hasLiveSession(context: Context, target: TvStore.Tv): Boolean = false

    /** LAN TCP ports probed when checking widget reachability (empty for non-LAN transports). */
    fun probePorts(target: TvStore.Tv): IntArray = intArrayOf()
}

/**
 * Process-wide registry mapping each [TvStore.Tv.type] to its dedicated [RemoteDriver].
 */
object RemoteDriverRegistry {

    private val driversByType = LinkedHashMap<String, RemoteDriver>()

    init {
        register(WebOsDriver)
        register(SamsungDriver)
        register(RokuDriver)
        register(AndroidTvDriver)
        register(FireTvDriver)
        register(AppleTvDriver)
        register(VizioDriver)
        register(SonyDriver)
        register(KodiDriver)
        register(PlexDriver)
        register(JellyfinDriver)
        register(WifiPcDriver)
        register(BluetoothPcDriver)
    }

    fun register(driver: RemoteDriver) {
        synchronized(driversByType) {
            driver.supportedTypes.forEach { driversByType[it] = driver }
        }
    }

    fun forType(type: String?): RemoteDriver? {
        if (type.isNullOrBlank()) return null
        return synchronized(driversByType) { driversByType[type] }
    }

    fun forDevice(device: TvStore.Tv?): RemoteDriver? = forType(device?.type)

    fun registeredTypes(): Set<String> = synchronized(driversByType) { driversByType.keys.toSet() }

    /** Disconnects warm idle sessions across every registered driver (used by [com.nic.lgpower.core.HeadlessIdleReaper]). */
    fun disconnectAll(context: Context) {
        val uniqueDrivers = synchronized(driversByType) { driversByType.values.distinct() }
        uniqueDrivers.forEach { driver ->
            runCatching { driver.disconnectIdle(context) }
        }
    }
}
