package com.nic.lgpower.devices.samsung

import android.content.Context
import android.content.SharedPreferences
import com.nic.lgpower.core.AppPrefs
import com.nic.lgpower.core.CommandResult
import com.nic.lgpower.core.DeviceApp
import com.nic.lgpower.core.TvStore
import com.nic.lgpower.devices.ActionOutcome
import com.nic.lgpower.devices.NumpadKey
import com.nic.lgpower.devices.RemoteAction
import com.nic.lgpower.devices.RemoteDriver
import com.nic.lgpower.devices.RemoteKey

/**
 * [RemoteDriver] implementation for Samsung Tizen Smart TVs (2016–2026).
 */
object SamsungDriver : RemoteDriver {

    override val supportedTypes: Set<String> = setOf(TvStore.TYPE_SAMSUNG)

    private fun clientFor(context: Context, prefs: SharedPreferences, target: TvStore.Tv): SamsungClient =
        if (target.id == TvStore.activeId(prefs)) SamsungClient(context) else SamsungClient(context, pinnedTarget = target)

    override fun executeAction(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
        action: RemoteAction,
        deadlineMs: Long,
    ): ActionOutcome {
        val isActive = target.id == TvStore.activeId(prefs)
        val samsung = clientFor(context, prefs, target)
        val key = when (action) {
            RemoteAction.POWER -> SamsungProto.KEY_POWER
            RemoteAction.MUTE -> SamsungProto.KEY_MUTE
            RemoteAction.VOL_UP -> SamsungProto.KEY_VOLUP
            RemoteAction.VOL_DOWN -> SamsungProto.KEY_VOLDOWN
            RemoteAction.CH_UP -> SamsungProto.KEY_CHUP
            RemoteAction.CH_DOWN -> SamsungProto.KEY_CHDOWN
            RemoteAction.PREV_TRACK,
            RemoteAction.REWIND -> SamsungProto.KEY_REWIND
            RemoteAction.PLAY_PAUSE -> SamsungProto.KEY_PLAY
            RemoteAction.STOP -> SamsungProto.KEY_STOP
            RemoteAction.NEXT_TRACK,
            RemoteAction.FAST_FORWARD -> SamsungProto.KEY_FF
            RemoteAction.OK -> SamsungProto.KEY_ENTER
            RemoteAction.BACK -> SamsungProto.KEY_RETURN
            RemoteAction.HOME -> SamsungProto.KEY_HOME
            RemoteAction.MENU -> SamsungProto.KEY_MENU
            RemoteAction.INPUT -> SamsungProto.KEY_SOURCE
            RemoteAction.UP -> SamsungProto.KEY_UP
            RemoteAction.DOWN -> SamsungProto.KEY_DOWN
            RemoteAction.LEFT -> SamsungProto.KEY_LEFT
            RemoteAction.RIGHT -> SamsungProto.KEY_RIGHT
            RemoteAction.CAPTIONS -> SamsungProto.KEY_CAPTION
            RemoteAction.AMBIENT -> SamsungProto.KEY_AMBIENT
            RemoteAction.TV_GUIDE -> SamsungProto.KEY_GUIDE
            RemoteAction.INSTANT_REPLAY,
            RemoteAction.FIND_REMOTE,
            RemoteAction.SEARCH,
            RemoteAction.DEVICE_SETTINGS,
            RemoteAction.OPEN_PAD,
            RemoteAction.KEYBOARD,
            RemoteAction.KEY_SHORTCUTS,
            RemoteAction.APP_SHORTCUTS -> return ActionOutcome(true, target.name)
        }
        if (action == RemoteAction.POWER) {
            val res = if (isActive) samsung.togglePower(fullPowerOff = false)
            else samsung.togglePowerOnTarget(target.ip, target.clientKey, target.mac)
            return when (res) {
                is CommandResult.Success -> ActionOutcome(true, target.name)
                is CommandResult.NeedsPairing -> ActionOutcome(false, target.name, "${target.name} needs pairing")
                is CommandResult.Error -> ActionOutcome(false, target.name, res.message)
            }
        }
        if (!isActive) {
            val ok = samsung.sendKeyToTarget(target.ip, target.clientKey, key)
            return if (ok) ActionOutcome(true, target.name)
            else ActionOutcome(false, target.name, "Could not reach ${target.name}")
        }
        val first = samsung.sendKey(key)
        val res = if (first is CommandResult.Error) {
            SamsungClient.resetConnection()
            samsung.sendKey(key)
        } else first
        return when (res) {
            is CommandResult.Success -> ActionOutcome(true, target.name)
            is CommandResult.NeedsPairing -> ActionOutcome(false, target.name, "${target.name} needs pairing")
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
            RemoteKey.UP -> SamsungProto.KEY_UP
            RemoteKey.DOWN -> SamsungProto.KEY_DOWN
            RemoteKey.LEFT -> SamsungProto.KEY_LEFT
            RemoteKey.RIGHT -> SamsungProto.KEY_RIGHT
            RemoteKey.OK -> SamsungProto.KEY_ENTER
            RemoteKey.HOME -> SamsungProto.KEY_HOME
            RemoteKey.BACK -> SamsungProto.KEY_RETURN
            RemoteKey.BACK_LONG, RemoteKey.EXIT -> SamsungProto.KEY_EXIT
            RemoteKey.MENU -> SamsungProto.KEY_MENU
            RemoteKey.MENU_LONG -> SamsungProto.KEY_TOOLS
            RemoteKey.VOL_UP -> SamsungProto.KEY_VOLUP
            RemoteKey.VOL_DOWN -> SamsungProto.KEY_VOLDOWN
            RemoteKey.MUTE -> SamsungProto.KEY_MUTE
            RemoteKey.CH_UP -> SamsungProto.KEY_CHUP
            RemoteKey.CH_DOWN -> SamsungProto.KEY_CHDOWN
            RemoteKey.RED -> SamsungProto.mapKey("RED")
            RemoteKey.GREEN -> SamsungProto.mapKey("GREEN")
            RemoteKey.YELLOW -> SamsungProto.mapKey("YELLOW")
            RemoteKey.BLUE -> SamsungProto.mapKey("BLUE")
            RemoteKey.REWIND -> SamsungProto.mapKey("REWIND")
            RemoteKey.PLAY, RemoteKey.PLAY_PAUSE -> SamsungProto.mapKey("PLAY")
            RemoteKey.PAUSE -> SamsungProto.mapKey("PAUSE")
            RemoteKey.STOP -> SamsungProto.KEY_STOP
            RemoteKey.FAST_FORWARD -> SamsungProto.mapKey("FASTFORWARD")
            RemoteKey.CAPTIONS -> SamsungProto.KEY_CAPTION
            RemoteKey.INFO -> SamsungProto.KEY_INFO
            RemoteKey.GUIDE -> SamsungProto.KEY_GUIDE
            RemoteKey.AMBIENT -> SamsungProto.KEY_AMBIENT
            RemoteKey.OSD, RemoteKey.AUDIO_TRACK,
            RemoteKey.INSTANT_REPLAY, RemoteKey.FIND_REMOTE,
            RemoteKey.SEARCH, RemoteKey.DEVICE_SETTINGS -> return CommandResult.Success
        }
        return clientFor(context, prefs, target).sendKey(code)
    }

