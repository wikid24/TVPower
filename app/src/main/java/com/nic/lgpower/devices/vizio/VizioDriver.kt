package com.nic.lgpower.devices.vizio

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
 * [RemoteDriver] implementation for Vizio SmartCast TVs (HTTPS port 7345 / 9000).
 */
object VizioDriver : RemoteDriver {

    override val supportedTypes: Set<String> = setOf(TvStore.TYPE_VIZIO)

    private fun clientFor(context: Context, prefs: SharedPreferences, target: TvStore.Tv): VizioClient =
        if (target.id == TvStore.activeId(prefs)) VizioClient(context) else VizioClient(context, pinnedTarget = target)

    override fun executeAction(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
        action: QuickAccessPrefs.MiniAction,
        deadlineMs: Long,
    ): QuickActionExecutor.ActionOutcome {
        val vizio = clientFor(context, prefs, target)
        val res = when (action) {
            QuickAccessPrefs.MiniAction.POWER -> vizio.togglePower()
            QuickAccessPrefs.MiniAction.MUTE -> vizio.sendKey(VizioProto.KEY_MUTE_TOGGLE)
            QuickAccessPrefs.MiniAction.VOL_UP -> vizio.sendKey(VizioProto.KEY_VOL_UP)
            QuickAccessPrefs.MiniAction.VOL_DOWN -> vizio.sendKey(VizioProto.KEY_VOL_DOWN)
            QuickAccessPrefs.MiniAction.CH_UP -> vizio.sendKey(VizioProto.KEY_CH_UP)
            QuickAccessPrefs.MiniAction.CH_DOWN -> vizio.sendKey(VizioProto.KEY_CH_DOWN)
            QuickAccessPrefs.MiniAction.PREV_TRACK,
            QuickAccessPrefs.MiniAction.REWIND -> vizio.sendKey(VizioProto.KEY_REWIND)
            QuickAccessPrefs.MiniAction.PLAY_PAUSE -> vizio.sendKey(VizioProto.KEY_PLAY)
            QuickAccessPrefs.MiniAction.NEXT_TRACK,
            QuickAccessPrefs.MiniAction.FAST_FORWARD -> vizio.sendKey(VizioProto.KEY_FAST_FORWARD)
            QuickAccessPrefs.MiniAction.OK -> vizio.sendKey(VizioProto.KEY_OK)
            QuickAccessPrefs.MiniAction.BACK -> vizio.sendKey(VizioProto.KEY_BACK)
            QuickAccessPrefs.MiniAction.HOME -> vizio.sendKey(VizioProto.KEY_HOME)
            QuickAccessPrefs.MiniAction.MENU -> vizio.sendKey(VizioProto.KEY_MENU)
            QuickAccessPrefs.MiniAction.INPUT -> vizio.sendKey(VizioProto.KEY_INPUT_CYCLE)
            QuickAccessPrefs.MiniAction.UP -> vizio.sendKey(VizioProto.KEY_UP)
            QuickAccessPrefs.MiniAction.DOWN -> vizio.sendKey(VizioProto.KEY_DOWN)
            QuickAccessPrefs.MiniAction.LEFT -> vizio.sendKey(VizioProto.KEY_LEFT)
            QuickAccessPrefs.MiniAction.RIGHT -> vizio.sendKey(VizioProto.KEY_RIGHT)
            QuickAccessPrefs.MiniAction.CAPTIONS -> vizio.sendKey(VizioProto.KEY_CC)
            QuickAccessPrefs.MiniAction.STOP,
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
            is CommandResult.NeedsPairing -> QuickActionExecutor.ActionOutcome(false, target.name, "Re-pair ${target.name} with PIN")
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
            RemoteKey.UP -> VizioProto.KEY_UP
            RemoteKey.DOWN -> VizioProto.KEY_DOWN
            RemoteKey.LEFT -> VizioProto.KEY_LEFT
            RemoteKey.RIGHT -> VizioProto.KEY_RIGHT
            RemoteKey.OK -> VizioProto.KEY_OK
            RemoteKey.HOME -> VizioProto.KEY_HOME
            RemoteKey.BACK -> VizioProto.KEY_BACK
            RemoteKey.BACK_LONG, RemoteKey.EXIT -> VizioProto.KEY_EXIT
            RemoteKey.MENU, RemoteKey.MENU_LONG -> VizioProto.KEY_MENU
            RemoteKey.VOL_UP -> VizioProto.KEY_VOL_UP
            RemoteKey.VOL_DOWN -> VizioProto.KEY_VOL_DOWN
            RemoteKey.MUTE -> VizioProto.KEY_MUTE_TOGGLE
            RemoteKey.CH_UP -> VizioProto.KEY_CH_UP
            RemoteKey.CH_DOWN -> VizioProto.KEY_CH_DOWN
            RemoteKey.REWIND -> VizioProto.KEY_REWIND
            RemoteKey.PLAY, RemoteKey.PLAY_PAUSE -> VizioProto.KEY_PLAY
            RemoteKey.PAUSE -> VizioProto.KEY_PAUSE
            RemoteKey.FAST_FORWARD -> VizioProto.KEY_FAST_FORWARD
            RemoteKey.CAPTIONS -> VizioProto.KEY_CC
            RemoteKey.INFO -> VizioProto.KEY_INFO
            RemoteKey.RED, RemoteKey.GREEN, RemoteKey.YELLOW, RemoteKey.BLUE,
            RemoteKey.STOP, RemoteKey.OSD, RemoteKey.AUDIO_TRACK,
            RemoteKey.GUIDE, RemoteKey.AMBIENT, RemoteKey.INSTANT_REPLAY,
            RemoteKey.FIND_REMOTE, RemoteKey.SEARCH, RemoteKey.DEVICE_SETTINGS -> return CommandResult.Success
        }
        return clientFor(context, prefs, target).sendKey(code)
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
                com.nic.lgpower.core.DeviceInputSource("HDMI-1", "HDMI-1"),
                com.nic.lgpower.core.DeviceInputSource("HDMI-2", "HDMI-2"),
                com.nic.lgpower.core.DeviceInputSource("HDMI-3", "HDMI-3"),
                com.nic.lgpower.core.DeviceInputSource("HDMI-4", "HDMI-4"),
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
        if (inputId.isBlank()) clientFor(context, prefs, target).sendKey(VizioProto.KEY_INPUT_CYCLE)
        else clientFor(context, prefs, target).switchInput(inputId)

    override fun listApps(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
    ): Pair<List<DeviceApp>, String?> = VizioProto.POPULAR_APPS to null

    override fun sendDigit(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
        digit: Int,
    ): CommandResult {
        val key = VizioProto.digitKey(digit) ?: return CommandResult.Error("Invalid digit $digit")
        return clientFor(context, prefs, target).sendKey(key)
    }

    override fun sendNumpadKey(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
        key: NumpadKey,
    ): CommandResult {
        val code = when (key) {
            NumpadKey.CH_UP -> VizioProto.KEY_CH_UP
            NumpadKey.CH_DOWN -> VizioProto.KEY_CH_DOWN
            NumpadKey.INFO -> VizioProto.KEY_INFO
            NumpadKey.CC -> VizioProto.KEY_CC
            NumpadKey.EXIT -> VizioProto.KEY_EXIT
            NumpadKey.ENTER -> VizioProto.KEY_OK
            NumpadKey.LIST, NumpadKey.GUIDE -> VizioProto.KEY_MENU
            NumpadKey.LIVE_TV -> VizioProto.KEY_INPUT_CYCLE
            NumpadKey.DASH -> return CommandResult.Success
        }
        return clientFor(context, prefs, target).sendKey(code)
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
            CommandResult.NeedsPairing -> "Re-pair ${target.name} with PIN"
            is CommandResult.Error -> res.message.ifBlank { "Could not launch $label" }
        }
        return QuickActionExecutor.ActionOutcome(err == null, target.name, err)
    }

