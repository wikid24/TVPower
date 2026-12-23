package com.nic.lgpower.devices.roku

import android.content.Context
import android.content.SharedPreferences
import com.nic.lgpower.core.CommandResult
import com.nic.lgpower.core.DeviceApp
import com.nic.lgpower.core.TvStore
import com.nic.lgpower.devices.NumpadKey
import com.nic.lgpower.devices.RemoteDriver
import com.nic.lgpower.devices.RemoteKey
import com.nic.lgpower.quickaccess.QuickAccessPrefs
import com.nic.lgpower.quickaccess.QuickActionExecutor

/**
 * [RemoteDriver] implementation for Roku TVs and Roku streaming players (ECP over HTTP 8060).
 */
object RokuDriver : RemoteDriver {

    override val supportedTypes: Set<String> = setOf(TvStore.TYPE_ROKU)

    private fun clientFor(context: Context, prefs: SharedPreferences, target: TvStore.Tv): RokuClient =
        if (target.id == TvStore.activeId(prefs)) RokuClient(context) else RokuClient(context, pinnedTarget = target)

    override fun executeAction(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
        action: QuickAccessPrefs.MiniAction,
        deadlineMs: Long,
    ): QuickActionExecutor.ActionOutcome {
        val roku = clientFor(context, prefs, target)
        val res = when (action) {
            QuickAccessPrefs.MiniAction.POWER -> roku.togglePower()
            QuickAccessPrefs.MiniAction.MUTE -> roku.pressKey(RokuProto.KEY_VOLUME_MUTE)
            QuickAccessPrefs.MiniAction.VOL_UP -> roku.pressKey(RokuProto.KEY_VOLUME_UP)
            QuickAccessPrefs.MiniAction.VOL_DOWN -> roku.pressKey(RokuProto.KEY_VOLUME_DOWN)
            QuickAccessPrefs.MiniAction.CH_UP -> roku.pressKey(RokuProto.KEY_CHANNEL_UP)
            QuickAccessPrefs.MiniAction.CH_DOWN -> roku.pressKey(RokuProto.KEY_CHANNEL_DOWN)
            QuickAccessPrefs.MiniAction.PREV_TRACK,
            QuickAccessPrefs.MiniAction.REWIND -> roku.pressKey(RokuProto.KEY_REV)
            QuickAccessPrefs.MiniAction.PLAY_PAUSE -> roku.pressKey(RokuProto.KEY_PLAY)
            QuickAccessPrefs.MiniAction.NEXT_TRACK,
            QuickAccessPrefs.MiniAction.FAST_FORWARD -> roku.pressKey(RokuProto.KEY_FWD)
            QuickAccessPrefs.MiniAction.OK -> roku.pressKey(RokuProto.KEY_SELECT)
            QuickAccessPrefs.MiniAction.BACK -> roku.pressKey(RokuProto.KEY_BACK)
            QuickAccessPrefs.MiniAction.HOME -> roku.pressKey(RokuProto.KEY_HOME)
            QuickAccessPrefs.MiniAction.MENU -> roku.pressKey(RokuProto.KEY_INFO)
            QuickAccessPrefs.MiniAction.INPUT -> roku.pressKey(RokuProto.KEY_HOME)
            QuickAccessPrefs.MiniAction.UP -> roku.pressKey(RokuProto.KEY_UP)
            QuickAccessPrefs.MiniAction.DOWN -> roku.pressKey(RokuProto.KEY_DOWN)
            QuickAccessPrefs.MiniAction.LEFT -> roku.pressKey(RokuProto.KEY_LEFT)
            QuickAccessPrefs.MiniAction.RIGHT -> roku.pressKey(RokuProto.KEY_RIGHT)
            QuickAccessPrefs.MiniAction.INSTANT_REPLAY -> roku.pressKey(RokuProto.KEY_INSTANT_REPLAY)
            QuickAccessPrefs.MiniAction.FIND_REMOTE -> roku.pressKey(RokuProto.KEY_FIND_REMOTE)
            QuickAccessPrefs.MiniAction.SEARCH -> roku.pressKey(RokuProto.KEY_SEARCH)
            QuickAccessPrefs.MiniAction.STOP,
            QuickAccessPrefs.MiniAction.CAPTIONS,
            QuickAccessPrefs.MiniAction.AMBIENT,
            QuickAccessPrefs.MiniAction.TV_GUIDE,
            QuickAccessPrefs.MiniAction.DEVICE_SETTINGS,
            QuickAccessPrefs.MiniAction.OPEN_PAD,
            QuickAccessPrefs.MiniAction.KEYBOARD,
            QuickAccessPrefs.MiniAction.KEY_SHORTCUTS,
            QuickAccessPrefs.MiniAction.APP_SHORTCUTS -> CommandResult.Success
        }
        return when (res) {
            is CommandResult.Success -> QuickActionExecutor.ActionOutcome(true, target.name)
            is CommandResult.NeedsPairing -> QuickActionExecutor.ActionOutcome(false, target.name, "Enable ECP on ${target.name}")
            is CommandResult.Error -> QuickActionExecutor.ActionOutcome(false, target.name, res.message)
        }
    }

