package com.nic.lgpower.quickaccess

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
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
import com.nic.lgpower.core.DeviceCapabilities
import com.nic.lgpower.core.HeadlessIdleReaper
import com.nic.lgpower.core.HomeNetworkDetector
import com.nic.lgpower.core.TvStore
import com.nic.lgpower.devices.androidtv.ShieldClient
import com.nic.lgpower.devices.androidtv.ShieldMouseClient
import com.nic.lgpower.devices.androidtv.ShieldSwipePadGesture
import com.nic.lgpower.devices.pc.BluetoothHidClient
import com.nic.lgpower.devices.pc.HidProtocol
import com.nic.lgpower.devices.pc.PcInputSink
import com.nic.lgpower.devices.pc.PcShortcutStore
import com.nic.lgpower.devices.pc.PcTouchpadGesture
import com.nic.lgpower.devices.pc.WifiPcClient
import com.nic.lgpower.devices.roku.RokuClient
import com.nic.lgpower.devices.samsung.SamsungTvClient
import com.nic.lgpower.devices.webos.WebOsClient
import com.nic.lgpower.ui.main.MainActivity
import com.nic.lgpower.ui.theme.ColorUtil
import com.nic.lgpower.ui.theme.IconRenderer
import com.nic.lgpower.ui.theme.ThemeConfig
import com.nic.lgpower.ui.theme.ThemeManager
import com.nic.lgpower.ui.views.PcKeyEditText
import com.nic.lgpower.ui.views.ShieldTouchpadGesture
import com.nic.lgpower.ui.views.TouchpadGesture
import com.nic.lgpower.ui.views.UiKit
import com.nic.lgpower.ui.views.WrapLayout
import org.json.JSONArray

/**
 * Lightweight floating bottom-sheet overlay launched directly from Home-Screen Widgets,
 * the Notification Mini-Remote, and Quick Settings Tiles — without loading full [MainActivity].
 *
 * Adapts available tabs automatically via [DeviceCapabilities]:
 * - **PC:** `Trackpad`, `Keyboard` (direct typing + quick keys), `Keys` (saved PC shortcuts),
 *   and `Apps` (pinned PC Apps & Steam Games on Wi-Fi PC).
 * - **TVs / Streamers:** `Touchpad` (LG/Shield), `Swipe Pad`, `D-Pad`, and `Apps` (saved app shortcuts).
 */
class QuickPadActivity : AppCompatActivity() {

    private enum class PadMode(val label: String) {
        TOUCHPAD("Trackpad"),
        SWIPE("Swipe Pad"),
        DPAD("D-Pad"),
        KEYBOARD("Keyboard"),
        SHORTCUTS("Keys"),
        APPS("Apps"),
    }

    private val prefs by lazy { getSharedPreferences("webos", MODE_PRIVATE) }
    private lateinit var targetDevice: TvStore.Tv
    private lateinit var caps: DeviceCapabilities
    private lateinit var availableModes: List<PadMode>
    private var activeMode: PadMode = PadMode.DPAD

    private lateinit var modeTabsRow: LinearLayout
    private lateinit var padHost: FrameLayout
    private lateinit var mouseBtnRow: LinearLayout
    private var pcTouchpad: PcTouchpadGesture? = null
    private var statusBadge: TextView? = null
    private var statusDot: View? = null
    private var activeKeyboardInput: PcKeyEditText? = null
    private var btStateCallback: ((BluetoothHidClient.State) -> Unit)? = null
    private var wifiStateCallback: ((WifiPcClient.State) -> Unit)? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Edge-to-edge ensures IME (soft keyboard) & system-bar insets are always delivered
        // reliably across Android 10-16 so the keyboard pushes the sheet up instead of covering it.
        WindowCompat.setDecorFitsSystemWindows(window, false)

