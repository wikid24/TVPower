package com.nic.lgpower.ui.gestures

import com.nic.lgpower.core.TvStore
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * Pure, JVM-testable gyroscope-to-cursor DSP engine for Air Mouse aiming.
 *
 * Uses the device's gravity unit vector (when available) to project 3-axis angular velocity onto
 * true world-horizontal yaw and world-vertical pitch — so aiming stays natural whether the phone
 * is held flat, upright, at a relaxed couch angle, or tilted slightly sideways.
 *
 * Features:
 * - Micro-tremor deadzone so holding steady over small UI buttons doesn't jitter.
 * - Gentle nonlinear acceleration for precise fine aiming + effortless cross-screen flicks.
 * - Low-pass smoothing + sub-pixel fractional carry.
 * - Brief click-stabilization freeze so tapping Click never nudges the cursor off target.
 */
class AirMouseEngine(
    @Volatile var sensitivity: Float = DEFAULT_SENSITIVITY,
    @Volatile var baseGainPxPerRad: Float = DEFAULT_GAIN_PX_PER_RAD,
) {
    // Normalized world-UP vector in phone display coordinates (defaults to 45° natural couch hold)
    private var upX = 0f
    private var upY = 0.7071f
    private var upZ = 0.7071f
    // Precomputed world-horizontal right axis (screen +X orthogonalized against up)
    private var rightX = 1f
    private var rightY = 0f
    private var rightZ = 0f
    private var hasRightAxis = true

    // Smoothed angular velocities (rad/s)
    private var smoothYaw = 0f
    private var smoothPitch = 0f

    // Sub-pixel carry across samples
    private var carryX = 0f
    private var carryY = 0f

    private var lastTimestampNs: Long = 0L
    @Volatile private var paused: Boolean = false
    @Volatile private var suppressUntilMs: Long = 0L

    /** Updates world-UP direction from a gravity or low-pass accelerometer reading (display-aligned). */
    @Synchronized
    fun updateGravity(gx: Float, gy: Float, gz: Float) {
        val norm = hypot(hypot(gx.toDouble(), gy.toDouble()), gz.toDouble()).toFloat()
        if (norm < 1e-3f) return
        val ux = gx / norm
        val uy = gy / norm
        val uz = gz / norm
        upX = ux
        upY = uy
        upZ = uz
        val rx = 1f - ux * ux
        val ry = -ux * uy
        val rz = -ux * uz
        val rNorm = hypot(hypot(rx.toDouble(), ry.toDouble()), rz.toDouble()).toFloat()
        if (rNorm > 0.15f) {
            rightX = rx / rNorm
            rightY = ry / rNorm
            rightZ = rz / rNorm
            hasRightAxis = true
        } else {
            hasRightAxis = false
        }
    }

    /** Clutch pause (e.g., while holding finger to reposition wrist). Clears carry cleanly. */
    @Synchronized
    fun setPaused(isPaused: Boolean) {
        if (paused == isPaused) return
        paused = isPaused
        smoothYaw = 0f
        smoothPitch = 0f
        carryX = 0f
        carryY = 0f
        lastTimestampNs = 0L
    }

    /** Temporarily freezes cursor motion so tapping a Click button never jerks the cursor. */
    @Synchronized
    fun suppressForClick(nowMs: Long, durationMs: Long = CLICK_STABILIZE_MS) {
        suppressUntilMs = maxOf(suppressUntilMs, nowMs + durationMs)
        smoothYaw = 0f
        smoothPitch = 0f
        carryX = 0f
        carryY = 0f
    }

    @Synchronized
    fun reset() {
        smoothYaw = 0f
        smoothPitch = 0f
        carryX = 0f
        carryY = 0f
        lastTimestampNs = 0L
        paused = false
        suppressUntilMs = 0L
    }

    /**
     * Zero-allocation hot-path version of [onGyroSample] for 100–400 Hz sensor callbacks.
     * Writes `(dx, dy)` into `out[0]` and `out[1]` and returns `true` when movement should be emitted.
     */
    @Synchronized
    fun processGyroSample(
        wx: Float,
        wy: Float,
        wz: Float,
        timestampNs: Long,
        nowMs: Long,
        out: IntArray,
    ): Boolean {
        if (paused || nowMs < suppressUntilMs) {
            lastTimestampNs = timestampNs
            return false
        }

        val prev = lastTimestampNs
        lastTimestampNs = timestampNs
        if (prev == 0L || timestampNs <= prev) return false

        // Clamp dt to protect against sensor pauses or thread stalls
        val dt = ((timestampNs - prev) / 1_000_000_000.0f).coerceIn(0.001f, 0.05f)

        // 1. Horizontal aiming: yaw around world-UP vector (right-hand rule: turning right = -dot(w, up))
        val rawYawRight = -(wx * upX + wy * upY + wz * upZ)

        // 2. Vertical aiming: pitch around precomputed world-horizontal right axis
        val rawPitchDown = if (hasRightAxis) {
            -(wx * rightX + wy * rightY + wz * rightZ)
        } else {
            // Degenerate case (phone held completely sideways): fall back to local X
            -wx
        }

        // 3. Exponential smoothing to suppress MEMS jitter while keeping <10 ms responsiveness
        smoothYaw += SMOOTH_ALPHA * (rawYawRight - smoothYaw)
        smoothPitch += SMOOTH_ALPHA * (rawPitchDown - smoothPitch)

        // 4. Radial deadzone so resting hand tremor produces zero drift
        val speed = hypot(smoothYaw.toDouble(), smoothPitch.toDouble()).toFloat()
        if (speed <= DEADZONE_RAD_S) {
            return false
        }
        val activeScale = (speed - DEADZONE_RAD_S) / speed
        val effYaw = smoothYaw * activeScale
        val effPitch = smoothPitch * activeScale
        val effSpeed = speed - DEADZONE_RAD_S

        // 5. Gentle acceleration curve (precise slow aim + quick cross-screen flicks)
        val accel = 1f + (effSpeed * ACCEL_SLOPE).coerceAtMost(MAX_ACCEL_BOOST)
        val gain = baseGainPxPerRad * sensitivity.coerceIn(MIN_SENSITIVITY, MAX_SENSITIVITY) * accel

        val deltaX = effYaw * dt * gain + carryX
        val deltaY = effPitch * dt * gain + carryY
        val outX = deltaX.roundToInt().coerceIn(-MAX_STEP_PX, MAX_STEP_PX)
        val outY = deltaY.roundToInt().coerceIn(-MAX_STEP_PX, MAX_STEP_PX)
        carryX = deltaX - outX
        carryY = deltaY - outY

        if (outX == 0 && outY == 0) return false
        out[0] = outX
        out[1] = outY
        return true
    }

    /**
     * Processes one display-aligned gyroscope sample (`wx, wy, wz` in rad/s) and returns integer
     * pointer deltas `(dx, dy)` in screen pixels, or `null` if no movement should be emitted.
     */
    fun onGyroSample(
        wx: Float,
        wy: Float,
        wz: Float,
        timestampNs: Long,
        nowMs: Long,
    ): Pair<Int, Int>? {
        val out = IntArray(2)
        return if (processGyroSample(wx, wy, wz, timestampNs, nowMs, out)) out[0] to out[1] else null
    }

    enum class ScrollWheelSide(
        val key: String,
        @param:androidx.annotation.DrawableRes val iconRes: Int,
        @param:androidx.annotation.StringRes val descRes: Int,
        @param:androidx.annotation.StringRes val shortLabelRes: Int,
    ) {
        RIGHT(
            "right",
            com.nic.lgpower.R.drawable.ic_scroll_right,
            com.nic.lgpower.R.string.air_mouse_scroll_right,
            com.nic.lgpower.R.string.air_mouse_scroll_short_right,
        ),
        LEFT(
            "left",
            com.nic.lgpower.R.drawable.ic_scroll_left,
            com.nic.lgpower.R.string.air_mouse_scroll_left,
            com.nic.lgpower.R.string.air_mouse_scroll_short_left,
        ),
        BOTH(
            "both",
            com.nic.lgpower.R.drawable.ic_scroll_both,
            com.nic.lgpower.R.string.air_mouse_scroll_both,
            com.nic.lgpower.R.string.air_mouse_scroll_short_both,
        ),
        OFF(
            "off",
            com.nic.lgpower.R.drawable.ic_scroll_off,
            com.nic.lgpower.R.string.air_mouse_scroll_off,
            com.nic.lgpower.R.string.air_mouse_scroll_short_off,
        );

        val showLeft: Boolean get() = this == LEFT || this == BOTH
        val showRight: Boolean get() = this == RIGHT || this == BOTH

        fun next(): ScrollWheelSide = when (this) {
            RIGHT -> LEFT
            LEFT -> BOTH
            BOTH -> OFF
            OFF -> RIGHT
        }

        companion object {
            fun fromKey(key: String?): ScrollWheelSide =
                entries.firstOrNull { it.key == key } ?: RIGHT
        }
    }

    /**
     * Height preset for Left / Right mouse click buttons while Air Mouse mode is active so they
     * expand upward into natural thumb-reach territory instead of sitting only at the bottom bezel.
     */
    enum class ClickButtonSize(
        val key: String,
        val heightFraction: Float,
        val minDp: Float,
        val maxDp: Float,
        @param:androidx.annotation.StringRes val labelRes: Int,
    ) {
        COMPACT("compact", 0f, 36f, 44f, com.nic.lgpower.R.string.air_mouse_btn_size_compact),
        MEDIUM("medium", 0.34f, 72f, 165f, com.nic.lgpower.R.string.air_mouse_btn_size_medium),
        LARGE("large", 0.48f, 96f, 225f, com.nic.lgpower.R.string.air_mouse_btn_size_large),
        EXTRA_LARGE("xl", 0.62f, 120f, 285f, com.nic.lgpower.R.string.air_mouse_btn_size_xl);

        /**
         * Computes the pixel height of the click button row for a touchpad of height [surfaceHeightPx],
         * preserving at least [topReservePx] above the buttons for top pills, clutch pause, and scroll wheel.
         */
        fun computeHeightPx(
            baseHeightPx: Int,
            surfaceHeightPx: Int,
            density: Float,
            topReservePx: Int,
        ): Int {
            if (this == COMPACT || heightFraction <= 0f) return baseHeightPx
            val maxAllowed = (surfaceHeightPx - topReservePx).coerceAtLeast(baseHeightPx)
            if (surfaceHeightPx <= 0) {
                return (minDp * density).toInt().coerceAtLeast(baseHeightPx)
            }
            val raw = (surfaceHeightPx * heightFraction).toInt()
            val minPx = (minDp * density).toInt().coerceAtLeast(baseHeightPx)
            val maxPx = (maxDp * density).toInt().coerceAtLeast(minPx)
            return raw.coerceIn(minPx, maxPx).coerceAtMost(maxAllowed)
        }

        companion object {
            val DEFAULT: ClickButtonSize = LARGE

            fun fromKey(key: String?): ClickButtonSize =
                entries.firstOrNull { it.key == key } ?: DEFAULT
        }
    }

    companion object {
        const val PREF_ENABLED = "air_mouse_enabled"
        const val PREF_SENSITIVITY = "air_mouse_sensitivity"
        const val PREF_SCROLL_WHEEL_SIDE = "air_mouse_scroll_side"
        const val PREF_CLICK_BUTTON_SIZE = "air_mouse_click_size"
        const val DEFAULT_SENSITIVITY = 1.0f
        const val MIN_SENSITIVITY = 0.4f
        const val MAX_SENSITIVITY = 2.5f

        const val DEFAULT_GAIN_PX_PER_RAD = 920f
        const val DEADZONE_RAD_S = 0.038f
        const val SMOOTH_ALPHA = 0.48f
        const val ACCEL_SLOPE = 0.42f
        const val MAX_ACCEL_BOOST = 1.35f
        const val MAX_STEP_PX = 127
        const val CLICK_STABILIZE_MS = 120L

        data class SensitivityPreset(
            val multiplier: Float,
            @param:androidx.annotation.StringRes val labelRes: Int,
        )

        val SENSITIVITY_PRESETS: List<SensitivityPreset> = listOf(
            SensitivityPreset(0.65f, com.nic.lgpower.R.string.air_mouse_preset_low),
            SensitivityPreset(1.0f, com.nic.lgpower.R.string.settings_air_mouse_balanced),
            SensitivityPreset(1.4f, com.nic.lgpower.R.string.air_mouse_preset_fast),
            SensitivityPreset(1.85f, com.nic.lgpower.R.string.air_mouse_preset_very_fast),
            SensitivityPreset(2.35f, com.nic.lgpower.R.string.air_mouse_preset_ultra),
        )

        fun isEnabled(prefs: android.content.SharedPreferences, deviceId: String?): Boolean {
            if (!deviceId.isNullOrBlank()) {
                val devKey = "${PREF_ENABLED}_$deviceId"
                if (prefs.contains(devKey)) return prefs.getBoolean(devKey, true)
            }
            return prefs.getBoolean(PREF_ENABLED, true)
        }

        fun setEnabled(prefs: android.content.SharedPreferences, deviceId: String?, enabled: Boolean) {
            val key = if (!deviceId.isNullOrBlank()) "${PREF_ENABLED}_$deviceId" else PREF_ENABLED
            prefs.edit().putBoolean(key, enabled).apply()
        }

        fun getSensitivity(prefs: android.content.SharedPreferences, deviceId: String?): Float {
            if (!deviceId.isNullOrBlank()) {
                val devKey = "${PREF_SENSITIVITY}_$deviceId"
                if (prefs.contains(devKey)) {
                    return prefs.getFloat(devKey, DEFAULT_SENSITIVITY).coerceIn(MIN_SENSITIVITY, MAX_SENSITIVITY)
                }
            }
            return prefs.getFloat(PREF_SENSITIVITY, DEFAULT_SENSITIVITY).coerceIn(MIN_SENSITIVITY, MAX_SENSITIVITY)
        }

        fun setSensitivity(prefs: android.content.SharedPreferences, deviceId: String?, value: Float) {
            val clamped = value.coerceIn(MIN_SENSITIVITY, MAX_SENSITIVITY)
            val key = if (!deviceId.isNullOrBlank()) "${PREF_SENSITIVITY}_$deviceId" else PREF_SENSITIVITY
            prefs.edit().putFloat(key, clamped).apply()
        }

        fun defaultScrollWheelSideForType(deviceType: String?): ScrollWheelSide = when (deviceType) {
            TvStore.TYPE_WIFI_PC, TvStore.TYPE_BT_PC -> ScrollWheelSide.RIGHT
            else -> ScrollWheelSide.OFF
        }

        fun getScrollWheelSide(
            prefs: android.content.SharedPreferences,
            deviceId: String? = null,
            deviceType: String? = null,
        ): ScrollWheelSide {
            if (!deviceId.isNullOrBlank()) {
                val devKey = "${PREF_SCROLL_WHEEL_SIDE}_$deviceId"
                if (prefs.contains(devKey)) {
                    return ScrollWheelSide.fromKey(prefs.getString(devKey, null))
                }
            }
            val fallback = defaultScrollWheelSideForType(deviceType)
            val useLegacyGlobal = deviceType == null ||
                deviceType == TvStore.TYPE_WIFI_PC ||
                deviceType == TvStore.TYPE_BT_PC
            if (useLegacyGlobal && prefs.contains(PREF_SCROLL_WHEEL_SIDE)) {
                return ScrollWheelSide.fromKey(prefs.getString(PREF_SCROLL_WHEEL_SIDE, fallback.key))
            }
            return fallback
        }

        fun setScrollWheelSide(
            prefs: android.content.SharedPreferences,
            deviceId: String?,
            side: ScrollWheelSide,
        ) {
            val key = if (!deviceId.isNullOrBlank()) "${PREF_SCROLL_WHEEL_SIDE}_$deviceId" else PREF_SCROLL_WHEEL_SIDE
            prefs.edit().putString(key, side.key).apply()
        }

        fun cycleScrollWheelSide(
            prefs: android.content.SharedPreferences,
            deviceId: String? = null,
            deviceType: String? = null,
        ): ScrollWheelSide {
            val next = getScrollWheelSide(prefs, deviceId, deviceType).next()
            setScrollWheelSide(prefs, deviceId, next)
            return next
        }

        fun getClickButtonSize(
            prefs: android.content.SharedPreferences,
            deviceId: String? = null,
        ): ClickButtonSize {
            if (!deviceId.isNullOrBlank()) {
                val devKey = "${PREF_CLICK_BUTTON_SIZE}_$deviceId"
                if (prefs.contains(devKey)) {
                    return ClickButtonSize.fromKey(prefs.getString(devKey, null))
                }
            }
            if (prefs.contains(PREF_CLICK_BUTTON_SIZE)) {
                return ClickButtonSize.fromKey(prefs.getString(PREF_CLICK_BUTTON_SIZE, null))
            }
            return ClickButtonSize.DEFAULT
        }

        fun setClickButtonSize(
            prefs: android.content.SharedPreferences,
            deviceId: String?,
            size: ClickButtonSize,
        ) {
            val key = if (!deviceId.isNullOrBlank()) "${PREF_CLICK_BUTTON_SIZE}_$deviceId" else PREF_CLICK_BUTTON_SIZE
            prefs.edit().putString(key, size.key).apply()
        }

        fun clickButtonSizeLabel(context: android.content.Context, size: ClickButtonSize): String =
            context.getString(size.labelRes)

        fun removeForDevice(prefs: android.content.SharedPreferences, deviceId: String) {
            if (deviceId.isBlank()) return
            prefs.edit()
                .remove("${PREF_ENABLED}_$deviceId")
                .remove("${PREF_SENSITIVITY}_$deviceId")
                .remove("${PREF_SCROLL_WHEEL_SIDE}_$deviceId")
                .remove("${PREF_CLICK_BUTTON_SIZE}_$deviceId")
                .apply()
        }

        @androidx.annotation.StringRes
        fun sensitivityLabelRes(value: Float): Int =
            SENSITIVITY_PRESETS.minByOrNull { abs(it.multiplier - value) }?.labelRes
                ?: com.nic.lgpower.R.string.settings_air_mouse_balanced

        fun sensitivityLabel(context: android.content.Context, value: Float): String =
            context.getString(sensitivityLabelRes(value))

        /**
         * Remaps hardware `(x, y, z)` sensor coordinates into the current display orientation
         * (`Surface.ROTATION_0/90/180/270`) so Air Mouse works identically in portrait & landscape.
         */
        fun remapForDisplayRotation(
            x: Float,
            y: Float,
            z: Float,
            surfaceRotation: Int,
        ): Triple<Float, Float, Float> = when (surfaceRotation) {
            1 -> Triple(y, -x, z)   // ROTATION_90 (landscape counter-clockwise)
            2 -> Triple(-x, -y, z)  // ROTATION_180
            3 -> Triple(-y, x, z)   // ROTATION_270 (landscape clockwise)
            else -> Triple(x, y, z) // ROTATION_0 (portrait)
        }
    }
}
