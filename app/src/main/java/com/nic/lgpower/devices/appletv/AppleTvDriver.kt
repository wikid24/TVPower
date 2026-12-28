package com.nic.lgpower.devices.appletv

import android.content.Context
import android.content.SharedPreferences
import com.nic.lgpower.core.CommandResult
import com.nic.lgpower.core.DeviceApp
import com.nic.lgpower.core.TvStore
import com.nic.lgpower.devices.ActionOutcome
import com.nic.lgpower.devices.LiveDeviceSnapshot
import com.nic.lgpower.devices.RemoteAction
import com.nic.lgpower.devices.RemoteDriver
import com.nic.lgpower.devices.RemoteKey
import com.nic.lgpower.devices.common.DeviceShortcutStore

/**
 * [RemoteDriver] implementation for Apple TV (tvOS Companion Link over `_companion-link._tcp.`).
 */
object AppleTvDriver : RemoteDriver {

    override val supportedTypes: Set<String> = setOf(TvStore.TYPE_APPLE_TV)

    private fun withClient(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
        block: (CompanionClient) -> Unit,
    ): CommandResult {
        var attempt = 0
        while (attempt < 2) {
            val forceReconnect = attempt > 0
            val (client, status) = AppleTvSessionManager.getOrConnect(context, prefs, target, forceReconnect)
            if (client == null) {
                return when (status) {
                    AppleTvSessionManager.Status.NEEDS_PAIRING -> CommandResult.NeedsPairing
                    else -> CommandResult.Error("Could not reach ${target.name}")
                }
            }
            try {
                block(client)
                return CommandResult.Success
            } catch (e: PairingException) {
                return if (e.errorCode == TlvErrorCode.AUTHENTICATION) {
                    CommandResult.NeedsPairing
                } else {
                    CommandResult.Error(e.message ?: "Apple TV pairing error")
                }
            } catch (e: CompanionCommandException) {
                return CommandResult.Error(e.message ?: "Command rejected by ${target.name}")
            } catch (e: java.io.IOException) {
                // Half-open TCP socket or rebooted Apple TV port — tear down and retry once with Bonjour heal
                client.close()
                if (attempt == 0) {
                    attempt++
                    continue
                }
                return CommandResult.Error(e.message ?: "Command failed on ${target.name}")
            } catch (e: Exception) {
                return CommandResult.Error(e.message ?: "Command failed on ${target.name}")
            }
        }
        return CommandResult.Error("Could not reach ${target.name}")
    }

    override fun executeAction(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
        action: RemoteAction,
        deadlineMs: Long,
    ): ActionOutcome {
        val res = when (action) {
            RemoteAction.POWER -> togglePower(context, prefs, target)
            RemoteAction.VOL_UP -> withClient(context, prefs, target) { it.pressButton(AppleTvHidCommand.VOLUME_UP) }
            RemoteAction.VOL_DOWN -> withClient(context, prefs, target) { it.pressButton(AppleTvHidCommand.VOLUME_DOWN) }
            RemoteAction.PREV_TRACK -> withClient(context, prefs, target) { it.mediaControl(AppleTvMediaCommand.PREVIOUS_TRACK) }
            RemoteAction.REWIND -> withClient(context, prefs, target) { it.skipBy(-10.0) }
            RemoteAction.PLAY_PAUSE -> withClient(context, prefs, target) { it.pressButton(AppleTvHidCommand.PLAY_PAUSE) }
            RemoteAction.FAST_FORWARD -> withClient(context, prefs, target) { it.skipBy(10.0) }
            RemoteAction.NEXT_TRACK -> withClient(context, prefs, target) { it.mediaControl(AppleTvMediaCommand.NEXT_TRACK) }
            RemoteAction.OK -> withClient(context, prefs, target) { it.tapSelect() }
            RemoteAction.BACK -> withClient(context, prefs, target) { it.pressButton(AppleTvHidCommand.MENU) }
            RemoteAction.HOME -> withClient(context, prefs, target) { it.pressButton(AppleTvHidCommand.HOME) }
            RemoteAction.MENU -> withClient(context, prefs, target) { it.pressButton(AppleTvHidCommand.MENU) }
            RemoteAction.UP -> withClient(context, prefs, target) { it.pressButton(AppleTvHidCommand.UP) }
            RemoteAction.DOWN -> withClient(context, prefs, target) { it.pressButton(AppleTvHidCommand.DOWN) }
            RemoteAction.LEFT -> withClient(context, prefs, target) { it.pressButton(AppleTvHidCommand.LEFT) }
            RemoteAction.RIGHT -> withClient(context, prefs, target) { it.pressButton(AppleTvHidCommand.RIGHT) }
            RemoteAction.CH_UP -> withClient(context, prefs, target) { it.pressButton(AppleTvHidCommand.CHANNEL_INCREMENT) }
            RemoteAction.CH_DOWN -> withClient(context, prefs, target) { it.pressButton(AppleTvHidCommand.CHANNEL_DECREMENT) }
            RemoteAction.TV_GUIDE -> withClient(context, prefs, target) { it.pressButton(AppleTvHidCommand.GUIDE) }
            RemoteAction.SEARCH -> withClient(context, prefs, target) { it.pressButton(AppleTvHidCommand.SIRI) }
            RemoteAction.MUTE,
            RemoteAction.STOP,
            RemoteAction.INPUT,
            RemoteAction.CAPTIONS,
            RemoteAction.AMBIENT,
            RemoteAction.INSTANT_REPLAY,
            RemoteAction.FIND_REMOTE,
            RemoteAction.DEVICE_SETTINGS,
            RemoteAction.OPEN_PAD,
            RemoteAction.KEYBOARD,
            RemoteAction.KEY_SHORTCUTS,
            RemoteAction.APP_SHORTCUTS -> CommandResult.Success
        }
        return when (res) {
            CommandResult.Success -> ActionOutcome(true, target.name)
            CommandResult.NeedsPairing -> ActionOutcome(false, target.name, "Re-pair ${target.name} in Settings")
            is CommandResult.Error -> ActionOutcome(false, target.name, res.message)
        }
    }