    override fun loadShortcuts(context: Context, target: TvStore.Tv): List<DeviceApp> =
        VizioClient(context, pinnedTarget = target).loadShortcuts(target.id)

    override fun switchLinkedHdmi(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
        hdmiId: String,
    ): Triple<Boolean, Boolean, String> {
        val label = com.nic.lgpower.devices.TvHdmiLink.hdmiLabel(hdmiId)
        val res = VizioClient(context.applicationContext, pinnedTarget = target)
            .switchInputForLinkedTv(target.ip, target.clientKey, hdmiId)
        return when (res) {
            is CommandResult.Success -> Triple(true, true, "Switched ${target.name} to $label")
            is CommandResult.NeedsPairing -> Triple(false, false, "${target.name} needs PIN pairing")
            is CommandResult.Error -> Triple(false, false, res.message)
        }
    }

    override fun probeStatus(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
        forceReconnect: Boolean,
    ): RemoteDriver.ProbeStatus {
        val on = VizioClient(context, pinnedTarget = target).probePowerMode() == true
        return if (on) RemoteDriver.ProbeStatus.Connected else RemoteDriver.ProbeStatus.Disconnected()
    }

    override fun probePorts(target: TvStore.Tv): IntArray =
        intArrayOf(VizioProto.PORT_PRIMARY, VizioProto.PORT_LEGACY)
}
