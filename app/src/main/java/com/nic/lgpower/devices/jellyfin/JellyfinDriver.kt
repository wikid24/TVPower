package com.nic.lgpower.devices.jellyfin

import android.content.Context
import android.content.SharedPreferences
import com.nic.lgpower.core.AppPrefs
import com.nic.lgpower.core.CommandResult
import com.nic.lgpower.core.DeviceInputSource
import com.nic.lgpower.core.TvStore
import com.nic.lgpower.devices.ActionOutcome
import com.nic.lgpower.devices.RemoteAction
import com.nic.lgpower.devices.RemoteDriver
import com.nic.lgpower.devices.RemoteKey

/**
 * [RemoteDriver] implementation for Jellyfin clients via the Jellyfin Server Sessions REST API.
 *
 * Exposes active remote-controllable Jellyfin players through [listInputs] / [switchInput]
 * so users can pick which Jellyfin TV/PC player to control right from the remote header/input button.
 */
object JellyfinDriver : RemoteDriver {

    override val supportedTypes: Set<String> = setOf(TvStore.TYPE_JELLYFIN)

    private fun clientFor(context: Context, prefs: SharedPreferences, target: TvStore.Tv): JellyfinClient =
        if (target.id == TvStore.activeId(prefs)) JellyfinClient(context) else JellyfinClient(context, pinnedTarget = target)

    override fun executeAction(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
        action: RemoteAction,
        deadlineMs: Long,
    ): ActionOutcome {
        val jf = clientFor(context, prefs, target)
        val res = when (action) {
            RemoteAction.MUTE -> jf.sendGeneralCommand("ToggleMute")
            RemoteAction.VOL_UP -> jf.sendGeneralCommand("VolumeUp")
            RemoteAction.VOL_DOWN -> jf.sendGeneralCommand("VolumeDown")
            RemoteAction.PREV_TRACK -> jf.sendPlaystate("PreviousTrack")
            RemoteAction.REWIND -> jf.sendPlaystate("Rewind")
            RemoteAction.PLAY_PAUSE -> jf.sendPlaystate("PlayPause")
            RemoteAction.STOP -> jf.sendPlaystate("Stop")
            RemoteAction.FAST_FORWARD -> jf.sendPlaystate("FastForward")
            RemoteAction.NEXT_TRACK -> jf.sendPlaystate("NextTrack")
            RemoteAction.OK -> jf.sendGeneralCommand("Select")
            RemoteAction.BACK -> jf.sendGeneralCommand("Back")
            RemoteAction.HOME -> jf.sendGeneralCommand("GoHome")
            RemoteAction.MENU -> jf.sendGeneralCommand("ToggleContextMenu")
            RemoteAction.UP -> jf.sendGeneralCommand("MoveUp")
            RemoteAction.DOWN -> jf.sendGeneralCommand("MoveDown")
            RemoteAction.LEFT -> jf.sendGeneralCommand("MoveLeft")
            RemoteAction.RIGHT -> jf.sendGeneralCommand("MoveRight")
            RemoteAction.DEVICE_SETTINGS -> jf.sendGeneralCommand("GoToSettings")
            RemoteAction.POWER,
            RemoteAction.CH_DOWN,
            RemoteAction.CH_UP,
            RemoteAction.INPUT,
            RemoteAction.CAPTIONS,
            RemoteAction.AMBIENT,
            RemoteAction.TV_GUIDE,
            RemoteAction.INSTANT_REPLAY,
            RemoteAction.FIND_REMOTE,
            RemoteAction.SEARCH,
            RemoteAction.OPEN_PAD,
            RemoteAction.KEYBOARD,
            RemoteAction.KEY_SHORTCUTS,
            RemoteAction.APP_SHORTCUTS -> CommandResult.Success
        }
        return when (res) {
            is CommandResult.Success -> ActionOutcome(true, target.name)
            is CommandResult.NeedsPairing -> ActionOutcome(false, target.name, "Check Jellyfin login or API key")
            is CommandResult.Error -> ActionOutcome(false, target.name, res.message)
        }
    }

