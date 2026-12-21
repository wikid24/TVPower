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
import com.nic.lgpower.core.AppExecutors
import com.nic.lgpower.core.HeadlessIdleReaper
import com.nic.lgpower.core.HomeNetworkDetector
import com.nic.lgpower.core.TvStore
import com.nic.lgpower.devices.androidtv.ShieldClient
import com.nic.lgpower.devices.androidtv.ShieldProto
import com.nic.lgpower.devices.pc.HidProtocol
import com.nic.lgpower.devices.roku.RokuClient
import com.nic.lgpower.devices.roku.RokuProto
import com.nic.lgpower.devices.samsung.SamsungProto
import com.nic.lgpower.devices.samsung.SamsungTvClient
import com.nic.lgpower.devices.smarthome.SmartCommand
import com.nic.lgpower.devices.smarthome.SmartHomeStore
import com.nic.lgpower.devices.webos.LgIrCodes
import com.nic.lgpower.devices.webos.WebOsClient
import com.nic.lgpower.quickaccess.QuickAccessPrefs
import com.nic.lgpower.quickaccess.QuickActionExecutor
import com.nic.lgpower.ui.main.MainActivity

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
        val prefs = appCtx.getSharedPreferences("webos", Context.MODE_PRIVATE)

        runCatching {
            appCtx.getSystemService(Vibrator::class.java)
                ?.vibrate(VibrationEffect.createOneShot(35, VibrationEffect.DEFAULT_AMPLITUDE))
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

        val pending = goAsync()
        AppExecutors.io {
            try {
                val errorMsg: String? = when (action) {
                    ACTION_DEVICE_CMD -> {
                        val targetId = intent.getStringExtra(EXTRA_TARGET_ID).orEmpty()
                        val cmd = WidgetCommand.fromId(intent.getStringExtra(EXTRA_CMD_ID))
                        if (cmd != null) executeDeviceCommand(appCtx, prefs, targetId, cmd) else null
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
                HeadlessIdleReaper.touchBackgroundActivity(appCtx)
                pending.finish()
            }
        }
    }

    private fun executeDeviceCommand(
        context: Context,
        prefs: SharedPreferences,
        targetId: String,
        cmd: WidgetCommand,
    ): String? {
        val mappedMini: QuickAccessPrefs.MiniAction? = when (cmd) {
            WidgetCommand.POWER -> QuickAccessPrefs.MiniAction.POWER
            WidgetCommand.MUTE -> QuickAccessPrefs.MiniAction.MUTE
            WidgetCommand.VOL_DOWN -> QuickAccessPrefs.MiniAction.VOL_DOWN
            WidgetCommand.VOL_UP -> QuickAccessPrefs.MiniAction.VOL_UP
            WidgetCommand.PREV_TRACK -> QuickAccessPrefs.MiniAction.PREV_TRACK
            WidgetCommand.PLAY_PAUSE -> QuickAccessPrefs.MiniAction.PLAY_PAUSE
            WidgetCommand.NEXT_TRACK -> QuickAccessPrefs.MiniAction.NEXT_TRACK
            WidgetCommand.BACK -> QuickAccessPrefs.MiniAction.BACK
            WidgetCommand.HOME -> QuickAccessPrefs.MiniAction.HOME
            WidgetCommand.MENU -> QuickAccessPrefs.MiniAction.MENU
            WidgetCommand.INPUT -> QuickAccessPrefs.MiniAction.INPUT
            WidgetCommand.UP -> QuickAccessPrefs.MiniAction.UP
            WidgetCommand.DOWN -> QuickAccessPrefs.MiniAction.DOWN
            WidgetCommand.LEFT -> QuickAccessPrefs.MiniAction.LEFT
            WidgetCommand.RIGHT -> QuickAccessPrefs.MiniAction.RIGHT
            WidgetCommand.OK,
            WidgetCommand.SCREEN_OFF,
            WidgetCommand.OPEN_PAD,
            WidgetCommand.KEYBOARD,
            WidgetCommand.KEY_SHORTCUTS,
            WidgetCommand.APP_SHORTCUTS -> null
        }

        if (cmd.opensQuickPad) {
            val mode = when (cmd) {
                WidgetCommand.KEYBOARD -> QuickAccessPrefs.PadStartMode.KEYBOARD
                WidgetCommand.KEY_SHORTCUTS -> QuickAccessPrefs.PadStartMode.SHORTCUTS
                WidgetCommand.APP_SHORTCUTS -> QuickAccessPrefs.PadStartMode.APPS
                else -> QuickAccessPrefs.PadStartMode.AUTO
            }
            context.startActivity(com.nic.lgpower.quickaccess.QuickPadActivity.createIntent(context, targetId, mode))
            return null
        }

        val target = QuickAccessPrefs.resolveControllableDevice(prefs, targetId)
            ?: return "No controllable device saved"
        val isActive = target.id == TvStore.activeId(prefs)

        if (mappedMini != null) {
            val outcome = QuickActionExecutor.executeAction(context, prefs, targetId, mappedMini)
            if (outcome.ok) return null
            if (cmd == WidgetCommand.POWER && tryIrPowerFallback(context, target)) return null
            return outcome.message
        }

        if (cmd == WidgetCommand.SCREEN_OFF) {
            if (!TvStore.isLgTv(target)) return "Screen Off is supported on LG webOS TVs"
            val client = WebOsClient(context)
            val res = if (isActive && target.ip == client.tvIp) {
                QuickActionExecutor.runActiveLgWithRetry(client) { client.turnOffScreen() }
            } else {
                client.sendQuickActionToTarget(ip = target.ip, macStr = target.mac, clientKey = target.clientKey, action = "screen_off")
            }
            return webOsError(res, target.name)
        }

        // OK / Select across every supported ecosystem
        return when {
            TvStore.isRoku(target) -> webOsError(RokuClient(context).pressKey(RokuProto.KEY_SELECT, target.ip), target.name)
            TvStore.isSamsung(target) -> {
                val ok = SamsungTvClient(context).sendKeyToTarget(target.ip, target.clientKey, SamsungProto.KEY_ENTER)
                if (ok) null else "Could not reach ${target.name}"
            }
            TvStore.isAndroidTvFamily(target) -> {
                val ok = ShieldClient(context).sendKeyToTarget(target.ip, ShieldProto.KEYCODE_DPAD_CENTER, mac = target.mac)
                if (ok) null else "Could not reach ${target.name}"
            }
            TvStore.isWifiPc(target) -> {
                val wifi = QuickActionExecutor.ensureWifiPcConnected(context, target, timeoutMs = 2_000L)
                if (wifi != null) { wifi.sendKeyTap(HidProtocol.KEY_ENTER); null }
                else "${target.name} is not connected"
            }
            TvStore.isBtPc(target) -> {
                val bt = QuickActionExecutor.ensureBluetoothPcConnected(context, target)
                if (bt != null) { bt.sendKeyTap(HidProtocol.KEY_ENTER); null }
                else "${target.name} Bluetooth not connected"
            }
            else -> {
                val client = WebOsClient(context)
                val res = if (isActive && target.ip == client.tvIp) {
                    QuickActionExecutor.runActiveLgWithRetry(client) { client.pressEnter() }
                } else {
                    client.sendQuickActionToTarget(ip = target.ip, macStr = target.mac, clientKey = target.clientKey, action = "ok")
                }
                if (res is WebOsClient.Result.Success) null
                else if (tryIrOkFallback(context)) null
                else webOsError(res, target.name)
            }
        }
    }

    private fun executeLaunchApp(
        context: Context,
        prefs: SharedPreferences,
        targetId: String,
        appId: String,
        appTitle: String,
    ): String? {
        val target = QuickAccessPrefs.resolveControllableDevice(prefs, targetId)
            ?: return "No controllable device saved"
        val isActive = target.id == TvStore.activeId(prefs)
        val label = appTitle.ifBlank { appId }

        val err = when {
            TvStore.isRoku(target) -> webOsError(RokuClient(context).launchApp(appId, target.ip), label)
            TvStore.isSamsung(target) -> {
                val samsung = SamsungTvClient(context)
                val res = if (isActive && target.ip == samsung.tvIp) {
                    samsung.launchApp(appId)
                } else {
                    samsung.launchAppOnTarget(target.ip, target.clientKey, appId)
                }
                if (res is SamsungTvClient.Result.Error) "Error launching $label: ${res.message}" else null
            }
            TvStore.isAndroidTvFamily(target) -> {
                val shield = ShieldClient(context)
                val res = if (isActive && target.ip == shield.deviceIp) {
                    shield.launchApp(appId)
                } else {
                    shield.launchAppOnTarget(target, appId)
                }
                webOsError(res, label)
            }
            TvStore.isWifiPc(target) -> {
                val wifi = QuickActionExecutor.ensureWifiPcConnected(context, target)
                if (wifi != null) { wifi.launchApp(appId); null }
                else "${target.name} is not connected"
            }
            TvStore.isLgTv(target) -> {
                val client = WebOsClient(context)
                val res = if (isActive && target.ip == client.tvIp) {
                    QuickActionExecutor.runActiveLgWithRetry(client) { client.launchApp(appId) }
                } else {
                    client.sendQuickActionToTarget(ip = target.ip, macStr = target.mac, clientKey = target.clientKey, action = "launch:$appId")
                }
                webOsError(res, label)
            }
            else -> "App launching isn't supported on ${target.name}"
        }
        if (err == null && !TvStore.isBtPc(target)) {
            HomeNetworkDetector.recordHomeNetwork(context, prefs)
        }
        return err
    }

    private fun executeLightsPower(
        context: Context,
        prefs: SharedPreferences,
        profileId: String,
        groupId: String,
        mode: LightsPowerMode,
    ): String? {
        val (label, bulbs) = QuickActionExecutor.resolveLightBulbs(prefs, profileId, groupId)
        if (bulbs.isEmpty()) return "No Smart Lights found"
        val turnOn = when (mode) {
            LightsPowerMode.ON -> true
            LightsPowerMode.OFF -> false
            LightsPowerMode.TOGGLE -> !(QuickActionExecutor.queryBulbsAnyOn(context, bulbs, timeoutMs = 1_400L) ?: false)
        }
        return if (QuickActionExecutor.broadcastSmartCommand(context, bulbs, SmartCommand.SetPower(turnOn))) {
            HomeNetworkDetector.recordHomeNetwork(context, prefs)
            null
        } else {
            "Could not reach $label"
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
            ?: return "No Smart Lights profile found"
        val (_, bulbs) = QuickActionExecutor.resolveLightBulbs(prefs, profile.id, groupId)
        if (bulbs.isEmpty()) return "No Smart Lights found"
        val scene = SmartHomeStore.loadScenes(prefs, profile.id).firstOrNull { it.id == sceneId }
            ?: return "Scene no longer exists"
        return if (QuickActionExecutor.broadcastSmartCommand(context, bulbs, SmartCommand.ApplyScene(scene))) {
            HomeNetworkDetector.recordHomeNetwork(context, prefs)
            null
        } else {
            "Could not reach ${scene.name}"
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

    private fun webOsError(res: WebOsClient.Result, label: String): String? = when (res) {
        is WebOsClient.Result.Success -> null
        is WebOsClient.Result.NeedsPairing -> "Accept pairing on $label, then tap again"
        is WebOsClient.Result.Error -> res.message
    }

    companion object {
        private val mainHandler = Handler(Looper.getMainLooper())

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
