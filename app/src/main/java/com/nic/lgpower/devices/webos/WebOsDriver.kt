package com.nic.lgpower.devices.webos

import android.content.Context
import android.content.SharedPreferences
import com.nic.lgpower.core.AppPrefs
import com.nic.lgpower.core.CommandResult
import com.nic.lgpower.core.DeviceApp
import com.nic.lgpower.core.TvStore
import com.nic.lgpower.core.network.macList
import com.nic.lgpower.devices.ActionOutcome
import com.nic.lgpower.devices.NumpadKey
import com.nic.lgpower.devices.RemoteAction
import com.nic.lgpower.devices.RemoteDriver
import com.nic.lgpower.devices.RemoteKey

/**
 * [RemoteDriver] implementation for LG webOS Smart TVs.
 */
object WebOsDriver : RemoteDriver {

    override val supportedTypes: Set<String> = setOf(TvStore.TYPE_WEBOS)

    private fun clientFor(context: Context, prefs: SharedPreferences, target: TvStore.Tv): WebOsClient =
        if (target.id == TvStore.activeId(prefs)) WebOsClient(context) else WebOsClient(context, pinnedTarget = target)

    fun runWithRetry(client: WebOsClient, send: () -> CommandResult): CommandResult {
        val first = send()
        if (first !is CommandResult.Error) return first
        client.forceResetConnection()
        return send()
    }

    override fun executeAction(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
        action: RemoteAction,
        deadlineMs: Long,
    ): ActionOutcome {
        val client = clientFor(context, prefs, target)
        if (action == RemoteAction.POWER) {
            val presence = run {
                val stop = client.watchPower { }
                try { client.awaitPresence(2_000, whileConnectingMs = 4_000) } finally { stop() }
            }
            if (presence is WebOsClient.Presence.NeedsPairing) {
                return ActionOutcome(false, target.name, "Accept pairing on ${target.name}")
            }
            if (presence is WebOsClient.Presence.Reported && presence.isOn) {
                val res = client.turnOff()
                return when (res) {
                    is CommandResult.Success -> ActionOutcome(true, target.name)
                    is CommandResult.NeedsPairing -> ActionOutcome(false, target.name, "Accept pairing on ${target.name}")
                    is CommandResult.Error -> ActionOutcome(false, target.name, res.message)
                }
            }
            if (presence is WebOsClient.Presence.Unknown && client.commandMaybeUp()) {
                val off = client.turnOff()
                if (off is CommandResult.Success) {
                    return ActionOutcome(true, target.name)
                }
                if (off is CommandResult.NeedsPairing) {
                    return ActionOutcome(false, target.name, "Accept pairing on ${target.name}")
                }
            }
            if (macList(target.mac).isNotEmpty()) {
                val wolOk = com.nic.lgpower.core.network.WakeOnLan.send(context, target.ip, target.mac)
                return if (wolOk) ActionOutcome(true, target.name, wolSent = true)
                else ActionOutcome(false, target.name, "Invalid MAC address for ${target.name}")
            }
            return ActionOutcome(false, target.name, "Can't reach ${target.name}")
        }
        val res = runWithRetry(client) {
            when (action) {
                RemoteAction.MUTE -> client.muteToggle()
                RemoteAction.VOL_UP -> client.volumeUp()
                RemoteAction.VOL_DOWN -> client.volumeDown()
                RemoteAction.CH_UP -> client.channelUp()
                RemoteAction.CH_DOWN -> client.channelDown()
                RemoteAction.PREV_TRACK,
                RemoteAction.REWIND -> client.pressKey("REWIND")
                RemoteAction.PLAY_PAUSE -> client.pressKey("PLAY")
                RemoteAction.STOP -> client.pressKey("STOP")
                RemoteAction.NEXT_TRACK,
                RemoteAction.FAST_FORWARD -> client.pressKey("FASTFORWARD")
                RemoteAction.OK -> client.pressEnter()
                RemoteAction.BACK -> client.pressKey("BACK")
                RemoteAction.HOME -> client.pressKey("HOME")
                RemoteAction.MENU -> client.pressKey("MENU")
                RemoteAction.INPUT -> client.pressKey("HOME")
                RemoteAction.UP -> client.pressUp()
                RemoteAction.DOWN -> client.pressDown()
                RemoteAction.LEFT -> client.pressLeft()
                RemoteAction.RIGHT -> client.pressRight()
                RemoteAction.CAPTIONS -> client.pressKey("CC")
                RemoteAction.TV_GUIDE -> client.pressKey("GUIDE")
                RemoteAction.POWER,
                RemoteAction.AMBIENT,
                RemoteAction.INSTANT_REPLAY,
                RemoteAction.FIND_REMOTE,
                RemoteAction.SEARCH,
                RemoteAction.DEVICE_SETTINGS,
                RemoteAction.OPEN_PAD,
                RemoteAction.KEYBOARD,
                RemoteAction.KEY_SHORTCUTS,
                RemoteAction.APP_SHORTCUTS -> CommandResult.Success
            }
        }
        return when (res) {
            is CommandResult.Success -> ActionOutcome(true, target.name)
            is CommandResult.NeedsPairing -> ActionOutcome(false, target.name, "Accept pairing on ${target.name}")
            is CommandResult.Error -> ActionOutcome(false, target.name, res.message)
        }
    }

