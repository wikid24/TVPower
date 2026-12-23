package com.nic.lgpower.devices.sony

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
 * [RemoteDriver] implementation for Sony Bravia TVs (JSON-RPC + IRCC-IP over HTTP port 80).
 */
object SonyDriver : RemoteDriver {

    override val supportedTypes: Set<String> = setOf(TvStore.TYPE_SONY)

    private fun clientFor(context: Context, prefs: SharedPreferences, target: TvStore.Tv): SonyClient =
        if (target.id == TvStore.activeId(prefs)) SonyClient(context) else SonyClient(context, pinnedTarget = target)

    override fun executeAction(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
        action: QuickAccessPrefs.MiniAction,
        deadlineMs: Long,
    ): QuickActionExecutor.ActionOutcome {
        val sony = clientFor(context, prefs, target)
        val res = when (action) {
            QuickAccessPrefs.MiniAction.POWER -> sony.togglePower()
            QuickAccessPrefs.MiniAction.MUTE -> sony.toggleMute()
            QuickAccessPrefs.MiniAction.VOL_UP -> sony.stepVolume(+1)
            QuickAccessPrefs.MiniAction.VOL_DOWN -> sony.stepVolume(-1)
            QuickAccessPrefs.MiniAction.CH_UP -> sony.sendIrcc(SonyProto.IRCC_CH_UP)
            QuickAccessPrefs.MiniAction.CH_DOWN -> sony.sendIrcc(SonyProto.IRCC_CH_DOWN)
            QuickAccessPrefs.MiniAction.PREV_TRACK,
            QuickAccessPrefs.MiniAction.REWIND -> sony.sendIrcc(SonyProto.IRCC_REWIND)
            QuickAccessPrefs.MiniAction.PLAY_PAUSE -> sony.sendIrcc(SonyProto.IRCC_PLAY)
            QuickAccessPrefs.MiniAction.STOP -> sony.sendIrcc(SonyProto.IRCC_STOP)
            QuickAccessPrefs.MiniAction.NEXT_TRACK,
            QuickAccessPrefs.MiniAction.FAST_FORWARD -> sony.sendIrcc(SonyProto.IRCC_FORWARD)
            QuickAccessPrefs.MiniAction.OK -> sony.sendIrcc(SonyProto.IRCC_CONFIRM)
            QuickAccessPrefs.MiniAction.BACK -> sony.sendIrcc(SonyProto.IRCC_RETURN)
            QuickAccessPrefs.MiniAction.HOME -> sony.sendIrcc(SonyProto.IRCC_HOME)
            QuickAccessPrefs.MiniAction.MENU -> sony.sendIrcc(SonyProto.IRCC_OPTIONS)
            QuickAccessPrefs.MiniAction.INPUT -> sony.sendIrcc(SonyProto.IRCC_INPUT)
            QuickAccessPrefs.MiniAction.UP -> sony.sendIrcc(SonyProto.IRCC_UP)
            QuickAccessPrefs.MiniAction.DOWN -> sony.sendIrcc(SonyProto.IRCC_DOWN)
            QuickAccessPrefs.MiniAction.LEFT -> sony.sendIrcc(SonyProto.IRCC_LEFT)
            QuickAccessPrefs.MiniAction.RIGHT -> sony.sendIrcc(SonyProto.IRCC_RIGHT)
            QuickAccessPrefs.MiniAction.CAPTIONS -> sony.sendIrcc(SonyProto.IRCC_CC)
            QuickAccessPrefs.MiniAction.TV_GUIDE -> sony.sendIrcc(SonyProto.IRCC_GUIDE)
            QuickAccessPrefs.MiniAction.AMBIENT,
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
            is CommandResult.NeedsPairing -> QuickActionExecutor.ActionOutcome(false, target.name, "Check Pre-Shared Key on ${target.name}")
            is CommandResult.Error -> QuickActionExecutor.ActionOutcome(false, target.name, res.message)
        }
    }