    override fun sendRemoteKey(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
        key: RemoteKey,
    ): CommandResult {
        val jf = clientFor(context, prefs, target)
        return when (key) {
            RemoteKey.UP -> jf.sendGeneralCommand("MoveUp")
            RemoteKey.DOWN -> jf.sendGeneralCommand("MoveDown")
            RemoteKey.LEFT -> jf.sendGeneralCommand("MoveLeft")
            RemoteKey.RIGHT -> jf.sendGeneralCommand("MoveRight")
            RemoteKey.OK -> jf.sendGeneralCommand("Select")
            RemoteKey.HOME, RemoteKey.BACK_LONG -> jf.sendGeneralCommand("GoHome")
            RemoteKey.BACK, RemoteKey.EXIT -> jf.sendGeneralCommand("Back")
            RemoteKey.MENU, RemoteKey.MENU_LONG -> jf.sendGeneralCommand("ToggleContextMenu")
            RemoteKey.OSD, RemoteKey.INFO -> jf.sendGeneralCommand("ToggleOsd")
            RemoteKey.VOL_UP -> jf.sendGeneralCommand("VolumeUp")
            RemoteKey.VOL_DOWN -> jf.sendGeneralCommand("VolumeDown")
            RemoteKey.MUTE -> jf.sendGeneralCommand("ToggleMute")
            RemoteKey.REWIND -> jf.sendPlaystate("Rewind")
            RemoteKey.PLAY -> jf.sendPlaystate("Unpause")
            RemoteKey.PAUSE -> jf.sendPlaystate("Pause")
            RemoteKey.PLAY_PAUSE -> jf.sendPlaystate("PlayPause")
            RemoteKey.STOP -> jf.sendPlaystate("Stop")
            RemoteKey.FAST_FORWARD -> jf.sendPlaystate("FastForward")
            RemoteKey.DEVICE_SETTINGS -> jf.sendGeneralCommand("GoToSettings")
            RemoteKey.CH_UP, RemoteKey.CH_DOWN,
            RemoteKey.RED, RemoteKey.GREEN, RemoteKey.YELLOW, RemoteKey.BLUE,
            RemoteKey.CAPTIONS, RemoteKey.AUDIO_TRACK, RemoteKey.GUIDE,
            RemoteKey.AMBIENT, RemoteKey.INSTANT_REPLAY, RemoteKey.FIND_REMOTE,
            RemoteKey.SEARCH -> CommandResult.Success
        }
    }

    override fun sendText(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
        text: String,
    ): CommandResult = clientFor(context, prefs, target).sendText(text)

    /** Lists currently active remote-controllable Jellyfin player sessions. */
    override fun listInputs(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
    ): Pair<List<DeviceInputSource>, String?> {
        val jf = clientFor(context, prefs, target)
        val (sessions, res) = jf.listControllableSessions()
        if (res is CommandResult.NeedsPairing) return emptyList<DeviceInputSource>() to "Jellyfin login expired — update credentials in Device Details"
        if (res is CommandResult.Error) return emptyList<DeviceInputSource>() to res.message
        if (sessions.isEmpty()) return emptyList<DeviceInputSource>() to "No active Jellyfin players open on your network"
        val sources = sessions.map { s ->
            val label = if (s.nowPlayingTitle != null) "${s.displayLabel} · ${s.nowPlayingTitle}" else s.displayLabel
            DeviceInputSource(id = s.id, label = label)
        }
        return sources to null
    }

