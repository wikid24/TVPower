package com.nic.lgpower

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

class MainActivity : AppCompatActivity() {

    internal val client by lazy { WebOsClient(this) }
    internal val samsungClient by lazy { SamsungTvClient(this) }
    internal val shieldClient by lazy { ShieldClient(this) }
    internal val shieldMouseClient by lazy { ShieldMouseClient.getInstance(this) }
    internal val btHid by lazy { BluetoothHidClient.getInstance(this) }
    internal val wifiPc by lazy { WifiPcClient.getInstance(this) }
    internal var samsungMode = false
    internal var shieldMode = false
    internal var androidTvMode = false
    internal var pcMode = false
    internal var wifiPcMode = false
    internal var pcCouchMode = false
    private var smartHomeMode = false
    internal var btManualReconnectAttempt = false
    internal var btReconnectFailedOnce = false
    private var smartHomeProfileId: String? = null
    private var smartHomeController: SmartHomeController? = null
    private var smartHomePanel: SmartHomeUi.Panel? = null
    private val pcDispatchSink: PcInputSink by lazy {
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
    @Volatile private var autoSwitchHdmiEligible = false
    private fun refreshAutoSwitchHdmiFlag() {
        val activeId = if (pcMode) TvStore.activeId(appPrefs) else null
        autoSwitchHdmiEligible = activeId != null &&
            lastAutoHdmiPcId != activeId &&
            PcExperimental.isAutoSwitchHdmi(appPrefs, activeId)
    }
    internal fun maybeAutoSwitchLinkedTvOnInput() {
        if (!autoSwitchHdmiEligible) return
        autoSwitchHdmiEligible = false
        val curActiveId = TvStore.activeId(appPrefs) ?: return
        if (lastAutoHdmiPcId == curActiveId) return
        if (!PcExperimental.isAutoSwitchHdmi(appPrefs, curActiveId)) return
        lastAutoHdmiPcId = curActiveId
        PcExperimental.switchLinkedTvIfConfigured(this, appPrefs, curActiveId) { ok, switched, msg ->
            if (!ok || switched) {
                runOnUiThread {
                    if (!isFinishing) Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }
    private fun bluetoothNotReadyError(): WebOsClient.Result.Error? {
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
    private fun sendPcKeyResult(keyCode: Int, mods: Int = 0): WebOsClient.Result {
        bluetoothNotReadyError()?.let { return it }
        pcSink().sendKeyTap(keyCode, mods)
        return WebOsClient.Result.Success
    }
    private fun sendPcConsumerResult(usage: Int): WebOsClient.Result {
        bluetoothNotReadyError()?.let { return it }
        pcSink().sendShortcut(HidProtocol.ParsedShortcut.ConsumerKey(usage))
        return WebOsClient.Result.Success
    }
    internal fun sendSamsungKeyResult(key: String): WebOsClient.Result =
        when (val r = samsungClient.sendKey(key)) {
            SamsungTvClient.Result.Success -> WebOsClient.Result.Success
            is SamsungTvClient.Result.Error -> WebOsClient.Result.Error(r.message)
        }
    internal var pcTouchpadGesture: PcTouchpadGesture? = null
    private var pcCouchOverlayGesture: PcTouchpadGesture? = null
    private var pcCouchPadGesture: PcTouchpadGesture? = null
    private var pcControlsInitialized = false
    internal var pcInputFocused = false
        set(value) { field = value; updateBackCallback() }
    internal var pcOneShotMods = 0
    internal var pcLockedMods = 0
    internal var pcLedMask = 0
    internal var pcResettingInput = false
    internal var pcLastSentText = ""
    internal var pcCursorPos = 0
    internal var pcPendingEditRunnable: Runnable? = null
    internal var pcFnDrawerOpen = false
    internal var pcKeyRepeatRunnable: Runnable? = null

    companion object {
        @Volatile private var lastAutoHdmiPcId: String? = null
        fun resetAutoHdmiTracker() { lastAutoHdmiPcId = null }
        const val PREF_TOUR_PENDING = Tour.PREF_MAIN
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
        private const val MAX_KEY_BACKLOG = 2
        internal const val REQ_BT_PERMS = 501
    }
    private var shortcutPromptDialog: android.app.Dialog? = null
    private var shieldCompanionPromptDialog: androidx.appcompat.app.AlertDialog? = null
    internal var shieldMousePairDialog: androidx.appcompat.app.AlertDialog? = null
    // Key presses go through one thread so they reach the TV in the order they were tapped.
    // The idle thread times out automatically instead of shutting down mid-repeat.
    internal val keyExecutor = java.util.concurrent.ThreadPoolExecutor(
        1, 1, 10L, java.util.concurrent.TimeUnit.SECONDS, java.util.concurrent.LinkedBlockingQueue()
    ) { r -> Thread(r, "key-send").apply { isDaemon = true } }.apply { allowCoreThreadTimeOut(true) }
    private val keyBacklog = java.util.concurrent.atomic.AtomicInteger(0)
    private val keyGate = KeyFailGate()
    private val holds = HoldTracker()
    private val activeHoldReleases = mutableMapOf<View, () -> Unit>()
    private fun runKey(queuedAt: Long, block: () -> WebOsClient.Result): WebOsClient.Result? =
        keyGate.run(queuedAt, { it !is WebOsClient.Result.Success }, block)
    private var dragCarryX = 0f
    private var dragCarryY = 0f
    private var discovering = false
    private var lastAppliedBaseThemeSig = ""
    private var lastAppliedVisualSig = ""
    private var switchGeneration = 0
    private var renderedPillStructureSig = ""
    private var renderedPillActiveId: String? = null
    private val pillViewsById = LinkedHashMap<String, TextView>()
    private val pillDevicesById = HashMap<String, TvStore.Tv>()
    private val cachedShortcutGroups = LinkedHashMap<String, Pair<String, LinearLayout>>()
    private val pendingShortcutIcons = HashMap<String, MutableList<Pair<WebOsClient.TvApp, android.widget.ImageView>>>()
    private val shortcutIconLoadInFlight = java.util.Collections.synchronizedSet(HashSet<String>())
    internal var lastPcShortcutsSig = ""
    private val hotViewCache = android.util.SparseArray<View>(64)
    private val lastIconResByViewId = android.util.SparseIntArray(16)
    private var lastAppliedTvBodyModeKey = ""
    private var lastRightPillSig = ""

    @Suppress("UNCHECKED_CAST")
    private fun <T : View> v(@androidx.annotation.IdRes id: Int): T {
        val cached = hotViewCache.get(id)
        if (cached != null) return cached as T
        val found = findViewById<T>(id)
        hotViewCache.put(id, found)
        return found
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T : View> vOrNull(@androidx.annotation.IdRes id: Int): T? {
        val cached = hotViewCache.get(id)
        if (cached != null) return cached as T
        val found = findViewById<T>(id) ?: return null
        hotViewCache.put(id, found)
        return found
    }

    private fun setImgRes(iv: android.widget.ImageView?, @androidx.annotation.DrawableRes resId: Int) {
        iv ?: return
        if (lastIconResByViewId.get(iv.id, 0) == resId) return
        lastIconResByViewId.put(iv.id, resId)
        iv.setImageResource(resId)
    }
    internal val statusHandler = Handler(Looper.getMainLooper())
    private var stopWatching: (() -> Unit)? = null
    // A recreated activity never dismisses the old keyboard sheet, so its watcher is stopped here too
    internal var stopKeyboardFocus: (() -> Unit)? = null
    private val levelsInterval = 5_000L

    internal enum class TvStatus { CHECKING, CONNECTED, SEARCHING, PAIRING, DISCONNECTED }
    @Volatile private var tvConnected = false
    @Volatile private var wakeHomeGen = 0
    @Volatile private var currentBrightness: Int? = null
    @Volatile private var currentVolume: Int? = null
    @Volatile private var currentMuted: Boolean = false
    @Volatile private var currentScreenOff: Boolean = false
    private var lastTouchX = 0f
    private var lastTouchY = 0f
    private var hasMoved = false
    private var isLocked = false
        set(value) { field = value; updateBackCallback() }
    private var colorRowOpen = false
        set(value) { field = value; updateBackCallback() }
    private var colorRowJustDismissed = false
    // Which row is sliding in over the bottom row right now: colours or media keys
    private var slideRowId = R.id.color_buttons_row
    private fun slideRow(): View = findViewById(slideRowId)
    private var numpadOpen = false
        set(value) { field = value; updateBackCallback() }
    private enum class NavPadMode { DPAD, TOUCHPAD, SWIPE_PAD }
    private var navPadMode: NavPadMode = NavPadMode.DPAD
        set(value) { field = value; updateBackCallback() }
    private var lastPadDefaultPref: Boolean? = null
    private fun hasPointerTouchpad(): Boolean = !samsungMode && !androidTvMode
    private fun defaultNavPadMode(): NavPadMode =
        if (hasPointerTouchpad() && TvStore.devBool(appPrefs, PREF_PAD_INSTEAD_OF_DPAD, false)) {
            NavPadMode.TOUCHPAD
        } else {
            NavPadMode.DPAD
        }
    private fun isNavPadNonDefault(): Boolean =
        !smartHomeMode && (!pcMode || pcCouchMode) && navPadMode != defaultNavPadMode()
    private val backCallback = object : androidx.activity.OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            when {
                isLocked -> exitTouchpadFn?.invoke()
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
    private fun updateBackCallback() {
        backCallback.isEnabled = isLocked || pcInputFocused || numpadOpen || colorRowOpen || isNavPadNonDefault()
    }
    private val lockHandler = Handler(Looper.getMainLooper())
    private val moveThresholdPx = 12f
    private var lockAnimator: ValueAnimator? = null
    private var exitTouchpadFn: (() -> Unit)? = null
    private var moveAccumulator = 0f
    private val hapticMovePx = 32f
    private var brightnessDragLevel = 0
    private var brightnessSentLevel = -1
    private val brightnessSending = AtomicBoolean(false)
    private var brightnessSendRunnable: Runnable? = null
    // One write in flight at a time, latest level wins: a backlight write is two round
    // trips (createAlert + closeAlert) and a drag produces dozens of levels per second
    private val brightnessSendLoop: Runnable = object : Runnable {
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
        if (intent.action == android.content.Intent.ACTION_VIEW && intent.data != null) {
            val uri = intent.data!!
            intent.data = null
            SettingsBackupUi.handleRestoreUri(this, appPrefs, uri)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val incomingBackupUri = if (intent?.action == android.content.Intent.ACTION_VIEW) intent.data else null
        // First launch: no device configured — go through setup before showing the remote
        if (TvStore.list(appPrefs).isEmpty() && client.tvIp.isBlank()) {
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
        samsungMode = TvStore.activeIsSamsung(appPrefs)
        shieldMode = TvStore.activeIsAndroidTvFamily(appPrefs)
        androidTvMode = TvStore.activeIsAndroidTv(appPrefs)
        pcMode = TvStore.activeIsPc(appPrefs)
        wifiPcMode = TvStore.activeIsWifiPc(appPrefs)
        pcCouchMode = pcMode && PcExperimental.isCouchMode(appPrefs)
        smartHomeMode = TvStore.activeIsSmartHome(appPrefs)
        val usePcTrackpadLayout = pcMode && !pcCouchMode
        if (usePcTrackpadLayout) {
            findViewById<android.view.ViewStub>(R.id.stub_pc_remote_body)?.inflate()
        }
        applyWindowModeForCurrentDevice()
        lastAppliedBaseThemeSig = ThemeManager.getActiveBaseThemeSignature(this)
        lastAppliedVisualSig = ThemeManager.getActiveVisualSignature(this)
        applyTheme()
        applyPressAnimations(findViewById(android.R.id.content))
        val shouldCheckUpdatesOnIdle = incomingBackupUri == null && !appPrefs.getBoolean("tour_pending", false)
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
                runCatching { irManager.transmit(38000, LGPowerWidget.LG_POWER_PATTERN) }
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
            val gen = ++wakeHomeGen
            AppExecutors.io {
                if (tvIsOn()) client.turnOff() else wakeTv(gen) { client.afterWake() }
            }
        }

        // Screen Off — WiFi (LG webOS only)
        findViewById<View>(R.id.btn_screen_off).setOnClickListener {
            if (pcCouchMode || shieldMode || samsungMode || currentScreenOff) return@setOnClickListener
            setScreenOffButton(true)
            sendCommand { client.turnOffScreen() }
        }

        // D-pad
        val dpadHl = setupDpadHighlight()
        setDpadRepeatListener(findViewById(R.id.btn_up),    0, dpadHl, ShieldProto.KEYCODE_DPAD_UP)    { when { pcCouchMode -> sendPcKeyResult(HidProtocol.KEY_UP); samsungMode -> sendSamsungKeyResult(SamsungProto.KEY_UP); else -> client.pressUp() } }
        setDpadRepeatListener(findViewById(R.id.btn_right), 1, dpadHl, ShieldProto.KEYCODE_DPAD_RIGHT) { when { pcCouchMode -> sendPcKeyResult(HidProtocol.KEY_RIGHT); samsungMode -> sendSamsungKeyResult(SamsungProto.KEY_RIGHT); else -> client.pressRight() } }
        setDpadRepeatListener(findViewById(R.id.btn_down),  2, dpadHl, ShieldProto.KEYCODE_DPAD_DOWN)  { when { pcCouchMode -> sendPcKeyResult(HidProtocol.KEY_DOWN); samsungMode -> sendSamsungKeyResult(SamsungProto.KEY_DOWN); else -> client.pressDown() } }
        setDpadRepeatListener(findViewById(R.id.btn_left),  3, dpadHl, ShieldProto.KEYCODE_DPAD_LEFT)  { when { pcCouchMode -> sendPcKeyResult(HidProtocol.KEY_LEFT); samsungMode -> sendSamsungKeyResult(SamsungProto.KEY_LEFT); else -> client.pressLeft() } }
        setShieldHoldButton(findViewById(R.id.btn_ok), ShieldProto.KEYCODE_DPAD_CENTER) {
            sendKeyCommand { when { pcCouchMode -> sendPcKeyResult(HidProtocol.KEY_ENTER); samsungMode -> sendSamsungKeyResult(SamsungProto.KEY_ENTER); else -> client.pressEnter() } }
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
                sendKeyCommand { if (samsungMode) sendSamsungKeyResult(SamsungProto.KEY_HOME) else client.pressKey("HOME") }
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
                    if (!pcCouchMode && !shieldMode && !samsungMode) scheduleVolumeRefresh()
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
                                      else -> client.volumeUp()
                                  }
                              }
                              if (!pcCouchMode && !shieldMode && !samsungMode) scheduleVolumeRefresh()
                          } },
            onTapDown = { currentVolume?.let { setVolumeState((it - 1).coerceIn(0, 100), currentMuted) }
                          val queuedAt = keyGate.now()
                          keyExecutor.execute {
                              runKey(queuedAt) {
                                  when {
                                      pcCouchMode -> sendPcConsumerResult(HidProtocol.CONSUMER_VOL_DOWN)
                                      shieldMode -> shieldClient.volumeDown()
                                      samsungMode -> sendSamsungKeyResult(SamsungProto.KEY_VOLDOWN)
                                      else -> client.volumeDown()
                                  }
                              }
                              if (!pcCouchMode && !shieldMode && !samsungMode) scheduleVolumeRefresh()
                          } },
            onDragEnd = { level ->
                volumeDragging = false
                if (!samsungMode && !pcCouchMode) setVolumeState(level, currentMuted)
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
                        volumeStepping = pcCouchMode || shieldMode || samsungMode || client.volumeNeedsKeys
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
            if (v != null && !samsungMode && !pcCouchMode) setVolumeState(v, nextMuted) else applyMuteUi(nextMuted)
            sendKeyCommand {
                when {
                    pcCouchMode -> sendPcConsumerResult(HidProtocol.CONSUMER_MUTE)
                    shieldMode -> shieldClient.muteToggle()
                    samsungMode -> sendSamsungKeyResult(SamsungProto.KEY_MUTE)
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

        // Input / Source (PC Couch mode = PC keyboard Menu key; Android TV = TV Input)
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
            AppExecutors.io {
                val (inputs, error) = client.getExternalInputList()
                runOnUiThread {
                    if (error != null || inputs.isEmpty()) {
                        Toast.makeText(this, error ?: "No inputs found", Toast.LENGTH_SHORT).show()
                        return@runOnUiThread
                    }
                    showInputPicker(inputs)
                }
            }
        }

        // Picture mode (LG) / Ambient & Art Mode (Samsung)
        findViewById<View>(R.id.btn_picture).setOnClickListener {
            if (shieldMode) return@setOnClickListener
            it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            if (samsungMode) {
                sendKeyCommand { sendSamsungKeyResult(SamsungProto.KEY_AMBIENT) }
                return@setOnClickListener
            }
            showPicturePicker()
        }

        // Sound mode (LG) / TV Guide (Samsung)
        findViewById<View>(R.id.btn_sound).setOnClickListener {
            if (shieldMode) return@setOnClickListener
            it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            if (samsungMode) {
                sendKeyCommand { sendSamsungKeyResult(SamsungProto.KEY_GUIDE) }
                return@setOnClickListener
            }
            showSoundPicker()
        }

        // More Actions ("..." button on LG Magic Remote -> SCREEN_REMOTE pointer key)
        findViewById<View>(R.id.btn_more_actions).setOnClickListener {
            if (shieldMode || samsungMode) return@setOnClickListener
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
                            else -> client.pressUp()
                        }
                        ShieldSwipePadGesture.Direction.DOWN -> when {
                            pcCouchMode -> sendPcKeyResult(HidProtocol.KEY_DOWN)
                            shieldMode -> shieldClient.pressDown()
                            samsungMode -> sendSamsungKeyResult(SamsungProto.KEY_DOWN)
                            else -> client.pressDown()
                        }
                        ShieldSwipePadGesture.Direction.LEFT -> when {
                            pcCouchMode -> sendPcKeyResult(HidProtocol.KEY_LEFT)
                            shieldMode -> shieldClient.pressLeft()
                            samsungMode -> sendSamsungKeyResult(SamsungProto.KEY_LEFT)
                            else -> client.pressLeft()
                        }
                        ShieldSwipePadGesture.Direction.RIGHT -> when {
                            pcCouchMode -> sendPcKeyResult(HidProtocol.KEY_RIGHT)
                            shieldMode -> shieldClient.pressRight()
                            samsungMode -> sendSamsungKeyResult(SamsungProto.KEY_RIGHT)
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
                !TvStore.devBool(appPrefs, PREF_PAD_INSTEAD_OF_DPAD, false)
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
                    if (!shieldMode) client.warmPointerSession()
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
                    client.pointerMove(sendDx, sendDy)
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
        TvStore.syncFromLive(appPrefs)
        val modeChanged =
            samsungMode != TvStore.activeIsSamsung(appPrefs) ||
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
        if (appPrefs.getBoolean(PREF_TOUR_PENDING, false)) {
            appPrefs.edit().putBoolean(PREF_TOUR_PENDING, false).apply()
            val tourKind = when {
                smartHomeMode -> Tour.DeviceKind.SMART_HOME
                wifiPcMode -> Tour.DeviceKind.WIFI_PC
                pcMode -> Tour.DeviceKind.BLUETOOTH_PC
                androidTvMode -> Tour.DeviceKind.ANDROID_TV
                shieldMode -> Tour.DeviceKind.SHIELD
                samsungMode -> Tour.DeviceKind.SAMSUNG_TV
                else -> Tour.DeviceKind.LG_TV
            }
            // Let the enter transition settle so the highlight lands on laid-out views
            findViewById<View>(R.id.main_root).postDelayed({
                if (isFinishing) return@postDelayed
                showSpotlightTour(
                    Tour.mainSteps(TvStore.devBool(appPrefs, PREF_PAD_INSTEAD_OF_DPAD, false), tourKind),
                    lastLabel = "Open Settings",
                ) {
                    appPrefs.edit().putBoolean(Tour.PREF_SETTINGS, true).apply()
                    startActivity(android.content.Intent(this, SettingsActivity::class.java))
                }
            }, 450)
        }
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
            samsungMode -> Unit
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

    private fun maybePromptShortcutStyle() {
        if (appPrefs.contains(PREF_SHORTCUT_STYLE)) return
        if (appPrefs.getBoolean(PREF_TOUR_PENDING, false)) return
        if (shortcutPromptDialog?.isShowing == true) return
        val shortcuts = when {
            shieldMode -> shieldClient.loadShortcuts()
            samsungMode -> samsungClient.loadShortcuts()
            else -> client.loadShortcuts()
        }
        if (shortcuts.isEmpty()) return

        findViewById<View>(R.id.main_root).postDelayed({
            if (isFinishing || appPrefs.contains(PREF_SHORTCUT_STYLE) || shortcutPromptDialog?.isShowing == true) return@postDelayed
            val theme = ThemeManager.getActiveTheme(this)
            val d = resources.displayMetrics.density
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
            dialog.window?.setBackgroundDrawable(GradientDrawable().apply {
                setColor(theme.surfaceBg); cornerRadius = 16 * d
            })
            shortcutPromptDialog = dialog
            dialog.show()
            dialog.findViewById<TextView>(androidx.appcompat.R.id.alertTitle)?.setTextColor(theme.primaryText)
            dialog.findViewById<TextView>(android.R.id.message)?.setTextColor(theme.secondaryText)
            dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE)?.setTextColor(theme.btnAccentBg)
            dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_NEGATIVE)?.setTextColor(theme.secondaryText)
        }, 350)
    }

    private fun maybePromptShieldCompanionPairing() {
        if (!shieldMode || androidTvMode) return
        val ip = shieldClient.deviceIp
        if (ip.isBlank() || shieldClient.isServicePaired()) return
        if (appPrefs.getBoolean(PREF_TOUR_PENDING, false)) return
        val promptKey = "shield_companion_prompted_$ip"
        if (appPrefs.getBoolean(promptKey, false)) return
        if (shortcutPromptDialog?.isShowing == true ||
            shieldCompanionPromptDialog?.isShowing == true ||
            shieldMousePairDialog?.isShowing == true
        ) return

        findViewById<View>(R.id.main_root).postDelayed({
            if (isFinishing || !shieldMode || shieldClient.deviceIp != ip || shieldClient.isServicePaired()) return@postDelayed
            if (appPrefs.getBoolean(promptKey, false) ||
                shortcutPromptDialog?.isShowing == true ||
                shieldCompanionPromptDialog?.isShowing == true ||
                shieldMousePairDialog?.isShowing == true
            ) return@postDelayed
            appPrefs.edit().putBoolean(promptKey, true).apply()
            val theme = ThemeManager.getActiveTheme(this)
            val d = resources.displayMetrics.density
            val dialog = androidx.appcompat.app.AlertDialog.Builder(this)
                .setTitle("Enable Native Shield Controls")
                .setMessage("Pair Shield Companion Control once so OK long-press, Back, Settings, Trackpad, and installed apps work identically to the official Shield app.")
                .setPositiveButton("Pair Now") { _, _ ->
                    promptShieldMousePairing()
                }
                .setNegativeButton("Not Now", null)
                .setCancelable(true)
                .create()
            dialog.window?.setBackgroundDrawable(GradientDrawable().apply {
                setColor(theme.surfaceBg); cornerRadius = 16 * d
            })
            shieldCompanionPromptDialog = dialog
            dialog.show()
            dialog.findViewById<TextView>(androidx.appcompat.R.id.alertTitle)?.setTextColor(theme.primaryText)
            dialog.findViewById<TextView>(android.R.id.message)?.setTextColor(theme.secondaryText)
            dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE)?.setTextColor(theme.btnAccentBg)
            dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_NEGATIVE)?.setTextColor(theme.secondaryText)
        }, 500)
    }

    override fun onDestroy() {
        shieldMousePairDialog?.dismiss()
        shieldMousePairDialog = null
        if (isFinishing && !isChangingConfigurations) {
            shieldMouseClient.disconnect()
        }
        shortcutPromptDialog?.dismiss()
        shortcutPromptDialog = null
        shieldCompanionPromptDialog?.dismiss()
        shieldCompanionPromptDialog = null
        shieldMousePairDialog?.dismiss()
        shieldMousePairDialog = null
        stopKeyboardFocus?.invoke()
        stopKeyboardFocus = null
        smartHomeController?.close()
        smartHomeController = null
        smartHomePanel = null
        smartHomeProfileId = null
        LowLatencyWifi.release()
        super.onDestroy()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus) releaseAllActiveHolds()
    }

    private fun releaseAllActiveHolds() {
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
        pcTouchpadGesture?.cancelActiveState()
        clearPcKeyboardModifiers()
        releaseAllActiveHolds()
        LowLatencyWifi.release()
        demoReceiver?.let { runCatching { unregisterReceiver(it) }; demoReceiver = null }
        super.onPause()
        ++switchGeneration
        TvIpHeal.end()
        stopWatching?.invoke()
        stopWatching = null
        // Close warm foreground sockets asynchronously when leaving the app so battery isn't wasted.
        shieldClient.disconnect()
        shieldMouseClient.disconnect()
        SamsungTvClient.resetConnection()
        SmartDriverRegistry.closeAll()
        statusHandler.removeCallbacks(levelsRefresh)
    }


    @Suppress("DEPRECATION")
    private fun animPress(v: View) =
        v.animate().scaleX(0.82f).scaleY(0.82f).setDuration(70).start()

    private fun animRelease(v: View) =
        v.animate().scaleX(1f).scaleY(1f).setDuration(150).start()

    private fun highlightColor(): Int {
        val theme = ThemeManager.getActiveTheme(this)
        val accent = ThemeManager.getActiveAccentColor(this)
        if (accent != null) {
            return ColorUtil.withAlpha(accent, if (theme.statusBarLightIcons) 0x38 else 0x48)
        }
        return if (!theme.statusBarLightIcons) 0x33FFFFFF.toInt() else 0x20000000.toInt()
    }

    private inner class DpadHighlightView(ctx: Context) : View(ctx) {
        private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        private val oval = android.graphics.RectF()
        private val sectorPath = android.graphics.Path()
        private val clipPath = android.graphics.Path()
        private val startAngles = floatArrayOf(225f, 315f, 45f, 135f) // up, right, down, left
        var sector = -1

        init {
            isClickable = false; isFocusable = false
            paint.color = highlightColor()
        }

        override fun onDraw(canvas: android.graphics.Canvas) {
            if (sector < 0) return
            val cx = width / 2f; val cy = height / 2f; val r = minOf(cx, cy)
            oval.set(cx - r, cy - r, cx + r, cy + r)
            clipPath.reset(); clipPath.addOval(oval, android.graphics.Path.Direction.CW)
            canvas.clipPath(clipPath)
            sectorPath.reset(); sectorPath.moveTo(cx, cy)
            sectorPath.arcTo(oval, startAngles[sector], 90f); sectorPath.close()
            canvas.drawPath(sectorPath, paint)
        }
    }

    private fun setupDpadHighlight(): DpadHighlightView {
        val container = findViewById<View>(R.id.btn_up).parent as android.widget.FrameLayout
        val hl = DpadHighlightView(this)
        container.addView(hl, 1, android.widget.FrameLayout.LayoutParams(
            android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
            android.widget.FrameLayout.LayoutParams.MATCH_PARENT
        ))
        return hl
    }

    private fun setDpadRepeatListener(
        view: View,
        sector: Int,
        hl: DpadHighlightView,
        shieldKeyCode: Int,
        webOsBlock: () -> WebOsClient.Result,
    ) {
        val repeatHandler = Handler(Looper.getMainLooper())
        val vibrator = getSystemService(Vibrator::class.java)
        var hold = 0L
        var shieldHeld = false
        val longPressHaptic = Runnable {
            if (shieldHeld) view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        }
        val releaseShieldHold = {
            hl.sector = -1; hl.invalidate()
            view.isPressed = false
            view.parent?.requestDisallowInterceptTouchEvent(false)
            repeatHandler.removeCallbacks(longPressHaptic)
            activeHoldReleases.remove(view)
            if (shieldHeld) {
                shieldHeld = false
                sendShieldKeyRelease(shieldKeyCode)
            }
        }
        val repeatRunnable = object : Runnable {
            override fun run() {
                vibrator?.vibrate(VibrationEffect.createOneShot(24, 48))
                // While the TV is slow to answer, ticks would otherwise stack up and replay
                // for seconds after the finger lifts; a tick that has been overtaken or whose
                // hold has ended is dropped when its turn comes
                val id = hold
                val tick = if (keyBacklog.get() < MAX_KEY_BACKLOG) holds.tick(id) else null
                if (tick != null) {
                    keyBacklog.incrementAndGet()
                    val queuedAt = keyGate.now()
                    keyExecutor.execute {
                        try { if (holds.shouldRun(id, tick)) runKey(queuedAt, webOsBlock) }
                        finally { keyBacklog.decrementAndGet() }
                    }
                }
                repeatHandler.postDelayed(this, 120L)
            }
        }
        view.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    if (shieldMode) releaseAllActiveHolds()
                    hl.sector = sector; hl.invalidate()
                    v.isPressed = true
                    if (shieldMode) {
                        v.parent?.requestDisallowInterceptTouchEvent(true)
                        shieldHeld = true
                        activeHoldReleases[v] = releaseShieldHold
                        sendKeyCommand { shieldClient.sendKey(shieldKeyCode, ShieldProto.DIR_START_LONG) }
                        repeatHandler.postDelayed(
                            longPressHaptic,
                            android.view.ViewConfiguration.getLongPressTimeout().toLong(),
                        )
                        true
                    } else {
                        hold = holds.begin()
                        sendKeyCommand(webOsBlock)
                        repeatHandler.postDelayed(repeatRunnable, 400L)
                        true
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (shieldHeld || shieldMode) {
                        releaseShieldHold()
                    } else {
                        hl.sector = -1; hl.invalidate()
                        v.isPressed = false
                        holds.end(hold)
                        repeatHandler.removeCallbacks(repeatRunnable)
                    }
                    true
                }
                else -> false
            }
        }
    }

    private fun applyPressAnimations(root: View) {
        // btn_dpad is a FrameLayout (icon over a circle view), so the type check alone skips it
        if (root is android.widget.ImageButton || root is android.widget.Button || root.id == R.id.btn_dpad) {
            root.setOnTouchListener { v, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> animPress(v)
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> animRelease(v)
                }
                false
            }
        }
        if (root is android.view.ViewGroup) repeat(root.childCount) { applyPressAnimations(root.getChildAt(it)) }
    }

    internal fun rippleColor(theme: ThemeConfig): Int =
        if (androidx.core.graphics.ColorUtils.calculateLuminance(theme.windowBg) < 0.5) 0x33FFFFFF else 0x1F000000

    // A foreground ripple rather than a background one: backgrounds on these views are replaced
    // by theme tags and per-state tinting, so a ripple wrapped around them would be lost
    internal fun setRipple(view: View?, color: Int, radiusDp: Float? = null) {
        view ?: return
        val mask = GradientDrawable().apply {
            if (radiusDp == null) shape = GradientDrawable.OVAL
            else cornerRadius = radiusDp * resources.displayMetrics.density
            setColor(Color.BLACK)
        }
        view.foreground = android.graphics.drawable.RippleDrawable(ColorStateList.valueOf(color), null, mask)
    }

    // The d-pad arrows are left out: the sector highlight is their press visual, a ripple on top doubled it
    private fun applyRipples(theme: ThemeConfig) {
        val color = rippleColor(theme)
        listOf(R.id.btn_power, R.id.btn_dpad, R.id.btn_keyboard, R.id.btn_home, R.id.btn_mute, R.id.btn_input,
               R.id.btn_back, R.id.btn_media, R.id.btn_settings, R.id.btn_screen_off, R.id.btn_picture,
               R.id.btn_numpad, R.id.btn_colors, R.id.btn_sound, R.id.btn_more_actions,
               R.id.btn_media_rew, R.id.btn_media_play, R.id.btn_media_pause, R.id.btn_media_play_pause, R.id.btn_media_ff,
               R.id.btn_color_red, R.id.btn_color_green, R.id.btn_color_yellow, R.id.btn_color_blue,
               R.id.btn_numpad_close, R.id.btn_app_settings, R.id.btn_ok)
            .forEach { setRipple(findViewById(it), color) }
        listOf(R.id.btn_num_0, R.id.btn_num_1, R.id.btn_num_2, R.id.btn_num_3, R.id.btn_num_4,
               R.id.btn_num_5, R.id.btn_num_6, R.id.btn_num_7, R.id.btn_num_8, R.id.btn_num_9,
               R.id.btn_num_dash, R.id.btn_num_list, R.id.btn_np_ch_up, R.id.btn_np_ch_down, R.id.btn_np_enter,
               R.id.btn_np_guide, R.id.btn_np_info, R.id.btn_np_cc, R.id.btn_np_exit, R.id.btn_np_tv)
            .forEach { setRipple(findViewById(it), color, 18f) }
    }

    internal fun applyTheme() {
        val theme = ThemeManager.getActiveTheme(this)
        applyRipples(theme)
        ThemeManager.applyToRoot(findViewById(R.id.main_root), theme)
        val iconTint = ColorStateList.valueOf(theme.circleBtnIconTint)
        listOf(R.id.btn_keyboard, R.id.btn_home, R.id.btn_input,
               R.id.btn_back, R.id.btn_settings, R.id.btn_picture,
               R.id.btn_sound, R.id.btn_more_actions,
               R.id.btn_up, R.id.btn_down, R.id.btn_left, R.id.btn_right,
               R.id.btn_mute, R.id.btn_screen_off,
               R.id.btn_volume_up, R.id.btn_volume_down,
               R.id.btn_brightness_up, R.id.btn_brightness_down,
               R.id.btn_media_rew, R.id.btn_media_play, R.id.btn_media_pause, R.id.btn_media_play_pause, R.id.btn_media_ff, R.id.btn_media)
            .forEach { id -> findViewById<android.widget.ImageButton>(id)?.imageTintList = iconTint }
        // Touchpad icon is an ImageView (no button wrapper has the icon directly)
        findViewById<android.widget.ImageView>(R.id.iv_touchpad_icon)?.imageTintList = iconTint
        findViewById<android.widget.ImageView>(R.id.iv_dpad_icon)?.imageTintList = iconTint
        // App settings gear: tint with primaryText so it's visible in both modes
        findViewById<android.widget.ImageButton>(R.id.btn_app_settings)?.imageTintList =
            ColorStateList.valueOf(theme.primaryText)
        applyDeviceAccentViews(theme)
        val pcD = resources.displayMetrics.density
        val padCueTint = ColorStateList.valueOf(theme.secondaryText)
        listOf(
            R.id.iv_pad_icon,
            R.id.iv_swipe_up,
            R.id.iv_swipe_down,
            R.id.iv_swipe_left,
            R.id.iv_swipe_right,
            R.id.iv_swipe_center,
        ).forEach { id ->
            findViewById<android.widget.ImageView>(id)?.imageTintList = padCueTint
        }
        findViewById<TextView>(R.id.tv_swipe_hint)?.setTextColor(theme.secondaryText)
        listOf(R.id.btn_pad_left_click, R.id.btn_pad_right_click).forEach { id ->
            findViewById<Button>(id)?.apply {
                setTextColor(theme.primaryText)
                backgroundTintList = ColorStateList.valueOf(theme.circleBtnBg)
            }
        }
        // PC touchpad & bottom keyboard pill
        findViewById<TextView>(R.id.pc_touchpad_hint)?.setTextColor(
            ColorUtil.withAlpha(theme.secondaryText, 0x8C)
        )
        findViewById<TextView>(R.id.pc_drag_badge)?.apply {
            background = GradientDrawable().apply {
                cornerRadius = 99f * pcD
                setColor(theme.btnAccentBg)
            }
            setTextColor(theme.btnAccentText)
        }
        findViewById<TextView>(R.id.pc_status_banner)?.apply {
            background = GradientDrawable().apply {
                cornerRadius = 99f * pcD
                setColor(theme.circleBtnBg)
                setStroke((1f * pcD).toInt(), theme.btnGhostBorder)
            }
            setTextColor(theme.primaryText)
        }
        findViewById<View>(R.id.pc_keyboard_input_row)?.background = GradientDrawable().apply {
            cornerRadius = 14f * pcD
            setColor(theme.surfaceBg)
            setStroke((1f * pcD).toInt(), theme.btnGhostBorder)
        }
        findViewById<EditText>(R.id.pc_keyboard_input)?.setTextColor(theme.primaryText)
        findViewById<TextView>(R.id.pc_keyboard_placeholder)?.setTextColor(
            ColorUtil.withAlpha(theme.secondaryText, 0x99)
        )
        listOf(
            R.id.btn_pc_key_left, R.id.btn_pc_key_up, R.id.btn_pc_key_down, R.id.btn_pc_key_right,
            R.id.btn_pc_key_tab, R.id.btn_pc_key_esc, R.id.btn_pc_key_bksp, R.id.btn_pc_key_del,
            R.id.btn_pc_key_enter, R.id.btn_pc_keyboard_close,
        )
            .forEach { id ->
                findViewById<TextView>(id)?.apply {
                    setTextColor(theme.primaryText)
                    background = GradientDrawable().apply {
                        cornerRadius = 8f * pcD
                        setColor(theme.circleBtnBg)
                        setStroke((1f * pcD).toInt(), theme.btnGhostBorder)
                    }
                }
            }
        refreshPcModifierUi()
        refreshPcFnDrawerUi()
        // Numpad dialer: type colors and ghost-key fills derived from the theme so the
        // chrome-less look holds on light themes too
        val density = resources.displayMetrics.density
        fun ghostKey() = GradientDrawable().apply {
            cornerRadius = 18f * density
            setColor((theme.primaryText and 0x00FFFFFF) or (0x0C shl 24))
        }
        findViewById<Button>(R.id.btn_numpad)?.setTextColor(theme.primaryText)
        listOf(R.id.btn_num_0, R.id.btn_num_1, R.id.btn_num_2, R.id.btn_num_3,
               R.id.btn_num_4, R.id.btn_num_5, R.id.btn_num_6, R.id.btn_num_7,
               R.id.btn_num_8, R.id.btn_num_9, R.id.btn_num_dash,
               R.id.btn_np_ch_up, R.id.btn_np_ch_down, R.id.btn_np_enter)
            .forEach { id -> findViewById<Button>(id)?.apply {
                setTextColor(theme.primaryText)
                background = ghostKey()
            } }
        findViewById<Button>(R.id.btn_num_list)?.apply {
            setTextColor(theme.secondaryText)
            background = ghostKey()
        }

        listOf(R.id.btn_np_guide, R.id.btn_np_info, R.id.btn_np_cc, R.id.btn_np_exit, R.id.btn_np_tv)
            .forEach { id -> findViewById<Button>(id)?.setTextColor(theme.secondaryText) }
        findViewById<TextView>(R.id.tv_np_readout)?.setTextColor(
            (theme.primaryText and 0x00FFFFFF) or (0x40 shl 24))
        findViewById<android.widget.ImageButton>(R.id.btn_numpad_close)?.imageTintList = iconTint
        SystemBars.styleWindow(this, theme)
    }

    /**
     * Lightweight accent-only refresh (4 views) used when switching between remotes that share
     * the same base theme so we never re-walk the entire hierarchy or rebuild all ripples.
     */
    private fun applyDeviceAccentViews(theme: ThemeConfig) {
        val deviceAccent = ThemeManager.getActiveAccentColor(this)
        val pcD = resources.displayMetrics.density
        vOrNull<View>(R.id.device_accent_glow)?.apply {
            if (deviceAccent != null) {
                val topAlpha = if (theme.statusBarLightIcons) 0x26 else 0x38
                val midAlpha = if (theme.statusBarLightIcons) 0x0C else 0x14
                visibility = View.VISIBLE
                background = GradientDrawable(
                    GradientDrawable.Orientation.TOP_BOTTOM,
                    intArrayOf(
                        ColorUtil.withAlpha(deviceAccent, topAlpha),
                        ColorUtil.withAlpha(deviceAccent, midAlpha),
                        Color.TRANSPARENT,
                    )
                )
            } else {
                visibility = View.GONE
            }
        }
        val okBtn = vOrNull<Button>(R.id.btn_ok)
        val accentOk = deviceAccent != null && ThemeManager.isAccentOkButtonEnabled(this)
        okBtn?.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            if (accentOk && deviceAccent != null) {
                setColor(ColorUtil.mix(theme.dpadOkBg, deviceAccent, if (theme.statusBarLightIcons) 0.10f else 0.14f))
                setStroke((2.5f * pcD).toInt().coerceAtLeast(2), ColorUtil.withAlpha(deviceAccent, 0xCC))
            } else {
                setColor(theme.dpadOkBg)
            }
        }
        okBtn?.setTextColor(theme.primaryText)
        vOrNull<View>(R.id.pad_surface)?.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 28f * pcD
            setColor(theme.dpadRingBg)
            if (deviceAccent != null) {
                setStroke((1.5f * pcD).toInt().coerceAtLeast(1), ColorUtil.withAlpha(deviceAccent, 0x70))
            }
        }
        vOrNull<View>(R.id.pc_touchpad_surface)?.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 22f * pcD
            setColor(theme.surfaceBg)
            setStroke(
                ((if (deviceAccent != null) 1.5f else 1f) * pcD).toInt().coerceAtLeast(1),
                if (deviceAccent != null) ColorUtil.withAlpha(deviceAccent, 0x70) else theme.btnGhostBorder,
            )
        }
    }

    internal fun setStatus(status: TvStatus) {
        tvConnected = (status == TvStatus.CONNECTED)
        val dot = v<View>(R.id.status_dot)
        val color = when (status) {
            TvStatus.CHECKING     -> 0xFF888888.toInt()
            TvStatus.CONNECTED    -> 0xFF4CAF50.toInt()
            TvStatus.SEARCHING,
            TvStatus.PAIRING      -> 0xFFFF9800.toInt()
            TvStatus.DISCONNECTED -> 0xFFF44336.toInt()
        }
        dot.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(color)
        }
    }

    private fun startWatching() {
        stopWatching?.invoke()
        stopWatching = null
        if (smartHomeMode) {
            setStatus(TvStatus.CHECKING)
            smartHomeController?.refreshAll { online, total ->
                if (!isFinishing && smartHomeMode) {
                    updateSmartHomeStatusDot(online, total)
                }
            }
            stopWatching = {}
            return
        }
        if (pcMode) {
            if (wifiPcMode) {
                val active = TvStore.active(appPrefs)
                val ip = active?.ip.orEmpty()
                val token = active?.clientKey.orEmpty()
                val name = active?.name ?: "PC"
                wifiPc.onStateChanged = { st ->
                    runOnUiThread {
                        if (stopWatching != null) applyWifiPcState(st)
                    }
                }
                wifiPc.onLedStateChanged = { mask ->
                    runOnUiThread {
                        if (stopWatching != null) applyPcLedMask(mask)
                    }
                }
                wifiPc.onLaunchResult = { ok, msg ->
                    runOnUiThread {
                        if (!isFinishing) {
                            val text = if (ok) "Launching $msg…" else msg.ifBlank { "Could not launch app" }
                            Toast.makeText(this, text, Toast.LENGTH_SHORT).show()
                        }
                    }
                }
                stopWatching = {
                    wifiPc.onStateChanged = null
                    wifiPc.onLedStateChanged = null
                    wifiPc.onLaunchResult = null
                    wifiPc.releaseAll()
                }
                wifiPc.connect(ip, token, name)
                applyWifiPcState(wifiPc.state())
                applyPcLedMask(wifiPc.currentLedMask())
                return
            }
            val addr = TvStore.active(appPrefs)?.ip.orEmpty()
            btManualReconnectAttempt = false
            btReconnectFailedOnce = false
            btHid.setKeepActive(true)
            btHid.onStateChanged = { st ->
                runOnUiThread {
                    if (stopWatching != null) applyBluetoothPcState(st)
                }
            }
            btHid.onLedStateChanged = { mask ->
                runOnUiThread {
                    if (stopWatching != null) applyPcLedMask(mask)
                }
            }
            stopWatching = {
                btHid.setKeepActive(false)
                btHid.onStateChanged = null
                btHid.onLedStateChanged = null
                btHid.releaseAll()
            }
            applyBluetoothPcState(btHid.state())
            applyPcLedMask(btHid.currentLedMask())
            // Run Bluetooth adapter/bond/HID proxy checks off the UI thread so Binder IPCs never stall taps
            AppExecutors.io {
                if (!isFinishing && pcMode && !wifiPcMode && stopWatching != null) {
                    btHid.start(addr)
                }
            }
            return
        }
        if (shieldMode) {
            if (shieldClient.deviceIp.isBlank()) {
                setStatus(TvStatus.DISCONNECTED)
                return
            }
            if (!androidTvMode) shieldMouseClient.connectIfPaired(shieldClient.deviceIp)
            shieldClient.onVolumeChanged = { info ->
                runOnUiThread {
                    val lvl = info.levelPercent
                    if (lvl != null) setVolumeState(lvl, info.muted) else applyMuteUi(info.muted)
                }
            }
            val stopShield = shieldClient.watchConnection(keepSocketOnStop = true) { st ->
                runOnUiThread {
                    if (stopWatching == null) return@runOnUiThread
                    when (st) {
                        ShieldClient.Status.Connecting -> setStatus(TvStatus.CHECKING)
                        ShieldClient.Status.Connected -> setStatus(TvStatus.CONNECTED)
                        ShieldClient.Status.Sleeping -> setStatus(TvStatus.PAIRING)
                        ShieldClient.Status.Disconnected -> setStatus(TvStatus.DISCONNECTED)
                    }
                }
            }
            stopWatching = {
                shieldClient.onVolumeChanged = null
                stopShield()
            }
            return
        }
        if (samsungMode) {
            setStatus(TvStatus.CHECKING)
            val alive = AtomicBoolean(true)
            stopWatching = { alive.set(false) }
            Thread({
                while (alive.get()) {
                    val info = samsungClient.probeInfo(timeoutMs = 1500)
                    if (!alive.get()) break
                    if (info != null) {
                        samsungClient.isFrameTv = info.frameTvSupport
                        if (samsungClient.tvMac.isBlank() && info.wifiMac.isNotBlank()) {
                            appPrefs.edit().putString("tv_mac", info.wifiMac).apply()
                            TvStore.syncFromLive(appPrefs)
                        }
                    }
                    val on = info != null && info.powerState.equals("on", ignoreCase = true)
                    runOnUiThread {
                        if (alive.get() && stopWatching != null) {
                            setStatus(if (on) TvStatus.CONNECTED else TvStatus.DISCONNECTED)
                        }
                    }
                    var slept = 0L
                    while (alive.get() && slept < 4000L) {
                        try { Thread.sleep(250L) } catch (_: InterruptedException) { break }
                        slept += 250L
                    }
                }
            }, "samsung-watch").apply { isDaemon = true }.start()
            return
        }
        if (client.tvIp.isBlank()) {
            setStatus(TvStatus.SEARCHING)
            autoDiscover()
            return
        }
        // Starts the pointer's TLS handshake alongside the command session's instead of after the
        // "TV is on" report; it registers once the command session has
        client.warmPointerSession()
        stopWatching = client.watchPower { p ->
            runOnUiThread { applyPresence(p) }
            TvIpHeal.onPresence(this, p, client.unreachableNeverOpened) {
                // The watcher is asleep on its retry pause with the old address; a new one connects at once
                runOnUiThread { if (stopWatching != null) startWatching() }
            }
        }
    }

    private fun applyPresence(p: WebOsClient.Presence) {
        if (stopWatching == null) return
        val wasOn = tvConnected
        when (p) {
            WebOsClient.Presence.Unknown      -> setStatus(TvStatus.CHECKING)
            WebOsClient.Presence.Unreachable  -> setStatus(TvStatus.DISCONNECTED)
            WebOsClient.Presence.NeedsPairing -> setStatus(TvStatus.PAIRING)
            is WebOsClient.Presence.Reported -> {
                setStatus(if (p.isOn) TvStatus.CONNECTED else TvStatus.DISCONNECTED)
                if (p.isOn) client.warmPointerSession()
                setScreenOffButton(p.isOn && p.screenOff)
            }
        }
        if (tvConnected && !wasOn) {
            statusHandler.removeCallbacks(levelsRefresh)
            statusHandler.post(levelsRefresh)
            // Refreshes the cached input list so the after-wake picker has it with the TV off
            AppExecutors.io { client.getExternalInputList() }
            // Retry any LG TV shortcut icons that were waiting for the TV to come online
            val activeId = TvStore.activeId(appPrefs) ?: "_default"
            if (!pendingShortcutIcons[activeId].isNullOrEmpty()) {
                val targetPx = (44 * resources.displayMetrics.density).toInt().coerceAtLeast(84)
                loadMissingShortcutIcons(
                    deviceId = activeId,
                    targetPx = targetPx,
                    isCouch = false,
                    isShield = false,
                    isSamsung = false,
                    fallbackBg = ThemeManager.getActiveTheme(this).circleBtnBg,
                )
            }
        } else if (!tvConnected) {
            statusHandler.removeCallbacks(levelsRefresh)
        }
    }

    // Backlight has no push channel, so the levels are polled while the TV is on
    private val levelsRefresh = object : Runnable {
        override fun run() {
            if (!tvConnected || stopWatching == null) return
            AppExecutors.io {
                val s = client.getTvState() ?: return@io
                runOnUiThread {
                    s.brightness?.let { setBrightnessBar(it) }
                    s.volume?.let { setVolumeState(it, s.muted) }
                }
            }
            statusHandler.postDelayed(this, levelsInterval)
        }
    }

    private fun tvIsOn() =
        (client.awaitPresence(3_000) as? WebOsClient.Presence.Reported)?.isOn == true

    // WoL, then retry the action until webOS answers: ~3 s from Quick Start standby,
    // 15-20 s from a cold boot. A TV woken over the network can come up with its panel
    // dark, so the screen is forced on afterwards.
    private fun wakeTv(gen: Int, action: () -> WebOsClient.Result) {
        client.sendWakeOnLan()
        TvIpHeal.onWake()
        val hintAfter = appPrefs.getInt("wake_hint_after_s", WAKE_HINT_FIRST_S)
        val inFlight = java.util.concurrent.atomic.AtomicBoolean(false)
        repeat(maxOf(WAKE_RETRIES, hintAfter + 1)) { i ->
            if (wakeHomeGen != gen) return
            if (i == hintAfter) runOnUiThread { showWakeHint() }
            // Attempts that overlap all wait on the same connecting command session and are
            // released together when it registers, so each would send the action
            if (inFlight.compareAndSet(false, true)) AppExecutors.io {
                try {
                    if (wakeHomeGen == gen && action() is WebOsClient.Result.Success) {
                        ++wakeHomeGen
                        client.turnOnScreen()
                        runOnUiThread { wakeHint?.dismiss() }
                    }
                } finally {
                    inFlight.set(false)
                }
            }
            Thread.sleep(1_000)
        }
    }

    private val WAKE_RETRIES = 25
    private val WAKE_HINT_FIRST_S = 10
    private val WAKE_HINT_STEP_S = 5
    private val WAKE_HINT_MAX_S = 60
    private var wakeHint: android.app.Dialog? = null

    // Every "the power button doesn't turn the TV on" report so far was one of two TV
    // settings. The hint waits a little longer each time it has been shown, so a TV that
    // is merely slow to boot doesn't keep triggering it.
    private fun showWakeHint() {
        if (isFinishing || wakeHint?.isShowing == true) return
        val shownAfter = appPrefs.getInt("wake_hint_after_s", WAKE_HINT_FIRST_S)
        appPrefs.edit().putInt("wake_hint_after_s", minOf(shownAfter + WAKE_HINT_STEP_S, WAKE_HINT_MAX_S)).apply()
        val hasIr = (getSystemService(CONSUMER_IR_SERVICE) as? ConsumerIrManager)?.hasIrEmitter() == true
        val body = "The TV hasn't answered yet. If it is still dark, check these two settings on the TV:" +
            "\n\n• Turn on via Wi-Fi (TV On With Mobile): Settings › General › Devices › External Devices. " +
            "On 2025 and newer sets it is Support › IP control settings › Wake on LAN." +
            "\n\n• Quick Start+ (Always Ready on 2022 and newer sets): Settings › General. " +
            "Without it the TV's network goes to sleep a few minutes after switching off, so waking only works right after." +
            (if (hasIr) "\n\nThis phone has an infrared blaster: hold Power to turn the TV on with that instead." else "")
        wakeHint = showWarningSheet(
            chipText = "NO ANSWER FROM TV",
            title = "Is the TV not turning on?",
            body = body,
            buttonText = "Got it",
            cancelClosesScreen = false,
            onAccept = { wakeHint = null },
            onCancel = { wakeHint = null }
        )
    }

    internal val appPrefs by lazy { getSharedPreferences("webos", MODE_PRIVATE) }

    // Debug-only: lets the store-video script animate a slider from adb
    // (am broadcast -a com.nic.lgpower.DEMO_DRAG --es pill volume --ei from 18 --ei to 90 --ei ms 700)
    private val demoDrags = mutableMapOf<Int, (Int, Int, Long) -> Unit>()
    private val LOCK_HOLD_MS = 600L   // hold on the Touchpad button before it locks
    private var demoReceiver: android.content.BroadcastReceiver? = null

    // Once per update, covering every release since the app was last opened. No marker
    // means the user updated from before release notes existed, so only the current
    // release is shown. The marker is written on dismiss so a killed app shows it again.
    private fun maybeShowWhatsNew() {
        val lastSeen = appPrefs.getInt("last_seen_version", -1)
        if (lastSeen >= BuildConfig.VERSION_CODE) return
        val releases = if (lastSeen < 0) ReleaseNotes.all.take(1) else ReleaseNotes.since(lastSeen)
        if (releases.isEmpty()) return
        showReleaseNotesDialog("What's new", releases, "Got it") {
            appPrefs.edit().putInt("last_seen_version", BuildConfig.VERSION_CODE).apply()
        }
    }

    /** The title is the active device's name and opens the saved-device picker. */
    private fun setupTitlePicker() {
        val title = findViewById<TextView>(R.id.tv_main_title)
        val theme = ThemeManager.getActiveTheme(this)
        val d = resources.displayMetrics.density
        title.text = TvStore.activeName(appPrefs)
        title.compoundDrawableTintList = ColorStateList.valueOf(theme.secondaryText)
        // Pressed state hugs the text as a rounded pill; the borderless ripple is a circle
        title.background = android.graphics.drawable.RippleDrawable(
            ColorStateList.valueOf(ColorUtil.withAlpha(theme.primaryText, 0x22)),
            null,
            GradientDrawable().apply { cornerRadius = 12 * d; setColor(android.graphics.Color.WHITE) })
        title.setOnClickListener {
            val tvs = TvStore.list(appPrefs)
            val activeId = TvStore.activeId(appPrefs)
            val items = tvs.map {
                val baseLabel = when {
                    TvStore.isSmartHome(it) -> "${it.name} (Lights)"
                    TvStore.isWifiPc(it) -> "${it.name} (Wi-Fi PC)"
                    TvStore.isBtPc(it) -> "${it.name} (Bluetooth PC)"
                    TvStore.isShield(it) -> "${it.name} (Shield)"
                    TvStore.isAndroidTv(it) -> "${it.name} (Android TV)"
                    TvStore.isSamsung(it) -> "${it.name} (Samsung)"
                    else -> it.name
                }
                val label = if (it.hiddenFromPills) "$baseLabel · hidden" else baseLabel
                Triple(it.id, label, it.id == activeId)
            } + Triple("__add", "Add TV, Shield, PC, or Lights…", false)
            showPickerSheet("Devices", items, onLongPress = { id -> if (id != "__add") showTvActions(id) }) { id ->
                when {
                    id == "__add" -> startActivity(android.content.Intent(this, SetupActivity::class.java)
                        .putExtra(SetupActivity.EXTRA_ADD_TV, true))
                    id != activeId -> switchActiveDeviceInPlace(id)
                }
            }
        }
    }

    private fun ensurePcCouchGestures() {
        if (pcCouchMode && pcCouchOverlayGesture == null) {
            pcCouchOverlayGesture = PcTouchpadGesture(pcSink(), resources.displayMetrics.density, onDragLockChanged = {})
            pcCouchPadGesture = PcTouchpadGesture(pcSink(), resources.displayMetrics.density, onDragLockChanged = {})
        }
    }

    private var lastAppliedWindowModeKey: Pair<Boolean, Int>? = null

    private fun applyWindowModeForCurrentDevice() {
        val usePcTrackpadLayout = pcMode && !pcCouchMode
        val windowBg = ThemeManager.getActiveTheme(this).windowBg
        val modeKey = usePcTrackpadLayout to windowBg
        if (lastAppliedWindowModeKey == modeKey) return
        lastAppliedWindowModeKey = modeKey
        SystemBars.applyTo(
            this,
            findViewById(R.id.main_root),
            windowBg,
            includeIme = usePcTrackpadLayout,
        )
        @Suppress("DEPRECATION")
        window.setSoftInputMode(
            if (usePcTrackpadLayout) {
                WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or
                    WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN
            } else {
                WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN or
                    WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN
            }
        )
        val inner = findViewById<View>(R.id.main_scroll_inner)
        val d = resources.displayMetrics.density
        val bottomPad = ((if (usePcTrackpadLayout) 10 else 48) * d).toInt()
        inner.setPadding(inner.paddingLeft, inner.paddingTop, inner.paddingRight, bottomPad)
    }

    /**
     * Switches the active remote in-place without calling [recreate] — zero Activity teardown,
     * zero XML re-inflation, and zero window flash.
     */
    /**
     * Switches the active remote in-place without calling [recreate]:
     * - Frame 0 (synchronous, <2 ms): swaps title, pill highlight, visible remote body, accent
     *   views, and zero-disk shortcuts so the new remote paints on the very next vsync frame.
     * - Frame 1 (posted right after Frame 0 commits): tears down the old watcher and starts
     *   watching/resuming the new device off the critical paint path.
     */
    private fun switchActiveDeviceInPlace(newId: String?) {
        val gen = ++switchGeneration

        // 1. Cleanly reset transient UI state from the previous remote (zero blocking I/O / IPC)
        if (pcMode && !pcCouchMode) {
            dismissPcSoftKeyboard()
        } else {
            pcKeyRepeatRunnable?.let { statusHandler.removeCallbacks(it) }
            pcKeyRepeatRunnable = null
        }
        pcTouchpadGesture?.cancelActiveState()
        releaseAllActiveHolds()
        stopKeyboardFocus?.invoke()
        stopKeyboardFocus = null
        statusHandler.removeCallbacksAndMessages(null)
        shortcutPromptDialog?.dismiss()
        shortcutPromptDialog = null
        shieldCompanionPromptDialog?.dismiss()
        shieldCompanionPromptDialog = null
        exitTouchpadFn?.invoke()
        if (numpadOpen) setNumpadMode(false)
        if (colorRowOpen) {
            colorRowOpen = false
            slideRow().visibility = View.GONE
            findViewById<View>(R.id.normal_bottom_row).visibility = View.VISIBLE
        }

        // 2. Persist the device switch when triggered from a pill / picker (in-memory SharedPrefs edit)
        if (newId != null) {
            TvStore.switchTo(appPrefs, newId)
        }

        // 3. Recompute active device flags & reset ephemeral per-session state
        val activeDev = TvStore.active(appPrefs)
        samsungMode = TvStore.isSamsung(activeDev)
        shieldMode = TvStore.isAndroidTvFamily(activeDev)
        androidTvMode = TvStore.isAndroidTv(activeDev)
        pcMode = TvStore.isPc(activeDev)
        wifiPcMode = TvStore.isWifiPc(activeDev)
        pcCouchMode = pcMode && PcExperimental.isCouchMode(appPrefs)
        smartHomeMode = TvStore.isSmartHome(activeDev)
        currentVolume = null
        currentBrightness = null
        currentMuted = false
        currentScreenOff = false
        lastPadDefaultPref = null
        btManualReconnectAttempt = false
        btReconnectFailedOnce = false
        pcOneShotMods = 0
        pcLockedMods = 0
        pcLedMask = 0
        if (!pcMode) lastAutoHdmiPcId = null
        refreshAutoSwitchHdmiFlag()

        val usePcTrackpadLayout = pcMode && !pcCouchMode
        var justInflatedPc = false
        if (usePcTrackpadLayout && findViewById<View>(R.id.pc_remote_body) == null) {
            findViewById<android.view.ViewStub>(R.id.stub_pc_remote_body)?.inflate()?.let { pcBody ->
                applyPressAnimations(pcBody)
            }
            justInflatedPc = true
        }
        if (usePcTrackpadLayout && !pcControlsInitialized) {
            setupPcModeControls()
            pcControlsInitialized = true
        }
        ensurePcCouchGestures()
        applyWindowModeForCurrentDevice()

        // 4. Fast-path theme update: skip completely if unchanged, update only the 4 accent views
        //    if only per-device accent changed, and run full applyTheme() only if base theme changed
        //    or PC views were newly inflated.
        val newBaseSig = ThemeManager.getActiveBaseThemeSignature(this)
        val newVisualSig = ThemeManager.getActiveVisualSignature(this)
        val baseChanged = newBaseSig != lastAppliedBaseThemeSig
        if (baseChanged || justInflatedPc) {
            lastAppliedBaseThemeSig = newBaseSig
            lastAppliedVisualSig = newVisualSig
            applyTheme()
        } else if (newVisualSig != lastAppliedVisualSig) {
            lastAppliedVisualSig = newVisualSig
            applyDeviceAccentViews(ThemeManager.getActiveTheme(this))
        }

        // 5. Frame-0 UI swap (title, in-place pill highlight, remote body, shortcuts)
        findViewById<TextView>(R.id.tv_main_title).text = activeDev?.name ?: "TV Power"
        refreshQuickSwitch()
        updateBackCallback()

        if (smartHomeMode) {
            setupSmartHomeMode()
            if (baseChanged) smartHomePanel?.render(forceRebuild = true)
            applyDeviceMode()
        } else if (pcMode) {
            applyDeviceMode()
            if (pcCouchMode) {
                applyPadMode()
                applyVolumeVisibility()
                refreshShortcuts()
            } else {
                refreshPcShortcuts()
                refreshPcModifierUi()
                refreshPcFnDrawerUi()
            }
            if (wifiPcMode) applyWifiPcState(wifiPc.state()) else applyBluetoothPcState(btHid.state())
        } else {
            configureRightPill()
            applyPadMode()
            applyDeviceMode()
            applyVolumeVisibility()
            applyBrightnessVisibility()
            refreshShortcuts()
            setScreenOffButton(false)
            when {
                shieldMode -> {
                    applyMuteUi(appPrefs.getBoolean("shield_last_muted_${shieldClient.deviceIp}", false))
                }
                samsungMode -> {
                    applyMuteUi(appPrefs.getBoolean("samsung_last_muted_${samsungClient.tvIp}", false))
                }
                else -> {
                    val cachedVolume = appPrefs.getInt("last_volume", -1)
                    val cachedMuted = appPrefs.getBoolean("last_muted", false)
                    if (cachedVolume >= 0) setVolumeState(cachedVolume, cachedMuted) else applyMuteUi(false)
                    val cachedBrightness = appPrefs.getInt("last_brightness", -1)
                    if (cachedBrightness >= 0) setBrightnessBar(cachedBrightness)
                }
            }
            setStatus(TvStatus.CHECKING)
        }

        // 6. Frame-1 connection switch: runs immediately after the new UI frame commits so
        //    watchers, locks, and Bluetooth/network calls never delay UI rendering.
        findViewById<View>(R.id.main_root).post {
            if (switchGeneration != gen || isFinishing) return@post
            TvIpHeal.end()
            stopWatching?.invoke()
            stopWatching = null
            if (!smartHomeMode && !pcMode) {
                when {
                    shieldMode -> shieldClient.resumeConnection()
                    samsungMode -> Unit
                    else -> {
                        client.resumeConnection()
                        TvIpHeal.begin()
                    }
                }
            }
            startWatching()
        }
    }

    /**
     * Silently handles non-critical startup tasks (recents icon, silent update check) and
     * pre-warms PC Trackpad, Smart Lights cards, and saved app shortcut icons once the main
     * thread goes idle after startup—so cold start is faster and first taps have zero inflation.
     */
    private fun scheduleIdlePrewarm(checkUpdates: Boolean = false) {
        Looper.myQueue().addIdleHandler {
            if (isFinishing) return@addIdleHandler false
            // Deferred recents task icon (avoids allocating & drawing a 192x192 bitmap during onCreate)
            runCatching {
                val iconDrawable = AppCompatResources.getDrawable(this, R.drawable.ic_launcher_foreground)
                val iconBmp = Bitmap.createBitmap(192, 192, Bitmap.Config.ARGB_8888)
                iconDrawable?.setBounds(0, 0, 192, 192)
                val iconCanvas = Canvas(iconBmp)
                iconCanvas.scale(1.5f, 1.5f, 96f, 96f)
                iconDrawable?.draw(iconCanvas)
                @Suppress("DEPRECATION")
                setTaskDescription(ActivityManager.TaskDescription(getString(R.string.app_name), iconBmp, Color.TRANSPARENT))
            }
            if (checkUpdates) {
                AppUpdater.checkSilentlyIfDue(this, appPrefs)
            }
            val all = TvStore.list(appPrefs)
            val hasPc = all.any { TvStore.isPc(it) }
            if (hasPc && vOrNull<View>(R.id.pc_remote_body) == null) {
                findViewById<android.view.ViewStub>(R.id.stub_pc_remote_body)?.inflate()?.let { pcBody ->
                    pcBody.visibility = View.GONE
                    hotViewCache.put(R.id.pc_remote_body, pcBody)
                    applyPressAnimations(pcBody)
                    if (!pcControlsInitialized) {
                        setupPcModeControls()
                        pcControlsInitialized = true
                    }
                    applyTheme()
                }
            }
            // Pre-build Smart Lights cards while idle (kept GONE, zero bulb polling until user taps Lights)
            if (smartHomePanel == null) {
                val firstLights = all.firstOrNull { TvStore.isSmartHome(it) }
                if (firstLights != null) {
                    buildSmartHomePanelFor(firstLights.id)
                }
            }
            // Pre-decode saved app shortcut icons into IconRenderer's RAM cache on a worker thread
            AppExecutors.io {
                val activeId = TvStore.activeId(appPrefs)
                all.forEach { dev ->
                    if (dev.id == activeId) return@forEach
                    when {
                        TvStore.isWifiPc(dev) -> {
                            val raw = appPrefs.getString("wifi_pc_shortcuts_${dev.id}", null) ?: return@forEach
                            runCatching {
                                val arr = org.json.JSONArray(raw)
                                for (i in 0 until arr.length()) {
                                    val appId = arr.getJSONObject(i).optString("id")
                                    if (appId.isNotBlank()) wifiPc.loadCachedAppIcon(appId)
                                }
                            }
                        }
                        TvStore.isLgTv(dev) || TvStore.isAndroidTvFamily(dev) || TvStore.isSamsung(dev) -> {
                            val raw = appPrefs.getString("app_shortcuts_${dev.id}", null) ?: return@forEach
                            runCatching {
                                val arr = org.json.JSONArray(raw)
                                for (i in 0 until arr.length()) {
                                    val appId = arr.getJSONObject(i).optString("id")
                                    if (appId.isNotBlank()) {
                                        client.loadCachedIcon(appId)?.let { bmp ->
                                            IconRenderer.toCircle(bmp, cacheKey = appId)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
            false
        }
    }

    private fun styleQuickSwitchPill(
        pill: TextView,
        dev: TvStore.Tv,
        selected: Boolean,
        theme: ThemeConfig,
        d: Float,
    ) {
        val isWifiPc = TvStore.isWifiPc(dev)
        val isBtPc = TvStore.isBtPc(dev)
        val isSmartHome = TvStore.isSmartHome(dev)
        val devAccent = TvStore.effectiveAccent(dev)
        val selectedBg = devAccent ?: theme.btnAccentBg
        val selectedFg = if (devAccent != null) ColorUtil.contrastText(devAccent) else theme.btnAccentText
        val fgColor = if (selected) selectedFg else theme.secondaryText
        pill.setTextColor(fgColor)
        pill.setTypeface(null, if (selected) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)

        when {
            isSmartHome -> {
                val iconTint = when {
                    selected -> selectedFg
                    devAccent != null -> devAccent
                    else -> 0xFFF59E0B.toInt()
                }
                val existing = pill.compoundDrawablesRelative[0]
                val dr = existing ?: AppCompatResources.getDrawable(this, R.drawable.ic_lightbulb)?.mutate()?.also {
                    it.setBounds(0, 0, (13 * d).toInt(), (13 * d).toInt())
                }
                dr?.setTint(iconTint)
                if (existing == null) {
                    pill.setCompoundDrawablesRelative(dr, null, null, null)
                    pill.compoundDrawablePadding = (5 * d).toInt()
                }
            }
            isWifiPc || isBtPc -> {
                val iconRes = if (isWifiPc) R.drawable.ic_transport_wifi else R.drawable.ic_transport_bluetooth
                val iconTint = when {
                    selected -> selectedFg
                    devAccent != null -> devAccent
                    isWifiPc -> 0xFF34C759.toInt()
                    else -> 0xFF5AC8FA.toInt()
                }
                val existing = pill.compoundDrawablesRelative[0]
                val dr = existing ?: AppCompatResources.getDrawable(this, iconRes)?.mutate()?.also {
                    it.setBounds(0, 0, (13 * d).toInt(), (13 * d).toInt())
                }
                dr?.setTint(iconTint)
                if (existing == null) {
                    pill.setCompoundDrawablesRelative(dr, null, null, null)
                    pill.compoundDrawablePadding = (5 * d).toInt()
                }
            }
            !selected && devAccent != null -> {
                val dotSize = (7 * d).toInt().coerceAtLeast(6)
                val dot = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(devAccent)
                    setBounds(0, 0, dotSize, dotSize)
                }
                pill.setCompoundDrawablesRelative(dot, null, null, null)
                pill.compoundDrawablePadding = (6 * d).toInt()
            }
            else -> {
                if (pill.compoundDrawablesRelative[0] != null) {
                    pill.setCompoundDrawablesRelative(null, null, null, null)
                }
            }
        }

        val bg = (pill.background as? GradientDrawable) ?: GradientDrawable().also {
            it.cornerRadius = 14 * d
            pill.background = it
        }
        bg.setColor(if (selected) selectedBg else theme.surfaceBg)
        if (selected) {
            pill.setOnClickListener(null)
        } else {
            pill.setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                switchActiveDeviceInPlace(dev.id)
            }
        }
    }

    private fun refreshQuickSwitch() {
        val scroll = findViewById<android.widget.HorizontalScrollView>(R.id.device_quick_switch_scroll)
        val container = findViewById<LinearLayout>(R.id.device_quick_switch)
        val allDevices = TvStore.list(appPrefs)
        val devices = TvStore.visibleInPills(allDevices)
        if (allDevices.size <= 1 || devices.isEmpty()) {
            scroll.visibility = View.GONE
            renderedPillStructureSig = ""
            renderedPillActiveId = null
            pillViewsById.clear()
            pillDevicesById.clear()
            return
        }
        scroll.visibility = View.VISIBLE
        val activeId = TvStore.activeId(appPrefs)
        val theme = ThemeManager.getActiveTheme(this)
        val d = resources.displayMetrics.density
        val baseSig = ThemeManager.getActiveBaseThemeSignature(this)
        val structSig = buildString {
            append(baseSig)
            devices.forEach { dev ->
                append('|').append(dev.id).append(':').append(dev.name)
                    .append(':').append(dev.type).append(':').append(dev.accentColor)
            }
        }

        // Fast path: pill bar structure & theme unchanged — only restyle the 2 pills that changed!
        if (structSig == renderedPillStructureSig && pillViewsById.size == devices.size) {
            val prevId = renderedPillActiveId
            if (prevId != activeId) {
                if (prevId != null) {
                    val prevPill = pillViewsById[prevId]
                    val prevDev = pillDevicesById[prevId]
                    if (prevPill != null && prevDev != null) {
                        styleQuickSwitchPill(prevPill, prevDev, selected = false, theme = theme, d = d)
                    }
                }
                if (activeId != null) {
                    val newPill = pillViewsById[activeId]
                    val newDev = pillDevicesById[activeId]
                    if (newPill != null && newDev != null) {
                        styleQuickSwitchPill(newPill, newDev, selected = true, theme = theme, d = d)
                    }
                }
                renderedPillActiveId = activeId
            }
            activeId?.let { pillViewsById[it] }?.let { target ->
                val visLeft = scroll.scrollX
                val visRight = visLeft + scroll.width
                if (scroll.width > 0 && (target.left < visLeft || target.right > visRight)) {
                    val targetCenter = (target.left + target.right) / 2
                    val scrollTarget = (targetCenter - scroll.width / 2).coerceAtLeast(0)
                    scroll.smoothScrollTo(scrollTarget, 0)
                }
            }
            return
        }

        container.removeAllViews()
        pillViewsById.clear()
        pillDevicesById.clear()
        renderedPillStructureSig = structSig
        renderedPillActiveId = activeId
        var selectedPill: View? = null
        devices.forEachIndexed { idx, dev ->
            val selected = dev.id == activeId
            val pill = TextView(this).apply {
                text = dev.name
                textSize = 12f
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                maxWidth = (172 * d).toInt()
                gravity = android.view.Gravity.CENTER_VERTICAL
                setPadding((11 * d).toInt(), (5 * d).toInt(), (12 * d).toInt(), (5 * d).toInt())
                isClickable = true
                isFocusable = true
                setOnLongClickListener {
                    it.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                    showTvActions(dev.id)
                    true
                }
            }
            styleQuickSwitchPill(pill, dev, selected, theme, d)
            pillViewsById[dev.id] = pill
            pillDevicesById[dev.id] = dev
            if (selected) selectedPill = pill
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
            if (idx > 0) lp.marginStart = (8 * d).toInt()
            container.addView(pill, lp)
        }
        selectedPill?.let { target ->
            scroll.post {
                val targetCenter = (target.left + target.right) / 2
                val scrollTarget = (targetCenter - scroll.width / 2).coerceAtLeast(0)
                scroll.smoothScrollTo(scrollTarget, 0)
            }
        }
    }

    private fun setupSmartHomeMode() {
        if (!smartHomeMode) return
        val profileId = TvStore.activeId(appPrefs) ?: return
        buildSmartHomePanelFor(profileId)
    }

    private fun buildSmartHomePanelFor(profileId: String) {
        // Reuse the already-built Lights panel when switching back to the same Lights profile
        // so returning to Lights is a single visibility flip with zero card inflation.
        if (smartHomeProfileId == profileId && smartHomeController != null && smartHomePanel != null) {
            return
        }
        smartHomeController?.close(closeSockets = false)
        val container = v<LinearLayout>(R.id.lights_remote_body)
        val ctrl = SmartHomeController(
            context = this,
            prefs = appPrefs,
            profileId = profileId,
            onStateChanged = {
                if (!isFinishing && smartHomeMode) {
                    smartHomePanel?.render()
                    val devs = smartHomeController?.devices().orEmpty()
                    val online = devs.count { smartHomeController?.stateOf(it.id)?.online == true }
                    updateSmartHomeStatusDot(online, devs.size)
                }
            },
        )
        smartHomeProfileId = profileId
        smartHomeController = ctrl
        smartHomePanel = SmartHomeUi.Panel(
            activity = this,
            root = container,
            prefs = appPrefs,
            profileId = profileId,
            controller = ctrl,
            onStatusChange = { online, total -> updateSmartHomeStatusDot(online, total) },
        )
        smartHomePanel?.render(forceRebuild = true)
    }

    private fun updateSmartHomeStatusDot(onlineCount: Int, totalCount: Int) {
        when {
            totalCount == 0 -> setStatus(TvStatus.DISCONNECTED)
            onlineCount > 0 -> setStatus(TvStatus.CONNECTED)
            else -> setStatus(TvStatus.DISCONNECTED)
        }
    }

    private fun showPcCouchPowerSheet() {
        val activeId = TvStore.activeId(appPrefs)
        val linkedTvId = PcExperimental.getLinkedTvId(appPrefs, activeId)
        val linkedTv = linkedTvId?.let { id -> TvStore.list(appPrefs).firstOrNull { it.id == id } }
        val items = ArrayList<Triple<String, String, Boolean>>()
        if (linkedTv != null) {
            val hdmi = PcExperimental.hdmiLabel(PcExperimental.getLinkedHdmiInput(appPrefs, activeId))
            items.add(Triple("switch_hdmi", "Switch ${linkedTv.name} to $hdmi", false))
        }
        items.add(Triple("more", "Display, Power & Shortcuts…", false))
        items.add(Triple("trackpad", "Switch to Trackpad & Keyboard layout", false))
        if (wifiPcMode) {
            items.add(Triple("wol", "Wake PC (Wake-on-LAN)", false))
            items.add(Triple("lock", "Lock Screen", false))
            items.add(Triple("sleep", "Sleep PC", false))
            items.add(Triple("screen_off", "Turn Monitor Off", false))
            items.add(Triple("reboot", "Restart PC", false))
            items.add(Triple("shutdown", "Shut Down PC", false))
        }
        showPickerSheet("PC Power & Mode", items) { action ->
            when (action) {
                "switch_hdmi" -> PcExperimental.switchLinkedTvIfConfigured(this, appPrefs, activeId) { _, _, msg ->
                    runOnUiThread { Toast.makeText(this, msg, Toast.LENGTH_SHORT).show() }
                }
                "more" -> showPcMoreCategoriesSheet()
                "trackpad" -> if (activeId != null) {
                    PcExperimental.setCouchMode(appPrefs, activeId, false)
                    switchActiveDeviceInPlace(null)
                }
                "wol" -> AppExecutors.io { client.sendWakeOnLan() }
                "lock" -> pcSink().sendSystemAction(WifiPcProto.SYS_LOCK)
                "sleep" -> pcSink().sendSystemAction(WifiPcProto.SYS_SLEEP)
                "screen_off" -> pcSink().sendSystemAction(WifiPcProto.SYS_MONITOR_OFF)
                "reboot" -> pcSink().sendSystemAction(WifiPcProto.SYS_REBOOT)
                "shutdown" -> pcSink().sendSystemAction(WifiPcProto.SYS_SHUTDOWN)
            }
        }
    }

    private fun applyDeviceMode() {
        val showTvBody = !smartHomeMode && (!pcMode || pcCouchMode)
        v<View>(R.id.tv_remote_body).visibility = if (showTvBody) View.VISIBLE else View.GONE
        vOrNull<View>(R.id.pc_remote_body)?.visibility = if (pcMode && !pcCouchMode) View.VISIBLE else View.GONE
        v<View>(R.id.lights_remote_body).visibility = if (smartHomeMode) View.VISIBLE else View.GONE
        if ((pcMode && !pcCouchMode) || smartHomeMode) return

        val modeKey = when {
            pcCouchMode -> "pc_couch"
            shieldMode && androidTvMode -> "android_tv"
            shieldMode -> "shield"
            samsungMode -> "samsung"
            else -> "webos"
        }
        if (lastAppliedTvBodyModeKey == modeKey) {
            applyBrightnessVisibility()
            return
        }
        lastAppliedTvBodyModeKey = modeKey

        val normalRow = v<LinearLayout>(R.id.normal_bottom_row)
        val mediaRow = v<View>(R.id.media_buttons_row)
        val btnInput = v<android.widget.ImageButton>(R.id.btn_input)
        val btnHome = v<android.widget.ImageButton>(R.id.btn_home)
        val btnBack = v<android.widget.ImageButton>(R.id.btn_back)
        val btnSettings = v<android.widget.ImageButton>(R.id.btn_settings)
        val btnMute = v<android.widget.ImageButton>(R.id.btn_mute)
        val btnKeyboard = v<android.widget.ImageButton>(R.id.btn_keyboard)
        // Use one consistent Android Material icon set across LG TV, NVIDIA Shield, and PC
        setImgRes(btnKeyboard, R.drawable.ic_android_keyboard)
        setImgRes(btnMute, R.drawable.ic_android_mute)
        setImgRes(btnBack, R.drawable.ic_android_back)
        setImgRes(btnSettings, if (pcCouchMode) R.drawable.ic_more_actions else R.drawable.ic_settings)
        btnHome.contentDescription = "Home"
        btnBack.contentDescription = if (pcCouchMode) "Backspace" else "Back"
        btnSettings.contentDescription = if (pcCouchMode) "More PC Actions" else "Settings"
        v<TextView>(R.id.tv_home_label).text = "Home"
        v<TextView>(R.id.tv_back_label).text = if (pcCouchMode) "Backspace" else "Back"
        v<TextView>(R.id.tv_settings_label).text = if (pcCouchMode) "More" else "Menu"

        val btnPicture = v<android.widget.ImageButton>(R.id.btn_picture)
        val btnSound = v<android.widget.ImageButton>(R.id.btn_sound)
        val tvPictureLabel = v<TextView>(R.id.tv_picture_label)
        val tvSoundLabel = v<TextView>(R.id.tv_sound_label)

        if (pcCouchMode) {
            // Shield-style Couch Remote for PCs: top app/Steam shortcuts, Power + Touchpad + Keyboard,
            // D-pad/in-place multi-touch PC trackpad with Left/Right click, Volume pill, and Media row.
            v<View>(R.id.col_media).visibility = View.INVISIBLE
            v<View>(R.id.space_top_left).visibility = View.VISIBLE
            v<View>(R.id.brightness_col).visibility = View.INVISIBLE
            (btnInput.parent as? View)?.visibility = View.VISIBLE
            setImgRes(btnInput, R.drawable.ic_menu)
            btnInput.contentDescription = "PC Menu Key"
            v<TextView>(R.id.tv_input_label).text = "Menu"
            v<View>(R.id.pad_mouse_buttons).visibility = View.VISIBLE
            vOrNull<Button>(R.id.btn_touchpad_click)?.text = "Left"
            vOrNull<View>(R.id.btn_touchpad_right_click)?.visibility = View.VISIBLE

            normalRow.visibility = View.GONE
            v<View>(R.id.col_media_play).visibility = View.GONE
            v<View>(R.id.col_media_pause).visibility = View.GONE
            v<View>(R.id.col_media_play_pause).visibility = View.VISIBLE
            (mediaRow as? LinearLayout)?.weightSum = 3f
            mediaRow.visibility = View.VISIBLE
            colorRowOpen = false
        } else if (shieldMode) {
            v<View>(R.id.col_media).visibility = View.INVISIBLE
            if (androidTvMode) {
                // Generic Android TV / Google TV has no pointer cursor, so the top button toggles D-pad <-> Swipe Pad
                v<View>(R.id.space_top_left).visibility = View.VISIBLE
                v<View>(R.id.touchpad_col).visibility = View.VISIBLE
                v<View>(R.id.dpad_btn_col).visibility = View.GONE
                (btnInput.parent as? View)?.visibility = View.VISIBLE
                setImgRes(btnInput, R.drawable.ic_input)
                btnInput.contentDescription = "Input Source"
                v<TextView>(R.id.tv_input_label).text = "Input"
                v<View>(R.id.pad_mouse_buttons).visibility = View.GONE
            } else {
                v<View>(R.id.space_top_left).visibility = View.VISIBLE
                v<View>(R.id.brightness_col).visibility = View.INVISIBLE
                (btnInput.parent as? View)?.visibility = View.INVISIBLE
                v<View>(R.id.pad_mouse_buttons).visibility = View.VISIBLE
                vOrNull<Button>(R.id.btn_touchpad_click)?.text = "Left"
                vOrNull<View>(R.id.btn_touchpad_right_click)?.visibility = View.VISIBLE
            }

            normalRow.visibility = View.GONE
            v<View>(R.id.col_media_play).visibility = View.GONE
            v<View>(R.id.col_media_pause).visibility = View.GONE
            v<View>(R.id.col_media_play_pause).visibility = View.VISIBLE
            (mediaRow as? LinearLayout)?.weightSum = 3f
            mediaRow.visibility = View.VISIBLE
            colorRowOpen = false
        } else if (samsungMode) {
            // Samsung Tizen has no pointer cursor, so the top button toggles D-pad <-> Swipe Pad
            v<View>(R.id.space_top_left).visibility = View.VISIBLE
            v<View>(R.id.touchpad_col).visibility = View.VISIBLE
            v<View>(R.id.dpad_btn_col).visibility = View.GONE
            v<View>(R.id.col_media).visibility = View.VISIBLE

            (btnInput.parent as? View)?.visibility = View.VISIBLE
            setImgRes(btnInput, R.drawable.ic_input)
            btnInput.contentDescription = "Source"
            v<TextView>(R.id.tv_input_label).text = "Source"
            v<View>(R.id.pad_mouse_buttons).visibility = View.GONE
            vOrNull<Button>(R.id.btn_touchpad_click)?.text = "Click"
            vOrNull<View>(R.id.btn_touchpad_right_click)?.visibility = View.GONE

            // Hide LG-only Screen Off & More Actions; repurpose Picture -> Ambient/Art Mode, Sound -> TV Guide
            v<View>(R.id.col_screen_off).visibility = View.GONE
            v<View>(R.id.col_more_actions).visibility = View.GONE
            v<View>(R.id.col_picture).visibility = View.VISIBLE
            v<View>(R.id.col_sound).visibility = View.VISIBLE
            setImgRes(btnPicture, R.drawable.ic_picture)
            btnPicture.contentDescription = "Ambient Mode"
            tvPictureLabel.text = "Ambient"
            setImgRes(btnSound, R.drawable.ic_guide)
            btnSound.contentDescription = "TV Guide"
            tvSoundLabel.text = "Guide"

            normalRow.weightSum = 4f
            normalRow.visibility = View.VISIBLE
            v<View>(R.id.col_media_play).visibility = View.VISIBLE
            v<View>(R.id.col_media_pause).visibility = View.VISIBLE
            v<View>(R.id.col_media_play_pause).visibility = View.GONE
            (mediaRow as? LinearLayout)?.weightSum = 4f
            mediaRow.visibility = View.GONE
        } else {
            v<View>(R.id.space_top_left).visibility = View.VISIBLE
            v<View>(R.id.col_media).visibility = View.VISIBLE

            (btnInput.parent as? View)?.visibility = View.VISIBLE
            setImgRes(btnInput, R.drawable.ic_input)
            btnInput.contentDescription = "Input Source"
            v<TextView>(R.id.tv_input_label).text = "Input"
            v<View>(R.id.pad_mouse_buttons).visibility = View.GONE
            vOrNull<Button>(R.id.btn_touchpad_click)?.text = "Click"
            vOrNull<View>(R.id.btn_touchpad_right_click)?.visibility = View.GONE

            v<View>(R.id.col_screen_off).visibility = View.VISIBLE
            v<View>(R.id.col_picture).visibility = View.VISIBLE
            v<View>(R.id.col_sound).visibility = View.VISIBLE
            v<View>(R.id.col_more_actions).visibility = View.VISIBLE
            setImgRes(btnPicture, R.drawable.ic_picture)
            btnPicture.contentDescription = "Picture Mode"
            tvPictureLabel.text = "Picture"
            setImgRes(btnSound, R.drawable.ic_sound)
            btnSound.contentDescription = "Sound Mode"
            tvSoundLabel.text = "Sound"

            normalRow.weightSum = 6f
            normalRow.visibility = View.VISIBLE
            v<View>(R.id.col_media_play).visibility = View.VISIBLE
            v<View>(R.id.col_media_pause).visibility = View.VISIBLE
            v<View>(R.id.col_media_play_pause).visibility = View.GONE
            (mediaRow as? LinearLayout)?.weightSum = 4f
            mediaRow.visibility = View.GONE
        }
        applyBrightnessVisibility()
    }

    private fun showTvActions(id: String) {
        val tv = TvStore.list(appPrefs).firstOrNull { it.id == id } ?: return
        val pillToggleLabel = if (tv.hiddenFromPills) "Show on pill bar" else "Hide from pill bar"
        val actions = listOf(
            Triple("toggle_pill", pillToggleLabel, false),
            Triple("rename", "Rename", false),
            Triple("remove", "Remove", false),
        )
        showPickerSheet(tv.name, actions) { action ->
            when (action) {
                "toggle_pill" -> {
                    TvStore.setHiddenFromPills(appPrefs, id, !tv.hiddenFromPills)
                    refreshQuickSwitch()
                }
                "rename" -> showRenameDialog(tv)
                "remove" -> showWarningSheet(
                    chipText = if (TvStore.isSmartHome(tv)) "REMOVE LIGHTS" else "REMOVE DEVICE",
                    title = "Remove ${tv.name}?",
                    body = if (TvStore.isSmartHome(tv)) {
                        "This Lights profile and its saved smart lights and groups are removed from TV Power."
                    } else {
                        "The pairing with this device is forgotten. You can add it again from the device picker."
                    },
                    buttonText = "Remove",
                    cancelClosesScreen = false,
                    onAccept = {
                        if (TvStore.isBtPc(tv)) {
                            btHid.stopAndUnregister(tv.ip)
                        }
                        TvStore.remove(appPrefs, id)
                        if (TvStore.list(appPrefs).isEmpty() && client.tvIp.isBlank()) {
                            startActivity(android.content.Intent(this, SetupActivity::class.java)); finish()
                        } else switchActiveDeviceInPlace(null)
                    }
                )
            }
        }
    }

    private fun showRenameDialog(tv: TvStore.Tv) {
        val theme = ThemeManager.getActiveTheme(this)
        val d = resources.displayMetrics.density
        val field = EditText(this).apply {
            setText(tv.name); selectAll()
            setSingleLine()
            setTextColor(theme.primaryText)
            background = GradientDrawable().apply {
                setColor(theme.windowBg); cornerRadius = 10 * d
                setStroke((1f * d).toInt(), theme.btnGhostBorder)
            }
            setPadding((12 * d).toInt(), (10 * d).toInt(), (12 * d).toInt(), (10 * d).toInt())
        }
        val wrap = android.widget.FrameLayout(this).apply {
            setPadding((20 * d).toInt(), (8 * d).toInt(), (20 * d).toInt(), 0)
            addView(field)
        }
        val dialog = androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("Rename TV")
            .setView(wrap)
            .setPositiveButton("Save") { _, _ ->
                TvStore.rename(appPrefs, tv.id, field.text.toString())
                findViewById<TextView>(R.id.tv_main_title).text = TvStore.activeName(appPrefs)
            }
            .setNegativeButton("Cancel", null)
            .create()
        dialog.window?.setBackgroundDrawable(GradientDrawable().apply { setColor(theme.surfaceBg); cornerRadius = 16 * d })
        dialog.show()
        dialog.findViewById<TextView>(androidx.appcompat.R.id.alertTitle)?.setTextColor(theme.primaryText)
        dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE)?.setTextColor(theme.btnAccentBg)
        dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_NEGATIVE)?.setTextColor(theme.secondaryText)
        field.requestFocus()
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
    }

    private fun cycleNavPadMode() {
        navPadMode = if (hasPointerTouchpad()) {
            when (navPadMode) {
                NavPadMode.DPAD -> NavPadMode.TOUCHPAD
                NavPadMode.TOUCHPAD -> NavPadMode.SWIPE_PAD
                NavPadMode.SWIPE_PAD -> NavPadMode.DPAD
            }
        } else {
            if (navPadMode == NavPadMode.DPAD) NavPadMode.SWIPE_PAD else NavPadMode.DPAD
        }
        if (navPadMode == NavPadMode.TOUCHPAD) {
            when {
                pcCouchMode -> {}
                shieldMode -> shieldMouseClient.connectIfPaired(shieldClient.deviceIp)
                else -> client.warmPointerSession()
            }
        }
        applyPadMode()
    }

    private fun applyPadMode() {
        val padDefault = hasPointerTouchpad() && TvStore.devBool(appPrefs, PREF_PAD_INSTEAD_OF_DPAD, false)
        if (lastPadDefaultPref == null || lastPadDefaultPref != padDefault) {
            lastPadDefaultPref = padDefault
            navPadMode = if (padDefault) NavPadMode.TOUCHPAD else NavPadMode.DPAD
        }
        val useFullscreen = hasPointerTouchpad() &&
            TvStore.devBool(appPrefs, PREF_FULLSCREEN_TOUCHPAD, false) &&
            !padDefault
        if (useFullscreen || (!hasPointerTouchpad() && navPadMode == NavPadMode.TOUCHPAD)) {
            navPadMode = NavPadMode.DPAD
        }

        val showPadSurface = navPadMode != NavPadMode.DPAD
        val isSwipe = navPadMode == NavPadMode.SWIPE_PAD
        val showMouseButtons = navPadMode == NavPadMode.TOUCHPAD && (pcCouchMode || (shieldMode && !androidTvMode))

        v<View>(R.id.dpad_group).visibility = if (showPadSurface) View.GONE else View.VISIBLE
        v<View>(R.id.pad_surface).visibility = if (showPadSurface) View.VISIBLE else View.GONE
        v<View>(R.id.iv_pad_icon).visibility = if (isSwipe) View.GONE else View.VISIBLE
        v<View>(R.id.swipe_pad_cues).visibility = if (isSwipe) View.VISIBLE else View.GONE
        v<View>(R.id.pad_mouse_buttons).visibility = if (showMouseButtons) View.VISIBLE else View.GONE

        // Keep the single top cycling button visible and label/icon it for the next mode in the cycle
        v<View>(R.id.touchpad_col).visibility = View.VISIBLE
        v<View>(R.id.dpad_btn_col).visibility = View.GONE

        val nextMode = when {
            useFullscreen -> NavPadMode.TOUCHPAD
            hasPointerTouchpad() -> when (navPadMode) {
                NavPadMode.DPAD -> NavPadMode.TOUCHPAD
                NavPadMode.TOUCHPAD -> NavPadMode.SWIPE_PAD
                NavPadMode.SWIPE_PAD -> NavPadMode.DPAD
            }
            else -> if (navPadMode == NavPadMode.DPAD) NavPadMode.SWIPE_PAD else NavPadMode.DPAD
        }
        val topIcon = v<android.widget.ImageView>(R.id.iv_touchpad_icon)
        val topLabel = v<TextView>(R.id.tv_touchpad_label)
        when (nextMode) {
            NavPadMode.TOUCHPAD -> {
                setImgRes(topIcon, R.drawable.ic_touchpad)
                topIcon.contentDescription = "Touchpad"
                topLabel.text = "Touchpad"
            }
            NavPadMode.SWIPE_PAD -> {
                setImgRes(topIcon, R.drawable.ic_swipe_pad)
                topIcon.contentDescription = "Swipe Pad"
                topLabel.text = "Swipe Pad"
            }
            NavPadMode.DPAD -> {
                setImgRes(topIcon, R.drawable.ic_dpad)
                topIcon.contentDescription = "D-pad"
                topLabel.text = "D-pad"
            }
        }
    }

    private fun applyVolumeVisibility() {
        val vis = if (TvStore.devBool(appPrefs, PREF_SHOW_VOLUME_BUTTONS, true)) View.VISIBLE else View.INVISIBLE
        v<View>(R.id.volume_col).visibility = vis
        v<View>(R.id.volume_pill).visibility = vis
        applyBrightnessVisibility()
    }

    private fun applyBrightnessVisibility() {
        val show = when {
            androidTvMode || samsungMode -> true
            shieldMode || pcMode -> false
            RightPill.get(appPrefs) == RightPill.CHANNEL -> true
            else -> TvStore.devBool(appPrefs, PREF_SHOW_BRIGHTNESS_SLIDER, true)
        }
        val vis = if (show) View.VISIBLE else View.INVISIBLE
        v<View>(R.id.brightness_col).visibility = vis
        v<View>(R.id.brightness_pill).visibility = vis
    }

    private fun configureRightPill() {
        val isChannel = shieldMode || samsungMode || RightPill.get(appPrefs) == RightPill.CHANNEL
        val sig = "${if (isChannel) "ch" else "br"}|${highlightColor()}"
        if (lastRightPillSig == sig) return
        lastRightPillSig = sig
        if (isChannel) setupChannelPill() else setupBrightnessPill()
    }

    private fun setupBrightnessPill() {
        v<View>(R.id.brightness_bar).visibility = View.VISIBLE
        setImgRes(v<android.widget.ImageButton>(R.id.btn_brightness_up), R.drawable.ic_brightness_up)
        setImgRes(v<android.widget.ImageButton>(R.id.btn_brightness_down), R.drawable.ic_brightness_down)
        setupPillDrag(
            pillId = R.id.brightness_pill,
            barId  = R.id.brightness_bar,
            getLevel = { currentBrightness },
            onTapUp   = { val lvl = ((currentBrightness ?: 50) + 5).coerceIn(0, 100)
                          setBrightnessBar(lvl)
                          AppExecutors.io { client.setBrightness(lvl) } },
            onTapDown = { val lvl = ((currentBrightness ?: 50) - 5).coerceIn(0, 100)
                          setBrightnessBar(lvl)
                          AppExecutors.io { client.setBrightness(lvl) } },
            onDragEnd = { level ->
                statusHandler.removeCallbacks(brightnessSendLoop)
                brightnessSendRunnable = null
                setBrightnessBar(level)
                AppExecutors.io { client.setBrightness(level); scheduleBrightnessRefresh() }
            },
            onDragMove = { level ->
                brightnessDragLevel = level
                if (brightnessSendRunnable == null) {
                    brightnessSendRunnable = brightnessSendLoop
                    statusHandler.post(brightnessSendLoop)
                }
            },
            sliderEnabled = { true },
            swipeEnabled = { TvStore.devBool(appPrefs, PREF_BRIGHTNESS_SWIPE, true) },
            onActionUp = { scheduleBrightnessRefresh() }
        )
    }

    private fun setupChannelPill() {
        val bar   = v<View>(R.id.brightness_bar)
        val label = v<TextView>(R.id.brightness_label)
        val pill  = v<View>(R.id.brightness_pill)
        bar.visibility = View.INVISIBLE
        label.text = ""
        setImgRes(v<android.widget.ImageButton>(R.id.btn_brightness_up), R.drawable.ic_channel_up)
        setImgRes(v<android.widget.ImageButton>(R.id.btn_brightness_down), R.drawable.ic_channel_down)
        val pillFrame = pill as? android.widget.FrameLayout
        val hlColor = highlightColor()
        val halfH = pill.layoutParams?.height?.div(2) ?: (115 * resources.displayMetrics.density).toInt()
        pill.findViewWithTag<View?>("pill_hl_top")?.let { pillFrame?.removeView(it) }
        pill.findViewWithTag<View?>("pill_hl_bot")?.let { pillFrame?.removeView(it) }
        val topHl = View(this).apply {
            tag = "pill_hl_top"; isClickable = false; isFocusable = false
            visibility = View.INVISIBLE; setBackgroundColor(hlColor)
        }
        val botHl = View(this).apply {
            tag = "pill_hl_bot"; isClickable = false; isFocusable = false
            visibility = View.INVISIBLE; setBackgroundColor(hlColor)
        }
        pillFrame?.addView(topHl, android.widget.FrameLayout.LayoutParams(
            android.widget.FrameLayout.LayoutParams.MATCH_PARENT, halfH
        ).apply { gravity = android.view.Gravity.TOP })
        pillFrame?.addView(botHl, android.widget.FrameLayout.LayoutParams(
            android.widget.FrameLayout.LayoutParams.MATCH_PARENT, halfH
        ).apply { gravity = android.view.Gravity.BOTTOM })
        val chHandler = Handler(Looper.getMainLooper())
        var chIsUp = true
        var chRepeating = false
        val chRepeatRunnable = object : Runnable {
            override fun run() {
                chRepeating = true
                pill.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                sendKeyCommand {
                    if (chIsUp) {
                        when {
                            shieldMode -> shieldClient.channelUp()
                            samsungMode -> sendSamsungKeyResult(SamsungProto.KEY_CHUP)
                            else -> client.channelUp()
                        }
                    } else {
                        when {
                            shieldMode -> shieldClient.channelDown()
                            samsungMode -> sendSamsungKeyResult(SamsungProto.KEY_CHDOWN)
                            else -> client.channelDown()
                        }
                    }
                }
                chHandler.postDelayed(this, 140L)
            }
        }
        val cancelChHold = {
            topHl.visibility = View.INVISIBLE; botHl.visibility = View.INVISIBLE
            chHandler.removeCallbacks(chRepeatRunnable)
            pill.parent?.requestDisallowInterceptTouchEvent(false)
            activeHoldReleases.remove(pill)
            chRepeating = false
        }
        pill.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    chIsUp = event.y < v.height / 2f
                    chRepeating = false
                    v.parent?.requestDisallowInterceptTouchEvent(true)
                    if (chIsUp) { topHl.visibility = View.VISIBLE; botHl.visibility = View.INVISIBLE }
                    else { topHl.visibility = View.INVISIBLE; botHl.visibility = View.VISIBLE }
                    activeHoldReleases[v] = cancelChHold
                    chHandler.postDelayed(chRepeatRunnable, 400L)
                }
                MotionEvent.ACTION_UP -> {
                    val didRepeat = chRepeating
                    cancelChHold()
                    if (!didRepeat) {
                        v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                        if (chIsUp) {
                            sendKeyCommand {
                                when {
                                    shieldMode -> shieldClient.channelUp()
                                    samsungMode -> sendSamsungKeyResult(SamsungProto.KEY_CHUP)
                                    else -> client.channelUp()
                                }
                            }
                        } else {
                            sendKeyCommand {
                                when {
                                    shieldMode -> shieldClient.channelDown()
                                    samsungMode -> sendSamsungKeyResult(SamsungProto.KEY_CHDOWN)
                                    else -> client.channelDown()
                                }
                            }
                        }
                    }
                }
                MotionEvent.ACTION_CANCEL -> cancelChHold()
            }
            true
        }
    }

    private fun setupPillDrag(
        pillId: Int,
        barId: Int,
        getLevel: () -> Int?,
        onTapUp: () -> Unit,
        onTapDown: () -> Unit,
        onDragEnd: (Int) -> Unit,
        onDragMove: ((Int) -> Unit)? = null,
        sliderEnabled: () -> Boolean = { true },
        swipeEnabled: () -> Boolean = { true },
        onActionUp: (() -> Unit)? = null
    ) {
        val pill = findViewById<View>(pillId)
        val bar  = findViewById<View>(barId)
        val pillHeightPx = resources.getDimensionPixelSize(R.dimen.dpad_size)
        val dragThreshold = 10 * resources.displayMetrics.density
        if (BuildConfig.DEBUG) demoDrags[pillId] = { from, to, ms ->
            val label = (pill.parent as? android.view.ViewGroup)?.getChildAt(0) as? TextView
            ValueAnimator.ofInt(from, to).apply {
                duration = ms
                interpolator = android.view.animation.DecelerateInterpolator(1.8f)
                addUpdateListener { a ->
                    val level = a.animatedValue as Int
                    bar.layoutParams = bar.layoutParams.also { it.height = (pillHeightPx * level / 100f).toInt() }
                    bar.requestLayout()
                    label?.text = level.toString()
                    onDragMove?.invoke(level)
                }
                addListener(object : android.animation.AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: android.animation.Animator) { onDragEnd(to); onActionUp?.invoke() }
                })
                start()
            }
        }
        var startY = 0f
        var isDragging = false
        // A swipe with swiping off is neither a drag nor a tap, so lifting the finger must not
        // fall through to the half-pill tap.
        var swipeIgnored = false
        var lastHapticLevel = -1

        val repeatHandler = Handler(Looper.getMainLooper())
        var repeatIsUp = true
        var holdRepeating = false
        val repeatRunnable = object : Runnable {
            override fun run() {
                if (!isDragging && !swipeIgnored) {
                    holdRepeating = true
                    if (repeatIsUp) onTapUp() else onTapDown()
                    pill.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    repeatHandler.postDelayed(this, 140L)
                }
            }
        }

        // Half-height highlight overlays — clipped to pill shape via clipToOutline on the FrameLayout
        val hlColor = highlightColor()
        val halfH = pillHeightPx / 2
        val pillFrame = pill as? android.widget.FrameLayout
        pill.findViewWithTag<View?>("pill_hl_top")?.let { pillFrame?.removeView(it) }
        pill.findViewWithTag<View?>("pill_hl_bot")?.let { pillFrame?.removeView(it) }
        val topHl = View(this).apply {
            tag = "pill_hl_top"; isClickable = false; isFocusable = false
            visibility = View.INVISIBLE; setBackgroundColor(hlColor)
        }
        val botHl = View(this).apply {
            tag = "pill_hl_bot"; isClickable = false; isFocusable = false
            visibility = View.INVISIBLE; setBackgroundColor(hlColor)
        }
        pillFrame?.addView(topHl, android.widget.FrameLayout.LayoutParams(
            android.widget.FrameLayout.LayoutParams.MATCH_PARENT, halfH
        ).apply { gravity = android.view.Gravity.TOP })
        pillFrame?.addView(botHl, android.widget.FrameLayout.LayoutParams(
            android.widget.FrameLayout.LayoutParams.MATCH_PARENT, halfH
        ).apply { gravity = android.view.Gravity.BOTTOM })

        val cancelPillHold = {
            topHl.visibility = View.INVISIBLE; botHl.visibility = View.INVISIBLE
            pill.parent?.requestDisallowInterceptTouchEvent(false)
            repeatHandler.removeCallbacks(repeatRunnable)
            activeHoldReleases.remove(pill)
            holdRepeating = false
        }

        pill.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startY = event.y
                    isDragging = false
                    swipeIgnored = false
                    holdRepeating = false
                    lastHapticLevel = -1
                    repeatIsUp = event.y < pillHeightPx / 2f
                    v.parent?.requestDisallowInterceptTouchEvent(true)
                    if (repeatIsUp) { topHl.visibility = View.VISIBLE; botHl.visibility = View.INVISIBLE }
                    else { topHl.visibility = View.INVISIBLE; botHl.visibility = View.VISIBLE }
                    activeHoldReleases[v] = cancelPillHold
                    if (!sliderEnabled()) {
                        if (repeatIsUp) onTapUp() else onTapDown()
                    }
                    repeatHandler.postDelayed(repeatRunnable, 400L)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (sliderEnabled()) {
                        if (!isDragging && !swipeIgnored && abs(event.y - startY) > dragThreshold) {
                            topHl.visibility = View.INVISIBLE; botHl.visibility = View.INVISIBLE
                            repeatHandler.removeCallbacks(repeatRunnable)
                            holdRepeating = false
                            if (swipeEnabled()) isDragging = true else swipeIgnored = true
                        }
                        if (isDragging) {
                            val level = ((1f - event.y / pillHeightPx) * 100).toInt().coerceIn(0, 100)
                            val targetHeight = (pillHeightPx * level / 100f).toInt()
                            bar.layoutParams = bar.layoutParams.also { it.height = targetHeight }
                            bar.requestLayout()
                            onDragMove?.invoke(level)
                            val parent = pill.parent as? android.view.ViewGroup
                            (parent?.getChildAt(0) as? TextView)?.text = level.toString()
                            if (lastHapticLevel == -1 || abs(level - lastHapticLevel) >= 3) {
                                v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                lastHapticLevel = level
                            }
                        }
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    val didHoldRepeat = holdRepeating
                    cancelPillHold()
                    v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    if (sliderEnabled()) {
                        if (isDragging) {
                            val level = ((1f - event.y / pillHeightPx) * 100).toInt().coerceIn(0, 100)
                            onDragEnd(level)
                        } else if (!swipeIgnored && !didHoldRepeat) {
                            if (event.y < pillHeightPx / 2f) onTapUp() else onTapDown()
                        }
                    }
                    onActionUp?.invoke()
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    cancelPillHold()
                    true
                }
                else -> false
            }
        }
    }

    private val volumeRefreshRunnable = Runnable {
        AppExecutors.io {
            val state = client.getVolume()
            if (state != null) runOnUiThread { setVolumeState(state.volume, state.muted) }
        }
    }

    private fun scheduleVolumeRefresh() {
        statusHandler.removeCallbacks(volumeRefreshRunnable)
        statusHandler.postDelayed(volumeRefreshRunnable, 200)
    }

    private fun applyMuteUi(muted: Boolean) {
        currentMuted = muted
        val muteKey = when {
            shieldMode -> "shield_last_muted_${shieldClient.deviceIp}"
            samsungMode -> "samsung_last_muted_${samsungClient.tvIp}"
            else -> "last_muted"
        }
        appPrefs.edit().putBoolean(muteKey, muted).apply()
        findViewById<View>(R.id.volume_bar)?.backgroundTintList = ColorStateList.valueOf(
            if (muted) 0x66888888.toInt() else 0x664FC3F7.toInt()
        )
        val muteBtn = findViewById<android.widget.ImageButton>(R.id.btn_mute)
        val theme = ThemeManager.getActiveTheme(this)
        if (muted) {
            muteBtn?.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL; setColor(theme.btnAccentBg)
            }
            muteBtn?.imageTintList = ColorStateList.valueOf(theme.btnAccentText)
        } else {
            muteBtn?.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL; setColor(theme.circleBtnBg)
            }
            muteBtn?.imageTintList = ColorStateList.valueOf(theme.circleBtnIconTint)
        }
    }

    private fun setVolumeState(level: Int, muted: Boolean) {
        currentVolume = level
        appPrefs.edit().putInt("last_volume", level).apply()
        findViewById<TextView>(R.id.volume_label)?.text = level.toString()
        val bar = findViewById<View>(R.id.volume_bar) ?: return
        val pillHeightPx = resources.getDimensionPixelSize(R.dimen.dpad_size)
        val targetHeight = (pillHeightPx * level / 100f).toInt()
        bar.layoutParams = bar.layoutParams.also { it.height = targetHeight }
        bar.requestLayout()
        applyMuteUi(muted)
    }

    private val brightnessRefreshRunnable = Runnable {
        AppExecutors.io {
            val level = client.getBrightness()
            if (level != null) runOnUiThread { setBrightnessBar(level) }
        }
    }

    private fun scheduleBrightnessRefresh() {
        statusHandler.removeCallbacks(brightnessRefreshRunnable)
        statusHandler.postDelayed(brightnessRefreshRunnable, 200)
    }

    private fun setBrightnessBar(level: Int) {
        currentBrightness = level
        appPrefs.edit().putInt("last_brightness", level).apply()
        if (RightPill.get(appPrefs) == RightPill.CHANNEL) return
        findViewById<TextView>(R.id.brightness_label)?.text = level.toString()
        val bar = findViewById<View>(R.id.brightness_bar) ?: return
        val pillHeightPx = resources.getDimensionPixelSize(R.dimen.dpad_size)
        val targetHeight = (pillHeightPx * level / 100f).toInt()
        bar.layoutParams = bar.layoutParams.also { it.height = targetHeight }
        bar.requestLayout()
    }

    private fun setScreenOffButton(isOff: Boolean) {
        currentScreenOff = isOff
        val btn = findViewById<android.widget.ImageButton>(R.id.btn_screen_off) ?: return
        val theme = ThemeManager.getActiveTheme(this)
        if (isOff) {
            btn.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL; setColor(theme.btnAccentBg)
            }
            btn.imageTintList = ColorStateList.valueOf(theme.btnAccentText)
        } else {
            btn.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL; setColor(theme.circleBtnBg)
            }
            btn.imageTintList = ColorStateList.valueOf(theme.circleBtnIconTint)
        }
    }

    private fun autoDiscover() {
        if (discovering) return
        discovering = true
        AppExecutors.io {
            val found = TvDiscovery.discover(this)
            runOnUiThread {
                discovering = false
                if (found.isNotEmpty()) {
                    client.saveTvIp(found[0])
                    startWatching()
                } else {
                    setStatus(TvStatus.DISCONNECTED)
                }
            }
        }
    }

    internal fun refreshShortcuts() {
        val outer = findViewById<LinearLayout>(R.id.shortcuts_row)
        val activeId = TvStore.activeId(appPrefs) ?: "_default"
        val baseSig = ThemeManager.getActiveBaseThemeSignature(this)
        val style = getShortcutStyle(appPrefs)
        val rawShortcuts = when {
            pcCouchMode -> if (wifiPcMode) appPrefs.getString("wifi_pc_shortcuts_$activeId", "") else ""
            else -> appPrefs.getString(TvStore.shortcutsKey(appPrefs), null) ?: "_defaults"
        }
        val contentSig = "$baseSig|$style|$pcCouchMode|$shieldMode|$samsungMode|$rawShortcuts"

        // Hide any other device's cached shortcut container without destroying its views
        for (i in 0 until outer.childCount) {
            outer.getChildAt(i).visibility = View.GONE
        }
        cachedShortcutGroups[activeId]?.let { (sig, cachedView) ->
            if (sig == contentSig) {
                cachedView.visibility = View.VISIBLE
                if (!pendingShortcutIcons[activeId].isNullOrEmpty()) {
                    val targetPx = ((if (pcCouchMode) 38 else 44) * resources.displayMetrics.density).toInt().coerceAtLeast(84)
                    loadMissingShortcutIcons(
                        deviceId = activeId,
                        targetPx = targetPx,
                        isCouch = pcCouchMode,
                        isShield = shieldMode,
                        isSamsung = samsungMode,
                        fallbackBg = ThemeManager.getActiveTheme(this).circleBtnBg,
                    )
                }
                return
            }
            outer.removeView(cachedView)
            cachedShortcutGroups.remove(activeId)
            pendingShortcutIcons.remove(activeId)
        }

        val shortcuts = when {
            pcCouchMode -> if (wifiPcMode) wifiPc.loadShortcuts() else emptyList()
            shieldMode -> {
                val saved = shieldClient.loadShortcuts()
                ShieldAdbClient.seedAppColors(appPrefs, saved)
                saved
            }
            samsungMode -> samsungClient.loadShortcuts()
            else -> client.loadShortcuts()
        }
        if (shortcuts.isEmpty()) return

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
        }
        outer.addView(container)
        cachedShortcutGroups[activeId] = contentSig to container

        val density = resources.displayMetrics.density
        val theme = ThemeManager.getActiveTheme(this)
        val useIcons = style == STYLE_ICONS

        fun launchShortcut(app: WebOsClient.TvApp) {
            if (pcCouchMode) {
                if (!wifiPc.isConnected()) {
                    Toast.makeText(this, "PC not connected over Wi-Fi", Toast.LENGTH_SHORT).show()
                } else {
                    maybeAutoSwitchLinkedTvOnInput()
                    wifiPc.launchApp(app.id)
                }
                return
            }
            if (shieldMode) {
                if (!androidTvMode && !app.id.contains("://") && !shieldClient.isServicePaired()) {
                    promptShieldMousePairing { sendCommand { shieldClient.launchApp(app.id) } }
                } else {
                    sendCommand { shieldClient.launchApp(app.id) }
                }
                return
            }
            if (samsungMode) {
                AppExecutors.io {
                    if (!tvConnected) {
                        samsungClient.sendWakeOnLan()
                        Thread.sleep(2500)
                    }
                    samsungClient.launchApp(app.id)
                }
                return
            }
            val gen = ++wakeHomeGen
            AppExecutors.io {
                if (tvIsOn()) client.launchApp(app.id) else wakeTv(gen) { client.launchApp(app.id) }
            }
        }

        if (useIcons) {
            val iconSize = ((if (pcCouchMode) 38 else 44) * density).toInt()
            val itemWidth = ((if (pcCouchMode) 64 else 68) * density).toInt()
            val gap = (8 * density).toInt()
            val rowGap = (8 * density).toInt()
            // PC Couch Mode stays strictly one compact horizontal row (scrollable if >4 apps)
            val perRow = when {
                pcCouchMode -> shortcuts.size.coerceAtLeast(1)
                shortcuts.size <= 4 -> shortcuts.size
                else -> (shortcuts.size + 1) / 2
            }
            val chunks = shortcuts.chunked(perRow.coerceAtLeast(1))
            val missing = ArrayList<Pair<WebOsClient.TvApp, android.widget.ImageView>>()

            chunks.forEachIndexed { rowIndex, chunk ->
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = android.view.Gravity.CENTER
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
                    ).also { if (rowIndex > 0) it.topMargin = rowGap }
                }

                chunk.forEachIndexed { colIndex, app ->
                    val pillColor = client.loadCachedColor(app.id) ?: theme.circleBtnBg
                    val iv = android.widget.ImageView(this).apply {
                        scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    }

                    val cached = if (pcCouchMode) wifiPc.loadCachedAppIconMemoryOnly(app.id) else client.loadCachedIconMemoryOnly(app.id)
                    if (cached != null) {
                        iv.setImageBitmap(
                            if (pcCouchMode) IconRenderer.toPcShortcutCircle(cached, pillColor, iconSize.coerceAtLeast(84), cacheKey = app.id)
                            else IconRenderer.toCircle(cached, cacheKey = app.id)
                        )
                    } else {
                        iv.setImageBitmap(IconRenderer.makeLetterCircle(app.title, pillColor, iconSize.coerceAtLeast(84)))
                        missing.add(app to iv)
                    }

                    val label = TextView(this).apply {
                        text = app.title
                        textSize = 10.5f
                        setTextColor(theme.secondaryText)
                        gravity = android.view.Gravity.CENTER
                        maxLines = 1
                        ellipsize = android.text.TextUtils.TruncateAt.END
                        setPadding((2 * density).toInt(), 0, (2 * density).toInt(), 0)
                        layoutParams = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT,
                        ).also { it.topMargin = (3 * density).toInt() }
                    }

                    val itemCol = LinearLayout(this).apply {
                        orientation = LinearLayout.VERTICAL
                        gravity = android.view.Gravity.CENTER_HORIZONTAL
                        contentDescription = app.title
                        isClickable = true
                        isFocusable = true
                        setPadding(0, (2 * density).toInt(), 0, (2 * density).toInt())
                        setRipple(this, rippleColor(theme), 12f)
                        setOnTouchListener { v, event ->
                            when (event.action) {
                                MotionEvent.ACTION_DOWN -> v.animate().scaleX(0.92f).scaleY(0.92f).setDuration(70).start()
                                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> v.animate().scaleX(1f).scaleY(1f).setDuration(150).start()
                            }
                            false
                        }
                        setOnClickListener {
                            it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                            launchShortcut(app)
                        }
                        addView(iv, LinearLayout.LayoutParams(iconSize, iconSize))
                        addView(label)
                    }

                    val params = LinearLayout.LayoutParams(itemWidth, LinearLayout.LayoutParams.WRAP_CONTENT)
                    if (colIndex > 0) params.marginStart = gap
                    row.addView(itemCol, params)
                }

                if (pcCouchMode) {
                    val hScroll = android.widget.HorizontalScrollView(this).apply {
                        isHorizontalScrollBarEnabled = false
                        isFillViewport = true
                        overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
                        layoutParams = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT,
                        )
                    }
                    hScroll.addView(row, android.widget.FrameLayout.LayoutParams(
                        android.widget.FrameLayout.LayoutParams.WRAP_CONTENT,
                        android.widget.FrameLayout.LayoutParams.WRAP_CONTENT,
                    ))
                    container.addView(hScroll)
                } else {
                    container.addView(row)
                }
            }

            if (missing.isNotEmpty()) {
                pendingShortcutIcons[activeId] = missing
                loadMissingShortcutIcons(
                    deviceId = activeId,
                    targetPx = iconSize.coerceAtLeast(84),
                    isCouch = pcCouchMode,
                    isShield = shieldMode,
                    isSamsung = samsungMode,
                    fallbackBg = theme.circleBtnBg,
                )
            } else {
                pendingShortcutIcons.remove(activeId)
            }
            return
        }

        val gap = (8 * density).toInt()
        val rowHeight = ((if (pcCouchMode) 42 else 52) * density).toInt()

        // PC Couch Mode stays strictly one compact horizontal row (scrollable when many apps are pinned)
        val perRow = when {
            pcCouchMode -> shortcuts.size.coerceAtLeast(1)
            shortcuts.size <= 2 -> shortcuts.size
            else -> (shortcuts.size + 1) / 2
        }
        val chunks = shortcuts.chunked(perRow.coerceAtLeast(1))

        chunks.forEachIndexed { rowIndex, chunk ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = if (pcCouchMode) android.view.Gravity.CENTER else android.view.Gravity.START
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, rowHeight
                ).also { if (rowIndex > 0) it.topMargin = gap }
            }

            chunk.forEachIndexed { colIndex, app ->
                val pillColor = client.loadCachedColor(app.id) ?: theme.circleBtnBg
                val pillBg = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = (if (pcCouchMode) 12 else 16) * density
                    setColor(pillColor)
                }

                val item = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = android.view.Gravity.CENTER
                    background = pillBg
                    isClickable = true
                    isFocusable = true
                    if (pcCouchMode) {
                        val padH = (12 * density).toInt()
                        setPadding(padH, 0, padH, 0)
                    }
                    setRipple(this, rippleColor(theme), if (pcCouchMode) 12f else 16f)
                    setOnTouchListener { v, event ->
                        when (event.action) {
                            MotionEvent.ACTION_DOWN -> v.animate().scaleX(0.95f).scaleY(0.95f).setDuration(70).start()
                            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> v.animate().scaleX(1f).scaleY(1f).setDuration(150).start()
                        }
                        false
                    }
                    setOnClickListener {
                        it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                        launchShortcut(app)
                    }
                }

                val label = TextView(this).apply {
                    text = app.title
                    textSize = if (pcCouchMode || perRow >= 3) 12.5f else 14f
                    setTextColor(0xFFFFFFFF.toInt())
                    setTypeface(null, android.graphics.Typeface.BOLD)
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                }
                item.addView(label)

                val params = if (pcCouchMode) {
                    LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, rowHeight)
                } else {
                    LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)
                }
                if (colIndex > 0) params.marginStart = gap
                row.addView(item, params)
            }

            if (pcCouchMode) {
                val hScroll = android.widget.HorizontalScrollView(this).apply {
                    isHorizontalScrollBarEnabled = false
                    isFillViewport = true
                    overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        rowHeight,
                    )
                }
                hScroll.addView(row, android.widget.FrameLayout.LayoutParams(
                    android.widget.FrameLayout.LayoutParams.WRAP_CONTENT,
                    rowHeight,
                ))
                container.addView(hScroll)
            } else {
                container.addView(row)
            }
        }
    }

    private fun loadMissingShortcutIcons(
        deviceId: String,
        targetPx: Int,
        isCouch: Boolean,
        isShield: Boolean,
        isSamsung: Boolean,
        fallbackBg: Int,
    ) {
        val snapshot = pendingShortcutIcons[deviceId]?.toList() ?: return
        if (snapshot.isEmpty()) return
        if (!shortcutIconLoadInFlight.add(deviceId)) return

        AppExecutors.io {
            try {
                if (isCouch) {
                    snapshot.forEach { pair ->
                        val (app, iv) = pair
                        val bmp = wifiPc.loadCachedAppIcon(app.id) ?: wifiPc.fetchAppIcon(app.id) ?: return@forEach
                        val circle = IconRenderer.toPcShortcutCircle(bmp, fallbackBg, targetPx, cacheKey = app.id)
                        runOnUiThread {
                            if (!isFinishing) {
                                iv.setImageBitmap(circle)
                                pendingShortcutIcons[deviceId]?.remove(pair)
                            }
                        }
                    }
                    return@io
                }
                // 1. Decode any disk-cached icons off the UI thread first before hitting the network
                val stillMissing = ArrayList<Pair<WebOsClient.TvApp, android.widget.ImageView>>()
                snapshot.forEach { pair ->
                    val (app, iv) = pair
                    val diskBmp = client.loadCachedIcon(app.id)
                    if (diskBmp != null) {
                        val circle = IconRenderer.toCircle(diskBmp, cacheKey = app.id)
                        runOnUiThread {
                            if (!isFinishing) {
                                iv.setImageBitmap(circle)
                                pendingShortcutIcons[deviceId]?.remove(pair)
                            }
                        }
                    } else {
                        stillMissing.add(pair)
                    }
                }
                if (stillMissing.isEmpty() || isSamsung) return@io

                // 2. Try saved iconUrl first; if missing or stale (e.g. TV IP changed or backup restored),
                //    refresh launch points from the TV once and retry with the fresh URL.
                var freshTvIconUrls: Map<String, String?>? = null
                fun lookupFreshTvUrl(appId: String): String? {
                    if (freshTvIconUrls == null) {
                        val (allTvApps, _) = client.listApps()
                        freshTvIconUrls = allTvApps.associate { it.id to it.iconUrl }
                    }
                    return freshTvIconUrls?.get(appId)
                }

                stillMissing.forEach { pair ->
                    val (app, iv) = pair
                    var bmp = app.iconUrl?.takeIf { it.isNotBlank() }?.let { client.cacheIcon(app.id, it) }
                    if (bmp == null) {
                        val freshUrl = if (isShield) {
                            PlayStoreMetadata.fetch(app.id)?.iconUrl
                        } else {
                            lookupFreshTvUrl(app.id)
                        }
                        if (!freshUrl.isNullOrBlank() && freshUrl != app.iconUrl) {
                            bmp = client.cacheIcon(app.id, freshUrl)
                        }
                    }
                    if (bmp != null) {
                        val circle = IconRenderer.toCircle(bmp, cacheKey = app.id)
                        runOnUiThread {
                            if (!isFinishing) {
                                iv.setImageBitmap(circle)
                                pendingShortcutIcons[deviceId]?.remove(pair)
                            }
                        }
                    }
                }
            } finally {
                shortcutIconLoadInFlight.remove(deviceId)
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
                if (!samsungMode) currentVolume?.let { setVolumeState((it + 1).coerceIn(0, 100), currentMuted) }
                sendKeyCommand {
                    when {
                        shieldMode -> shieldClient.volumeUp()
                        samsungMode -> sendSamsungKeyResult(SamsungProto.KEY_VOLUP)
                        else -> client.volumeUp()
                    }
                }
                if (!shieldMode && !samsungMode) scheduleVolumeRefresh()
                true
            }
            KeyEvent.KEYCODE_VOLUME_DOWN -> {
                if (!samsungMode) currentVolume?.let { setVolumeState((it - 1).coerceIn(0, 100), currentMuted) }
                sendKeyCommand {
                    when {
                        shieldMode -> shieldClient.volumeDown()
                        samsungMode -> sendSamsungKeyResult(SamsungProto.KEY_VOLDOWN)
                        else -> client.volumeDown()
                    }
                }
                if (!shieldMode && !samsungMode) scheduleVolumeRefresh()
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

    private fun ensureNumpadInflated() {
        if (findViewById<View>(R.id.numpad_scroll) != null) return
        val root = findViewById<android.view.ViewStub>(R.id.stub_numpad)?.inflate() ?: return
        root.findViewById<View>(R.id.btn_numpad_close).setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            setNumpadMode(false)
        }
        listOf(
            R.id.btn_num_0, R.id.btn_num_1, R.id.btn_num_2, R.id.btn_num_3,
            R.id.btn_num_4, R.id.btn_num_5, R.id.btn_num_6, R.id.btn_num_7,
            R.id.btn_num_8, R.id.btn_num_9,
        ).forEachIndexed { digit, id ->
            setShieldHoldButton(
                root.findViewById(id),
                ShieldProto.KEYCODE_0 + digit,
                onBeforeDown = { echoReadout("$digit") },
            ) {
                echoReadout("$digit")
                sendKeyCommand {
                    if (samsungMode) sendSamsungKeyResult("KEY_$digit")
                    else client.pressKey("$digit")
                }
            }
        }
        root.findViewById<View>(R.id.btn_num_list).setOnClickListener {
            sendKeyCommand {
                when {
                    shieldMode -> shieldClient.sendKey(ShieldProto.KEYCODE_MENU)
                    samsungMode -> sendSamsungKeyResult(SamsungProto.KEY_CH_LIST)
                    else -> client.pressKey("LIST")
                }
            }
        }
        root.findViewById<View>(R.id.btn_num_dash).setOnClickListener {
            echoReadout("–")
            sendKeyCommand {
                when {
                    shieldMode -> shieldClient.sendKey(ShieldProto.KEYCODE_BACK)
                    samsungMode -> sendSamsungKeyResult(SamsungProto.KEY_MINUS)
                    else -> client.pressKey("DASH")
                }
            }
        }
        setShieldHoldButton(root.findViewById(R.id.btn_np_ch_up), ShieldProto.KEYCODE_CHANNEL_UP) {
            sendKeyCommand { if (samsungMode) sendSamsungKeyResult(SamsungProto.KEY_CHUP) else client.channelUp() }
        }
        setShieldHoldButton(root.findViewById(R.id.btn_np_ch_down), ShieldProto.KEYCODE_CHANNEL_DOWN) {
            sendKeyCommand { if (samsungMode) sendSamsungKeyResult(SamsungProto.KEY_CHDOWN) else client.channelDown() }
        }
        setShieldHoldButton(root.findViewById(R.id.btn_np_guide), ShieldProto.KEYCODE_GUIDE) {
            sendKeyCommand { if (samsungMode) sendSamsungKeyResult(SamsungProto.KEY_GUIDE) else client.pressKey("GUIDE") }
        }
        setShieldHoldButton(root.findViewById(R.id.btn_np_info), ShieldProto.KEYCODE_INFO) {
            sendKeyCommand { if (samsungMode) sendSamsungKeyResult(SamsungProto.KEY_INFO) else client.pressKey("INFO") }
        }
        setShieldHoldButton(root.findViewById(R.id.btn_np_cc), ShieldProto.KEYCODE_CAPTIONS) {
            sendKeyCommand { if (samsungMode) sendSamsungKeyResult(SamsungProto.KEY_CAPTION) else client.pressKey("CC") }
        }
        root.findViewById<View>(R.id.btn_np_exit).setOnClickListener {
            sendKeyCommand {
                when {
                    shieldMode -> shieldClient.pressBack()
                    samsungMode -> sendSamsungKeyResult(SamsungProto.KEY_EXIT)
                    else -> client.pressKey("EXIT")
                }
            }
        }
        setShieldHoldButton(root.findViewById(R.id.btn_np_enter), ShieldProto.KEYCODE_DPAD_CENTER) {
            sendKeyCommand { if (samsungMode) sendSamsungKeyResult(SamsungProto.KEY_ENTER) else client.pressEnter() }
        }
        root.findViewById<View>(R.id.btn_np_tv).setOnClickListener {
            sendCommand {
                when {
                    shieldMode -> shieldClient.sendKey(ShieldProto.KEYCODE_TV)
                    samsungMode -> sendSamsungKeyResult(SamsungProto.KEY_TV)
                    else -> client.launchApp("com.webos.app.livetv")
                }
            }
        }
        applyTheme()
        applyPressAnimations(root)
    }

    private fun setNumpadMode(open: Boolean) {
        if (open) ensureNumpadInflated()
        numpadOpen = open
        findViewById<View>(R.id.numpad_scroll)?.visibility = if (open) View.VISIBLE else View.GONE
        findViewById<View>(R.id.main_scroll).visibility   = if (open) View.GONE else View.VISIBLE
    }

    // Ghost readout: echo typed digits like the TV's own channel display, then fade out
    private val readoutHandler = Handler(Looper.getMainLooper())

    private fun echoReadout(s: String) {
        val tv = findViewById<TextView>(R.id.tv_np_readout) ?: return
        readoutHandler.removeCallbacksAndMessages(null)
        tv.animate().cancel()
        tv.alpha = 1f
        val current = if (tv.text.length >= 4) "" else tv.text.toString()
        tv.text = current + s
        readoutHandler.postDelayed({
            tv.animate().alpha(0f).setDuration(600).withEndAction {
                tv.text = ""
                tv.alpha = 1f
            }.start()
        }, 2000)
    }

    private fun setShieldHoldButton(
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

    private fun setDualPressButton(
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

    private fun sendShieldKeyRelease(keyCode: Int) {
        keyExecutor.execute {
            shieldClient.sendKey(keyCode, ShieldProto.DIR_END_LONG)
        }
    }

    internal fun sendCommand(block: () -> WebOsClient.Result) = runCommand(block) { Thread(it).start() }

    internal fun sendKeyCommand(block: () -> WebOsClient.Result) = sendKeyCommand(haptic = true, block = block)

    internal fun sendKeyCommand(haptic: Boolean, block: () -> WebOsClient.Result) {
        keyBacklog.incrementAndGet()
        val queuedAt = keyGate.now()
        runCommand({ try { runKey(queuedAt, block) } finally { keyBacklog.decrementAndGet() } }, haptic = haptic) { keyExecutor.execute(it) }
    }

    // A null result is a press skipped behind a failed one, which already toasted
    private fun runCommand(block: () -> WebOsClient.Result?, haptic: Boolean = true, launch: (Runnable) -> Unit) {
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
