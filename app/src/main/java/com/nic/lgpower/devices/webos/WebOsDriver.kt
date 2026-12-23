package com.nic.lgpower.devices.webos

import android.content.Context
import android.content.SharedPreferences
import com.nic.lgpower.core.AppPrefs
import com.nic.lgpower.core.CommandResult
import com.nic.lgpower.core.DeviceApp
import com.nic.lgpower.core.TvStore
import com.nic.lgpower.core.network.macList
import com.nic.lgpower.devices.NumpadKey
import com.nic.lgpower.devices.RemoteDriver
import com.nic.lgpower.devices.RemoteKey
import com.nic.lgpower.quickaccess.QuickAccessPrefs
import com.nic.lgpower.quickaccess.QuickActionExecutor

/**
 * [RemoteDriver] implementation for LG webOS Smart TVs.
 */
object WebOsDriver : RemoteDriver {

    override val supportedTypes: Set<String> = setOf(TvStore.TYPE_WEBOS)

    private fun clientFor(context: Context, prefs: SharedPreferences, target: TvStore.Tv): WebOsClient =
        if (target.id == TvStore.activeId(prefs)) WebOsClient(context) else WebOsClient(context, pinnedTarget = target)

    override fun executeAction(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
        action: QuickAccessPrefs.MiniAction,
        deadlineMs: Long,
    ): QuickActionExecutor.ActionOutcome {
        val client = clientFor(context, prefs, target)
        if (action == QuickAccessPrefs.MiniAction.POWER) {
            val presence = run {
                val stop = client.watchPower { }
                try { client.awaitPresence(2_000, whileConnectingMs = 4_000) } finally { stop() }
            }
            if (presence is WebOsClient.Presence.NeedsPairing) {
                return QuickActionExecutor.ActionOutcome(false, target.name, "Accept pairing on ${target.name}")
            }
            if (presence is WebOsClient.Presence.Reported && presence.isOn) {
                val res = client.turnOff()
                return when (res) {
                    is WebOsClient.Result.Success -> QuickActionExecutor.ActionOutcome(true, target.name)
                    is WebOsClient.Result.NeedsPairing -> QuickActionExecutor.ActionOutcome(false, target.name, "Accept pairing on ${target.name}")
                    is WebOsClient.Result.Error -> QuickActionExecutor.ActionOutcome(false, target.name, res.message)
                }
            }
            if (presence is WebOsClient.Presence.Unknown && client.commandMaybeUp()) {
                val off = client.turnOff()
                if (off is WebOsClient.Result.Success) {
                    return QuickActionExecutor.ActionOutcome(true, target.name)
                }
                if (off is WebOsClient.Result.NeedsPairing) {
                    return QuickActionExecutor.ActionOutcome(false, target.name, "Accept pairing on ${target.name}")
                }
            }
            if (macList(target.mac).isNotEmpty()) {
                val wolOk = com.nic.lgpower.core.network.WakeOnLan.send(context, target.ip, target.mac)
                return if (wolOk) QuickActionExecutor.ActionOutcome(true, target.name, wolSent = true)
                else QuickActionExecutor.ActionOutcome(false, target.name, "Invalid MAC address for ${target.name}")
            }
            return QuickActionExecutor.ActionOutcome(false, target.name, "Can't reach ${target.name}")
        }
        val res = QuickActionExecutor.runActiveLgWithRetry(client) {
                when (action) {
                    QuickAccessPrefs.MiniAction.MUTE -> client.muteToggle()
                    QuickAccessPrefs.MiniAction.VOL_UP -> client.volumeUp()
                    QuickAccessPrefs.MiniAction.VOL_DOWN -> client.volumeDown()
                    QuickAccessPrefs.MiniAction.CH_UP -> client.channelUp()
                    QuickAccessPrefs.MiniAction.CH_DOWN -> client.channelDown()
                    QuickAccessPrefs.MiniAction.PREV_TRACK,
                    QuickAccessPrefs.MiniAction.REWIND -> client.pressKey("REWIND")
                    QuickAccessPrefs.MiniAction.PLAY_PAUSE -> client.pressKey("PLAY")
                    QuickAccessPrefs.MiniAction.STOP -> client.pressKey("STOP")
                    QuickAccessPrefs.MiniAction.NEXT_TRACK,
                    QuickAccessPrefs.MiniAction.FAST_FORWARD -> client.pressKey("FASTFORWARD")
                    QuickAccessPrefs.MiniAction.OK -> client.pressEnter()
                    QuickAccessPrefs.MiniAction.BACK -> client.pressKey("BACK")
                    QuickAccessPrefs.MiniAction.HOME -> client.pressKey("HOME")
                    QuickAccessPrefs.MiniAction.MENU -> client.pressKey("MENU")
                    QuickAccessPrefs.MiniAction.INPUT -> client.pressKey("HOME")
                    QuickAccessPrefs.MiniAction.UP -> client.pressUp()
                    QuickAccessPrefs.MiniAction.DOWN -> client.pressDown()
                    QuickAccessPrefs.MiniAction.LEFT -> client.pressLeft()
                    QuickAccessPrefs.MiniAction.RIGHT -> client.pressRight()
                    QuickAccessPrefs.MiniAction.CAPTIONS -> client.pressKey("CC")
                    QuickAccessPrefs.MiniAction.TV_GUIDE -> client.pressKey("GUIDE")
                    QuickAccessPrefs.MiniAction.POWER,
                    QuickAccessPrefs.MiniAction.AMBIENT,
                    QuickAccessPrefs.MiniAction.INSTANT_REPLAY,
                    QuickAccessPrefs.MiniAction.FIND_REMOTE,
                    QuickAccessPrefs.MiniAction.SEARCH,
                    QuickAccessPrefs.MiniAction.DEVICE_SETTINGS,
                    QuickAccessPrefs.MiniAction.OPEN_PAD,
                    QuickAccessPrefs.MiniAction.KEYBOARD,
                    QuickAccessPrefs.MiniAction.KEY_SHORTCUTS,
                    QuickAccessPrefs.MiniAction.APP_SHORTCUTS -> WebOsClient.Result.Success
                }
            }
        return when (res) {
            is WebOsClient.Result.Success -> QuickActionExecutor.ActionOutcome(true, target.name)
            is WebOsClient.Result.NeedsPairing -> QuickActionExecutor.ActionOutcome(false, target.name, "Accept pairing on ${target.name}")
            is WebOsClient.Result.Error -> QuickActionExecutor.ActionOutcome(false, target.name, res.message)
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
            RemoteKey.SEARCH, RemoteKey.DEVICE_SETTINGS -> WebOsClient.Result.Success
        }
        return res.toCommandResult()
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
            ).toCommandResult()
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
            com.nic.lgpower.devices.TvHdmiLink.cacheInputsForTv(prefs, target.id, res.first)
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
        return (if (inputId.isBlank()) client.pressKey("HOME") else client.switchInput(inputId)).toCommandResult()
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
        return clientFor(context, prefs, target).pressKey("$digit").toCommandResult()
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
        return res.toCommandResult()
    }

    override fun launchApp(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
        appId: String,
        appTitle: String,
    ): QuickActionExecutor.ActionOutcome {
        val label = appTitle.ifBlank { appId }
        val client = clientFor(context, prefs, target)
        val res = QuickActionExecutor.runActiveLgWithRetry(client) { client.launchApp(appId) }
        val err = when (res) {
            WebOsClient.Result.Success -> null
            WebOsClient.Result.NeedsPairing -> "Accept pairing on ${target.name}"
            is WebOsClient.Result.Error -> res.message.ifBlank { "Could not launch $label" }
        }
        return QuickActionExecutor.ActionOutcome(err == null, target.name, err)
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
    ): CommandResult = clientFor(context, prefs, target).setVolume(level).toCommandResult()

    override fun switchLinkedHdmi(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
        hdmiId: String,
    ): Triple<Boolean, Boolean, String> {
        val label = com.nic.lgpower.devices.TvHdmiLink.hdmiLabel(hdmiId)
        val (res, alreadyOn) = WebOsClient(context.applicationContext)
            .switchInputForLinkedTv(target.ip, target.clientKey, hdmiId)
        return when (res) {
            is WebOsClient.Result.Success ->
                if (alreadyOn) Triple(true, false, "${target.name} is already on $label")
                else Triple(true, true, "Switched ${target.name} to $label")
            is WebOsClient.Result.NeedsPairing -> Triple(false, false, "${target.name} needs pairing")
            is WebOsClient.Result.Error -> Triple(false, false, res.message)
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
