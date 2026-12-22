package com.nic.lgpower.ui.quickpad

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
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.doAfterTextChanged
import com.nic.lgpower.R
import com.nic.lgpower.core.AppExecutors
import com.nic.lgpower.core.AppPrefs
import com.nic.lgpower.core.DeviceCapabilities
import com.nic.lgpower.core.HeadlessIdleReaper
import com.nic.lgpower.core.RemotePrefs
import com.nic.lgpower.core.TvStore
import com.nic.lgpower.core.network.HomeNetworkDetector
import com.nic.lgpower.devices.androidtv.ShieldClient
import com.nic.lgpower.devices.androidtv.ShieldMouseClient
import com.nic.lgpower.devices.TvHdmiLink
import com.nic.lgpower.devices.pc.BluetoothHidClient
import com.nic.lgpower.devices.pc.HidProtocol
import com.nic.lgpower.devices.pc.PcInputSink
import com.nic.lgpower.devices.pc.PcShortcutStore
import com.nic.lgpower.devices.pc.WifiPcClient
import com.nic.lgpower.devices.pc.WifiPcProto
import com.nic.lgpower.devices.roku.RokuClient
import com.nic.lgpower.devices.samsung.SamsungTvClient
import com.nic.lgpower.devices.webos.WebOsClient
import com.nic.lgpower.quickaccess.QuickAccessPrefs
import com.nic.lgpower.quickaccess.QuickActionExecutor
import com.nic.lgpower.ui.gestures.PcTouchpadGesture
import com.nic.lgpower.ui.gestures.LgTouchpadGesture
import com.nic.lgpower.ui.gestures.ShieldTouchpadGesture
import com.nic.lgpower.ui.gestures.SwipePadGesture
import com.nic.lgpower.ui.main.MainActivity
import com.nic.lgpower.ui.theme.ColorUtil
import com.nic.lgpower.ui.theme.IconRenderer
import com.nic.lgpower.ui.theme.ThemeConfig
import com.nic.lgpower.ui.theme.ThemeManager
import com.nic.lgpower.ui.views.PcKeyEditText
import com.nic.lgpower.ui.views.UiKit
import com.nic.lgpower.ui.views.WrapLayout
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
class QuickPadActivity : AppCompatActivity() {

    internal enum class PadMode(val label: String) {
        TOUCHPAD("Trackpad"),
        SWIPE("Swipe Pad"),
        DPAD("D-Pad"),
        KEYBOARD("Keyboard"),
        SHORTCUTS("Keys"),
        APPS("Apps"),
        INPUTS("Inputs"),
    }

    internal val prefs by lazy { AppPrefs.get(this) }
    internal lateinit var targetDevice: TvStore.Tv
    internal lateinit var caps: DeviceCapabilities
    internal lateinit var availableModes: List<PadMode>
    internal var activeMode: PadMode = PadMode.DPAD

    private lateinit var modeTabsRow: LinearLayout
    internal lateinit var padHost: FrameLayout
    internal lateinit var mouseBtnRow: LinearLayout
    private var pcTouchpad: PcTouchpadGesture? = null
    private var statusBadge: TextView? = null
    private var statusDot: View? = null
    internal var activeKeyboardInput: PcKeyEditText? = null
    private var btStateCallback: ((BluetoothHidClient.State) -> Unit)? = null
    private var wifiStateCallback: ((WifiPcClient.State) -> Unit)? = null
    private var shieldMouseCallback: ((Boolean) -> Unit)? = null
    private var lgClientCache: Pair<String, WebOsClient>? = null

