package com.nic.lgpower.devices.kodi

import android.content.Context
import android.content.SharedPreferences
import com.nic.lgpower.core.CommandResult
import com.nic.lgpower.core.DeviceApp
import com.nic.lgpower.core.TvStore
import com.nic.lgpower.devices.RemoteDriver
import com.nic.lgpower.devices.RemoteKey
import com.nic.lgpower.quickaccess.QuickAccessPrefs
import com.nic.lgpower.quickaccess.QuickActionExecutor

/**
 * [RemoteDriver] implementation for Kodi Media Center (JSON-RPC 2.0 over HTTP).
 */
object KodiDriver : RemoteDriver {

    override val supportedTypes: Set<String> = setOf(TvStore.TYPE_KODI)

    private fun clientFor(context: Context, prefs: SharedPreferences, target: TvStore.Tv): KodiClient =
        if (target.id == TvStore.activeId(prefs)) KodiClient(context) else KodiClient(context, pinnedTarget = target)

    override fun executeAction(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
        action: QuickAccessPrefs.MiniAction,
        deadlineMs: Long,
    ): QuickActionExecutor.ActionOutcome {
        val kodi = clientFor(context, prefs, target)
        val res = when (action) {
            QuickAccessPrefs.MiniAction.MUTE -> kodi.toggleMute()
            QuickAccessPrefs.MiniAction.VOL_UP -> kodi.stepVolume(up = true)
            QuickAccessPrefs.MiniAction.VOL_DOWN -> kodi.stepVolume(up = false)
            QuickAccessPrefs.MiniAction.PREV_TRACK -> kodi.skipTrack(next = false)
            QuickAccessPrefs.MiniAction.REWIND -> kodi.seekStep(forward = false)
            QuickAccessPrefs.MiniAction.PLAY_PAUSE -> kodi.playPause()
            QuickAccessPrefs.MiniAction.STOP -> kodi.stop()
            QuickAccessPrefs.MiniAction.FAST_FORWARD -> kodi.seekStep(forward = true)
            QuickAccessPrefs.MiniAction.NEXT_TRACK -> kodi.skipTrack(next = true)
            QuickAccessPrefs.MiniAction.OK -> kodi.sendInput("Select")
            QuickAccessPrefs.MiniAction.BACK -> kodi.sendInput("Back")
            QuickAccessPrefs.MiniAction.HOME -> kodi.sendInput("Home")
            QuickAccessPrefs.MiniAction.MENU -> kodi.sendInput("ContextMenu")
            QuickAccessPrefs.MiniAction.UP -> kodi.sendInput("Up")
            QuickAccessPrefs.MiniAction.DOWN -> kodi.sendInput("Down")
            QuickAccessPrefs.MiniAction.LEFT -> kodi.sendInput("Left")
            QuickAccessPrefs.MiniAction.RIGHT -> kodi.sendInput("Right")
            QuickAccessPrefs.MiniAction.CAPTIONS -> kodi.cycleSubtitles()
            QuickAccessPrefs.MiniAction.POWER,
            QuickAccessPrefs.MiniAction.CH_DOWN,
            QuickAccessPrefs.MiniAction.CH_UP,
            QuickAccessPrefs.MiniAction.INPUT,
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
            is CommandResult.NeedsPairing -> QuickActionExecutor.ActionOutcome(false, target.name, "Check Kodi web server credentials")
            is CommandResult.Error -> QuickActionExecutor.ActionOutcome(false, target.name, res.message)
        }
    }

    override fun sendRemoteKey(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
        key: RemoteKey,
    ): CommandResult {
        val kodi = clientFor(context, prefs, target)
        return when (key) {
            RemoteKey.UP -> kodi.sendInput("Up")
            RemoteKey.DOWN -> kodi.sendInput("Down")
            RemoteKey.LEFT -> kodi.sendInput("Left")
            RemoteKey.RIGHT -> kodi.sendInput("Right")
            RemoteKey.OK -> kodi.sendInput("Select")
            RemoteKey.HOME, RemoteKey.BACK_LONG -> kodi.sendInput("Home")
            RemoteKey.BACK -> kodi.sendInput("Back")
            RemoteKey.MENU -> kodi.sendInput("ContextMenu")
            RemoteKey.MENU_LONG, RemoteKey.INFO -> kodi.sendInput("Info")
            RemoteKey.OSD -> kodi.sendInput("ShowOSD")
            RemoteKey.VOL_UP -> kodi.stepVolume(up = true)
            RemoteKey.VOL_DOWN -> kodi.stepVolume(up = false)
            RemoteKey.MUTE -> kodi.toggleMute()
            RemoteKey.REWIND -> kodi.seekStep(forward = false)
            RemoteKey.PLAY, RemoteKey.PAUSE, RemoteKey.PLAY_PAUSE -> kodi.playPause()
            RemoteKey.STOP -> kodi.stop()
            RemoteKey.FAST_FORWARD -> kodi.seekStep(forward = true)
            RemoteKey.CAPTIONS -> kodi.cycleSubtitles()
            RemoteKey.AUDIO_TRACK -> kodi.cycleAudioTrack()
            RemoteKey.EXIT -> kodi.sendInput("Back")
            RemoteKey.CH_UP, RemoteKey.CH_DOWN,
            RemoteKey.RED, RemoteKey.GREEN, RemoteKey.YELLOW, RemoteKey.BLUE,
            RemoteKey.GUIDE, RemoteKey.AMBIENT, RemoteKey.INSTANT_REPLAY,
            RemoteKey.FIND_REMOTE, RemoteKey.SEARCH, RemoteKey.DEVICE_SETTINGS -> CommandResult.Success
        }
    }

    override fun sendText(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
        text: String,
    ): CommandResult = clientFor(context, prefs, target).sendText(text)

    override fun listApps(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
    ): Pair<List<DeviceApp>, String?> = clientFor(context, prefs, target).listAddons()

    override fun launchApp(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
        appId: String,
        appTitle: String,
    ): QuickActionExecutor.ActionOutcome {
        val label = appTitle.ifBlank { appId }
        val res = clientFor(context, prefs, target).launchAddon(appId)
        val err = when (res) {
            CommandResult.Success -> null
            CommandResult.NeedsPairing -> "Check Kodi web server credentials"
            is CommandResult.Error -> res.message.ifBlank { "Could not open $label" }
        }
        return QuickActionExecutor.ActionOutcome(err == null, target.name, err)
    }

    override fun loadShortcuts(context: Context, target: TvStore.Tv): List<DeviceApp> =
        KodiClient(context, pinnedTarget = target).loadShortcuts(target.id)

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
    ): RemoteDriver.ProbeStatus = when (KodiClient(context, pinnedTarget = target).ping()) {
        is CommandResult.Success -> RemoteDriver.ProbeStatus.Connected
        is CommandResult.NeedsPairing ->
            RemoteDriver.ProbeStatus.NeedsPairing(com.nic.lgpower.R.string.quickpad_check_kodi_login)
        else -> RemoteDriver.ProbeStatus.Disconnected()
    }

    override fun probePorts(target: TvStore.Tv): IntArray {
        val port = KodiProto.parseEndpoint(target.ip)?.port ?: KodiProto.DEFAULT_PORT
        return intArrayOf(port)
    }
}