    override fun sendRemoteKey(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
        key: RemoteKey,
    ): CommandResult {
        val client = clientFor(context, prefs, target)
        val res = when (key) {
            RemoteKey.UP -> client.pressUp()
            RemoteKey.DOWN -> client.pressDown()
            RemoteKey.LEFT -> client.pressLeft()
            RemoteKey.RIGHT -> client.pressRight()
            RemoteKey.OK -> client.pressEnter()
            RemoteKey.HOME -> client.pressKey("HOME")
            RemoteKey.BACK -> client.pressKey("BACK")
            RemoteKey.BACK_LONG, RemoteKey.EXIT -> client.pressKey("EXIT")
            RemoteKey.MENU -> client.pressKey("MENU")
            RemoteKey.MENU_LONG -> client.pressKey("HOME")
            RemoteKey.VOL_UP -> client.volumeUp()
            RemoteKey.VOL_DOWN -> client.volumeDown()
            RemoteKey.MUTE -> client.muteToggle()
            RemoteKey.CH_UP -> client.channelUp()
            RemoteKey.CH_DOWN -> client.channelDown()
            RemoteKey.RED -> client.pressKey("RED")
            RemoteKey.GREEN -> client.pressKey("GREEN")
            RemoteKey.YELLOW -> client.pressKey("YELLOW")
            RemoteKey.BLUE -> client.pressKey("BLUE")
            RemoteKey.REWIND -> client.pressKey("REWIND")
            RemoteKey.PLAY, RemoteKey.PLAY_PAUSE -> client.pressKey("PLAY")
            RemoteKey.PAUSE -> client.pressKey("PAUSE")
            RemoteKey.STOP -> client.pressKey("STOP")
            RemoteKey.FAST_FORWARD -> client.pressKey("FASTFORWARD")
            RemoteKey.CAPTIONS -> client.pressKey("CC")
            RemoteKey.INFO -> client.pressKey("INFO")
            RemoteKey.GUIDE -> client.pressKey("GUIDE")
            RemoteKey.OSD, RemoteKey.AUDIO_TRACK, RemoteKey.AMBIENT,
            RemoteKey.INSTANT_REPLAY, RemoteKey.FIND_REMOTE,
            RemoteKey.SEARCH, RemoteKey.DEVICE_SETTINGS -> CommandResult.Success
        }
        return res
    }

    override fun sendText(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
        text: String,
    ): CommandResult {
        val client = clientFor(context, prefs, target)
        return when (val r = client.typeText(text)) {
            WebOsClient.TypeResult.Typed -> CommandResult.Success
            WebOsClient.TypeResult.NeedsPairing -> CommandResult.NeedsPairing
            WebOsClient.TypeResult.Refused -> client.openInBrowser(
                "https://www.google.com/search?q=${java.net.URLEncoder.encode(text, "UTF-8")}"
            )
            is WebOsClient.TypeResult.Failed -> CommandResult.Error(r.message)
        }
    }

    override fun listInputs(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
    ): Pair<List<com.nic.lgpower.core.DeviceInputSource>, String?> {
        val res = clientFor(context, prefs, target).getExternalInputList()
        if (res.first.isNotEmpty()) {
            com.nic.lgpower.devices.common.TvHdmiLink.cacheInputsForTv(prefs, target.id, res.first)
        }
        return res
    }

