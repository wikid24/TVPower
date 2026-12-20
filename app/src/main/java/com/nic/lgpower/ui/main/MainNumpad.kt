package com.nic.lgpower.ui.main

import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewStub
import android.widget.TextView
import com.nic.lgpower.R
import com.nic.lgpower.devices.androidtv.ShieldProto
import com.nic.lgpower.devices.roku.RokuProto
import com.nic.lgpower.devices.samsung.SamsungProto

/**
 * Lazy-inflated Numpad overlay & channel/digit dispatch extracted from [MainActivity].
 */
internal fun MainActivity.ensureNumpadInflated() {
    if (findViewById<View>(R.id.numpad_scroll) != null) return
    val root = findViewById<ViewStub>(R.id.stub_numpad)?.inflate() ?: return
    root.findViewById<View>(R.id.btn_numpad_close).setOnClickListener {
        it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        setNumpadMode(false)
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
            sendKeyCommand {
                when {
                    samsungMode -> sendSamsungKeyResult("KEY_$digit")
                    rokuMode -> rokuClient.pressKey(RokuProto.encodeLiteralKey(('0' + digit)))
                    else -> client.pressKey("$digit")
                }
            }
        }
    }
    root.findViewById<View>(R.id.btn_num_list).setOnClickListener {
        sendKeyCommand {
            when {
                shieldMode -> shieldClient.sendKey(ShieldProto.KEYCODE_MENU)
                samsungMode -> sendSamsungKeyResult(SamsungProto.KEY_CH_LIST)
                rokuMode -> rokuClient.pressKey(RokuProto.KEY_INFO)
                else -> client.pressKey("LIST")
            }
        }
    }
    root.findViewById<View>(R.id.btn_num_dash).setOnClickListener {
        echoReadout("–")
        sendKeyCommand {
            when {
                shieldMode -> shieldClient.sendKey(ShieldProto.KEYCODE_BACK)
                samsungMode -> sendSamsungKeyResult(SamsungProto.KEY_MINUS)
                rokuMode -> rokuClient.pressKey(RokuProto.encodeLiteralKey('-'))
                else -> client.pressKey("DASH")
            }
        }
    }
    setShieldHoldButton(root.findViewById(R.id.btn_np_ch_up), ShieldProto.KEYCODE_CHANNEL_UP) {
        sendKeyCommand {
            when {
                samsungMode -> sendSamsungKeyResult(SamsungProto.KEY_CHUP)
                rokuMode -> rokuClient.pressKey(RokuProto.KEY_CHANNEL_UP)
                else -> client.channelUp()
            }
        }
    }
    setShieldHoldButton(root.findViewById(R.id.btn_np_ch_down), ShieldProto.KEYCODE_CHANNEL_DOWN) {
        sendKeyCommand {
            when {
                samsungMode -> sendSamsungKeyResult(SamsungProto.KEY_CHDOWN)
                rokuMode -> rokuClient.pressKey(RokuProto.KEY_CHANNEL_DOWN)
                else -> client.channelDown()
            }
        }
    }
    setShieldHoldButton(root.findViewById(R.id.btn_np_guide), ShieldProto.KEYCODE_GUIDE) {
        sendKeyCommand {
            when {
                samsungMode -> sendSamsungKeyResult(SamsungProto.KEY_GUIDE)
                rokuMode -> rokuClient.pressKey(RokuProto.KEY_INFO)
                else -> client.pressKey("GUIDE")
            }
        }
    }
    setShieldHoldButton(root.findViewById(R.id.btn_np_info), ShieldProto.KEYCODE_INFO) {
        sendKeyCommand {
            when {
                samsungMode -> sendSamsungKeyResult(SamsungProto.KEY_INFO)
                rokuMode -> rokuClient.pressKey(RokuProto.KEY_INFO)
                else -> client.pressKey("INFO")
            }
        }
    }
    setShieldHoldButton(root.findViewById(R.id.btn_np_cc), ShieldProto.KEYCODE_CAPTIONS) {
        sendKeyCommand {
            when {
                samsungMode -> sendSamsungKeyResult(SamsungProto.KEY_CAPTION)
                rokuMode -> rokuClient.pressKey(RokuProto.KEY_INFO)
                else -> client.pressKey("CC")
            }
        }
    }
    root.findViewById<View>(R.id.btn_np_exit).setOnClickListener {
        sendKeyCommand {
            when {
                shieldMode -> shieldClient.pressBack()
                samsungMode -> sendSamsungKeyResult(SamsungProto.KEY_EXIT)
                rokuMode -> rokuClient.pressKey(RokuProto.KEY_BACK)
                else -> client.pressKey("EXIT")
            }
        }
    }
    setShieldHoldButton(root.findViewById(R.id.btn_np_enter), ShieldProto.KEYCODE_DPAD_CENTER) {
        sendKeyCommand {
            when {
                samsungMode -> sendSamsungKeyResult(SamsungProto.KEY_ENTER)
                rokuMode -> rokuClient.pressKey(RokuProto.KEY_SELECT)
                else -> client.pressEnter()
            }
        }
    }
    root.findViewById<View>(R.id.btn_np_tv).setOnClickListener {
        sendCommand {
            when {
                shieldMode -> shieldClient.sendKey(ShieldProto.KEYCODE_TV)
                samsungMode -> sendSamsungKeyResult(SamsungProto.KEY_TV)
                rokuMode -> rokuClient.launchApp("tvinput.dtv")
                else -> client.launchApp("com.webos.app.livetv")
            }
        }
    }
    applyTheme()
    applyPressAnimations(root)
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
