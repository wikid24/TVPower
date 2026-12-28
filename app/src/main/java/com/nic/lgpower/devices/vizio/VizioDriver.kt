package com.nic.lgpower.devices.vizio

import android.content.Context
import android.content.SharedPreferences
import com.nic.lgpower.core.CommandResult
import com.nic.lgpower.core.DeviceApp
import com.nic.lgpower.core.TvStore
import com.nic.lgpower.devices.ActionOutcome
import com.nic.lgpower.devices.NumpadKey
import com.nic.lgpower.devices.RemoteAction
import com.nic.lgpower.devices.RemoteDriver
import com.nic.lgpower.devices.RemoteKey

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
        action: RemoteAction,
        deadlineMs: Long,
    ): ActionOutcome {
        val vizio = clientFor(context, prefs, target)
        val res = when (action) {
            RemoteAction.POWER -> vizio.togglePower()
            RemoteAction.MUTE -> vizio.sendKey(VizioProto.KEY_MUTE_TOGGLE)
            RemoteAction.VOL_UP -> vizio.sendKey(VizioProto.KEY_VOL_UP)
            RemoteAction.VOL_DOWN -> vizio.sendKey(VizioProto.KEY_VOL_DOWN)
            RemoteAction.CH_UP -> vizio.sendKey(VizioProto.KEY_CH_UP)
            RemoteAction.CH_DOWN -> vizio.sendKey(VizioProto.KEY_CH_DOWN)
            RemoteAction.PREV_TRACK,
            RemoteAction.REWIND -> vizio.sendKey(VizioProto.KEY_REWIND)
            RemoteAction.PLAY_PAUSE -> vizio.sendKey(VizioProto.KEY_PLAY)
            RemoteAction.NEXT_TRACK,
            RemoteAction.FAST_FORWARD -> vizio.sendKey(VizioProto.KEY_FAST_FORWARD)
            RemoteAction.OK -> vizio.sendKey(VizioProto.KEY_OK)
            RemoteAction.BACK -> vizio.sendKey(VizioProto.KEY_BACK)
            RemoteAction.HOME -> vizio.sendKey(VizioProto.KEY_HOME)
            RemoteAction.MENU -> vizio.sendKey(VizioProto.KEY_MENU)
            RemoteAction.INPUT -> vizio.sendKey(VizioProto.KEY_INPUT_CYCLE)
            RemoteAction.UP -> vizio.sendKey(VizioProto.KEY_UP)
            RemoteAction.DOWN -> vizio.sendKey(VizioProto.KEY_DOWN)
            RemoteAction.LEFT -> vizio.sendKey(VizioProto.KEY_LEFT)
            RemoteAction.RIGHT -> vizio.sendKey(VizioProto.KEY_RIGHT)
            RemoteAction.CAPTIONS -> vizio.sendKey(VizioProto.KEY_CC)
            RemoteAction.STOP,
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
            is CommandResult.NeedsPairing -> ActionOutcome(false, target.name, "Re-pair ${target.name} with PIN")
            is CommandResult.Error -> ActionOutcome(false, target.name, res.message)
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
    ): ActionOutcome {
        val label = appTitle.ifBlank { appId }
        val res = clientFor(context, prefs, target).launchApp(appId)
        val err = when (res) {
            CommandResult.Success -> null
            CommandResult.NeedsPairing -> "Re-pair ${target.name} with PIN"
            is CommandResult.Error -> res.message.ifBlank { "Could not launch $label" }
        }
        return ActionOutcome(err == null, target.name, err)
    }

    override fun loadShortcuts(context: Context, target: TvStore.Tv): List<DeviceApp> =
        VizioClient(context, pinnedTarget = target).loadShortcuts(target.id)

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
        clientFor(context, prefs, target).getVolumeState()?.let {
            com.nic.lgpower.devices.VolumeSnapshot(it.volume, it.muted)
        }

    override fun listAudioOutputs(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
    ): List<com.nic.lgpower.devices.SettingOption> {
        val speakers = clientFor(context, prefs, target).getSoundContext().speakers ?: return emptyList()
        return speakers.options.map { (value, label) ->
            com.nic.lgpower.devices.SettingOption(
                id = value,
                label = label,
                isCurrent = speakers.currentValue != null && value.equals(speakers.currentValue, ignoreCase = true),
            )
        }
    }

    override fun setAudioOutput(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
        outputId: String,
    ): CommandResult = clientFor(context, prefs, target).setAudioSpeakers(outputId)

    override fun listPictureModes(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
    ): List<com.nic.lgpower.devices.SettingOption> {
        val list = clientFor(context, prefs, target).getPictureModes() ?: return emptyList()
        return list.options.map { (value, label) ->
            com.nic.lgpower.devices.SettingOption(
                id = value,
                label = label,
                isCurrent = list.currentValue != null && value.equals(list.currentValue, ignoreCase = true),
            )
        }
    }

    override fun setPictureMode(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
        modeId: String,
    ): CommandResult = clientFor(context, prefs, target).setPictureMode(modeId)

    override fun listSoundModes(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
    ): List<com.nic.lgpower.devices.SettingOption> {
        val eq = clientFor(context, prefs, target).getSoundContext().eq ?: return emptyList()
        return eq.options.map { (value, label) ->
            com.nic.lgpower.devices.SettingOption(
                id = value,
                label = label,
                isCurrent = eq.currentValue != null && value.equals(eq.currentValue, ignoreCase = true),
            )
        }
    }

    override fun setSoundMode(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
        modeId: String,
    ): CommandResult = clientFor(context, prefs, target).setSoundMode(modeId)

    override fun switchLinkedHdmi(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
        hdmiId: String,
    ): Triple<Boolean, Boolean, String> {
        val label = com.nic.lgpower.devices.common.TvHdmiLink.hdmiLabel(hdmiId)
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

    override fun pollLiveState(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
    ): com.nic.lgpower.devices.LiveDeviceSnapshot {
        val vizio = clientFor(context, prefs, target)
        val on = vizio.probePowerMode() == true
        val vol = if (on) {
            vizio.getVolumeState()?.let { com.nic.lgpower.devices.VolumeSnapshot(it.volume, it.muted) }
        } else null
        return com.nic.lgpower.devices.LiveDeviceSnapshot(
            status = if (on) RemoteDriver.ProbeStatus.Connected else RemoteDriver.ProbeStatus.Disconnected(),
            volume = vol,
            nextPollDelayMs = 4_000L,
        )
    }

    override fun probePorts(target: TvStore.Tv): IntArray =
        intArrayOf(VizioProto.PORT_PRIMARY, VizioProto.PORT_LEGACY)
}
