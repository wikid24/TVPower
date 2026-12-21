package com.nic.lgpower.ui.main

import com.nic.lgpower.devices.pc.PcTouchpadGesture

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