    override fun sendRemoteKey(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
        key: RemoteKey,
    ): CommandResult {
        val sony = clientFor(context, prefs, target)
        return when (key) {
            RemoteKey.VOL_UP -> sony.stepVolume(+1)
            RemoteKey.VOL_DOWN -> sony.stepVolume(-1)
            RemoteKey.MUTE -> sony.toggleMute()
            RemoteKey.UP -> sony.sendIrcc(SonyProto.IRCC_UP)
            RemoteKey.DOWN -> sony.sendIrcc(SonyProto.IRCC_DOWN)
            RemoteKey.LEFT -> sony.sendIrcc(SonyProto.IRCC_LEFT)
            RemoteKey.RIGHT -> sony.sendIrcc(SonyProto.IRCC_RIGHT)
            RemoteKey.OK -> sony.sendIrcc(SonyProto.IRCC_CONFIRM)
            RemoteKey.HOME -> sony.sendIrcc(SonyProto.IRCC_HOME)
            RemoteKey.BACK -> sony.sendIrcc(SonyProto.IRCC_RETURN)
            RemoteKey.BACK_LONG, RemoteKey.EXIT -> sony.sendIrcc(SonyProto.IRCC_EXIT)
            RemoteKey.MENU, RemoteKey.MENU_LONG -> sony.sendIrcc(SonyProto.IRCC_OPTIONS)
            RemoteKey.CH_UP -> sony.sendIrcc(SonyProto.IRCC_CH_UP)
            RemoteKey.CH_DOWN -> sony.sendIrcc(SonyProto.IRCC_CH_DOWN)
            RemoteKey.RED -> sony.sendIrcc(SonyProto.IRCC_RED)
            RemoteKey.GREEN -> sony.sendIrcc(SonyProto.IRCC_GREEN)
            RemoteKey.YELLOW -> sony.sendIrcc(SonyProto.IRCC_YELLOW)
            RemoteKey.BLUE -> sony.sendIrcc(SonyProto.IRCC_BLUE)
            RemoteKey.REWIND -> sony.sendIrcc(SonyProto.IRCC_REWIND)
            RemoteKey.PLAY, RemoteKey.PLAY_PAUSE -> sony.sendIrcc(SonyProto.IRCC_PLAY)
            RemoteKey.PAUSE -> sony.sendIrcc(SonyProto.IRCC_PAUSE)
            RemoteKey.STOP -> sony.sendIrcc(SonyProto.IRCC_STOP)
            RemoteKey.FAST_FORWARD -> sony.sendIrcc(SonyProto.IRCC_FORWARD)
            RemoteKey.CAPTIONS -> sony.sendIrcc(SonyProto.IRCC_CC)
            RemoteKey.INFO -> sony.sendIrcc(SonyProto.IRCC_DISPLAY)
            RemoteKey.GUIDE -> sony.sendIrcc(SonyProto.IRCC_GUIDE)
            RemoteKey.OSD, RemoteKey.AUDIO_TRACK, RemoteKey.AMBIENT,
            RemoteKey.INSTANT_REPLAY, RemoteKey.FIND_REMOTE,
            RemoteKey.SEARCH, RemoteKey.DEVICE_SETTINGS -> CommandResult.Success
        }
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
    ): CommandResult = clientFor(context, prefs, target).togglePower()

    override fun listInputs(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
    ): Pair<List<com.nic.lgpower.core.DeviceInputSource>, String?> {
        val found = clientFor(context, prefs, target).listInputs()
        val inputs = found.ifEmpty {
            listOf(
                com.nic.lgpower.core.DeviceInputSource("extInput:hdmi?port=1", "HDMI 1"),
                com.nic.lgpower.core.DeviceInputSource("extInput:hdmi?port=2", "HDMI 2"),
                com.nic.lgpower.core.DeviceInputSource("extInput:hdmi?port=3", "HDMI 3"),
                com.nic.lgpower.core.DeviceInputSource("extInput:hdmi?port=4", "HDMI 4"),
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
        if (inputId.isBlank()) clientFor(context, prefs, target).sendIrcc(SonyProto.IRCC_INPUT)
        else clientFor(context, prefs, target).switchInput(inputId)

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
        val code = SonyProto.digitIrcc(digit) ?: return CommandResult.Error("Invalid digit $digit")
        return clientFor(context, prefs, target).sendIrcc(code)
    }

    override fun sendNumpadKey(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
        key: NumpadKey,
    ): CommandResult {
        val code = when (key) {
            NumpadKey.LIST, NumpadKey.GUIDE -> SonyProto.IRCC_GUIDE
            NumpadKey.DASH -> SonyProto.IRCC_DOT
            NumpadKey.CH_UP -> SonyProto.IRCC_CH_UP
            NumpadKey.CH_DOWN -> SonyProto.IRCC_CH_DOWN
            NumpadKey.INFO -> SonyProto.IRCC_DISPLAY
            NumpadKey.CC -> SonyProto.IRCC_CC
            NumpadKey.EXIT -> SonyProto.IRCC_EXIT
            NumpadKey.ENTER -> SonyProto.IRCC_CONFIRM
            NumpadKey.LIVE_TV -> SonyProto.IRCC_TV
        }
        return clientFor(context, prefs, target).sendIrcc(code)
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
            CommandResult.NeedsPairing -> "Check Pre-Shared Key on ${target.name}"
            is CommandResult.Error -> res.message.ifBlank { "Could not launch $label" }
        }
        return QuickActionExecutor.ActionOutcome(err == null, target.name, err)
    }

    override fun loadShortcuts(context: Context, target: TvStore.Tv): List<DeviceApp> =
        SonyClient(context, pinnedTarget = target).loadShortcuts(target.id)

    override fun setVolume(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
        level: Int,
    ): CommandResult = clientFor(context, prefs, target).setVolume(level)

    override fun switchLinkedHdmi(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
        hdmiId: String,
    ): Triple<Boolean, Boolean, String> {
        val label = com.nic.lgpower.devices.TvHdmiLink.hdmiLabel(hdmiId)
        val res = SonyClient(context.applicationContext, pinnedTarget = target)
            .switchInputForLinkedTv(target.ip, target.clientKey, hdmiId)
        return when (res) {
            is CommandResult.Success -> Triple(true, true, "Switched ${target.name} to $label")
            is CommandResult.NeedsPairing -> Triple(false, false, "Check Pre-Shared Key on ${target.name}")
            is CommandResult.Error -> Triple(false, false, res.message)
        }
    }

    override fun probeStatus(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
        forceReconnect: Boolean,
    ): RemoteDriver.ProbeStatus {
        val on = SonyClient(context, pinnedTarget = target).getPowerStatus() == true
        return if (on) RemoteDriver.ProbeStatus.Connected else RemoteDriver.ProbeStatus.Disconnected()
    }

    override fun probePorts(target: TvStore.Tv): IntArray = intArrayOf(SonyProto.HTTP_PORT)
}