    override fun sendText(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
        text: String,
    ): CommandResult = clientFor(context, prefs, target).sendText(text, finishInput = true)

    override fun togglePower(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
    ): CommandResult = clientFor(context, prefs, target).togglePower(fullPowerOff = false)

    override fun switchInput(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
        inputId: String,
    ): CommandResult = clientFor(context, prefs, target).sendKey(SamsungProto.KEY_SOURCE)

    override fun listApps(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
    ): Pair<List<DeviceApp>, String?> = clientFor(context, prefs, target).fetchInstalledApps() to null

    override fun sendDigit(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
        digit: Int,
    ): CommandResult {
        if (digit !in 0..9) return CommandResult.Error("Invalid digit $digit")
        return clientFor(context, prefs, target).sendKey("KEY_$digit")
    }

    override fun sendNumpadKey(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
        key: NumpadKey,
    ): CommandResult {
        val code = when (key) {
            NumpadKey.LIST -> SamsungProto.KEY_CH_LIST
            NumpadKey.DASH -> SamsungProto.KEY_MINUS
            NumpadKey.CH_UP -> SamsungProto.KEY_CHUP
            NumpadKey.CH_DOWN -> SamsungProto.KEY_CHDOWN
            NumpadKey.GUIDE -> SamsungProto.KEY_GUIDE
            NumpadKey.INFO -> SamsungProto.KEY_INFO
            NumpadKey.CC -> SamsungProto.KEY_CAPTION
            NumpadKey.EXIT -> SamsungProto.KEY_EXIT
            NumpadKey.ENTER -> SamsungProto.KEY_ENTER
            NumpadKey.LIVE_TV -> SamsungProto.KEY_TV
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
        val isActive = target.id == TvStore.activeId(prefs)
        val samsung = clientFor(context, prefs, target)
        val res = if (isActive) {
            samsung.launchApp(appId)
        } else {
            samsung.launchAppOnTarget(target.ip, target.clientKey, appId, useActiveSession = false)
        }
        val err = when (res) {
            is CommandResult.NeedsPairing -> "Pairing denied or required — tap Allow on ${target.name}"
            is CommandResult.Error -> "Error launching $label: ${res.message}"
            else -> null
        }
        return ActionOutcome(err == null, target.name, err)
    }

    override fun loadShortcuts(context: Context, target: TvStore.Tv): List<DeviceApp> {
        val prefs = AppPrefs.get(context)
        return clientFor(context, prefs, target).loadShortcuts()
    }

    override fun switchLinkedHdmi(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
        hdmiId: String,
    ): Triple<Boolean, Boolean, String> {
        val key = when (hdmiId.uppercase(java.util.Locale.ROOT)) {
            "HDMI_1" -> "KEY_HDMI1"
            "HDMI_2" -> "KEY_HDMI2"
            "HDMI_3" -> "KEY_HDMI3"
            "HDMI_4" -> "KEY_HDMI4"
            else -> "KEY_HDMI"
        }
        val label = com.nic.lgpower.devices.common.TvHdmiLink.hdmiLabel(hdmiId)
        val okSend = SamsungClient(context.applicationContext).sendKeyToTarget(target.ip, target.clientKey, key)
        return if (okSend) Triple(true, true, "Sent $label to ${target.name}")
        else Triple(false, false, "Could not reach ${target.name}")
    }

    override fun probeStatus(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
        forceReconnect: Boolean,
    ): RemoteDriver.ProbeStatus {
        val samsung = clientFor(context, prefs, target)
        if (forceReconnect) SamsungClient.resetConnection()
        val info = samsung.probeInfo(timeoutMs = 1_500)
        val online = SamsungClient.isConnectedTo(target.ip) || (info != null && !info.isStandby)
        return if (online) RemoteDriver.ProbeStatus.Connected else RemoteDriver.ProbeStatus.Disconnected()
    }

    override fun pollLiveState(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
    ): com.nic.lgpower.devices.LiveDeviceSnapshot {
        val samsung = clientFor(context, prefs, target)
        val info = samsung.probeInfo(timeoutMs = 1_500)
        if (info != null) {
            samsung.isFrameTv = info.frameTvSupport
        }
        val on = info != null && info.powerState.equals("on", ignoreCase = true)
        return com.nic.lgpower.devices.LiveDeviceSnapshot(
            status = if (on) RemoteDriver.ProbeStatus.Connected else RemoteDriver.ProbeStatus.Disconnected(),
            nextPollDelayMs = 4_000L,
            discoveredMac = info?.wifiMac?.takeIf { it.isNotBlank() },
        )
    }

    override fun disconnectIdle(context: Context) {
        SamsungClient.resetConnection()
    }

    override fun hasLiveSession(context: Context, target: TvStore.Tv): Boolean =
        SamsungClient.isConnectedTo(target.ip)

    override fun probePorts(target: TvStore.Tv): IntArray =
        if (target.clientKey.isNotBlank()) intArrayOf(8002, 8001) else intArrayOf(8001, 8002)
}
