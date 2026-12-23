package com.nic.lgpower.devices.firetv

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
 * [RemoteDriver] implementation for Amazon Fire TV / Fire TV Stick (ADB over TCP port 5555).
 */
object FireTvDriver : RemoteDriver {

    override val supportedTypes: Set<String> = setOf(TvStore.TYPE_FIRE_TV)

    private fun clientFor(context: Context, prefs: SharedPreferences, target: TvStore.Tv): FireTvClient =
        if (target.id == TvStore.activeId(prefs)) FireTvClient(context) else FireTvClient(context, pinnedTarget = target)

    override fun executeAction(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
        action: QuickAccessPrefs.MiniAction,
        deadlineMs: Long,
    ): QuickActionExecutor.ActionOutcome {
        val fire = clientFor(context, prefs, target)
        val res = when (action) {
            QuickAccessPrefs.MiniAction.POWER -> fire.pressPower()
            QuickAccessPrefs.MiniAction.MUTE -> fire.sendKey(FireTvProto.KEYCODE_VOLUME_MUTE)
            QuickAccessPrefs.MiniAction.VOL_UP -> fire.sendKey(FireTvProto.KEYCODE_VOLUME_UP)
            QuickAccessPrefs.MiniAction.VOL_DOWN -> fire.sendKey(FireTvProto.KEYCODE_VOLUME_DOWN)
            QuickAccessPrefs.MiniAction.PREV_TRACK,
            QuickAccessPrefs.MiniAction.REWIND -> fire.sendKey(FireTvProto.KEYCODE_MEDIA_REWIND)
            QuickAccessPrefs.MiniAction.PLAY_PAUSE -> fire.sendKey(FireTvProto.KEYCODE_MEDIA_PLAY_PAUSE)
            QuickAccessPrefs.MiniAction.STOP -> fire.sendKey(FireTvProto.KEYCODE_MEDIA_STOP)
            QuickAccessPrefs.MiniAction.NEXT_TRACK,
            QuickAccessPrefs.MiniAction.FAST_FORWARD -> fire.sendKey(FireTvProto.KEYCODE_MEDIA_FAST_FORWARD)
            QuickAccessPrefs.MiniAction.OK -> fire.sendKey(FireTvProto.KEYCODE_DPAD_CENTER)
            QuickAccessPrefs.MiniAction.BACK -> fire.sendKey(FireTvProto.KEYCODE_BACK)
            QuickAccessPrefs.MiniAction.HOME -> fire.sendKey(FireTvProto.KEYCODE_HOME)
            QuickAccessPrefs.MiniAction.MENU -> fire.sendKey(FireTvProto.KEYCODE_MENU)
            QuickAccessPrefs.MiniAction.UP -> fire.sendKey(FireTvProto.KEYCODE_DPAD_UP)
            QuickAccessPrefs.MiniAction.DOWN -> fire.sendKey(FireTvProto.KEYCODE_DPAD_DOWN)
            QuickAccessPrefs.MiniAction.LEFT -> fire.sendKey(FireTvProto.KEYCODE_DPAD_LEFT)
            QuickAccessPrefs.MiniAction.RIGHT -> fire.sendKey(FireTvProto.KEYCODE_DPAD_RIGHT)
            QuickAccessPrefs.MiniAction.SEARCH -> fire.sendKey(FireTvProto.KEYCODE_SEARCH)
            QuickAccessPrefs.MiniAction.DEVICE_SETTINGS -> fire.openSettings()
            QuickAccessPrefs.MiniAction.CH_DOWN,
            QuickAccessPrefs.MiniAction.CH_UP,
            QuickAccessPrefs.MiniAction.INPUT,
            QuickAccessPrefs.MiniAction.CAPTIONS,
            QuickAccessPrefs.MiniAction.AMBIENT,
            QuickAccessPrefs.MiniAction.TV_GUIDE,
            QuickAccessPrefs.MiniAction.INSTANT_REPLAY,
            QuickAccessPrefs.MiniAction.FIND_REMOTE,
            QuickAccessPrefs.MiniAction.OPEN_PAD,
            QuickAccessPrefs.MiniAction.KEYBOARD,
            QuickAccessPrefs.MiniAction.KEY_SHORTCUTS,
            QuickAccessPrefs.MiniAction.APP_SHORTCUTS -> CommandResult.Success
        }
        return when (res) {
            is CommandResult.Success -> QuickActionExecutor.ActionOutcome(true, target.name)
            is CommandResult.NeedsPairing -> QuickActionExecutor.ActionOutcome(false, target.name, "Accept ADB debugging on ${target.name}")
            is CommandResult.Error -> QuickActionExecutor.ActionOutcome(false, target.name, res.message)
        }
    }