        val configuredTargetId = intent.getStringExtra(EXTRA_TARGET_ID).orEmpty()
        val resolved = QuickAccessPrefs.resolveControllableDevice(prefs, configuredTargetId)
        if (resolved == null) {
            Toast.makeText(this, "No controllable device saved", Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        targetDevice = resolved
        caps = DeviceCapabilities.forDevice(resolved)
        val savedApps = loadSavedAppsForTarget()

        availableModes = buildList {
            if (caps.supportsPointerTouchpad) add(PadMode.TOUCHPAD)
            if (caps.supportsSwipePad) add(PadMode.SWIPE)
            if (caps.supportsTvNav) add(PadMode.DPAD)
            if (caps.isPc) {
                add(PadMode.KEYBOARD)
                add(PadMode.SHORTCUTS)
            }
            if (caps.supportsAppShortcuts && savedApps.isNotEmpty()) {
                add(PadMode.APPS)
            }
        }.ifEmpty { listOf(PadMode.DPAD) }

        val requested = QuickAccessPrefs.PadStartMode.fromId(intent.getStringExtra(EXTRA_START_MODE))
        activeMode = pickInitialMode(requested)

        buildUi()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val configuredTargetId = intent.getStringExtra(EXTRA_TARGET_ID).orEmpty()
        val resolved = QuickAccessPrefs.resolveControllableDevice(prefs, configuredTargetId)
        val requested = QuickAccessPrefs.PadStartMode.fromId(intent.getStringExtra(EXTRA_START_MODE))
        if (resolved != null && resolved.id != targetDevice.id) {
            detachPcStateListeners()
            targetDevice = resolved
            caps = DeviceCapabilities.forDevice(resolved)
            val savedApps = loadSavedAppsForTarget()
            availableModes = buildList {
                if (caps.supportsPointerTouchpad) add(PadMode.TOUCHPAD)
                if (caps.supportsSwipePad) add(PadMode.SWIPE)
                if (caps.supportsTvNav) add(PadMode.DPAD)
                if (caps.isPc) {
                    add(PadMode.KEYBOARD)
                    add(PadMode.SHORTCUTS)
                }
                if (caps.supportsAppShortcuts && savedApps.isNotEmpty()) {
                    add(PadMode.APPS)
                }
            }.ifEmpty { listOf(PadMode.DPAD) }
            activeMode = pickInitialMode(requested)
            buildUi()
            warmTargetConnection()
            return
        }
        val desired = pickInitialMode(requested)
        if (desired != activeMode) {
            activeMode = desired
            val theme = ThemeManager.getActiveTheme(this)
            renderModeTabs(theme)
            renderPadSurface(theme)
        }
    }

    override fun onStart() {
        super.onStart()
        HeadlessIdleReaper.onUiStarted(this)
        warmTargetConnection()
    }

    override fun onStop() {
        super.onStop()
        detachPcStateListeners()
        hideSoftKeyboard()
        pcTouchpad?.cancelActiveState()
        HeadlessIdleReaper.onUiStopped(this)
    }

    private fun detachPcStateListeners() {
        btStateCallback?.let { cb ->
            val bt = BluetoothHidClient.getInstance(this)
            if (bt.onStateChanged === cb) bt.onStateChanged = null
            bt.setKeepActive(false)
            btStateCallback = null
        }
        wifiStateCallback?.let { cb ->
            val wifi = WifiPcClient.getInstance(this)
            if (wifi.onStateChanged === cb) wifi.onStateChanged = null
            wifiStateCallback = null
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

    private fun pcSink(): PcInputSink = if (TvStore.isWifiPc(targetDevice)) {
        WifiPcClient.getInstance(this)
    } else {
        BluetoothHidClient.getInstance(this)
    }

    private fun setHeaderStatus(text: String, dotColor: Int) {
        statusBadge?.text = text
        statusDot?.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(dotColor)
        }
    }

    private fun applyBtOverlayState(st: BluetoothHidClient.State) {
        when (st) {
            is BluetoothHidClient.State.Connected ->
                setHeaderStatus("Connected · Bluetooth PC", 0xFF4CAF50.toInt())
            BluetoothHidClient.State.Connecting ->
                setHeaderStatus("Connecting via Bluetooth…", 0xFF888888.toInt())
            BluetoothHidClient.State.BluetoothOff ->
                setHeaderStatus("Bluetooth is off", 0xFFF44336.toInt())
            BluetoothHidClient.State.NeedsPermission ->
                setHeaderStatus("Bluetooth permission required — open app", 0xFFF44336.toInt())
            is BluetoothHidClient.State.NotPaired ->
                setHeaderStatus("Not paired — tap Open App to pair", 0xFFFF9800.toInt())
            BluetoothHidClient.State.Unsupported ->
                setHeaderStatus("Bluetooth HID requires Android 9+", 0xFFF44336.toInt())
            BluetoothHidClient.State.Disconnected ->
                setHeaderStatus("Not connected · Tap to retry", 0xFFF44336.toInt())
        }
    }

    private fun applyWifiOverlayState(st: WifiPcClient.State) {
        when (st) {
            is WifiPcClient.State.Connected ->
                setHeaderStatus("Connected · Wi-Fi PC", 0xFF4CAF50.toInt())
            WifiPcClient.State.Connecting ->
                setHeaderStatus("Connecting to Wi-Fi PC…", 0xFF888888.toInt())
            WifiPcClient.State.NeedsPairing ->
                setHeaderStatus("Pairing required — tap Open App", 0xFFFF9800.toInt())
            WifiPcClient.State.Disconnected ->
                setHeaderStatus("Not connected · Tap to retry", 0xFFF44336.toInt())
        }
    }

    private fun warmTargetConnection() {
        val dev = targetDevice
        detachPcStateListeners()
        when {
            TvStore.isWifiPc(dev) -> {
                val wifi = WifiPcClient.getInstance(this)
                val cb: (WifiPcClient.State) -> Unit = { st ->
                    runOnUiThread {
                        if (!isFinishing && TvStore.isWifiPc(targetDevice)) {
                            applyWifiOverlayState(st)
                            if (st is WifiPcClient.State.Connected) {
                                HomeNetworkDetector.recordHomeNetwork(this, prefs)
                            }
                        }
                    }
                }
                wifiStateCallback = cb
                wifi.onStateChanged = cb
                applyWifiOverlayState(wifi.state())
                AppExecutors.io {
                    if (!wifi.isConnected() && dev.ip.isNotBlank() && dev.clientKey.isNotBlank()) {
                        wifi.connect(dev.ip, dev.clientKey, dev.name)
                    }
                }
            }
            TvStore.isBtPc(dev) -> {
                val bt = BluetoothHidClient.getInstance(this)
                val cb: (BluetoothHidClient.State) -> Unit = { st ->
                    runOnUiThread {
                        if (!isFinishing && TvStore.isBtPc(targetDevice)) {
                            applyBtOverlayState(st)
                        }
                    }
                }
                btStateCallback = cb
                bt.setKeepActive(true)
                bt.onStateChanged = cb
                val cur = bt.state()
                if (cur is BluetoothHidClient.State.Connected &&
                    (dev.ip.isBlank() || cur.address.equals(dev.ip, ignoreCase = true))
                ) {
                    applyBtOverlayState(cur)
                } else {
                    setHeaderStatus("Connecting via Bluetooth…", 0xFF888888.toInt())
                    AppExecutors.io {
                        if (!isFinishing && TvStore.isBtPc(targetDevice) && dev.ip.isNotBlank()) {
                            bt.start(dev.ip)
                        }
                    }
                }
            }
            TvStore.isLgTv(dev) && dev.id == TvStore.activeId(prefs) -> {
                AppExecutors.io {
                    val client = WebOsClient(this)
                    client.resetConnection()
                    if (activeMode == PadMode.TOUCHPAD) client.warmPointerSession()
                }
            }
            TvStore.isShield(dev) && activeMode == PadMode.TOUCHPAD -> {
                AppExecutors.io {
                    ShieldMouseClient.getInstance(this).connectIfPaired(dev.ip)
                }
            }
        }
    }

    private fun buildUi() {
        val theme = ThemeManager.getActiveTheme(this)
        val d = resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()

        val outer = FrameLayout(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            )
            setOnClickListener { finishAndRemoveTask() }
        }

        val sheet = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = UiKit.sheetSurfaceBg(theme.surfaceBg, 24f * d)
            setPadding(dp(16), dp(10), dp(16), dp(16))
            isClickable = true
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM,
            )
        }

