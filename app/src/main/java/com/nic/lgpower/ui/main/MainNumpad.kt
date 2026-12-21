package com.nic.lgpower.ui.main

import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewStub
import android.widget.TextView
import com.nic.lgpower.R
import com.nic.lgpower.core.CommandResult
import com.nic.lgpower.core.TvStore
import com.nic.lgpower.devices.NumpadKey
import com.nic.lgpower.devices.RemoteDriverRegistry
import com.nic.lgpower.devices.androidtv.ShieldProto

/**
 * Lazy-inflated Numpad overlay & channel/digit dispatch extracted from [MainActivity].
 * Routes all digit and utility keys polymorphically through [RemoteDriverRegistry].
 */
internal fun MainActivity.ensureNumpadInflated() {
    if (findViewById<View>(R.id.numpad_scroll) != null) return
    val root = findViewById<ViewStub>(R.id.stub_numpad)?.inflate() ?: return
    // Apply press animations BEFORE setShieldHoldButton() so touch listeners are never overwritten
    applyPressAnimations(root)
    root.findViewById<View>(R.id.btn_numpad_close).setOnClickListener {
        it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        setNumpadMode(false)
    }

    fun dispatchDigit(digit: Int): CommandResult {
        val dev = TvStore.active(appPrefs) ?: return CommandResult.Error("No device configured")
        return RemoteDriverRegistry.forDevice(dev)?.sendDigit(this, appPrefs, dev, digit)
            ?: CommandResult.Success
    }

    fun dispatchNumpad(key: NumpadKey): CommandResult {
        val dev = TvStore.active(appPrefs) ?: return CommandResult.Error("No device configured")
        return RemoteDriverRegistry.forDevice(dev)?.sendNumpadKey(this, appPrefs, dev, key)
            ?: CommandResult.Success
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
            sendKeyCommand { dispatchDigit(digit) }
        }
    }
    root.findViewById<View>(R.id.btn_num_list).setOnClickListener {
        sendKeyCommand { dispatchNumpad(NumpadKey.LIST) }
    }
    root.findViewById<View>(R.id.btn_num_dash).setOnClickListener {
        echoReadout("–")
        sendKeyCommand { dispatchNumpad(NumpadKey.DASH) }
    }
    setShieldHoldButton(root.findViewById(R.id.btn_np_ch_up), ShieldProto.KEYCODE_CHANNEL_UP) {
        sendKeyCommand { dispatchNumpad(NumpadKey.CH_UP) }
    }
    setShieldHoldButton(root.findViewById(R.id.btn_np_ch_down), ShieldProto.KEYCODE_CHANNEL_DOWN) {
        sendKeyCommand { dispatchNumpad(NumpadKey.CH_DOWN) }
    }
    setShieldHoldButton(root.findViewById(R.id.btn_np_guide), ShieldProto.KEYCODE_GUIDE) {
        sendKeyCommand { dispatchNumpad(NumpadKey.GUIDE) }
    }
    setShieldHoldButton(root.findViewById(R.id.btn_np_info), ShieldProto.KEYCODE_INFO) {
        sendKeyCommand { dispatchNumpad(NumpadKey.INFO) }
    }
    setShieldHoldButton(root.findViewById(R.id.btn_np_cc), ShieldProto.KEYCODE_CAPTIONS) {
        sendKeyCommand { dispatchNumpad(NumpadKey.CC) }
    }
    root.findViewById<View>(R.id.btn_np_exit).setOnClickListener {
        sendKeyCommand { dispatchNumpad(NumpadKey.EXIT) }
    }
    setShieldHoldButton(root.findViewById(R.id.btn_np_enter), ShieldProto.KEYCODE_DPAD_CENTER) {
        sendKeyCommand { dispatchNumpad(NumpadKey.ENTER) }
    }
    root.findViewById<View>(R.id.btn_np_tv).setOnClickListener {
        sendCommand { dispatchNumpad(NumpadKey.LIVE_TV) }
    }
    applyTheme()
}

internal fun MainActivity.setNumpadMode(open: Boolean) {
    if (open) ensureNumpadInflated()
    numpadOpen = open
    findViewById<View>(R.id.numpad_scroll)?.visibility = if (open) View.VISIBLE else View.GONE
    findViewById<View>(R.id.main_scroll).visibility = if (open) View.GONE else View.VISIBLE
}

internal fun MainActivity.echoReadout(s: String) {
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