    override fun sendRemoteKey(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
        key: RemoteKey,
    ): CommandResult {
        val fire = clientFor(context, prefs, target)
        if (key == RemoteKey.MENU_LONG || key == RemoteKey.DEVICE_SETTINGS) return fire.openSettings()
        val code = when (key) {
            RemoteKey.UP -> FireTvProto.KEYCODE_DPAD_UP
            RemoteKey.DOWN -> FireTvProto.KEYCODE_DPAD_DOWN
            RemoteKey.LEFT -> FireTvProto.KEYCODE_DPAD_LEFT
            RemoteKey.RIGHT -> FireTvProto.KEYCODE_DPAD_RIGHT
            RemoteKey.OK -> FireTvProto.KEYCODE_DPAD_CENTER
            RemoteKey.HOME, RemoteKey.BACK_LONG -> FireTvProto.KEYCODE_HOME
            RemoteKey.BACK, RemoteKey.EXIT -> FireTvProto.KEYCODE_BACK
            RemoteKey.MENU -> FireTvProto.KEYCODE_MENU
            RemoteKey.VOL_UP -> FireTvProto.KEYCODE_VOLUME_UP
            RemoteKey.VOL_DOWN -> FireTvProto.KEYCODE_VOLUME_DOWN
            RemoteKey.MUTE -> FireTvProto.KEYCODE_VOLUME_MUTE
            RemoteKey.REWIND -> FireTvProto.KEYCODE_MEDIA_REWIND
            RemoteKey.PLAY, RemoteKey.PAUSE, RemoteKey.PLAY_PAUSE -> FireTvProto.KEYCODE_MEDIA_PLAY_PAUSE
            RemoteKey.STOP -> FireTvProto.KEYCODE_MEDIA_STOP
            RemoteKey.FAST_FORWARD -> FireTvProto.KEYCODE_MEDIA_FAST_FORWARD
            RemoteKey.SEARCH -> FireTvProto.KEYCODE_SEARCH
            RemoteKey.CH_UP, RemoteKey.CH_DOWN,
            RemoteKey.RED, RemoteKey.GREEN, RemoteKey.YELLOW, RemoteKey.BLUE,
            RemoteKey.CAPTIONS, RemoteKey.INFO, RemoteKey.OSD, RemoteKey.AUDIO_TRACK,
            RemoteKey.GUIDE, RemoteKey.AMBIENT, RemoteKey.INSTANT_REPLAY, RemoteKey.FIND_REMOTE,
            RemoteKey.MENU_LONG, RemoteKey.DEVICE_SETTINGS -> return CommandResult.Success
        }
        return fire.sendKey(code)
    }

    override fun sendText(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
        text: String,
    ): CommandResult = clientFor(context, prefs, target).sendText(text)

    override fun togglePower(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
    ): CommandResult = clientFor(context, prefs, target).pressPower()

    override fun listApps(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
    ): Pair<List<DeviceApp>, String?> = clientFor(context, prefs, target).listApps()

    override fun launchApp(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
        appId: String,
        appTitle: String,
    ): QuickActionExecutor.ActionOutcome {
        val label = appTitle.ifBlank { appId }
        val res = clientFor(context, prefs, target).launchApp(appId)
        val err = when (res) {
            CommandResult.Success -> null
            CommandResult.NeedsPairing -> "Accept ADB debugging on ${target.name}"
            is CommandResult.Error -> res.message.ifBlank { "Could not launch $label" }
        }
        return QuickActionExecutor.ActionOutcome(err == null, target.name, err)
    }

    override fun loadShortcuts(context: Context, target: TvStore.Tv): List<DeviceApp> =
        FireTvClient(context, pinnedTarget = target).loadShortcuts(target.id)

    override fun probeStatus(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
        forceReconnect: Boolean,
    ): RemoteDriver.ProbeStatus {
        if (!forceReconnect && FireTvClient.isConnectedTo(target.ip)) return RemoteDriver.ProbeStatus.Connected
        return when (FireTvClient(context, pinnedTarget = target).probe()) {
            is com.nic.lgpower.devices.androidtv.ShieldAdbClient.ProbeResult.Connected ->
                RemoteDriver.ProbeStatus.Connected
            is com.nic.lgpower.devices.androidtv.ShieldAdbClient.ProbeResult.AuthRejected ->
                RemoteDriver.ProbeStatus.NeedsPairing(com.nic.lgpower.R.string.quickpad_accept_adb_fire_tv)
            else -> RemoteDriver.ProbeStatus.Disconnected()
        }
    }

    override fun disconnectIdle(context: Context) {
        FireTvClient.resetConnection()
    }

    override fun hasLiveSession(context: Context, target: TvStore.Tv): Boolean =
        FireTvClient.isConnectedTo(target.ip)

    override fun probePorts(target: TvStore.Tv): IntArray = intArrayOf(FireTvProto.ADB_PORT)
}
