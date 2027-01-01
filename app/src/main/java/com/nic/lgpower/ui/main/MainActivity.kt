package com.nic.lgpower.ui.main

import com.nic.lgpower.ui.main.pc.*

import com.nic.lgpower.ui.main.media.*

import android.animation.ValueAnimator
import android.app.ActivityManager
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.hardware.ConsumerIrManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.animation.LinearInterpolator
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import android.app.AlertDialog
import androidx.activity.ComponentActivity
import androidx.core.widget.doAfterTextChanged
import com.nic.lgpower.BuildConfig
import com.nic.lgpower.R
import com.nic.lgpower.TestLog
import com.nic.lgpower.core.AppExecutors
import com.nic.lgpower.core.AppPrefs
import com.nic.lgpower.core.update.AppUpdater
import com.nic.lgpower.core.CommandResult
import com.nic.lgpower.core.DeviceApp
import com.nic.lgpower.core.DeviceInputSource
import com.nic.lgpower.core.HeadlessIdleReaper
import com.nic.lgpower.core.update.ReleaseNotes
import com.nic.lgpower.core.TvStore
import com.nic.lgpower.core.network.HomeNetworkDetector
import com.nic.lgpower.core.network.LowLatencyWifi
import com.nic.lgpower.devices.RemoteDriverRegistry
import com.nic.lgpower.devices.RemoteKey
import com.nic.lgpower.devices.androidtv.ShieldAdbClient
import com.nic.lgpower.devices.androidtv.ShieldClient
import com.nic.lgpower.devices.androidtv.ShieldMouseClient
import com.nic.lgpower.devices.androidtv.ShieldMouseProto
import com.nic.lgpower.devices.androidtv.ShieldProto
import com.nic.lgpower.devices.pc.BluetoothHidClient
import com.nic.lgpower.devices.pc.HidProtocol
import com.nic.lgpower.devices.common.TvHdmiLink
import com.nic.lgpower.devices.pc.PcModePrefs
import com.nic.lgpower.devices.pc.PcInputSink
import com.nic.lgpower.devices.pc.WifiPcClient
import com.nic.lgpower.devices.pc.WifiPcProto
import com.nic.lgpower.devices.roku.RokuProto
import com.nic.lgpower.devices.samsung.SamsungProto
import com.nic.lgpower.devices.samsung.SamsungClient
import com.nic.lgpower.devices.smarthome.SmartDriverRegistry
import com.nic.lgpower.devices.smarthome.SmartHomeController
import com.nic.lgpower.devices.webos.LgIrCodes
import com.nic.lgpower.devices.webos.WebOsClient
import com.nic.lgpower.devices.webos.WebOsDiscovery
import com.nic.lgpower.devices.webos.WebOsIpHeal
import com.nic.lgpower.quickaccess.NotificationMiniRemote
import com.nic.lgpower.quickaccess.QuickAccessPrefs
import com.nic.lgpower.ui.gestures.PcTouchpadGesture
import com.nic.lgpower.ui.gestures.LgTouchpadGesture
import com.nic.lgpower.ui.gestures.ShieldTouchpadGesture
import com.nic.lgpower.ui.gestures.SwipePadGesture
import com.nic.lgpower.ui.settings.SettingsActivity
import com.nic.lgpower.ui.settings.SettingsBackupUi
import com.nic.lgpower.ui.settings.showReleaseNotesDialog
import com.nic.lgpower.ui.setup.SetupActivity
import com.nic.lgpower.ui.smarthome.SmartHomePanel
import com.nic.lgpower.ui.theme.ColorUtil
import com.nic.lgpower.ui.theme.IconRenderer
import com.nic.lgpower.ui.theme.SystemBars
import com.nic.lgpower.ui.theme.ThemeConfig
import com.nic.lgpower.ui.theme.ThemeManager
import com.nic.lgpower.ui.views.LockRevealView
import com.nic.lgpower.ui.views.UiKit
import com.nic.lgpower.ui.views.showPickerSheet
import com.nic.lgpower.ui.views.showWarningSheet
import com.nic.lgpower.ui.widgets.WidgetRenderer
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

class MainActivity : ComponentActivity() {

    private var appliedLocaleTag: String = ""

    override fun attachBaseContext(newBase: android.content.Context) {
        val wrapped = com.nic.lgpower.core.AppLocaleManager.wrapContext(newBase)
        appliedLocaleTag = com.nic.lgpower.core.AppLocaleManager.getSelectedTag(wrapped)
        super.attachBaseContext(wrapped)
    }

