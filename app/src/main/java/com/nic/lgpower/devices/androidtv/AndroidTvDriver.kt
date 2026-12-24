package com.nic.lgpower.devices.androidtv

import android.content.Context
import android.content.SharedPreferences
import com.nic.lgpower.core.AppPrefs
import com.nic.lgpower.core.CommandResult
import com.nic.lgpower.core.DeviceApp
import com.nic.lgpower.core.TvStore
import com.nic.lgpower.core.DeviceShortcutCodec
import com.nic.lgpower.devices.ActionOutcome
import com.nic.lgpower.devices.NumpadKey
import com.nic.lgpower.devices.RemoteAction
import com.nic.lgpower.devices.RemoteDriver
import com.nic.lgpower.devices.RemoteKey

/**
 * [RemoteDriver] implementation for NVIDIA Shield TV and generic Android TV / Google TV devices.
 */
object AndroidTvDriver : RemoteDriver {

    override val supportedTypes: Set<String> = setOf(TvStore.TYPE_SHIELD, TvStore.TYPE_ANDROID_TV)

    private fun clientFor(context: Context, prefs: SharedPreferences, target: TvStore.Tv): ShieldClient =
        if (target.id == TvStore.activeId(prefs)) ShieldClient(context) else ShieldClient(context, pinnedTarget = target)

    override fun executeAction(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
        action: RemoteAction,
        deadlineMs: Long,
    ): ActionOutcome {
        val keyCode = when (action) {
            RemoteAction.POWER -> ShieldProto.KEYCODE_POWER
            RemoteAction.MUTE -> ShieldProto.KEYCODE_VOLUME_MUTE
            RemoteAction.VOL_UP -> ShieldProto.KEYCODE_VOLUME_UP
            RemoteAction.VOL_DOWN -> ShieldProto.KEYCODE_VOLUME_DOWN
            RemoteAction.CH_UP -> ShieldProto.KEYCODE_CHANNEL_UP
            RemoteAction.CH_DOWN -> ShieldProto.KEYCODE_CHANNEL_DOWN
            RemoteAction.PREV_TRACK,
            RemoteAction.REWIND -> ShieldProto.KEYCODE_MEDIA_REWIND
            RemoteAction.PLAY_PAUSE -> ShieldProto.KEYCODE_MEDIA_PLAY_PAUSE
            RemoteAction.STOP -> ShieldProto.KEYCODE_MEDIA_STOP
            RemoteAction.NEXT_TRACK,
            RemoteAction.FAST_FORWARD -> ShieldProto.KEYCODE_MEDIA_FAST_FORWARD
            RemoteAction.OK -> ShieldProto.KEYCODE_DPAD_CENTER
            RemoteAction.BACK -> ShieldProto.KEYCODE_BACK
            RemoteAction.HOME -> ShieldProto.KEYCODE_HOME
            RemoteAction.MENU,
            RemoteAction.DEVICE_SETTINGS -> ShieldProto.KEYCODE_SETTINGS
            RemoteAction.INPUT -> ShieldProto.KEYCODE_TV_INPUT
            RemoteAction.UP -> ShieldProto.KEYCODE_DPAD_UP
            RemoteAction.DOWN -> ShieldProto.KEYCODE_DPAD_DOWN
            RemoteAction.LEFT -> ShieldProto.KEYCODE_DPAD_LEFT
            RemoteAction.RIGHT -> ShieldProto.KEYCODE_DPAD_RIGHT
            RemoteAction.CAPTIONS -> ShieldProto.KEYCODE_CAPTIONS
            RemoteAction.TV_GUIDE -> ShieldProto.KEYCODE_GUIDE
            RemoteAction.SEARCH -> ShieldProto.KEYCODE_SEARCH
            RemoteAction.AMBIENT,
            RemoteAction.INSTANT_REPLAY,
            RemoteAction.FIND_REMOTE,
            RemoteAction.OPEN_PAD,
            RemoteAction.KEYBOARD,
            RemoteAction.KEY_SHORTCUTS,
            RemoteAction.APP_SHORTCUTS -> return ActionOutcome(true, target.name)
        }
        val isActive = target.id == TvStore.activeId(prefs)
        val shield = clientFor(context, prefs, target)
        if ((action == RemoteAction.MENU || action == RemoteAction.DEVICE_SETTINGS) && TvStore.isShield(target)) {
            val ok = if (isActive) {
                shield.pressSettings() is CommandResult.Success || shield.openSettingsOnTarget(target)
            } else {
                shield.openSettingsOnTarget(target)
            }
            return if (ok) ActionOutcome(true, target.name)
            else ActionOutcome(false, target.name, "Could not reach ${target.name}")
        }
        val isPower = action == RemoteAction.POWER
        if (isActive) {
            val first = shield.sendKey(keyCode)
            if (first is CommandResult.Success) return ActionOutcome(true, target.name)
            if (first is CommandResult.NeedsPairing) {
                return ActionOutcome(false, target.name, "Re-pair ${target.name} in app")
            }
        }
        val fallbackOk = shield.sendKeyToTarget(
            target.ip,
            keyCode,
            timeoutMs = if (isPower) 4_000 else 2_800,
            mac = target.mac,
            isPower = isPower,
        )
        return if (fallbackOk) ActionOutcome(true, target.name)
        else ActionOutcome(false, target.name, "Could not reach ${target.name}")
    }

