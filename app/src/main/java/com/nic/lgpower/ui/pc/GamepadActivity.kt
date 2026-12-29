package com.nic.lgpower.ui.pc

import com.nic.lgpower.ui.labelRes
import android.app.AlertDialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import com.nic.lgpower.R
import com.nic.lgpower.core.AppLocaleManager
import com.nic.lgpower.core.AppPrefs
import com.nic.lgpower.devices.pc.GamepadBinding
import com.nic.lgpower.devices.pc.GamepadButton
import com.nic.lgpower.devices.pc.GamepadControlMode
import com.nic.lgpower.devices.pc.GamepadPrefs
import com.nic.lgpower.devices.pc.GamepadPreset
import com.nic.lgpower.devices.pc.GamepadXInput
import com.nic.lgpower.devices.pc.WifiPcClient
import com.nic.lgpower.devices.pc.WifiPcProto
import com.nic.lgpower.ui.theme.ColorUtil
import com.nic.lgpower.ui.theme.SystemBars
import com.nic.lgpower.ui.theme.ThemeManager
import com.nic.lgpower.ui.views.UiKit
import com.nic.lgpower.ui.views.createDraggableBottomSheet
import com.nic.lgpower.ui.views.showPickerSheet
import kotlin.math.abs

/**
 * Full-screen landscape Hybrid Gamepad controller for Wi-Fi PC Server.
 *
 * - **Xbox 360 Mode:** streams low-latency 12-byte XInput reports over UDP 47892 to a native
 *   virtual Xbox 360 controller (Windows ViGEmBus or Linux `/dev/uinput`).
 * - **Keyboard + Mouse Mode:** zero-driver fallback translating Left Stick / buttons into
 *   simultaneous held keys & mouse clicks and Right Stick into smooth 60 Hz camera mouse-look,
 *   with built-in presets and per-button custom remapping.
 */
class GamepadActivity : ComponentActivity() {

