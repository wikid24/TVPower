package com.nic.lgpower.devices.plex

import android.content.Context
import android.content.SharedPreferences
import com.nic.lgpower.core.CommandResult
import com.nic.lgpower.core.TvStore
import com.nic.lgpower.devices.RemoteDriver
import com.nic.lgpower.devices.RemoteKey
import com.nic.lgpower.quickaccess.QuickAccessPrefs
import com.nic.lgpower.quickaccess.QuickActionExecutor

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
        action: QuickAccessPrefs.MiniAction,
        deadlineMs: Long,
    ): QuickActionExecutor.ActionOutcome {
        val plex = clientFor(context, prefs, target)
        val res = when (action) {
            QuickAccessPrefs.MiniAction.MUTE -> plex.toggleMute()
            QuickAccessPrefs.MiniAction.VOL_UP -> plex.stepVolume(up = true)
            QuickAccessPrefs.MiniAction.VOL_DOWN -> plex.stepVolume(up = false)
            QuickAccessPrefs.MiniAction.PREV_TRACK -> plex.sendPlayback("skipPrevious")
            QuickAccessPrefs.MiniAction.REWIND -> plex.sendPlayback("stepBack")
            QuickAccessPrefs.MiniAction.PLAY_PAUSE -> plex.playPause()
            QuickAccessPrefs.MiniAction.STOP -> plex.sendPlayback("stop")
            QuickAccessPrefs.MiniAction.FAST_FORWARD -> plex.sendPlayback("stepForward")
            QuickAccessPrefs.MiniAction.NEXT_TRACK -> plex.sendPlayback("skipNext")
            QuickAccessPrefs.MiniAction.OK -> plex.sendNavigation("select")
            QuickAccessPrefs.MiniAction.BACK -> plex.sendNavigation("back")
            QuickAccessPrefs.MiniAction.HOME -> plex.sendNavigation("home")
            QuickAccessPrefs.MiniAction.MENU -> plex.sendNavigation("contextMenu")
            QuickAccessPrefs.MiniAction.UP -> plex.sendNavigation("moveUp")
            QuickAccessPrefs.MiniAction.DOWN -> plex.sendNavigation("moveDown")
            QuickAccessPrefs.MiniAction.LEFT -> plex.sendNavigation("moveLeft")
            QuickAccessPrefs.MiniAction.RIGHT -> plex.sendNavigation("moveRight")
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
            QuickAccessPrefs.MiniAction.DEVICE_SETTINGS,
            QuickAccessPrefs.MiniAction.OPEN_PAD,
            QuickAccessPrefs.MiniAction.KEYBOARD,
            QuickAccessPrefs.MiniAction.KEY_SHORTCUTS,
            QuickAccessPrefs.MiniAction.APP_SHORTCUTS -> CommandResult.Success
        }
        return when (res) {
            is CommandResult.Success -> QuickActionExecutor.ActionOutcome(true, target.name)
            is CommandResult.NeedsPairing -> QuickActionExecutor.ActionOutcome(false, target.name, "Plex player rejected request")
            is CommandResult.Error -> QuickActionExecutor.ActionOutcome(false, target.name, res.message)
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

    override fun probeStatus(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
        forceReconnect: Boolean,
    ): RemoteDriver.ProbeStatus {
        val ok = PlexClient(context, pinnedTarget = target).pollTimeline() != null
        return if (ok) RemoteDriver.ProbeStatus.Connected
        else RemoteDriver.ProbeStatus.Disconnected(com.nic.lgpower.R.string.quickpad_open_plex_player)
    }

    override fun probePorts(target: TvStore.Tv): IntArray {
        val port = PlexProto.parseEndpoint(target.ip)?.port ?: PlexProto.DEFAULT_PORT
        return intArrayOf(port)
    }
}