        // Lift the entire floating sheet cleanly above both the navigation bar and the soft keyboard (IME)
        ViewCompat.setOnApplyWindowInsetsListener(outer) { v, insets ->
            val sys = insets.getInsets(WindowInsetsCompat.Type.systemBars())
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
            if (caps.isPc) {
                setOnClickListener { warmTargetConnection() }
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
        val transportTint = if (TvStore.isBtPc(targetDevice)) 0xFF5AC8FA.toInt() else 0xFF34C759.toInt()
        titleRow.addView(ImageView(this).apply {
            setImageResource(transportIconRes)
            imageTintList = ColorStateList.valueOf(transportTint)
            layoutParams = LinearLayout.LayoutParams(dp(15), dp(15)).apply { marginEnd = dp(6) }
        })
        titleRow.addView(TextView(this).apply {
            text = targetDevice.name
            textSize = 17f
            setTypeface(null, Typeface.BOLD)
            setTextColor(theme.primaryText)
            maxLines = 1
        })
        titleCol.addView(titleRow)
        val statusRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(2), 0, 0)
        }
        if (caps.isPc) {
            statusDot = View(this).apply {
                layoutParams = LinearLayout.LayoutParams(dp(7), dp(7)).apply { marginEnd = dp(6) }
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(0xFF888888.toInt())
                }
            }
            statusRow.addView(statusDot)
        } else {
            statusDot = null
        }
        statusBadge = TextView(this).apply {
            text = caps.displayLabel
            textSize = 12f
            setTextColor(theme.secondaryText)
            maxLines = 1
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
            contentDescription = "Close"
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

        // Interactive Surface Container
        padHost = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(250),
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

    private fun renderModeTabs(theme: ThemeConfig) {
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
                mode == PadMode.TOUCHPAD && !caps.isPc -> "Touchpad"
                else -> mode.label
            }
            val pill = TextView(this).apply {
                text = labelText
                textSize = 12.5f
                setTypeface(null, if (selected) Typeface.BOLD else Typeface.NORMAL)
                gravity = Gravity.CENTER
                maxLines = 1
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
    private fun renderPadSurface(theme: ThemeConfig) {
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
            PadMode.KEYBOARD -> renderPcKeyboardPanel(theme)
            PadMode.SHORTCUTS -> renderPcShortcutsPanel(theme)
            PadMode.APPS -> renderAppsPanel(theme)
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
                val swipeGesture = ShieldSwipePadGesture(
                    density = d,
                    hapticEnabled = { TvStore.devBool(prefs, MainActivity.PREF_SWIPE_PAD_HAPTIC, false) },
                    onDirection = { dir ->
                        val act = when (dir) {
                            ShieldSwipePadGesture.Direction.UP -> QuickAccessPrefs.MiniAction.UP
                            ShieldSwipePadGesture.Direction.DOWN -> QuickAccessPrefs.MiniAction.DOWN
                            ShieldSwipePadGesture.Direction.LEFT -> QuickAccessPrefs.MiniAction.LEFT
                            ShieldSwipePadGesture.Direction.RIGHT -> QuickAccessPrefs.MiniAction.RIGHT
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
                                hint.text = if (locked) "Dragging · Tap to release" else "1-finger move · Tap click · 2-finger scroll / right-click"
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
                        val gesture = ShieldTouchpadGesture(
                            mouse = mouse,
                            density = d,
                            hapticMovePx = 28f * d,
                            hapticEnabled = { TvStore.devBool(prefs, MainActivity.PREF_TOUCHPAD_HAPTIC, false) },
                        )
                        surface.setOnTouchListener { v, ev -> gesture.onTouch(v, ev) }
                        addMouseClickButtons(
                            theme = theme,
                            onLeft = { mouse.click(com.nic.lgpower.devices.androidtv.ShieldMouseProto.BTN_LEFT) },
                            onRight = { mouse.click(com.nic.lgpower.devices.androidtv.ShieldMouseProto.BTN_RIGHT) },
                        )
                    }
                    else -> {
                        if (targetDevice.id != TvStore.activeId(prefs)) {
                            TvStore.switchTo(prefs, targetDevice.id)
                            QuickAccessPrefs.notifyActiveDeviceChanged(this, prefs)
                        }
                        val webOs = WebOsClient(this)
                        val gesture = TouchpadGesture(
                            client = webOs,
                            density = d,
                            hapticMovePx = 28f * d,
                            hapticEnabled = { TvStore.devBool(prefs, MainActivity.PREF_TOUCHPAD_HAPTIC, false) },
                        )
                        surface.setOnTouchListener { v, ev -> gesture.onTouch(v, ev) }
                    }
                }
                padHost.addView(surface)
            }
        }
    }

    /** Direct, simple PC keyboard typing panel (no autocorrect fight, reliable Backspace & Enter). */
    private fun renderPcKeyboardPanel(theme: ThemeConfig) {
        val d = resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        val sink = pcSink()

        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            )
        }

        val inputRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = UiKit.roundedBg(theme.windowBg, 14f * d, strokeWidthPx = dp(1), strokeColor = theme.divider)
            setPadding(dp(12), dp(6), dp(8), dp(6))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(48),
            )
        }

        var lastSent = ""
        var resetting = false

        val input = PcKeyEditText(this).apply {
            hint = "Type to send to ${targetDevice.name}…"
            textSize = 15f
            setTextColor(theme.primaryText)
            setHintTextColor(ColorUtil.withAlpha(theme.secondaryText, 0x88))
            background = null
            isSingleLine = true
            // Plain text with autocorrect disabled so every character & backspace maps 1:1 to PC HID keys
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            imeOptions = EditorInfo.IME_ACTION_SEND or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)
        }
        activeKeyboardInput = input

        fun clearBuffer() {
            resetting = true
            lastSent = ""
            input.setText("")
            resetting = false
        }

        input.onEmptyBackspace = {
            if (sink.isConnected()) sink.sendKeyTap(HidProtocol.KEY_BACKSPACE)
        }
        input.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEND || actionId == EditorInfo.IME_ACTION_DONE) {
                if (sink.isConnected()) sink.sendKeyTap(HidProtocol.KEY_ENTER)
                clearBuffer()
                true
            } else false
        }
        input.setOnKeyListener { _, keyCode, ev ->
            if (ev.action == KeyEvent.ACTION_DOWN) {
                when (keyCode) {
                    KeyEvent.KEYCODE_DEL -> if (input.text.isNullOrEmpty()) {
                        if (sink.isConnected()) sink.sendKeyTap(HidProtocol.KEY_BACKSPACE)
                        return@setOnKeyListener true
                    }
                    KeyEvent.KEYCODE_ENTER -> {
                        if (sink.isConnected()) sink.sendKeyTap(HidProtocol.KEY_ENTER)
                        clearBuffer()
                        return@setOnKeyListener true
                    }
                }
            }
            false
        }
        input.doAfterTextChanged { editable ->
            if (resetting) return@doAfterTextChanged
            val now = editable?.toString().orEmpty()
            if (now == lastSent) return@doAfterTextChanged
            if (!sink.isConnected()) {
                lastSent = now
                return@doAfterTextChanged
            }
            var common = 0
            val minLen = minOf(lastSent.length, now.length)
            while (common < minLen && lastSent[common] == now[common]) common++
            val deletes = lastSent.length - common
            val additions = now.substring(common)
            repeat(deletes) { sink.sendKeyTap(HidProtocol.KEY_BACKSPACE) }
            if (additions.isNotEmpty()) sink.sendText(additions)
            lastSent = now
        }
        inputRow.addView(input)

        val clearBtn = ImageButton(this).apply {
            setImageResource(R.drawable.ic_close)
            imageTintList = ColorStateList.valueOf(theme.secondaryText)
            background = null
            contentDescription = "Clear"
            layoutParams = LinearLayout.LayoutParams(dp(34), dp(34))
            setOnClickListener { clearBuffer() }
        }
        inputRow.addView(clearBtn)
        panel.addView(inputRow)

        // Compact PC Special Key Row: Esc, Tab, Win, Backspace, Enter
        val keysRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(42),
            ).apply { topMargin = dp(10) }
        }
        val specialKeys = listOf(
            "Esc" to HidProtocol.KEY_ESC,
            "Tab" to HidProtocol.KEY_TAB,
            "Win" to -1,
            "⌫" to HidProtocol.KEY_BACKSPACE,
            "↵ Enter" to HidProtocol.KEY_ENTER,
        )
        specialKeys.forEachIndexed { idx, (label, hidCode) ->
            keysRow.addView(TextView(this).apply {
                text = label
                textSize = 12.5f
                setTypeface(null, Typeface.BOLD)
                gravity = Gravity.CENTER
                setTextColor(theme.primaryText)
                background = UiKit.roundedBg(theme.circleBtnBg, 12f * d)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f).apply {
                    if (idx > 0) marginStart = dp(6)
                }
                setOnClickListener {
                    it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    if (sink.isConnected()) {
                        if (hidCode == -1) {
                            sink.sendKeyTap(0, HidProtocol.MOD_LEFT_GUI)
                        } else {
                            sink.sendKeyTap(hidCode)
                        }
                    } else {
                        Toast.makeText(this@QuickPadActivity, "${targetDevice.name} is not connected", Toast.LENGTH_SHORT).show()
                    }
                }
            })
        }
        panel.addView(keysRow)

        // Arrow keys row for quick cursor/menu navigation while typing
        val arrowRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(40),
            ).apply { topMargin = dp(8) }
        }
        val arrows = listOf(
            R.drawable.ic_arrow_left to HidProtocol.KEY_LEFT,
            R.drawable.ic_arrow_down to HidProtocol.KEY_DOWN,
            R.drawable.ic_arrow_up to HidProtocol.KEY_UP,
            R.drawable.ic_arrow_right to HidProtocol.KEY_RIGHT,
        )
        arrows.forEachIndexed { idx, (iconRes, hidCode) ->
            arrowRow.addView(ImageButton(this).apply {
                setImageResource(iconRes)
                imageTintList = ColorStateList.valueOf(theme.circleBtnIconTint)
                scaleType = ImageView.ScaleType.CENTER_INSIDE
                background = UiKit.roundedBg(theme.circleBtnBg, 12f * d)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f).apply {
                    if (idx > 0) marginStart = dp(6)
                }
                setOnClickListener {
                    it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    if (sink.isConnected()) sink.sendKeyTap(hidCode)
                }
            })
        }
        panel.addView(arrowRow)

        padHost.addView(panel)

        // Pop up the soft keyboard immediately when entering Keyboard mode
        input.post {
            input.requestFocus()
            WindowCompat.getInsetsController(window, input).show(WindowInsetsCompat.Type.ime())
            val imm = getSystemService(INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.showSoftInput(input, InputMethodManager.SHOW_IMPLICIT)
        }
    }

    /** Scrollable grid of saved PC keyboard shortcuts & system actions. */
    private fun renderPcShortcutsPanel(theme: ThemeConfig) {
        val d = resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        val shortcuts = PcShortcutStore.listForDevice(prefs, targetDevice.id)

        val scroll = ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            )
        }
        if (shortcuts.isEmpty()) {
            scroll.addView(TextView(this).apply {
                text = "No PC shortcuts saved yet"
                textSize = 13.5f
                gravity = Gravity.CENTER
                setTextColor(theme.secondaryText)
                setPadding(dp(16), dp(36), dp(16), dp(36))
            })
            padHost.addView(scroll)
            return
        }

        val wrap = WrapLayout(this).apply {
            hGapPx = dp(8)
            vGapPx = dp(8)
            setPadding(dp(2), dp(4), dp(2), dp(4))
        }
        shortcuts.forEach { item ->
            val sys = PcShortcutStore.SystemAction.fromSpec(item.spec)
            val isDanger = sys == PcShortcutStore.SystemAction.SHUTDOWN || sys == PcShortcutStore.SystemAction.REBOOT
            val textColor = if (isDanger) 0xFFFF6B6B.toInt() else theme.primaryText
            wrap.addView(TextView(this).apply {
                text = item.label
                textSize = 13f
                setTypeface(null, Typeface.BOLD)
                setTextColor(textColor)
                background = UiKit.roundedBg(theme.circleBtnBg, 12f * d)
                setPadding(dp(13), dp(9), dp(13), dp(9))
                setOnClickListener {
                    it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    AppExecutors.io {
                        val outcome = QuickActionExecutor.executePcShortcut(
                            this@QuickPadActivity,
                            prefs,
                            targetDevice.id,
                            item.spec,
                            item.label,
                        )
                        if (!outcome.ok && outcome.message != null) {
                            runOnUiThread {
                                if (!isFinishing) Toast.makeText(this@QuickPadActivity, outcome.message, Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                }
            })
        }
        scroll.addView(wrap)
        padHost.addView(scroll)
    }

    /** Scrollable grid of saved App Shortcuts (PC Apps & Steam Games for Wi-Fi PC, or TV Apps for TVs). */
    private fun renderAppsPanel(theme: ThemeConfig) {
        val d = resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        val apps = loadSavedAppsForTarget()

        val scroll = ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            )
        }
        val wrap = WrapLayout(this).apply {
            hGapPx = dp(8)
            vGapPx = dp(8)
            setPadding(dp(2), dp(4), dp(2), dp(4))
        }
        val accent = DeviceCapabilities.badgeColor(targetDevice)
        val isWifiPc = TvStore.isWifiPc(targetDevice)
        val wifiPc = if (isWifiPc) WifiPcClient.getInstance(this) else null
        val webOs = if (!isWifiPc) WebOsClient(this) else null

        apps.forEach { app ->
            val chip = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = UiKit.roundedBg(theme.circleBtnBg, 14f * d)
                setPadding(dp(10), dp(8), dp(12), dp(8))
                setOnClickListener {
                    it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    launchSavedApp(app)
                }
            }
            val rawIcon = if (isWifiPc) {
                wifiPc?.loadCachedAppIcon(app.id)
            } else {
                webOs?.loadCachedIcon(app.id)
            }
            val iconBmp = if (rawIcon != null) {
                IconRenderer.toCircle(rawIcon, cacheKey = "qpad_${app.id}")
            } else {
                IconRenderer.makeLetterCircle(app.title, accent, dp(26))
            }
            chip.addView(ImageView(this).apply {
                setImageBitmap(iconBmp)
                layoutParams = LinearLayout.LayoutParams(dp(24), dp(24)).apply { marginEnd = dp(8) }
            })
            chip.addView(TextView(this).apply {
                text = app.title
                textSize = 13f
                setTypeface(null, Typeface.BOLD)
                setTextColor(theme.primaryText)
                maxLines = 1
            })
            wrap.addView(chip)
        }
        scroll.addView(wrap)
        padHost.addView(scroll)
    }

    private fun loadSavedAppsForTarget(): List<WebOsClient.TvApp> {
        val key = if (TvStore.isWifiPc(targetDevice)) {
            "wifi_pc_shortcuts_${targetDevice.id}"
        } else {
            "app_shortcuts_${targetDevice.id}"
        }
        val raw = prefs.getString(key, null)
        if (!raw.isNullOrBlank()) {
            val parsed = runCatching {
                val arr = JSONArray(raw)
                buildList {
                    for (i in 0 until arr.length()) {
                        val o = arr.getJSONObject(i)
                        val id = o.optString("id")
                        val title = o.optString("title", id)
                        if (id.isNotBlank()) add(WebOsClient.TvApp(id, title, o.optString("iconUrl").ifBlank { null }))
                    }
                }
            }.getOrDefault(emptyList())
            if (parsed.isNotEmpty()) return parsed
        }
        return if (TvStore.isLgTv(targetDevice)) WebOsClient(this).loadShortcuts() else emptyList()
    }

    private fun launchSavedApp(app: WebOsClient.TvApp) {
        val dev = targetDevice
        AppExecutors.io {
            val isActive = dev.id == TvStore.activeId(prefs)
            val err: String? = when {
                TvStore.isWifiPc(dev) -> {
                    val wifi = QuickActionExecutor.ensureWifiPcConnected(this, dev)
                    if (wifi != null) {
                        wifi.launchApp(app.id)
                        HomeNetworkDetector.recordHomeNetwork(this, prefs)
                        null
                    } else "${dev.name} is not connected"
                }
                TvStore.isRoku(dev) -> {
                    val res = RokuClient(this).launchApp(app.id, dev.ip)
                    if (res is WebOsClient.Result.Success) {
                        HomeNetworkDetector.recordHomeNetwork(this, prefs); null
                    } else (res as? WebOsClient.Result.Error)?.message ?: "Could not launch ${app.title}"
                }
                TvStore.isSamsung(dev) -> {
                    val res = SamsungTvClient(this).launchApp(app.id)
                    if (res is SamsungTvClient.Result.Error) res.message else null
                }
                TvStore.isAndroidTvFamily(dev) -> {
                    val res = ShieldClient(this).launchApp(app.id)
                    if (res is WebOsClient.Result.Error) res.message else null
                }
                TvStore.isLgTv(dev) -> {
                    val client = WebOsClient(this)
                    val res = if (isActive && dev.ip == client.tvIp) {
                        QuickActionExecutor.runActiveLgWithRetry(client) { client.launchApp(app.id) }
                    } else {
                        client.sendQuickActionToTarget(dev.ip, dev.clientKey, dev.mac, "launch:${app.id}")
                    }
                    if (res is WebOsClient.Result.Success) {
                        HomeNetworkDetector.recordHomeNetwork(this, prefs); null
                    } else (res as? WebOsClient.Result.Error)?.message ?: "Accept pairing on ${dev.name}"
                }
                else -> "App launching not supported on ${dev.name}"
            }
            runOnUiThread {
                if (isFinishing) return@runOnUiThread
                val msg = err ?: "Launching ${app.title}"
                Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun hideSoftKeyboard() {
        val view = activeKeyboardInput ?: currentFocus ?: return
        val imm = getSystemService(INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.hideSoftInputFromWindow(view.windowToken, 0)
    }

    private fun renderDpadGrid(theme: ThemeConfig) {
        val d = resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        val accent = TvStore.effectiveAccent(targetDevice) ?: ThemeManager.getActiveAccentColor(this) ?: theme.btnAccentBg

        val grid = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            )
        }

        fun makeCell(iconRes: Int?, label: String?, accentFill: Boolean = false, onTap: (() -> Unit)?): View {
            if (onTap == null) {
                return View(this).apply {
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)
                }
            }
            val bgColor = if (accentFill) accent else theme.circleBtnBg
            val fgColor = if (accentFill) ColorUtil.contrastText(accent) else theme.circleBtnIconTint
            return if (iconRes != null) {
                ImageButton(this).apply {
                    setImageResource(iconRes)
                    imageTintList = ColorStateList.valueOf(fgColor)
                    scaleType = ImageView.ScaleType.CENTER_INSIDE
                    contentDescription = label
                    background = UiKit.roundedBg(bgColor, 18f * d)
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f).apply {
                        setMargins(dp(4), dp(4), dp(4), dp(4))
                    }
                    setOnClickListener {
                        it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                        onTap()
                    }
                }
            } else {
                TextView(this).apply {
                    text = label
                    textSize = 15f
                    setTypeface(null, Typeface.BOLD)
                    gravity = Gravity.CENTER
                    setTextColor(fgColor)
                    background = UiKit.roundedBg(bgColor, 18f * d)
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f).apply {
                        setMargins(dp(4), dp(4), dp(4), dp(4))
                    }
                    setOnClickListener {
                        it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                        onTap()
                    }
                }
            }
        }

        fun addRow(cells: List<View>) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
            }
            cells.forEach { row.addView(it) }
            grid.addView(row)
        }

        val topRightAction = when (targetDevice.type) {
            TvStore.TYPE_SAMSUNG, TvStore.TYPE_ANDROID_TV -> QuickAccessPrefs.MiniAction.INPUT
            else -> QuickAccessPrefs.MiniAction.MUTE
        }
        addRow(listOf(
            if (caps.supportsTvNav) {
                makeCell(R.drawable.ic_home, "Home") { fireAction(QuickAccessPrefs.MiniAction.HOME) }
            } else {
                makeCell(null, null, onTap = null)
            },
            makeCell(R.drawable.ic_arrow_up, "Up") { fireAction(QuickAccessPrefs.MiniAction.UP) },
            makeCell(topRightAction.iconFor(caps), topRightAction.labelFor(caps)) { fireAction(topRightAction) },
        ))
        addRow(listOf(
            makeCell(R.drawable.ic_arrow_left, "Left") { fireAction(QuickAccessPrefs.MiniAction.LEFT) },
            makeCell(null, "OK", accentFill = true) { fireAction(QuickAccessPrefs.MiniAction.OK) },
            makeCell(R.drawable.ic_arrow_right, "Right") { fireAction(QuickAccessPrefs.MiniAction.RIGHT) },
        ))
        addRow(listOf(
            if (caps.supportsTvNav) {
                makeCell(R.drawable.ic_android_back, "Back") { fireAction(QuickAccessPrefs.MiniAction.BACK) }
            } else {
                makeCell(null, null, onTap = null)
            },
            makeCell(R.drawable.ic_arrow_down, "Down") { fireAction(QuickAccessPrefs.MiniAction.DOWN) },
            if (caps.supportsTvNav) {
                makeCell(R.drawable.ic_settings, QuickAccessPrefs.MiniAction.MENU.labelFor(caps)) {
                    fireAction(QuickAccessPrefs.MiniAction.MENU)
                }
            } else {
                makeCell(null, null, onTap = null)
            },
        ))
        padHost.addView(grid)
    }

    private fun addMouseClickButtons(theme: ThemeConfig, onLeft: () -> Unit, onRight: () -> Unit) {
        val d = resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        mouseBtnRow.visibility = View.VISIBLE
        val left = TextView(this).apply {
            text = "Left Click"
            textSize = 13.5f
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            setTextColor(theme.primaryText)
            background = UiKit.roundedBg(theme.circleBtnBg, 14f * d)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f).apply {
                marginEnd = dp(8)
            }
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                onLeft()
            }
        }
        val right = TextView(this).apply {
            text = "Right Click"
            textSize = 13.5f
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            setTextColor(theme.primaryText)
            background = UiKit.roundedBg(theme.circleBtnBg, 14f * d)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                onRight()
            }
        }
        mouseBtnRow.addView(left)
        mouseBtnRow.addView(right)
    }

    private fun fireAction(action: QuickAccessPrefs.MiniAction) {
        val devId = targetDevice.id
        AppExecutors.io {
            val outcome = QuickActionExecutor.executeAction(this, prefs, devId, action)
            if (!outcome.ok && outcome.message != null) {
                runOnUiThread {
                    if (!isFinishing) Toast.makeText(this, outcome.message, Toast.LENGTH_SHORT).show()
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
