package com.nic.lgpower.devices.plex

import android.content.Context
import android.content.SharedPreferences
import com.nic.lgpower.core.CommandResult
import com.nic.lgpower.core.TvStore
import com.nic.lgpower.devices.ActionOutcome
import com.nic.lgpower.devices.RemoteAction
import com.nic.lgpower.devices.RemoteDriver
import com.nic.lgpower.devices.RemoteKey

/**
 * [RemoteDriver] implementation for Plex clients via the local Plex Companion HTTP API (port 32500).
 */
object PlexDriver : RemoteDriver {

    override val supportedTypes: Set<String> = setOf(TvStore.TYPE_PLEX)

    private fun clientFor(context: Context, prefs: SharedPreferences, target: TvStore.Tv): PlexClient =
        if (target.id == TvStore.activeId(prefs)) PlexClient(context) else PlexClient(context, pinnedTarget = target)

    override fun executeAction(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
        action: RemoteAction,
        deadlineMs: Long,
    ): ActionOutcome {
        val plex = clientFor(context, prefs, target)
        val res = when (action) {
            RemoteAction.MUTE -> plex.toggleMute()
            RemoteAction.VOL_UP -> plex.stepVolume(up = true)
            RemoteAction.VOL_DOWN -> plex.stepVolume(up = false)
            RemoteAction.PREV_TRACK -> plex.sendPlayback("skipPrevious")
            RemoteAction.REWIND -> plex.sendPlayback("stepBack")
            RemoteAction.PLAY_PAUSE -> plex.playPause()
            RemoteAction.STOP -> plex.sendPlayback("stop")
            RemoteAction.FAST_FORWARD -> plex.sendPlayback("stepForward")
            RemoteAction.NEXT_TRACK -> plex.sendPlayback("skipNext")
            RemoteAction.OK -> plex.sendNavigation("select")
            RemoteAction.BACK -> plex.sendNavigation("back")
            RemoteAction.HOME -> plex.sendNavigation("home")
            RemoteAction.MENU -> plex.sendNavigation("contextMenu")
            RemoteAction.UP -> plex.sendNavigation("moveUp")
            RemoteAction.DOWN -> plex.sendNavigation("moveDown")
            RemoteAction.LEFT -> plex.sendNavigation("moveLeft")
            RemoteAction.RIGHT -> plex.sendNavigation("moveRight")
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
            RemoteAction.DEVICE_SETTINGS,
            RemoteAction.OPEN_PAD,
            RemoteAction.KEYBOARD,
            RemoteAction.KEY_SHORTCUTS,
            RemoteAction.APP_SHORTCUTS -> CommandResult.Success
        }
        return when (res) {
            is CommandResult.Success -> ActionOutcome(true, target.name)
            is CommandResult.NeedsPairing -> ActionOutcome(false, target.name, "Plex player rejected request")
            is CommandResult.Error -> ActionOutcome(false, target.name, res.message)
        }
    }

    override fun sendRemoteKey(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
        key: RemoteKey,
    ): CommandResult {
        val plex = clientFor(context, prefs, target)
        return when (key) {
            RemoteKey.UP -> plex.sendNavigation("moveUp")
            RemoteKey.DOWN -> plex.sendNavigation("moveDown")
            RemoteKey.LEFT -> plex.sendNavigation("moveLeft")
            RemoteKey.RIGHT -> plex.sendNavigation("moveRight")
            RemoteKey.OK -> plex.sendNavigation("select")
            RemoteKey.HOME, RemoteKey.BACK_LONG -> plex.sendNavigation("home")
            RemoteKey.BACK, RemoteKey.EXIT -> plex.sendNavigation("back")
            RemoteKey.MENU, RemoteKey.MENU_LONG -> plex.sendNavigation("contextMenu")
            RemoteKey.OSD, RemoteKey.INFO -> plex.sendNavigation("toggleOSD")
            RemoteKey.VOL_UP -> plex.stepVolume(up = true)
            RemoteKey.VOL_DOWN -> plex.stepVolume(up = false)
            RemoteKey.MUTE -> plex.toggleMute()
            RemoteKey.REWIND -> plex.sendPlayback("stepBack")
            RemoteKey.PLAY -> plex.sendPlayback("play")
            RemoteKey.PAUSE -> plex.sendPlayback("pause")
            RemoteKey.PLAY_PAUSE -> plex.playPause()
            RemoteKey.STOP -> plex.sendPlayback("stop")
            RemoteKey.FAST_FORWARD -> plex.sendPlayback("stepForward")
            RemoteKey.CH_UP, RemoteKey.CH_DOWN,
            RemoteKey.RED, RemoteKey.GREEN, RemoteKey.YELLOW, RemoteKey.BLUE,
            RemoteKey.CAPTIONS, RemoteKey.AUDIO_TRACK, RemoteKey.GUIDE,
            RemoteKey.AMBIENT, RemoteKey.INSTANT_REPLAY, RemoteKey.FIND_REMOTE,
            RemoteKey.SEARCH, RemoteKey.DEVICE_SETTINGS -> CommandResult.Success
        }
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
        val st = clientFor(context, prefs, target).pollTimeline() ?: return null
        val vol = st.volume ?: return null
        return com.nic.lgpower.devices.VolumeSnapshot(vol, st.muted == true || vol == 0)
    }

    override fun loadShortcuts(
        context: Context,
        target: TvStore.Tv,
    ): List<com.nic.lgpower.core.DeviceApp> =
        PlexClient(context, pinnedTarget = target).loadShortcuts(target.id)

    override fun listApps(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
    ): Pair<List<com.nic.lgpower.core.DeviceApp>, String?> =
        clientFor(context, prefs, target).listShortcutOptions(target.id)

    override fun probeStatus(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
        forceReconnect: Boolean,
    ): RemoteDriver.ProbeStatus {
        val ok = PlexClient(context, pinnedTarget = target).pollTimeline() != null
        return if (ok) RemoteDriver.ProbeStatus.Connected
        else RemoteDriver.ProbeStatus.Disconnected(RemoteDriver.ProbeReason.OPEN_PLEX_PLAYER)
    }

    override fun pollLiveState(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
    ): com.nic.lgpower.devices.LiveDeviceSnapshot {
        val plex = clientFor(context, prefs, target)
        val state = plex.pollTimeline()
        return if (state != null) {
            val vol = state.volume?.let { v ->
                com.nic.lgpower.devices.VolumeSnapshot(v, state.muted == true || v == 0)
            }
            com.nic.lgpower.devices.LiveDeviceSnapshot(
                status = RemoteDriver.ProbeStatus.Connected,
                volume = vol,
                nowPlaying = plex.buildNowPlaying(target.id, state),
                tracksNowPlaying = true,
                nextPollDelayMs = 3_500L,
            )
        } else {
            com.nic.lgpower.devices.LiveDeviceSnapshot(
                status = RemoteDriver.ProbeStatus.Disconnected(RemoteDriver.ProbeReason.OPEN_PLEX_PLAYER),
                nowPlaying = null,
                tracksNowPlaying = true,
                nextPollDelayMs = 3_500L,
            )
        }
    }

    override fun probePorts(target: TvStore.Tv): IntArray {
        val port = PlexProto.parseEndpoint(target.ip)?.port ?: PlexProto.DEFAULT_PORT
        return intArrayOf(port)
    }
}