    private fun lgWebOsClientFor(dev: TvStore.Tv): WebOsClient {
        val cached = lgClientCache
        if (cached != null && cached.first == dev.id) return cached.second
        val isActive = dev.id == TvStore.activeId(prefs)
        val created = if (isActive) WebOsClient(this) else WebOsClient(this, pinnedTarget = dev)
        lgClientCache = dev.id to created
        return created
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
            pcTouchpad?.cancelActiveState()
            detachPcStateListeners()
            lgClientCache = null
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
            warmTargetConnection()
            return
        }
        val desired = pickInitialMode(requested)
        if (desired != activeMode) {
            if (activeMode == PadMode.KEYBOARD) hideSoftKeyboard()
            activeMode = desired
            val theme = ThemeManager.getActiveTheme(this)
            renderModeTabs(theme)
            renderPadSurface(theme)
        }
    }

    override fun onStart() {
        super.onStart()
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

    override fun onPause() {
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
        super.onStop()
        detachPcStateListeners()
        hideSoftKeyboard()
        pcTouchpad?.cancelActiveState()
    }

    private fun detachPcStateListeners() {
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
                    if (dev.ip.isNotBlank() && dev.clientKey.isNotBlank()) {
                        if (forceReconnect) {
                            wifi.connect(dev.ip, dev.clientKey, dev.name)
                            wifi.reconnectNow()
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
                        if (!isFinishing && !isDestroyed && targetDevice.id == dev.id) {
                            when (probeRes) {
                                WebOsClient.Result.Success -> {
                                    setHeaderStatus(getString(R.string.quickpad_connected_fmt, "LG TV"), WidgetConnectionStatus.COLOR_CONNECTED)
                                    HomeNetworkDetector.recordHomeNetwork(this, prefs)
                                    WidgetConnectionStatus.recordResult(this, dev.id, connected = true)
                                }
                                WebOsClient.Result.NeedsPairing -> {
                                    setHeaderStatus(getString(R.string.quickpad_accept_pairing_tv), WidgetConnectionStatus.COLOR_PAIRING)
                                    WidgetConnectionStatus.recordResult(this, dev.id, connected = false)
                                }
                                is WebOsClient.Result.Error -> {
                                    setHeaderStatus(getString(R.string.quickpad_not_connected_retry), WidgetConnectionStatus.COLOR_DISCONNECTED)
                                    WidgetConnectionStatus.recordResult(this, dev.id, connected = false)
                                }
                            }
                        }
                    }
                }
            }
            TvStore.isShield(dev) -> {
                val mouse = ShieldMouseClient.getInstance(this)
                val cb: (Boolean) -> Unit = { ready ->
                    runOnUiThread {
                        if (!isFinishing && !isDestroyed && targetDevice.id == dev.id) {
                            if (ready || ShieldClient.isConnectedTo(dev.ip)) {
                                setHeaderStatus(getString(R.string.quickpad_connected_fmt, "NVIDIA Shield"), WidgetConnectionStatus.COLOR_CONNECTED)
                                WidgetConnectionStatus.recordResult(this, dev.id, connected = true)
                            }
                        }
                    }
                }
                shieldMouseCallback = cb
                mouse.addConnectionListener(cb)
                if (!forceReconnect && (mouse.isReadyFor(dev.ip) || ShieldClient.isConnectedTo(dev.ip))) {
                    setHeaderStatus(getString(R.string.quickpad_connected_fmt, "NVIDIA Shield"), WidgetConnectionStatus.COLOR_CONNECTED)
                } else {
                    setHeaderStatus(getString(R.string.quickpad_connecting_fmt, "Shield"), WidgetConnectionStatus.COLOR_CONNECTING)
                }
                AppExecutors.io {
                    val shield = if (dev.id == TvStore.activeId(prefs)) {
                        ShieldClient(this)
                    } else {
                        ShieldClient(this, pinnedTarget = dev)
                    }
                    if (forceReconnect) {
                        shield.disconnect()
                        mouse.disconnect()
                    }
                    shield.resumeConnection(forceStart = true)
                    mouse.connectIfPaired(dev.ip)
                    val ready = shield.ensureReady(2_500L) || mouse.isReadyFor(dev.ip)
                    runOnUiThread {
                        if (!isFinishing && !isDestroyed && targetDevice.id == dev.id) {
                            if (ready) {
                                setHeaderStatus(getString(R.string.quickpad_connected_fmt, "NVIDIA Shield"), WidgetConnectionStatus.COLOR_CONNECTED)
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
            TvStore.isAndroidTv(dev) -> {
                if (!forceReconnect && ShieldClient.isConnectedTo(dev.ip)) {
                    setHeaderStatus(getString(R.string.quickpad_connected_fmt, "Android TV"), WidgetConnectionStatus.COLOR_CONNECTED)
                } else {
                    setHeaderStatus(getString(R.string.quickpad_connecting_fmt, "Android TV"), WidgetConnectionStatus.COLOR_CONNECTING)
                }
                AppExecutors.io {
                    val shield = if (dev.id == TvStore.activeId(prefs)) {
                        ShieldClient(this)
                    } else {
                        ShieldClient(this, pinnedTarget = dev)
                    }
                    if (forceReconnect) shield.disconnect()
                    val ready = shield.ensureReady(2_500L)
                    runOnUiThread {
                        if (!isFinishing && !isDestroyed && targetDevice.id == dev.id) {
                            if (ready) {
                                setHeaderStatus(getString(R.string.quickpad_connected_fmt, "Android TV"), WidgetConnectionStatus.COLOR_CONNECTED)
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
            TvStore.isSamsung(dev) -> {
                if (!forceReconnect && SamsungTvClient.isConnectedTo(dev.ip)) {
                    setHeaderStatus(getString(R.string.quickpad_connected_fmt, "Samsung TV"), WidgetConnectionStatus.COLOR_CONNECTED)
                } else {
                    setHeaderStatus(getString(R.string.quickpad_connecting_fmt, "Samsung TV"), WidgetConnectionStatus.COLOR_CONNECTING)
                }
                AppExecutors.io {
                    val samsung = if (dev.id == TvStore.activeId(prefs)) {
                        SamsungTvClient(this)
                    } else {
                        SamsungTvClient(this, pinnedTarget = dev)
                    }
                    if (forceReconnect) SamsungTvClient.resetConnection()
                    val info = samsung.probeInfo(timeoutMs = 1_500)
                    val online = SamsungTvClient.isConnectedTo(dev.ip) || (info != null && !info.isStandby)
                    runOnUiThread {
                        if (!isFinishing && !isDestroyed && targetDevice.id == dev.id) {
                            if (online) {
                                setHeaderStatus(getString(R.string.quickpad_connected_fmt, "Samsung TV"), WidgetConnectionStatus.COLOR_CONNECTED)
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
            TvStore.isRoku(dev) -> {
                setHeaderStatus(getString(R.string.quickpad_connecting_fmt, "Roku"), WidgetConnectionStatus.COLOR_CONNECTING)
                AppExecutors.io {
                    val info = RokuClient(this).probeInfo(dev.ip)
                    val online = info?.isPoweredOn == true
                    runOnUiThread {
                        if (!isFinishing && !isDestroyed && targetDevice.id == dev.id) {
                            if (online) {
                                setHeaderStatus(getString(R.string.quickpad_connected_fmt, "Roku"), WidgetConnectionStatus.COLOR_CONNECTED)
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
            TvStore.isFireTv(dev) || TvStore.isVizio(dev) || TvStore.isSony(dev) ||
                TvStore.isKodi(dev) || TvStore.isPlex(dev) || TvStore.isJellyfin(dev) -> {
                val brand = caps.displayLabel
                setHeaderStatus(getString(R.string.quickpad_connecting_fmt, brand), WidgetConnectionStatus.COLOR_CONNECTING)
                AppExecutors.io {
                    val (statusText, statusColor, connected) = when (dev.type) {
                        TvStore.TYPE_FIRE_TV -> {
                            if (com.nic.lgpower.devices.firetv.FireTvClient.isConnectedTo(dev.ip)) {
                                Triple(getString(R.string.quickpad_connected_fmt, brand), WidgetConnectionStatus.COLOR_CONNECTED, true)
                            } else when (com.nic.lgpower.devices.firetv.FireTvClient(this, pinnedTarget = dev).probe()) {
                                is com.nic.lgpower.devices.androidtv.ShieldAdbClient.ProbeResult.Connected ->
                                    Triple(getString(R.string.quickpad_connected_fmt, brand), WidgetConnectionStatus.COLOR_CONNECTED, true)
                                is com.nic.lgpower.devices.androidtv.ShieldAdbClient.ProbeResult.AuthRejected ->
                                    Triple(getString(R.string.quickpad_accept_adb_fire_tv), WidgetConnectionStatus.COLOR_PAIRING, false)
                                else ->
                                    Triple(getString(R.string.quickpad_not_connected_retry), WidgetConnectionStatus.COLOR_DISCONNECTED, false)
                            }
                        }
                        TvStore.TYPE_VIZIO -> {
                            val on = com.nic.lgpower.devices.vizio.VizioClient(this, pinnedTarget = dev).probePowerMode() == true
                            if (on) Triple(getString(R.string.quickpad_connected_fmt, brand), WidgetConnectionStatus.COLOR_CONNECTED, true)
                            else Triple(getString(R.string.quickpad_not_connected_retry), WidgetConnectionStatus.COLOR_DISCONNECTED, false)
                        }
                        TvStore.TYPE_SONY -> {
                            val on = com.nic.lgpower.devices.sony.SonyClient(this, pinnedTarget = dev).getPowerStatus() == true
                            if (on) Triple(getString(R.string.quickpad_connected_fmt, brand), WidgetConnectionStatus.COLOR_CONNECTED, true)
                            else Triple(getString(R.string.quickpad_not_connected_retry), WidgetConnectionStatus.COLOR_DISCONNECTED, false)
                        }
                        TvStore.TYPE_KODI -> {
                            when (com.nic.lgpower.devices.kodi.KodiClient(this, pinnedTarget = dev).ping()) {
                                is com.nic.lgpower.core.CommandResult.Success ->
                                    Triple(getString(R.string.quickpad_connected_fmt, brand), WidgetConnectionStatus.COLOR_CONNECTED, true)
                                is com.nic.lgpower.core.CommandResult.NeedsPairing ->
                                    Triple(getString(R.string.quickpad_check_kodi_login), WidgetConnectionStatus.COLOR_PAIRING, false)
                                else ->
                                    Triple(getString(R.string.quickpad_not_connected_retry), WidgetConnectionStatus.COLOR_DISCONNECTED, false)
                            }
                        }
                        TvStore.TYPE_PLEX -> {
                            val ok = com.nic.lgpower.devices.plex.PlexClient(this, pinnedTarget = dev).pollTimeline() != null
                            if (ok) Triple(getString(R.string.quickpad_connected_fmt, brand), WidgetConnectionStatus.COLOR_CONNECTED, true)
                            else Triple(getString(R.string.quickpad_open_plex_player), WidgetConnectionStatus.COLOR_DISCONNECTED, false)
                        }
                        TvStore.TYPE_JELLYFIN -> {
                            val (sessions, res) = com.nic.lgpower.devices.jellyfin.JellyfinClient(this, pinnedTarget = dev).listControllableSessions()
                            when {
                                res is com.nic.lgpower.core.CommandResult.Success && sessions.isNotEmpty() ->
                                    Triple(getString(R.string.quickpad_connected_fmt, brand), WidgetConnectionStatus.COLOR_CONNECTED, true)
                                res is com.nic.lgpower.core.CommandResult.NeedsPairing ->
                                    Triple(getString(R.string.quickpad_check_jellyfin_login), WidgetConnectionStatus.COLOR_PAIRING, false)
                                else ->
                                    Triple(getString(R.string.quickpad_no_jellyfin_player), WidgetConnectionStatus.COLOR_DISCONNECTED, false)
                            }
                        }
                        else -> Triple(getString(R.string.quickpad_not_connected_retry), WidgetConnectionStatus.COLOR_DISCONNECTED, false)
                    }
                    runOnUiThread {
                        if (!isFinishing && !isDestroyed && targetDevice.id == dev.id) {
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
        val theme = ThemeManager.getActiveTheme(this)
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
            val imeVisible = insets.isVisible(WindowInsetsCompat.Type.ime())
            v.setPadding(sys.left, sys.top, sys.right, maxOf(sys.bottom, ime.bottom))
            sheet.setPadding(dp(16), dp(10), dp(16), if (imeVisible) dp(10) else dp(18))
            insets
        }

        sheet.addView(UiKit.sheetHandle(this, ColorUtil.withAlpha(theme.secondaryText, 0x55), bottomMarginDp = 10))

        // Header: Transport Icon + Device Name + Live Connection Status + Open App + Close
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), 0, dp(2), dp(10))
        }
        val titleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener { warmTargetConnection(forceReconnect = true) }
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
        val transportTint = if (TvStore.isBtPc(targetDevice)) 0xFF5AC8FA.toInt() else 0xFF34C759.toInt()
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

        val openAppPill = TextView(this).apply {
            text = "Open App"
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            setTextColor(theme.primaryText)
            background = UiKit.roundedBg(theme.circleBtnBg, 99f * d)
            setPadding(dp(12), dp(7), dp(12), dp(7))
            setOnClickListener {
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
            imageTintList = ColorStateList.valueOf(theme.secondaryText)
            background = null
            contentDescription = getString(R.string.common_close)
            layoutParams = LinearLayout.LayoutParams(dp(36), dp(36)).apply { marginStart = dp(6) }
            setOnClickListener { finishAndRemoveTask() }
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
        val adaptivePadHeight = minOf(
            dp(250),
            (resources.displayMetrics.heightPixels * 0.38f).toInt().coerceAtLeast(dp(124)),
        )
        padHost = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                adaptivePadHeight,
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
                contentDescription = act.labelFor(caps)
                background = UiKit.roundedBg(theme.circleBtnBg, 14f * d)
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
                else -> mode.label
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
                dp(250)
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
                    background = UiKit.roundedBg(theme.windowBg, 20f * d, strokeWidthPx = dp(1), strokeColor = theme.divider)
                    layoutParams = FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT,
                        FrameLayout.LayoutParams.MATCH_PARENT,
                    )
                }
                surface.addView(TextView(this).apply {
                    text = "Swipe to navigate · Tap for OK"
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
                val surface = FrameLayout(this).apply {
                    background = UiKit.roundedBg(theme.windowBg, 20f * d, strokeWidthPx = dp(1), strokeColor = theme.divider)
                    layoutParams = FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT,
                        FrameLayout.LayoutParams.MATCH_PARENT,
                    )
                }
                val hint = TextView(this).apply {
                    text = if (caps.isPc) "1-finger move · Tap click · 2-finger scroll / right-click" else "Drag to move cursor · Tap to click · 2-finger scroll"
                    textSize = 12.5f
                    gravity = Gravity.CENTER
                    setTextColor(ColorUtil.withAlpha(theme.secondaryText, 0xAA))
                    setPadding(dp(16), 0, dp(16), 0)
                    layoutParams = FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.WRAP_CONTENT,
                        FrameLayout.LayoutParams.WRAP_CONTENT,
                        Gravity.CENTER,
                    )
                }
                surface.addView(hint)

                when {
                    caps.isPc -> {
                        val sink = pcSink()
                        val gesture = PcTouchpadGesture(
                            hid = sink,
                            density = d,
                            onDragLockChanged = { locked ->
                                hint.text = getString(if (locked) R.string.quickpad_dragging_release else R.string.quickpad_pc_touchpad_hint)
                            },
                        )
                        pcTouchpad = gesture
                        surface.setOnTouchListener { v, ev -> gesture.onTouch(v, ev) }
                        addMouseClickButtons(
                            theme = theme,
                            onLeft = { sink.click(HidProtocol.MOUSE_LEFT) },
                            onRight = { sink.click(HidProtocol.MOUSE_RIGHT) },
                        )
                    }
                    TvStore.isShield(targetDevice) -> {
                        val mouse = ShieldMouseClient.getInstance(this)
                        val paired = mouse.isPaired(targetDevice.ip)
                        if (!paired) {
                            hint.text = getString(R.string.quickpad_shield_pair_hint)
                        }
                        val gesture = ShieldTouchpadGesture(
                            mouse = mouse,
                            density = d,
                            hapticMovePx = 28f * d,
                            hapticEnabled = { TvStore.devBool(prefs, RemotePrefs.PREF_TOUCHPAD_HAPTIC, false) },
                        )
                        surface.setOnTouchListener { v, ev ->
                            if (!mouse.isPaired(targetDevice.ip)) {
                                if (ev.actionMasked == android.view.MotionEvent.ACTION_UP) {
                                    Toast.makeText(this, getString(R.string.quickpad_shield_pair_toast), Toast.LENGTH_SHORT).show()
                                }
                                true
                            } else {
                                if (ev.actionMasked == android.view.MotionEvent.ACTION_DOWN) maybeAutoSwitchLinkedTv()
                                gesture.onTouch(v, ev)
                            }
                        }
                        addMouseClickButtons(
                            theme = theme,
                            onLeft = {
                                if (mouse.isPaired(targetDevice.ip)) {
                                    maybeAutoSwitchLinkedTv()
                                    mouse.click(com.nic.lgpower.devices.androidtv.ShieldMouseProto.BTN_LEFT)
                                } else {
                                    Toast.makeText(this, getString(R.string.quickpad_shield_pair_toast), Toast.LENGTH_SHORT).show()
                                }
                            },
                            onRight = {
                                if (mouse.isPaired(targetDevice.ip)) {
                                    maybeAutoSwitchLinkedTv()
                                    mouse.click(com.nic.lgpower.devices.androidtv.ShieldMouseProto.BTN_RIGHT)
                                } else {
                                    Toast.makeText(this, getString(R.string.quickpad_shield_pair_toast), Toast.LENGTH_SHORT).show()
                                }
                            },
                        )
                    }
                    else -> {
                        // Reuse the warm LG WebOsClient (active or pinnedTarget) without switching active device!
                        val webOs = lgWebOsClientFor(targetDevice)
                        AppExecutors.io { webOs.warmCommandAndPointer() }
                        val gesture = LgTouchpadGesture(
                            client = webOs,
                            density = d,
                            hapticMovePx = 28f * d,
                            hapticEnabled = { TvStore.devBool(prefs, RemotePrefs.PREF_TOUCHPAD_HAPTIC, false) },
                        )
                        surface.setOnTouchListener { v, ev -> gesture.onTouch(v, ev) }
                    }
                }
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
