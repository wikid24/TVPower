package com.nic.lgpower.ui.main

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
import com.nic.lgpower.devices.pc.PcInputSink
import com.nic.lgpower.devices.pc.WifiPcClient
import com.nic.lgpower.devices.pc.WifiPcProto
import com.nic.lgpower.devices.roku.RokuProto
import com.nic.lgpower.devices.samsung.SamsungProto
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
import com.nic.lgpower.core.RemotePrefs.PREF_BRIGHTNESS_SWIPE
import com.nic.lgpower.core.RemotePrefs.PREF_FULLSCREEN_TOUCHPAD
import com.nic.lgpower.core.RemotePrefs.PREF_SWIPE_PAD_HAPTIC
import com.nic.lgpower.core.RemotePrefs.PREF_TOUCHPAD_HAPTIC
import com.nic.lgpower.core.RemotePrefs.PREF_VOLUME_SWIPE
import com.nic.lgpower.ui.main.MainActivity.NavPadMode
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

/** Volume/brightness pill drag loops, touchpad & swipe-pad gestures, and dual/hold button helpers. */

internal fun MainActivity.setupMainPillsAndTouchpads() {
    // Volume + Mute
    var volumeDragLevel = 0
    var volumeSentLevel = -1
    val volumeSending = AtomicBoolean(false)
    // With a receiver on ARC the drag is replayed as volume key presses, one step per
    // level, and the loop keeps going after release until it has caught up.
    var volumeStepping = false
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
                                dispatchVolumeRemoteKey(if (up) RemoteKey.VOL_UP else RemoteKey.VOL_DOWN)
                            }
                        }
                        finally { volumeSending.set(false) }
                    }
                } else {
                    val level = volumeDragLevel
                    volumeSentLevel = level
                    val gen = switchGeneration
                    volumeSending.set(false)
                    volumeWriteQueue.submit(level, gen) { dispatchVolumeSet(it) }
                }
            }
            if (volumeStepping && !volumeDragging && volumeDragLevel == volumeSentLevel) {
                volumeSendRunnable = null
                if (supportsLiveVolumeRefresh(activeVolumeTarget())) scheduleVolumeRefresh()
                return
            }
            statusHandler.postDelayed(this, if (volumeStepping) 80 else 50)
        }
    }
    setupPillDrag(
        pillId = R.id.volume_pill,
        barId  = R.id.volume_bar,
        getLevel = { currentVolume },
        onTapUp   = {
                      val redirected = isVolumeRedirected()
                      currentVolume?.let { setVolumeState((it + 1).coerceIn(0, 100), currentMuted, persist = !redirected) }
                      val queuedAt = keyGate.now()
                      keyExecutor.execute {
                          runKey(queuedAt) { dispatchVolumeRemoteKey(RemoteKey.VOL_UP) }
                          if (supportsLiveVolumeRefresh(activeVolumeTarget())) scheduleVolumeRefresh()
                      } },
        onTapDown = {
                      val redirected = isVolumeRedirected()
                      currentVolume?.let { setVolumeState((it - 1).coerceIn(0, 100), currentMuted, persist = !redirected) }
                      val queuedAt = keyGate.now()
                      keyExecutor.execute {
                          runKey(queuedAt) { dispatchVolumeRemoteKey(RemoteKey.VOL_DOWN) }
                          if (supportsLiveVolumeRefresh(activeVolumeTarget())) scheduleVolumeRefresh()
                      } },
        onDragEnd = { level ->
            volumeDragging = false
            val redirected = isVolumeRedirected()
            if (activeVolumeSupportsExactSlider()) setVolumeState(level, currentMuted, persist = !redirected)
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
            val gen = switchGeneration
            volumeWriteQueue.submit(level, gen) { lvl ->
                dispatchVolumeSet(lvl)
                if (supportsLiveVolumeRefresh(activeVolumeTarget())) {
                    runOnUiThread {
                        if (switchGeneration == gen && !isFinishing && !isDestroyed) {
                            scheduleVolumeRefresh()
                        }
                    }
                }
            }
        },
        onDragMove = { level ->
            if (!volumeDragging) {
                volumeDragging = true
                if (volumeSendRunnable == null) {
                    val target = activeVolumeTarget()
                    val exactSlider = target?.let { com.nic.lgpower.core.DeviceCapabilities.forDevice(it).supportsExactVolumeSlider } == true
                    val activeLgArc = !isVolumeRedirected() && lgMode && webOsClient.volumeNeedsKeys
                    volumeStepping = !exactSlider || activeLgArc
                    if (volumeStepping) volumeSentLevel = currentVolume ?: level
                }
            }
            volumeDragLevel = level
            if (volumeStepping) {
                if (volumeSendRunnable == null) {
                    volumeSendRunnable = volumeSendLoop
                    statusHandler.post(volumeSendLoop)
                }
            } else {
                volumeWriteQueue.submit(level, switchGeneration) { dispatchVolumeSet(it) }
            }
        },
        onDragCancel = {
            volumeDragging = false
            statusHandler.removeCallbacks(volumeSendLoop)
            volumeSendRunnable = null
            volumeWriteQueue.dropPending()
            // Snap displayed bar back to the TV's current volume instead of sending a cancelled drag
            if (activeVolumeSupportsExactSlider()) {
                currentVolume?.let { setVolumeState(it, currentMuted, persist = false) }
            }
            if (supportsLiveVolumeRefresh(activeVolumeTarget())) {
                scheduleVolumeRefresh()
            }
        },
        sliderEnabled = { true },
        swipeEnabled = { TvStore.devBool(appPrefs, PREF_VOLUME_SWIPE, true) }
    )
    findViewById<View>(R.id.btn_mute).apply {
        setOnClickListener {
            val nextMuted = !currentMuted
            val v = currentVolume
            val redirected = isVolumeRedirected()
            if (v != null && activeVolumeSupportsExactSlider()) setVolumeState(v, nextMuted, persist = !redirected) else applyMuteUi(nextMuted)
            sendKeyCommand {
                val r = dispatchVolumeRemoteKey(RemoteKey.MUTE)
                if (supportsLiveVolumeRefresh(activeVolumeTarget())) {
                    statusHandler.removeCallbacks(volumeRefreshRunnable)
                    statusHandler.postDelayed(volumeRefreshRunnable, 1500)
                }
                r
            }
        }
        setOnLongClickListener { v ->
            val active = TvStore.active(appPrefs) ?: return@setOnLongClickListener false
            val targets = com.nic.lgpower.devices.common.VolumeTargetLink.eligibleTargets(appPrefs, active.id)
            if (targets.isEmpty()) return@setOnLongClickListener false
            v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            val currentTargetId = com.nic.lgpower.devices.common.VolumeTargetLink.getTargetId(appPrefs, active.id)
            val items = buildList {
                add(Triple("", getString(R.string.settings_volume_target_default), currentTargetId == null))
                targets.forEach { dev ->
                    add(Triple(dev.id, dev.name, dev.id == currentTargetId))
                }
            }
            showPickerSheet(getString(R.string.settings_volume_target), items) { picked ->
                com.nic.lgpower.devices.common.VolumeTargetLink.setTargetId(appPrefs, active.id, picked.ifBlank { null })
                if (picked.isBlank()) {
                    Toast.makeText(this@setupMainPillsAndTouchpads, getString(R.string.volume_target_reset_toast), Toast.LENGTH_SHORT).show()
                    vOrNull<TextView>(R.id.volume_label)?.text = if (lgMode) (currentVolume?.toString() ?: "") else ""
                } else {
                    val chosenName = targets.firstOrNull { it.id == picked }?.name ?: ""
                    Toast.makeText(this@setupMainPillsAndTouchpads, getString(R.string.volume_target_routed_toast_fmt, chosenName), Toast.LENGTH_SHORT).show()
                    refreshRedirectedVolumeState()
                }
            }
            true
        }
    }

    // Right pill (brightness or channel) — configured in onResume via configureRightPill()

    // Input / Source (NVIDIA Shield = Voice Search mic; PC Couch = PC Menu; Android TV / TVs = Input)
    findViewById<View>(R.id.btn_input).setOnClickListener {
        if (shieldMode && !androidTvMode) {
            it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            requestShieldVoiceSearch()
            return@setOnClickListener
        }
        if (isDemoActive()) {
            it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            val dev = TvStore.active(appPrefs)
            val caps = activeMode.caps
            if (caps.supportsLiveInputPicker && dev != null) {
                val items = com.nic.lgpower.core.DemoMode.demoInputsFor(dev.type)
                    .map { inp -> Triple(inp.id, inp.label, false) }
                val previewTitle = if (jellyfinMode) "Jellyfin Players (Preview)" else "Input Source (Preview)"
                showPickerSheet(previewTitle, items) { id ->
                    showDemoAction(if (jellyfinMode) "Switch player → $id" else "Switch input → $id")
                }
            } else {
                showDemoAction(getString(if (samsungMode) R.string.common_source else R.string.remote_input))
            }
            return@setOnClickListener
        }
        if (pcCouchMode) {
            sendKeyCommand { sendPcKeyResult(HidProtocol.KEY_MENU) }
            return@setOnClickListener
        }
        val caps = activeMode.caps
        if (!caps.supportsInputSwitch) return@setOnClickListener
        val dev = TvStore.active(appPrefs) ?: return@setOnClickListener
        it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        val driver = RemoteDriverRegistry.forDevice(dev) ?: return@setOnClickListener
        if (!caps.supportsLiveInputPicker) {
            sendKeyCommand { driver.switchInput(this, appPrefs, dev) }
            return@setOnClickListener
        }
        val gen = switchGeneration
        AppExecutors.io {
            val (inputs, error) = driver.listInputs(this, appPrefs, dev)
            runOnUiThread {
                if (isFinishing || isDestroyed ||
                    !lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED) ||
                    switchGeneration != gen
                ) return@runOnUiThread
                if (error != null || inputs.isEmpty()) {
                    Toast.makeText(this, error ?: getString(R.string.remote_no_inputs_found), Toast.LENGTH_SHORT).show()
                    return@runOnUiThread
                }
                val title = when {
                    lgMode -> getString(R.string.remote_input_source)
                    jellyfinMode -> getString(R.string.remote_jellyfin_players)
                    else -> getString(R.string.remote_brand_inputs_fmt, caps.shortLabel)
                }
                showPickerSheet(title, inputs.map { inp -> Triple(inp.id, inp.label, false) }) { inputId ->
                    if (switchGeneration != gen || isFinishing || isDestroyed) return@showPickerSheet
                    sendCommand { driver.switchInput(this, appPrefs, dev, inputId) }
                }
            }
        }
    }

    // Media row toggle button (TVs swap in the 4-button media row; Kodi/Plex/Jellyfin open Library Browser)
    findViewById<View>(R.id.btn_media).setOnClickListener {
        it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        if (kodiMode || plexMode || jellyfinMode) {
            showMediaLibrarySheet()
            return@setOnClickListener
        }
        if (!colorRowJustDismissed) {
            slideRowId = R.id.media_buttons_row
            colorRowOpen = true
            slideRow().visibility = View.VISIBLE
            findViewById<View>(R.id.normal_bottom_row).visibility = View.GONE
        }
    }
    listOf(
        Triple(R.id.btn_color_red, RemoteKey.RED, ShieldProto.KEYCODE_PROG_RED),
        Triple(R.id.btn_color_green, RemoteKey.GREEN, ShieldProto.KEYCODE_PROG_GREEN),
        Triple(R.id.btn_color_yellow, RemoteKey.YELLOW, ShieldProto.KEYCODE_PROG_YELLOW),
        Triple(R.id.btn_color_blue, RemoteKey.BLUE, ShieldProto.KEYCODE_PROG_BLUE),
        Triple(R.id.btn_media_rew, RemoteKey.REWIND, ShieldProto.KEYCODE_MEDIA_REWIND),
        Triple(R.id.btn_media_play, RemoteKey.PLAY, ShieldProto.KEYCODE_MEDIA_PLAY),
        Triple(R.id.btn_media_pause, RemoteKey.PAUSE, ShieldProto.KEYCODE_MEDIA_PAUSE),
        Triple(R.id.btn_media_play_pause, RemoteKey.PLAY_PAUSE, ShieldProto.KEYCODE_MEDIA_PLAY_PAUSE),
        Triple(R.id.btn_media_ff, RemoteKey.FAST_FORWARD, ShieldProto.KEYCODE_MEDIA_FAST_FORWARD),
    ).forEach { (id, remoteKey, shieldKey) ->
        setShieldHoldButton(findViewById(id), shieldKey) {
            sendKeyCommand { dispatchActiveRemoteKey(remoteKey) }
        }
    }

    // App settings
    findViewById<View>(R.id.btn_app_settings).setOnClickListener {
        startActivity(android.content.Intent(this, SettingsActivity::class.java))
    }

    // Developer Test Lab (only visible when Developer Preview Mode is enabled)
    findViewById<View>(R.id.btn_dev_tools)?.setOnClickListener {
        it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        showDevToolsSheet()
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
            text = getString(if (showSplitMouse) R.string.remote_left else R.string.remote_touchpad_click)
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
        refreshAirMouseUi()
    }

    var shieldPadFallbackActive = false
    var shieldOverlayUsingMouse = false

    fun exitTouchpad() {
        stopAirMouse()
        lockHandler.removeCallbacksAndMessages(null)
        resetBorder()
        isLocked = false
        hasMoved = false
        shieldOverlayUsingMouse = false
        shieldPadFallbackActive = false
        touchpadOverlay?.visibility = View.GONE
        btnExit?.visibility = View.GONE
        touchpadHint?.visibility = View.GONE
        refreshAirMouseUi()
    }
    exitTouchpadFn = ::exitTouchpad

    // Overlay & pad-surface multi-touch gestures (lazily created on first touch so startup avoids eager client init)
    val touchpadHaptic = { TvStore.devBool(appPrefs, PREF_TOUCHPAD_HAPTIC, false) }
    val overlayGesture by lazy { LgTouchpadGesture(webOsClient, resources.displayMetrics.density, hapticMovePx, touchpadHaptic) }
    val shieldOverlayMouseGesture by lazy { ShieldTouchpadGesture(shieldMouseClient, resources.displayMetrics.density, hapticMovePx, touchpadHaptic) }
    val shieldPadMouseGesture by lazy { ShieldTouchpadGesture(shieldMouseClient, resources.displayMetrics.density, hapticMovePx, touchpadHaptic) }
    val shieldStepPx = 28f * resources.displayMetrics.density
    var shieldPadMoved = false
    var shieldPadAccX = 0f
    var shieldPadAccY = 0f
    var shieldPadLastX = 0f
    var shieldPadLastY = 0f
    fun handleShieldDpadFallbackTouch(v: View, event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                shieldPadFallbackActive = true
                shieldPadLastX = event.rawX; shieldPadLastY = event.rawY
                shieldPadAccX = 0f; shieldPadAccY = 0f; shieldPadMoved = false
            }
            MotionEvent.ACTION_MOVE -> {
                if (!shieldPadFallbackActive) return true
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
                val wasActive = shieldPadFallbackActive
                shieldPadFallbackActive = false
                v.parent?.requestDisallowInterceptTouchEvent(false)
                if (wasActive && !shieldPadMoved) {
                    if (touchpadHaptic()) v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    sendKeyCommand { shieldClient.pressOk() }
                }
            }
            MotionEvent.ACTION_CANCEL -> {
                shieldPadFallbackActive = false
                shieldPadMoved = false
                shieldPadAccX = 0f
                shieldPadAccY = 0f
                v.parent?.requestDisallowInterceptTouchEvent(false)
            }
        }
        return true
    }
    fun handleShieldPadTouch(v: View, event: MotionEvent): Boolean {
        val ip = shieldClient.deviceIp
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            if (ip.isNotBlank() && !shieldMouseClient.isPaired(ip)) {
                shieldOverlayUsingMouse = false
                shieldPadFallbackActive = false
                promptShieldMousePairing()
                return true
            }
            if (ip.isNotBlank() && !shieldMouseClient.isReadyFor(ip)) {
                shieldMouseClient.connectIfPaired(ip)
            }
            shieldOverlayUsingMouse = shieldMouseClient.isReadyFor(ip)
            if (shieldOverlayUsingMouse) shieldPadFallbackActive = false
        }
        if (shieldOverlayUsingMouse) {
            val handled = shieldOverlayMouseGesture.onTouch(v, event)
            if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
                shieldOverlayUsingMouse = false
            }
            return handled
        }
        return handleShieldDpadFallbackTouch(v, event)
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
    val swipePadGesture by lazy {
        SwipePadGesture(
            density = resources.displayMetrics.density,
            hapticEnabled = swipePadHaptic,
            onDirection = { dir ->
                val cueId = when (dir) {
                    SwipePadGesture.Direction.UP -> R.id.iv_swipe_up
                    SwipePadGesture.Direction.DOWN -> R.id.iv_swipe_down
                    SwipePadGesture.Direction.LEFT -> R.id.iv_swipe_left
                    SwipePadGesture.Direction.RIGHT -> R.id.iv_swipe_right
                }
                pulseSwipeCue(cueId, 0.32f)
                sendKeyCommand(haptic = false) {
                    val key = when (dir) {
                        SwipePadGesture.Direction.UP -> RemoteKey.UP
                        SwipePadGesture.Direction.DOWN -> RemoteKey.DOWN
                        SwipePadGesture.Direction.LEFT -> RemoteKey.LEFT
                        SwipePadGesture.Direction.RIGHT -> RemoteKey.RIGHT
                    }
                    dispatchActiveRemoteKey(key)
                }
            },
            onOkTap = {
                pulseSwipeCue(R.id.iv_swipe_center, 0.45f)
                sendKeyCommand(haptic = false) { dispatchActiveRemoteKey(RemoteKey.OK) }
            },
            onOkHoldStart = {
                pulseSwipeCue(R.id.iv_swipe_center, 0.45f)
                if (shieldMode && !isDemoActive()) {
                    sendKeyCommand(haptic = false) { shieldClient.sendKey(ShieldProto.KEYCODE_DPAD_CENTER, ShieldProto.DIR_START_LONG) }
                } else if (appleTvMode) {
                    if (isDemoActive()) {
                        showDemoAction("OK (Hold)")
                    } else {
                        sendKeyCommand(haptic = false) {
                            val active = TvStore.active(appPrefs) ?: return@sendKeyCommand com.nic.lgpower.core.CommandResult.Error("No active Apple TV")
                            com.nic.lgpower.devices.appletv.AppleTvDriver.sendSelectHold(this, appPrefs, active)
                        }
                    }
                } else {
                    sendKeyCommand(haptic = false) { dispatchActiveRemoteKey(RemoteKey.OK) }
                }
            },
            onOkHoldEnd = {
                if (shieldMode && !isDemoActive()) {
                    sendShieldKeyRelease(ShieldProto.KEYCODE_DPAD_CENTER)
                }
            },
        )
    }

    // Pad that stands in for the d-pad in Touchpad or Swipe Pad mode
    val padGesture by lazy { LgTouchpadGesture(webOsClient, resources.displayMetrics.density, hapticMovePx, touchpadHaptic) }
    findViewById<View>(R.id.btn_pad_air_mouse)?.apply {
        setOnClickListener { toggleAirMouse(it) }
        setOnLongClickListener { showAirMouseSensitivityPicker(it); true }
    }
    findViewById<View>(R.id.btn_pad_scroll_toggle)?.setOnClickListener { cycleAirMouseScrollSide(it) }
    bindAirMouseScrollWheel(findViewById(R.id.pad_air_mouse_scroll_left))
    bindAirMouseScrollWheel(findViewById(R.id.pad_air_mouse_scroll_right))
    findViewById<View>(R.id.pad_surface)?.addOnLayoutChangeListener { _, _, top, _, bottom, _, oldTop, _, oldBottom ->
        if ((bottom - top) != (oldBottom - oldTop) && isAirMouseActive) {
            refreshAirMouseUi()
        }
    }
    var shieldPadUsingMouse = false
    val padTouchTarget = findViewById<View>(R.id.pad_drag_layer) ?: findViewById(R.id.pad_surface)
    UiKit.excludeLeftEdgeSystemBackGesture(padTouchTarget)
    padTouchTarget.setOnTouchListener { v, event ->
        if (navPadMode == NavPadMode.SWIPE_PAD) {
            return@setOnTouchListener swipePadGesture.onTouch(v, event)
        }
        if (isAirMouseActive) {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> airMouseController.setPaused(true, "pad_drag")
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    airMouseController.setPaused(false, "pad_drag")
                    airMouseController.stabilizeForClick()
                }
            }
        }
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            // The remote sits in a ScrollView that would otherwise take over a vertical drag
            v.parent.requestDisallowInterceptTouchEvent(true)
            if (pcCouchMode) {
                // PC sink stays connected continuously
            } else if (shieldMode) {
                val ip = shieldClient.deviceIp
                if (ip.isNotBlank() && !shieldMouseClient.isPaired(ip)) {
                    shieldPadUsingMouse = false
                    shieldPadFallbackActive = false
                    promptShieldMousePairing()
                    return@setOnTouchListener true
                } else if (ip.isNotBlank()) {
                    if (!shieldMouseClient.isReadyFor(ip)) {
                        shieldMouseClient.connectIfPaired(ip)
                    }
                    shieldPadUsingMouse = shieldMouseClient.isReadyFor(ip)
                    if (shieldPadUsingMouse) shieldPadFallbackActive = false
                } else {
                    shieldPadUsingMouse = false
                }
            } else {
                webOsClient.warmPointerSession()
            }
        }
        when {
            pcCouchMode -> pcCouchPadGesture?.onTouch(v, event) == true
            shieldMode -> {
                if (event.actionMasked == MotionEvent.ACTION_DOWN) maybeAutoSwitchLinkedTvOnInput()
                val handled = if (shieldPadUsingMouse) {
                    shieldPadMouseGesture.onTouch(v, event)
                } else {
                    handleShieldDpadFallbackTouch(v, event)
                }
                if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
                    shieldPadUsingMouse = false
                }
                handled
            }
            else -> padGesture.onTouch(v, event)
        }
    }

    val heldPadMouseButtons = LinkedHashSet<Int>()
    val isPadMouseButtonHeld: () -> Boolean = { heldPadMouseButtons.isNotEmpty() }

    fun bindMouseButton(view: View, buttonCode: Int, webOsFallback: (() -> Unit)? = null) {
        val release: () -> Unit = {
            animRelease(view)
            if (heldPadMouseButtons.remove(view.id)) {
                if (pcCouchMode) {
                    val pcBtn = if (buttonCode == ShieldMouseProto.BTN_RIGHT) HidProtocol.MOUSE_RIGHT else HidProtocol.MOUSE_LEFT
                    pcSink().setMouseButton(pcBtn, false)
                } else if (shieldMode && shieldMouseClient.isReadyFor(shieldClient.deviceIp)) {
                    shieldMouseClient.button(buttonCode, false)
                }
            }
        }
        view.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    v.parent?.requestDisallowInterceptTouchEvent(true)
                    if (isAirMouseActive) airMouseController.stabilizeForClick()
                    v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    animPress(v)
                    if (pcCouchMode) {
                        heldPadMouseButtons.add(view.id)
                        activeHoldReleases[view] = release
                        pcCouchPadGesture?.isExternalButtonHeld = isPadMouseButtonHeld
                        pcCouchOverlayGesture?.isExternalButtonHeld = isPadMouseButtonHeld
                        val pcBtn = if (buttonCode == ShieldMouseProto.BTN_RIGHT) HidProtocol.MOUSE_RIGHT else HidProtocol.MOUSE_LEFT
                        pcSink().wakeLink()
                        pcSink().setMouseButton(pcBtn, true)
                    } else if (shieldMode) {
                        val ip = shieldClient.deviceIp
                        if (shieldMouseClient.isReadyFor(ip)) {
                            heldPadMouseButtons.add(view.id)
                            activeHoldReleases[view] = release
                            maybeAutoSwitchLinkedTvOnInput()
                            shieldMouseClient.button(buttonCode, true)
                        } else if (ip.isNotBlank() && !shieldMouseClient.isPaired(ip)) {
                            promptShieldMousePairing()
                        } else {
                            if (ip.isNotBlank()) shieldMouseClient.connectIfPaired(ip)
                            if (buttonCode == ShieldMouseProto.BTN_LEFT) {
                                sendKeyCommand { shieldClient.pressOk() }
                            } else {
                                sendKeyCommand { shieldClient.pressBack() }
                            }
                        }
                    } else {
                        webOsFallback?.invoke()
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    activeHoldReleases.remove(view)
                    release()
                    v.performClick()
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    activeHoldReleases.remove(view)
                    release()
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
        // Apply press animations BEFORE bindMouseButton / ov touch listener so mouse buttons aren't overwritten
        applyPressAnimations(ov)
        val overlayDragTarget = ov.findViewById<View>(R.id.touchpad_overlay_drag_layer) ?: ov
        UiKit.excludeLeftEdgeSystemBackGesture(overlayDragTarget)
        overlayDragTarget.setOnTouchListener { v, event ->
            if (isLocked && isAirMouseActive) {
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> airMouseController.setPaused(true, "overlay_drag")
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        airMouseController.setPaused(false, "overlay_drag")
                        airMouseController.stabilizeForClick()
                    }
                }
            }
            isLocked && when {
                pcCouchMode -> pcCouchOverlayGesture?.onTouch(v, event) == true
                shieldMode -> {
                    if (event.actionMasked == MotionEvent.ACTION_DOWN) maybeAutoSwitchLinkedTvOnInput()
                    handleShieldPadTouch(v, event)
                }
                else -> overlayGesture.onTouch(v, event)
            }
        }
        ov.findViewById<View>(R.id.btn_touchpad_air_mouse)?.apply {
            setOnClickListener { toggleAirMouse(it) }
            setOnLongClickListener { showAirMouseSensitivityPicker(it); true }
        }
        ov.findViewById<View>(R.id.btn_touchpad_scroll_toggle)?.setOnClickListener { cycleAirMouseScrollSide(it) }
        bindAirMouseScrollWheel(ov.findViewById(R.id.touchpad_air_mouse_scroll_left))
        bindAirMouseScrollWheel(ov.findViewById(R.id.touchpad_air_mouse_scroll_right))
        btnTpBack?.setOnClickListener {
            airMouseController.stabilizeForClick()
            it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            when {
                pcCouchMode -> pcSink().sendKeyTap(HidProtocol.KEY_ESC, 0)
                shieldMode -> sendKeyCommand { shieldClient.pressBack() }
                else -> webOsClient.pointerKey("BACK")
            }
        }
        btnClick?.let { bindMouseButton(it, ShieldMouseProto.BTN_LEFT) { webOsClient.pointerClick() } }
        btnRightClick?.let { bindMouseButton(it, ShieldMouseProto.BTN_RIGHT) }
        btnExit?.setOnClickListener { exitTouchpad() }

        // `touchpad_overlay` is a child of `main_root`, which already applies system-bar &
        // display-cutout padding via SystemBars.applyTo on API 35+. Keep XML margins directly
        // so insets are never doubled.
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
                    animPress(v)
                    v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    true
                }
                MotionEvent.ACTION_UP -> {
                    animRelease(v)
                    cycleNavPadMode()
                    v.performClick()
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    animRelease(v)
                    true
                }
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
                if (!shieldMode && !pcCouchMode) webOsClient.warmPointerSession()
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
                    if (shieldMouseClient.isReadyFor(shieldClient.deviceIp)) {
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
                moveAccumulator += kotlin.math.hypot(dx.toDouble(), dy.toDouble()).toFloat()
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
                    webOsClient.pointerMove(sendDx, sendDy)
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

internal fun MainActivity.setShieldHoldButton(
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
        if (!(shieldMode && !isDemoActive())) onWebOsClick()
    }
    view.setOnTouchListener { v, event ->
        val shieldActive = shieldMode && !isDemoActive()
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (shieldActive) releaseAllActiveHolds()
                animPress(v)
                if (!shieldActive) return@setOnTouchListener false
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
                if (held || shieldActive) {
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

internal fun MainActivity.setDualPressButton(
    view: View,
    onShortPress: () -> Unit,
    onLongPress: () -> Unit,
    shieldHoldKeyCode: Int? = null,
    hasDistinctLongPress: () -> Boolean = { true },
) {
    val handler = Handler(Looper.getMainLooper())
    val slop = android.view.ViewConfiguration.get(view.context).scaledTouchSlop.toFloat()
    var downActive = false
    var longTriggered = false
    var shieldHeld = false
    val longRunnable = Runnable {
        if (downActive) {
            longTriggered = true
            view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            if (!shieldHeld) onLongPress()
        }
    }
    val cancelDown = {
        animRelease(view)
        view.isPressed = false
        view.parent?.requestDisallowInterceptTouchEvent(false)
        handler.removeCallbacks(longRunnable)
        activeHoldReleases.remove(view)
        downActive = false
        if (shieldHeld && shieldHoldKeyCode != null) {
            shieldHeld = false
            sendShieldKeyRelease(shieldHoldKeyCode)
        }
    }
    view.setOnClickListener {
        if (!downActive) onShortPress()
    }
    view.setOnTouchListener { v, event ->
        val shieldActive = shieldMode && !isDemoActive()
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (shieldActive) releaseAllActiveHolds()
                v.drawableHotspotChanged(event.x, event.y)
                animPress(v)
                v.isPressed = true
                v.parent?.requestDisallowInterceptTouchEvent(true)
                downActive = true
                longTriggered = false
                activeHoldReleases[v] = cancelDown
                if (shieldActive && shieldHoldKeyCode != null) {
                    shieldHeld = true
                    sendKeyCommand { shieldClient.sendKey(shieldHoldKeyCode, ShieldProto.DIR_START_LONG) }
                }
                if (shieldHeld || hasDistinctLongPress()) {
                    handler.postDelayed(
                        longRunnable,
                        android.view.ViewConfiguration.getLongPressTimeout().toLong(),
                    )
                }
                true
            }
            MotionEvent.ACTION_MOVE -> {
                if (downActive) {
                    v.drawableHotspotChanged(event.x, event.y)
                    val outside = event.x < -slop || event.y < -slop ||
                        event.x > v.width + slop || event.y > v.height + slop
                    if (outside && !shieldHeld) {
                        cancelDown()
                    }
                }
                true
            }
            MotionEvent.ACTION_UP -> {
                val fireShort = downActive && !longTriggered && !shieldHeld
                cancelDown()
                if (fireShort) {
                    v.playSoundEffect(android.view.SoundEffectConstants.CLICK)
                    onShortPress()
                }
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

