package com.nic.lgpower.ui.widgets

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.hardware.ConsumerIrManager
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.nic.lgpower.R
import com.nic.lgpower.core.AppExecutors
import com.nic.lgpower.core.AppPrefs
import com.nic.lgpower.core.HeadlessIdleReaper
import com.nic.lgpower.core.TvStore
import com.nic.lgpower.core.network.HomeNetworkDetector
import com.nic.lgpower.devices.androidtv.ShieldClient
import com.nic.lgpower.devices.pc.BluetoothHidClient
import com.nic.lgpower.devices.pc.PcShortcutStore
import com.nic.lgpower.devices.roku.RokuClient
import com.nic.lgpower.devices.samsung.SamsungProto
import com.nic.lgpower.devices.smarthome.SmartCommand
import com.nic.lgpower.devices.smarthome.SmartHomeStore
import com.nic.lgpower.devices.webos.LgIrCodes
import com.nic.lgpower.devices.webos.WebOsClient
import com.nic.lgpower.quickaccess.BluetoothWidgetService
import com.nic.lgpower.quickaccess.QuickAccessPrefs
import com.nic.lgpower.quickaccess.QuickActionExecutor
import com.nic.lgpower.ui.main.MainActivity
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Single non-exported headless [BroadcastReceiver] that executes every home-screen widget tap
 * silently in the background via [goAsync] + [AppExecutors.io] — zero translucent activity flash
 * and zero background battery drain (all opened sockets are automatically reaped by
 * [HeadlessIdleReaper] once idle).
 */
class WidgetActionReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        val appCtx = context.applicationContext
        val prefs = AppPrefs.get(appCtx)

        runCatching {
            val vibrator = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
                appCtx.getSystemService(android.os.VibratorManager::class.java)?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                appCtx.getSystemService(Vibrator::class.java)
            }
            vibrator?.vibrate(VibrationEffect.createOneShot(35, VibrationEffect.DEFAULT_AMPLITUDE))
        }

        if (action == ACTION_OPEN_REMOTE) {
            val targetId = intent.getStringExtra(EXTRA_TARGET_ID).orEmpty()
            if (targetId.isNotBlank() && TvStore.list(prefs).any { it.id == targetId }) {
                TvStore.switchTo(prefs, targetId)
                QuickAccessPrefs.notifyActiveDeviceChanged(appCtx, prefs)
            }
            val launch = Intent(appCtx, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            }
            appCtx.startActivity(launch)
            return
        }

        // Dynamic "Follow active device" widgets may switch to a Bluetooth PC before re-rendering.
        // Forward Bluetooth PC commands to BluetoothWidgetService so AOSP HidDeviceService sees
        // foreground-service importance and allows registerApp() / sendReport().
        if (tryForwardBluetoothToService(appCtx, prefs, action, intent)) {
            return
        }

        val pending = goAsync()
        val finished = AtomicBoolean(false)
        val finishBroadcast = Runnable {
            if (finished.compareAndSet(false, true)) {
                runCatching { pending.finish() }
            }
        }
        // Never let a stalled LAN socket hold Android's BroadcastQueue open past 4.5s
        // (which causes Android 14+ to queue/freeze subsequent widget taps until app focus).
        val deadlineMs = System.currentTimeMillis() + 4_000L
        mainHandler.postDelayed(finishBroadcast, 4_500L)
        val queueKey = when (action) {
            ACTION_LIGHTS_POWER, ACTION_LIGHTS_SCENE ->
                "lights:${intent.getStringExtra(EXTRA_PROFILE_ID).orEmpty()}"
            else ->
                intent.getStringExtra(EXTRA_TARGET_ID).orEmpty().ifBlank { TvStore.activeId(prefs).orEmpty() }
        }
        AppExecutors.forDevice(queueKey) {
            HeadlessIdleReaper.onBackgroundCommandStarted(appCtx)
            try {
                val errorMsg: String? = when (action) {
                    ACTION_DEVICE_CMD -> {
                        val targetId = intent.getStringExtra(EXTRA_TARGET_ID).orEmpty()
                        val cmd = WidgetCommand.fromId(intent.getStringExtra(EXTRA_CMD_ID))
                        if (cmd != null) executeDeviceCommand(appCtx, prefs, targetId, cmd, deadlineMs) else null
                    }
                    ACTION_LAUNCH_APP -> {
                        val targetId = intent.getStringExtra(EXTRA_TARGET_ID).orEmpty()
                        val appId = intent.getStringExtra(EXTRA_APP_ID).orEmpty()
                        val appTitle = intent.getStringExtra(EXTRA_APP_TITLE).orEmpty()
                        if (appId.isNotBlank()) executeLaunchApp(appCtx, prefs, targetId, appId, appTitle) else null
                    }
                    ACTION_PC_KEY_SHORTCUT -> {
                        val targetId = intent.getStringExtra(EXTRA_TARGET_ID).orEmpty()
                        val spec = intent.getStringExtra(EXTRA_SHORTCUT_SPEC).orEmpty()
                        val label = intent.getStringExtra(EXTRA_SHORTCUT_LABEL).orEmpty()
                        if (spec.isNotBlank()) {
                            val outcome = QuickActionExecutor.executePcShortcut(appCtx, prefs, targetId, spec, label)
                            if (outcome.ok) null else outcome.message
                        } else null
                    }
                    ACTION_LIGHTS_POWER -> {
                        val profileId = intent.getStringExtra(EXTRA_PROFILE_ID).orEmpty()
                        val groupId = intent.getStringExtra(EXTRA_GROUP_ID).orEmpty()
                        val mode = LightsPowerMode.fromId(intent.getStringExtra(EXTRA_LIGHTS_MODE))
                        executeLightsPower(appCtx, prefs, profileId, groupId, mode)
                    }
                    ACTION_LIGHTS_SCENE -> {
                        val profileId = intent.getStringExtra(EXTRA_PROFILE_ID).orEmpty()
                        val groupId = intent.getStringExtra(EXTRA_GROUP_ID).orEmpty()
                        val sceneId = intent.getStringExtra(EXTRA_SCENE_ID).orEmpty()
                        executeLightsScene(appCtx, prefs, profileId, groupId, sceneId)
                    }
                    else -> null
                }
                if (!errorMsg.isNullOrBlank()) {
                    mainHandler.post {
                        Toast.makeText(appCtx, errorMsg, Toast.LENGTH_LONG).show()
                    }
                }
            } finally {
                HeadlessIdleReaper.onBackgroundCommandFinished(appCtx)
                mainHandler.removeCallbacks(finishBroadcast)
                finishBroadcast.run()
            }
        }
    }

    private fun executeDeviceCommand(
        context: Context,
        prefs: SharedPreferences,
        targetId: String,
        cmd: WidgetCommand,
        deadlineMs: Long = 0L,
    ): String? {
        val mappedMini = toMiniAction(cmd)

        if (cmd.opensQuickPad) {
            val mode = when (cmd) {
                WidgetCommand.KEYBOARD -> QuickAccessPrefs.PadStartMode.KEYBOARD
                WidgetCommand.KEY_SHORTCUTS -> QuickAccessPrefs.PadStartMode.SHORTCUTS
                WidgetCommand.APP_SHORTCUTS -> QuickAccessPrefs.PadStartMode.APPS
                else -> QuickAccessPrefs.PadStartMode.AUTO
            }
            context.startActivity(com.nic.lgpower.ui.quickpad.QuickPadActivity.createIntent(context, targetId, mode))
            return null
        }

        val target = QuickAccessPrefs.resolveControllableDevice(prefs, targetId)
            ?: return context.getString(R.string.quickpad_no_device)
        val isActive = target.id == TvStore.activeId(prefs)

        if (mappedMini != null) {
            val outcome = QuickActionExecutor.executeAction(context, prefs, targetId, mappedMini, deadlineMs)
            if (outcome.ok) return null
            if (cmd == WidgetCommand.POWER && tryIrPowerFallback(context, target)) return null
            if (cmd == WidgetCommand.OK && TvStore.isLgTv(target) && tryIrOkFallback(context)) return null
            return outcome.message
        }

        if (cmd == WidgetCommand.SCREEN_OFF) {
            if (target.type == TvStore.TYPE_SONY) {
                val sony = if (isActive) com.nic.lgpower.devices.sony.SonyClient(context)
                else com.nic.lgpower.devices.sony.SonyClient(context, pinnedTarget = target)
                val currentlyOff = sony.isScreenOff() == true
                val res = sony.setScreenOff(!currentlyOff)
                WidgetConnectionStatus.recordResult(context, target.id, connected = (res is com.nic.lgpower.core.CommandResult.Success))
                return when (res) {
                    com.nic.lgpower.core.CommandResult.Success -> null
                    com.nic.lgpower.core.CommandResult.NeedsPairing -> "Check Pre-Shared Key on ${target.name}"
                    is com.nic.lgpower.core.CommandResult.Error -> res.message
                }
            }
            if (!TvStore.isLgTv(target)) return context.getString(R.string.widget_screen_off_lg_only)
            val client = if (isActive) WebOsClient(context) else WebOsClient(context, pinnedTarget = target)
            val res = QuickActionExecutor.runActiveLgWithRetry(client) { client.turnOffScreen() }
            WidgetConnectionStatus.recordResult(context, target.id, connected = (res is WebOsClient.Result.Success))
            return webOsError(context, res, target.name)
        }
        return null
    }

    private fun tryForwardBluetoothToService(
        appCtx: Context,
        prefs: SharedPreferences,
        action: String,
        intent: Intent,
    ): Boolean {
        if (!BluetoothHidClient.isSupported() || !BluetoothHidClient.hasConnectPermission(appCtx)) return false
        val targetId = intent.getStringExtra(EXTRA_TARGET_ID).orEmpty()
        val target = QuickAccessPrefs.resolveControllableDevice(prefs, targetId) ?: return false
        if (!TvStore.isBtPc(target)) return false
        val svcIntent = when (action) {
            ACTION_DEVICE_CMD -> {
                val cmd = WidgetCommand.fromId(intent.getStringExtra(EXTRA_CMD_ID)) ?: return false
                if (cmd.opensQuickPad || toMiniAction(cmd) == null) return false
                BluetoothWidgetService.createDeviceCmdIntent(appCtx, targetId, cmd, vibrate = false)
            }
            ACTION_PC_KEY_SHORTCUT -> {
                val spec = intent.getStringExtra(EXTRA_SHORTCUT_SPEC).orEmpty()
                val label = intent.getStringExtra(EXTRA_SHORTCUT_LABEL).orEmpty()
                if (spec.isBlank() || PcShortcutStore.SystemAction.fromSpec(spec) == PcShortcutStore.SystemAction.WAKE_ON_LAN) {
                    return false
                }
                BluetoothWidgetService.createPcShortcutIntent(appCtx, targetId, spec, label, vibrate = false)
            }
            else -> return false
        }
        return runCatching {
            ContextCompat.startForegroundService(appCtx, svcIntent)
            true
        }.getOrDefault(false)
    }

    private fun executeLaunchApp(
        context: Context,
        prefs: SharedPreferences,
        targetId: String,
        appId: String,
        appTitle: String,
    ): String? {
        val target = QuickAccessPrefs.resolveControllableDevice(prefs, targetId)
            ?: return context.getString(R.string.quickpad_no_device)
        val outcome = QuickActionExecutor.executeLaunchApp(context, prefs, target, appId, appTitle)
        return if (outcome.ok) null else outcome.message
    }

    private fun executeLightsPower(
        context: Context,
        prefs: SharedPreferences,
        profileId: String,
        groupId: String,
        mode: LightsPowerMode,
    ): String? {
        val (label, bulbs) = QuickActionExecutor.resolveLightBulbs(prefs, profileId, groupId)
        if (bulbs.isEmpty()) {
            return if (groupId.isNotBlank()) {
                context.getString(R.string.widget_err_group_missing)
            } else {
                context.getString(R.string.widget_err_no_lights_found)
            }
        }
        val profiles = TvStore.list(prefs).filter { TvStore.isSmartHome(it) }
        val effectiveProfileId = (profiles.firstOrNull { it.id == profileId } ?: profiles.firstOrNull())?.id.orEmpty()
        val turnOn = when (mode) {
            LightsPowerMode.ON -> true
            LightsPowerMode.OFF -> false
            LightsPowerMode.TOGGLE -> {
                val anyOn = QuickActionExecutor.queryBulbsAnyOn(context, bulbs, timeoutMs = 1_400L)
                if (anyOn == null) {
                    if (effectiveProfileId.isNotBlank()) {
                        WidgetConnectionStatus.recordResult(context, effectiveProfileId, connected = false)
                    }
                    return context.getString(R.string.widget_err_could_not_reach_fmt, label)
                }
                !anyOn
            }
        }
        val ok = QuickActionExecutor.broadcastSmartCommand(context, bulbs, SmartCommand.SetPower(turnOn))
        if (effectiveProfileId.isNotBlank()) {
            WidgetConnectionStatus.recordResult(context, effectiveProfileId, connected = ok)
        }
        return if (ok) {
            HomeNetworkDetector.recordHomeNetwork(context, prefs)
            null
        } else {
            context.getString(R.string.widget_err_could_not_reach_fmt, label)
        }
    }

    private fun executeLightsScene(
        context: Context,
        prefs: SharedPreferences,
        profileId: String,
        groupId: String,
        sceneId: String,
    ): String? {
        val profiles = TvStore.list(prefs).filter { TvStore.isSmartHome(it) }
        val profile = profiles.firstOrNull { it.id == profileId } ?: profiles.firstOrNull()
            ?: return context.getString(R.string.widget_err_no_lights_profile)
        val (_, bulbs) = QuickActionExecutor.resolveLightBulbs(prefs, profile.id, groupId)
        if (bulbs.isEmpty()) return context.getString(R.string.widget_err_no_lights_found)
        val scene = SmartHomeStore.loadScenes(prefs, profile.id).firstOrNull { it.id == sceneId }
            ?: return context.getString(R.string.widget_err_scene_missing)
        val ok = QuickActionExecutor.broadcastSmartCommand(context, bulbs, SmartCommand.ApplyScene(scene))
        WidgetConnectionStatus.recordResult(context, profile.id, connected = ok)
        return if (ok) {
            HomeNetworkDetector.recordHomeNetwork(context, prefs)
            null
        } else {
            context.getString(R.string.widget_err_could_not_reach_fmt, scene.name)
        }
    }

    private fun tryIrPowerFallback(context: Context, target: TvStore.Tv): Boolean {
        val ir = context.getSystemService(Context.CONSUMER_IR_SERVICE) as? ConsumerIrManager ?: return false
        if (!ir.hasIrEmitter()) return false
        val pattern = when {
            TvStore.isLgTv(target) -> LgIrCodes.LG_POWER_PATTERN
            TvStore.isSamsung(target) -> SamsungProto.SAMSUNG_IR_POWER_PATTERN
            else -> return false
        }
        return runCatching { ir.transmit(LgIrCodes.CARRIER_HZ, pattern); true }.getOrDefault(false)
    }

    private fun tryIrOkFallback(context: Context): Boolean {
        val ir = context.getSystemService(Context.CONSUMER_IR_SERVICE) as? ConsumerIrManager ?: return false
        if (!ir.hasIrEmitter()) return false
        return runCatching { ir.transmit(LgIrCodes.CARRIER_HZ, LgIrCodes.LG_OK_PATTERN); true }.getOrDefault(false)
    }

    private fun webOsError(context: Context, res: WebOsClient.Result, label: String): String? = when (res) {
        is WebOsClient.Result.Success -> null
        is WebOsClient.Result.NeedsPairing -> context.getString(R.string.widget_accept_pairing_fmt, label)
        is WebOsClient.Result.Error -> res.message
    }

    companion object {
        private val mainHandler by lazy { Handler(Looper.getMainLooper()) }

        internal fun toMiniAction(cmd: WidgetCommand): QuickAccessPrefs.MiniAction? = when (cmd) {
            WidgetCommand.POWER -> QuickAccessPrefs.MiniAction.POWER
            WidgetCommand.MUTE -> QuickAccessPrefs.MiniAction.MUTE
            WidgetCommand.VOL_DOWN -> QuickAccessPrefs.MiniAction.VOL_DOWN
            WidgetCommand.VOL_UP -> QuickAccessPrefs.MiniAction.VOL_UP
            WidgetCommand.CH_DOWN -> QuickAccessPrefs.MiniAction.CH_DOWN
            WidgetCommand.CH_UP -> QuickAccessPrefs.MiniAction.CH_UP
            WidgetCommand.PREV_TRACK -> QuickAccessPrefs.MiniAction.PREV_TRACK
            WidgetCommand.REWIND -> QuickAccessPrefs.MiniAction.REWIND
            WidgetCommand.PLAY_PAUSE -> QuickAccessPrefs.MiniAction.PLAY_PAUSE
            WidgetCommand.STOP -> QuickAccessPrefs.MiniAction.STOP
            WidgetCommand.FAST_FORWARD -> QuickAccessPrefs.MiniAction.FAST_FORWARD
            WidgetCommand.NEXT_TRACK -> QuickAccessPrefs.MiniAction.NEXT_TRACK
            WidgetCommand.BACK -> QuickAccessPrefs.MiniAction.BACK
            WidgetCommand.HOME -> QuickAccessPrefs.MiniAction.HOME
            WidgetCommand.MENU -> QuickAccessPrefs.MiniAction.MENU
            WidgetCommand.INPUT -> QuickAccessPrefs.MiniAction.INPUT
            WidgetCommand.UP -> QuickAccessPrefs.MiniAction.UP
            WidgetCommand.DOWN -> QuickAccessPrefs.MiniAction.DOWN
            WidgetCommand.LEFT -> QuickAccessPrefs.MiniAction.LEFT
            WidgetCommand.RIGHT -> QuickAccessPrefs.MiniAction.RIGHT
            WidgetCommand.OK -> QuickAccessPrefs.MiniAction.OK
            WidgetCommand.CAPTIONS -> QuickAccessPrefs.MiniAction.CAPTIONS
            WidgetCommand.AMBIENT -> QuickAccessPrefs.MiniAction.AMBIENT
            WidgetCommand.TV_GUIDE -> QuickAccessPrefs.MiniAction.TV_GUIDE
            WidgetCommand.INSTANT_REPLAY -> QuickAccessPrefs.MiniAction.INSTANT_REPLAY
            WidgetCommand.FIND_REMOTE -> QuickAccessPrefs.MiniAction.FIND_REMOTE
            WidgetCommand.SEARCH -> QuickAccessPrefs.MiniAction.SEARCH
            WidgetCommand.DEVICE_SETTINGS -> QuickAccessPrefs.MiniAction.DEVICE_SETTINGS
            WidgetCommand.SCREEN_OFF,
            WidgetCommand.OPEN_PAD,
            WidgetCommand.KEYBOARD,
            WidgetCommand.KEY_SHORTCUTS,
            WidgetCommand.APP_SHORTCUTS -> null
        }

        const val ACTION_DEVICE_CMD = "com.nic.lgpower.WIDGET_DEVICE_CMD"
        const val ACTION_LAUNCH_APP = "com.nic.lgpower.WIDGET_LAUNCH_APP"
        const val ACTION_PC_KEY_SHORTCUT = "com.nic.lgpower.WIDGET_PC_KEY_SHORTCUT"
        const val ACTION_LIGHTS_POWER = "com.nic.lgpower.WIDGET_LIGHTS_POWER"
        const val ACTION_LIGHTS_SCENE = "com.nic.lgpower.WIDGET_LIGHTS_SCENE"
        const val ACTION_OPEN_REMOTE = "com.nic.lgpower.WIDGET_OPEN_REMOTE"

        const val EXTRA_TARGET_ID = "target_id"
        const val EXTRA_CMD_ID = "cmd_id"
        const val EXTRA_APP_ID = "app_id"
        const val EXTRA_APP_TITLE = "app_title"
        const val EXTRA_SHORTCUT_SPEC = "shortcut_spec"
        const val EXTRA_SHORTCUT_LABEL = "shortcut_label"
        const val EXTRA_PROFILE_ID = "profile_id"
        const val EXTRA_GROUP_ID = "group_id"
        const val EXTRA_LIGHTS_MODE = "lights_mode"
        const val EXTRA_SCENE_ID = "scene_id"
    }
}
