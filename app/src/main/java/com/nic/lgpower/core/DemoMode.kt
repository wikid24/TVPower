package com.nic.lgpower.core

import android.content.SharedPreferences
import com.nic.lgpower.devices.NumpadKey
import com.nic.lgpower.devices.RemoteKey
import com.nic.lgpower.devices.smarthome.SmartDevice
import com.nic.lgpower.devices.smarthome.SmartGroup
import com.nic.lgpower.devices.smarthome.SmartHomeStore
import com.nic.lgpower.devices.smarthome.SmartScene

/**
 * Developer Preview / Demo Mode: seeds realistic offline sample devices for all 12 supported
 * ecosystems so layouts, extra buttons, pickers, numpads, Settings pages, and home-screen widgets
 * can be previewed without owning every physical device.
 *
 * All demo profiles use deterministic `demo_` IDs and RFC-5737 documentation IPs (`192.0.2.x`),
 * perform zero network I/O, and are cleanly removed without touching real devices when disabled.
 */
object DemoMode {

    const val PREF_ENABLED = "dev_demo_mode_enabled"
    private const val PREF_PREV_ACTIVE = "dev_demo_prev_active_id"
    const val DEMO_ID_PREFIX = "demo_"

    fun isDemoId(id: String?): Boolean = id?.startsWith(DEMO_ID_PREFIX) == true

    fun isDemoDevice(tv: TvStore.Tv?): Boolean = isDemoId(tv?.id)

    fun isEnabled(prefs: SharedPreferences): Boolean = prefs.getBoolean(PREF_ENABLED, false)

    private data class DemoSpec(
        val type: String,
        val name: String,
        val ip: String,
        val shortcuts: List<DeviceApp> = emptyList(),
    )

    private val STREAMING_SHORTCUTS = listOf(
        DeviceApp("demo.youtube", "YouTube"),
        DeviceApp("demo.netflix", "Netflix"),
        DeviceApp("demo.prime", "Prime Video"),
        DeviceApp("demo.disney", "Disney+"),
    )

    private val KODI_SHORTCUTS = listOf(
        DeviceApp("plugin.video.youtube", "YouTube"),
        DeviceApp("script.plex", "Plex"),
        DeviceApp("plugin.video.twitch", "Twitch"),
        DeviceApp("plugin.video.jellyfin", "Jellyfin"),
    )

    private val PC_SHORTCUTS = listOf(
        DeviceApp("steam://open/bigpicture", "Steam"),
        DeviceApp("chrome", "Chrome"),
        DeviceApp("spotify", "Spotify"),
        DeviceApp("discord", "Discord"),
    )

    private val ALL_DEMO_SPECS: List<DemoSpec> = listOf(
        DemoSpec(TvStore.TYPE_WEBOS, "Demo · LG OLED", "192.0.2.10", STREAMING_SHORTCUTS),
        DemoSpec(TvStore.TYPE_SAMSUNG, "Demo · Samsung TV", "192.0.2.11", STREAMING_SHORTCUTS),
        DemoSpec(TvStore.TYPE_ROKU, "Demo · Roku TV", "192.0.2.12", STREAMING_SHORTCUTS),
        DemoSpec(TvStore.TYPE_SHIELD, "Demo · Shield", "192.0.2.13", STREAMING_SHORTCUTS),
        DemoSpec(TvStore.TYPE_ANDROID_TV, "Demo · Android TV", "192.0.2.14", STREAMING_SHORTCUTS),
        DemoSpec(TvStore.TYPE_FIRE_TV, "Demo · Fire TV", "192.0.2.15", STREAMING_SHORTCUTS),
        DemoSpec(TvStore.TYPE_APPLE_TV, "Demo · Apple TV", "192.0.2.22:49152", listOf(
            DeviceApp("com.google.ios.youtube", "YouTube"),
            DeviceApp("com.netflix.Netflix", "Netflix"),
            DeviceApp("com.apple.TVWatchList", "Apple TV"),
            DeviceApp("com.disney.disneyplus", "Disney+"),
        )),
        DemoSpec(TvStore.TYPE_VIZIO, "Demo · Vizio TV", "192.0.2.16", STREAMING_SHORTCUTS),
        DemoSpec(TvStore.TYPE_SONY, "Demo · Sony Bravia", "192.0.2.17", STREAMING_SHORTCUTS),
        DemoSpec(TvStore.TYPE_KODI, "Demo · Kodi", "192.0.2.18:8080", KODI_SHORTCUTS),
        DemoSpec(
            TvStore.TYPE_PLEX,
            "Demo · Plex",
            "192.0.2.20:32500",
            com.nic.lgpower.devices.media.MediaLibraryShortcuts.defaultShortcuts(),
        ),
        DemoSpec(
            TvStore.TYPE_JELLYFIN,
            "Demo · Jellyfin",
            "192.0.2.21:8096",
            com.nic.lgpower.devices.media.MediaLibraryShortcuts.defaultShortcuts(),
        ),
        DemoSpec(TvStore.TYPE_WIFI_PC, "Demo · Wi-Fi PC", "192.0.2.19", PC_SHORTCUTS),
        DemoSpec(TvStore.TYPE_BT_PC, "Demo · BT PC", "02:00:00:00:00:01"),
        DemoSpec(TvStore.TYPE_SMART_HOME, "Demo · Smart Home", "smart:demo"),
    )

