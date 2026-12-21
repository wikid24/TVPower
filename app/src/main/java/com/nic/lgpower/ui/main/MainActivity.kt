package com.nic.lgpower.ui.main

import android.animation.ValueAnimator
import android.app.ActivityManager
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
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
import android.view.animation.LinearInterpolator
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import androidx.appcompat.content.res.AppCompatResources
import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.widget.Button
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.widget.doAfterTextChanged
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import com.nic.lgpower.core.AppExecutors
import com.nic.lgpower.core.AppUpdater
import com.nic.lgpower.core.HeadlessIdleReaper
import com.nic.lgpower.core.HoldTracker
import com.nic.lgpower.core.HomeNetworkDetector
import com.nic.lgpower.core.KeyFailGate
import com.nic.lgpower.core.LowLatencyWifi
import com.nic.lgpower.core.ReleaseNotes
import com.nic.lgpower.core.RightPill
import com.nic.lgpower.core.TvStore
import com.nic.lgpower.devices.androidtv.ShieldAdbClient
import com.nic.lgpower.devices.androidtv.ShieldClient
import com.nic.lgpower.devices.androidtv.ShieldMouseClient
import com.nic.lgpower.devices.androidtv.ShieldMouseProto
import com.nic.lgpower.devices.androidtv.ShieldProto
import com.nic.lgpower.devices.androidtv.ShieldSwipePadGesture
import com.nic.lgpower.devices.pc.BluetoothHidClient
import com.nic.lgpower.devices.pc.HidProtocol
import com.nic.lgpower.devices.pc.PcExperimental
import com.nic.lgpower.devices.pc.PcInputSink
import com.nic.lgpower.devices.pc.PcTouchpadGesture
import com.nic.lgpower.devices.pc.WifiPcClient
import com.nic.lgpower.devices.pc.WifiPcProto
import com.nic.lgpower.devices.roku.RokuClient
import com.nic.lgpower.devices.roku.RokuProto
import com.nic.lgpower.devices.samsung.SamsungProto
import com.nic.lgpower.devices.samsung.SamsungTvClient
import com.nic.lgpower.devices.smarthome.SmartDriverRegistry
import com.nic.lgpower.devices.smarthome.SmartHomeController
import com.nic.lgpower.devices.smarthome.SmartHomeUi
import com.nic.lgpower.devices.webos.TvDiscovery
import com.nic.lgpower.devices.webos.TvIpHeal
import com.nic.lgpower.devices.webos.WebOsClient
import com.nic.lgpower.quickaccess.NotificationMiniRemote
import com.nic.lgpower.quickaccess.QuickAccessPrefs
import com.nic.lgpower.ui.settings.SettingsActivity
import com.nic.lgpower.ui.settings.SettingsBackupUi
import com.nic.lgpower.ui.settings.showReleaseNotesDialog
import com.nic.lgpower.ui.setup.SetupActivity
import com.nic.lgpower.ui.theme.ColorUtil
import com.nic.lgpower.ui.theme.IconRenderer
import com.nic.lgpower.ui.theme.SystemBars
import com.nic.lgpower.ui.theme.ThemeConfig
import com.nic.lgpower.ui.theme.ThemeManager
import com.nic.lgpower.ui.views.LockRevealView
import com.nic.lgpower.ui.views.ShieldTouchpadGesture
import com.nic.lgpower.ui.views.TouchpadGesture
import com.nic.lgpower.ui.views.UiKit
import com.nic.lgpower.ui.views.showPickerSheet
import com.nic.lgpower.ui.views.showWarningSheet
import com.nic.lgpower.ui.widgets.WidgetRenderer
import com.nic.lgpower.BuildConfig
import com.nic.lgpower.R
import com.nic.lgpower.TestLog
import com.nic.lgpower.devices.webos.LgIrCodes

class MainActivity : AppCompatActivity() {

