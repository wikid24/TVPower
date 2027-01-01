package com.nic.lgpower.ui.gestures

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Display
import android.view.Surface

/**
 * Lifecycle-safe Android [SensorManager] controller for Air Mouse mode.
 *
 * - Zero permissions required (uses `SENSOR_DELAY_GAME`).
 * - Zero battery drain when inactive: listeners are only registered while [isActive] is true and
 *   unregistered immediately on [stop] (including `Activity.onPause()`).
 * - Automatically remaps gyro + gravity vectors for portrait & landscape display rotations with
 *   a cached rotation updated via [DisplayManager.DisplayListener] (zero Binder IPC in sensor loop).
 */
class AirMouseController(
    context: Context,
    private val onMove: (dx: Int, dy: Int) -> Unit,
) : SensorEventListener {

    private val appContext = context.applicationContext
    private val sensorManager = appContext.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
    private val displayManager = appContext.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private val gyroSensor: Sensor? = sensorManager?.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
    private val gravitySensor: Sensor? = sensorManager?.getDefaultSensor(Sensor.TYPE_GRAVITY)
        ?: sensorManager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)

    private val engine = AirMouseEngine()

    @Volatile var isActive: Boolean = false
        private set

    private val pauseLock = Any()
    private val clutchSources = LinkedHashSet<String>()
    @Volatile private var clutchPaused: Boolean = false
    @Volatile private var focusPaused: Boolean = false
    @Volatile private var keyboardPaused: Boolean = false
    @Volatile private var cachedDisplayRotation: Int = Surface.ROTATION_0

    private var onStateChanged: ((Boolean) -> Unit)? = null

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = Unit
        override fun onDisplayRemoved(displayId: Int) = Unit
        override fun onDisplayChanged(displayId: Int) {
            if (displayId == Display.DEFAULT_DISPLAY && isActive) {
                refreshDisplayRotation()
            }
        }
    }

    fun setOnStateChanged(listener: ((Boolean) -> Unit)?) {
        onStateChanged = listener
    }

    fun setSensitivity(sensitivity: Float) {
        engine.sensitivity = sensitivity
    }

    fun setBaseGain(gainPxPerRad: Float) {
        engine.baseGainPxPerRad = gainPxPerRad
    }

    fun isAvailable(): Boolean = gyroSensor != null

    fun refreshDisplayRotation() {
        cachedDisplayRotation = readDisplayRotation()
    }

    fun start(sensitivity: Float = engine.sensitivity, gainPxPerRad: Float = engine.baseGainPxPerRad): Boolean {
        val sm = sensorManager ?: return false
        val gyro = gyroSensor ?: return false
        engine.sensitivity = sensitivity
        engine.baseGainPxPerRad = gainPxPerRad
        if (isActive) {
            refreshDisplayRotation()
            return true
        }
        synchronized(pauseLock) {
            clutchSources.clear()
            clutchPaused = false
            focusPaused = false
            keyboardPaused = false
            engine.reset()
        }
        refreshDisplayRotation()
        val ok = sm.registerListener(this, gyro, SensorManager.SENSOR_DELAY_GAME)
        if (!ok) return false
        gravitySensor?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_UI) }
        runCatching { displayManager?.registerDisplayListener(displayListener, mainHandler) }
        isActive = true
        onStateChanged?.invoke(true)
        return true
    }

    fun stop() {
        if (!isActive) return
        isActive = false
        synchronized(pauseLock) {
            clutchSources.clear()
            clutchPaused = false
            focusPaused = false
            keyboardPaused = false
            engine.reset()
        }
        runCatching { sensorManager?.unregisterListener(this) }
        runCatching { displayManager?.unregisterDisplayListener(displayListener) }
        onStateChanged?.invoke(false)
    }

    /** Touch-clutch pause (e.g. holding finger on touchpad or scroll wheel). Supports concurrent multi-touch sources. */
    fun setPaused(paused: Boolean, source: String = "default") {
        if (!isActive) return
        synchronized(pauseLock) {
            if (!isActive) return
            if (paused) clutchSources.add(source) else clutchSources.remove(source)
            clutchPaused = clutchSources.isNotEmpty()
            engine.setPaused(clutchPaused || focusPaused || keyboardPaused)
        }
    }

    /**
     * Releases all active touch-clutch sources (e.g. after Android's Predictive Back / system
     * gesture drops `ACTION_UP` without delivering `ACTION_CANCEL` to the touchpad view).
     */
    fun clearClutch() {
        synchronized(pauseLock) {
            val hadClutch = clutchSources.isNotEmpty() || clutchPaused
            clutchSources.clear()
            clutchPaused = false
            if (isActive && hadClutch) {
                engine.setPaused(focusPaused || keyboardPaused)
            }
        }
    }

    /** Window-focus pause (e.g. while a modal picker sheet or dialog is open above the remote). */
    fun setFocusPaused(paused: Boolean) {
        if (!isActive) return
        val shouldRefresh: Boolean
        synchronized(pauseLock) {
            if (!isActive) return
            // No view can legitimately keep holding a touch clutch across a window-focus transition.
            clutchSources.clear()
            clutchPaused = false
            focusPaused = paused
            shouldRefresh = !paused
            engine.setPaused(focusPaused || keyboardPaused)
        }
        if (shouldRefresh) refreshDisplayRotation()
    }

    /** Temporarily freezes cursor motion while the Android keyboard is open or actively typing. */
    fun setKeyboardPaused(paused: Boolean) {
        val resumedFromKeyboard: Boolean
        synchronized(pauseLock) {
            if (!isActive) {
                keyboardPaused = false
                return
            }
            val wasPaused = keyboardPaused
            keyboardPaused = paused
            resumedFromKeyboard = wasPaused && !paused
            if (resumedFromKeyboard) {
                // Closing the keyboard via an edge back-swipe often drops ACTION_UP on the touchpad
                // without sending ACTION_CANCEL; clear any orphaned clutch so aiming resumes cleanly.
                clutchSources.clear()
                clutchPaused = false
                engine.suppressForClick(SystemClock.uptimeMillis(), KEYBOARD_RESUME_STABILIZE_MS)
            }
            engine.setPaused(clutchPaused || focusPaused || keyboardPaused)
        }
        if (resumedFromKeyboard) refreshDisplayRotation()
    }

    fun stabilizeForClick(durationMs: Long = AirMouseEngine.CLICK_STABILIZE_MS) {
        if (isActive) engine.suppressForClick(SystemClock.uptimeMillis(), durationMs)
    }

    private val deltaOut = IntArray(2)

    override fun onSensorChanged(event: SensorEvent) {
        if (!isActive || event.values.size < 3) return
        val x = event.values[0]
        val y = event.values[1]
        val z = event.values[2]
        val rx: Float
        val ry: Float
        when (cachedDisplayRotation) {
            Surface.ROTATION_90 -> { rx = -y; ry = x }
            Surface.ROTATION_180 -> { rx = -x; ry = -y }
            Surface.ROTATION_270 -> { rx = y; ry = -x }
            else -> { rx = x; ry = y }
        }
        when (event.sensor.type) {
            Sensor.TYPE_GRAVITY, Sensor.TYPE_ACCELEROMETER -> {
                engine.updateGravity(rx, ry, z)
            }
            Sensor.TYPE_GYROSCOPE -> {
                if (engine.processGyroSample(rx, ry, z, event.timestamp, SystemClock.uptimeMillis(), deltaOut)) {
                    onMove(deltaOut[0], deltaOut[1])
                }
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    private fun readDisplayRotation(): Int = runCatching {
        displayManager?.getDisplay(Display.DEFAULT_DISPLAY)?.rotation ?: Surface.ROTATION_0
    }.getOrDefault(Surface.ROTATION_0)

    companion object {
        const val KEYBOARD_RESUME_STABILIZE_MS = 180L

        fun isSupported(context: Context): Boolean {
            val sm = context.applicationContext.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
            return sm?.getDefaultSensor(Sensor.TYPE_GYROSCOPE) != null
        }
    }
}