    override fun sendRemoteKey(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
        key: RemoteKey,
    ): CommandResult {
        val code = when (key) {
            RemoteKey.UP -> RokuProto.KEY_UP
            RemoteKey.DOWN -> RokuProto.KEY_DOWN
            RemoteKey.LEFT -> RokuProto.KEY_LEFT
            RemoteKey.RIGHT -> RokuProto.KEY_RIGHT
            RemoteKey.OK -> RokuProto.KEY_SELECT
            RemoteKey.HOME, RemoteKey.BACK_LONG -> RokuProto.KEY_HOME
            RemoteKey.BACK, RemoteKey.EXIT -> RokuProto.KEY_BACK
            RemoteKey.MENU, RemoteKey.INFO -> RokuProto.KEY_INFO
            RemoteKey.MENU_LONG, RemoteKey.INSTANT_REPLAY -> RokuProto.KEY_INSTANT_REPLAY
            RemoteKey.FIND_REMOTE -> RokuProto.KEY_FIND_REMOTE
            RemoteKey.SEARCH -> RokuProto.KEY_SEARCH
            RemoteKey.VOL_UP -> RokuProto.KEY_VOLUME_UP
            RemoteKey.VOL_DOWN -> RokuProto.KEY_VOLUME_DOWN
            RemoteKey.MUTE -> RokuProto.KEY_VOLUME_MUTE
            RemoteKey.CH_UP -> RokuProto.KEY_CHANNEL_UP
            RemoteKey.CH_DOWN -> RokuProto.KEY_CHANNEL_DOWN
            RemoteKey.REWIND -> RokuProto.KEY_REV
            RemoteKey.PLAY, RemoteKey.PAUSE, RemoteKey.PLAY_PAUSE -> RokuProto.KEY_PLAY
            RemoteKey.FAST_FORWARD -> RokuProto.KEY_FWD
            RemoteKey.RED, RemoteKey.GREEN, RemoteKey.YELLOW, RemoteKey.BLUE,
            RemoteKey.STOP, RemoteKey.CAPTIONS, RemoteKey.OSD, RemoteKey.AUDIO_TRACK,
            RemoteKey.GUIDE, RemoteKey.AMBIENT, RemoteKey.DEVICE_SETTINGS -> return CommandResult.Success
        }
        return clientFor(context, prefs, target).pressKey(code)
    }

    override fun sendText(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
        text: String,
    ): CommandResult {
        val roku = clientFor(context, prefs, target)
        val res = roku.sendText(text)
        if (res is CommandResult.Success) roku.pressKey(RokuProto.KEY_ENTER)
        return res
    }

    override fun togglePower(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
    ): CommandResult = clientFor(context, prefs, target).togglePower()