    internal val client by lazy { WebOsClient(this) }
    internal val samsungClient by lazy { SamsungTvClient(this) }
    internal val rokuClient by lazy { RokuClient(this) }
    internal val shieldClient by lazy { ShieldClient(this) }
    internal val shieldMouseClient by lazy { ShieldMouseClient.getInstance(this) }
    internal val btHid by lazy { BluetoothHidClient.getInstance(this) }
    internal val wifiPc by lazy { WifiPcClient.getInstance(this) }
    internal var activeMode: ActiveDeviceMode = ActiveDeviceMode.EMPTY
    internal val samsungMode: Boolean get() = activeMode.isSamsung
    internal val rokuMode: Boolean get() = activeMode.isRoku
    internal val shieldMode: Boolean get() = activeMode.isShieldFamily
    internal val androidTvMode: Boolean get() = activeMode.isAndroidTv
    internal val pcMode: Boolean get() = activeMode.isPc
    internal val wifiPcMode: Boolean get() = activeMode.isWifiPc
    internal val pcCouchMode: Boolean get() = activeMode.isCouchMode
    internal val smartHomeMode: Boolean get() = activeMode.isSmartHome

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
    internal fun bluetoothNotReadyError(): WebOsClient.Result.Error? {
        if (!pcMode || wifiPcMode || btHid.isConnected()) return null
        return when (btHid.state()) {
            is BluetoothHidClient.State.NotPaired ->
                WebOsClient.Result.Error("PC not paired with this phone — tap status dot or banner to pair")
            BluetoothHidClient.State.NeedsPermission ->
                WebOsClient.Result.Error("Grant Bluetooth permission to control this PC")
            BluetoothHidClient.State.BluetoothOff ->
                WebOsClient.Result.Error("Turn on Bluetooth to control this PC")
            else -> null
        }
    }
    internal fun sendPcKeyResult(keyCode: Int, mods: Int = 0): WebOsClient.Result {
        bluetoothNotReadyError()?.let { return it }
        pcSink().sendKeyTap(keyCode, mods)
        return WebOsClient.Result.Success
    }
    internal fun sendPcConsumerResult(usage: Int): WebOsClient.Result {
        bluetoothNotReadyError()?.let { return it }
        pcSink().sendShortcut(HidProtocol.ParsedShortcut.ConsumerKey(usage))
        return WebOsClient.Result.Success
    }
    internal fun sendSamsungKeyResult(key: String): WebOsClient.Result =
        when (val r = samsungClient.sendKey(key)) {
            SamsungTvClient.Result.Success -> WebOsClient.Result.Success
            is SamsungTvClient.Result.Error -> WebOsClient.Result.Error(r.message)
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
    internal fun runKey(queuedAt: Long, block: () -> WebOsClient.Result): WebOsClient.Result? =
        keyGate.run(queuedAt, { it !is WebOsClient.Result.Success }, block)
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
    internal val pendingShortcutIcons = HashMap<String, MutableList<Pair<WebOsClient.TvApp, android.widget.ImageView>>>()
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
    internal var numpadOpen = false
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
                pcShortcutsEditMode -> {
                    pcShortcutsEditMode = false
                    refreshPcShortcuts()
                }
                pcInputFocused -> dismissPcSoftKeyboard()
                numpadOpen -> setNumpadMode(false)
                colorRowOpen -> {
                    colorRowOpen = false
                    slideRow().visibility = View.GONE
                    findViewById<View>(R.id.normal_bottom_row).visibility = View.VISIBLE
                }
                isNavPadNonDefault() -> {
                    navPadMode = defaultNavPadMode()
                    applyPadMode()
                }
            }
        }
    }
    internal fun updateBackCallback() {
        backCallback.isEnabled = isLocked || pcShortcutsEditMode || pcInputFocused || numpadOpen || colorRowOpen || isNavPadNonDefault()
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
        } else if (shouldCheckUpdatesOnIdle) {
            maybeShowWhatsNew()
        }
        setupTitlePicker()
        if (usePcTrackpadLayout) {
            setupPcModeControls()
            pcControlsInitialized = true
        }
        v<View>(R.id.status_dot).setOnClickListener {
            if (pcMode && !pcSink().isConnected()) {
                reconnectActivePc(userTappedBanner = true)
            }
        }
        setupSmartHomeMode()
        applyDeviceMode()
        applyVolumeVisibility()

        setStatus(TvStatus.CHECKING)
        scheduleIdlePrewarm(checkUpdates = shouldCheckUpdatesOnIdle)

        // Power — tap = WiFi (turn off, or WoL + retry until TV answers); long-press = Frame TV full off / IR blaster
        findViewById<View>(R.id.btn_power).setOnLongClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            if (pcCouchMode) {
                if (wifiPcMode) {
                    Toast.makeText(this, "Sending Wake-on-LAN to PC…", Toast.LENGTH_SHORT).show()
                    AppExecutors.io { client.sendWakeOnLan() }
                }
                return@setOnLongClickListener true
            }
            if (samsungMode) {
                if (samsungClient.isFrameTv) {
                    Toast.makeText(this, "Powering off Frame TV…", Toast.LENGTH_SHORT).show()
                    AppExecutors.io { samsungClient.togglePower(fullPowerOff = true) }
                } else {
                    val irManager = getSystemService(CONSUMER_IR_SERVICE) as? ConsumerIrManager
                    if (irManager?.hasIrEmitter() == true) {
                        runCatching { irManager.transmit(38000, SamsungProto.SAMSUNG_IR_POWER_PATTERN) }
                    } else {
                        AppExecutors.io { samsungClient.togglePower(fullPowerOff = true) }
                    }
                }
                return@setOnLongClickListener true
            }
            val irManager = getSystemService(CONSUMER_IR_SERVICE) as? ConsumerIrManager
            if (irManager?.hasIrEmitter() == true)
                runCatching { irManager.transmit(LgIrCodes.CARRIER_HZ, LgIrCodes.LG_POWER_PATTERN) }
            true
        }
        findViewById<View>(R.id.btn_power).setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            if (pcCouchMode) {
                if (!pcSink().isConnected() && wifiPcMode) {
                    Toast.makeText(this, "Sending Wake-on-LAN to PC…", Toast.LENGTH_SHORT).show()
                    AppExecutors.io { client.sendWakeOnLan() }
                } else {
                    showPcCouchPowerSheet()
                }
                return@setOnClickListener
            }
            if (shieldMode) {
                sendKeyCommand { shieldClient.pressPower() }
                return@setOnClickListener
            }
            if (samsungMode) {
                AppExecutors.io { samsungClient.togglePower(fullPowerOff = false) }
                return@setOnClickListener
            }
            if (rokuMode) {
                AppExecutors.io { rokuClient.togglePower() }
                return@setOnClickListener
            }
            val gen = ++wakeHomeGen
            AppExecutors.io {
                if (tvIsOn()) client.turnOff() else wakeTv(gen) { client.afterWake() }
            }
        }

        // Screen Off — WiFi (LG webOS only)
        findViewById<View>(R.id.btn_screen_off).setOnClickListener {
            if (pcCouchMode || shieldMode || samsungMode || rokuMode || currentScreenOff) return@setOnClickListener
            setScreenOffButton(true)
            sendCommand { client.turnOffScreen() }
        }

        // D-pad
        val dpadHl = setupDpadHighlight()
        setDpadRepeatListener(findViewById(R.id.btn_up),    0, dpadHl, ShieldProto.KEYCODE_DPAD_UP)    { when { pcCouchMode -> sendPcKeyResult(HidProtocol.KEY_UP); samsungMode -> sendSamsungKeyResult(SamsungProto.KEY_UP); rokuMode -> rokuClient.pressKey(RokuProto.KEY_UP); else -> client.pressUp() } }
        setDpadRepeatListener(findViewById(R.id.btn_right), 1, dpadHl, ShieldProto.KEYCODE_DPAD_RIGHT) { when { pcCouchMode -> sendPcKeyResult(HidProtocol.KEY_RIGHT); samsungMode -> sendSamsungKeyResult(SamsungProto.KEY_RIGHT); rokuMode -> rokuClient.pressKey(RokuProto.KEY_RIGHT); else -> client.pressRight() } }
        setDpadRepeatListener(findViewById(R.id.btn_down),  2, dpadHl, ShieldProto.KEYCODE_DPAD_DOWN)  { when { pcCouchMode -> sendPcKeyResult(HidProtocol.KEY_DOWN); samsungMode -> sendSamsungKeyResult(SamsungProto.KEY_DOWN); rokuMode -> rokuClient.pressKey(RokuProto.KEY_DOWN); else -> client.pressDown() } }
        setDpadRepeatListener(findViewById(R.id.btn_left),  3, dpadHl, ShieldProto.KEYCODE_DPAD_LEFT)  { when { pcCouchMode -> sendPcKeyResult(HidProtocol.KEY_LEFT); samsungMode -> sendSamsungKeyResult(SamsungProto.KEY_LEFT); rokuMode -> rokuClient.pressKey(RokuProto.KEY_LEFT); else -> client.pressLeft() } }
        setShieldHoldButton(findViewById(R.id.btn_ok), ShieldProto.KEYCODE_DPAD_CENTER) {
            sendKeyCommand { when { pcCouchMode -> sendPcKeyResult(HidProtocol.KEY_ENTER); samsungMode -> sendSamsungKeyResult(SamsungProto.KEY_ENTER); rokuMode -> rokuClient.pressKey(RokuProto.KEY_SELECT); else -> client.pressEnter() } }
        }

        // Cycles navigation mode (fallback if btn_dpad is ever tapped)
        findViewById<View>(R.id.btn_dpad).setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            cycleNavPadMode()
        }

        // Home / Back / Settings
        setShieldHoldButton(findViewById(R.id.btn_home), ShieldProto.KEYCODE_HOME) {
            if (pcCouchMode) {
                sendPcKeyResult(HidProtocol.KEY_HOME)
            } else {
                sendKeyCommand {
                    when {
                        samsungMode -> sendSamsungKeyResult(SamsungProto.KEY_HOME)
                        rokuMode -> rokuClient.pressKey(RokuProto.KEY_HOME)
                        else -> client.pressKey("HOME")
                    }
                }
            }
        }
        setDualPressButton(
            view = findViewById(R.id.btn_back),
            onShortPress = {
                sendKeyCommand {
                    when {
                        pcCouchMode -> sendPcKeyResult(HidProtocol.KEY_BACKSPACE)
                        shieldMode -> shieldClient.pressBack()
                        samsungMode -> sendSamsungKeyResult(SamsungProto.KEY_RETURN)
                        rokuMode -> rokuClient.pressKey(RokuProto.KEY_BACK)
                        else -> client.pressKey("BACK")
                    }
                }
            },
            onLongPress = {
                if (pcCouchMode) {
                    sendPcKeyResult(HidProtocol.KEY_ESC)
                } else {
                    sendKeyCommand {
                        when {
                            shieldMode -> shieldClient.pressHome()
                            samsungMode -> sendSamsungKeyResult(SamsungProto.KEY_EXIT)
                            rokuMode -> rokuClient.pressKey(RokuProto.KEY_HOME)
                            else -> client.pressKey("EXIT")
                        }
                    }
                }
            },
        )
        findViewById<View>(R.id.btn_settings).setOnClickListener {
            if (pcCouchMode) {
                it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                showPcMoreCategoriesSheet()
                return@setOnClickListener
            }
            if (shieldMode) releaseAllActiveHolds()
            if (shieldMode && !androidTvMode && !shieldClient.isServicePaired()) {
                promptShieldMousePairing { sendKeyCommand { shieldClient.pressSettings() } }
            } else {
                sendKeyCommand {
                    when {
                        shieldMode -> shieldClient.pressSettings()
                        samsungMode -> sendSamsungKeyResult(SamsungProto.KEY_MENU)
                        rokuMode -> rokuClient.pressKey(RokuProto.KEY_INFO)
                        else -> client.pressKey("MENU")
                    }
                }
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
            sendKeyCommand {
                when {
                    shieldMode -> shieldClient.pressMenu()
                    samsungMode -> sendSamsungKeyResult(SamsungProto.KEY_TOOLS)
                    rokuMode -> rokuClient.pressKey(RokuProto.KEY_INSTANT_REPLAY)
                    else -> client.pressKey("HOME")
                }
            }
            true
        }

        // Volume + Mute
        var volumeDragLevel = 0
        var volumeSentLevel = -1
        val volumeSending = AtomicBoolean(false)
        var volumeSendRunnable: Runnable? = null
        // With a receiver on ARC the drag is replayed as volume key presses, one step per
        // level, and the loop keeps going after release until it has caught up.
        var volumeStepping = false
        var volumeDragging = false
        val volumeSendLoop: Runnable = object : Runnable {
            override fun run() {
                if (volumeDragLevel != volumeSentLevel && volumeSending.compareAndSet(false, true)) {
                    if (volumeStepping) {
                        val up = volumeDragLevel > volumeSentLevel
                        volumeSentLevel += if (up) 1 else -1
                        val queuedAt = keyGate.now()
                        keyExecutor.execute {
                            try {
                                runKey(queuedAt) {
                                    when {
                                        pcCouchMode -> sendPcConsumerResult(if (up) HidProtocol.CONSUMER_VOL_UP else HidProtocol.CONSUMER_VOL_DOWN)
                                        shieldMode -> if (up) shieldClient.volumeUp() else shieldClient.volumeDown()
                                        samsungMode -> sendSamsungKeyResult(if (up) SamsungProto.KEY_VOLUP else SamsungProto.KEY_VOLDOWN)
                                        rokuMode -> rokuClient.pressKey(if (up) RokuProto.KEY_VOLUME_UP else RokuProto.KEY_VOLUME_DOWN)
                                        else -> if (up) client.volumeUp() else client.volumeDown()
                                    }
                                }
                            }
                            finally { volumeSending.set(false) }
                        }
                    } else {
                        val level = volumeDragLevel
                        volumeSentLevel = level
                        AppExecutors.io { try { client.setVolume(level) } finally { volumeSending.set(false) } }
                    }
                }
                if (volumeStepping && !volumeDragging && volumeDragLevel == volumeSentLevel) {
                    volumeSendRunnable = null
                    if (!pcCouchMode && !shieldMode && !samsungMode && !rokuMode) scheduleVolumeRefresh()
                    return
                }
                statusHandler.postDelayed(this, if (volumeStepping) 80 else 50)
            }
        }
        setupPillDrag(
            pillId = R.id.volume_pill,
            barId  = R.id.volume_bar,
            getLevel = { currentVolume },
            onTapUp   = { currentVolume?.let { setVolumeState((it + 1).coerceIn(0, 100), currentMuted) }
                          val queuedAt = keyGate.now()
                          keyExecutor.execute {
                              runKey(queuedAt) {
                                  when {
                                      pcCouchMode -> sendPcConsumerResult(HidProtocol.CONSUMER_VOL_UP)
                                      shieldMode -> shieldClient.volumeUp()
                                      samsungMode -> sendSamsungKeyResult(SamsungProto.KEY_VOLUP)
                                      rokuMode -> rokuClient.pressKey(RokuProto.KEY_VOLUME_UP)
                                      else -> client.volumeUp()
                                  }
                              }
                              if (!pcCouchMode && !shieldMode && !samsungMode && !rokuMode) scheduleVolumeRefresh()
                          } },
            onTapDown = { currentVolume?.let { setVolumeState((it - 1).coerceIn(0, 100), currentMuted) }
                          val queuedAt = keyGate.now()
                          keyExecutor.execute {
                              runKey(queuedAt) {
                                  when {
                                      pcCouchMode -> sendPcConsumerResult(HidProtocol.CONSUMER_VOL_DOWN)
                                      shieldMode -> shieldClient.volumeDown()
                                      samsungMode -> sendSamsungKeyResult(SamsungProto.KEY_VOLDOWN)
                                      rokuMode -> rokuClient.pressKey(RokuProto.KEY_VOLUME_DOWN)
                                      else -> client.volumeDown()
                                  }
                              }
                              if (!pcCouchMode && !shieldMode && !samsungMode && !rokuMode) scheduleVolumeRefresh()
                          } },
            onDragEnd = { level ->
                volumeDragging = false
                if (!samsungMode && !rokuMode && !pcCouchMode) setVolumeState(level, currentMuted)
                if (volumeStepping) {
                    volumeDragLevel = level
                    if (volumeSendRunnable == null) {
                        volumeSendRunnable = volumeSendLoop
                        statusHandler.post(volumeSendLoop)
                    }
                    return@setupPillDrag
                }
                statusHandler.removeCallbacks(volumeSendLoop)
                volumeSendRunnable = null
                AppExecutors.io {
                    // A send from the drag loop may still be in flight; if it lands after
                    // this one the TV ends up at the older level, so wait it out first.
                    val until = System.currentTimeMillis() + 1_500
                    while (volumeSending.get() && System.currentTimeMillis() < until) Thread.sleep(20)
                    client.setVolume(level)
                    client.settleVolume(level)
                    scheduleVolumeRefresh()
                }
            },
            onDragMove = { level ->
                if (!volumeDragging) {
                    volumeDragging = true
                    if (volumeSendRunnable == null) {
                        volumeStepping = pcCouchMode || shieldMode || samsungMode || rokuMode || client.volumeNeedsKeys
                        if (volumeStepping) volumeSentLevel = currentVolume ?: level
                    }
                }
                volumeDragLevel = level
                if (volumeSendRunnable == null) {
                    volumeSendRunnable = volumeSendLoop
                    statusHandler.post(volumeSendLoop)
                }
            },
            sliderEnabled = { true },
            swipeEnabled = { TvStore.devBool(appPrefs, PREF_VOLUME_SWIPE, true) }
        )
        findViewById<View>(R.id.btn_mute).setOnClickListener {
            val nextMuted = !currentMuted
            val v = currentVolume
            if (v != null && !samsungMode && !rokuMode && !pcCouchMode) setVolumeState(v, nextMuted) else applyMuteUi(nextMuted)
            sendKeyCommand {
                when {
                    pcCouchMode -> sendPcConsumerResult(HidProtocol.CONSUMER_MUTE)
                    shieldMode -> shieldClient.muteToggle()
                    samsungMode -> sendSamsungKeyResult(SamsungProto.KEY_MUTE)
                    rokuMode -> rokuClient.pressKey(RokuProto.KEY_VOLUME_MUTE)
                    else -> {
                        val r = client.muteToggle()
                        statusHandler.removeCallbacks(volumeRefreshRunnable)
                        statusHandler.postDelayed(volumeRefreshRunnable, 1500)
                        r
                    }
                }
            }
        }

        // Right pill (brightness or channel) — configured in onResume via configureRightPill()

        // Input / Source (PC Couch mode = PC keyboard Menu key; Android TV = TV Input; Roku = Input picker)
        findViewById<View>(R.id.btn_input).setOnClickListener {
            if (pcCouchMode) {
                it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                sendPcKeyResult(HidProtocol.KEY_MENU)
                return@setOnClickListener
            }
            if (androidTvMode) {
                it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                sendKeyCommand { shieldClient.pressInput() }
                return@setOnClickListener
            }
            if (shieldMode) return@setOnClickListener
            it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            if (samsungMode) {
                sendKeyCommand { sendSamsungKeyResult(SamsungProto.KEY_SOURCE) }
                return@setOnClickListener
            }
            if (rokuMode) {
                val gen = switchGeneration
                AppExecutors.io {
                    val found = rokuClient.listInputs()
                    val inputs = found.ifEmpty {
                        listOf(
                            WebOsClient.InputSource("tvinput.hdmi1", "HDMI 1"),
                            WebOsClient.InputSource("tvinput.hdmi2", "HDMI 2"),
                            WebOsClient.InputSource("tvinput.hdmi3", "HDMI 3"),
                            WebOsClient.InputSource("tvinput.hdmi4", "HDMI 4"),
                            WebOsClient.InputSource("tvinput.dtv", "Live TV"),
                        )
                    }
                    runOnUiThread {
                        if (isFinishing || isDestroyed || switchGeneration != gen || !rokuMode) return@runOnUiThread
                        val items = inputs.map { inp -> Triple(inp.id, inp.label, false) }
                        showPickerSheet("Roku Inputs", items) { inputId ->
                            sendCommand { rokuClient.launchApp(inputId) }
                        }
                    }
                }
                return@setOnClickListener
            }
            val gen = switchGeneration
            AppExecutors.io {
                val (inputs, error) = client.getExternalInputList()
                runOnUiThread {
                    if (isFinishing || isDestroyed || switchGeneration != gen || pcMode || shieldMode || samsungMode || rokuMode || smartHomeMode) return@runOnUiThread
                    if (error != null || inputs.isEmpty()) {
                        Toast.makeText(this, error ?: "No inputs found", Toast.LENGTH_SHORT).show()
                        return@runOnUiThread
                    }
                    showInputPicker(inputs)
                }
            }
        }

        // Picture mode (LG) / Ambient & Art Mode (Samsung) / Instant Replay (Roku)
        findViewById<View>(R.id.btn_picture).setOnClickListener {
            if (shieldMode) return@setOnClickListener
            it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            if (samsungMode) {
                sendKeyCommand { sendSamsungKeyResult(SamsungProto.KEY_AMBIENT) }
                return@setOnClickListener
            }
            if (rokuMode) {
                sendKeyCommand { rokuClient.pressKey(RokuProto.KEY_INSTANT_REPLAY) }
                return@setOnClickListener
            }
            showPicturePicker()
        }

        // Sound mode (LG) / TV Guide (Samsung) / Find Remote (Roku)
        findViewById<View>(R.id.btn_sound).setOnClickListener {
            if (shieldMode) return@setOnClickListener
            it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            if (samsungMode) {
                sendKeyCommand { sendSamsungKeyResult(SamsungProto.KEY_GUIDE) }
                return@setOnClickListener
            }
            if (rokuMode) {
                sendKeyCommand { rokuClient.pressKey(RokuProto.KEY_FIND_REMOTE) }
                return@setOnClickListener
            }
            showSoundPicker()
        }

        // More Actions ("..." button on LG Magic Remote -> SCREEN_REMOTE pointer key)
        findViewById<View>(R.id.btn_more_actions).setOnClickListener {
            if (shieldMode || samsungMode || rokuMode) return@setOnClickListener
            it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            sendKeyCommand { client.openMoreActions() }
        }

        // Color buttons — tap Colors to show; row stays up so colors can be spammed,
        // only a tap outside it (dispatchTouchEvent) restores the normal row
        findViewById<View>(R.id.btn_colors).setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            if (!colorRowJustDismissed) {
                slideRowId = R.id.color_buttons_row
                colorRowOpen = true
                slideRow().visibility = View.VISIBLE
                findViewById<View>(R.id.normal_bottom_row).visibility = View.GONE
            }
        }
        findViewById<View>(R.id.btn_media).setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            if (!colorRowJustDismissed) {
                slideRowId = R.id.media_buttons_row
                colorRowOpen = true
                slideRow().visibility = View.VISIBLE
                findViewById<View>(R.id.normal_bottom_row).visibility = View.GONE
            }
        }
        listOf(
            Triple(R.id.btn_color_red, "RED", ShieldProto.KEYCODE_PROG_RED),
            Triple(R.id.btn_color_green, "GREEN", ShieldProto.KEYCODE_PROG_GREEN),
            Triple(R.id.btn_color_yellow, "YELLOW", ShieldProto.KEYCODE_PROG_YELLOW),
            Triple(R.id.btn_color_blue, "BLUE", ShieldProto.KEYCODE_PROG_BLUE),
            Triple(R.id.btn_media_rew, "REWIND", ShieldProto.KEYCODE_MEDIA_REWIND),
            Triple(R.id.btn_media_play, "PLAY", ShieldProto.KEYCODE_MEDIA_PLAY),
            Triple(R.id.btn_media_pause, "PAUSE", ShieldProto.KEYCODE_MEDIA_PAUSE),
            Triple(R.id.btn_media_play_pause, "PLAY", ShieldProto.KEYCODE_MEDIA_PLAY_PAUSE),
            Triple(R.id.btn_media_ff, "FASTFORWARD", ShieldProto.KEYCODE_MEDIA_FAST_FORWARD),
        ).forEach { (id, webOsKey, shieldKey) ->
            setShieldHoldButton(findViewById(id), shieldKey) {
                sendKeyCommand {
                    when {
                        pcCouchMode -> when (id) {
                            R.id.btn_media_rew -> sendPcConsumerResult(HidProtocol.CONSUMER_PREV_TRACK)
                            R.id.btn_media_play_pause, R.id.btn_media_play, R.id.btn_media_pause ->
                                sendPcConsumerResult(HidProtocol.CONSUMER_PLAY_PAUSE)
                            R.id.btn_media_ff -> sendPcConsumerResult(HidProtocol.CONSUMER_NEXT_TRACK)
                            else -> WebOsClient.Result.Success
                        }
                        samsungMode -> sendSamsungKeyResult(SamsungProto.mapKey(webOsKey))
                        rokuMode -> when (id) {
                            R.id.btn_media_rew -> rokuClient.pressKey(RokuProto.KEY_REV)
                            R.id.btn_media_play_pause, R.id.btn_media_play, R.id.btn_media_pause ->
                                rokuClient.pressKey(RokuProto.KEY_PLAY)
                            R.id.btn_media_ff -> rokuClient.pressKey(RokuProto.KEY_FWD)
                            else -> WebOsClient.Result.Success
                        }
                        else -> client.pressKey(webOsKey)
                    }
                }
            }
        }

        // Numpad mode — lazily inflated via ViewStub on first tap of 123 / Numpad
        findViewById<View>(R.id.btn_numpad).setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            setNumpadMode(true)
        }

        // App settings
        findViewById<View>(R.id.btn_app_settings).setOnClickListener {
            startActivity(android.content.Intent(this, SettingsActivity::class.java))
        }

        // Keyboard
        findViewById<View>(R.id.btn_keyboard).setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            showTextInputDialog()
        }

        // Fullscreen Touchpad overlay — lazily inflated via ViewStub only if fullscreen touchpad is used
        var touchpadOverlay: View? = null
        var touchpadHint: View? = null
        var btnExit: View? = null
        var lockReveal: LockRevealView? = null
        var btnClick: android.widget.Button? = null
        var btnRightClick: android.widget.Button? = null
        var btnTpBack: android.widget.ImageButton? = null

        fun resetBorder() {
            lockAnimator?.cancel()
            lockAnimator = null
            lockReveal?.setProgress(0f)
        }

        // The overlay follows the theme: a light scrim and dark text on light themes
        fun styleTouchpadOverlay() {
            val th = ThemeManager.getActiveTheme(this)
            val showSplitMouse = pcCouchMode || (shieldMode && !androidTvMode)
            lockReveal?.scrimColor = ColorUtil.withAlpha(th.windowBg, 0xF2)
            (touchpadHint as? TextView)?.setTextColor(ColorUtil.withAlpha(th.primaryText, 0x99))
            btnClick?.apply {
                text = if (showSplitMouse) "Left" else "Click"
                setTextColor(th.primaryText)
                backgroundTintList = android.content.res.ColorStateList.valueOf(th.surfaceBg)
            }
            btnRightClick?.apply {
                visibility = if (showSplitMouse) View.VISIBLE else View.GONE
                setTextColor(th.primaryText)
                backgroundTintList = android.content.res.ColorStateList.valueOf(th.surfaceBg)
            }
            btnTpBack?.backgroundTintList = android.content.res.ColorStateList.valueOf(th.surfaceBg)
            btnTpBack?.imageTintList = android.content.res.ColorStateList.valueOf(th.primaryText)
        }

        fun exitTouchpad() {
            lockHandler.removeCallbacksAndMessages(null)
            resetBorder()
            isLocked = false
            hasMoved = false
            touchpadOverlay?.visibility = View.GONE
            btnExit?.visibility = View.GONE
            touchpadHint?.visibility = View.GONE
        }
        exitTouchpadFn = ::exitTouchpad

        // Overlay & pad-surface multi-touch gestures (haptics per-device, off by default)
        val touchpadHaptic = { TvStore.devBool(appPrefs, PREF_TOUCHPAD_HAPTIC, false) }
        val overlayGesture = TouchpadGesture(client, resources.displayMetrics.density, hapticMovePx, touchpadHaptic)
        val shieldOverlayMouseGesture = ShieldTouchpadGesture(shieldMouseClient, resources.displayMetrics.density, hapticMovePx, touchpadHaptic)
        val shieldPadMouseGesture = ShieldTouchpadGesture(shieldMouseClient, resources.displayMetrics.density, hapticMovePx, touchpadHaptic)
        val shieldStepPx = 28f * resources.displayMetrics.density
        var shieldPadMoved = false
        var shieldPadAccX = 0f
        var shieldPadAccY = 0f
        var shieldPadLastX = 0f
        var shieldPadLastY = 0f
        fun handleShieldPadTouch(v: View, event: MotionEvent): Boolean {
            if (shieldMouseClient.isReady()) {
                return shieldOverlayMouseGesture.onTouch(v, event)
            }
            if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                val ip = shieldClient.deviceIp
                if (ip.isNotBlank() && !shieldMouseClient.isPaired(ip)) {
                    promptShieldMousePairing()
                } else if (ip.isNotBlank()) {
                    shieldMouseClient.connectIfPaired(ip)
                }
            }
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    shieldPadLastX = event.rawX; shieldPadLastY = event.rawY
                    shieldPadAccX = 0f; shieldPadAccY = 0f; shieldPadMoved = false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - shieldPadLastX
                    val dy = event.rawY - shieldPadLastY
                    shieldPadLastX = event.rawX; shieldPadLastY = event.rawY
                    shieldPadAccX += dx; shieldPadAccY += dy
                    if (abs(shieldPadAccX) >= shieldStepPx && abs(shieldPadAccX) >= abs(shieldPadAccY)) {
                        shieldPadMoved = true
                        if (touchpadHaptic()) v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        val right = shieldPadAccX > 0
                        shieldPadAccX = 0f; shieldPadAccY = 0f
                        sendKeyCommand { if (right) shieldClient.pressRight() else shieldClient.pressLeft() }
                    } else if (abs(shieldPadAccY) >= shieldStepPx && abs(shieldPadAccY) > abs(shieldPadAccX)) {
                        shieldPadMoved = true
                        if (touchpadHaptic()) v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        val down = shieldPadAccY > 0
                        shieldPadAccX = 0f; shieldPadAccY = 0f
                        sendKeyCommand { if (down) shieldClient.pressDown() else shieldClient.pressUp() }
                    }
                }
                MotionEvent.ACTION_UP -> {
                    if (!shieldPadMoved) {
                        if (touchpadHaptic()) v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                        sendKeyCommand { shieldClient.pressOk() }
                    }
                }
            }
            return true
        }
        ensurePcCouchGestures()

        // Swipe Pad gesture handler (works on all TV-style remotes: LG TV, Samsung TV, Android TV, NVIDIA Shield, PC Couch)
        fun pulseSwipeCue(viewId: Int, restAlpha: Float) {
            val cue = findViewById<View>(viewId) ?: return
            cue.animate().cancel()
            cue.alpha = 1f
            cue.scaleX = 1.18f
            cue.scaleY = 1.18f
            cue.animate()
                .alpha(restAlpha)
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(190L)
                .start()
        }
        val swipePadHaptic = { TvStore.devBool(appPrefs, PREF_SWIPE_PAD_HAPTIC, false) }
        val swipePadGesture = ShieldSwipePadGesture(
            density = resources.displayMetrics.density,
            hapticEnabled = swipePadHaptic,
            onDirection = { dir ->
                val cueId = when (dir) {
                    ShieldSwipePadGesture.Direction.UP -> R.id.iv_swipe_up
                    ShieldSwipePadGesture.Direction.DOWN -> R.id.iv_swipe_down
                    ShieldSwipePadGesture.Direction.LEFT -> R.id.iv_swipe_left
                    ShieldSwipePadGesture.Direction.RIGHT -> R.id.iv_swipe_right
                }
                pulseSwipeCue(cueId, 0.32f)
                sendKeyCommand(haptic = false) {
                    when (dir) {
                        ShieldSwipePadGesture.Direction.UP -> when {
                            pcCouchMode -> sendPcKeyResult(HidProtocol.KEY_UP)
                            shieldMode -> shieldClient.pressUp()
                            samsungMode -> sendSamsungKeyResult(SamsungProto.KEY_UP)
                            rokuMode -> rokuClient.pressKey(RokuProto.KEY_UP)
                            else -> client.pressUp()
                        }
                        ShieldSwipePadGesture.Direction.DOWN -> when {
                            pcCouchMode -> sendPcKeyResult(HidProtocol.KEY_DOWN)
                            shieldMode -> shieldClient.pressDown()
                            samsungMode -> sendSamsungKeyResult(SamsungProto.KEY_DOWN)
                            rokuMode -> rokuClient.pressKey(RokuProto.KEY_DOWN)
                            else -> client.pressDown()
                        }
                        ShieldSwipePadGesture.Direction.LEFT -> when {
                            pcCouchMode -> sendPcKeyResult(HidProtocol.KEY_LEFT)
                            shieldMode -> shieldClient.pressLeft()
                            samsungMode -> sendSamsungKeyResult(SamsungProto.KEY_LEFT)
                            rokuMode -> rokuClient.pressKey(RokuProto.KEY_LEFT)
                            else -> client.pressLeft()
                        }
                        ShieldSwipePadGesture.Direction.RIGHT -> when {
                            pcCouchMode -> sendPcKeyResult(HidProtocol.KEY_RIGHT)
                            shieldMode -> shieldClient.pressRight()
                            samsungMode -> sendSamsungKeyResult(SamsungProto.KEY_RIGHT)
                            rokuMode -> rokuClient.pressKey(RokuProto.KEY_RIGHT)
                            else -> client.pressRight()
                        }
                    }
                }
            },
            onOkTap = {
                pulseSwipeCue(R.id.iv_swipe_center, 0.45f)
                sendKeyCommand(haptic = false) {
                    when {
                        pcCouchMode -> sendPcKeyResult(HidProtocol.KEY_ENTER)
                        shieldMode -> shieldClient.pressOk()
                        samsungMode -> sendSamsungKeyResult(SamsungProto.KEY_ENTER)
                        rokuMode -> rokuClient.pressKey(RokuProto.KEY_SELECT)
                        else -> client.pressEnter()
                    }
                }
            },
            onOkHoldStart = {
                pulseSwipeCue(R.id.iv_swipe_center, 0.45f)
                if (shieldMode) {
                    sendKeyCommand(haptic = false) { shieldClient.sendKey(ShieldProto.KEYCODE_DPAD_CENTER, ShieldProto.DIR_START_LONG) }
                } else {
                    sendKeyCommand(haptic = false) {
                        when {
                            pcCouchMode -> sendPcKeyResult(HidProtocol.KEY_ENTER)
                            samsungMode -> sendSamsungKeyResult(SamsungProto.KEY_ENTER)
                            rokuMode -> rokuClient.pressKey(RokuProto.KEY_SELECT)
                            else -> client.pressEnter()
                        }
                    }
                }
            },
            onOkHoldEnd = {
                if (shieldMode) {
                    sendShieldKeyRelease(ShieldProto.KEYCODE_DPAD_CENTER)
                }
            },
        )

        // Pad that stands in for the d-pad in Touchpad or Swipe Pad mode
        val padGesture = TouchpadGesture(client, resources.displayMetrics.density, hapticMovePx, touchpadHaptic)
        findViewById<View>(R.id.pad_surface).setOnTouchListener { v, event ->
            if (navPadMode == NavPadMode.SWIPE_PAD) {
                return@setOnTouchListener swipePadGesture.onTouch(v, event)
            }
            if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                // The remote sits in a ScrollView that would otherwise take over a vertical drag
                v.parent.requestDisallowInterceptTouchEvent(true)
                if (pcCouchMode) {
                    // PC sink stays connected continuously
                } else if (shieldMode) {
                    val ip = shieldClient.deviceIp
                    if (ip.isNotBlank() && !shieldMouseClient.isPaired(ip)) {
                        promptShieldMousePairing()
                        return@setOnTouchListener true
                    } else if (ip.isNotBlank()) {
                        shieldMouseClient.connectIfPaired(ip)
                    }
                } else {
                    client.warmPointerSession()
                }
            }
            when {
                pcCouchMode -> pcCouchPadGesture?.onTouch(v, event) == true
                shieldMode -> {
                    if (shieldMouseClient.isReady()) shieldPadMouseGesture.onTouch(v, event)
                    else handleShieldPadTouch(v, event)
                }
                else -> padGesture.onTouch(v, event)
            }
        }

        fun bindMouseButton(view: View, buttonCode: Int, webOsFallback: (() -> Unit)? = null) {
            view.setOnTouchListener { v, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                        animPress(v)
                        if (pcCouchMode) {
                            val pcBtn = if (buttonCode == ShieldMouseProto.BTN_RIGHT) HidProtocol.MOUSE_RIGHT else HidProtocol.MOUSE_LEFT
                            pcSink().setMouseButton(pcBtn, true)
                        } else if (shieldMode) {
                            if (shieldMouseClient.isReady()) {
                                shieldMouseClient.button(buttonCode, true)
                            } else if (!shieldMouseClient.isPaired(shieldClient.deviceIp)) {
                                promptShieldMousePairing()
                            } else if (buttonCode == ShieldMouseProto.BTN_LEFT) {
                                sendKeyCommand { shieldClient.pressOk() }
                            } else {
                                sendKeyCommand { shieldClient.pressBack() }
                            }
                        } else {
                            webOsFallback?.invoke()
                        }
                        true
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        animRelease(v)
                        if (pcCouchMode) {
                            val pcBtn = if (buttonCode == ShieldMouseProto.BTN_RIGHT) HidProtocol.MOUSE_RIGHT else HidProtocol.MOUSE_LEFT
                            pcSink().setMouseButton(pcBtn, false)
                        } else if (shieldMode && shieldMouseClient.isReady()) {
                            shieldMouseClient.button(buttonCode, false)
                        }
                        true
                    }
                    else -> false
                }
            }
        }

        fun ensureTouchpadOverlay(): View? {
            touchpadOverlay?.let { return it }
            val ov = findViewById<android.view.ViewStub>(R.id.stub_touchpad_overlay)?.inflate()
                ?: findViewById(R.id.touchpad_overlay)
                ?: return null
            touchpadOverlay = ov
            touchpadHint = ov.findViewById(R.id.touchpad_hint)
            btnExit = ov.findViewById(R.id.btn_touchpad_exit)
            lockReveal = ov.findViewById(R.id.lock_reveal)
            btnClick = ov.findViewById(R.id.btn_touchpad_click)
            btnRightClick = ov.findViewById(R.id.btn_touchpad_right_click)
            btnTpBack = ov.findViewById(R.id.btn_touchpad_back)
            ov.setOnTouchListener { v, event ->
                isLocked && when {
                    pcCouchMode -> pcCouchOverlayGesture?.onTouch(v, event) == true
                    shieldMode -> handleShieldPadTouch(v, event)
                    else -> overlayGesture.onTouch(v, event)
                }
            }
            btnTpBack?.setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                when {
                    pcCouchMode -> pcSink().sendKeyTap(HidProtocol.KEY_ESC, 0)
                    shieldMode -> sendKeyCommand { shieldClient.pressBack() }
                    else -> client.pointerKey("BACK")
                }
            }
            btnClick?.let { bindMouseButton(it, ShieldMouseProto.BTN_LEFT) { client.pointerClick() } }
            btnRightClick?.let { bindMouseButton(it, ShieldMouseProto.BTN_RIGHT) }
            btnExit?.setOnClickListener { exitTouchpad() }
            applyPressAnimations(ov)
            return ov
        }

        bindMouseButton(findViewById(R.id.btn_pad_left_click), ShieldMouseProto.BTN_LEFT)
        bindMouseButton(findViewById(R.id.btn_pad_right_click), ShieldMouseProto.BTN_RIGHT)

        // Top mode button — cycles D-pad -> Touchpad -> Swipe Pad -> D-pad (or D-pad <-> Swipe Pad on
        // TVs without a pointer cursor); opens fullscreen overlay only when Fullscreen touchpad is enabled.
        findViewById<View>(R.id.btn_touchpad).setOnTouchListener { v, event ->
            val useFullscreen = hasPointerTouchpad() &&
                TvStore.devBool(appPrefs, PREF_FULLSCREEN_TOUCHPAD, false) &&
                defaultNavPadMode() == NavPadMode.DPAD
            if (!useFullscreen) {
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                        true
                    }
                    MotionEvent.ACTION_UP -> {
                        cycleNavPadMode()
                        v.performClick()
                        true
                    }
                    MotionEvent.ACTION_CANCEL -> true
                    else -> false
                }
            } else when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    if (shieldMode && !shieldMouseClient.isPaired(shieldClient.deviceIp)) {
                        promptShieldMousePairing()
                        return@setOnTouchListener true
                    }
                    if (shieldMode) shieldMouseClient.connectIfPaired(shieldClient.deviceIp)
                    val ovView = ensureTouchpadOverlay() ?: return@setOnTouchListener true
                    lastTouchX = event.rawX
                    lastTouchY = event.rawY
                    hasMoved = false
                    isLocked = false
                    moveAccumulator = 0f
                    shieldPadAccX = 0f
                    shieldPadAccY = 0f
                    styleTouchpadOverlay()
                    val loc = IntArray(2); v.getLocationInWindow(loc)
                    val ov = IntArray(2); ovView.getLocationInWindow(ov)
                    lockReveal?.setCenter(loc[0] - ov[0] + v.width / 2f, loc[1] - ov[1] + v.height / 2f)
                    ovView.visibility = View.VISIBLE
                    btnExit?.visibility = View.VISIBLE
                    touchpadHint?.visibility = View.VISIBLE
                    if (!shieldMode && !pcCouchMode) client.warmPointerSession()
                    dragCarryX = 0f
                    dragCarryY = 0f
                    resetBorder()
                    lockAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
                        duration = 200L
                        interpolator = LinearInterpolator()
                        addUpdateListener { lockReveal?.setProgress(it.animatedValue as Float) }
                        start()
                    }
                    lockHandler.postDelayed({
                        if (!hasMoved) {
                            isLocked = true
                            runOnUiThread {
                                touchpadHint?.visibility = View.GONE
                                btnExit?.visibility = View.VISIBLE
                            }
                        }
                    }, 200L)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - lastTouchX
                    val dy = event.rawY - lastTouchY
                    if (!hasMoved && (abs(dx) > moveThresholdPx || abs(dy) > moveThresholdPx)) {
                        hasMoved = true
                        lockHandler.removeCallbacksAndMessages(null)
                        lockAnimator?.cancel()
                        lockReveal?.setProgress(1f)
                    }
                    lastTouchX = event.rawX
                    lastTouchY = event.rawY
                    if (shieldMode) {
                        if (shieldMouseClient.isReady()) {
                            moveAccumulator += kotlin.math.hypot(dx.toDouble(), dy.toDouble()).toFloat()
                            if (moveAccumulator >= hapticMovePx) {
                                if (touchpadHaptic()) v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                moveAccumulator = 0f
                            }
                            val totalDx = dx * 1.45f + dragCarryX
                            val totalDy = dy * 1.45f + dragCarryY
                            val sendDx = totalDx.toInt()
                            val sendDy = totalDy.toInt()
                            dragCarryX = totalDx - sendDx
                            dragCarryY = totalDy - sendDy
                            if (sendDx != 0 || sendDy != 0) shieldMouseClient.move(sendDx, sendDy)
                        } else {
                            shieldPadAccX += dx; shieldPadAccY += dy
                            if (abs(shieldPadAccX) >= shieldStepPx && abs(shieldPadAccX) >= abs(shieldPadAccY)) {
                                if (touchpadHaptic()) v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                val right = shieldPadAccX > 0
                                shieldPadAccX = 0f; shieldPadAccY = 0f
                                sendKeyCommand { if (right) shieldClient.pressRight() else shieldClient.pressLeft() }
                            } else if (abs(shieldPadAccY) >= shieldStepPx && abs(shieldPadAccY) > abs(shieldPadAccX)) {
                                if (touchpadHaptic()) v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                val down = shieldPadAccY > 0
                                shieldPadAccX = 0f; shieldPadAccY = 0f
                                sendKeyCommand { if (down) shieldClient.pressDown() else shieldClient.pressUp() }
                            }
                        }
                        return@setOnTouchListener true
                    }
                    moveAccumulator += Math.sqrt((dx * dx + dy * dy).toDouble()).toFloat()
                    if (moveAccumulator >= hapticMovePx) {
                        if (touchpadHaptic()) v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        moveAccumulator = 0f
                    }
                    val totalDx = dx + dragCarryX
                    val totalDy = dy + dragCarryY
                    val sendDx = totalDx.toInt()
                    val sendDy = totalDy.toInt()
                    dragCarryX = totalDx - sendDx
                    dragCarryY = totalDy - sendDy
                    if (pcCouchMode) {
                        if (sendDx != 0 || sendDy != 0) pcSink().move(sendDx, sendDy)
                    } else {
                        client.pointerMove(sendDx, sendDy)
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    lockHandler.removeCallbacksAndMessages(null)
                    if (!hasMoved) {
                        // Single tap activates locked full-screen touchpad immediately
                        isLocked = true
                        lockAnimator?.cancel()
                        lockReveal?.setProgress(1f)
                        touchpadHint?.visibility = View.GONE
                        btnExit?.visibility = View.VISIBLE
                    } else if (!isLocked) {
                        exitTouchpad()
                    }
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    lockHandler.removeCallbacksAndMessages(null)
                    if (!isLocked) exitTouchpad()
                    true
                }
                else -> false
            }
        }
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
            if (Build.VERSION.SDK_INT >= 33) registerReceiver(demoReceiver, filter, android.content.Context.RECEIVER_EXPORTED)
            else registerReceiver(demoReceiver, filter)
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
        when {
            shieldMode -> shieldClient.resumeConnection()
            samsungMode || rokuMode -> Unit
            else -> {
                client.resumeConnection()
                TvIpHeal.begin()
            }
        }
        configureRightPill()
        applyPadMode()
        applyDeviceMode()
        applyVolumeVisibility()
        refreshShortcuts()
        maybePromptShortcutStyle()
        maybePromptShieldCompanionPairing()
        // Restore cached values immediately so bars aren't empty while network fetches
        when {
            shieldMode -> applyMuteUi(appPrefs.getBoolean("shield_last_muted_${shieldClient.deviceIp}", false))
            samsungMode -> applyMuteUi(appPrefs.getBoolean("samsung_last_muted_${samsungClient.tvIp}", false))
            rokuMode -> applyMuteUi(appPrefs.getBoolean("roku_last_muted_${rokuClient.deviceIp}", false))
            else -> {
                val cachedVolume = appPrefs.getInt("last_volume", -1)
                val cachedMuted  = appPrefs.getBoolean("last_muted", false)
                if (cachedVolume >= 0) setVolumeState(cachedVolume, cachedMuted)
                val cachedBrightness = appPrefs.getInt("last_brightness", -1)
                if (cachedBrightness >= 0) setBrightnessBar(cachedBrightness)
            }
        }
        startWatching()
    }

    internal fun maybePromptShortcutStyle() {
        if (appPrefs.contains(PREF_SHORTCUT_STYLE)) return
        if (shortcutPromptDialog?.isShowing == true) return
        val shortcuts = when {
            shieldMode -> shieldClient.loadShortcuts()
            samsungMode -> samsungClient.loadShortcuts()
            rokuMode -> rokuClient.loadShortcuts()
            else -> client.loadShortcuts()
        }
        if (shortcuts.isEmpty()) return

        findViewById<View>(R.id.main_root).postDelayed({
            if (isFinishing || isDestroyed || appPrefs.contains(PREF_SHORTCUT_STYLE) || shortcutPromptDialog?.isShowing == true) return@postDelayed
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
        wifiRepairDialog?.dismiss()
        wifiRepairDialog = null
        shieldMousePairDialog?.dismiss()
        shieldMousePairDialog = null
        if (isFinishing && !isChangingConfigurations) {
            shieldMouseClient.disconnect()
        }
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
        LowLatencyWifi.release()
        super.onDestroy()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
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
        LowLatencyWifi.release()
        demoReceiver?.let { runCatching { unregisterReceiver(it) }; demoReceiver = null }
        if (!isChangingConfigurations && pcMode && !wifiPcMode) {
            com.nic.lgpower.devices.pc.BluetoothWidgetService.handoffFromForegroundIfConnected(
                this,
                appPrefs,
                TvStore.active(appPrefs),
            )
        }
        super.onPause()
        ++switchGeneration
        ++wakeHomeGen
        TvIpHeal.end()
        stopWatching?.invoke()
        stopWatching = null
        // Close warm foreground sockets asynchronously when leaving the app so battery isn't wasted.
        shieldClient.disconnect()
        shieldMouseClient.disconnect()
        SamsungTvClient.resetConnection()
        wifiPc.disconnect()
        SmartDriverRegistry.closeAll()
        lockAnimator?.cancel()
        lockAnimator = null
        statusHandler.removeCallbacksAndMessages(null)
        lockHandler.removeCallbacksAndMessages(null)
        readoutHandler.removeCallbacksAndMessages(null)
        brightnessSendRunnable = null
    }

    override fun onStop() {
        super.onStop()
        NotificationMiniRemote.onAppBackgrounded(this, appPrefs)
    }


    // Backlight has no push channel, so the levels are polled while the TV is on
    internal val levelsRefresh = object : Runnable {
        override fun run() {
            if (!tvConnected || stopWatching == null || pcMode || shieldMode || samsungMode || rokuMode || smartHomeMode) return
            val gen = switchGeneration
            AppExecutors.io {
                val s = client.getTvState() ?: return@io
                runOnUiThread {
                    if (isFinishing || switchGeneration != gen || pcMode || shieldMode || samsungMode || rokuMode || smartHomeMode) return@runOnUiThread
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


    internal val appPrefs by lazy { getSharedPreferences("webos", MODE_PRIVATE) }

    // Debug-only: lets the store-video script animate a slider from adb
    // (am broadcast -a com.nic.lgpower.DEMO_DRAG --es pill volume --ei from 18 --ei to 90 --ei ms 700)
    internal val demoDrags = mutableMapOf<Int, (Int, Int, Long) -> Unit>()
    internal val LOCK_HOLD_MS = 600L   // hold on the Touchpad button before it locks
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


    internal val volumeRefreshRunnable = Runnable {
        val gen = switchGeneration
        AppExecutors.io {
            val state = client.getVolume()
            if (state != null) runOnUiThread {
                if (!isFinishing && switchGeneration == gen && !pcMode && !shieldMode && !samsungMode && !rokuMode && !smartHomeMode) {
                    setVolumeState(state.volume, state.muted)
                }
            }
        }
    }


    internal val brightnessRefreshRunnable = Runnable {
        val gen = switchGeneration
        AppExecutors.io {
            val level = client.getBrightness()
            if (level != null) runOnUiThread {
                if (!isFinishing && switchGeneration == gen && !pcMode && !shieldMode && !samsungMode && !rokuMode && !smartHomeMode) {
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
                if (!samsungMode && !rokuMode) currentVolume?.let { setVolumeState((it + 1).coerceIn(0, 100), currentMuted) }
                sendKeyCommand {
                    when {
                        shieldMode -> shieldClient.volumeUp()
                        samsungMode -> sendSamsungKeyResult(SamsungProto.KEY_VOLUP)
                        rokuMode -> rokuClient.pressKey(RokuProto.KEY_VOLUME_UP)
                        else -> client.volumeUp()
                    }
                }
                if (!shieldMode && !samsungMode && !rokuMode) scheduleVolumeRefresh()
                true
            }
            KeyEvent.KEYCODE_VOLUME_DOWN -> {
                if (!samsungMode && !rokuMode) currentVolume?.let { setVolumeState((it - 1).coerceIn(0, 100), currentMuted) }
                sendKeyCommand {
                    when {
                        shieldMode -> shieldClient.volumeDown()
                        samsungMode -> sendSamsungKeyResult(SamsungProto.KEY_VOLDOWN)
                        rokuMode -> rokuClient.pressKey(RokuProto.KEY_VOLUME_DOWN)
                        else -> client.volumeDown()
                    }
                }
                if (!shieldMode && !samsungMode && !rokuMode) scheduleVolumeRefresh()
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
                    findViewById<View>(R.id.normal_bottom_row).visibility = View.VISIBLE
                }
            }
        }
        return super.dispatchTouchEvent(ev)
    }

    internal val readoutHandler = Handler(Looper.getMainLooper())

    internal fun setShieldHoldButton(
        view: View,
        shieldKeyCode: Int,
        onBeforeDown: (() -> Unit)? = null,
        onWebOsClick: () -> Unit,
    ) {
        val holdHandler = Handler(Looper.getMainLooper())
        var held = false
        val longPressHaptic = Runnable {
            if (held) view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        }
        val releaseShieldHold = {
            animRelease(view)
            view.isPressed = false
            view.parent?.requestDisallowInterceptTouchEvent(false)
            holdHandler.removeCallbacks(longPressHaptic)
            activeHoldReleases.remove(view)
            if (held) {
                held = false
                sendShieldKeyRelease(shieldKeyCode)
            }
        }
        view.setOnClickListener {
            if (!shieldMode) onWebOsClick()
        }
        view.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    if (shieldMode) releaseAllActiveHolds()
                    animPress(v)
                    if (!shieldMode) return@setOnTouchListener false
                    v.isPressed = true
                    v.parent?.requestDisallowInterceptTouchEvent(true)
                    held = true
                    onBeforeDown?.invoke()
                    activeHoldReleases[v] = releaseShieldHold
                    sendKeyCommand { shieldClient.sendKey(shieldKeyCode, ShieldProto.DIR_START_LONG) }
                    holdHandler.postDelayed(
                        longPressHaptic,
                        android.view.ViewConfiguration.getLongPressTimeout().toLong(),
                    )
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (held || shieldMode) {
                        releaseShieldHold()
                        true
                    } else {
                        animRelease(v)
                        false
                    }
                }
                else -> false
            }
        }
    }

    internal fun setDualPressButton(
        view: View,
        onShortPress: () -> Unit,
        onLongPress: () -> Unit,
    ) {
        val handler = Handler(Looper.getMainLooper())
        var downActive = false
        var longTriggered = false
        val longRunnable = Runnable {
            if (downActive) {
                longTriggered = true
                view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                onLongPress()
            }
        }
        val cancelDown = {
            animRelease(view)
            view.isPressed = false
            view.parent?.requestDisallowInterceptTouchEvent(false)
            handler.removeCallbacks(longRunnable)
            activeHoldReleases.remove(view)
            downActive = false
        }
        view.setOnClickListener {
            if (!downActive) onShortPress()
        }
        view.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    if (shieldMode) releaseAllActiveHolds()
                    animPress(v)
                    v.isPressed = true
                    v.parent?.requestDisallowInterceptTouchEvent(true)
                    downActive = true
                    longTriggered = false
                    activeHoldReleases[v] = cancelDown
                    handler.postDelayed(
                        longRunnable,
                        android.view.ViewConfiguration.getLongPressTimeout().toLong(),
                    )
                    true
                }
                MotionEvent.ACTION_UP -> {
                    val fireShort = downActive && !longTriggered
                    cancelDown()
                    if (fireShort) onShortPress()
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    cancelDown()
                    true
                }
                else -> false
            }
        }
    }

    internal fun sendShieldKeyRelease(keyCode: Int) {
        keyExecutor.execute {
            shieldClient.sendKey(keyCode, ShieldProto.DIR_END_LONG)
        }
    }

    internal fun sendCommand(block: () -> WebOsClient.Result) = runCommand(block) { AppExecutors.io { it.run() } }

    internal fun sendKeyCommand(block: () -> WebOsClient.Result) = sendKeyCommand(haptic = true, block = block)

    internal fun sendKeyCommand(haptic: Boolean, block: () -> WebOsClient.Result) {
        keyBacklog.incrementAndGet()
        val queuedAt = keyGate.now()
        runCommand({ try { runKey(queuedAt, block) } finally { keyBacklog.decrementAndGet() } }, haptic = haptic) { keyExecutor.execute(it) }
    }

    // A null result is a press skipped behind a failed one, which already toasted
    internal fun runCommand(block: () -> WebOsClient.Result?, haptic: Boolean = true, launch: (Runnable) -> Unit) {
        if (haptic) window.decorView.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        launch(Runnable {
            val result = block()
            runOnUiThread {
                when (result) {
                    is WebOsClient.Result.NeedsPairing ->
                        Toast.makeText(this, "Accept pairing on your TV, then try again", Toast.LENGTH_LONG).show()
                    is WebOsClient.Result.Error ->
                        Toast.makeText(this, result.message, Toast.LENGTH_SHORT).show()
                    else -> {}
                }
            }
        })
    }
}
