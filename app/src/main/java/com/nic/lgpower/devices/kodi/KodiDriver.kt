package com.nic.lgpower.devices.kodi

import android.content.Context
import android.content.SharedPreferences
import com.nic.lgpower.core.CommandResult
import com.nic.lgpower.core.DeviceApp
import com.nic.lgpower.core.TvStore
import com.nic.lgpower.devices.ActionOutcome
import com.nic.lgpower.devices.RemoteAction
import com.nic.lgpower.devices.RemoteDriver
import com.nic.lgpower.devices.RemoteKey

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
        action: RemoteAction,
        deadlineMs: Long,
    ): ActionOutcome {
        val kodi = clientFor(context, prefs, target)
        val res = when (action) {
            RemoteAction.MUTE -> kodi.toggleMute()
            RemoteAction.VOL_UP -> kodi.stepVolume(up = true)
            RemoteAction.VOL_DOWN -> kodi.stepVolume(up = false)
            RemoteAction.PREV_TRACK -> kodi.skipTrack(next = false)
            RemoteAction.REWIND -> kodi.seekStep(forward = false)
            RemoteAction.PLAY_PAUSE -> kodi.playPause()
            RemoteAction.STOP -> kodi.stop()
            RemoteAction.FAST_FORWARD -> kodi.seekStep(forward = true)
            RemoteAction.NEXT_TRACK -> kodi.skipTrack(next = true)
            RemoteAction.OK -> kodi.sendOk()
            RemoteAction.BACK -> kodi.sendKeyButton("backspace", "Back")
            RemoteAction.HOME -> kodi.sendInput("Home")
            RemoteAction.MENU -> kodi.sendInput("ContextMenu")
            RemoteAction.UP -> kodi.sendKeyButton("up", "Up")
            RemoteAction.DOWN -> kodi.sendKeyButton("down", "Down")
            RemoteAction.LEFT -> kodi.sendKeyButton("left", "Left")
            RemoteAction.RIGHT -> kodi.sendKeyButton("right", "Right")
            RemoteAction.CAPTIONS -> kodi.cycleSubtitles()
            RemoteAction.POWER,
            RemoteAction.CH_DOWN,
            RemoteAction.CH_UP,
            RemoteAction.INPUT,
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
            is CommandResult.NeedsPairing -> ActionOutcome(false, target.name, "Check Kodi web server credentials")
            is CommandResult.Error -> ActionOutcome(false, target.name, res.message)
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
            RemoteKey.UP -> kodi.sendKeyButton("up", "Up")
            RemoteKey.DOWN -> kodi.sendKeyButton("down", "Down")
            RemoteKey.LEFT -> kodi.sendKeyButton("left", "Left")
            RemoteKey.RIGHT -> kodi.sendKeyButton("right", "Right")
            RemoteKey.OK -> kodi.sendOk()
            RemoteKey.HOME, RemoteKey.BACK_LONG -> kodi.sendInput("Home")
            RemoteKey.BACK -> kodi.sendKeyButton("backspace", "Back")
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
            RemoteKey.EXIT -> kodi.sendKeyButton("backspace", "Back")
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
    ): ActionOutcome {
        val label = appTitle.ifBlank { appId }
        val res = clientFor(context, prefs, target).launchAddon(appId)
        val err = when (res) {
            CommandResult.Success -> null
            CommandResult.NeedsPairing -> "Check Kodi web server credentials"
            is CommandResult.Error -> res.message.ifBlank { "Could not open $label" }
        }
        return ActionOutcome(err == null, target.name, err)
    }

    override fun loadShortcuts(context: Context, target: TvStore.Tv): List<DeviceApp> =
        KodiClient(context, pinnedTarget = target).loadShortcuts(target.id)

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
    ): com.nic.lgpower.devices.VolumeSnapshot? =
        clientFor(context, prefs, target).getAudioState()?.let {
            com.nic.lgpower.devices.VolumeSnapshot(it.volume, it.muted)
        }

    override fun probeStatus(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
        forceReconnect: Boolean,
    ): RemoteDriver.ProbeStatus = when (KodiClient(context, pinnedTarget = target).ping()) {
        is CommandResult.Success -> RemoteDriver.ProbeStatus.Connected
        is CommandResult.NeedsPairing ->
            RemoteDriver.ProbeStatus.NeedsPairing(RemoteDriver.ProbeReason.CHECK_KODI_LOGIN)
        else -> RemoteDriver.ProbeStatus.Disconnected()
    }

    override fun pollLiveState(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
    ): com.nic.lgpower.devices.LiveDeviceSnapshot {
        val snap = clientFor(context, prefs, target).pollStatusAndNowPlaying()
        return when (snap.result) {
            is CommandResult.Success -> com.nic.lgpower.devices.LiveDeviceSnapshot(
                status = RemoteDriver.ProbeStatus.Connected,
                volume = snap.audio?.let { com.nic.lgpower.devices.VolumeSnapshot(it.volume, it.muted) },
                nowPlaying = snap.nowPlaying,
                tracksNowPlaying = true,
                // Poll every 4s while playing (local 1s ticker handles smooth scrub updates)
                // and back off to 6s while connected & idle to save Wi-Fi radio power.
                nextPollDelayMs = if (snap.nowPlaying != null) 4_000L else 6_000L,
            )
            is CommandResult.NeedsPairing -> com.nic.lgpower.devices.LiveDeviceSnapshot(
                status = RemoteDriver.ProbeStatus.NeedsPairing(RemoteDriver.ProbeReason.CHECK_KODI_LOGIN),
                nowPlaying = null,
                tracksNowPlaying = true,
                nextPollDelayMs = 5_000L,
            )
            else -> com.nic.lgpower.devices.LiveDeviceSnapshot(
                status = RemoteDriver.ProbeStatus.Disconnected(),
                nowPlaying = null,
                tracksNowPlaying = true,
                nextPollDelayMs = 5_000L,
            )
        }
    }

    override fun probePorts(target: TvStore.Tv): IntArray {
        val port = KodiProto.parseEndpoint(target.ip)?.port ?: KodiProto.DEFAULT_PORT
        return intArrayOf(port)
    }
}