    override fun sendRemoteKey(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
        key: RemoteKey,
    ): CommandResult = withClient(context, prefs, target) { client ->
        when (key) {
            RemoteKey.UP -> client.pressButton(AppleTvHidCommand.UP)
            RemoteKey.DOWN -> client.pressButton(AppleTvHidCommand.DOWN)
            RemoteKey.LEFT -> client.pressButton(AppleTvHidCommand.LEFT)
            RemoteKey.RIGHT -> client.pressButton(AppleTvHidCommand.RIGHT)
            RemoteKey.OK -> client.tapSelect()
            RemoteKey.HOME -> client.pressButton(AppleTvHidCommand.HOME)
            RemoteKey.BACK, RemoteKey.EXIT, RemoteKey.MENU -> client.pressButton(AppleTvHidCommand.MENU)
            RemoteKey.BACK_LONG -> client.holdButton(AppleTvHidCommand.MENU)
            RemoteKey.MENU_LONG -> client.holdButton(AppleTvHidCommand.HOME)
            RemoteKey.VOL_UP -> client.pressButton(AppleTvHidCommand.VOLUME_UP)
            RemoteKey.VOL_DOWN -> client.pressButton(AppleTvHidCommand.VOLUME_DOWN)
            RemoteKey.CH_UP -> client.pressButton(AppleTvHidCommand.CHANNEL_INCREMENT)
            RemoteKey.CH_DOWN -> client.pressButton(AppleTvHidCommand.CHANNEL_DECREMENT)
            RemoteKey.PLAY -> client.mediaControl(AppleTvMediaCommand.PLAY)
            RemoteKey.PAUSE -> client.mediaControl(AppleTvMediaCommand.PAUSE)
            RemoteKey.PLAY_PAUSE -> client.pressButton(AppleTvHidCommand.PLAY_PAUSE)
            RemoteKey.REWIND -> client.skipBy(-10.0)
            RemoteKey.FAST_FORWARD -> client.skipBy(10.0)
            RemoteKey.GUIDE -> client.pressButton(AppleTvHidCommand.GUIDE)
            RemoteKey.SEARCH -> client.pressButton(AppleTvHidCommand.SIRI)
            RemoteKey.AMBIENT -> client.pressButton(AppleTvHidCommand.SCREENSAVER)
            RemoteKey.MUTE,
            RemoteKey.STOP,
            RemoteKey.RED, RemoteKey.GREEN, RemoteKey.YELLOW, RemoteKey.BLUE,
            RemoteKey.CAPTIONS, RemoteKey.INFO, RemoteKey.OSD, RemoteKey.AUDIO_TRACK,
            RemoteKey.INSTANT_REPLAY, RemoteKey.FIND_REMOTE, RemoteKey.DEVICE_SETTINGS -> Unit
        }
    }

