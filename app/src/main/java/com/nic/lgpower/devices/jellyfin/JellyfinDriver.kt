package com.nic.lgpower.devices.jellyfin

import android.content.Context
import android.content.SharedPreferences
import com.nic.lgpower.core.AppPrefs
import com.nic.lgpower.core.CommandResult
import com.nic.lgpower.core.DeviceInputSource
import com.nic.lgpower.core.TvStore
import com.nic.lgpower.devices.RemoteDriver
import com.nic.lgpower.devices.RemoteKey
import com.nic.lgpower.quickaccess.QuickAccessPrefs
import com.nic.lgpower.quickaccess.QuickActionExecutor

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
        action: QuickAccessPrefs.MiniAction,
        deadlineMs: Long,
    ): QuickActionExecutor.ActionOutcome {
        val jf = clientFor(context, prefs, target)
        val res = when (action) {
            QuickAccessPrefs.MiniAction.MUTE -> jf.sendGeneralCommand("ToggleMute")
            QuickAccessPrefs.MiniAction.VOL_UP -> jf.sendGeneralCommand("VolumeUp")
            QuickAccessPrefs.MiniAction.VOL_DOWN -> jf.sendGeneralCommand("VolumeDown")
            QuickAccessPrefs.MiniAction.PREV_TRACK -> jf.sendPlaystate("PreviousTrack")
            QuickAccessPrefs.MiniAction.REWIND -> jf.sendPlaystate("Rewind")
            QuickAccessPrefs.MiniAction.PLAY_PAUSE -> jf.sendPlaystate("PlayPause")
            QuickAccessPrefs.MiniAction.STOP -> jf.sendPlaystate("Stop")
            QuickAccessPrefs.MiniAction.FAST_FORWARD -> jf.sendPlaystate("FastForward")
            QuickAccessPrefs.MiniAction.NEXT_TRACK -> jf.sendPlaystate("NextTrack")
            QuickAccessPrefs.MiniAction.OK -> jf.sendGeneralCommand("Select")
            QuickAccessPrefs.MiniAction.BACK -> jf.sendGeneralCommand("Back")
            QuickAccessPrefs.MiniAction.HOME -> jf.sendGeneralCommand("GoHome")
            QuickAccessPrefs.MiniAction.MENU -> jf.sendGeneralCommand("ToggleContextMenu")
            QuickAccessPrefs.MiniAction.UP -> jf.sendGeneralCommand("MoveUp")
            QuickAccessPrefs.MiniAction.DOWN -> jf.sendGeneralCommand("MoveDown")
            QuickAccessPrefs.MiniAction.LEFT -> jf.sendGeneralCommand("MoveLeft")
            QuickAccessPrefs.MiniAction.RIGHT -> jf.sendGeneralCommand("MoveRight")
            QuickAccessPrefs.MiniAction.DEVICE_SETTINGS -> jf.sendGeneralCommand("GoToSettings")
            QuickAccessPrefs.MiniAction.POWER,
            QuickAccessPrefs.MiniAction.CH_DOWN,
            QuickAccessPrefs.MiniAction.CH_UP,
            QuickAccessPrefs.MiniAction.INPUT,
            QuickAccessPrefs.MiniAction.CAPTIONS,
            QuickAccessPrefs.MiniAction.AMBIENT,
            QuickAccessPrefs.MiniAction.TV_GUIDE,
            QuickAccessPrefs.MiniAction.INSTANT_REPLAY,
            QuickAccessPrefs.MiniAction.FIND_REMOTE,
            QuickAccessPrefs.MiniAction.SEARCH,
            QuickAccessPrefs.MiniAction.OPEN_PAD,
            QuickAccessPrefs.MiniAction.KEYBOARD,
            QuickAccessPrefs.MiniAction.KEY_SHORTCUTS,
            QuickAccessPrefs.MiniAction.APP_SHORTCUTS -> CommandResult.Success
        }
        return when (res) {
            is CommandResult.Success -> QuickActionExecutor.ActionOutcome(true, target.name)
            is CommandResult.NeedsPairing -> QuickActionExecutor.ActionOutcome(false, target.name, "Check Jellyfin login or API key")
            is CommandResult.Error -> QuickActionExecutor.ActionOutcome(false, target.name, res.message)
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
                RemoteDriver.ProbeStatus.NeedsPairing(com.nic.lgpower.R.string.quickpad_check_jellyfin_login)
            else ->
                RemoteDriver.ProbeStatus.Disconnected(com.nic.lgpower.R.string.quickpad_no_jellyfin_player)
        }
    }

    override fun probePorts(target: TvStore.Tv): IntArray {
        val port = JellyfinProto.parseEndpoint(target.ip)?.port ?: JellyfinProto.DEFAULT_PORT
        return intArrayOf(port)
    }
}