    override fun switchInput(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
        inputId: String,
    ): CommandResult {
        val client = clientFor(context, prefs, target)
        return (if (inputId.isBlank()) client.pressKey("HOME") else client.switchInput(inputId))
    }

    override fun listApps(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
    ): Pair<List<DeviceApp>, String?> =
        clientFor(context, prefs, target).listApps()

    override fun sendDigit(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
        digit: Int,
    ): CommandResult {
        if (digit !in 0..9) return CommandResult.Error("Invalid digit $digit")
        return clientFor(context, prefs, target).pressKey("$digit")
    }

    override fun sendNumpadKey(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
        key: NumpadKey,
    ): CommandResult {
        val client = clientFor(context, prefs, target)
        val res = when (key) {
            NumpadKey.LIST -> client.pressKey("LIST")
            NumpadKey.DASH -> client.pressKey("DASH")
            NumpadKey.CH_UP -> client.channelUp()
            NumpadKey.CH_DOWN -> client.channelDown()
            NumpadKey.GUIDE -> client.pressKey("GUIDE")
            NumpadKey.INFO -> client.pressKey("INFO")
            NumpadKey.CC -> client.pressKey("CC")
            NumpadKey.EXIT -> client.pressKey("EXIT")
            NumpadKey.ENTER -> client.pressEnter()
            NumpadKey.LIVE_TV -> client.launchApp("com.webos.app.livetv")
        }
        return res
    }

    override fun launchApp(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
        appId: String,
        appTitle: String,
    ): ActionOutcome {
        val label = appTitle.ifBlank { appId }
        val client = clientFor(context, prefs, target)
        val res = runWithRetry(client) { client.launchApp(appId) }
        val err = when (res) {
            CommandResult.Success -> null
            CommandResult.NeedsPairing -> "Accept pairing on ${target.name}"
            is CommandResult.Error -> res.message.ifBlank { "Could not launch $label" }
        }
        return ActionOutcome(err == null, target.name, err)
    }

    override fun loadShortcuts(context: Context, target: TvStore.Tv): List<DeviceApp> {
        val prefs = AppPrefs.get(context)
        if (target.id == TvStore.activeId(prefs)) {
            return WebOsClient(context).loadShortcuts()
        }
        val raw = prefs.getString(TvStore.shortcutsKeyFor(target.id), null)
            ?: return WebOsClient(context, pinnedTarget = target).loadShortcuts()
        return parseShortcutsJson(raw)
    }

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
        clientFor(context, prefs, target).getVolume()?.let {
            com.nic.lgpower.devices.VolumeSnapshot(it.volume, it.muted)
        }

    override fun setScreenOff(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
        off: Boolean,
    ): CommandResult {
        val client = clientFor(context, prefs, target)
        val res = runWithRetry(client) { if (off) client.turnOffScreen() else client.turnOnScreen() }
        return res
    }

    override fun setAudioOutput(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
        outputId: String,
    ): CommandResult = clientFor(context, prefs, target).setSoundOutput(outputId)

    override fun switchLinkedHdmi(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
        hdmiId: String,
    ): Triple<Boolean, Boolean, String> {
        val label = com.nic.lgpower.devices.common.TvHdmiLink.hdmiLabel(hdmiId)
        val (res, alreadyOn) = WebOsClient(context.applicationContext)
            .switchInputForLinkedTv(target.ip, target.clientKey, hdmiId)
        return when (res) {
            is CommandResult.Success ->
                if (alreadyOn) Triple(true, false, "${target.name} is already on $label")
                else Triple(true, true, "Switched ${target.name} to $label")
            is CommandResult.NeedsPairing -> Triple(false, false, "${target.name} needs pairing")
            is CommandResult.Error -> Triple(false, false, res.message)
        }
    }

    override fun disconnectIdle(context: Context) {
        WebOsClient(context.applicationContext).forceResetConnection()
    }

    override fun hasLiveSession(context: Context, target: TvStore.Tv): Boolean =
        WebOsClient.isLiveConnectedTo(target.ip)

    override fun probePorts(target: TvStore.Tv): IntArray = intArrayOf(WebOsClient.TV_PORT)

    internal fun parseShortcutsJson(raw: String): List<DeviceApp> =
        com.nic.lgpower.core.DeviceShortcutCodec.parse(raw)
}