    override fun listInputs(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
    ): Pair<List<com.nic.lgpower.core.DeviceInputSource>, String?> {
        val found = clientFor(context, prefs, target).listInputs()
        val inputs = found.ifEmpty {
            listOf(
                com.nic.lgpower.core.DeviceInputSource("tvinput.hdmi1", "HDMI 1"),
                com.nic.lgpower.core.DeviceInputSource("tvinput.hdmi2", "HDMI 2"),
                com.nic.lgpower.core.DeviceInputSource("tvinput.hdmi3", "HDMI 3"),
                com.nic.lgpower.core.DeviceInputSource("tvinput.hdmi4", "HDMI 4"),
                com.nic.lgpower.core.DeviceInputSource("tvinput.dtv", "Live TV"),
            )
        }
        return inputs to null
    }

    override fun switchInput(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
        inputId: String,
    ): CommandResult =
        if (inputId.isBlank()) CommandResult.Success else clientFor(context, prefs, target).launchApp(inputId)

    override fun listApps(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
    ): Pair<List<DeviceApp>, String?> = clientFor(context, prefs, target).listApps()

    override fun sendDigit(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
        digit: Int,
    ): CommandResult {
        if (digit !in 0..9) return CommandResult.Error("Invalid digit $digit")
        return clientFor(context, prefs, target).pressKey(RokuProto.encodeLiteralKey(('0' + digit)))
    }

    override fun sendNumpadKey(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
        key: NumpadKey,
    ): CommandResult {
        val roku = clientFor(context, prefs, target)
        return when (key) {
            NumpadKey.LIST, NumpadKey.GUIDE, NumpadKey.INFO, NumpadKey.CC -> roku.pressKey(RokuProto.KEY_INFO)
            NumpadKey.DASH -> roku.pressKey(RokuProto.encodeLiteralKey('-'))
            NumpadKey.CH_UP -> roku.pressKey(RokuProto.KEY_CHANNEL_UP)
            NumpadKey.CH_DOWN -> roku.pressKey(RokuProto.KEY_CHANNEL_DOWN)
            NumpadKey.EXIT -> roku.pressKey(RokuProto.KEY_BACK)
            NumpadKey.ENTER -> roku.pressKey(RokuProto.KEY_SELECT)
            NumpadKey.LIVE_TV -> roku.launchApp("tvinput.dtv")
        }
    }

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
            CommandResult.NeedsPairing -> "Enable ECP on ${target.name}"
            is CommandResult.Error -> res.message.ifBlank { "Could not launch $label" }
        }
        return QuickActionExecutor.ActionOutcome(err == null, target.name, err)
    }

    override fun loadShortcuts(context: Context, target: TvStore.Tv): List<DeviceApp> =
        RokuClient(context, pinnedTarget = target).loadShortcuts(target.id)

    override fun switchLinkedHdmi(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
        hdmiId: String,
    ): Triple<Boolean, Boolean, String> {
        val label = com.nic.lgpower.devices.TvHdmiLink.hdmiLabel(hdmiId)
        val (res, alreadyOn) = RokuClient(context.applicationContext, pinnedTarget = target)
            .switchInputForLinkedTv(target.ip, hdmiId)
        return when (res) {
            is CommandResult.Success ->
                if (alreadyOn) Triple(true, false, "${target.name} is already on $label")
                else Triple(true, true, "Switched ${target.name} to $label")
            is CommandResult.NeedsPairing -> Triple(false, false, "${target.name} needs pairing")
            is CommandResult.Error -> Triple(false, false, res.message)
        }
    }

    override fun probeStatus(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
        forceReconnect: Boolean,
    ): RemoteDriver.ProbeStatus {
        val online = RokuClient(context).probeInfo(target.ip)?.isPoweredOn == true
        return if (online) RemoteDriver.ProbeStatus.Connected else RemoteDriver.ProbeStatus.Disconnected()
    }

    override fun probePorts(target: TvStore.Tv): IntArray = intArrayOf(8060)
}
