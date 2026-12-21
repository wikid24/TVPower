package com.nic.lgpower.ui.main

import android.content.SharedPreferences
import com.nic.lgpower.core.DeviceCapabilities
import com.nic.lgpower.core.TvStore
import com.nic.lgpower.devices.pc.PcExperimental
import com.nic.lgpower.ui.gestures.PcTouchpadGesture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/** What the pill on the right of the d-pad does. */
enum class RightPill(val key: String, val label: String) {
    BRIGHTNESS("brightness", "Brightness"),
    CHANNEL("channel", "Channel buttons");

    companion object {
        private const val PREF = "right_pill"

        fun get(prefs: SharedPreferences): RightPill =
            when (prefs.getString(TvStore.devKey(prefs, PREF), null)) {
                CHANNEL.key -> CHANNEL
                BRIGHTNESS.key, "brightness_slider", "brightness_buttons" -> BRIGHTNESS
                else -> BRIGHTNESS
            }

        fun set(prefs: SharedPreferences, mode: RightPill) =
            prefs.edit().putString(TvStore.devKey(prefs, PREF), mode.key).apply()
    }
}

/**
 * A held button queues repeat ticks behind a slow connect or key press. Each tick carries its
 * hold's id and sequence number so that, once the finger lifts, the leftovers are dropped,
 * and while it is still down only the newest tick runs instead of all of them at once.
 */
class HoldTracker {
    private val ids = AtomicLong(0)
    private val latest = ConcurrentHashMap<Long, Long>()

    fun begin(): Long = ids.incrementAndGet().also { latest[it] = 0L }

    fun end(hold: Long) { latest.remove(hold) }

    /** Numbers a new tick of [hold]; null when the hold has already ended. */
    fun tick(hold: Long): Long? = latest.computeIfPresent(hold) { _, n -> n + 1 }

    fun shouldRun(hold: Long, tick: Long) = latest[hold] == tick
}

/**
 * Key presses run one at a time and each can wait out a connect deadline, so taps queued
 * behind a failed one would otherwise each wait their own full timeout. A press that was
 * queued before the latest failure is skipped instead of retried; one tapped afterwards runs.
 */
class KeyFailGate(private val clock: () -> Long = System::currentTimeMillis) {
    @Volatile private var failedAt = Long.MIN_VALUE

    fun now() = clock()

    /** Runs [block] unless a press failed after [queuedAt]; null means it was skipped. */
    fun <T> run(queuedAt: Long, failed: (T) -> Boolean, block: () -> T): T? {
        if (failedAt >= queuedAt) return null
        return block().also { if (failed(it)) failedAt = clock() }
    }
}

/**
 * Cohesive runtime state holder for PC Remote mode (touchpad gestures, modifier latches,
 * keyboard input buffer, LED mask, Bluetooth reconnect flags, and shortcut edit mode).
 * Keeps [MainActivity] free of 16+ loose `pc*` / `bt*` fields.
 */
internal class PcModeState(private val onBackStateChanged: () -> Unit) {
    var touchpadGesture: PcTouchpadGesture? = null
    var couchOverlayGesture: PcTouchpadGesture? = null
    var couchPadGesture: PcTouchpadGesture? = null
    var controlsInitialized: Boolean = false
    var inputFocused: Boolean = false
        set(value) {
            field = value
            onBackStateChanged()
        }
    var oneShotMods: Int = 0
    var lockedMods: Int = 0
    var ledMask: Int = 0
    var resettingInput: Boolean = false
    var lastSentText: String = ""
    var cursorPos: Int = 0
    var pendingEditRunnable: Runnable? = null
    var fnDrawerOpen: Boolean = false
    var keyRepeatRunnable: Runnable? = null
    var bannerRevealRunnable: Runnable? = null
    var btManualReconnectAttempt: Boolean = false
    var btReconnectFailedOnce: Boolean = false
    var lastShortcutsSig: String = ""

    fun resetSession() {
        btManualReconnectAttempt = false
        btReconnectFailedOnce = false
        oneShotMods = 0
        lockedMods = 0
        ledMask = 0
    }
}

/**
 * Immutable snapshot of the active remote control mode derived from [TvStore.active] +
 * [DeviceCapabilities] + PC Couch Mode preference.
 *
 * Replaces eight scattered mutable boolean flags on [MainActivity], guaranteeing that
 * mutually exclusive device modes (e.g. `samsungMode` vs `pcMode` vs `smartHomeMode`) can
 * never drift out of sync during in-place device switches.
 */
internal data class ActiveDeviceMode(
    val device: TvStore.Tv?,
    val caps: DeviceCapabilities,
    val isCouchMode: Boolean,
) {
    val isSamsung: Boolean get() = TvStore.isSamsung(device)
    val isRoku: Boolean get() = TvStore.isRoku(device)
    val isFireTv: Boolean get() = TvStore.isFireTv(device)
    val isVizio: Boolean get() = TvStore.isVizio(device)
    val isSony: Boolean get() = TvStore.isSony(device)
    val isKodi: Boolean get() = TvStore.isKodi(device)
    val isPlex: Boolean get() = TvStore.isPlex(device)
    val isJellyfin: Boolean get() = TvStore.isJellyfin(device)
    val isShieldFamily: Boolean get() = TvStore.isAndroidTvFamily(device)
    val isAndroidTv: Boolean get() = TvStore.isAndroidTv(device)
    val isPc: Boolean get() = TvStore.isPc(device)
    val isWifiPc: Boolean get() = TvStore.isWifiPc(device)
    val isSmartHome: Boolean get() = TvStore.isSmartHome(device)
    val hasPointerTouchpad: Boolean get() = caps.supportsPointerTouchpad

    companion object {
        val EMPTY = ActiveDeviceMode(
            device = null,
            caps = DeviceCapabilities.WEBOS,
            isCouchMode = false,
        )

        fun from(prefs: SharedPreferences, device: TvStore.Tv? = TvStore.active(prefs)): ActiveDeviceMode {
            val caps = DeviceCapabilities.forDevice(device)
            val isPc = TvStore.isPc(device)
            val couch = isPc && PcExperimental.isCouchMode(prefs, device?.id)
            return ActiveDeviceMode(device = device, caps = caps, isCouchMode = couch)
        }
    }
}