    fun demoIdFor(type: String): String = "$DEMO_ID_PREFIX$type"

    /**
     * Enables or disables Developer Preview Mode.
     * - Enabling seeds all 12 sample ecosystems while keeping existing real devices intact.
     * - Disabling removes only `demo_*` entries and restores the previously active real device.
     */
    fun setEnabled(prefs: SharedPreferences, enabled: Boolean): Int {
        if (enabled) {
            val prevActive = TvStore.activeId(prefs)
            if (prevActive != null && !isDemoId(prevActive)) {
                prefs.edit().putString(PREF_PREV_ACTIVE, prevActive).apply()
            }
            val hadAnyDevice = TvStore.list(prefs).isNotEmpty()
            var seeded = 0
            for (spec in ALL_DEMO_SPECS) {
                val id = demoIdFor(spec.type)
                val existing = TvStore.list(prefs).firstOrNull { it.id == id }
                if (existing == null) {
                    TvStore.upsertEntry(
                        prefs,
                        TvStore.Tv(
                            id = id,
                            name = spec.name,
                            ip = spec.ip,
                            mac = "",
                            clientKey = "demo",
                            udn = id,
                            type = spec.type,
                        ),
                    )
                    seeded++
                }
                if (spec.shortcuts.isNotEmpty() && prefs.getString(TvStore.shortcutsKeyFor(id), null).isNullOrBlank()) {
                    prefs.edit().putString(TvStore.shortcutsKeyFor(id), DeviceShortcutCodec.serialize(spec.shortcuts)).apply()
                }
            }
            seedDemoSmartHome(prefs, demoIdFor(TvStore.TYPE_SMART_HOME))
            if (!hadAnyDevice) {
                TvStore.switchTo(prefs, demoIdFor(TvStore.TYPE_FIRE_TV))
            }
            prefs.edit().putBoolean(PREF_ENABLED, true).apply()
            return seeded
        } else {
            val demoIds = TvStore.list(prefs).filter { isDemoDevice(it) }.map { it.id }
            val smartDemoId = demoIdFor(TvStore.TYPE_SMART_HOME)
            SmartHomeStore.removeForProfile(prefs, smartDemoId)
            demoIds.forEach { id ->
                RemoteExtraButton.resetToDefaults(prefs, id)
                TvStore.remove(prefs, id)
            }
            val prevReal = prefs.getString(PREF_PREV_ACTIVE, null)
            val remaining = TvStore.list(prefs)
            if (prevReal != null && remaining.any { it.id == prevReal }) {
                TvStore.switchTo(prefs, prevReal)
            } else if (remaining.isNotEmpty() && TvStore.active(prefs) == null) {
                TvStore.switchTo(prefs, remaining.first().id)
            }
            DevDiagnostics.resetOverrides(prefs)
            prefs.edit()
                .putBoolean(PREF_ENABLED, false)
                .remove(PREF_PREV_ACTIVE)
                .apply()
            return demoIds.size
        }
    }

