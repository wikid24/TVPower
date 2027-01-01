package com.nic.lgpower.ui.quickpad

import com.nic.lgpower.ui.toStringRes
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.doAfterTextChanged
import com.nic.lgpower.R
import com.nic.lgpower.ui.gestures.AirMouseEngine
import com.nic.lgpower.core.AppExecutors
import com.nic.lgpower.core.AppPrefs
import com.nic.lgpower.core.DemoMode
import com.nic.lgpower.core.DeviceCapabilities
import com.nic.lgpower.core.HeadlessIdleReaper
import com.nic.lgpower.core.RemotePrefs
import com.nic.lgpower.core.TvStore
import com.nic.lgpower.core.network.HomeNetworkDetector
import com.nic.lgpower.devices.RemoteDriver
import com.nic.lgpower.devices.RemoteDriverRegistry
import com.nic.lgpower.devices.common.TvHdmiLink
import com.nic.lgpower.devices.androidtv.ShieldClient
import com.nic.lgpower.devices.androidtv.ShieldMouseClient
import com.nic.lgpower.devices.pc.BluetoothHidClient
import com.nic.lgpower.devices.pc.HidProtocol
import com.nic.lgpower.devices.pc.PcInputSink
import com.nic.lgpower.devices.pc.PcShortcutStore
import com.nic.lgpower.devices.pc.WifiPcClient
import com.nic.lgpower.devices.pc.WifiPcProto
import com.nic.lgpower.devices.webos.WebOsClient
import com.nic.lgpower.quickaccess.QuickAccessPrefs
import com.nic.lgpower.quickaccess.QuickActionExecutor
import com.nic.lgpower.ui.gestures.AirMouseController
import com.nic.lgpower.ui.gestures.PcTouchpadGesture
import com.nic.lgpower.ui.gestures.LgTouchpadGesture
import com.nic.lgpower.ui.gestures.ShieldTouchpadGesture
import com.nic.lgpower.ui.gestures.SwipePadGesture
import com.nic.lgpower.ui.main.MainActivity
import com.nic.lgpower.ui.main.showAirMouseOptionsSheet
import com.nic.lgpower.ui.pc.showWifiPcPairDialog
import com.nic.lgpower.ui.theme.ColorUtil
import com.nic.lgpower.ui.theme.IconRenderer
import com.nic.lgpower.ui.theme.ThemeConfig
import com.nic.lgpower.ui.theme.ThemeManager
import com.nic.lgpower.ui.views.AirMouseScrollWheelView
import com.nic.lgpower.ui.views.PcKeyEditText
import com.nic.lgpower.ui.views.UiKit
import com.nic.lgpower.ui.views.WrapLayout
import com.nic.lgpower.ui.views.attachViewDragToDismiss
import com.nic.lgpower.ui.views.showPickerSheet
import com.nic.lgpower.ui.widgets.WidgetConnectionStatus
import org.json.JSONArray

/**
 * Lightweight floating bottom-sheet overlay launched directly from Home-Screen Widgets
 * and the Lock Screen Remote — without loading full [MainActivity].
 *
 * Adapts available tabs automatically via [DeviceCapabilities]:
 * - **PC:** `Trackpad`, `Keyboard` (direct typing + quick keys), `Keys` (saved PC shortcuts),
 *   and `Apps` (pinned PC Apps & Steam Games on Wi-Fi PC).
 * - **TVs / Streamers:** `Touchpad` (LG/Shield), `Swipe Pad`, `D-Pad`, and `Apps` (saved app shortcuts).
 */
