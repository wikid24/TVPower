package com.nic.lgpower.ui.main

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
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.content.res.AppCompatResources
import androidx.core.widget.doAfterTextChanged
import com.nic.lgpower.BuildConfig
import com.nic.lgpower.R
import com.nic.lgpower.TestLog
import com.nic.lgpower.core.AppExecutors
import com.nic.lgpower.core.AppPrefs
import com.nic.lgpower.core.AppUpdater
import com.nic.lgpower.core.CommandResult
import com.nic.lgpower.core.DeviceApp
import com.nic.lgpower.core.DeviceInputSource
import com.nic.lgpower.core.HeadlessIdleReaper
import com.nic.lgpower.core.ReleaseNotes
import com.nic.lgpower.core.TvStore
import com.nic.lgpower.core.network.HomeNetworkDetector
import com.nic.lgpower.core.network.LowLatencyWifi
import com.nic.lgpower.core.toCommandResult
import com.nic.lgpower.devices.RemoteDriverRegistry
import com.nic.lgpower.devices.RemoteKey
import com.nic.lgpower.devices.androidtv.ShieldAdbClient
import com.nic.lgpower.devices.androidtv.ShieldClient
import com.nic.lgpower.devices.androidtv.ShieldMouseClient
import com.nic.lgpower.devices.androidtv.ShieldMouseProto
import com.nic.lgpower.devices.androidtv.ShieldProto
import com.nic.lgpower.devices.pc.BluetoothHidClient
import com.nic.lgpower.devices.pc.HidProtocol
import com.nic.lgpower.devices.pc.PcExperimental
import com.nic.lgpower.devices.pc.PcInputSink
import com.nic.lgpower.devices.pc.WifiPcClient
import com.nic.lgpower.devices.pc.WifiPcProto
import com.nic.lgpower.devices.roku.RokuClient
import com.nic.lgpower.devices.roku.RokuProto
import com.nic.lgpower.devices.samsung.SamsungProto
import com.nic.lgpower.devices.samsung.SamsungTvClient
import com.nic.lgpower.devices.smarthome.SmartDriverRegistry
import com.nic.lgpower.devices.smarthome.SmartHomeController
import com.nic.lgpower.devices.webos.LgIrCodes
import com.nic.lgpower.devices.webos.WebOsClient
import com.nic.lgpower.devices.webos.WebOsDiscovery
import com.nic.lgpower.devices.webos.WebOsIpHeal
import com.nic.lgpower.quickaccess.NotificationMiniRemote
import com.nic.lgpower.quickaccess.QuickAccessPrefs
import com.nic.lgpower.ui.gestures.PcTouchpadGesture
import com.nic.lgpower.ui.gestures.ShieldSwipePadGesture
import com.nic.lgpower.ui.gestures.ShieldTouchpadGesture
import com.nic.lgpower.ui.gestures.TouchpadGesture
import com.nic.lgpower.ui.settings.SettingsActivity
import com.nic.lgpower.ui.settings.SettingsBackupUi
import com.nic.lgpower.ui.settings.showReleaseNotesDialog
import com.nic.lgpower.ui.setup.SetupActivity
import com.nic.lgpower.ui.smarthome.SmartHomeUi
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

class MainActivity : AppCompatActivity() {