    /** Ensures the demo Smart Home profile has the full Home Assistant + Yeelight showcase. */
    fun ensureDemoSmartHomeReady(prefs: SharedPreferences, profileId: String) {
        if (!isDemoId(profileId)) return
        val existing = SmartHomeStore.loadDevices(prefs, profileId)
        val hasHaShowcase = existing.any { it.id == "ha:climate.demo_thermostat" } &&
            existing.any { it.id == "ha:scene.demo_goodnight_routine" }
        val hasLeakedBulbCaps = existing.any {
            it.kind == com.nic.lgpower.devices.smarthome.SmartDeviceKind.LIGHT &&
                it.supports(com.nic.lgpower.devices.smarthome.SmartCapability.CLIMATE)
        }
        if (existing.isEmpty() || !hasHaShowcase || hasLeakedBulbCaps) {
            seedDemoSmartHome(prefs, profileId, force = true)
        }
        // Also upgrade legacy "Demo · Lights" title if already seeded from an older version
        val entry = TvStore.list(prefs).firstOrNull { it.id == profileId }
        if (entry != null && entry.name == "Demo · Lights") {
            TvStore.rename(prefs, profileId, "Demo · Smart Home")
        }
    }

    /** Offline live states for every seeded Demo Smart Home device so all controls work interactively. */
    fun demoSmartHomeStates(): Map<String, com.nic.lgpower.devices.smarthome.SmartDeviceState> {
        val now = System.currentTimeMillis()
        return mapOf(
            "demo_bulb_1" to com.nic.lgpower.devices.smarthome.SmartDeviceState(
                online = true, isOn = true, brightness = 80, colorTemp = 3200, rgb = 0xFFD699,
                colorMode = com.nic.lgpower.devices.smarthome.SmartDeviceState.COLOR_MODE_CT, updatedAtMs = now,
            ),
            "ha:light.demo_tv_backlight" to com.nic.lgpower.devices.smarthome.SmartDeviceState(
                online = true, isOn = true, brightness = 65, colorTemp = 2700, rgb = 0x8B5CF6,
                colorMode = com.nic.lgpower.devices.smarthome.SmartDeviceState.COLOR_MODE_RGB, updatedAtMs = now,
            ),
            "ha:climate.demo_thermostat" to com.nic.lgpower.devices.smarthome.SmartDeviceState(
                online = true, isOn = true, updatedAtMs = now,
                currentTemp = 21.5f, targetTemp = 22.0f, hvacMode = "heat",
                hvacModes = listOf("off", "heat", "cool", "auto"),
                minTemp = 15f, maxTemp = 30f, tempStep = 0.5f, tempUnit = "°C",
            ),
            "ha:cover.demo_bedroom_blinds" to com.nic.lgpower.devices.smarthome.SmartDeviceState(
                online = true, isOn = true, position = 75, updatedAtMs = now,
            ),
            "ha:fan.demo_ceiling_fan" to com.nic.lgpower.devices.smarthome.SmartDeviceState(
                online = true, isOn = true, position = 50, updatedAtMs = now,
            ),
            "ha:switch.demo_tv_plug" to com.nic.lgpower.devices.smarthome.SmartDeviceState(
                online = true, isOn = true, updatedAtMs = now,
            ),
            "ha:scene.demo_goodnight_routine" to com.nic.lgpower.devices.smarthome.SmartDeviceState(
                online = true, isOn = false, updatedAtMs = now,
            ),
        )
    }