class QuickPadActivity : ComponentActivity() {

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(com.nic.lgpower.core.AppLocaleManager.wrapContext(newBase))
    }

    internal enum class PadMode(@param:androidx.annotation.StringRes val labelRes: Int) {
        TOUCHPAD(R.string.setup_quick_trackpad),
        SWIPE(R.string.remote_swipe_pad),
        DPAD(R.string.remote_dpad_title),
        KEYBOARD(R.string.remote_keyboard),
        SHORTCUTS(R.string.action_keys_short),
        APPS(R.string.action_apps_short),
        INPUTS(R.string.remote_input),
    }

    internal val prefs by lazy { AppPrefs.get(this) }
    internal lateinit var targetDevice: TvStore.Tv
    internal lateinit var caps: DeviceCapabilities
    internal lateinit var availableModes: List<PadMode>
    internal var activeMode: PadMode = PadMode.DPAD

    private lateinit var modeTabsRow: LinearLayout
    internal lateinit var padHost: FrameLayout
    internal lateinit var mouseBtnRow: LinearLayout
    private var adaptivePadHeightPx: Int = 0
    private var pcTouchpad: PcTouchpadGesture? = null
    private var statusBadge: TextView? = null
    private var statusDot: View? = null
    internal var activeKeyboardInput: PcKeyEditText? = null
    private var btStateCallback: ((BluetoothHidClient.State) -> Unit)? = null
    private var wifiStateCallback: ((WifiPcClient.State) -> Unit)? = null
    private var shieldMouseCallback: ((Boolean) -> Unit)? = null
    private var shieldMousePairingCallback: ((String, String?) -> Unit)? = null
    private var shieldMouseImeShowCallback: ((String, String) -> Unit)? = null
    private var shieldStatusCallback: ((ShieldClient.Status) -> Unit)? = null
    private var shieldImeShowCallback: ((String, String) -> Unit)? = null
    @Volatile private var listenerGen: Int = 0
    private var lastAutoOpenedShieldImeKey: String? = null
    private var lgClientCache: Pair<String, WebOsClient>? = null
    private var shieldClientCache: Pair<String, ShieldClient>? = null
    private var airMouseHostInitialized = false
    private val airMouseHost: com.nic.lgpower.ui.gestures.AirMouseSessionHost by lazy {
        airMouseHostInitialized = true
        com.nic.lgpower.ui.gestures.AirMouseSessionHost(
            activity = this,
            isTranslucent = true,
            onMove = { dx, dy -> dispatchQuickPadAirMouseMove(dx, dy) },
            onStateChanged = { onAirMouseUiRefresh?.invoke() },
        )
    }
    private val airMouseSupported: Boolean by lazy {
        val sm = applicationContext.getSystemService(SENSOR_SERVICE) as? android.hardware.SensorManager
        sm?.getDefaultSensor(android.hardware.Sensor.TYPE_GYROSCOPE) != null
    }
    private var activeScrollLeft: AirMouseScrollWheelView? = null
    private var activeScrollRight: AirMouseScrollWheelView? = null
    private var onAirMouseUiRefresh: (() -> Unit)? = null
    private var quickPadImeVisible: Boolean = false
    private var isActivityStarted: Boolean = false

    private fun lgWebOsClientFor(dev: TvStore.Tv): WebOsClient {
        val cached = lgClientCache
        if (cached != null && cached.first == dev.id) return cached.second
        val isActive = dev.id == TvStore.activeId(prefs)
        val created = if (isActive) WebOsClient(this) else WebOsClient(this, pinnedTarget = dev)
        lgClientCache = dev.id to created
        return created
    }

    internal fun shieldClientFor(dev: TvStore.Tv): ShieldClient {
        val cached = shieldClientCache
        if (cached != null && cached.first == dev.id) return cached.second
        val isActive = dev.id == TvStore.activeId(prefs)
        val created = if (isActive) ShieldClient(this) else ShieldClient(this, pinnedTarget = dev)
        shieldClientCache = dev.id to created
        return created
    }

    private fun isQuickPadAirMouseActive(): Boolean = airMouseHostInitialized && airMouseHost.isActive

    private fun stopQuickPadAirMouse() {
        activeScrollLeft?.cancelInteraction()
        activeScrollRight?.cancelInteraction()
        if (airMouseHostInitialized) {
            airMouseHost.stop()
        }
    }

    private fun quickPadAirMouseBaseGain(): Float =
        com.nic.lgpower.ui.gestures.PointerSinks.baseGainForType(targetDevice.type)

    private fun dispatchQuickPadAirMouseMove(dx: Int, dy: Int) {
        if (!::targetDevice.isInitialized || DemoMode.isDemoDevice(targetDevice)) return
        when {
            caps.isPc -> if (pcSink().isConnected()) pcSink().move(dx, dy)
            TvStore.isShield(targetDevice) -> {
                val mouse = ShieldMouseClient.getInstance(this)
                if (mouse.isReadyFor(targetDevice.ip)) {
                    maybeAutoSwitchLinkedTv()
                    mouse.move(dx, dy)
                }
            }
            TvStore.isLgTv(targetDevice) -> lgWebOsClientFor(targetDevice).pointerMove(dx, dy)
        }
    }

    private fun dispatchQuickPadScroll(delta: Int) {
        if (delta == 0 || !::targetDevice.isInitialized || DemoMode.isDemoDevice(targetDevice)) return
        when {
            caps.isPc -> {
                if (pcSink().isConnected()) {
                    maybeAutoSwitchLinkedTv()
                    pcSink().scroll(wheel = delta, pan = 0)
                }
            }
            TvStore.isShield(targetDevice) -> {
                val mouse = ShieldMouseClient.getInstance(this)
                if (mouse.isReadyFor(targetDevice.ip)) {
                    maybeAutoSwitchLinkedTv()
                    mouse.scroll(delta)
                }
            }
            TvStore.isLgTv(targetDevice) -> lgWebOsClientFor(targetDevice).pointerScroll(0, delta)
        }
    }

    private fun toggleQuickPadAirMouse(anchor: View) {
        anchor.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        if (isQuickPadAirMouseActive()) {
            airMouseHost.stop()
            return
        }
        if (!airMouseSupported || !caps.supportsAirMouse || !AirMouseEngine.isEnabled(prefs, targetDevice.id)) return
        if (!DemoMode.isDemoDevice(targetDevice)) {
            when {
                caps.isPc -> if (!pcSink().isConnected()) warmTargetConnection(forceReconnect = false)
                TvStore.isShield(targetDevice) -> {
                    val mouse = ShieldMouseClient.getInstance(this)
                    if (!mouse.isPaired(targetDevice.ip)) {
                        Toast.makeText(this, getString(R.string.quickpad_shield_pair_toast), Toast.LENGTH_SHORT).show()
                        return
                    }
                    mouse.connectIfPaired(targetDevice.ip)
                }
                TvStore.isLgTv(targetDevice) -> {
                    val webOs = lgWebOsClientFor(targetDevice)
                    AppExecutors.io { webOs.warmPointerSession() }
                }
            }
        }
        val sens = AirMouseEngine.getSensitivity(prefs, targetDevice.id)
        if (!airMouseHost.start(sens, quickPadAirMouseBaseGain())) {
            Toast.makeText(this, getString(R.string.air_mouse_unavailable), Toast.LENGTH_SHORT).show()
        }
    }

    private fun showQuickPadAirMouseSensitivityPicker(anchor: View) {
        anchor.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        val devId = targetDevice.id
        val showClickSize = caps.isPc || TvStore.isShield(targetDevice)
        showAirMouseOptionsSheet(
            prefs = prefs,
            deviceId = devId,
            showClickButtonSize = showClickSize,
            onSensitivitySelected = { v ->
                airMouseHost.setSensitivity(v)
                airMouseHost.setBaseGain(quickPadAirMouseBaseGain())
            },
            onClickSizeSelected = {
                onAirMouseUiRefresh?.invoke()
            },
        )
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Edge-to-edge ensures IME (soft keyboard) & system-bar insets are always delivered
        // reliably across Android 10-16 so the keyboard pushes the sheet up instead of covering it.
        WindowCompat.setDecorFitsSystemWindows(window, false)

        val configuredTargetId = intent.getStringExtra(EXTRA_TARGET_ID).orEmpty()
        val resolved = QuickAccessPrefs.resolveControllableDevice(prefs, configuredTargetId)
        if (resolved == null) {
            Toast.makeText(this, getString(R.string.quickpad_no_device), Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        targetDevice = resolved
        caps = DeviceCapabilities.forDevice(resolved)
        refreshAutoSwitchFlag()
        val savedApps = loadSavedAppsForTarget()

        availableModes = buildList {
            if (caps.supportsPointerTouchpad) add(PadMode.TOUCHPAD)
            if (caps.supportsSwipePad) add(PadMode.SWIPE)
            if (caps.supportsTvNav) add(PadMode.DPAD)
            if (caps.supportsKeyboard) add(PadMode.KEYBOARD)
            if (caps.isPc) add(PadMode.SHORTCUTS)
            if (caps.supportsAppShortcuts && savedApps.isNotEmpty()) {
                add(PadMode.APPS)
            }
            if (caps.supportsLiveInputPicker) {
                add(PadMode.INPUTS)
            }
        }.ifEmpty { listOf(PadMode.DPAD) }

        val requested = QuickAccessPrefs.PadStartMode.fromId(intent.getStringExtra(EXTRA_START_MODE))
        val restoredMode = savedInstanceState?.getString("quickpad_active_mode")?.let { name ->
            availableModes.firstOrNull { it.name == name }
        }
        activeMode = restoredMode ?: pickInitialMode(requested)

        buildUi()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("quickpad_active_mode", activeMode.name)
    }

    private var openingMainApp = false

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val configuredTargetId = intent.getStringExtra(EXTRA_TARGET_ID).orEmpty()
        val resolved = QuickAccessPrefs.resolveControllableDevice(prefs, configuredTargetId)
        if (resolved == null) {
            hideSoftKeyboard()
            finishAndRemoveTask()
            return
        }
        val requested = QuickAccessPrefs.PadStartMode.fromId(intent.getStringExtra(EXTRA_START_MODE))
        if (resolved.id != targetDevice.id || resolved.ip != targetDevice.ip || resolved.name != targetDevice.name) {
            hideSoftKeyboard()
            stopQuickPadAirMouse()
            pcTouchpad?.cancelActiveState()
            detachPcStateListeners()
            lgClientCache = null
            shieldClientCache = null
            targetDevice = resolved
            caps = DeviceCapabilities.forDevice(resolved)
            TvHdmiLink.notifyDeviceActivity(resolved.id)
            refreshAutoSwitchFlag()
            val savedApps = loadSavedAppsForTarget()
            availableModes = buildList {
                if (caps.supportsPointerTouchpad) add(PadMode.TOUCHPAD)
                if (caps.supportsSwipePad) add(PadMode.SWIPE)
                if (caps.supportsTvNav) add(PadMode.DPAD)
                if (caps.supportsKeyboard) add(PadMode.KEYBOARD)
                if (caps.isPc) add(PadMode.SHORTCUTS)
                if (caps.supportsAppShortcuts && savedApps.isNotEmpty()) {
                    add(PadMode.APPS)
                }
                if (caps.supportsLiveInputPicker) {
                    add(PadMode.INPUTS)
                }
            }.ifEmpty { listOf(PadMode.DPAD) }
            activeMode = pickInitialMode(requested)
            buildUi()
            if (isActivityStarted) {
                warmTargetConnection()
            }
            return
        }
        val desired = pickInitialMode(requested)
        if (desired != activeMode) {
            if (activeMode == PadMode.KEYBOARD) hideSoftKeyboard()
            if (activeMode == PadMode.TOUCHPAD) stopQuickPadAirMouse()
            activeMode = desired
            val theme = ThemeManager.getThemeForDevice(this, targetDevice)
            renderModeTabs(theme)
            renderPadSurface(theme)
        }
    }

    override fun onStart() {
        super.onStart()
        isActivityStarted = true
        openingMainApp = false
        if (::targetDevice.isInitialized) {
            val latest = TvStore.list(prefs).firstOrNull { it.id == targetDevice.id }
            if (latest == null) {
                finishAndRemoveTask()
                return
            }
            targetDevice = latest
            TvHdmiLink.notifyDeviceActivity(latest.id)
            refreshAutoSwitchFlag()
        }
        warmTargetConnection()
    }

    override fun onResume() {
        super.onResume()
        ViewCompat.getRootWindowInsets(window.decorView)?.let { rootInsets ->
            val ime = rootInsets.getInsets(WindowInsetsCompat.Type.ime())
            val imeVisible = rootInsets.isVisible(WindowInsetsCompat.Type.ime()) || ime.bottom > 0
            if (quickPadImeVisible != imeVisible) {
                quickPadImeVisible = imeVisible
                if (airMouseHostInitialized) {
                    airMouseHost.setKeyboardPaused(imeVisible)
                }
                onAirMouseUiRefresh?.invoke()
            }
        }
    }

    override fun dispatchTouchEvent(ev: android.view.MotionEvent): Boolean {
        if (ev.actionMasked == android.view.MotionEvent.ACTION_DOWN) {
            activeScrollLeft?.cancelInteraction()
            activeScrollRight?.cancelInteraction()
            if (isQuickPadAirMouseActive()) airMouseHost.clearClutch()
        }
        val handled = super.dispatchTouchEvent(ev)
        if (ev.actionMasked == android.view.MotionEvent.ACTION_UP ||
            ev.actionMasked == android.view.MotionEvent.ACTION_CANCEL
        ) {
            activeScrollLeft?.cancelInteraction()
            activeScrollRight?.cancelInteraction()
            if (isQuickPadAirMouseActive()) airMouseHost.clearClutch()
        }
        return handled
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus) {
            activeScrollLeft?.cancelInteraction()
            activeScrollRight?.cancelInteraction()
        }
        if (airMouseHostInitialized) {
            airMouseHost.setFocusPaused(!hasFocus)
        }
    }

    @Suppress("DEPRECATION")
    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<String>,
        grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 405 && ::targetDevice.isInitialized &&
            BluetoothHidClient.hasConnectPermission(this)
        ) {
            warmTargetConnection(forceReconnect = true)
        }
    }

    override fun onPause() {
        stopQuickPadAirMouse()
        if (!openingMainApp && !isChangingConfigurations && ::targetDevice.isInitialized && TvStore.isBtPc(targetDevice)) {
            com.nic.lgpower.quickaccess.BluetoothWidgetService.handoffFromForegroundIfConnected(
                this,
                prefs,
                targetDevice,
            )
        }
        super.onPause()
    }

    override fun onStop() {
        isActivityStarted = false
        super.onStop()
        stopQuickPadAirMouse()
        detachPcStateListeners()
        hideSoftKeyboard()
        pcTouchpad?.cancelActiveState()
        if (!isChangingConfigurations && !openingMainApp && ::targetDevice.isInitialized &&
            (TvStore.isShield(targetDevice) || TvStore.isAndroidTv(targetDevice))
        ) {
            // Release Shield's remote IME sessions immediately when QuickPad closes so the TV
            // never lingers on "Use the keyboard on your mobile device".
            ShieldClient.disconnectShared()
            ShieldMouseClient.peekInstance()?.disconnect()
        }
    }

    private fun detachPcStateListeners() {
        listenerGen++
        btStateCallback?.let { cb ->
            val bt = BluetoothHidClient.getInstance(this)
            bt.removeStateListener(cb)
            bt.setKeepActive(false)
            btStateCallback = null
        }
        wifiStateCallback?.let { cb ->
            val wifi = WifiPcClient.getInstance(this)
            wifi.removeStateListener(cb)
            wifiStateCallback = null
        }
        shieldMouseCallback?.let { cb ->
            ShieldMouseClient.getInstance(this).removeConnectionListener(cb)
            shieldMouseCallback = null
        }
        shieldMousePairingCallback?.let { cb ->
            ShieldMouseClient.getInstance(this).removePairingNeededListener(cb)
            shieldMousePairingCallback = null
        }
        shieldMouseImeShowCallback?.let { cb ->
            ShieldMouseClient.getInstance(this).removeImeShowListener(cb)
            shieldMouseImeShowCallback = null
        }
        shieldStatusCallback?.let { cb ->
            shieldClientCache?.second?.let { sc ->
                if (sc.onStatusChanged === cb) sc.onStatusChanged = null
            }
            shieldStatusCallback = null
        }
        shieldImeShowCallback?.let { cb ->
            shieldClientCache?.second?.let { sc ->
                if (sc.onImeShowRequested === cb) sc.onImeShowRequested = null
            }
            shieldImeShowCallback = null
        }
    }

    private fun pickInitialMode(requested: QuickAccessPrefs.PadStartMode): PadMode {
        val resolved = if (requested == QuickAccessPrefs.PadStartMode.AUTO) {
            QuickAccessPrefs.getInAppPreferredPadMode(prefs, targetDevice)
        } else {
            requested
        }
        val mapped = when (resolved) {
            QuickAccessPrefs.PadStartMode.TOUCHPAD -> PadMode.TOUCHPAD
            QuickAccessPrefs.PadStartMode.SWIPE -> PadMode.SWIPE
            QuickAccessPrefs.PadStartMode.DPAD -> PadMode.DPAD
            QuickAccessPrefs.PadStartMode.KEYBOARD -> PadMode.KEYBOARD
            QuickAccessPrefs.PadStartMode.SHORTCUTS -> PadMode.SHORTCUTS
            QuickAccessPrefs.PadStartMode.APPS -> PadMode.APPS
            QuickAccessPrefs.PadStartMode.INPUTS -> PadMode.INPUTS
            QuickAccessPrefs.PadStartMode.AUTO -> null
        }
        if (mapped != null && mapped in availableModes) return mapped
        return when {
            caps.isPc && PadMode.TOUCHPAD in availableModes -> PadMode.TOUCHPAD
            !caps.supportsPointerTouchpad && PadMode.SWIPE in availableModes -> PadMode.SWIPE
            PadMode.TOUCHPAD in availableModes -> PadMode.TOUCHPAD
            else -> availableModes.first()
        }
    }

    @Volatile private var autoSwitchHdmiEligible = false

    internal fun refreshAutoSwitchFlag() {
        autoSwitchHdmiEligible = TvHdmiLink.isAutoSwitchPending(prefs, targetDevice.id, fromHeadless = true)
    }

    internal fun maybeAutoSwitchLinkedTv() {
        if (!autoSwitchHdmiEligible) return
        autoSwitchHdmiEligible = false
        val devId = targetDevice.id
        TvHdmiLink.maybeTriggerAutoSwitch(this, prefs, devId, fromHeadless = true) { ok, switched, msg ->
            if (!ok) {
                refreshAutoSwitchFlag()
            }
            if (!ok || switched) {
                runOnUiThread {
                    if (!isFinishing && !isDestroyed) Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private val quickPadPcSink: PcInputSink by lazy {
        object : PcInputSink {
            private fun raw(): PcInputSink = if (TvStore.isWifiPc(targetDevice)) {
                WifiPcClient.getInstance(this@QuickPadActivity)
            } else {
                BluetoothHidClient.getInstance(this@QuickPadActivity)
            }
            override fun isConnected(): Boolean = raw().isConnected()
            override fun wakeLink() = raw().wakeLink()
            override fun currentLedMask(): Int = raw().currentLedMask()
            override fun move(dx: Int, dy: Int) { maybeAutoSwitchLinkedTv(); raw().move(dx, dy) }
            override fun scroll(wheel: Int, pan: Int) { maybeAutoSwitchLinkedTv(); raw().scroll(wheel, pan) }
            override fun setMouseButton(buttonBit: Int, down: Boolean) { if (down) maybeAutoSwitchLinkedTv(); raw().setMouseButton(buttonBit, down) }
            override fun click(buttonBit: Int) { maybeAutoSwitchLinkedTv(); raw().click(buttonBit) }
            override fun setModifier(modBit: Int, down: Boolean) { if (down) maybeAutoSwitchLinkedTv(); raw().setModifier(modBit, down) }
            override fun sendKeyTap(keyCode: Int, modifiers: Int) { maybeAutoSwitchLinkedTv(); raw().sendKeyTap(keyCode, modifiers) }
            override fun sendKeyRepeat(keyCode: Int, count: Int, modifiers: Int) { maybeAutoSwitchLinkedTv(); raw().sendKeyRepeat(keyCode, count, modifiers) }
            override fun sendShortcut(parsed: HidProtocol.ParsedShortcut) { maybeAutoSwitchLinkedTv(); raw().sendShortcut(parsed) }
            override fun sendText(text: String) { maybeAutoSwitchLinkedTv(); raw().sendText(text) }
            override fun sendSystemAction(actionId: Int): Boolean {
                if (actionId != WifiPcProto.SYS_LOCK &&
                    actionId != WifiPcProto.SYS_SLEEP &&
                    actionId != WifiPcProto.SYS_MONITOR_OFF &&
                    actionId != WifiPcProto.SYS_SHUTDOWN
                ) {
                    maybeAutoSwitchLinkedTv()
                }
                return raw().sendSystemAction(actionId)
            }
            override fun releaseAll() = raw().releaseAll()
        }
    }

    internal fun pcSink(): PcInputSink = quickPadPcSink

    private fun setHeaderStatus(text: String, dotColor: Int) {
        statusBadge?.text = text
        statusDot?.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(dotColor)
        }
    }

    private fun applyBtOverlayState(st: BluetoothHidClient.State) {
        when (st) {
            is BluetoothHidClient.State.Connected -> {
                setHeaderStatus(getString(R.string.quickpad_connected_fmt, "Bluetooth PC"), WidgetConnectionStatus.COLOR_CONNECTED)
                WidgetConnectionStatus.recordResult(this, targetDevice.id, connected = true)
            }
            BluetoothHidClient.State.Connecting ->
                setHeaderStatus(getString(R.string.quickpad_connecting_bt), WidgetConnectionStatus.COLOR_CONNECTING)
            BluetoothHidClient.State.BluetoothOff -> {
                setHeaderStatus(getString(R.string.quickpad_bt_off), WidgetConnectionStatus.COLOR_DISCONNECTED)
                WidgetConnectionStatus.recordResult(this, targetDevice.id, connected = false)
            }
            BluetoothHidClient.State.NeedsPermission -> {
                setHeaderStatus(getString(R.string.quickpad_bt_perm_open_app), WidgetConnectionStatus.COLOR_DISCONNECTED)
                WidgetConnectionStatus.recordResult(this, targetDevice.id, connected = false)
            }
            is BluetoothHidClient.State.NotPaired -> {
                setHeaderStatus(getString(R.string.quickpad_bt_not_paired_open_app), WidgetConnectionStatus.COLOR_PAIRING)
                WidgetConnectionStatus.recordResult(this, targetDevice.id, connected = false)
            }
            BluetoothHidClient.State.Unsupported -> {
                setHeaderStatus(getString(R.string.pc_banner_bt_android9), WidgetConnectionStatus.COLOR_DISCONNECTED)
                WidgetConnectionStatus.recordResult(this, targetDevice.id, connected = false)
            }
            BluetoothHidClient.State.Disconnected -> {
                setHeaderStatus(getString(R.string.quickpad_not_connected_retry), WidgetConnectionStatus.COLOR_DISCONNECTED)
                WidgetConnectionStatus.recordResult(this, targetDevice.id, connected = false)
            }
        }
    }

    private fun applyWifiOverlayState(st: WifiPcClient.State) {
        when (st) {
            is WifiPcClient.State.Connected -> {
                setHeaderStatus(getString(R.string.quickpad_connected_fmt, "Wi-Fi PC"), WidgetConnectionStatus.COLOR_CONNECTED)
                WidgetConnectionStatus.recordResult(this, targetDevice.id, connected = true)
            }
            WifiPcClient.State.Connecting ->
                setHeaderStatus(getString(R.string.quickpad_connecting_fmt, "Wi-Fi PC"), WidgetConnectionStatus.COLOR_CONNECTING)
            WifiPcClient.State.NeedsPairing -> {
                setHeaderStatus(getString(R.string.quickpad_wifi_pair_open_app), WidgetConnectionStatus.COLOR_PAIRING)
                WidgetConnectionStatus.recordResult(this, targetDevice.id, connected = false)
            }
            WifiPcClient.State.Disconnected -> {
                setHeaderStatus(getString(R.string.quickpad_not_connected_retry), WidgetConnectionStatus.COLOR_DISCONNECTED)
                WidgetConnectionStatus.recordResult(this, targetDevice.id, connected = false)
            }
        }
    }

    private fun warmTargetConnection(forceReconnect: Boolean = false) {
        val dev = targetDevice
        detachPcStateListeners()
        val isShieldTarget = TvStore.isShield(dev) || TvStore.isAndroidTv(dev)
        if (!isShieldTarget || DemoMode.isDemoDevice(dev)) {
            ShieldClient.disconnectShared()
            ShieldMouseClient.peekInstance()?.disconnect()
        }
        if (DemoMode.isDemoDevice(dev)) {
            setHeaderStatus(getString(R.string.quickpad_connected_fmt, caps.displayLabel), WidgetConnectionStatus.COLOR_CONNECTED)
            return
        }
        when {
            TvStore.isWifiPc(dev) -> {
                val wifi = WifiPcClient.getInstance(this)
                val cb: (WifiPcClient.State) -> Unit = { st ->
                    runOnUiThread {
                        if (!isFinishing && !isDestroyed && TvStore.isWifiPc(targetDevice)) {
                            if (st is WifiPcClient.State.Connected &&
                                targetDevice.ip.isNotBlank() &&
                                !st.ip.equals(targetDevice.ip, ignoreCase = true)
                            ) {
                                return@runOnUiThread
                            }
                            applyWifiOverlayState(st)
                            if (st is WifiPcClient.State.Connected) {
                                HomeNetworkDetector.recordHomeNetwork(this, prefs)
                            }
                        }
                    }
                }
                wifiStateCallback = cb
                wifi.addStateListener(cb)
                if (!forceReconnect && wifi.isConnectedTo(dev.ip)) {
                    applyWifiOverlayState(wifi.state())
                } else {
                    setHeaderStatus(getString(R.string.quickpad_connecting_fmt, "Wi-Fi PC"), 0xFF888888.toInt())
                }
                AppExecutors.io {
                    if (dev.ip.isNotBlank()) {
                        if (forceReconnect) {
                            wifi.connect(dev.ip, dev.clientKey, dev.name)
                            if (dev.clientKey.isNotBlank()) wifi.reconnectNow()
                        } else if (!wifi.isConnectedTo(dev.ip)) {
                            wifi.connect(dev.ip, dev.clientKey, dev.name)
                        }
                    }
                }
            }
            TvStore.isBtPc(dev) -> {
                val bt = BluetoothHidClient.getInstance(this)
                val cb: (BluetoothHidClient.State) -> Unit = { st ->
                    runOnUiThread {
                        if (!isFinishing && !isDestroyed && TvStore.isBtPc(targetDevice)) {
                            applyBtOverlayState(st)
                        }
                    }
                }
                btStateCallback = cb
                bt.setKeepActive(true)
                bt.addStateListener(cb)
                val cur = bt.state()
                if (!forceReconnect &&
                    cur is BluetoothHidClient.State.Connected &&
                    (dev.ip.isBlank() || cur.address.equals(dev.ip, ignoreCase = true))
                ) {
                    applyBtOverlayState(cur)
                } else {
                    setHeaderStatus(getString(R.string.quickpad_connecting_bt), 0xFF888888.toInt())
                    AppExecutors.io {
                        if (!isFinishing && !isDestroyed && TvStore.isBtPc(targetDevice) && dev.ip.isNotBlank()) {
                            if (forceReconnect) {
                                bt.forceReconnect(dev.ip)
                            } else {
                                bt.start(dev.ip)
                            }
                        }
                    }
                }
            }
            TvStore.isLgTv(dev) -> {
                val lgClient = lgWebOsClientFor(dev)
                val probeGen = listenerGen
                if (!forceReconnect && lgClient.commandMaybeUp()) {
                    setHeaderStatus(getString(R.string.quickpad_connected_fmt, "LG TV"), WidgetConnectionStatus.COLOR_CONNECTED)
                } else {
                    setHeaderStatus(getString(R.string.quickpad_connecting_fmt, "LG TV"), WidgetConnectionStatus.COLOR_CONNECTING)
                }
                AppExecutors.io {
                    if (forceReconnect) {
                        lgClient.forceResetConnection()
                    }
                    lgClient.warmCommandAndPointer()
                    val probeRes = lgClient.probe()
                    runOnUiThread {
                        if (!isFinishing && !isDestroyed && listenerGen == probeGen && targetDevice.id == dev.id) {
                            when (probeRes) {
                                com.nic.lgpower.core.CommandResult.Success -> {
                                    setHeaderStatus(getString(R.string.quickpad_connected_fmt, "LG TV"), WidgetConnectionStatus.COLOR_CONNECTED)
                                    HomeNetworkDetector.recordHomeNetwork(this, prefs)
                                    WidgetConnectionStatus.recordResult(this, dev.id, connected = true)
                                }
                                com.nic.lgpower.core.CommandResult.NeedsPairing -> {
                                    setHeaderStatus(getString(R.string.quickpad_accept_pairing_tv), WidgetConnectionStatus.COLOR_PAIRING)
                                    WidgetConnectionStatus.recordResult(this, dev.id, connected = false)
                                }
                                is com.nic.lgpower.core.CommandResult.Error -> {
                                    setHeaderStatus(getString(R.string.quickpad_not_connected_retry), WidgetConnectionStatus.COLOR_DISCONNECTED)
                                    WidgetConnectionStatus.recordResult(this, dev.id, connected = false)
                                }
                            }
                        }
                    }
                }
            }
            TvStore.isShield(dev) || TvStore.isAndroidTv(dev) -> {
                val isShieldDev = TvStore.isShield(dev)
                val brand = if (isShieldDev) "NVIDIA Shield" else "Android TV"
                val mouse = if (isShieldDev) ShieldMouseClient.getInstance(this) else null
                val shield = shieldClientFor(dev)
                val stCb: (ShieldClient.Status) -> Unit = { st ->
                    runOnUiThread {
                        if (!isFinishing && !isDestroyed && targetDevice.id == dev.id) {
                            when (st) {
                                ShieldClient.Status.Connected -> {
                                    setHeaderStatus(getString(R.string.quickpad_connected_fmt, brand), WidgetConnectionStatus.COLOR_CONNECTED)
                                    HomeNetworkDetector.recordHomeNetwork(this, prefs)
                                    WidgetConnectionStatus.recordResult(this, dev.id, connected = true)
                                    if (mouse != null && mouse.isPaired(dev.ip) && !mouse.isReadyFor(dev.ip)) {
                                        mouse.connectIfPaired(dev.ip)
                                    }
                                }
                                ShieldClient.Status.Connecting -> {
                                    if (mouse?.isReadyFor(dev.ip) != true) {
                                        setHeaderStatus(getString(R.string.quickpad_connecting_fmt, brand), WidgetConnectionStatus.COLOR_CONNECTING)
                                    }
                                }
                                ShieldClient.Status.Sleeping -> {
                                    setHeaderStatus(getString(R.string.quickpad_connected_fmt, brand), WidgetConnectionStatus.COLOR_CONNECTED)
                                }
                                ShieldClient.Status.Disconnected -> {
                                    if (mouse?.isReadyFor(dev.ip) != true) {
                                        setHeaderStatus(getString(R.string.quickpad_not_connected_retry), WidgetConnectionStatus.COLOR_DISCONNECTED)
                                        WidgetConnectionStatus.recordResult(this, dev.id, connected = false)
                                    }
                                }
                            }
                        }
                    }
                }
                shieldStatusCallback = stCb
                shield.onStatusChanged = stCb
                val imeShowCb: (String, String) -> Unit = { imeKey, _ ->
                    runOnUiThread {
                        if (!isFinishing && !isDestroyed && targetDevice.id == dev.id &&
                            activeMode != PadMode.KEYBOARD &&
                            PadMode.KEYBOARD in availableModes &&
                            lastAutoOpenedShieldImeKey != imeKey
                        ) {
                            lastAutoOpenedShieldImeKey = imeKey
                            stopQuickPadAirMouse()
                            activeMode = PadMode.KEYBOARD
                            val t = ThemeManager.getThemeForDevice(this, targetDevice)
                            renderModeTabs(t)
                            renderPadSurface(t)
                        }
                    }
                }
                shieldImeShowCallback = imeShowCb
                shield.onImeShowRequested = imeShowCb
                if (mouse != null) {
                    shieldMouseImeShowCallback = imeShowCb
                    mouse.addImeShowListener(imeShowCb)
                    val cb: (Boolean) -> Unit = { ready ->
                        runOnUiThread {
                            if (!isFinishing && !isDestroyed && targetDevice.id == dev.id) {
                                if (ready || ShieldClient.isConnectedTo(dev.ip)) {
                                    setHeaderStatus(getString(R.string.quickpad_connected_fmt, brand), WidgetConnectionStatus.COLOR_CONNECTED)
                                    WidgetConnectionStatus.recordResult(this, dev.id, connected = true)
                                }
                            }
                        }
                    }
                    shieldMouseCallback = cb
                    mouse.addConnectionListener(cb)
                    val pairCb: (String, String?) -> Unit = { failedIp, reason ->
                        runOnUiThread {
                            if (!isFinishing && !isDestroyed && targetDevice.id == dev.id && dev.ip == failedIp && reason != null) {
                                Toast.makeText(this, reason, Toast.LENGTH_LONG).show()
                            }
                        }
                    }
                    shieldMousePairingCallback = pairCb
                    mouse.addPairingNeededListener(pairCb)
                }
                if (!forceReconnect && (mouse?.isReadyFor(dev.ip) == true || ShieldClient.isConnectedTo(dev.ip))) {
                    setHeaderStatus(getString(R.string.quickpad_connected_fmt, brand), WidgetConnectionStatus.COLOR_CONNECTED)
                } else {
                    setHeaderStatus(getString(R.string.quickpad_connecting_fmt, brand), WidgetConnectionStatus.COLOR_CONNECTING)
                }
                val reconnectGen = listenerGen
                AppExecutors.io {
                    if (forceReconnect) {
                        shield.disconnect()
                        if (listenerGen == reconnectGen && !isFinishing && !isDestroyed) {
                            shield.onStatusChanged = stCb
                            shield.onImeShowRequested = imeShowCb
                        }
                        mouse?.disconnect()
                    }
                    if (listenerGen != reconnectGen || isFinishing || isDestroyed) return@io
                    shield.resumeConnection(forceStart = true)
                    mouse?.connectIfPaired(dev.ip)
                    val ready = shield.ensureReady(2_500L) || mouse?.isReadyFor(dev.ip) == true
                    runOnUiThread {
                        if (!isFinishing && !isDestroyed && listenerGen == reconnectGen && targetDevice.id == dev.id) {
                            if (ready) {
                                setHeaderStatus(getString(R.string.quickpad_connected_fmt, brand), WidgetConnectionStatus.COLOR_CONNECTED)
                                HomeNetworkDetector.recordHomeNetwork(this, prefs)
                                WidgetConnectionStatus.recordResult(this, dev.id, connected = true)
                            } else {
                                setHeaderStatus(getString(R.string.quickpad_not_connected_retry), WidgetConnectionStatus.COLOR_DISCONNECTED)
                                WidgetConnectionStatus.recordResult(this, dev.id, connected = false)
                            }
                        }
                    }
                }
            }
            else -> {
                val brand = caps.displayLabel
                val driver = RemoteDriverRegistry.forDevice(dev)
                val probeGen = listenerGen
                if (!forceReconnect && driver?.hasLiveSession(this, dev) == true) {
                    setHeaderStatus(getString(R.string.quickpad_connected_fmt, brand), WidgetConnectionStatus.COLOR_CONNECTED)
                } else {
                    setHeaderStatus(getString(R.string.quickpad_connecting_fmt, brand), WidgetConnectionStatus.COLOR_CONNECTING)
                }
                AppExecutors.io {
                    val result = driver?.probeStatus(this, prefs, dev, forceReconnect)
                        ?: RemoteDriver.ProbeStatus.Disconnected()
                    val (statusText, statusColor, connected) = when (result) {
                        is RemoteDriver.ProbeStatus.Connected ->
                            Triple(getString(R.string.quickpad_connected_fmt, brand), WidgetConnectionStatus.COLOR_CONNECTED, true)
                        is RemoteDriver.ProbeStatus.NeedsPairing ->
                            Triple(
                                getString(result.reason.toStringRes()),
                                WidgetConnectionStatus.COLOR_PAIRING,
                                false,
                            )
                        is RemoteDriver.ProbeStatus.Disconnected ->
                            Triple(
                                getString(result.reason.toStringRes()),
                                WidgetConnectionStatus.COLOR_DISCONNECTED,
                                false,
                            )
                    }
                    runOnUiThread {
                        if (!isFinishing && !isDestroyed && listenerGen == probeGen && targetDevice.id == dev.id) {
                            setHeaderStatus(statusText, statusColor)
                            if (connected) HomeNetworkDetector.recordHomeNetwork(this, prefs)
                            WidgetConnectionStatus.recordResult(this, dev.id, connected = connected)
                        }
                    }
                }
            }
        }
    }

    private fun buildUi() {
        val theme = ThemeManager.getThemeForDevice(this, targetDevice)
        val d = resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        controller.isAppearanceLightStatusBars = theme.statusBarLightIcons
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O_MR1) {
            controller.isAppearanceLightNavigationBars = theme.statusBarLightIcons
        }

        val outer = FrameLayout(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            )
            setOnClickListener { finishAndRemoveTask() }
        }

        val sheetWidth = minOf(resources.displayMetrics.widthPixels, dp(560))
        val sheet = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = UiKit.sheetSurfaceBg(theme.surfaceBg, 24f * d)
            setPadding(dp(16), dp(10), dp(16), dp(16))
            isClickable = true
            layoutParams = FrameLayout.LayoutParams(
                sheetWidth,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL,
            )
        }

        // Lift the entire floating sheet cleanly above navigation bar, display cutouts, and soft keyboard (IME)
        ViewCompat.setOnApplyWindowInsetsListener(outer) { v, insets ->
            val sys = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout(),
            )
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            val imeVisible = insets.isVisible(WindowInsetsCompat.Type.ime()) || ime.bottom > 0
            val liftAboveIme = ime.bottom > sys.bottom
            // Extend sheet surface flush behind the nav bar unless docked IME rises above it.
            v.setPadding(sys.left, sys.top, sys.right, if (liftAboveIme) ime.bottom else 0)
            sheet.setPadding(dp(16), dp(10), dp(16), if (liftAboveIme) dp(10) else dp(18) + sys.bottom)
            if (quickPadImeVisible != imeVisible) {
                quickPadImeVisible = imeVisible
                if (airMouseHostInitialized) {
                    airMouseHost.setKeyboardPaused(imeVisible)
                }
                onAirMouseUiRefresh?.invoke()
            }
            insets
        }

        val handleZone = UiKit.sheetHandle(this, ColorUtil.withAlpha(theme.secondaryText, 0x55), bottomMarginDp = 10)
        sheet.addView(handleZone)

        // Header: Transport Icon + Device Name + Live Connection Status + Open App + Close
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), 0, dp(2), dp(10))
        }
        val titleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener {
                if (TvStore.isWifiPc(targetDevice)) {
                    val wifi = WifiPcClient.getInstance(this@QuickPadActivity)
                    if (wifi.state() is WifiPcClient.State.NeedsPairing || targetDevice.clientKey.isBlank()) {
                        showWifiPcPairDialog(
                            prefs = prefs,
                            deviceId = targetDevice.id,
                            ip = targetDevice.ip,
                            name = targetDevice.name,
                            onPaired = { token ->
                                targetDevice = targetDevice.copy(clientKey = token)
                                warmTargetConnection(forceReconnect = true)
                            },
                        )
                        return@setOnClickListener
                    }
                } else if (TvStore.isBtPc(targetDevice)) {
                    val bt = BluetoothHidClient.getInstance(this@QuickPadActivity)
                    if (!BluetoothHidClient.hasConnectPermission(this@QuickPadActivity)) {
                        val perms = BluetoothHidClient.requiredPermissions()
                        if (perms.isNotEmpty()) requestPermissions(perms, 405)
                        return@setOnClickListener
                    }
                    if (!bt.isBluetoothEnabled()) {
                        try {
                            startActivity(Intent(android.bluetooth.BluetoothAdapter.ACTION_REQUEST_ENABLE))
                        } catch (_: SecurityException) {
                            // Permission denied or revoked mid-tap
                        } catch (_: Throwable) {
                        }
                        return@setOnClickListener
                    }
                    val needsPair = bt.state() is BluetoothHidClient.State.NotPaired ||
                        (targetDevice.ip.isNotBlank() && !bt.isHostBonded(targetDevice.ip))
                    if (needsPair) {
                        openingMainApp = true
                        startActivity(
                            Intent(this@QuickPadActivity, com.nic.lgpower.ui.setup.SetupActivity::class.java)
                                .putExtra(com.nic.lgpower.ui.setup.SetupActivity.EXTRA_REPAIR_BT_ID, targetDevice.id)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                        )
                        finishAndRemoveTask()
                        return@setOnClickListener
                    }
                } else if (TvStore.isAppleTv(targetDevice)) {
                    if (DemoMode.isDemoDevice(targetDevice)) return@setOnClickListener
                    val needsPair = !com.nic.lgpower.devices.appletv.AppleTvCredentialsStore.hasCredentials(
                        prefs,
                        targetDevice.id,
                    ) || com.nic.lgpower.devices.appletv.AppleTvSessionManager.statusFor(targetDevice.id) ==
                        com.nic.lgpower.devices.appletv.AppleTvSessionManager.Status.NEEDS_PAIRING
                    if (needsPair) {
                        openingMainApp = true
                        startActivity(
                            Intent(this@QuickPadActivity, com.nic.lgpower.ui.setup.SetupActivity::class.java)
                                .putExtra(com.nic.lgpower.ui.setup.SetupActivity.EXTRA_REPAIR_APPLE_TV_ID, targetDevice.id)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                        )
                        finishAndRemoveTask()
                        return@setOnClickListener
                    }
                }
                warmTargetConnection(forceReconnect = true)
            }
        }
        val titleRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val transportIconRes = if (TvStore.isBtPc(targetDevice)) {
            R.drawable.ic_transport_bluetooth
        } else {
            R.drawable.ic_transport_wifi
        }
        val transportTint = ColorUtil.pcTransportIconTint(
            isWifi = !TvStore.isBtPc(targetDevice),
            bgColor = theme.surfaceBg,
        )
        titleRow.addView(ImageView(this).apply {
            setImageResource(transportIconRes)
            imageTintList = ColorStateList.valueOf(transportTint)
            layoutParams = LinearLayout.LayoutParams(dp(15), dp(15)).apply { marginEnd = dp(5) }
        })
        statusDot = View(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(8), dp(8)).apply { marginEnd = dp(7) }
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(WidgetConnectionStatus.COLOR_CONNECTING)
            }
        }
        titleRow.addView(statusDot)
        titleRow.addView(TextView(this).apply {
            text = targetDevice.name
            textSize = 17f
            setTypeface(null, Typeface.BOLD)
            setTextColor(theme.primaryText)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        })
        titleCol.addView(titleRow)
        val statusRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(2), 0, 0)
        }
        statusBadge = TextView(this).apply {
            text = caps.displayLabel
            textSize = 12f
            setTextColor(theme.secondaryText)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        statusRow.addView(statusBadge)
        titleCol.addView(statusRow)
        header.addView(titleCol)
        attachViewDragToDismiss(sheet, handleZone, titleCol) { finishAndRemoveTask() }

        val openAppPill = TextView(this).apply {
            text = getString(R.string.quickpad_open_app)
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            setTextColor(theme.primaryText)
            background = UiKit.roundedBg(theme.circleBtnBg, 99f * d)
            UiKit.applyRipple(this, theme, radiusDp = 99f)
            setPadding(dp(12), dp(7), dp(12), dp(7))
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                openingMainApp = true
                TvStore.switchTo(prefs, targetDevice.id)
                QuickAccessPrefs.notifyActiveDeviceChanged(this@QuickPadActivity, prefs)
                startActivity(Intent(this@QuickPadActivity, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
                })
                finishAndRemoveTask()
            }
        }
        header.addView(openAppPill)

        val closeBtn = ImageButton(this).apply {
            setImageResource(R.drawable.ic_close)
            scaleType = ImageView.ScaleType.CENTER
            imageTintList = ColorStateList.valueOf(theme.secondaryText)
            background = null
            UiKit.applyRipple(this, theme, radiusDp = 24f)
            contentDescription = getString(R.string.common_close)
            layoutParams = LinearLayout.LayoutParams(dp(48), dp(48)).apply { marginStart = dp(4) }
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                finishAndRemoveTask()
            }
        }
        header.addView(closeBtn)
        sheet.addView(header)

        // Adaptive Mode Selector Tabs
        modeTabsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp(12) }
        }
        sheet.addView(modeTabsRow)

        // Interactive Surface Container (adapts cleanly to phone landscape & split-screen multi-window heights)
        adaptivePadHeightPx = minOf(
            dp(276),
            (resources.displayMetrics.heightPixels * 0.42f).toInt().coerceAtLeast(dp(140)),
        )
        padHost = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                adaptivePadHeightPx,
            )
        }
        sheet.addView(padHost)

        // Left / Right Click row (visible in PC or Shield Trackpad mode)
        mouseBtnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(44),
            ).apply { topMargin = dp(10) }
        }
        sheet.addView(mouseBtnRow)

        // Quick Action Bottom Strip tailored to device type (no TV Back/Home buttons on PC!)
        val quickRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(46),
            ).apply { topMargin = dp(12) }
        }
        val stripActions = if (caps.isPc) {
            listOf(
                QuickAccessPrefs.MiniAction.PREV_TRACK,
                QuickAccessPrefs.MiniAction.PLAY_PAUSE,
                QuickAccessPrefs.MiniAction.NEXT_TRACK,
                QuickAccessPrefs.MiniAction.MUTE,
                QuickAccessPrefs.MiniAction.VOL_DOWN,
                QuickAccessPrefs.MiniAction.VOL_UP,
            )
        } else {
            listOf(
                QuickAccessPrefs.MiniAction.BACK,
                QuickAccessPrefs.MiniAction.HOME,
                QuickAccessPrefs.MiniAction.MUTE,
                QuickAccessPrefs.MiniAction.VOL_DOWN,
                QuickAccessPrefs.MiniAction.VOL_UP,
            )
        }
        stripActions.forEachIndexed { idx, act ->
            val btn = ImageButton(this).apply {
                setImageResource(act.iconFor(caps))
                imageTintList = ColorStateList.valueOf(theme.circleBtnIconTint)
                scaleType = ImageView.ScaleType.CENTER_INSIDE
                contentDescription = act.labelFor(this@QuickPadActivity, caps)
                background = UiKit.roundedBg(theme.circleBtnBg, 14f * d)
                UiKit.applyRipple(this, theme, radiusDp = 14f)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f).apply {
                    if (idx > 0) marginStart = dp(8)
                }
                setOnClickListener {
                    it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    fireAction(act)
                }
            }
            quickRow.addView(btn)
        }
        sheet.addView(quickRow)

        outer.addView(sheet)
        setContentView(outer)
        ViewCompat.requestApplyInsets(outer)
        renderModeTabs(theme)
        renderPadSurface(theme)
    }

    internal fun renderModeTabs(theme: ThemeConfig) {
        val d = resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        val accent = TvStore.effectiveAccent(targetDevice) ?: ThemeManager.getActiveAccentColor(this) ?: theme.btnAccentBg
        modeTabsRow.removeAllViews()
        if (availableModes.size <= 1) {
            modeTabsRow.visibility = View.GONE
            return
        }
        modeTabsRow.visibility = View.VISIBLE

        availableModes.forEachIndexed { idx, mode ->
            val selected = mode == activeMode
            val labelText = when {
                mode == PadMode.TOUCHPAD && !caps.isPc -> getString(R.string.remote_touchpad)
                else -> getString(mode.labelRes)
            }
            val pill = TextView(this).apply {
                text = labelText
                textSize = 12f
                setTypeface(null, if (selected) Typeface.BOLD else Typeface.NORMAL)
                gravity = Gravity.CENTER
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                setPadding(dp(4), 0, dp(4), 0)
                setTextColor(if (selected) ColorUtil.contrastText(accent) else theme.secondaryText)
                background = UiKit.roundedBg(if (selected) accent else theme.circleBtnBg, 12f * d)
                UiKit.applyRipple(this, theme, radiusDp = 12f)
                layoutParams = LinearLayout.LayoutParams(0, dp(38), 1f).apply {
                    if (idx > 0) marginStart = dp(6)
                }
                setOnClickListener {
                    if (activeMode != mode) {
                        it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                        if (activeMode == PadMode.KEYBOARD) hideSoftKeyboard()
                        activeMode = mode
                        renderModeTabs(theme)
                        renderPadSurface(theme)
                        warmTargetConnection()
                    }
                }
            }
            modeTabsRow.addView(pill)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    internal fun renderPadSurface(theme: ThemeConfig) {
        val d = resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        if (activeMode != PadMode.TOUCHPAD) {
            stopQuickPadAirMouse()
        }
        activeScrollLeft?.cancelInteraction()
        activeScrollRight?.cancelInteraction()
        activeScrollLeft = null
        activeScrollRight = null
        onAirMouseUiRefresh = null
        pcTouchpad?.cancelActiveState()
        pcTouchpad = null
        activeKeyboardInput = null
        padHost.removeAllViews()
        mouseBtnRow.removeAllViews()
        mouseBtnRow.visibility = View.GONE

        // Adjust pad height: wrap content in Keyboard mode so textbox + keys never clip above the IME
        padHost.layoutParams = (padHost.layoutParams as LinearLayout.LayoutParams).apply {
            height = if (activeMode == PadMode.KEYBOARD) {
                LinearLayout.LayoutParams.WRAP_CONTENT
            } else {
                adaptivePadHeightPx.takeIf { it > 0 } ?: dp(276)
            }
        }

        when (activeMode) {
            PadMode.DPAD -> renderDpadGrid(theme)
            PadMode.KEYBOARD -> if (caps.isPc) renderPcKeyboardPanel(theme) else renderTvKeyboardPanel(theme)
            PadMode.SHORTCUTS -> renderPcShortcutsPanel(theme)
            PadMode.APPS -> renderAppsPanel(theme)
            PadMode.INPUTS -> renderInputsPanel(theme)
            PadMode.SWIPE -> {
                val surface = FrameLayout(this).apply {
                    background = UiKit.roundedBg(theme.windowBg, 22f * d, strokeWidthPx = dp(1), strokeColor = theme.divider)
                    layoutParams = FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT,
                        FrameLayout.LayoutParams.MATCH_PARENT,
                    )
                }
                surface.addView(TextView(this).apply {
                    text = getString(R.string.quickpad_swipe_hint)
                    textSize = 13f
                    gravity = Gravity.CENTER
                    setTextColor(ColorUtil.withAlpha(theme.secondaryText, 0xAA))
                    layoutParams = FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.WRAP_CONTENT,
                        FrameLayout.LayoutParams.WRAP_CONTENT,
                        Gravity.CENTER,
                    )
                })
                val swipeGesture = SwipePadGesture(
                    density = d,
                    hapticEnabled = { TvStore.devBool(prefs, RemotePrefs.PREF_SWIPE_PAD_HAPTIC, false) },
                    onDirection = { dir ->
                        val act = when (dir) {
                            SwipePadGesture.Direction.UP -> QuickAccessPrefs.MiniAction.UP
                            SwipePadGesture.Direction.DOWN -> QuickAccessPrefs.MiniAction.DOWN
                            SwipePadGesture.Direction.LEFT -> QuickAccessPrefs.MiniAction.LEFT
                            SwipePadGesture.Direction.RIGHT -> QuickAccessPrefs.MiniAction.RIGHT
                        }
                        fireAction(act)
                    },
                    onOkTap = { fireAction(QuickAccessPrefs.MiniAction.OK) },
                )
                surface.setOnTouchListener { v, ev -> swipeGesture.onTouch(v, ev) }
                padHost.addView(surface)
            }
            PadMode.TOUCHPAD -> {
                val accent = TvStore.effectiveAccent(targetDevice)
                    ?: ThemeManager.getActiveAccentColor(this)
                    ?: theme.btnAccentBg
                val onAccent = ColorUtil.contrastText(accent)
                val isShieldDev = TvStore.isShield(targetDevice)
                val isLgDev = TvStore.isLgTv(targetDevice)
                val hasClickZone = caps.isPc || isShieldDev
                val clickZoneHeightDp = 38

                val surface = FrameLayout(this).apply {
                    background = UiKit.roundedBg(
                        theme.windowBg,
                        22f * d,
                        strokeWidthPx = (1.5f * d).toInt().coerceAtLeast(1),
                        strokeColor = theme.divider,
                    )
                    clipToOutline = true
                    layoutDirection = View.LAYOUT_DIRECTION_LTR
                    isMotionEventSplittingEnabled = true
                    layoutParams = FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT,
                        FrameLayout.LayoutParams.MATCH_PARENT,
                    )
                }

                // Full-area touch drag layer underneath overlay pills, scroll wheels, and bottom click zone
                val dragLayer = View(this).apply {
                    isClickable = true
                    isFocusable = false
                    layoutParams = FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT,
                        FrameLayout.LayoutParams.MATCH_PARENT,
                    )
                }
                surface.addView(dragLayer)

                // Middle zone: centered touchpad icon/hint + left/right scroll wheels (never collides with top pills or bottom click zone)
                val middleZone = FrameLayout(this).apply {
                    layoutDirection = View.LAYOUT_DIRECTION_LTR
                    isMotionEventSplittingEnabled = true
                    isClickable = false
                    isFocusable = false
                    layoutParams = FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT,
                        FrameLayout.LayoutParams.MATCH_PARENT,
                    ).apply {
                        topMargin = dp(44)
                        bottomMargin = dp(if (hasClickZone) clickZoneHeightDp + 4 else 10)
                    }
                }

                val padIcon = ImageView(this).apply {
                    setImageResource(R.drawable.ic_touchpad)
                    imageTintList = ColorStateList.valueOf(theme.secondaryText)
                    alpha = 0.45f
                    layoutParams = FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.WRAP_CONTENT,
                        FrameLayout.LayoutParams.WRAP_CONTENT,
                        Gravity.CENTER,
                    )
                }
                middleZone.addView(padIcon)

                var dragLocked = false
                var shieldUnpaired = false
                val hint = TextView(this).apply {
                    textSize = 12f
                    gravity = Gravity.CENTER
                    setTextColor(ColorUtil.withAlpha(theme.secondaryText, 0xAA))
                    setPadding(dp(16), 0, dp(16), 0)
                    layoutParams = FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.WRAP_CONTENT,
                        FrameLayout.LayoutParams.WRAP_CONTENT,
                        Gravity.CENTER,
                    )
                }
                middleZone.addView(hint)

                fun buildScrollWheel(gravity: Int, isLeft: Boolean): AirMouseScrollWheelView {
                    return AirMouseScrollWheelView(this).apply {
                        contentDescription = getString(R.string.air_mouse_scroll_wheel_desc)
                        visibility = View.GONE
                        layoutParams = FrameLayout.LayoutParams(
                            dp(44),
                            FrameLayout.LayoutParams.WRAP_CONTENT,
                            gravity or Gravity.CENTER_VERTICAL,
                        ).apply {
                            if (isLeft) marginStart = dp(10) else marginEnd = dp(10)
                            topMargin = dp(4)
                            bottomMargin = dp(4)
                        }
                        onScroll = { delta -> dispatchQuickPadScroll(delta) }
                        onInteractionChanged = { touching ->
                            if (touching && !DemoMode.isDemoDevice(targetDevice)) {
                                when {
                                    caps.isPc -> pcSink().wakeLink()
                                    isShieldDev -> {
                                        val m = ShieldMouseClient.getInstance(this@QuickPadActivity)
                                        if (!m.isPaired(targetDevice.ip)) {
                                            Toast.makeText(this@QuickPadActivity, getString(R.string.quickpad_shield_pair_toast), Toast.LENGTH_SHORT).show()
                                        } else {
                                            m.connectIfPaired(targetDevice.ip)
                                        }
                                    }
                                    isLgDev -> {
                                        val w = lgWebOsClientFor(targetDevice)
                                        AppExecutors.io { w.warmPointerSession() }
                                    }
                                }
                            }
                            if (isQuickPadAirMouseActive()) {
                                airMouseHost.setPaused(touching, if (isLeft) "qp_scroll_l" else "qp_scroll_r")
                                if (!touching) airMouseHost.stabilizeForClick()
                            }
                        }
                    }
                }
                val scrollLeft = buildScrollWheel(Gravity.START, isLeft = true)
                val scrollRight = buildScrollWheel(Gravity.END, isLeft = false)
                activeScrollLeft = scrollLeft
                activeScrollRight = scrollRight
                middleZone.addView(scrollLeft)
                middleZone.addView(scrollRight)
                surface.addView(middleZone)

                // Top-right pill cluster matching in-app touchpad: Scroll-side toggle + Air Mouse toggle
                val pillsCluster = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    layoutParams = FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.WRAP_CONTENT,
                        FrameLayout.LayoutParams.WRAP_CONTENT,
                        Gravity.TOP or Gravity.END,
                    ).apply {
                        topMargin = dp(10)
                        marginEnd = dp(10)
                    }
                }

                val scrollToggleIcon = ImageView(this).apply {
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    layoutParams = LinearLayout.LayoutParams(dp(16), dp(16))
                }
                val scrollTogglePill = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER
                    isClickable = true
                    isFocusable = true
                    setPadding(dp(8), 0, dp(8), 0)
                    UiKit.applyRipple(this, theme, radiusDp = 99f)
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        dp(30),
                    )
                    addView(scrollToggleIcon)
                }

                val airMouseIcon = ImageView(this).apply {
                    setImageResource(R.drawable.ic_air_mouse)
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    layoutParams = LinearLayout.LayoutParams(dp(15), dp(15))
                }
                val airMouseLabel = TextView(this).apply {
                    text = getString(R.string.remote_air_short)
                    textSize = 12f
                    setTypeface(null, Typeface.BOLD)
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).apply { marginStart = dp(5) }
                }
                val airMousePill = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    isClickable = true
                    isFocusable = true
                    contentDescription = getString(R.string.remote_toggle_air_mouse)
                    setPadding(dp(10), 0, dp(10), 0)
                    UiKit.applyRipple(this, theme, radiusDp = 99f)
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        dp(30),
                    )
                    addView(airMouseIcon)
                    addView(airMouseLabel)
                    setOnClickListener { toggleQuickPadAirMouse(it) }
                    setOnLongClickListener {
                        showQuickPadAirMouseSensitivityPicker(it)
                        true
                    }
                }
                pillsCluster.addView(scrollTogglePill)
                pillsCluster.addView(airMousePill)
                surface.addView(pillsCluster)

                var clickZoneView: View? = null
                var clickLeftBtn: TextView? = null
                var clickRightBtn: TextView? = null

                fun refreshTouchpadOverlayUi() {
                    val eligibleAir = airMouseSupported &&
                        caps.supportsAirMouse &&
                        AirMouseEngine.isEnabled(prefs, targetDevice.id)
                    val supportsScroll = caps.supportsAirMouse
                    val airActive = eligibleAir && isQuickPadAirMouseActive()
                    if (airActive && airMouseHostInitialized) {
                        airMouseHost.setKeyboardPaused(quickPadImeVisible)
                    }
                    val scrollSide = AirMouseEngine.getScrollWheelSide(prefs, targetDevice.id, caps.type)

                    // Dynamic Air Mouse click button height (expands into thumb reach while Air Mouse is active)
                    clickZoneView?.let { zone ->
                        val basePx = dp(clickZoneHeightDp)
                        val targetH = if (airActive) {
                            AirMouseEngine.getClickButtonSize(prefs, targetDevice.id).computeHeightPx(
                                baseHeightPx = basePx,
                                surfaceHeightPx = surface.height,
                                density = d,
                                topReservePx = dp(92),
                            )
                        } else {
                            basePx
                        }
                        zone.layoutParams?.let { lp ->
                            if (lp.height != targetH) {
                                lp.height = targetH
                                zone.layoutParams = lp
                            }
                        }
                        (middleZone.layoutParams as? FrameLayout.LayoutParams)?.let { lp ->
                            val targetBottom = targetH + dp(4)
                            if (lp.bottomMargin != targetBottom) {
                                lp.bottomMargin = targetBottom
                                middleZone.layoutParams = lp
                            }
                        }
                        val expanded = airActive && targetH >= dp(60)
                        clickLeftBtn?.text = if (expanded) getString(R.string.remote_left) else ""
                        clickRightBtn?.text = if (expanded) getString(R.string.remote_right) else ""
                    }

                    // Air Mouse pill
                    airMousePill.visibility = if (eligibleAir) View.VISIBLE else View.GONE
                    if (eligibleAir) {
                        airMousePill.background = GradientDrawable().apply {
                            shape = GradientDrawable.RECTANGLE
                            cornerRadius = 99f * d
                            if (airActive) {
                                setColor(accent)
                            } else {
                                setColor(ColorUtil.withAlpha(theme.circleBtnBg, 0xCC))
                                setStroke(dp(1).coerceAtLeast(1), theme.btnGhostBorder)
                            }
                        }
                        val fg = if (airActive) onAccent else theme.primaryText
                        airMouseIcon.imageTintList = ColorStateList.valueOf(fg)
                        airMouseLabel.setTextColor(fg)
                    }

                    // Scroll-side toggle pill
                    scrollTogglePill.visibility = if (supportsScroll) View.VISIBLE else View.GONE
                    if (supportsScroll) {
                        (scrollTogglePill.layoutParams as LinearLayout.LayoutParams).let { lp ->
                            lp.marginEnd = if (eligibleAir) dp(6) else 0
                            scrollTogglePill.layoutParams = lp
                        }
                        val scrollEnabled = scrollSide != AirMouseEngine.ScrollWheelSide.OFF
                        scrollTogglePill.background = GradientDrawable().apply {
                            shape = GradientDrawable.RECTANGLE
                            cornerRadius = 99f * d
                            setColor(ColorUtil.withAlpha(theme.circleBtnBg, if (scrollEnabled) 0xCC else 0xA6))
                            setStroke(
                                dp(1).coerceAtLeast(1),
                                if (scrollEnabled) ColorUtil.withAlpha(accent, 0x88) else theme.btnGhostBorder,
                            )
                        }
                        val fg = if (scrollEnabled) theme.primaryText else theme.secondaryText
                        scrollToggleIcon.setImageResource(scrollSide.iconRes)
                        scrollToggleIcon.imageTintList = ColorStateList.valueOf(fg)
                        val desc = getString(scrollSide.descRes)
                        scrollTogglePill.contentDescription = desc
                        scrollTogglePill.tooltipText = desc
                    }

                    // Left / Right scroll wheels
                    val showLeft = supportsScroll && scrollSide.showLeft
                    val showRight = supportsScroll && scrollSide.showRight
                    if (showLeft) {
                        scrollLeft.applyTheme(theme, accent)
                        scrollLeft.visibility = View.VISIBLE
                    } else {
                        scrollLeft.cancelInteraction()
                        scrollLeft.visibility = View.GONE
                    }
                    if (showRight) {
                        scrollRight.applyTheme(theme, accent)
                        scrollRight.visibility = View.VISIBLE
                    } else {
                        scrollRight.cancelInteraction()
                        scrollRight.visibility = View.GONE
                    }

                    // Center icon & hint (matching in-app LG/Shield/PC touchpad style)
                    val leftPad = if (showLeft) dp(62) else dp(18)
                    val rightPad = if (showRight) dp(62) else dp(18)
                    hint.setPadding(leftPad, 0, rightPad, 0)
                    when {
                        dragLocked -> {
                            padIcon.visibility = View.GONE
                            hint.text = getString(R.string.quickpad_dragging_release)
                            hint.visibility = View.VISIBLE
                        }
                        shieldUnpaired -> {
                            padIcon.visibility = View.GONE
                            hint.text = getString(R.string.quickpad_shield_pair_hint)
                            hint.visibility = View.VISIBLE
                        }
                        airActive -> {
                            padIcon.visibility = View.GONE
                            hint.text = getString(if (caps.isPc) R.string.air_mouse_pc_hint else R.string.remote_air_mouse_pad_hint)
                            hint.visibility = View.VISIBLE
                        }
                        caps.isPc -> {
                            padIcon.visibility = View.GONE
                            hint.text = getString(R.string.quickpad_pc_touchpad_hint)
                            hint.visibility = View.VISIBLE
                        }
                        else -> {
                            padIcon.visibility = View.VISIBLE
                            hint.visibility = View.GONE
                        }
                    }
                }

                surface.addOnLayoutChangeListener { _, _, top, _, bottom, _, oldTop, _, oldBottom ->
                    if ((bottom - top) != (oldBottom - oldTop) && isQuickPadAirMouseActive()) {
                        refreshTouchpadOverlayUi()
                    }
                }

                scrollTogglePill.setOnClickListener {
                    it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    AirMouseEngine.cycleScrollWheelSide(prefs, targetDevice.id, caps.type)
                    refreshTouchpadOverlayUi()
                }
                onAirMouseUiRefresh = { refreshTouchpadOverlayUi() }

                // Integrated laptop-style Left / Right click zone at bottom of surface (multi-touch hold & drag)
                fun addIntegratedClickZone(
                    onLeftState: (Boolean) -> Unit,
                    onRightState: (Boolean) -> Unit,
                ) {
                    val zone = LinearLayout(this).apply {
                        orientation = LinearLayout.VERTICAL
                        layoutDirection = View.LAYOUT_DIRECTION_LTR
                        isMotionEventSplittingEnabled = true
                        layoutParams = FrameLayout.LayoutParams(
                            FrameLayout.LayoutParams.MATCH_PARENT,
                            dp(clickZoneHeightDp),
                            Gravity.BOTTOM,
                        ).apply {
                            val inset = (1.5f * d).toInt().coerceAtLeast(1)
                            setMargins(inset, 0, inset, inset)
                        }
                    }
                    zone.addView(View(this).apply {
                        setBackgroundColor(ColorUtil.withAlpha(theme.divider, 0xCC))
                        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1).coerceAtLeast(1))
                    })
                    val btnRow = LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL
                        isMotionEventSplittingEnabled = true
                        layoutParams = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            0,
                            1f,
                        )
                    }
                    fun makeZoneHalf(isLeft: Boolean, descRes: Int, onState: (Boolean) -> Unit): TextView {
                        val r = 20.5f * d
                        val radii = if (isLeft) {
                            floatArrayOf(0f, 0f, 0f, 0f, 0f, 0f, r, r)
                        } else {
                            floatArrayOf(0f, 0f, 0f, 0f, r, r, 0f, 0f)
                        }
                        fun styleHalf(v: TextView, pressed: Boolean) {
                            v.setTextColor(
                                if (pressed) theme.primaryText else ColorUtil.withAlpha(theme.secondaryText, 0x99),
                            )
                            v.background = GradientDrawable().apply {
                                cornerRadii = radii
                                setColor(
                                    if (pressed) ColorUtil.mix(theme.windowBg, accent, 0.28f)
                                    else ColorUtil.withAlpha(theme.circleBtnBg, 0x55),
                                )
                            }
                        }
                        return TextView(this).apply {
                            gravity = Gravity.CENTER
                            textSize = 13f
                            setTypeface(typeface, Typeface.BOLD)
                            contentDescription = getString(descRes)
                            isClickable = true
                            isFocusable = true
                            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)
                            styleHalf(this, false)
                            var held = false
                            setOnTouchListener { v, ev ->
                                when (ev.actionMasked) {
                                    android.view.MotionEvent.ACTION_DOWN -> {
                                        held = true
                                        v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                                        styleHalf(this, true)
                                        if (isQuickPadAirMouseActive()) airMouseHost.stabilizeForClick()
                                        onState(true)
                                        true
                                    }
                                    android.view.MotionEvent.ACTION_UP,
                                    android.view.MotionEvent.ACTION_CANCEL -> {
                                        if (held) {
                                            held = false
                                            styleHalf(this, false)
                                            onState(false)
                                        }
                                        true
                                    }
                                    else -> true
                                }
                            }
                        }
                    }
                    val leftHalf = makeZoneHalf(isLeft = true, descRes = R.string.remote_left, onState = onLeftState)
                    val rightHalf = makeZoneHalf(isLeft = false, descRes = R.string.pc_right_click_desc, onState = onRightState)
                    btnRow.addView(leftHalf)
                    btnRow.addView(View(this).apply {
                        setBackgroundColor(ColorUtil.withAlpha(theme.divider, 0xCC))
                        layoutParams = LinearLayout.LayoutParams(dp(1).coerceAtLeast(1), LinearLayout.LayoutParams.MATCH_PARENT)
                    })
                    btnRow.addView(rightHalf)
                    zone.addView(btnRow)
                    surface.addView(zone)
                    clickZoneView = zone
                    clickLeftBtn = leftHalf
                    clickRightBtn = rightHalf
                }

                // Touch-clutch helper so touching the pad pauses gyro aiming cleanly (matching MainActivity)
                fun updateAirClutch(ev: android.view.MotionEvent) {
                    if (!isQuickPadAirMouseActive()) return
                    when (ev.actionMasked) {
                        android.view.MotionEvent.ACTION_DOWN -> airMouseHost.setPaused(true, "qp_pad")
                        android.view.MotionEvent.ACTION_UP,
                        android.view.MotionEvent.ACTION_CANCEL -> {
                            airMouseHost.setPaused(false, "qp_pad")
                            airMouseHost.stabilizeForClick()
                        }
                    }
                }

                when {
                    caps.isPc -> {
                        val sink = pcSink()
                        val gesture = PcTouchpadGesture(
                            hid = sink,
                            density = d,
                            onDragLockChanged = { locked ->
                                dragLocked = locked
                                refreshTouchpadOverlayUi()
                            },
                            onMouseClick = {
                                if (isQuickPadAirMouseActive()) airMouseHost.stabilizeForClick()
                            },
                        )
                        pcTouchpad = gesture
                        dragLayer.setOnTouchListener { v, ev ->
                            updateAirClutch(ev)
                            gesture.onTouch(v, ev)
                        }
                        addIntegratedClickZone(
                            onLeftState = { down -> sink.setMouseButton(HidProtocol.MOUSE_LEFT, down) },
                            onRightState = { down -> sink.setMouseButton(HidProtocol.MOUSE_RIGHT, down) },
                        )
                    }
                    isShieldDev -> {
                        val mouse = ShieldMouseClient.getInstance(this)
                        shieldUnpaired = !DemoMode.isDemoDevice(targetDevice) && !mouse.isPaired(targetDevice.ip)
                        val gesture = ShieldTouchpadGesture(
                            mouse = mouse,
                            density = d,
                            hapticMovePx = 28f * d,
                            hapticEnabled = { TvStore.devBool(prefs, RemotePrefs.PREF_TOUCHPAD_HAPTIC, false) },
                        )
                        var shieldDragPaired = false
                        dragLayer.setOnTouchListener { v, ev ->
                            if (DemoMode.isDemoDevice(targetDevice)) return@setOnTouchListener true
                            if (ev.actionMasked == android.view.MotionEvent.ACTION_DOWN) {
                                shieldDragPaired = mouse.isPaired(targetDevice.ip)
                                if (shieldDragPaired) {
                                    maybeAutoSwitchLinkedTv()
                                    if (!mouse.isReadyFor(targetDevice.ip)) {
                                        mouse.connectIfPaired(targetDevice.ip)
                                    }
                                }
                            }
                            if (!shieldDragPaired) {
                                if (ev.actionMasked == android.view.MotionEvent.ACTION_UP) {
                                    Toast.makeText(this, getString(R.string.quickpad_shield_pair_toast), Toast.LENGTH_SHORT).show()
                                }
                                true
                            } else {
                                updateAirClutch(ev)
                                val handled = gesture.onTouch(v, ev)
                                if (ev.actionMasked == android.view.MotionEvent.ACTION_UP ||
                                    ev.actionMasked == android.view.MotionEvent.ACTION_CANCEL
                                ) {
                                    shieldDragPaired = false
                                }
                                handled
                            }
                        }
                        addIntegratedClickZone(
                            onLeftState = { down ->
                                if (DemoMode.isDemoDevice(targetDevice)) return@addIntegratedClickZone
                                if (mouse.isPaired(targetDevice.ip)) {
                                    if (down) {
                                        maybeAutoSwitchLinkedTv()
                                        if (!mouse.isReadyFor(targetDevice.ip)) {
                                            mouse.connectIfPaired(targetDevice.ip)
                                        }
                                    }
                                    mouse.button(com.nic.lgpower.devices.androidtv.ShieldMouseProto.BTN_LEFT, down)
                                } else if (down) {
                                    Toast.makeText(this, getString(R.string.quickpad_shield_pair_toast), Toast.LENGTH_SHORT).show()
                                }
                            },
                            onRightState = { down ->
                                if (DemoMode.isDemoDevice(targetDevice)) return@addIntegratedClickZone
                                if (mouse.isPaired(targetDevice.ip)) {
                                    if (down) {
                                        maybeAutoSwitchLinkedTv()
                                        if (!mouse.isReadyFor(targetDevice.ip)) {
                                            mouse.connectIfPaired(targetDevice.ip)
                                        }
                                    }
                                    mouse.button(com.nic.lgpower.devices.androidtv.ShieldMouseProto.BTN_RIGHT, down)
                                } else if (down) {
                                    Toast.makeText(this, getString(R.string.quickpad_shield_pair_toast), Toast.LENGTH_SHORT).show()
                                }
                            },
                        )
                    }
                    else -> {
                        // Reuse the warm LG WebOsClient (active or pinnedTarget) without switching active device!
                        val webOs = lgWebOsClientFor(targetDevice)
                        if (!DemoMode.isDemoDevice(targetDevice)) {
                            AppExecutors.io { webOs.warmCommandAndPointer() }
                        }
                        val gesture = LgTouchpadGesture(
                            client = webOs,
                            density = d,
                            hapticMovePx = 28f * d,
                            hapticEnabled = { TvStore.devBool(prefs, RemotePrefs.PREF_TOUCHPAD_HAPTIC, false) },
                        )
                        dragLayer.setOnTouchListener { v, ev ->
                            if (DemoMode.isDemoDevice(targetDevice)) return@setOnTouchListener true
                            updateAirClutch(ev)
                            gesture.onTouch(v, ev)
                        }
                    }
                }
                refreshTouchpadOverlayUi()
                padHost.addView(surface)
            }
        }
    }

    internal fun fireAction(action: QuickAccessPrefs.MiniAction) {
        val dev = targetDevice
        val devId = dev.id
        AppExecutors.forDevice(devId) {
            val outcome = QuickActionExecutor.executeAction(this, prefs, devId, action)
            runOnUiThread {
                if (!isFinishing && !isDestroyed && targetDevice.id == devId) {
                    if (outcome.ok) {
                        setHeaderStatus(getString(R.string.quickpad_connected_fmt, caps.displayLabel), WidgetConnectionStatus.COLOR_CONNECTED)
                    } else {
                        setHeaderStatus(getString(R.string.quickpad_not_connected_retry), WidgetConnectionStatus.COLOR_DISCONNECTED)
                        if (outcome.message != null) {
                            Toast.makeText(this, outcome.message, Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            }
        }
    }

    companion object {
        const val EXTRA_TARGET_ID = "target_id"
        const val EXTRA_START_MODE = "start_mode"

        fun createIntent(
            context: Context,
            targetDeviceId: String = "",
            startMode: QuickAccessPrefs.PadStartMode = QuickAccessPrefs.PadStartMode.AUTO,
        ): Intent = Intent(context.applicationContext, QuickPadActivity::class.java).apply {
            putExtra(EXTRA_TARGET_ID, targetDeviceId)
            putExtra(EXTRA_START_MODE, startMode.id)
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_CLEAR_TOP or
                Intent.FLAG_ACTIVITY_SINGLE_TOP or
                Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS
        }
    }
}