    /** Switches which Jellyfin player session this remote controls. */
    override fun switchInput(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
        inputId: String,
    ): CommandResult {
        val jf = clientFor(context, prefs, target)
        val (sessions, res) = jf.listControllableSessions()
        if (res !is CommandResult.Success) return res
        val chosen = sessions.firstOrNull { it.id == inputId }
            ?: return CommandResult.Error("Selected Jellyfin player is no longer active")
        val existing = JellyfinProto.decodeAuth(target.clientKey)
        val updated = JellyfinProto.encodeAuth(
            existing.copy(sessionId = chosen.id, clientLabel = chosen.displayLabel),
        )
        if (target.id == TvStore.activeId(prefs)) {
            prefs.edit().putString(AppPrefs.KEY_CLIENT_KEY, updated).apply()
            TvStore.syncFromLive(prefs)
        } else {
            TvStore.updateClientKey(prefs, target.id, updated)
        }
        JellyfinClient.clearSessionCache(target.ip)
        return CommandResult.Success
    }

    override fun setVolume(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
        level: Int,
    ): CommandResult = clientFor(context, prefs, target).setVolume(level)

    override fun getVolumeState(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
    ): com.nic.lgpower.devices.VolumeSnapshot? {
        val session = clientFor(context, prefs, target).getActiveSessionState() ?: return null
        val vol = session.volumeLevel ?: return null
        return com.nic.lgpower.devices.VolumeSnapshot(vol.coerceIn(0, 100), session.isMuted == true)
    }

    override fun loadShortcuts(
        context: Context,
        target: TvStore.Tv,
    ): List<com.nic.lgpower.core.DeviceApp> =
        JellyfinClient(context, pinnedTarget = target).loadShortcuts(target.id)

    override fun listApps(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
    ): Pair<List<com.nic.lgpower.core.DeviceApp>, String?> =
        clientFor(context, prefs, target).listShortcutOptions()

    override fun probeStatus(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
        forceReconnect: Boolean,
    ): RemoteDriver.ProbeStatus {
        val (sessions, res) = JellyfinClient(context, pinnedTarget = target).listControllableSessions()
        return when {
            res is CommandResult.Success && sessions.isNotEmpty() -> RemoteDriver.ProbeStatus.Connected
            res is CommandResult.NeedsPairing ->
                RemoteDriver.ProbeStatus.NeedsPairing(RemoteDriver.ProbeReason.CHECK_JELLYFIN_LOGIN)
            else ->
                RemoteDriver.ProbeStatus.Disconnected(RemoteDriver.ProbeReason.NO_JELLYFIN_PLAYER)
        }
    }

    override fun pollLiveState(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
    ): com.nic.lgpower.devices.LiveDeviceSnapshot {
        val jf = clientFor(context, prefs, target)
        val (sessions, res) = jf.listControllableSessions()
        return when (res) {
            is CommandResult.Success -> {
                val active = jf.pickActiveSession(sessions)
                val vol = active?.volumeLevel?.let { v ->
                    com.nic.lgpower.devices.VolumeSnapshot(v.coerceIn(0, 100), active.isMuted == true)
                }
                com.nic.lgpower.devices.LiveDeviceSnapshot(
                    status = if (sessions.isNotEmpty()) RemoteDriver.ProbeStatus.Connected
                    else RemoteDriver.ProbeStatus.Disconnected(RemoteDriver.ProbeReason.NO_JELLYFIN_PLAYER),
                    volume = vol,
                    nowPlaying = active?.nowPlaying,
                    tracksNowPlaying = true,
                    nextPollDelayMs = 3_500L,
                )
            }
            is CommandResult.NeedsPairing -> com.nic.lgpower.devices.LiveDeviceSnapshot(
                status = RemoteDriver.ProbeStatus.NeedsPairing(RemoteDriver.ProbeReason.CHECK_JELLYFIN_LOGIN),
                nowPlaying = null,
                tracksNowPlaying = true,
                nextPollDelayMs = 3_500L,
            )
            else -> com.nic.lgpower.devices.LiveDeviceSnapshot(
                status = RemoteDriver.ProbeStatus.Disconnected(),
                nowPlaying = null,
                tracksNowPlaying = true,
                nextPollDelayMs = 3_500L,
            )
        }
    }

    override fun probePorts(target: TvStore.Tv): IntArray {
        val port = JellyfinProto.parseEndpoint(target.ip)?.port ?: JellyfinProto.DEFAULT_PORT
        return intArrayOf(port)
    }
}