    companion object {
        const val EXTRA_DEVICE_ID = "extra_device_id"
        const val EXTRA_DEVICE_NAME = "extra_device_name"
        const val EXTRA_DEVICE_IP = "extra_device_ip"
        const val EXTRA_DEVICE_TOKEN = "extra_device_token"
        const val EXTRA_DEMO_MODE = "extra_demo_mode"
        private const val TICK_INTERVAL_MS = 16L
        private const val STICK_KEY_THRESHOLD = 0.35f
    }

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppLocaleManager.wrapContext(newBase))
    }

    private val prefs by lazy { AppPrefs.get(this) }
    private val wifiPc by lazy { WifiPcClient.getInstance(this) }
    private val handler = Handler(Looper.getMainLooper())

    private var deviceId: String? = null
    private var deviceName = "PC"
    private var deviceIp = ""
    private var deviceToken = ""
    private var demoMode = false
    private var hostOs = com.nic.lgpower.devices.pc.PcModePrefs.HostOs.UNKNOWN
    private var controlMode = GamepadControlMode.KEYBOARD_MOUSE
    private var preset = GamepadPreset.FPS
    private var bindings: Map<GamepadButton, GamepadBinding> = emptyMap()
    private var lookSensitivity = 14
    private var nativeGamepadRequested = false

    // Keyboard + Mouse held state diffing (reused sets -> zero per-touch allocations)
    private val activeHeldBindings = LinkedHashSet<GamepadBinding>()
    private val desiredBindingsScratch = LinkedHashSet<GamepadBinding>()
    private var lookAccX = 0f
    private var lookAccY = 0f
    private var lookTickRunning = false

    // Xbox 360 change detection
    private var lastSentButtons = -1
    private var lastSentLt = -1
    private var lastSentRt = -1
    private var lastSentLx = Int.MIN_VALUE
    private var lastSentLy = Int.MIN_VALUE
    private var lastSentRx = Int.MIN_VALUE
    private var lastSentRy = Int.MIN_VALUE

    private lateinit var gamepadView: GamepadView
    private lateinit var statusDot: View
    private lateinit var modePill: TextView
    private lateinit var presetPill: TextView
    private lateinit var mapBtn: TextView

    private val wifiStateListener: (WifiPcClient.State) -> Unit = {
        runOnUiThread {
            if (!isFinishing && !isDestroyed) {
                refreshConnectionDot()
                if (it is WifiPcClient.State.Connected && hostOs.supportsNativeGamepad) {
                    val savedMode = GamepadPrefs.getMode(prefs)
                    if (controlMode == GamepadControlMode.XBOX_360) {
                        enableNativeGamepadIfAllowed(showMissingDialog = false)
                    } else if (savedMode == GamepadControlMode.XBOX_360 && wifiPc.supportsNativeGamepad()) {
                        switchControlMode(GamepadControlMode.XBOX_360, persist = false)
                    }
                }
            }
        }
    }

    private val gamepadStatusListener: (Int) -> Unit = { status ->
        runOnUiThread {
            if (!isFinishing && !isDestroyed) {
                when (status) {
                    WifiPcProto.GAMEPAD_STATUS_NATIVE_ACTIVE -> {
                        nativeGamepadRequested = true
                        if (controlMode != GamepadControlMode.XBOX_360) {
                            stopLookTick()
                            releaseAllKbmBindings()
                            controlMode = GamepadControlMode.XBOX_360
                            GamepadPrefs.setMode(prefs, GamepadControlMode.XBOX_360)
                            gamepadView.updateConfig(controlMode, bindings)
                        }
                        sendXboxReportIfChanged()
                    }
                    WifiPcProto.GAMEPAD_STATUS_DRIVER_MISSING -> {
                        if (nativeGamepadRequested || controlMode == GamepadControlMode.XBOX_360) {
                            nativeGamepadRequested = false
                            switchControlMode(GamepadControlMode.KEYBOARD_MOUSE, persist = false)
                            showVigemDriverHelpDialog()
                        }
                    }
                }
                refreshHudPills()
            }
        }
    }

    private val tickRunnable = object : Runnable {
        override fun run() {
            if (isFinishing || isDestroyed || controlMode != GamepadControlMode.KEYBOARD_MOUSE) {
                lookTickRunning = false
                return
            }
            if (!stepKbmRightStickLook()) {
                lookTickRunning = false
                return
            }
            handler.postDelayed(this, TICK_INTERVAL_MS)
        }
    }

    private fun startLookTickIfNeeded() {
        if (lookTickRunning || controlMode != GamepadControlMode.KEYBOARD_MOUSE) return
        val s = gamepadView.state
        if (abs(s.rx) > 0.01f || abs(s.ry) > 0.01f) {
            lookTickRunning = true
            handler.removeCallbacks(tickRunnable)
            handler.post(tickRunnable)
        }
    }

    private fun stopLookTick() {
        lookTickRunning = false
        handler.removeCallbacks(tickRunnable)
        lookAccX = 0f
        lookAccY = 0f
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        deviceName = intent.getStringExtra(EXTRA_DEVICE_NAME)
            ?.takeIf { it.isNotBlank() } ?: getString(R.string.pc_default_name)
        val activeDev = com.nic.lgpower.core.TvStore.active(prefs)
        deviceId = intent.getStringExtra(EXTRA_DEVICE_ID)?.takeIf { it.isNotBlank() }
            ?: activeDev?.id
        demoMode = intent.getBooleanExtra(EXTRA_DEMO_MODE, false) ||
            com.nic.lgpower.core.DemoMode.isDemoDevice(activeDev)
        hostOs = if (demoMode) {
            com.nic.lgpower.devices.pc.PcModePrefs.HostOs.UNKNOWN
        } else {
            com.nic.lgpower.devices.pc.PcModePrefs.getHostOs(prefs, deviceId)
        }
        deviceIp = intent.getStringExtra(EXTRA_DEVICE_IP)?.takeIf { it.isNotBlank() }
            ?: activeDev?.ip.orEmpty()
        deviceToken = intent.getStringExtra(EXTRA_DEVICE_TOKEN)?.takeIf { it.isNotBlank() }
            ?: activeDev?.clientKey.orEmpty()

        preset = GamepadPrefs.getPreset(prefs)
        bindings = GamepadPrefs.loadBindings(prefs, preset)
        lookSensitivity = GamepadPrefs.getLookSensitivity(prefs)

        val savedMode = GamepadPrefs.getMode(prefs)
        controlMode = if (hostOs.supportsNativeGamepad &&
            savedMode == GamepadControlMode.XBOX_360 &&
            (demoMode || !wifiPc.isConnected() || wifiPc.supportsNativeGamepad())
        ) {
            GamepadControlMode.XBOX_360
        } else {
            GamepadControlMode.KEYBOARD_MOUSE
        }

        buildContentUi()
        enterImmersiveMode()
    }

    override fun onResume() {
        super.onResume()
        enterImmersiveMode()
        if (!demoMode) {
            wifiPc.addStateListener(wifiStateListener)
            wifiPc.addGamepadStatusListener(gamepadStatusListener)
            if (deviceIp.isNotBlank() && deviceToken.isNotBlank()) {
                wifiPc.connect(deviceIp, deviceToken, deviceName)
            }
            if (controlMode == GamepadControlMode.XBOX_360 && wifiPc.isConnected()) {
                enableNativeGamepadIfAllowed(showMissingDialog = false)
            }
        }
        refreshConnectionDot()
        refreshHudPills()
        startLookTickIfNeeded()
    }

    override fun onPause() {
        super.onPause()
        stopLookTick()
        releaseAllActiveOutputs()
        if (!demoMode) {
            wifiPc.removeStateListener(wifiStateListener)
            wifiPc.removeGamepadStatusListener(gamepadStatusListener)
            if (nativeGamepadRequested) {
                wifiPc.setGamepadEnabled(false)
                nativeGamepadRequested = false
            }
        }
    }

    override fun onStop() {
        super.onStop()
        if (demoMode) return
        // If leaving the app directly from Gamepad (Home / Recents / screen off) rather than
        // returning to MainActivity, flush the gamepad-unplug frame and close the Wi-Fi PC socket
        // right away instead of waiting for HeadlessIdleReaper's 25s timer.
        if (!isChangingConfigurations && !com.nic.lgpower.core.HeadlessIdleReaper.isUiForeground) {
            com.nic.lgpower.core.AppExecutors.io {
                wifiPc.flushPendingActions(200L)
                if (!com.nic.lgpower.core.HeadlessIdleReaper.isUiForeground) {
                    wifiPc.disconnect()
                }
            }
        }
    }

    private fun buildContentUi() {
        val theme = ThemeManager.getActiveTheme(this)
        val accent = ThemeManager.getActiveAccentColor(this) ?: theme.btnAccentBg
        val d = resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()

        SystemBars.styleWindow(this, theme)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(theme.windowBg)
            layoutDirection = View.LAYOUT_DIRECTION_LTR
        }
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val cut = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.displayCutout())
            v.setPadding(cut.left, cut.top, cut.right, cut.bottom)
            insets
        }

        // Compact top HUD bar
        val hud = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(8), dp(14), dp(4))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
        }

        val backBtn = ImageButton(this).apply {
            setImageResource(R.drawable.ic_android_back)
            imageTintList = ColorStateList.valueOf(theme.primaryText)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(theme.circleBtnBg)
                setStroke(dp(1), theme.btnGhostBorder)
            }
            UiKit.applyRipple(this, theme, radiusDp = 17f)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            contentDescription = getString(R.string.common_back)
            layoutParams = LinearLayout.LayoutParams(dp(34), dp(34))
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                finish()
            }
        }
        hud.addView(backBtn)

        val statusRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            isFocusable = true
            setPadding(dp(6), dp(4), dp(8), dp(4))
            UiKit.applyRipple(this, theme, radiusDp = 8f)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).also {
                it.marginStart = dp(4)
                it.marginEnd = dp(4)
            }
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                if (!demoMode && !wifiPc.isConnected() && deviceIp.isNotBlank() && deviceToken.isNotBlank()) {
                    wifiPc.connect(deviceIp, deviceToken, deviceName)
                    refreshConnectionDot()
                    Toast.makeText(this@GamepadActivity, getString(R.string.pc_apps_reconnecting), Toast.LENGTH_SHORT).show()
                }
            }
        }
        statusDot = View(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(9), dp(9)).also {
                it.marginEnd = dp(7)
            }
        }
        statusRow.addView(statusDot)

        statusRow.addView(TextView(this).apply {
            text = deviceName
            textSize = 13.5f
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setTextColor(theme.primaryText)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        hud.addView(statusRow)

        fun makeHudPill(): TextView = TextView(this).apply {
            textSize = 11.5f
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 1
            setPadding(dp(11), dp(6), dp(11), dp(6))
            UiKit.applyRipple(this, theme, radiusDp = 99f)
            isClickable = true
            isFocusable = true
        }

        modePill = makeHudPill().apply {
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                toggleControlMode()
            }
        }
        presetPill = makeHudPill().apply {
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                cyclePreset()
            }
        }
        mapBtn = makeHudPill().apply {
            text = getString(R.string.pc_gamepad_remap_button)
            setTextColor(theme.primaryText)
            background = GradientDrawable().apply {
                cornerRadius = 99f * d
                setColor(theme.surfaceBg)
                setStroke(dp(1), theme.btnGhostBorder)
            }
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                showMappingSheet()
            }
        }

        hud.addView(modePill)
        hud.addView(presetPill, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).also { it.marginStart = dp(6) })
        hud.addView(mapBtn, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).also { it.marginStart = dp(6) })

        root.addView(hud)

        gamepadView = GamepadView(this).apply {
            applyTheme(theme, accent)
            updateConfig(controlMode, bindings)
            onStateChanged = { onImmediateStateChange() }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f,
            )
        }
        root.addView(gamepadView)
        setContentView(root)
    }

    private fun enterImmersiveMode() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.insetsController?.let { ctrl ->
                ctrl.hide(WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars())
                ctrl.systemBarsBehavior =
                    WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = (
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                    or View.SYSTEM_UI_FLAG_FULLSCREEN
                    or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                    or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                    or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                    or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                )
        }
    }

    private fun refreshConnectionDot() {
        val color = if (demoMode) {
            com.nic.lgpower.ui.widgets.WidgetConnectionStatus.COLOR_CONNECTED
        } else {
            when (wifiPc.state()) {
                is WifiPcClient.State.Connected -> com.nic.lgpower.ui.widgets.WidgetConnectionStatus.COLOR_CONNECTED
                is WifiPcClient.State.Connecting -> com.nic.lgpower.ui.widgets.WidgetConnectionStatus.COLOR_CONNECTING
                is WifiPcClient.State.NeedsPairing -> com.nic.lgpower.ui.widgets.WidgetConnectionStatus.COLOR_PAIRING
                else -> com.nic.lgpower.ui.widgets.WidgetConnectionStatus.COLOR_DISCONNECTED
            }
        }
        statusDot.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(color)
        }
    }

    private fun refreshHudPills() {
        val theme = ThemeManager.getActiveTheme(this)
        val accent = ThemeManager.getActiveAccentColor(this) ?: theme.btnAccentBg
        val d = resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()

        val isXbox = hostOs.supportsNativeGamepad && controlMode == GamepadControlMode.XBOX_360
        modePill.visibility = if (hostOs.supportsNativeGamepad) View.VISIBLE else View.GONE
        modePill.text = getString(
            if (isXbox) R.string.pc_gamepad_mode_xbox else R.string.pc_gamepad_mode_kbm
        )
        modePill.setTextColor(if (isXbox) ColorUtil.contrastText(accent) else theme.primaryText)
        modePill.background = GradientDrawable().apply {
            cornerRadius = 99f * d
            if (isXbox) {
                setColor(accent)
            } else {
                setColor(theme.surfaceBg)
                setStroke(dp(1), theme.btnGhostBorder)
            }
        }

        presetPill.visibility = if (isXbox) View.GONE else View.VISIBLE
        mapBtn.visibility = if (isXbox) View.GONE else View.VISIBLE
        presetPill.text = getString(preset.labelRes())
        presetPill.setTextColor(theme.primaryText)
        presetPill.background = GradientDrawable().apply {
            cornerRadius = 99f * d
            setColor(theme.surfaceBg)
            setStroke(dp(1), theme.btnGhostBorder)
        }
    }

    private fun toggleControlMode() {
        if (!hostOs.supportsNativeGamepad) return
        if (controlMode == GamepadControlMode.XBOX_360) {
            switchControlMode(GamepadControlMode.KEYBOARD_MOUSE, persist = true)
            return
        }
        if (demoMode) {
            switchControlMode(GamepadControlMode.XBOX_360, persist = true)
            return
        }
        if (!wifiPc.isConnected()) {
            if (deviceIp.isNotBlank() && deviceToken.isNotBlank()) {
                wifiPc.connect(deviceIp, deviceToken, deviceName)
            }
            Toast.makeText(this, getString(R.string.pc_not_connected_wifi), Toast.LENGTH_SHORT).show()
            return
        }
        // Always probe server dynamically via OP_GAMEPAD_ENABLE so installing ViGEmBus works
        // immediately even without restarting tvpower-server.
        nativeGamepadRequested = true
        lastSentButtons = -1
        wifiPc.setGamepadEnabled(true)
    }

    private fun switchControlMode(next: GamepadControlMode, persist: Boolean) {
        if (controlMode == next) return
        stopLookTick()
        releaseAllActiveOutputs()
        if (!demoMode && controlMode == GamepadControlMode.XBOX_360 && nativeGamepadRequested) {
            wifiPc.setGamepadEnabled(false)
            nativeGamepadRequested = false
        }
        controlMode = next
        if (persist) GamepadPrefs.setMode(prefs, next)
        if (!demoMode && next == GamepadControlMode.XBOX_360) {
            enableNativeGamepadIfAllowed(showMissingDialog = true)
        }
        gamepadView.updateConfig(controlMode, bindings)
        refreshHudPills()
    }

    private fun enableNativeGamepadIfAllowed(showMissingDialog: Boolean) {
        if (!hostOs.supportsNativeGamepad) {
            switchControlMode(GamepadControlMode.KEYBOARD_MOUSE, persist = false)
            return
        }
        if (!wifiPc.isConnected()) return
        if (!wifiPc.supportsNativeGamepad()) {
            switchControlMode(GamepadControlMode.KEYBOARD_MOUSE, persist = false)
            if (showMissingDialog) showVigemDriverHelpDialog()
            return
        }
        nativeGamepadRequested = true
        lastSentButtons = -1
        wifiPc.setGamepadEnabled(true)
    }

    private fun cyclePreset() {
        val all = GamepadPreset.entries
        val next = all[(all.indexOf(preset) + 1) % all.size]
        applyPreset(next)
    }

    private fun applyPreset(next: GamepadPreset) {
        releaseAllKbmBindings()
        preset = next
        GamepadPrefs.setPreset(prefs, next)
        bindings = GamepadPrefs.loadBindings(prefs, next)
        gamepadView.updateConfig(controlMode, bindings)
        refreshHudPills()
    }

    // ── Real-time input dispatch ─────────────────────────────────────────────

    private fun onImmediateStateChange() {
        if (controlMode == GamepadControlMode.XBOX_360) {
            sendXboxReportIfChanged()
        } else {
            syncKbmBindings()
            val s = gamepadView.state
            if (abs(s.rx) > 0.01f || abs(s.ry) > 0.01f) {
                startLookTickIfNeeded()
            } else if (lookTickRunning) {
                stopLookTick()
            }
        }
    }

    /**
     * Advances smooth right-stick camera look in KB+Mouse mode.
     * Returns `true` while the right stick remains deflected so [tickRunnable] stays scheduled
     * only during active aiming (0 CPU wakeups/sec when idle or in Xbox 360 mode).
     */
    private fun stepKbmRightStickLook(): Boolean {
        val rx = gamepadView.state.rx
        val ry = gamepadView.state.ry
        if (abs(rx) <= 0.01f && abs(ry) <= 0.01f) {
            lookAccX = 0f
            lookAccY = 0f
            return false
        }
        if (!demoMode && wifiPc.isConnected()) {
            // Smooth quadratic response curve for comfortable camera aiming
            val curveX = rx * (0.35f + 0.65f * abs(rx))
            val curveY = ry * (0.35f + 0.65f * abs(ry))
            lookAccX += curveX * lookSensitivity
            lookAccY += (-curveY) * lookSensitivity
            val dx = lookAccX.toInt()
            val dy = lookAccY.toInt()
            if (dx != 0 || dy != 0) {
                lookAccX -= dx
                lookAccY -= dy
                wifiPc.move(dx, dy)
            }
        }
        return true
    }

    private fun sendXboxReportIfChanged() {
        if (demoMode || !nativeGamepadRequested || !wifiPc.isConnected()) return
        val s = gamepadView.state
        val lx = GamepadXInput.axisToShort(s.lx)
        val ly = GamepadXInput.axisToShort(s.ly)
        val rx = GamepadXInput.axisToShort(s.rx)
        val ry = GamepadXInput.axisToShort(s.ry)
        if (s.buttons == lastSentButtons &&
            s.lt == lastSentLt &&
            s.rt == lastSentRt &&
            lx == lastSentLx &&
            ly == lastSentLy &&
            rx == lastSentRx &&
            ry == lastSentRy
        ) {
            return
        }
        lastSentButtons = s.buttons
        lastSentLt = s.lt
        lastSentRt = s.rt
        lastSentLx = lx
        lastSentLy = ly
        lastSentRx = rx
        lastSentRy = ry
        wifiPc.sendGamepadReport(s.buttons, s.lt, s.rt, lx, ly, rx, ry)
    }

    private fun syncKbmBindings() {
        val s = gamepadView.state
        val desired = desiredBindingsScratch
        desired.clear()
        fun check(btn: GamepadButton, active: Boolean) {
            if (!active) return
            val b = bindings[btn]
            if (b != null && b !is GamepadBinding.None) desired.add(b)
        }

        val b = s.buttons
        check(GamepadButton.A, (b and GamepadXInput.A) != 0)
        check(GamepadButton.B, (b and GamepadXInput.B) != 0)
        check(GamepadButton.X, (b and GamepadXInput.X) != 0)
        check(GamepadButton.Y, (b and GamepadXInput.Y) != 0)
        check(GamepadButton.LB, (b and GamepadXInput.LEFT_SHOULDER) != 0)
        check(GamepadButton.RB, (b and GamepadXInput.RIGHT_SHOULDER) != 0)
        check(GamepadButton.LT, s.lt > 0)
        check(GamepadButton.RT, s.rt > 0)
        check(GamepadButton.BACK, (b and GamepadXInput.BACK) != 0)
        check(GamepadButton.START, (b and GamepadXInput.START) != 0)
        check(GamepadButton.L3, (b and GamepadXInput.LEFT_THUMB) != 0)
        check(GamepadButton.R3, (b and GamepadXInput.RIGHT_THUMB) != 0)
        check(GamepadButton.DPAD_UP, (b and GamepadXInput.DPAD_UP) != 0)
        check(GamepadButton.DPAD_DOWN, (b and GamepadXInput.DPAD_DOWN) != 0)
        check(GamepadButton.DPAD_LEFT, (b and GamepadXInput.DPAD_LEFT) != 0)
        check(GamepadButton.DPAD_RIGHT, (b and GamepadXInput.DPAD_RIGHT) != 0)
        check(GamepadButton.LS_UP, s.ly > STICK_KEY_THRESHOLD)
        check(GamepadButton.LS_DOWN, s.ly < -STICK_KEY_THRESHOLD)
        check(GamepadButton.LS_LEFT, s.lx < -STICK_KEY_THRESHOLD)
        check(GamepadButton.LS_RIGHT, s.lx > STICK_KEY_THRESHOLD)

        val toRelease = activeHeldBindings.filter { it !in desired }
        for (item in toRelease) {
            activeHeldBindings.remove(item)
            dispatchBinding(item, down = false)
        }
        for (item in desired) {
            if (activeHeldBindings.add(item)) {
                dispatchBinding(item, down = true)
            }
        }
    }

    private fun dispatchBinding(binding: GamepadBinding, down: Boolean) {
        if (demoMode) return
        when (binding) {
            GamepadBinding.None -> {}
            is GamepadBinding.Key -> wifiPc.sendKeyState(binding.hidCode, down)
            is GamepadBinding.Modifier -> wifiPc.setModifier(binding.modBit, down)
            is GamepadBinding.MouseBtn -> wifiPc.setMouseButton(binding.buttonBit, down)
        }
    }

    private fun releaseAllKbmBindings() {
        if (activeHeldBindings.isNotEmpty()) {
            for (item in activeHeldBindings.toList()) {
                dispatchBinding(item, down = false)
            }
            activeHeldBindings.clear()
        }
        lookAccX = 0f
        lookAccY = 0f
    }

    private fun releaseAllActiveOutputs() {
        if (::gamepadView.isInitialized) {
            gamepadView.resetAllInputs()
        }
        releaseAllKbmBindings()
        if (demoMode) return
        if (nativeGamepadRequested && wifiPc.isConnected()) {
            wifiPc.sendGamepadReport(0, 0, 0, 0, 0, 0, 0)
        }
        wifiPc.releaseAll()
    }

    // ── Customization & Help Dialogs ─────────────────────────────────────────

    private fun showVigemDriverHelpDialog() {
        if (!hostOs.supportsNativeGamepad) return
        val isLinux = hostOs == com.nic.lgpower.devices.pc.PcModePrefs.HostOs.LINUX
        val titleRes = if (isLinux) R.string.pc_gamepad_driver_linux_title else R.string.pc_gamepad_driver_title
        val bodyRes = if (isLinux) R.string.pc_gamepad_driver_linux_body else R.string.pc_gamepad_driver_body
        val d = AlertDialog.Builder(this)
            .setTitle(titleRes)
            .setMessage(bodyRes)
            .setPositiveButton(R.string.common_ok, null)
            .create()
        if (isFinishing || isDestroyed) return
        UiKit.bindDestroyAutoDismiss(d)
        d.show()
        UiKit.styleAlertDialog(d, ThemeManager.getActiveTheme(this))
    }

    private fun showMappingSheet() {
        releaseAllActiveOutputs()
        val theme = ThemeManager.getActiveTheme(this)
        val accent = ThemeManager.getActiveAccentColor(this) ?: theme.btnAccentBg
        val d = resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()

        val sheet = createDraggableBottomSheet(
            theme = theme,
            horizontalPaddingDp = 18,
            bottomPaddingDp = 20,
            defaultHeightFraction = 0.80f,
        )
        val root = sheet.sheetRoot

        val titleView = TextView(this).apply {
            text = getString(R.string.pc_gamepad_mapping_title)
            textSize = 17f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(theme.primaryText)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).also { it.bottomMargin = dp(10) }
        }
        root.addView(titleView)

        // Preset selector row
        val presetRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).also { it.bottomMargin = dp(12) }
        }
        val listContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }

        lateinit var renderContent: () -> Unit

        fun renderPresets() {
            presetRow.removeAllViews()
            GamepadPreset.entries.forEachIndexed { idx, p ->
                val selected = p == preset
                val chip = TextView(this).apply {
                    text = getString(p.labelRes())
                    textSize = 12f
                    typeface = Typeface.DEFAULT_BOLD
                    gravity = Gravity.CENTER
                    setPadding(dp(8), dp(7), dp(8), dp(7))
                    setTextColor(if (selected) ColorUtil.contrastText(accent) else theme.primaryText)
                    background = GradientDrawable().apply {
                        cornerRadius = 10f * d
                        if (selected) {
                            setColor(accent)
                        } else {
                            setColor(theme.surfaceBg)
                            setStroke(dp(1), theme.btnGhostBorder)
                        }
                    }
                    UiKit.applyRipple(this, theme, radiusDp = 10f)
                    setOnClickListener {
                        it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                        applyPreset(p)
                        renderContent()
                    }
                }
                presetRow.addView(chip, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).also {
                    if (idx > 0) it.marginStart = dp(6)
                })
            }
        }
        root.addView(presetRow)

        // Look sensitivity slider
        val sensRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(8), dp(12), dp(8))
            background = GradientDrawable().apply {
                cornerRadius = 12f * d
                setColor(theme.surfaceBg)
                setStroke(dp(1), theme.btnGhostBorder)
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).also { it.bottomMargin = dp(12) }
        }
        sensRow.addView(TextView(this).apply {
            text = getString(R.string.pc_gamepad_look_sensitivity)
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(theme.primaryText)
        })
        val sensVal = TextView(this).apply {
            text = String.format(java.util.Locale.getDefault(), "%d", lookSensitivity)
            textSize = 12.5f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.END
            setTextColor(accent)
            layoutParams = LinearLayout.LayoutParams(dp(30), LinearLayout.LayoutParams.WRAP_CONTENT)
        }
        val sensBar = SeekBar(this).apply {
            max = 31 // 4..35
            progress = (lookSensitivity - 4).coerceIn(0, 31)
            progressTintList = ColorStateList.valueOf(accent)
            thumbTintList = ColorStateList.valueOf(accent)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                .also { it.marginStart = dp(10); it.marginEnd = dp(6) }
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    lookSensitivity = (p + 4).coerceIn(4, 35)
                    sensVal.text = String.format(java.util.Locale.getDefault(), "%d", lookSensitivity)
                    if (fromUser) GamepadPrefs.setLookSensitivity(prefs, lookSensitivity)
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        }
        sensRow.addView(sensBar)
        sensRow.addView(sensVal)
        root.addView(sensRow)

        val scroll = object : ScrollView(this) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val mode = View.MeasureSpec.getMode(heightMeasureSpec)
                val size = View.MeasureSpec.getSize(heightMeasureSpec)
                val constrained = if (mode == View.MeasureSpec.EXACTLY) {
                    heightMeasureSpec
                } else {
                    val limit = if (mode == View.MeasureSpec.AT_MOST) minOf(size, sheet.defaultHeightPx) else sheet.defaultHeightPx
                    View.MeasureSpec.makeMeasureSpec(limit, View.MeasureSpec.AT_MOST)
                }
                super.onMeasure(widthMeasureSpec, constrained)
            }
        }.apply {
            isVerticalScrollBarEnabled = false
            addView(listContainer)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
        }
        root.addView(scroll)

        renderContent = {
            renderPresets()
            listContainer.removeAllViews()
            GamepadButton.entries.forEachIndexed { idx, btn ->
                val cur = bindings[btn] ?: GamepadBinding.None
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(12), dp(9), dp(12), dp(9))
                    isClickable = true
                    isFocusable = true
                    background = GradientDrawable().apply {
                        cornerRadius = 10f * d
                        setColor(theme.surfaceBg)
                        setStroke(dp(1), theme.btnGhostBorder)
                    }
                    UiKit.applyRipple(this, theme, radiusDp = 10f)
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).also { if (idx > 0) it.topMargin = dp(6) }
                    setOnClickListener {
                        it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                        showKeyPickDialog(btn) { chosen ->
                            val updated = bindings.toMutableMap()
                            updated[btn] = chosen
                            preset = GamepadPreset.CUSTOM
                            bindings = updated
                            GamepadPrefs.saveCustomBindings(prefs, updated)
                            gamepadView.updateConfig(controlMode, bindings)
                            refreshHudPills()
                            renderContent()
                        }
                    }
                }
                row.addView(TextView(this).apply {
                    text = btn.shortLabel
                    textSize = 13.5f
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(theme.primaryText)
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                })
                row.addView(TextView(this).apply {
                    text = cur.shortLabel
                    textSize = 12.5f
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(accent)
                    setPadding(dp(10), dp(4), dp(10), dp(4))
                    background = GradientDrawable().apply {
                        cornerRadius = 8f * d
                        setColor(ColorUtil.withAlpha(accent, 0x1E))
                    }
                })
                listContainer.addView(row)
            }
        }

        renderContent()
        sheet.bindScrollableContent(scroll, titleView)
        sheet.show()
    }

    private fun showKeyPickDialog(btn: GamepadButton, onSelected: (GamepadBinding) -> Unit) {
        val options = GamepadBinding.ALL_BINDABLE_OPTIONS
        val current = bindings[btn]
        showPickerSheet(
            title = getString(R.string.pc_gamepad_pick_key_fmt, btn.shortLabel),
            items = options.mapIndexed { idx, opt -> Triple(idx.toString(), opt.shortLabel, opt == current) },
        ) { chosenIdx ->
            chosenIdx.toIntOrNull()?.let { i ->
                if (i in options.indices) onSelected(options[i])
            }
        }
    }
}