    private fun seedDemoSmartHome(prefs: SharedPreferences, profileId: String, force: Boolean = false) {
        if (!force && SmartHomeStore.loadDevices(prefs, profileId).isNotEmpty()) return
        val lightCaps = setOf(
            com.nic.lgpower.devices.smarthome.SmartCapability.POWER,
            com.nic.lgpower.devices.smarthome.SmartCapability.BRIGHTNESS,
            com.nic.lgpower.devices.smarthome.SmartCapability.COLOR_TEMP,
            com.nic.lgpower.devices.smarthome.SmartCapability.COLOR_RGB,
        )
        val ha = com.nic.lgpower.devices.smarthome.HomeAssistantProto.DRIVER_ID
        val devices = listOf(
            SmartDevice(
                id = "demo_bulb_1",
                name = "Living Room Lamp",
                driverId = "yeelight",
                kind = com.nic.lgpower.devices.smarthome.SmartDeviceKind.LIGHT,
                host = "192.0.2.50",
                port = 55443,
                model = "color",
                capabilities = lightCaps,
            ),
            SmartDevice(
                id = "ha:light.demo_tv_backlight",
                name = "TV Backlight",
                driverId = ha,
                kind = com.nic.lgpower.devices.smarthome.SmartDeviceKind.LIGHT,
                host = "192.0.2.55",
                port = 8123,
                model = "light",
                capabilities = lightCaps,
                extra = mapOf(com.nic.lgpower.devices.smarthome.HomeAssistantProto.EXTRA_ENTITY_ID to "light.demo_tv_backlight"),
            ),
            SmartDevice(
                id = "ha:climate.demo_thermostat",
                name = "Living Room Thermostat",
                driverId = ha,
                kind = com.nic.lgpower.devices.smarthome.SmartDeviceKind.CLIMATE,
                host = "192.0.2.55",
                port = 8123,
                model = "climate",
                capabilities = setOf(
                    com.nic.lgpower.devices.smarthome.SmartCapability.POWER,
                    com.nic.lgpower.devices.smarthome.SmartCapability.CLIMATE,
                ),
                extra = mapOf(com.nic.lgpower.devices.smarthome.HomeAssistantProto.EXTRA_ENTITY_ID to "climate.demo_thermostat"),
            ),
            SmartDevice(
                id = "ha:cover.demo_bedroom_blinds",
                name = "Bedroom Blinds",
                driverId = ha,
                kind = com.nic.lgpower.devices.smarthome.SmartDeviceKind.BLIND,
                host = "192.0.2.55",
                port = 8123,
                model = "cover",
                capabilities = setOf(
                    com.nic.lgpower.devices.smarthome.SmartCapability.POWER,
                    com.nic.lgpower.devices.smarthome.SmartCapability.POSITION,
                ),
                extra = mapOf(com.nic.lgpower.devices.smarthome.HomeAssistantProto.EXTRA_ENTITY_ID to "cover.demo_bedroom_blinds"),
            ),
            SmartDevice(
                id = "ha:fan.demo_ceiling_fan",
                name = "Ceiling Fan",
                driverId = ha,
                kind = com.nic.lgpower.devices.smarthome.SmartDeviceKind.FAN,
                host = "192.0.2.55",
                port = 8123,
                model = "fan",
                capabilities = setOf(
                    com.nic.lgpower.devices.smarthome.SmartCapability.POWER,
                    com.nic.lgpower.devices.smarthome.SmartCapability.FAN_SPEED,
                ),
                extra = mapOf(com.nic.lgpower.devices.smarthome.HomeAssistantProto.EXTRA_ENTITY_ID to "fan.demo_ceiling_fan"),
            ),
            SmartDevice(
                id = "ha:switch.demo_tv_plug",
                name = "TV Smart Plug",
                driverId = ha,
                kind = com.nic.lgpower.devices.smarthome.SmartDeviceKind.PLUG,
                host = "192.0.2.55",
                port = 8123,
                model = "switch",
                capabilities = setOf(com.nic.lgpower.devices.smarthome.SmartCapability.POWER),
                extra = mapOf(com.nic.lgpower.devices.smarthome.HomeAssistantProto.EXTRA_ENTITY_ID to "switch.demo_tv_plug"),
            ),
            SmartDevice(
                id = "ha:scene.demo_goodnight_routine",
                name = "Goodnight Routine",
                driverId = ha,
                kind = com.nic.lgpower.devices.smarthome.SmartDeviceKind.SCENE,
                host = "192.0.2.55",
                port = 8123,
                model = "scene",
                capabilities = setOf(com.nic.lgpower.devices.smarthome.SmartCapability.POWER),
                extra = mapOf(com.nic.lgpower.devices.smarthome.HomeAssistantProto.EXTRA_ENTITY_ID to "scene.demo_goodnight_routine"),
            ),
        )
        SmartHomeStore.saveDevices(prefs, profileId, devices)
        SmartHomeStore.saveGroups(
            prefs,
            profileId,
            listOf(SmartGroup("demo_group_1", "Living Room", listOf("demo_bulb_1", "ha:light.demo_tv_backlight"))),
        )
        SmartHomeStore.saveScenes(
            prefs,
            profileId,
            listOf(
                SmartScene("demo_scene_1", "Movie Night", powerOn = true, brightness = 20, colorTemp = 2700),
                SmartScene("demo_scene_2", "Daylight", powerOn = true, brightness = 100, colorTemp = 5000),
            ),
        )
    }