    override fun sendRemoteKey(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
        key: RemoteKey,
    ): CommandResult {
        val shield = clientFor(context, prefs, target)
        return when (key) {
            RemoteKey.UP -> shield.pressUp()
            RemoteKey.DOWN -> shield.pressDown()
            RemoteKey.LEFT -> shield.pressLeft()
            RemoteKey.RIGHT -> shield.pressRight()
            RemoteKey.OK -> shield.pressOk()
            RemoteKey.HOME, RemoteKey.BACK_LONG -> shield.pressHome()
            RemoteKey.BACK, RemoteKey.EXIT -> shield.pressBack()
            RemoteKey.MENU, RemoteKey.DEVICE_SETTINGS -> shield.pressSettings()
            RemoteKey.MENU_LONG -> shield.pressMenu()
            RemoteKey.VOL_UP -> shield.volumeUp()
            RemoteKey.VOL_DOWN -> shield.volumeDown()
            RemoteKey.MUTE -> shield.muteToggle()
            RemoteKey.CH_UP -> shield.channelUp()
            RemoteKey.CH_DOWN -> shield.channelDown()
            RemoteKey.RED -> shield.sendKey(ShieldProto.KEYCODE_PROG_RED)
            RemoteKey.GREEN -> shield.sendKey(ShieldProto.KEYCODE_PROG_GREEN)
            RemoteKey.YELLOW -> shield.sendKey(ShieldProto.KEYCODE_PROG_YELLOW)
            RemoteKey.BLUE -> shield.sendKey(ShieldProto.KEYCODE_PROG_BLUE)
            RemoteKey.REWIND -> shield.sendKey(ShieldProto.KEYCODE_MEDIA_REWIND)
            RemoteKey.PLAY -> shield.sendKey(ShieldProto.KEYCODE_MEDIA_PLAY)
            RemoteKey.PAUSE -> shield.sendKey(ShieldProto.KEYCODE_MEDIA_PAUSE)
            RemoteKey.PLAY_PAUSE -> shield.sendKey(ShieldProto.KEYCODE_MEDIA_PLAY_PAUSE)
            RemoteKey.STOP -> shield.sendKey(ShieldProto.KEYCODE_MEDIA_STOP)
            RemoteKey.FAST_FORWARD -> shield.sendKey(ShieldProto.KEYCODE_MEDIA_FAST_FORWARD)
            RemoteKey.CAPTIONS -> shield.sendKey(ShieldProto.KEYCODE_CAPTIONS)
            RemoteKey.INFO -> shield.sendKey(ShieldProto.KEYCODE_INFO)
            RemoteKey.GUIDE -> shield.sendKey(ShieldProto.KEYCODE_GUIDE)
            RemoteKey.SEARCH -> shield.sendKey(ShieldProto.KEYCODE_SEARCH)
            RemoteKey.OSD, RemoteKey.AUDIO_TRACK, RemoteKey.AMBIENT,
            RemoteKey.INSTANT_REPLAY, RemoteKey.FIND_REMOTE -> CommandResult.Success
        }
    }

    override fun sendText(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
        text: String,
    ): CommandResult {
        val shield = clientFor(context, prefs, target)
        if (!shield.ensureReady(2_000L)) {
            return CommandResult.Error("Could not reach ${target.name}")
        }
        val res = shield.sendText(text)
        if (res is CommandResult.Success) {
            shield.sendEnter()
        }
        return res
    }

    override fun togglePower(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
    ): CommandResult = clientFor(context, prefs, target).pressPower()

    override fun switchInput(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
        inputId: String,
    ): CommandResult = clientFor(context, prefs, target).pressInput()