    /** Sends a long-press Select (opens app edit / context menu on tvOS). */
    fun sendSelectHold(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
    ): CommandResult = withClient(context, prefs, target) { it.holdButton(AppleTvHidCommand.SELECT) }

    /** Sends a long-press Home (opens tvOS Control Center). */
    fun sendHomeHold(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
    ): CommandResult = withClient(context, prefs, target) { it.holdButton(AppleTvHidCommand.HOME) }

    private fun sendTextInternal(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
        text: String,
        clearPrevious: Boolean,
    ): CommandResult {
        var sent = false
        val res = withClient(context, prefs, target) { client ->
            sent = client.sendText(text, clearPrevious = clearPrevious)
        }
        if (res != CommandResult.Success) return res
        return if (sent) {
            CommandResult.Success
        } else {
            CommandResult.Error("Focus a text box on ${target.name} first")
        }
    }

    /** Replaces or clears the currently focused tvOS text field via RTI (`clearPrevious = true`). */
    fun replaceText(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
        text: String,
    ): CommandResult = sendTextInternal(context, prefs, target, text, clearPrevious = true)

    override fun sendText(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
        text: String,
    ): CommandResult = sendTextInternal(context, prefs, target, text, clearPrevious = false)

    override fun togglePower(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
    ): CommandResult = withClient(context, prefs, target) { client ->
        val state = client.fetchAttentionState() ?: client.systemStatus
        if (state == AppleTvSystemStatus.ASLEEP) {
            client.wake()
        } else {
            client.sleep()
        }
    }

    override fun listApps(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
    ): Pair<List<DeviceApp>, String?> {
        val (client, status) = AppleTvSessionManager.getOrConnect(context, prefs, target)
        if (client == null) {
            val err = if (status == AppleTvSessionManager.Status.NEEDS_PAIRING) {
                "Re-pair ${target.name} in Settings"
            } else {
                "Could not reach ${target.name}"
            }
            return emptyList<DeviceApp>() to err
        }
        return try {
            val apps = client.appList().entries
                .map { (bundleId, name) -> DeviceApp(bundleId, name) }
                .sortedBy { it.title.lowercase() }
            apps to null
        } catch (e: Exception) {
            emptyList<DeviceApp>() to (e.message ?: "Could not load apps from ${target.name}")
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
        val res = withClient(context, prefs, target) { it.launchApp(appId) }
        return when (res) {
            CommandResult.Success -> ActionOutcome(true, target.name)
            CommandResult.NeedsPairing -> ActionOutcome(false, target.name, "Re-pair ${target.name} in Settings")
            is CommandResult.Error -> ActionOutcome(false, target.name, res.message.ifBlank { "Could not launch $label" })
        }
    }

    override fun loadShortcuts(context: Context, target: TvStore.Tv): List<DeviceApp> =
        DeviceShortcutStore.loadForDevice(com.nic.lgpower.core.AppPrefs.get(context), target.id)

    override fun probeStatus(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
        forceReconnect: Boolean,
    ): RemoteDriver.ProbeStatus {
        if (!forceReconnect && AppleTvSessionManager.currentClientFor(target.id) != null) {
            return RemoteDriver.ProbeStatus.Connected
        }
        val (_, status) = AppleTvSessionManager.getOrConnect(context, prefs, target, forceReconnect)
        return when (status) {
            AppleTvSessionManager.Status.CONNECTED -> RemoteDriver.ProbeStatus.Connected
            AppleTvSessionManager.Status.NEEDS_PAIRING ->
                RemoteDriver.ProbeStatus.NeedsPairing(RemoteDriver.ProbeReason.REPAIR_APPLE_TV)
            else -> RemoteDriver.ProbeStatus.Disconnected()
        }
    }

    override fun pollLiveState(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
    ): LiveDeviceSnapshot = LiveDeviceSnapshot(
        status = probeStatus(context, prefs, target, forceReconnect = false),
        nextPollDelayMs = 5_000L,
    )

    override fun disconnectIdle(context: Context) {
        AppleTvSessionManager.disconnectShared()
    }

    override fun hasLiveSession(context: Context, target: TvStore.Tv): Boolean =
        AppleTvSessionManager.currentClientFor(target.id) != null

    override fun probePorts(target: TvStore.Tv): IntArray {
        val (_, port) = AppleTvCredentialsStore.parseHostPort(target.ip)
        return if (port in 1..65535) intArrayOf(port) else intArrayOf(49152)
    }
}