    internal val webOsClient by lazy { WebOsClient(this) }
    internal val samsungClient by lazy { SamsungClient(this) }
    internal val kodiClient by lazy { com.nic.lgpower.devices.kodi.KodiClient(this) }
    internal val shieldClient by lazy { ShieldClient(this) }
    internal val shieldMouseClient by lazy { ShieldMouseClient.getInstance(this) }
    internal val btHid by lazy { BluetoothHidClient.getInstance(this) }
    internal val wifiPc by lazy { WifiPcClient.getInstance(this) }
    internal val airMouseSupported: Boolean by lazy {
        com.nic.lgpower.ui.gestures.AirMouseController.isSupported(this)
    }
    internal var airMouseControllerInitialized = false
    internal val airMouseController: com.nic.lgpower.ui.gestures.AirMouseController by lazy {
        airMouseControllerInitialized = true
        com.nic.lgpower.ui.gestures.AirMouseController(this) { dx, dy ->
            dispatchAirMouseMove(dx, dy)
        }.also { ctrl ->
            ctrl.setOnStateChanged {
                runOnUiThread {
                    if (!isFinishing && !isDestroyed) refreshAirMouseUi()
                }
            }
        }
    }
    internal val isAirMouseActive: Boolean
        get() = airMouseControllerInitialized && airMouseController.isActive
    internal var softKeyboardVisible: Boolean = false
    internal var airMouseTypingPulseActive: Boolean = false
    internal var airMouseTypingPulseRunnable: Runnable? = null
    internal var currentMediaNowPlaying: com.nic.lgpower.devices.media.MediaNowPlaying? = null
    internal var mediaNpLastAnchorMs: Long = 0L
    internal var mediaNpScrubbing: Boolean = false
    internal var mediaNpPollHoldoffUntilMs: Long = 0L
    internal var mediaNpTickRunnable: Runnable? = null
    internal var activeExpandedPlayerDialog: android.app.Dialog? = null
    internal var activeMediaTracksDialog: android.app.Dialog? = null
    internal var activeMediaLibraryDialog: android.app.Dialog? = null
    internal var activePcShareDialog: android.app.Dialog? = null
    internal var activePcTransferQueueDialog: android.app.Dialog? = null
    internal var activePcCancelDialog: AlertDialog? = null
    internal var pendingFileShareDeviceId: String? = null
    internal var pcTransferListener: ((com.nic.lgpower.devices.pc.PcFileTransferManager.BatchState) -> Unit)? = null
    internal var lastSeenTransferCompletionSeq: Long = 0L
    internal val pcFilePickerLauncher = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris ->
        onPcFilesPicked(uris)
    }
    internal var activeMode: ActiveDeviceMode = ActiveDeviceMode.EMPTY
    internal val samsungMode: Boolean get() = activeMode.isSamsung
    internal val rokuMode: Boolean get() = activeMode.isRoku
    internal val fireTvMode: Boolean get() = activeMode.isFireTv
    internal val appleTvMode: Boolean get() = activeMode.isAppleTv
    internal val vizioMode: Boolean get() = activeMode.isVizio
    internal val sonyMode: Boolean get() = activeMode.isSony
    internal val kodiMode: Boolean get() = activeMode.isKodi
    internal val plexMode: Boolean get() = activeMode.isPlex
    internal val jellyfinMode: Boolean get() = activeMode.isJellyfin
    internal val shieldMode: Boolean get() = activeMode.isShieldFamily
    internal val androidTvMode: Boolean get() = activeMode.isAndroidTv
    internal val pcMode: Boolean get() = activeMode.isPc
    internal val wifiPcMode: Boolean get() = activeMode.isWifiPc
    internal val pcCouchMode: Boolean get() = activeMode.isCouchMode
    internal val smartHomeMode: Boolean get() = activeMode.isSmartHome
    internal val noDeviceMode: Boolean get() = !activeMode.hasDevice
    internal val lgMode: Boolean get() = activeMode.hasDevice && TvStore.isLgTv(activeMode.device)

    internal fun refreshActiveMode(device: TvStore.Tv? = TvStore.active(appPrefs)): ActiveDeviceMode {
        val next = ActiveDeviceMode.from(appPrefs, device)
        activeMode = next
        return next
    }

    internal val pcState by lazy { PcModeState { updateBackCallback() } }
    internal var btManualReconnectAttempt: Boolean
        get() = pcState.btManualReconnectAttempt
        set(value) { pcState.btManualReconnectAttempt = value }
    internal var btReconnectFailedOnce: Boolean
        get() = pcState.btReconnectFailedOnce
        set(value) { pcState.btReconnectFailedOnce = value }
    internal var smartHomeProfileId: String? = null
    internal var smartHomeController: SmartHomeController? = null
    internal var smartHomePanel: SmartHomePanel? = null
    internal val pcDispatchSink: PcInputSink by lazy {
        object : PcInputSink {
            private fun raw(): PcInputSink = if (wifiPcMode) wifiPc else btHid
            override fun isConnected(): Boolean = raw().isConnected()
            override fun wakeLink() = raw().wakeLink()
            override fun currentLedMask(): Int = raw().currentLedMask()
            override fun move(dx: Int, dy: Int) { maybeAutoSwitchLinkedTvOnInput(); raw().move(dx, dy) }
            override fun scroll(wheel: Int, pan: Int) { maybeAutoSwitchLinkedTvOnInput(); raw().scroll(wheel, pan) }
            override fun setMouseButton(buttonBit: Int, down: Boolean) { if (down) maybeAutoSwitchLinkedTvOnInput(); raw().setMouseButton(buttonBit, down) }
            override fun click(buttonBit: Int) { maybeAutoSwitchLinkedTvOnInput(); raw().click(buttonBit) }
            override fun setModifier(modBit: Int, down: Boolean) { if (down) maybeAutoSwitchLinkedTvOnInput(); raw().setModifier(modBit, down) }
            override fun sendKeyState(keyCode: Int, down: Boolean) { if (down) maybeAutoSwitchLinkedTvOnInput(); raw().sendKeyState(keyCode, down) }
            override fun sendKeyTap(keyCode: Int, modifiers: Int) { maybeAutoSwitchLinkedTvOnInput(); raw().sendKeyTap(keyCode, modifiers) }
            override fun sendKeyRepeat(keyCode: Int, count: Int, modifiers: Int) { maybeAutoSwitchLinkedTvOnInput(); raw().sendKeyRepeat(keyCode, count, modifiers) }
            override fun sendShortcut(parsed: HidProtocol.ParsedShortcut) { maybeAutoSwitchLinkedTvOnInput(); raw().sendShortcut(parsed) }
            override fun sendText(text: String) { maybeAutoSwitchLinkedTvOnInput(); raw().sendText(text) }
            override fun sendSystemAction(actionId: Int): Boolean {
                if (actionId != WifiPcProto.SYS_LOCK &&
                    actionId != WifiPcProto.SYS_SLEEP &&
                    actionId != WifiPcProto.SYS_MONITOR_OFF &&
                    actionId != WifiPcProto.SYS_SHUTDOWN
                ) {
                    maybeAutoSwitchLinkedTvOnInput()
                }
                return raw().sendSystemAction(actionId)
            }
            override fun releaseAll() = raw().releaseAll()
        }
    }
    internal fun pcSink(): PcInputSink = pcDispatchSink
    @Volatile internal var autoSwitchHdmiEligible = false
    internal fun refreshAutoSwitchHdmiFlag() {
        val activeId = TvStore.activeId(appPrefs)
        autoSwitchHdmiEligible = TvHdmiLink.isAutoSwitchPending(appPrefs, activeId, fromHeadless = false)
    }
    internal var lastActiveDeviceId: String? = null
    internal var textInputDialog: android.app.Dialog? = null
    internal var lastAutoOpenedShieldImeKey: String? = null
    internal var lastAutoOpenedAppleTvRtiKey: String? = null
    internal var wifiRepairDialog: AlertDialog? = null
    internal var wifiPairToastGen: Int = -1
    internal var handingOffToGamepad: Boolean = false

    internal fun maybeAutoSwitchLinkedTvOnInput() {
        if (!autoSwitchHdmiEligible) return
        autoSwitchHdmiEligible = false
        val curActiveId = TvStore.activeId(appPrefs) ?: return
        TvHdmiLink.maybeTriggerAutoSwitch(this, appPrefs, curActiveId, fromHeadless = false) { ok, switched, msg ->
            if (!ok) {
                refreshAutoSwitchHdmiFlag()
            }
            if (!ok || switched) {
                runOnUiThread {
                    if (!isFinishing && !isDestroyed) Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }
    internal fun pcNotReadyError(): CommandResult? {
        if (!pcMode) return null
        if (wifiPcMode) {
            if (wifiPc.isConnected()) return null
            return when (wifiPc.state()) {
                WifiPcClient.State.NeedsPairing -> CommandResult.NeedsPairing
                WifiPcClient.State.Disconnected ->
                    CommandResult.Error(getString(R.string.pc_not_connected_wifi))
                else -> null
            }
        }
        if (btHid.isConnected()) return null
        return when (btHid.state()) {
            is BluetoothHidClient.State.NotPaired ->
                CommandResult.Error(getString(R.string.pc_bt_not_paired_err))
            BluetoothHidClient.State.NeedsPermission ->
                CommandResult.Error(getString(R.string.pc_bt_permission_err))
            BluetoothHidClient.State.BluetoothOff ->
                CommandResult.Error(getString(R.string.pc_bt_off_err))
            else -> null
        }
    }
    internal fun sendPcKeyResult(keyCode: Int, mods: Int = 0): CommandResult {
        pcNotReadyError()?.let { return it }
        pcSink().sendKeyTap(keyCode, mods)
        return CommandResult.Success
    }
    internal fun sendPcConsumerResult(usage: Int): CommandResult {
        pcNotReadyError()?.let { return it }
        pcSink().sendShortcut(HidProtocol.ParsedShortcut.ConsumerKey(usage))
        return CommandResult.Success
    }

    private var demoPreviewToast: Toast? = null

    internal fun isDemoActive(): Boolean = com.nic.lgpower.core.DemoMode.isDemoDevice(TvStore.active(appPrefs))

    internal fun showDemoAction(actionLabel: String) {
        val devName = TvStore.activeName(appPrefs)
        runOnUiThread {
            if (isFinishing || isDestroyed) return@runOnUiThread
            demoPreviewToast?.cancel()
            demoPreviewToast = Toast.makeText(this, getString(R.string.main_demo_preview_fmt, devName, actionLabel), Toast.LENGTH_SHORT).also {
                it.show()
            }
        }
    }

    internal fun dispatchActiveRemoteKey(key: RemoteKey): CommandResult {
        if (isDemoActive()) {
            showDemoAction(com.nic.lgpower.core.DemoMode.keyLabel(key))
            return CommandResult.Success
        }
        if (pcCouchMode) {
            return when (key) {
                RemoteKey.UP -> sendPcKeyResult(HidProtocol.KEY_UP)
                RemoteKey.DOWN -> sendPcKeyResult(HidProtocol.KEY_DOWN)
                RemoteKey.LEFT -> sendPcKeyResult(HidProtocol.KEY_LEFT)
                RemoteKey.RIGHT -> sendPcKeyResult(HidProtocol.KEY_RIGHT)
                RemoteKey.OK -> sendPcKeyResult(HidProtocol.KEY_ENTER)
                RemoteKey.HOME -> sendPcKeyResult(HidProtocol.KEY_HOME)
                RemoteKey.BACK -> sendPcKeyResult(HidProtocol.KEY_BACKSPACE)
                RemoteKey.BACK_LONG -> sendPcKeyResult(HidProtocol.KEY_ESC)
                RemoteKey.VOL_UP -> sendPcConsumerResult(HidProtocol.CONSUMER_VOL_UP)
                RemoteKey.VOL_DOWN -> sendPcConsumerResult(HidProtocol.CONSUMER_VOL_DOWN)
                RemoteKey.MUTE -> sendPcConsumerResult(HidProtocol.CONSUMER_MUTE)
                RemoteKey.REWIND -> sendPcConsumerResult(HidProtocol.CONSUMER_PREV_TRACK)
                RemoteKey.PLAY, RemoteKey.PAUSE, RemoteKey.PLAY_PAUSE ->
                    sendPcConsumerResult(HidProtocol.CONSUMER_PLAY_PAUSE)
                RemoteKey.FAST_FORWARD -> sendPcConsumerResult(HidProtocol.CONSUMER_NEXT_TRACK)
                else -> CommandResult.Success
            }
        }
        val dev = TvStore.active(appPrefs) ?: return CommandResult.Error(getString(R.string.err_no_device_configured))
        return RemoteDriverRegistry.forDevice(dev)?.sendRemoteKey(this, appPrefs, dev, key)
            ?: CommandResult.Success
    }

    internal fun activeVolumeTarget(): TvStore.Tv? {
        val active = TvStore.active(appPrefs) ?: return null
        return com.nic.lgpower.devices.common.VolumeTargetLink.resolveTarget(appPrefs, active)
    }

    internal fun isVolumeRedirected(): Boolean =
        com.nic.lgpower.devices.common.VolumeTargetLink.isRedirected(appPrefs, TvStore.active(appPrefs))

    internal fun activeVolumeSupportsExactSlider(): Boolean {
        val target = activeVolumeTarget() ?: return false
        return com.nic.lgpower.core.DeviceCapabilities.forDevice(target).supportsExactVolumeSlider ||
            TvStore.isShield(target)
    }

    internal fun dispatchVolumeRemoteKey(key: RemoteKey): CommandResult {
        val active = TvStore.active(appPrefs) ?: return CommandResult.Error(getString(R.string.err_no_device_configured))
        val target = com.nic.lgpower.devices.common.VolumeTargetLink.resolveTarget(appPrefs, active)
        if (target.id == active.id) {
            return dispatchActiveRemoteKey(key)
        }
        if (com.nic.lgpower.core.DemoMode.isDemoDevice(target)) {
            showDemoAction("${target.name}: ${com.nic.lgpower.core.DemoMode.keyLabel(key)}")
            return CommandResult.Success
        }
        val driver = RemoteDriverRegistry.forDevice(target) ?: return CommandResult.Success
        if (TvStore.isPc(target)) {
            val action = when (key) {
                RemoteKey.VOL_UP -> com.nic.lgpower.devices.RemoteAction.VOL_UP
                RemoteKey.VOL_DOWN -> com.nic.lgpower.devices.RemoteAction.VOL_DOWN
                RemoteKey.MUTE -> com.nic.lgpower.devices.RemoteAction.MUTE
                else -> return CommandResult.Success
            }
            val outcome = driver.executeAction(this, appPrefs, target, action)
            return if (outcome.ok) CommandResult.Success else CommandResult.Error(outcome.message ?: target.name)
        }
        return driver.sendRemoteKey(this, appPrefs, target, key)
    }

    internal fun dispatchVolumeSet(level: Int) {
        val target = activeVolumeTarget() ?: return
        if (com.nic.lgpower.core.DemoMode.isDemoDevice(target)) {
            showDemoAction("${target.name}: ${level.coerceIn(0, 100)}%")
            return
        }
        val driver = RemoteDriverRegistry.forDevice(target) ?: return
        driver.setVolume(this, appPrefs, target, level)
        if (TvStore.isLgTv(target)) {
            if (target.id == TvStore.activeId(appPrefs)) {
                webOsClient.settleVolume(level)
            }
            scheduleVolumeRefresh()
        }
    }

    internal fun refreshRedirectedVolumeState() {
        val active = TvStore.active(appPrefs) ?: return
        val target = com.nic.lgpower.devices.common.VolumeTargetLink.resolveTarget(appPrefs, active)
        if (target.id == active.id) return
        val gen = switchGeneration
        val supportsExact = com.nic.lgpower.core.DeviceCapabilities.forDevice(target).supportsExactVolumeSlider
        if (com.nic.lgpower.core.DemoMode.isDemoDevice(target)) {
            if (supportsExact) {
                setVolumeState(42, false, persist = false)
            } else {
                vOrNull<TextView>(R.id.volume_label)?.text = target.name.take(8)
            }
            return
        }
        val driver = RemoteDriverRegistry.forDevice(target)
        if (supportsExact && driver != null) {
            AppExecutors.io {
                val state = driver.getVolumeState(this, appPrefs, target)
                if (state != null) runOnUiThread {
                    if (!isFinishing && !isDestroyed && switchGeneration == gen) {
                        setVolumeState(state.volume, state.muted, persist = false)
                    }
                }
            }
        } else {
            vOrNull<TextView>(R.id.volume_label)?.text = target.name.take(8)
        }
    }
    internal var pcTouchpadGesture: PcTouchpadGesture?
        get() = pcState.touchpadGesture
        set(value) { pcState.touchpadGesture = value }
    internal var pcCouchOverlayGesture: PcTouchpadGesture?
        get() = pcState.couchOverlayGesture
        set(value) { pcState.couchOverlayGesture = value }
    internal var pcCouchPadGesture: PcTouchpadGesture?
        get() = pcState.couchPadGesture
        set(value) { pcState.couchPadGesture = value }
    internal var pcControlsInitialized: Boolean
        get() = pcState.controlsInitialized
        set(value) { pcState.controlsInitialized = value }
    internal var pcInputFocused: Boolean
        get() = pcState.inputFocused
        set(value) { pcState.inputFocused = value }
    internal var pcOneShotMods: Int
        get() = pcState.oneShotMods
        set(value) { pcState.oneShotMods = value }
    internal var pcLockedMods: Int
        get() = pcState.lockedMods
        set(value) { pcState.lockedMods = value }
    internal var pcLedMask: Int
        get() = pcState.ledMask
        set(value) { pcState.ledMask = value }
    internal var pcResettingInput: Boolean
        get() = pcState.resettingInput
        set(value) { pcState.resettingInput = value }
    internal var pcLastSentText: String
        get() = pcState.lastSentText
        set(value) { pcState.lastSentText = value }
    internal var pcCursorPos: Int
        get() = pcState.cursorPos
        set(value) { pcState.cursorPos = value }
    internal var pcPendingEditRunnable: Runnable?
        get() = pcState.pendingEditRunnable
        set(value) { pcState.pendingEditRunnable = value }
    internal var pcFnDrawerOpen: Boolean
        get() = pcState.fnDrawerOpen
        set(value) { pcState.fnDrawerOpen = value }
    internal var pcKeyRepeatRunnable: Runnable?
        get() = pcState.keyRepeatRunnable
        set(value) { pcState.keyRepeatRunnable = value }
    internal var pcBannerRevealRunnable: Runnable?
        get() = pcState.bannerRevealRunnable
        set(value) { pcState.bannerRevealRunnable = value }

    companion object {
        const val PREF_SKIPPED_SETUP = "skipped_first_run_setup"
        internal const val MAX_KEY_BACKLOG = 2
        internal const val REQ_BT_PERMS = 501
        internal const val REQ_MIC_PERM = 502
    }
    internal val voiceSearchActive = AtomicBoolean(false)
    @Volatile internal var voiceStopRequested = false
    @Volatile internal var voiceCancelOnTv = false
    internal var voiceSheetDialog: android.app.Dialog? = null
    internal var shieldCompanionPromptDialog: AlertDialog? = null
    internal var shieldMousePairDialog: AlertDialog? = null
    // Key presses go through one thread so they reach the TV in the order they were tapped.
    // The idle thread times out automatically instead of shutting down mid-repeat.
    internal val keyExecutor = java.util.concurrent.ThreadPoolExecutor(
        1, 1, 10L, java.util.concurrent.TimeUnit.SECONDS, java.util.concurrent.LinkedBlockingQueue()
    ) { r -> Thread(r, "key-send").apply { isDaemon = true } }.apply { allowCoreThreadTimeOut(true) }
    internal val keyBacklog = java.util.concurrent.atomic.AtomicInteger(0)
    internal val keyGate = KeyFailGate()
    internal val holds = HoldTracker()
    internal val activeHoldReleases = mutableMapOf<View, () -> Unit>()
    internal fun runKey(queuedAt: Long, block: () -> CommandResult): CommandResult? =
        keyGate.run(queuedAt, { it !is CommandResult.Success }, block)
    internal var dragCarryX = 0f
    internal var dragCarryY = 0f
    internal var discovering = false
    internal var lastAppliedBaseThemeSig = ""
    internal var lastAppliedVisualSig = ""
    internal var switchGeneration = 0
    internal var renderedPillStructureSig = ""
    internal var renderedPillActiveId: String? = null
    internal val pillViewsById = LinkedHashMap<String, TextView>()
    internal val pillDevicesById = HashMap<String, TvStore.Tv>()
    internal val cachedShortcutGroups = LinkedHashMap<String, Pair<String, LinearLayout>>()
    internal val pendingShortcutIcons = HashMap<String, MutableList<Pair<DeviceApp, android.widget.ImageView>>>()
    internal val shortcutIconLoadInFlight = java.util.Collections.synchronizedSet(HashSet<String>())
    internal var lastPcShortcutsSig: String
        get() = pcState.lastShortcutsSig
        set(value) { pcState.lastShortcutsSig = value }
    internal val hotViewCache = android.util.SparseArray<View>(64)
    internal val lastIconResByViewId = android.util.SparseIntArray(16)
    internal var lastAppliedTvBodyModeKey = ""
    internal var lastRightPillSig = ""

    @Suppress("UNCHECKED_CAST")
    internal fun <T : View> v(@androidx.annotation.IdRes id: Int): T {
        val cached = hotViewCache.get(id)
        if (cached != null) return cached as T
        val found = findViewById<T>(id)
        hotViewCache.put(id, found)
        return found
    }

    @Suppress("UNCHECKED_CAST")
    internal fun <T : View> vOrNull(@androidx.annotation.IdRes id: Int): T? {
        val cached = hotViewCache.get(id)
        if (cached != null) return cached as T
        val found = findViewById<T>(id) ?: return null
        hotViewCache.put(id, found)
        return found
    }

    internal fun setImgRes(iv: android.widget.ImageView?, @androidx.annotation.DrawableRes resId: Int) {
        iv ?: return
        if (lastIconResByViewId.get(iv.id, 0) == resId) return
        lastIconResByViewId.put(iv.id, resId)
        iv.setImageResource(resId)
    }
    internal val statusHandler = Handler(Looper.getMainLooper())
    internal var stopWatching: (() -> Unit)? = null
    // A recreated activity never dismisses the old keyboard sheet, so its watcher is stopped here too
    internal var stopKeyboardFocus: (() -> Unit)? = null
    internal val levelsInterval = 5_000L

    internal enum class TvStatus { CHECKING, CONNECTED, SEARCHING, PAIRING, DISCONNECTED }
    @Volatile internal var tvConnected = false
    internal var lastRenderedStatus: TvStatus? = null
    internal var lastRenderedStatusDeviceId: String? = null
    internal var lastAppliedMuted: Boolean? = null
    internal var lastAppliedMuteThemeSig: String = ""
    @Volatile internal var wakeHomeGen = 0
    @Volatile internal var currentBrightness: Int? = null
    @Volatile internal var currentVolume: Int? = null
    @Volatile internal var currentMuted: Boolean = false
    @Volatile internal var currentScreenOff: Boolean = false
    internal var lastTouchX = 0f
    internal var lastTouchY = 0f
    internal var hasMoved = false
    internal var isLocked = false
        set(value) { field = value; updateBackCallback() }
    internal var colorRowOpen = false
        set(value) { field = value; updateBackCallback() }
    internal var colorRowJustDismissed = false
    // Which row is sliding in over the bottom row right now: colours or media keys
    internal var slideRowId = R.id.color_buttons_row
    internal fun slideRow(): View = findViewById(slideRowId)
    internal var numpadDialog: android.app.Dialog? = null
        set(value) { field = value; updateBackCallback() }
    internal var pcShortcutsEditMode = false
        set(value) { field = value; updateBackCallback() }
    internal enum class NavPadMode { DPAD, TOUCHPAD, SWIPE_PAD }
    internal var navPadMode: NavPadMode = NavPadMode.DPAD
        set(value) { field = value; updateBackCallback() }
    internal var lastPadDefaultMode: NavPadMode? = null
    internal fun hasPointerTouchpad(): Boolean = activeMode.hasPointerTouchpad
    internal fun defaultNavPadMode(): NavPadMode {
        val activeDev = TvStore.active(appPrefs)
        return when (QuickAccessPrefs.getInAppPreferredPadMode(appPrefs, activeDev)) {
            QuickAccessPrefs.PadStartMode.TOUCHPAD -> if (hasPointerTouchpad()) NavPadMode.TOUCHPAD else NavPadMode.DPAD
            QuickAccessPrefs.PadStartMode.SWIPE -> NavPadMode.SWIPE_PAD
            else -> NavPadMode.DPAD
        }
    }
    internal fun isNavPadNonDefault(): Boolean =
        !smartHomeMode && (!pcMode || pcCouchMode) && navPadMode != defaultNavPadMode()
    internal val backCallback = object : androidx.activity.OnBackPressedCallback(false) {
        override fun handleOnBackStarted(backEvent: androidx.activity.BackEventCompat) {
            cancelAllScrollWheels()
            if (airMouseControllerInitialized) airMouseController.clearClutch()
        }

        override fun handleOnBackCancelled() {
            cancelAllScrollWheels()
            if (airMouseControllerInitialized) airMouseController.clearClutch()
        }

        override fun handleOnBackPressed() {
            cancelAllScrollWheels()
            if (airMouseControllerInitialized) airMouseController.clearClutch()
            when {
                isLocked -> exitTouchpadFn?.invoke()
                isAirMouseActive -> stopAirMouse()
                pcShortcutsEditMode -> {
                    pcShortcutsEditMode = false
                    refreshPcShortcuts()
                }
                pcInputFocused -> dismissPcSoftKeyboard()
                colorRowOpen -> {
                    colorRowOpen = false
                    slideRow().visibility = View.GONE
                    restoreRestingBottomRow()
                }
                isNavPadNonDefault() -> {
                    navPadMode = defaultNavPadMode()
                    applyPadMode()
                }
            }
        }
    }
    internal fun updateBackCallback() {
        backCallback.isEnabled = isLocked ||
            isAirMouseActive ||
            pcShortcutsEditMode ||
            pcInputFocused ||
            colorRowOpen ||
            isNavPadNonDefault()
    }
    internal val lockHandler = Handler(Looper.getMainLooper())
    internal val moveThresholdPx: Float get() = 4f * resources.displayMetrics.density
    internal var lockAnimator: ValueAnimator? = null
    internal var exitTouchpadFn: (() -> Unit)? = null
    internal var moveAccumulator = 0f
    internal val hapticMovePx: Float get() = 11f * resources.displayMetrics.density
    internal var brightnessSendRunnable: Runnable? = null
    internal var volumeSendRunnable: Runnable? = null
    internal var volumeDragging = false
    internal var brightnessDragging = false
    @Volatile internal var brightnessAwaitingModeRead = false
    internal var levelsPollActive = false
    internal val volumeWriteQueue by lazy {
        com.nic.lgpower.core.LevelWriteQueue(currentGen = { switchGeneration })
    }
    internal val brightnessWriteQueue by lazy {
        com.nic.lgpower.core.LevelWriteQueue(currentGen = { switchGeneration })
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val openTargetId = intent.getStringExtra(com.nic.lgpower.ui.widgets.WidgetActionReceiver.EXTRA_TARGET_ID).orEmpty()
        if (openTargetId.isNotBlank() && TvStore.list(appPrefs).any { it.id == openTargetId }) {
            intent.removeExtra(com.nic.lgpower.ui.widgets.WidgetActionReceiver.EXTRA_TARGET_ID)
            TvStore.switchTo(appPrefs, openTargetId)
            QuickAccessPrefs.notifyActiveDeviceChanged(this, appPrefs)
            switchActiveDeviceInPlace(newId = null)
        }
        if (intent.action == android.content.Intent.ACTION_VIEW && intent.data != null) {
            val uri = intent.data!!
            intent.data = null
            SettingsBackupUi.handleRestoreUri(this, appPrefs, uri)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        pendingFileShareDeviceId = savedInstanceState?.getString("pending_file_share_device_id")
        lastSeenTransferCompletionSeq = com.nic.lgpower.devices.pc.PcFileTransferManager.currentState().completionSeq
        val incomingBackupUri = if (intent?.action == android.content.Intent.ACTION_VIEW) intent.data else null
        // Recover active device live prefs if an earlier add-device SetupActivity was killed while backgrounded
        if (TvStore.list(appPrefs).isNotEmpty() && appPrefs.getString(AppPrefs.KEY_TV_IP, "").isNullOrBlank()) {
            TvStore.cancelAdd(appPrefs)
        }
        val openTargetId = intent?.getStringExtra(com.nic.lgpower.ui.widgets.WidgetActionReceiver.EXTRA_TARGET_ID).orEmpty()
        if (openTargetId.isNotBlank() && TvStore.list(appPrefs).any { it.id == openTargetId }) {
            intent?.removeExtra(com.nic.lgpower.ui.widgets.WidgetActionReceiver.EXTRA_TARGET_ID)
            TvStore.switchTo(appPrefs, openTargetId)
            QuickAccessPrefs.notifyActiveDeviceChanged(this, appPrefs)
        }
        // First launch: no device configured — go through setup unless user chose to explore first
        if (TvStore.list(appPrefs).isEmpty() &&
            !appPrefs.getBoolean(PREF_SKIPPED_SETUP, false) &&
            (webOsClient.tvIp.isBlank() || appPrefs.getString(AppPrefs.KEY_CLIENT_KEY, "").isNullOrBlank())
        ) {
            // Fresh install: nothing is "new" to this user, so no what's-new on first open
            appPrefs.edit().putInt("last_seen_version", BuildConfig.VERSION_CODE).apply()
            val setupIntent = android.content.Intent(this, SetupActivity::class.java)
            if (incomingBackupUri != null) {
                setupIntent.action = android.content.Intent.ACTION_VIEW
                setupIntent.data = incomingBackupUri
                setupIntent.addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(setupIntent)
            finish()
            return
        }
        setContentView(R.layout.activity_main)
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(findViewById(android.R.id.content)) { v, insets ->
            val imeVisible = insets.isVisible(androidx.core.view.WindowInsetsCompat.Type.ime()) ||
                insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.ime()).bottom > 0
            onSoftKeyboardVisibilityChanged(imeVisible)
            androidx.core.view.ViewCompat.onApplyWindowInsets(v, insets)
        }
        onBackPressedDispatcher.addCallback(this, backCallback)
        lastActiveDeviceId = TvStore.activeId(appPrefs)
        refreshActiveMode()
        val usePcTrackpadLayout = pcMode && !pcCouchMode
        if (usePcTrackpadLayout) {
            findViewById<android.view.ViewStub>(R.id.stub_pc_remote_body)?.inflate()
        }
        applyWindowModeForCurrentDevice()
        lastAppliedBaseThemeSig = ThemeManager.getActiveBaseThemeSignature(this)
        lastAppliedVisualSig = ThemeManager.getActiveVisualSignature(this)
        applyTheme()
        applyPressAnimations(findViewById(android.R.id.content))
        val shouldCheckUpdatesOnIdle = incomingBackupUri == null
        if (incomingBackupUri != null) {
            intent.data = null
            SettingsBackupUi.handleRestoreUri(this, appPrefs, incomingBackupUri)
        } else {
            maybeShowWhatsNew()
        }
        setupTitlePicker()
        if (usePcTrackpadLayout) {
            setupPcModeControls()
            pcControlsInitialized = true
        }
        findViewById<View>(R.id.main_root)?.requestFocus()
        findViewById<android.widget.HorizontalScrollView>(R.id.device_quick_switch_scroll)
            ?.setOnScrollChangeListener { _, scrollX, _, oldScrollX, _ ->
                if (scrollX != oldScrollX && (softKeyboardVisible || pcInputFocused)) {
                    hideActiveSoftKeyboard()
                }
            }
        (vOrNull<View>(R.id.status_dot_hit) ?: v<View>(R.id.status_dot)).setOnClickListener {
            when {
                noDeviceMode -> startActivity(
                    android.content.Intent(this, SetupActivity::class.java)
                        .putExtra(SetupActivity.EXTRA_ADD_TV, true)
                )
                pcMode && !pcSink().isConnected() -> reconnectActivePc(userTappedBanner = true)
                appleTvMode && !isDemoActive() &&
                    com.nic.lgpower.devices.appletv.AppleTvSessionManager.statusFor(TvStore.activeId(appPrefs)) ==
                    com.nic.lgpower.devices.appletv.AppleTvSessionManager.Status.NEEDS_PAIRING -> {
                    val activeId = TvStore.activeId(appPrefs) ?: return@setOnClickListener
                    startActivity(
                        android.content.Intent(this, SetupActivity::class.java)
                            .putExtra(SetupActivity.EXTRA_REPAIR_APPLE_TV_ID, activeId)
                    )
                }
                !tvConnected -> {
                    Toast.makeText(this, getString(R.string.main_reconnecting_fmt, TvStore.activeName(appPrefs)), Toast.LENGTH_SHORT).show()
                    startWatching()
                }
            }
        }
        setupSmartHomeMode()
        applyDeviceMode()
        applyVolumeVisibility()
        attachPcTransferObserver()

        setStatus(TvStatus.CHECKING)
        scheduleIdlePrewarm(checkUpdates = shouldCheckUpdatesOnIdle)

        // Power — tap = WiFi (turn off, or WoL + retry until TV answers); long-press = Frame TV full off / LG IR blaster
        findViewById<View>(R.id.btn_power).setOnLongClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            if (isDemoActive()) {
                showDemoAction(if (pcCouchMode && wifiPcMode) "Wake PC (WoL)" else "Power (Long Press)")
                return@setOnLongClickListener true
            }
            if (pcCouchMode) {
                if (wifiPcMode) {
                    Toast.makeText(this, getString(R.string.main_sending_wol_pc), Toast.LENGTH_SHORT).show()
                    val active = TvStore.active(appPrefs)
                    AppExecutors.io {
                        com.nic.lgpower.core.network.WakeOnLan.send(this, active?.ip.orEmpty(), active?.mac.orEmpty())
                    }
                }
                return@setOnLongClickListener true
            }
            if (samsungMode) {
                if (samsungClient.isFrameTv) {
                    Toast.makeText(this, getString(R.string.main_powering_off_frame), Toast.LENGTH_SHORT).show()
                    sendCommand { samsungClient.togglePower(fullPowerOff = true) }
                } else {
                    val irManager = getSystemService(CONSUMER_IR_SERVICE) as? ConsumerIrManager
                    if (irManager?.hasIrEmitter() == true) {
                        runCatching { irManager.transmit(38000, SamsungProto.SAMSUNG_IR_POWER_PATTERN) }
                    } else {
                        sendCommand { samsungClient.togglePower(fullPowerOff = true) }
                    }
                }
                return@setOnLongClickListener true
            }
            if (lgMode) {
                val irManager = getSystemService(CONSUMER_IR_SERVICE) as? ConsumerIrManager
                if (irManager?.hasIrEmitter() == true) {
                    runCatching { irManager.transmit(LgIrCodes.CARRIER_HZ, LgIrCodes.LG_POWER_PATTERN) }
                }
            }
            true
        }
        findViewById<View>(R.id.btn_power).setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            if (isDemoActive()) {
                showDemoAction("Power")
                return@setOnClickListener
            }
            if (pcCouchMode) {
                if (!pcSink().isConnected() && wifiPcMode) {
                    Toast.makeText(this, getString(R.string.main_sending_wol_pc), Toast.LENGTH_SHORT).show()
                    val active = TvStore.active(appPrefs)
                    AppExecutors.io {
                        com.nic.lgpower.core.network.WakeOnLan.send(this, active?.ip.orEmpty(), active?.mac.orEmpty())
                    }
                } else {
                    showPcCouchPowerSheet()
                }
                return@setOnClickListener
            }
            if (!activeMode.caps.supportsPower) return@setOnClickListener
            if (lgMode) {
                val gen = ++wakeHomeGen
                AppExecutors.io {
                    if (tvIsOn()) webOsClient.turnOff() else wakeTv(gen) { webOsClient.afterWake() }
                }
                return@setOnClickListener
            }
            val dev = TvStore.active(appPrefs) ?: return@setOnClickListener
            sendCommand {
                RemoteDriverRegistry.forDevice(dev)?.togglePower(this, appPrefs, dev)
                    ?: CommandResult.Success
            }
        }

        // D-pad
        val dpadHl = setupDpadHighlight()
        setDpadRepeatListener(findViewById(R.id.btn_up),    0, dpadHl, ShieldProto.KEYCODE_DPAD_UP)    { dispatchActiveRemoteKey(RemoteKey.UP) }
        setDpadRepeatListener(findViewById(R.id.btn_right), 1, dpadHl, ShieldProto.KEYCODE_DPAD_RIGHT) { dispatchActiveRemoteKey(RemoteKey.RIGHT) }
        setDpadRepeatListener(findViewById(R.id.btn_down),  2, dpadHl, ShieldProto.KEYCODE_DPAD_DOWN)  { dispatchActiveRemoteKey(RemoteKey.DOWN) }
        setDpadRepeatListener(findViewById(R.id.btn_left),  3, dpadHl, ShieldProto.KEYCODE_DPAD_LEFT)  { dispatchActiveRemoteKey(RemoteKey.LEFT) }
        setDualPressButton(
            view = findViewById(R.id.btn_ok),
            shieldHoldKeyCode = ShieldProto.KEYCODE_DPAD_CENTER,
            hasDistinctLongPress = { appleTvMode },
            onShortPress = { sendKeyCommand { dispatchActiveRemoteKey(RemoteKey.OK) } },
            onLongPress = {
                if (appleTvMode) {
                    if (isDemoActive()) {
                        showDemoAction("OK (Hold)")
                    } else {
                        sendKeyCommand {
                            val dev = TvStore.active(appPrefs) ?: return@sendKeyCommand CommandResult.Error("No active Apple TV")
                            com.nic.lgpower.devices.appletv.AppleTvDriver.sendSelectHold(this, appPrefs, dev)
                        }
                    }
                } else {
                    sendKeyCommand { dispatchActiveRemoteKey(RemoteKey.OK) }
                }
            },
        )

        // Cycles navigation mode (fallback if btn_dpad is ever tapped)
        findViewById<View>(R.id.btn_dpad).setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            cycleNavPadMode()
        }

        // Home / Back / Settings
        setDualPressButton(
            view = findViewById(R.id.btn_home),
            shieldHoldKeyCode = ShieldProto.KEYCODE_HOME,
            hasDistinctLongPress = { appleTvMode },
            onShortPress = { sendKeyCommand { dispatchActiveRemoteKey(RemoteKey.HOME) } },
            onLongPress = {
                if (appleTvMode) {
                    if (isDemoActive()) {
                        showDemoAction("Control Center")
                    } else {
                        sendKeyCommand {
                            val dev = TvStore.active(appPrefs) ?: return@sendKeyCommand CommandResult.Error("No active Apple TV")
                            com.nic.lgpower.devices.appletv.AppleTvDriver.sendHomeHold(this, appPrefs, dev)
                        }
                    }
                } else {
                    sendKeyCommand { dispatchActiveRemoteKey(RemoteKey.HOME) }
                }
            },
        )
        setDualPressButton(
            view = findViewById(R.id.btn_back),
            shieldHoldKeyCode = ShieldProto.KEYCODE_BACK,
            onShortPress = { sendKeyCommand { dispatchActiveRemoteKey(RemoteKey.BACK) } },
            onLongPress = { sendKeyCommand { dispatchActiveRemoteKey(RemoteKey.BACK_LONG) } },
        )
        findViewById<View>(R.id.btn_settings).setOnClickListener {
            if (pcCouchMode) {
                it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                showPcMoreCategoriesSheet()
                return@setOnClickListener
            }
            if (shieldMode) releaseAllActiveHolds()
            if (shieldMode && !androidTvMode && !shieldClient.isServicePaired()) {
                promptShieldMousePairing { sendKeyCommand { dispatchActiveRemoteKey(RemoteKey.MENU) } }
            } else {
                sendKeyCommand { dispatchActiveRemoteKey(RemoteKey.MENU) }
            }
        }
        findViewById<View>(R.id.btn_settings).setOnLongClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            if (pcCouchMode) {
                val id = TvStore.activeId(appPrefs)
                if (id != null) {
                    PcModePrefs.setCouchMode(appPrefs, id, false)
                    switchActiveDeviceInPlace(null)
                }
                return@setOnLongClickListener true
            }
            sendKeyCommand { dispatchActiveRemoteKey(RemoteKey.MENU_LONG) }
            true
        }

        setupMainPillsAndTouchpads()
        setupMediaNowPlayingControls()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        pendingFileShareDeviceId?.let { outState.putString("pending_file_share_device_id", it) }
    }

    override fun onResume() {
        super.onResume()
        handingOffToGamepad = false
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.TIRAMISU &&
            com.nic.lgpower.core.AppLocaleManager.getSelectedTag(this) != appliedLocaleTag
        ) {
            recreate()
            return
        }
        TestLog.resumed(this)
        if (TvStore.list(appPrefs).isEmpty() && !appPrefs.getBoolean(PREF_SKIPPED_SETUP, false)) {
            LowLatencyWifi.releaseAll()
            startActivity(android.content.Intent(this, SetupActivity::class.java))
            finish()
            return
        }
        // Re-attach the transfer banner observer and sync IME visibility BEFORE any early returns
        // so returning from Settings or switching devices never leaves softKeyboardVisible stale.
        attachPcTransferObserver()
        androidx.core.view.ViewCompat.getRootWindowInsets(findViewById(android.R.id.content))?.let { rootInsets ->
            val imeVis = rootInsets.isVisible(androidx.core.view.WindowInsetsCompat.Type.ime()) ||
                rootInsets.getInsets(androidx.core.view.WindowInsetsCompat.Type.ime()).bottom > 0
            onSoftKeyboardVisibilityChanged(imeVis)
        }
        TvStore.syncFromLive(appPrefs)
        val activeDevNow = TvStore.active(appPrefs)
        val activeIdNow = activeDevNow?.id
        val nextMode = ActiveDeviceMode.from(appPrefs, activeDevNow)
        val modeChanged =
            activeIdNow != lastActiveDeviceId ||
                nextMode.hasDevice != activeMode.hasDevice ||
                nextMode.device?.type != activeMode.device?.type ||
                nextMode.isCouchMode != activeMode.isCouchMode
        if (modeChanged) {
            // Apply device/mode changes in-place (instant, zero Activity recreation flash)
            switchActiveDeviceInPlace(newId = null)
            return
        }
        v<TextView>(R.id.tv_main_title).text = activeDevNow?.name ?: getString(R.string.main_no_device_title)
        refreshQuickSwitch()
        if (airMouseControllerInitialized) {
            airMouseController.setSensitivity(
                com.nic.lgpower.ui.gestures.AirMouseEngine.getSensitivity(appPrefs, activeIdNow)
            )
            airMouseController.setBaseGain(airMouseBaseGainForActiveDevice())
        }
        refreshAirMouseUi()
        TvHdmiLink.notifyDeviceActivity(activeIdNow)
        refreshAutoSwitchHdmiFlag()
        if (BuildConfig.DEBUG && demoReceiver == null) {
            demoReceiver = object : android.content.BroadcastReceiver() {
                override fun onReceive(c: android.content.Context?, i: android.content.Intent?) {
                    val id = if (i?.getStringExtra("pill") == "brightness") R.id.brightness_pill else R.id.volume_pill
                    demoDrags[id]?.invoke(i?.getIntExtra("from", 0) ?: 0, i?.getIntExtra("to", 0) ?: 0, (i?.getIntExtra("ms", 600) ?: 600).toLong())
                }
            }
            val filter = android.content.IntentFilter("com.nic.lgpower.DEMO_DRAG")
            androidx.core.content.ContextCompat.registerReceiver(
                this,
                demoReceiver,
                filter,
                androidx.core.content.ContextCompat.RECEIVER_EXPORTED,
            )
        }
        val currentBaseSig = ThemeManager.getActiveBaseThemeSignature(this)
        val currentVisualSig = ThemeManager.getActiveVisualSignature(this)
        if (lastAppliedVisualSig.isNotEmpty() && lastAppliedVisualSig != currentVisualSig) {
            val baseChanged = currentBaseSig != lastAppliedBaseThemeSig
            lastAppliedBaseThemeSig = currentBaseSig
            lastAppliedVisualSig = currentVisualSig
            if (baseChanged) {
                dismissPcSharingDialogs()
                applyTheme()
                applyWindowModeForCurrentDevice()
            } else {
                applyDeviceAccentViews(ThemeManager.getActiveTheme(this))
            }
            refreshQuickSwitch()
            refreshAirMouseUi()
        }
        // A phone parked as a dedicated remote shouldn't dim to black between presses
        if (appPrefs.getBoolean("keep_screen_on", false))
            window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else
            window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        HomeNetworkDetector.syncNetworkMonitor(this, appPrefs)
        QuickAccessPrefs.notifyActiveDeviceChanged(this, appPrefs)
        refreshDevToolsButton()
        com.nic.lgpower.ui.settings.AppUpdaterUi.resumePendingInstallIfReady(this, appPrefs)

        if (smartHomeMode) {
            applyDeviceMode()
            smartHomePanel?.render(forceRebuild = true)
            startWatching()
            return
        }
        if (pcMode) {
            applyDeviceMode()
            if (pcCouchMode) {
                applyPadMode()
                applyVolumeVisibility()
                refreshShortcuts()
            } else {
                refreshPcShortcuts()
            }
            startWatching()
            return
        }
        if (!isDemoActive()) {
            when {
                shieldMode -> shieldClient.resumeConnection()
                lgMode -> {
                    webOsClient.resumeConnection()
                    WebOsIpHeal.begin()
                }
                else -> Unit
            }
        }
        configureRightPill()
        applyPadMode()
        applyDeviceMode()
        applyVolumeVisibility()
        refreshShortcuts()
        maybePromptShieldCompanionPairing()
        // Restore cached values immediately only for LG webOS; other devices fetch fresh live state
        val activeDev = TvStore.active(appPrefs)
        if (lgMode && !isVolumeRedirected()) {
            val cachedVolume = appPrefs.getInt("last_volume", -1)
            val cachedMuted = AppPrefs.getMuted(appPrefs, activeDev)
            if (cachedVolume >= 0) setVolumeState(cachedVolume, cachedMuted)
            val cachedBrightness = appPrefs.getInt("last_brightness", -1)
            if (cachedBrightness >= 0) setBrightnessBar(cachedBrightness)
        } else {
            applyMuteUi(AppPrefs.getMuted(appPrefs, activeDev))
            if (lgMode) {
                val cachedBrightness = appPrefs.getInt("last_brightness", -1)
                if (cachedBrightness >= 0) setBrightnessBar(cachedBrightness)
            }
            if (isVolumeRedirected()) refreshRedirectedVolumeState()
        }
        startWatching()
    }

    internal fun maybePromptShieldCompanionPairing() {
        if (!shieldMode || androidTvMode) return
        val ip = shieldClient.deviceIp
        if (ip.isBlank() || shieldClient.isServicePaired()) return
        val promptKey = "shield_companion_prompted_$ip"
        if (appPrefs.getBoolean(promptKey, false)) return
        if (shieldCompanionPromptDialog?.isShowing == true ||
            shieldMousePairDialog?.isShowing == true
        ) return

        findViewById<View>(R.id.main_root).postDelayed({
            if (isFinishing || isDestroyed || !shieldMode || shieldClient.deviceIp != ip || shieldClient.isServicePaired()) return@postDelayed
            if (appPrefs.getBoolean(promptKey, false) ||
                shieldCompanionPromptDialog?.isShowing == true ||
                shieldMousePairDialog?.isShowing == true
            ) return@postDelayed
            appPrefs.edit().putBoolean(promptKey, true).apply()
            val theme = ThemeManager.getActiveTheme(this)
            val dialog = AlertDialog.Builder(this)
                .setTitle(R.string.main_shield_companion_title)
                .setMessage(R.string.main_shield_companion_message)
                .setPositiveButton(R.string.main_shield_companion_pair_now) { _, _ ->
                    promptShieldMousePairing()
                }
                .setNegativeButton(R.string.common_not_now, null)
                .setCancelable(true)
                .create()
            shieldCompanionPromptDialog = dialog
            dialog.show()
            UiKit.styleAlertDialog(dialog, theme)
        }, 500)
    }

    override fun onDestroy() {
        lockAnimator?.cancel()
        lockAnimator = null
        wakeHint?.dismiss()
        wakeHint = null
        textInputDialog?.dismiss()
        textInputDialog = null
        numpadDialog?.dismiss()
        numpadDialog = null
        activeExpandedPlayerDialog?.dismiss()
        activeExpandedPlayerDialog = null
        activeMediaTracksDialog?.dismiss()
        activeMediaTracksDialog = null
        activeMediaLibraryDialog?.dismiss()
        activeMediaLibraryDialog = null
        dismissPcSharingDialogs()
        demoPreviewToast?.cancel()
        demoPreviewToast = null
        wifiRepairDialog?.dismiss()
        wifiRepairDialog = null
        shieldMousePairDialog?.dismiss()
        shieldMousePairDialog = null
        shieldCompanionPromptDialog?.dismiss()
        shieldCompanionPromptDialog = null
        stopKeyboardFocus?.invoke()
        stopKeyboardFocus = null
        smartHomeController?.close()
        smartHomeController = null
        smartHomePanel?.dismissFloatingDropDock()
        smartHomePanel = null
        smartHomeProfileId = null
        statusHandler.removeCallbacksAndMessages(null)
        lockHandler.removeCallbacksAndMessages(null)
        readoutHandler.removeCallbacksAndMessages(null)
        stopAirMouse()
        stopMediaNowPlayingTicker()
        detachPcTransferObserver()
        stopShieldVoiceSearch(cancelOnTv = false)
        LowLatencyWifi.releaseAll()
        keyExecutor.shutdownNow()
        super.onDestroy()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (airMouseControllerInitialized) airMouseController.setFocusPaused(!hasFocus)
        if (!hasFocus) releaseAllActiveHolds()
    }

    internal fun releaseAllActiveHolds() {
        val snapshot = activeHoldReleases.values.toList()
        activeHoldReleases.clear()
        snapshot.forEach { it() }
        cancelAllScrollWheels()
        if (airMouseControllerInitialized) airMouseController.clearClutch()
        if (shieldMode && !keyExecutor.isShutdown) {
            runCatching { keyExecutor.execute { shieldClient.releaseAllHeldKeys() } }
        }
    }

    override fun onRestoreInstanceState(savedInstanceState: Bundle) {
        // Ensure stale PC textbox text is never replayed onto the PC during state restoration.
        pcResettingInput = true
        try {
            super.onRestoreInstanceState(savedInstanceState)
        } finally {
            pcResettingInput = false
        }
        clearPcKeyboardBuffer()
    }

    override fun onPause() {
        TestLog.paused(this)
        flushPendingPcTextEdit()
        // Text has already been typed to the PC; clear the local buffer so minimizing or
        // switching remotes never re-types or doubles text when returning.
        clearPcKeyboardBuffer()
        pcKeyRepeatRunnable?.let { statusHandler.removeCallbacks(it) }
        pcKeyRepeatRunnable = null
        pcBannerRevealRunnable?.let { statusHandler.removeCallbacks(it) }
        pcBannerRevealRunnable = null
        pcTouchpadGesture?.cancelActiveState()
        pcCouchOverlayGesture?.cancelActiveState()
        pcCouchPadGesture?.cancelActiveState()
        clearPcKeyboardModifiers()
        releaseAllActiveHolds()
        smartHomePanel?.dismissFloatingDropDock()
        stopAirMouse()
        stopMediaNowPlayingTicker()
        detachPcTransferObserver()
        stopShieldVoiceSearch(cancelOnTv = false)
        LowLatencyWifi.releaseAll()
        demoReceiver?.let { runCatching { unregisterReceiver(it) }; demoReceiver = null }
        val rotating = isChangingConfigurations
        if (!rotating && pcMode && !wifiPcMode) {
            com.nic.lgpower.quickaccess.BluetoothWidgetService.handoffFromForegroundIfConnected(
                this,
                appPrefs,
                TvStore.active(appPrefs),
            )
        }
        super.onPause()
        ++switchGeneration
        ++wakeHomeGen
        WebOsIpHeal.end()
        stopWatching?.invoke()
        stopWatching = null
        com.nic.lgpower.core.DevDiagnostics.log(
            "Lifecycle",
            "MainActivity.onPause active=${TvStore.active(appPrefs)?.type ?: "none"} shieldMode=$shieldMode rotating=$rotating",
        )
        // Keep warm sockets alive across quick portrait↔landscape rotations; tear them down
        // immediately whenever actually leaving the app so battery isn't wasted and Shield never
        // holds onto a mobile keyboard session in the background.
        if (!rotating) {
            ShieldClient.disconnectShared()
            ShieldMouseClient.peekInstance()?.disconnect()
            com.nic.lgpower.devices.appletv.AppleTvSessionManager.disconnectShared()
            SamsungClient.resetConnection()
            com.nic.lgpower.devices.firetv.FireTvClient.resetConnection()
            if (!handingOffToGamepad) {
                WifiPcClient.peekInstance()?.disconnect()
            }
            SmartDriverRegistry.closeAll()
        }
        lockAnimator?.cancel()
        lockAnimator = null
        statusHandler.removeCallbacksAndMessages(null)
        lockHandler.removeCallbacksAndMessages(null)
        readoutHandler.removeCallbacksAndMessages(null)
        brightnessSendRunnable = null
        volumeSendRunnable = null
        volumeDragging = false
        brightnessDragging = false
        brightnessAwaitingModeRead = false
        levelsPollActive = false
        volumeWriteQueue.dropPending()
        brightnessWriteQueue.dropPending()
        mediaNpScrubbing = false
    }

    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations) {
            NotificationMiniRemote.onAppBackgrounded(this, appPrefs)
        }
    }


    // Backlight has no push channel, so the levels are polled while the TV is on
    internal val levelsRefresh = object : Runnable {
        override fun run() {
            if (!tvConnected || stopWatching == null || !lgMode) {
                levelsPollActive = false
                return
            }
            levelsPollActive = true
            val gen = switchGeneration
            AppExecutors.io {
                val s = webOsClient.getTvState() ?: return@io
                runOnUiThread {
                    if (isFinishing || switchGeneration != gen || !lgMode || isDestroyed) return@runOnUiThread
                    if (!brightnessDragging && !brightnessWriteQueue.isSettling()) {
                        s.brightness?.let {
                            brightnessAwaitingModeRead = false
                            setBrightnessBar(it)
                        }
                    }
                    if (!volumeDragging && !volumeWriteQueue.isSettling()) {
                        s.volume?.let { setVolumeState(it, s.muted) }
                    }
                }
            }
            statusHandler.postDelayed(this, levelsInterval)
        }
    }


    internal val WAKE_RETRIES = 25
    internal val WAKE_HINT_FIRST_S = 10
    internal val WAKE_HINT_STEP_S = 5
    internal val WAKE_HINT_MAX_S = 60
    internal var wakeHint: android.app.Dialog? = null


    internal val appPrefs by lazy { AppPrefs.get(this) }

    // Debug-only: lets the store-video script animate a slider from adb
    // (am broadcast -a com.nic.lgpower.DEMO_DRAG --es pill volume --ei from 18 --ei to 90 --ei ms 700)
    internal val demoDrags = mutableMapOf<Int, (Int, Int, Long) -> Unit>()
    internal var demoReceiver: android.content.BroadcastReceiver? = null

    // Once per update, covering every release since the app was last opened. No marker
    // means the user updated from before release notes existed, so only the current
    // release is shown. The marker is written on dismiss so a killed app shows it again.
    internal fun maybeShowWhatsNew() {
        val lastSeen = appPrefs.getInt("last_seen_version", -1)
        if (lastSeen >= BuildConfig.VERSION_CODE) return
        val releases = if (lastSeen < 0) ReleaseNotes.all.take(1) else ReleaseNotes.since(lastSeen)
        if (releases.isEmpty()) return
        showReleaseNotesDialog(getString(R.string.main_whats_new), releases, getString(R.string.common_got_it)) {
            appPrefs.edit().putInt("last_seen_version", BuildConfig.VERSION_CODE).apply()
        }
    }


    internal var lastAppliedWindowModeKey: Pair<Boolean, Int>? = null
    internal var lastExtrasRenderKey: String? = null


    internal fun supportsLiveVolumeRefresh(target: TvStore.Tv?): Boolean =
        target != null && (
            TvStore.isLgTv(target) ||
                target.type == TvStore.TYPE_SONY ||
                target.type == TvStore.TYPE_VIZIO
            )

    internal val volumeRefreshRunnable = Runnable {
        if (volumeDragging || volumeWriteQueue.isBusy()) return@Runnable
        val target = activeVolumeTarget() ?: return@Runnable
        if (!supportsLiveVolumeRefresh(target)) return@Runnable
        val driver = RemoteDriverRegistry.forDevice(target) ?: return@Runnable
        val gen = switchGeneration
        val isActiveTarget = target.id == TvStore.activeId(appPrefs)
        AppExecutors.io {
            val state = driver.getVolumeState(this, appPrefs, target)
            if (state != null) runOnUiThread {
                if (!isFinishing && switchGeneration == gen && !isDestroyed &&
                    !volumeDragging && !volumeWriteQueue.isBusy()
                ) {
                    setVolumeState(state.volume, state.muted, persist = isActiveTarget)
                }
            }
        }
    }


    internal val brightnessRefreshRunnable = Runnable {
        if (!lgMode || brightnessDragging || brightnessWriteQueue.isBusy()) return@Runnable
        val gen = switchGeneration
        AppExecutors.io {
            val level = webOsClient.getBrightness()
            if (level != null) runOnUiThread {
                if (!isFinishing && switchGeneration == gen && lgMode && !isDestroyed &&
                    !brightnessDragging && !brightnessWriteQueue.isBusy()
                ) {
                    brightnessAwaitingModeRead = false
                    setBrightnessBar(level)
                }
            }
        }
    }


    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (needsLowLatencyWifi()) LowLatencyWifi.touchActivity(this)
        if (!activeMode.hasDevice || smartHomeMode) return super.onKeyDown(keyCode, event)
        val volTarget = activeVolumeTarget()
        val redirected = isVolumeRedirected()
        if (pcMode && !redirected) {
            return when (keyCode) {
                KeyEvent.KEYCODE_VOLUME_UP -> {
                    pcSink().sendShortcut(HidProtocol.ParsedShortcut.ConsumerKey(HidProtocol.CONSUMER_VOL_UP))
                    true
                }
                KeyEvent.KEYCODE_VOLUME_DOWN -> {
                    pcSink().sendShortcut(HidProtocol.ParsedShortcut.ConsumerKey(HidProtocol.CONSUMER_VOL_DOWN))
                    true
                }
                else -> super.onKeyDown(keyCode, event)
            }
        }
        return when (keyCode) {
            KeyEvent.KEYCODE_VOLUME_UP -> {
                if (activeVolumeSupportsExactSlider()) {
                    currentVolume?.let { setVolumeState((it + 1).coerceIn(0, 100), currentMuted, persist = !redirected) }
                }
                sendKeyCommand { dispatchVolumeRemoteKey(RemoteKey.VOL_UP) }
                if (supportsLiveVolumeRefresh(volTarget)) scheduleVolumeRefresh()
                true
            }
            KeyEvent.KEYCODE_VOLUME_DOWN -> {
                if (activeVolumeSupportsExactSlider()) {
                    currentVolume?.let { setVolumeState((it - 1).coerceIn(0, 100), currentMuted, persist = !redirected) }
                }
                sendKeyCommand { dispatchVolumeRemoteKey(RemoteKey.VOL_DOWN) }
                if (supportsLiveVolumeRefresh(volTarget)) scheduleVolumeRefresh()
                true
            }
            else -> super.onKeyDown(keyCode, event)
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<String>, grantResults: IntArray) {
        @Suppress("DEPRECATION")
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_BT_PERMS && pcMode && !wifiPcMode) {
            startWatching()
        } else if (requestCode == REQ_MIC_PERM && shieldMode) {
            val granted = grantResults.isNotEmpty() &&
                grantResults[0] == android.content.pm.PackageManager.PERMISSION_GRANTED
            if (granted) {
                startShieldVoiceSearch(existingSessionId = null)
            } else {
                Toast.makeText(this, R.string.voice_mic_permission_needed, Toast.LENGTH_SHORT).show()
                sendKeyCommand { shieldClient.sendKey(ShieldProto.KEYCODE_SEARCH) }
            }
        }
    }

    internal fun needsLowLatencyWifi(): Boolean =
        !noDeviceMode && !isDemoActive() && !smartHomeMode && !(pcMode && !wifiPcMode)

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        TestLog.touch(ev)
        if ((ev.action == MotionEvent.ACTION_DOWN || ev.action == MotionEvent.ACTION_MOVE) && needsLowLatencyWifi()) {
            LowLatencyWifi.touchActivity(this)
        }
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
            // Fresh gesture starting from 0 pointers: clear any orphaned scroll wheel hold or
            // Air Mouse clutch from an earlier system/back gesture that dropped ACTION_UP.
            cancelAllScrollWheels()
            if (isAirMouseActive) airMouseController.clearClutch()
        }
        if (ev.action == MotionEvent.ACTION_DOWN) {
            colorRowJustDismissed = false
            if (colorRowOpen) {
                val colorRow = slideRow()
                val rect = android.graphics.Rect()
                colorRow.getGlobalVisibleRect(rect)
                if (!rect.contains(ev.rawX.toInt(), ev.rawY.toInt())) {
                    colorRowJustDismissed = true
                    colorRowOpen = false
                    colorRow.visibility = View.GONE
                    restoreRestingBottomRow()
                }
            }
        }
        val handled = super.dispatchTouchEvent(ev)
        if (ev.actionMasked == MotionEvent.ACTION_UP || ev.actionMasked == MotionEvent.ACTION_CANCEL) {
            cancelAllScrollWheels()
            if (isAirMouseActive) airMouseController.clearClutch()
        }
        return handled
    }

    internal val readoutHandler = Handler(Looper.getMainLooper())

    internal fun sendShieldKeyRelease(keyCode: Int) {
        if (keyExecutor.isShutdown) return
        runCatching {
            keyExecutor.execute {
                shieldClient.sendKey(keyCode, ShieldProto.DIR_END_LONG)
            }
        }
    }

    internal fun sendCommand(block: () -> CommandResult) = runCommand(block) { AppExecutors.io { it.run() } }

    internal fun sendKeyCommand(block: () -> CommandResult) = sendKeyCommand(haptic = true, block = block)

    internal fun sendKeyCommand(haptic: Boolean, block: () -> CommandResult) {
        if (keyExecutor.isShutdown) return
        keyBacklog.incrementAndGet()
        val queuedAt = keyGate.now()
        runCommand({ try { runKey(queuedAt, block) } finally { keyBacklog.decrementAndGet() } }, haptic = haptic) { task ->
            if (keyExecutor.isShutdown || runCatching { keyExecutor.execute(task) }.isFailure) {
                keyBacklog.decrementAndGet()
            }
        }
    }

    // A null result is a press skipped behind a failed one, which already toasted
    internal fun runCommand(block: () -> CommandResult?, haptic: Boolean = true, launch: (Runnable) -> Unit) {
        if (haptic) window.decorView.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        maybeAutoSwitchLinkedTvOnInput()
        launch(Runnable {
            val result = block()
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                when (result) {
                    is CommandResult.NeedsPairing -> {
                        if (wifiPcMode) {
                            if (wifiRepairDialog?.isShowing != true) {
                                reconnectActivePc(userTappedBanner = true)
                            }
                        } else {
                            val msg = when {
                                kodiMode -> getString(R.string.err_kodi_login)
                                plexMode -> getString(R.string.err_plex_rejected)
                                jellyfinMode -> getString(R.string.err_jellyfin_login)
                                sonyMode -> getString(R.string.err_sony_psk)
                                vizioMode -> getString(R.string.err_vizio_pin)
                                fireTvMode -> getString(R.string.err_fire_tv_adb)
                                appleTvMode -> getString(R.string.quickpad_repair_apple_tv)
                                rokuMode -> getString(R.string.err_roku_control)
                                else -> getString(R.string.err_tv_accept_pairing)
                            }
                            Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
                        }
                    }
                    is CommandResult.Error ->
                        Toast.makeText(this, result.message, Toast.LENGTH_SHORT).show()
                    else -> {}
                }
            }
        })
    }
}