    fun demoInputsFor(deviceType: String): List<DeviceInputSource> = when (deviceType) {
        TvStore.TYPE_ROKU -> listOf(
            DeviceInputSource("tvinput.hdmi1", "HDMI 1 (PS5)"),
            DeviceInputSource("tvinput.hdmi2", "HDMI 2 (Apple TV)"),
            DeviceInputSource("tvinput.hdmi3", "HDMI 3 (Soundbar eARC)"),
            DeviceInputSource("tvinput.dtv", "Live TV"),
        )
        TvStore.TYPE_VIZIO -> listOf(
            DeviceInputSource("HDMI-1", "HDMI-1 (PS5)"),
            DeviceInputSource("HDMI-2", "HDMI-2 (Apple TV)"),
            DeviceInputSource("HDMI-3", "HDMI-3 (Soundbar eARC)"),
            DeviceInputSource("HDMI-4", "HDMI-4 (PC)"),
        )
        TvStore.TYPE_JELLYFIN -> listOf(
            DeviceInputSource("demo_jf_1", "Living Room Shield (Android TV)"),
            DeviceInputSource("demo_jf_2", "Bedroom TV (Jellyfin WebOS)"),
            DeviceInputSource("demo_jf_3", "Desktop PC (Jellyfin Media Player)"),
        )
        else -> listOf(
            DeviceInputSource("HDMI_1", "HDMI 1 (PS5)"),
            DeviceInputSource("HDMI_2", "HDMI 2 (Apple TV)"),
            DeviceInputSource("HDMI_3", "HDMI 3 (Soundbar eARC)"),
            DeviceInputSource("HDMI_4", "HDMI 4 (PC)"),
        )
    }

    fun keyLabel(key: RemoteKey): String = when (key) {
        RemoteKey.UP -> "Up"
        RemoteKey.DOWN -> "Down"
        RemoteKey.LEFT -> "Left"
        RemoteKey.RIGHT -> "Right"
        RemoteKey.OK -> "OK"
        RemoteKey.HOME -> "Home"
        RemoteKey.BACK -> "Back"
        RemoteKey.BACK_LONG -> "Back (Long)"
        RemoteKey.MENU -> "Menu"
        RemoteKey.MENU_LONG -> "Menu (Long)"
        RemoteKey.VOL_UP -> "Volume +"
        RemoteKey.VOL_DOWN -> "Volume −"
        RemoteKey.MUTE -> "Mute"
        RemoteKey.CH_UP -> "Channel +"
        RemoteKey.CH_DOWN -> "Channel −"
        RemoteKey.RED -> "Red"
        RemoteKey.GREEN -> "Green"
        RemoteKey.YELLOW -> "Yellow"
        RemoteKey.BLUE -> "Blue"
        RemoteKey.REWIND -> "Rewind"
        RemoteKey.PLAY -> "Play"
        RemoteKey.PAUSE -> "Pause"
        RemoteKey.PLAY_PAUSE -> "Play / Pause"
        RemoteKey.FAST_FORWARD -> "Fast Forward"
        RemoteKey.STOP -> "Stop"
        RemoteKey.CAPTIONS -> "Captions / Subtitles"
        RemoteKey.INFO -> "Info"
        RemoteKey.OSD -> "Playback OSD"
        RemoteKey.AUDIO_TRACK -> "Audio Track"
        RemoteKey.EXIT -> "Exit"
        RemoteKey.GUIDE -> "TV Guide"
        RemoteKey.AMBIENT -> "Ambient / Art Mode"
        RemoteKey.INSTANT_REPLAY -> "Instant Replay"
        RemoteKey.FIND_REMOTE -> "Find Remote"
        RemoteKey.SEARCH -> "Search"
        RemoteKey.DEVICE_SETTINGS -> "Device Settings"
    }

    // ── Interactive Demo PC State (Audio Switcher, Now Playing, PC Apps) ─────

    private val DEMO_PC_APPS: List<DeviceApp> = listOf(
        DeviceApp("steam://open/bigpicture", "Steam Big Picture"),
        DeviceApp("steam:1091500", "Cyberpunk 2077"),
        DeviceApp("steam:1245620", "Elden Ring"),
        DeviceApp("steam:1172470", "Apex Legends"),
        DeviceApp("chrome", "Google Chrome"),
        DeviceApp("spotify", "Spotify"),
        DeviceApp("discord", "Discord"),
        DeviceApp("vlc", "VLC Media Player"),
        DeviceApp("vscode", "VS Code"),
        DeviceApp("obs", "OBS Studio"),
    )

    fun demoPcApps(): List<DeviceApp> = DEMO_PC_APPS

    private val DEMO_AUDIO_DEVICES = listOf(
        com.nic.lgpower.devices.pc.WifiPcProto.PcAudioOutput("demo_spk", "Speakers (Realtek High Definition Audio)", "speakers"),
        com.nic.lgpower.devices.pc.WifiPcProto.PcAudioOutput("demo_bt", "Sony WH-1000XM5", "bt"),
        com.nic.lgpower.devices.pc.WifiPcProto.PcAudioOutput("demo_hdmi", "LG OLED TV (HDMI Audio)", "hdmi"),
        com.nic.lgpower.devices.pc.WifiPcProto.PcAudioOutput("demo_hp", "HyperX Cloud III", "headphones"),
    )