    internal val client by lazy { WebOsClient(this) }
    internal val samsungClient by lazy { SamsungTvClient(this) }
    internal val rokuClient by lazy { RokuClient(this) }
    internal val fireTvClient by lazy { com.nic.lgpower.devices.firetv.FireTvClient(this) }
    internal val vizioClient by lazy { com.nic.lgpower.devices.vizio.VizioClient(this) }
    internal val sonyClient by lazy { com.nic.lgpower.devices.sony.SonyClient(this) }
    internal val kodiClient by lazy { com.nic.lgpower.devices.kodi.KodiClient(this) }
    internal val plexClient by lazy { com.nic.lgpower.devices.plex.PlexClient(this) }
    internal val jellyfinClient by lazy { com.nic.lgpower.devices.jellyfin.JellyfinClient(this) }
    internal val shieldClient by lazy { ShieldClient(this) }
    internal val shieldMouseClient by lazy { ShieldMouseClient.getInstance(this) }
    internal val btHid by lazy { BluetoothHidClient.getInstance(this) }
    internal val wifiPc by lazy { WifiPcClient.getInstance(this) }
    internal val airMouseSupported: Boolean by lazy {
        com.nic.lgpower.ui.gestures.AirMouseController.isSupported(this)
    }
    internal val airMouseController: com.nic.lgpower.ui.gestures.AirMouseController by lazy {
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
    internal var activeMode: ActiveDeviceMode = ActiveDeviceMode.EMPTY
    internal val samsungMode: Boolean get() = activeMode.isSamsung
    internal val rokuMode: Boolean get() = activeMode.isRoku
    internal val fireTvMode: Boolean get() = activeMode.isFireTv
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
    internal val lgMode: Boolean get() = TvStore.isLgTv(activeMode.device)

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
    internal var smartHomePanel: SmartHomeUi.Panel? = null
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
            override fun sendKeyTap(keyCode: Int, modifiers: Int) { maybeAutoSwitchLinkedTvOnInput(); raw().sendKeyTap(keyCode, modifiers) }
            override fun sendKeyRepeat(keyCode: Int, count: Int, modifiers: Int) { maybeAutoSwitchLinkedTvOnInput(); raw().sendKeyRepeat(keyCode, count, modifiers) }
            override fun sendShortcut(parsed: HidProtocol.ParsedShortcut) { maybeAutoSwitchLinkedTvOnInput(); raw().sendShortcut(parsed) }
            override fun sendText(text: String) { maybeAutoSwitchLinkedTvOnInput(); raw().sendText(text) }
            override fun sendSystemAction(actionId: Int): Boolean { maybeAutoSwitchLinkedTvOnInput(); return raw().sendSystemAction(actionId) }
            override fun releaseAll() = raw().releaseAll()
        }
    }
    internal fun pcSink(): PcInputSink = pcDispatchSink
    @Volatile internal var autoSwitchHdmiEligible = false
    internal fun refreshAutoSwitchHdmiFlag() {
        val activeId = if (pcMode) TvStore.activeId(appPrefs) else null
        autoSwitchHdmiEligible = activeId != null &&
            lastAutoHdmiPcId != activeId &&
            PcExperimental.isAutoSwitchHdmi(appPrefs, activeId)
    }
    internal var lastActiveDeviceId: String? = null
    internal var textInputDialog: android.app.Dialog? = null
    internal var wifiRepairDialog: androidx.appcompat.app.AlertDialog? = null

    internal fun maybeAutoSwitchLinkedTvOnInput() {
        if (!autoSwitchHdmiEligible) return
        autoSwitchHdmiEligible = false
        val curActiveId = TvStore.activeId(appPrefs) ?: return
        if (lastAutoHdmiPcId == curActiveId) return
        if (!PcExperimental.isAutoSwitchHdmi(appPrefs, curActiveId)) return
        lastAutoHdmiPcId = curActiveId
        PcExperimental.switchLinkedTvIfConfigured(this, appPrefs, curActiveId) { ok, switched, msg ->
            if (!ok) {
                // Allow retry on subsequent input if the linked TV was temporarily unreachable/booting
                if (lastAutoHdmiPcId == curActiveId) {
                    lastAutoHdmiPcId = null
                    refreshAutoSwitchHdmiFlag()
                }
            }
            if (!ok || switched) {
                runOnUiThread {
                    if (!isFinishing) Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }
    internal fun bluetoothNotReadyError(): CommandResult.Error? {
        if (!pcMode || wifiPcMode || btHid.isConnected()) return null
        return when (btHid.state()) {
            is BluetoothHidClient.State.NotPaired ->
                CommandResult.Error("PC not paired with this phone — tap status dot or banner to pair")
            BluetoothHidClient.State.NeedsPermission ->
                CommandResult.Error("Grant Bluetooth permission to control this PC")
            BluetoothHidClient.State.BluetoothOff ->
                CommandResult.Error("Turn on Bluetooth to control this PC")
            else -> null
        }
    }
    internal fun sendPcKeyResult(keyCode: Int, mods: Int = 0): CommandResult {
        bluetoothNotReadyError()?.let { return it }
        pcSink().sendKeyTap(keyCode, mods)
        return CommandResult.Success
    }
    internal fun sendPcConsumerResult(usage: Int): CommandResult {
        bluetoothNotReadyError()?.let { return it }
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
            demoPreviewToast = Toast.makeText(this, "Preview · $devName → $actionLabel", Toast.LENGTH_SHORT).also {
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
        val dev = TvStore.active(appPrefs) ?: return CommandResult.Error("No device configured")
        return RemoteDriverRegistry.forDevice(dev)?.sendRemoteKey(this, appPrefs, dev, key)
            ?: CommandResult.Success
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
        @Volatile internal var lastAutoHdmiPcId: String? = null
        fun resetAutoHdmiTracker() { lastAutoHdmiPcId = null }
        const val PREF_PAD_INSTEAD_OF_DPAD = "touchpad_instead_of_dpad"
        const val PREF_FULLSCREEN_TOUCHPAD = "fullscreen_touchpad"
        const val PREF_TOUCHPAD_HAPTIC = "touchpad_haptic"
        const val PREF_SWIPE_PAD_HAPTIC = "swipe_pad_haptic"
        const val PREF_SHOW_VOLUME_BUTTONS = "show_volume_buttons"
        const val PREF_VOLUME_SWIPE = "volume_swipe"
        const val PREF_SHOW_BRIGHTNESS_SLIDER = "show_brightness_slider"
        const val PREF_BRIGHTNESS_SWIPE = "brightness_swipe"
        const val PREF_SHORTCUT_STYLE = "shortcut_style"
        const val STYLE_ICONS = "icons"
        const val STYLE_BUTTONS = "buttons"
        fun getShortcutStyle(prefs: android.content.SharedPreferences): String =
            TvStore.active(prefs)?.shortcutStyle
                ?: prefs.getString(PREF_SHORTCUT_STYLE, STYLE_ICONS)
                ?: STYLE_ICONS
        internal const val MAX_KEY_BACKLOG = 2
        internal const val REQ_BT_PERMS = 501
    }
    internal var shortcutPromptDialog: android.app.Dialog? = null
    internal var shieldCompanionPromptDialog: androidx.appcompat.app.AlertDialog? = null
    internal var shieldMousePairDialog: androidx.appcompat.app.AlertDialog? = null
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
        override fun handleOnBackPressed() {
            when {
                isLocked -> exitTouchpadFn?.invoke()
                airMouseController.isActive -> stopAirMouse()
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
            airMouseController.isActive ||
            pcShortcutsEditMode ||
            pcInputFocused ||
            colorRowOpen ||
            isNavPadNonDefault()
    }
    internal val lockHandler = Handler(Looper.getMainLooper())
    internal val moveThresholdPx = 12f
    internal var lockAnimator: ValueAnimator? = null
    internal var exitTouchpadFn: (() -> Unit)? = null
    internal var moveAccumulator = 0f
    internal val hapticMovePx = 32f
    internal var brightnessDragLevel = 0
    internal var brightnessSentLevel = -1
    internal val brightnessSending = AtomicBoolean(false)
    internal var brightnessSendRunnable: Runnable? = null
    internal var volumeSendRunnable: Runnable? = null
    internal var volumeDragging = false
    // One write in flight at a time, latest level wins: a backlight write is two round
    // trips (createAlert + closeAlert) and a drag produces dozens of levels per second
    internal val brightnessSendLoop: Runnable = object : Runnable {
        override fun run() {
            if (brightnessDragLevel != brightnessSentLevel && brightnessSending.compareAndSet(false, true)) {
                val level = brightnessDragLevel
                brightnessSentLevel = level
                AppExecutors.io { try { client.setBrightness(level) } finally { brightnessSending.set(false) } }
            }
            statusHandler.postDelayed(this, 50)
        }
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
        val incomingBackupUri = if (intent?.action == android.content.Intent.ACTION_VIEW) intent.data else null
        // Recover active device live prefs if an earlier add-device SetupActivity was killed while backgrounded
        if (TvStore.list(appPrefs).isNotEmpty() && appPrefs.getString("tv_ip", "").isNullOrBlank()) {
            TvStore.cancelAdd(appPrefs)
        }
        val openTargetId = intent?.getStringExtra(com.nic.lgpower.ui.widgets.WidgetActionReceiver.EXTRA_TARGET_ID).orEmpty()
        if (openTargetId.isNotBlank() && TvStore.list(appPrefs).any { it.id == openTargetId }) {
            intent?.removeExtra(com.nic.lgpower.ui.widgets.WidgetActionReceiver.EXTRA_TARGET_ID)
            TvStore.switchTo(appPrefs, openTargetId)
            QuickAccessPrefs.notifyActiveDeviceChanged(this, appPrefs)
        }
        // First launch: no device configured — go through setup before showing the remote
        if (TvStore.list(appPrefs).isEmpty() && (client.tvIp.isBlank() || appPrefs.getString("client_key", "").isNullOrBlank())) {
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
        v<View>(R.id.status_dot).setOnClickListener {
            when {
                pcMode && !pcSink().isConnected() -> reconnectActivePc(userTappedBanner = true)
                !tvConnected -> {
                    Toast.makeText(this, "Reconnecting to ${TvStore.activeName(appPrefs)}…", Toast.LENGTH_SHORT).show()
                    startWatching()
                }
            }
        }
        setupSmartHomeMode()
        applyDeviceMode()
        applyVolumeVisibility()

        setStatus(TvStatus.CHECKING)
        scheduleIdlePrewarm(checkUpdates = shouldCheckUpdatesOnIdle)

        // Power — tap = WiFi (turn off, or WoL + retry until TV answers); long-press = Frame TV full off / LG IR blaster
        findViewById<View>(R.id.btn_power).setOnLongClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            if (pcCouchMode) {
                if (wifiPcMode) {
                    Toast.makeText(this, "Sending Wake-on-LAN to PC…", Toast.LENGTH_SHORT).show()
                    val active = TvStore.active(appPrefs)
                    AppExecutors.io {
                        com.nic.lgpower.core.network.WakeOnLan.send(this, active?.ip.orEmpty(), active?.mac.orEmpty())
                    }
                }
                return@setOnLongClickListener true
            }
            if (samsungMode) {
                if (samsungClient.isFrameTv) {
                    Toast.makeText(this, "Powering off Frame TV…", Toast.LENGTH_SHORT).show()
                    sendCommand { samsungClient.togglePower(fullPowerOff = true).toCommandResult() }
                } else {
                    val irManager = getSystemService(CONSUMER_IR_SERVICE) as? ConsumerIrManager
                    if (irManager?.hasIrEmitter() == true) {
                        runCatching { irManager.transmit(38000, SamsungProto.SAMSUNG_IR_POWER_PATTERN) }
                    } else {
                        sendCommand { samsungClient.togglePower(fullPowerOff = true).toCommandResult() }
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
                    Toast.makeText(this, "Sending Wake-on-LAN to PC…", Toast.LENGTH_SHORT).show()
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
                    if (tvIsOn()) client.turnOff() else wakeTv(gen) { client.afterWake() }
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
        setShieldHoldButton(findViewById(R.id.btn_ok), ShieldProto.KEYCODE_DPAD_CENTER) {
            sendKeyCommand { dispatchActiveRemoteKey(RemoteKey.OK) }
        }

        // Cycles navigation mode (fallback if btn_dpad is ever tapped)
        findViewById<View>(R.id.btn_dpad).setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            cycleNavPadMode()
        }

        // Home / Back / Settings
        setShieldHoldButton(findViewById(R.id.btn_home), ShieldProto.KEYCODE_HOME) {
            sendKeyCommand { dispatchActiveRemoteKey(RemoteKey.HOME) }
        }
        setDualPressButton(
            view = findViewById(R.id.btn_back),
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
                    PcExperimental.setCouchMode(appPrefs, id, false)
                    switchActiveDeviceInPlace(null)
                }
                return@setOnLongClickListener true
            }
            sendKeyCommand { dispatchActiveRemoteKey(RemoteKey.MENU_LONG) }
            true
        }

        setupMainPillsAndTouchpads()
    }

    override fun onResume() {
        super.onResume()
        TestLog.resumed(this)
        LowLatencyWifi.acquire(this)
        if (TvStore.list(appPrefs).isEmpty()) {
            startActivity(android.content.Intent(this, SetupActivity::class.java))
            finish()
            return
        }
        TvStore.syncFromLive(appPrefs)
        val activeIdNow = TvStore.activeId(appPrefs)
        val modeChanged =
            activeIdNow != lastActiveDeviceId ||
                samsungMode != TvStore.activeIsSamsung(appPrefs) ||
                rokuMode != TvStore.activeIsRoku(appPrefs) ||
                fireTvMode != TvStore.activeIsFireTv(appPrefs) ||
                vizioMode != TvStore.activeIsVizio(appPrefs) ||
                sonyMode != TvStore.activeIsSony(appPrefs) ||
                kodiMode != TvStore.activeIsKodi(appPrefs) ||
                plexMode != TvStore.activeIsPlex(appPrefs) ||
                jellyfinMode != TvStore.activeIsJellyfin(appPrefs) ||
                shieldMode != TvStore.activeIsAndroidTvFamily(appPrefs) ||
                androidTvMode != TvStore.activeIsAndroidTv(appPrefs) ||
                pcMode != TvStore.activeIsPc(appPrefs) ||
                wifiPcMode != TvStore.activeIsWifiPc(appPrefs) ||
                pcCouchMode != (TvStore.activeIsPc(appPrefs) && PcExperimental.isCouchMode(appPrefs)) ||
                smartHomeMode != TvStore.activeIsSmartHome(appPrefs)
        if (modeChanged) {
            // Apply device/mode changes in-place (instant, zero Activity recreation flash)
            switchActiveDeviceInPlace(newId = null)
            return
        }
        findViewById<TextView>(R.id.tv_main_title).text = TvStore.activeName(appPrefs)
        refreshQuickSwitch()
        airMouseController.setSensitivity(
            com.nic.lgpower.ui.gestures.AirMouseEngine.getSensitivity(appPrefs, TvStore.activeId(appPrefs))
        )
        airMouseController.setBaseGain(airMouseBaseGainForActiveDevice())
        refreshAirMouseUi()
        if (!pcMode) {
            lastAutoHdmiPcId = null
        }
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
                    client.resumeConnection()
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
        maybePromptShortcutStyle()
        maybePromptShieldCompanionPairing()
        // Restore cached values immediately only for LG webOS; other devices fetch fresh live state
        val activeDev = TvStore.active(appPrefs)
        if (lgMode) {
            val cachedVolume = appPrefs.getInt("last_volume", -1)
            val cachedMuted = AppPrefs.getMuted(appPrefs, activeDev)
            if (cachedVolume >= 0) setVolumeState(cachedVolume, cachedMuted)
            val cachedBrightness = appPrefs.getInt("last_brightness", -1)
            if (cachedBrightness >= 0) setBrightnessBar(cachedBrightness)
        } else {
            applyMuteUi(AppPrefs.getMuted(appPrefs, activeDev))
        }
        startWatching()
    }

    internal fun maybePromptShortcutStyle() {
        if (appPrefs.contains(PREF_SHORTCUT_STYLE)) return
        if (shortcutPromptDialog?.isShowing == true) return
        val activeDev = TvStore.active(appPrefs)
        val shortcuts = activeDev?.let { RemoteDriverRegistry.forDevice(it)?.loadShortcuts(this, it) }
            ?: client.loadShortcuts()
        if (shortcuts.isEmpty()) return

        val gen = switchGeneration
        findViewById<View>(R.id.main_root).postDelayed({
            if (isFinishing || isDestroyed || switchGeneration != gen || pcMode || smartHomeMode ||
                appPrefs.contains(PREF_SHORTCUT_STYLE) || shortcutPromptDialog?.isShowing == true
            ) return@postDelayed
            val theme = ThemeManager.getActiveTheme(this)
            val dialog = androidx.appcompat.app.AlertDialog.Builder(this)
                .setTitle("App Shortcut Style")
                .setMessage("Choose how app shortcuts appear on the remote. You can change this anytime in Settings.")
                .setPositiveButton("Compact Icons") { _, _ ->
                    appPrefs.edit().putString(PREF_SHORTCUT_STYLE, STYLE_ICONS).apply()
                    refreshShortcuts()
                }
                .setNegativeButton("Large Buttons") { _, _ ->
                    appPrefs.edit().putString(PREF_SHORTCUT_STYLE, STYLE_BUTTONS).apply()
                    refreshShortcuts()
                }
                .setCancelable(true)
                .create()
            shortcutPromptDialog = dialog
            dialog.show()
            UiKit.styleAlertDialog(dialog, theme)
        }, 350)
    }

    internal fun maybePromptShieldCompanionPairing() {
        if (!shieldMode || androidTvMode) return
        val ip = shieldClient.deviceIp
        if (ip.isBlank() || shieldClient.isServicePaired()) return
        val promptKey = "shield_companion_prompted_$ip"
        if (appPrefs.getBoolean(promptKey, false)) return
        if (shortcutPromptDialog?.isShowing == true ||
            shieldCompanionPromptDialog?.isShowing == true ||
            shieldMousePairDialog?.isShowing == true
        ) return

        findViewById<View>(R.id.main_root).postDelayed({
            if (isFinishing || isDestroyed || !shieldMode || shieldClient.deviceIp != ip || shieldClient.isServicePaired()) return@postDelayed
            if (appPrefs.getBoolean(promptKey, false) ||
                shortcutPromptDialog?.isShowing == true ||
                shieldCompanionPromptDialog?.isShowing == true ||
                shieldMousePairDialog?.isShowing == true
            ) return@postDelayed
            appPrefs.edit().putBoolean(promptKey, true).apply()
            val theme = ThemeManager.getActiveTheme(this)
            val dialog = androidx.appcompat.app.AlertDialog.Builder(this)
                .setTitle("Enable Native Shield Controls")
                .setMessage("Pair Shield Companion Control once so OK long-press, Back, Settings, Trackpad, and installed apps work identically to the official Shield app.")
                .setPositiveButton("Pair Now") { _, _ ->
                    promptShieldMousePairing()
                }
                .setNegativeButton("Not Now", null)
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
        demoPreviewToast?.cancel()
        demoPreviewToast = null
        wifiRepairDialog?.dismiss()
        wifiRepairDialog = null
        shieldMousePairDialog?.dismiss()
        shieldMousePairDialog = null
        shortcutPromptDialog?.dismiss()
        shortcutPromptDialog = null
        shieldCompanionPromptDialog?.dismiss()
        shieldCompanionPromptDialog = null
        stopKeyboardFocus?.invoke()
        stopKeyboardFocus = null
        smartHomeController?.close()
        smartHomeController = null
        smartHomePanel = null
        smartHomeProfileId = null
        statusHandler.removeCallbacksAndMessages(null)
        lockHandler.removeCallbacksAndMessages(null)
        readoutHandler.removeCallbacksAndMessages(null)
        stopAirMouse()
        LowLatencyWifi.release()
        super.onDestroy()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        airMouseController.setFocusPaused(!hasFocus)
        if (!hasFocus) releaseAllActiveHolds()
    }

    internal fun releaseAllActiveHolds() {
        val snapshot = activeHoldReleases.values.toList()
        activeHoldReleases.clear()
        snapshot.forEach { it() }
        if (shieldMode) {
            keyExecutor.execute { shieldClient.releaseAllHeldKeys() }
        }
    }

    override fun onRestoreInstanceState(savedInstanceState: Bundle) {
        // Ensure stale PC textbox text is never replayed onto the PC during state restoration.
        pcResettingInput = true
        super.onRestoreInstanceState(savedInstanceState)
        pcResettingInput = false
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
        stopAirMouse()
        LowLatencyWifi.release()
        demoReceiver?.let { runCatching { unregisterReceiver(it) }; demoReceiver = null }
        if (!isChangingConfigurations && pcMode && !wifiPcMode) {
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
        // Close warm foreground sockets asynchronously when leaving the app so battery isn't wasted.
        shieldClient.disconnect()
        shieldMouseClient.disconnect()
        SamsungTvClient.resetConnection()
        com.nic.lgpower.devices.firetv.FireTvClient.resetConnection()
        wifiPc.disconnect()
        SmartDriverRegistry.closeAll()
        lockAnimator?.cancel()
        lockAnimator = null
        statusHandler.removeCallbacksAndMessages(null)
        lockHandler.removeCallbacksAndMessages(null)
        readoutHandler.removeCallbacksAndMessages(null)
        brightnessSendRunnable = null
        volumeSendRunnable = null
        volumeDragging = false
    }

    override fun onStop() {
        super.onStop()
        NotificationMiniRemote.onAppBackgrounded(this, appPrefs)
    }


    // Backlight has no push channel, so the levels are polled while the TV is on
    internal val levelsRefresh = object : Runnable {
        override fun run() {
            if (!tvConnected || stopWatching == null || !lgMode) return
            val gen = switchGeneration
            AppExecutors.io {
                val s = client.getTvState() ?: return@io
                runOnUiThread {
                    if (isFinishing || switchGeneration != gen || !lgMode) return@runOnUiThread
                    s.brightness?.let { setBrightnessBar(it) }
                    s.volume?.let { setVolumeState(it, s.muted) }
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
        showReleaseNotesDialog("What's new", releases, "Got it") {
            appPrefs.edit().putInt("last_seen_version", BuildConfig.VERSION_CODE).apply()
        }
    }


    internal var lastAppliedWindowModeKey: Pair<Boolean, Int>? = null
    internal var lastExtrasRenderKey: String? = null


    internal val volumeRefreshRunnable = Runnable {
        if (!lgMode) return@Runnable
        val gen = switchGeneration
        AppExecutors.io {
            val state = client.getVolume()
            if (state != null) runOnUiThread {
                if (!isFinishing && switchGeneration == gen && lgMode) {
                    setVolumeState(state.volume, state.muted)
                }
            }
        }
    }


    internal val brightnessRefreshRunnable = Runnable {
        if (!lgMode) return@Runnable
        val gen = switchGeneration
        AppExecutors.io {
            val level = client.getBrightness()
            if (level != null) runOnUiThread {
                if (!isFinishing && switchGeneration == gen && lgMode) {
                    setBrightnessBar(level)
                }
            }
        }
    }


    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (smartHomeMode) return super.onKeyDown(keyCode, event)
        if (pcMode) {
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
                if (activeMode.caps.supportsExactVolumeSlider || shieldMode) {
                    currentVolume?.let { setVolumeState((it + 1).coerceIn(0, 100), currentMuted) }
                }
                sendKeyCommand { dispatchActiveRemoteKey(RemoteKey.VOL_UP) }
                if (lgMode) scheduleVolumeRefresh()
                true
            }
            KeyEvent.KEYCODE_VOLUME_DOWN -> {
                if (activeMode.caps.supportsExactVolumeSlider || shieldMode) {
                    currentVolume?.let { setVolumeState((it - 1).coerceIn(0, 100), currentMuted) }
                }
                sendKeyCommand { dispatchActiveRemoteKey(RemoteKey.VOL_DOWN) }
                if (lgMode) scheduleVolumeRefresh()
                true
            }
            else -> super.onKeyDown(keyCode, event)
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_BT_PERMS && pcMode && !wifiPcMode) {
            startWatching()
        }
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        TestLog.touch(ev)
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
        return super.dispatchTouchEvent(ev)
    }

    internal val readoutHandler = Handler(Looper.getMainLooper())

    internal fun sendShieldKeyRelease(keyCode: Int) {
        keyExecutor.execute {
            shieldClient.sendKey(keyCode, ShieldProto.DIR_END_LONG)
        }
    }

    internal fun sendCommand(block: () -> CommandResult) = runCommand(block) { AppExecutors.io { it.run() } }

    internal fun sendKeyCommand(block: () -> CommandResult) = sendKeyCommand(haptic = true, block = block)

    internal fun sendKeyCommand(haptic: Boolean, block: () -> CommandResult) {
        keyBacklog.incrementAndGet()
        val queuedAt = keyGate.now()
        runCommand({ try { runKey(queuedAt, block) } finally { keyBacklog.decrementAndGet() } }, haptic = haptic) { keyExecutor.execute(it) }
    }

    // A null result is a press skipped behind a failed one, which already toasted
    internal fun runCommand(block: () -> CommandResult?, haptic: Boolean = true, launch: (Runnable) -> Unit) {
        if (haptic) window.decorView.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        launch(Runnable {
            val result = block()
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                when (result) {
                    is CommandResult.NeedsPairing -> {
                        val msg = when {
                            kodiMode -> "Kodi rejected login — update credentials in Device Details"
                            plexMode -> "Plex player rejected request — check Advertise as player"
                            jellyfinMode -> "Jellyfin login expired — update credentials in Device Details"
                            sonyMode -> "Sony TV rejected Pre-Shared Key — update it in Device Details"
                            vizioMode -> "Vizio pairing expired — re-pair PIN in Device Details"
                            fireTvMode -> "Accept the ADB debugging prompt on your Fire TV"
                            rokuMode -> "Enable Control by mobile apps in Roku Network settings"
                            else -> "Accept pairing on your TV, then try again"
                        }
                        Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
                    }
                    is CommandResult.Error ->
                        Toast.makeText(this, result.message, Toast.LENGTH_SHORT).show()
                    else -> {}
                }
            }
        })
    }
}