    override fun listApps(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
    ): Pair<List<DeviceApp>, String?> = clientFor(context, prefs, target).listApps() to null

    override fun sendDigit(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
        digit: Int,
    ): CommandResult {
        if (digit !in 0..9) return CommandResult.Error("Invalid digit $digit")
        return clientFor(context, prefs, target).sendKey(ShieldProto.KEYCODE_0 + digit)
    }

    override fun sendNumpadKey(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
        key: NumpadKey,
    ): CommandResult {
        val shield = clientFor(context, prefs, target)
        return when (key) {
            NumpadKey.LIST -> shield.sendKey(ShieldProto.KEYCODE_MENU)
            NumpadKey.DASH -> shield.sendKey(ShieldProto.KEYCODE_MINUS)
            NumpadKey.CH_UP -> shield.channelUp()
            NumpadKey.CH_DOWN -> shield.channelDown()
            NumpadKey.GUIDE -> shield.sendKey(ShieldProto.KEYCODE_GUIDE)
            NumpadKey.INFO -> shield.sendKey(ShieldProto.KEYCODE_INFO)
            NumpadKey.CC -> shield.sendKey(ShieldProto.KEYCODE_CAPTIONS)
            NumpadKey.EXIT -> shield.pressBack()
            NumpadKey.ENTER -> shield.pressOk()
            NumpadKey.LIVE_TV -> shield.sendKey(ShieldProto.KEYCODE_TV)
        }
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
        val shield = clientFor(context, prefs, target)
        val res = if (isActive) shield.launchApp(appId) else shield.launchAppOnTarget(target, appId)
        val err = when (res) {
            CommandResult.Success -> null
            CommandResult.NeedsPairing -> "Pair ${target.name} in the app"
            is CommandResult.Error -> res.message.ifBlank { "Could not launch $label" }
        }
        return ActionOutcome(err == null, target.name, err)
    }

    override fun loadShortcuts(context: Context, target: TvStore.Tv): List<DeviceApp> {
        val prefs = AppPrefs.get(context)
        if (target.id == TvStore.activeId(prefs)) {
            return ShieldClient(context).loadShortcuts()
        }
        val raw = prefs.getString(TvStore.shortcutsKeyFor(target.id), null) ?: return emptyList()
        return DeviceShortcutCodec.parse(raw)
    }

    override fun switchLinkedHdmi(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
        hdmiId: String,
    ): Triple<Boolean, Boolean, String> {
        if (!TvStore.isAndroidTv(target)) return super.switchLinkedHdmi(context, prefs, target, hdmiId)
        val keyCode = when (hdmiId.uppercase(java.util.Locale.ROOT)) {
            "HDMI_1" -> ShieldProto.KEYCODE_TV_INPUT_HDMI_1
            "HDMI_2" -> ShieldProto.KEYCODE_TV_INPUT_HDMI_2
            "HDMI_3" -> ShieldProto.KEYCODE_TV_INPUT_HDMI_3
            "HDMI_4" -> ShieldProto.KEYCODE_TV_INPUT_HDMI_4
            else -> ShieldProto.KEYCODE_TV_INPUT
        }
        val label = com.nic.lgpower.devices.TvHdmiLink.hdmiLabel(hdmiId)
        val okSend = ShieldClient(context.applicationContext).sendKeyToTarget(target.ip, keyCode)
        return if (okSend) Triple(true, true, "Sent $label to ${target.name}")
        else Triple(false, false, "Could not reach ${target.name}")
    }

    override fun probeStatus(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
        forceReconnect: Boolean,
    ): RemoteDriver.ProbeStatus {
        val shield = clientFor(context, prefs, target)
        if (forceReconnect) shield.disconnect()
        return if (shield.ensureReady(2_500L)) RemoteDriver.ProbeStatus.Connected else RemoteDriver.ProbeStatus.Disconnected()
    }

    override fun disconnectIdle(context: Context) {
        ShieldClient(context.applicationContext).disconnect()
        ShieldMouseClient.peekInstance()?.disconnect()
    }

    override fun hasLiveSession(context: Context, target: TvStore.Tv): Boolean =
        ShieldClient.isConnectedTo(target.ip) ||
            (TvStore.isShield(target) && ShieldMouseClient.peekInstance()?.isReadyFor(target.ip) == true)

    override fun probePorts(target: TvStore.Tv): IntArray =
        if (TvStore.isShield(target)) intArrayOf(ShieldClient.REMOTE_PORT, 8987) else intArrayOf(ShieldClient.REMOTE_PORT)
}