    @Volatile private var demoAudioVol: Int = 68
    @Volatile private var demoAudioMuted: Boolean = false
    @Volatile private var demoAudioActiveId: String = "demo_spk"

    fun demoPcAudioState(): com.nic.lgpower.devices.pc.WifiPcProto.PcAudioState =
        com.nic.lgpower.devices.pc.WifiPcProto.PcAudioState(
            volume = demoAudioVol,
            muted = demoAudioMuted,
            activeId = demoAudioActiveId,
            devices = DEMO_AUDIO_DEVICES,
        )

    fun setDemoPcAudioVolume(volumePct: Int, muteMode: Int): com.nic.lgpower.devices.pc.WifiPcProto.PcAudioState {
        if (volumePct in 0..100) {
            demoAudioVol = volumePct
            if (volumePct > 0 && muteMode == com.nic.lgpower.devices.pc.WifiPcProto.AUDIO_MUTE_KEEP) {
                demoAudioMuted = false
            }
        }
        when (muteMode) {
            com.nic.lgpower.devices.pc.WifiPcProto.AUDIO_MUTE_SET -> demoAudioMuted = true
            com.nic.lgpower.devices.pc.WifiPcProto.AUDIO_MUTE_UNSET -> demoAudioMuted = false
            com.nic.lgpower.devices.pc.WifiPcProto.AUDIO_MUTE_TOGGLE -> demoAudioMuted = !demoAudioMuted
        }
        return demoPcAudioState()
    }

    fun setDemoPcAudioOutput(deviceId: String): com.nic.lgpower.devices.pc.WifiPcProto.PcAudioState {
        if (DEMO_AUDIO_DEVICES.any { it.id == deviceId }) {
            demoAudioActiveId = deviceId
        }
        return demoPcAudioState()
    }

    private data class DemoTrack(val title: String, val artist: String, val source: String)

    private val DEMO_TRACKS = listOf(
        DemoTrack("Midnight City", "M83", "Spotify"),
        DemoTrack("Blinding Lights", "The Weeknd", "Spotify"),
        DemoTrack("Lifelike", "Alexi Action", "Chrome"),
    )

    @Volatile private var demoTrackIndex: Int = 0
    @Volatile private var demoTrackPlaying: Boolean = true

    fun demoPcNowPlaying(): com.nic.lgpower.devices.pc.WifiPcProto.PcNowPlaying {
        val idx = demoTrackIndex.coerceIn(0, DEMO_TRACKS.lastIndex)
        val t = DEMO_TRACKS[idx]
        return com.nic.lgpower.devices.pc.WifiPcProto.PcNowPlaying(
            playing = demoTrackPlaying,
            title = t.title,
            artist = t.artist,
            source = t.source,
            canPrev = idx > 0,
            canNext = idx < DEMO_TRACKS.lastIndex,
        )
    }

    fun demoPcMediaPrev(): com.nic.lgpower.devices.pc.WifiPcProto.PcNowPlaying {
        if (demoTrackIndex > 0) demoTrackIndex--
        demoTrackPlaying = true
        return demoPcNowPlaying()
    }

    fun demoPcMediaNext(): com.nic.lgpower.devices.pc.WifiPcProto.PcNowPlaying {
        if (demoTrackIndex < DEMO_TRACKS.lastIndex) demoTrackIndex++
        demoTrackPlaying = true
        return demoPcNowPlaying()
    }

    fun demoPcMediaTogglePlayPause(): com.nic.lgpower.devices.pc.WifiPcProto.PcNowPlaying {
        demoTrackPlaying = !demoTrackPlaying
        return demoPcNowPlaying()
    }

    fun numpadLabel(key: NumpadKey): String = when (key) {
        NumpadKey.LIST -> "Channel List"
        NumpadKey.DASH -> "Dash (-)"
        NumpadKey.CH_UP -> "Channel +"
        NumpadKey.CH_DOWN -> "Channel −"
        NumpadKey.GUIDE -> "TV Guide"
        NumpadKey.INFO -> "Info"
        NumpadKey.CC -> "Closed Captions"
        NumpadKey.EXIT -> "Exit"
        NumpadKey.ENTER -> "Enter"
        NumpadKey.LIVE_TV -> "Live TV"
    }
}
