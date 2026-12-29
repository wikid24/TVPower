package com.nic.lgpower.ui.pc

import android.app.Activity
import android.app.AlertDialog
import android.content.SharedPreferences
import android.text.InputFilter
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import com.nic.lgpower.R
import com.nic.lgpower.core.AppExecutors
import com.nic.lgpower.core.TvStore
import com.nic.lgpower.devices.pc.WifiPcClient
import com.nic.lgpower.ui.theme.ThemeManager
import com.nic.lgpower.ui.views.UiKit
import com.nic.lgpower.ui.views.dp
import com.nic.lgpower.ui.views.isAlive
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Shared 6-digit PIN pairing / re-pairing dialog for Wi-Fi PC Server.
 *
 * Used from [com.nic.lgpower.ui.main.MainActivity] (status banner, amber status dot, Couch Mode,
 * and device quick-actions), [com.nic.lgpower.ui.settings.DeviceDetailActivity], and
 * [com.nic.lgpower.ui.quickpad.QuickPadActivity] so every entry point uses the same themed UI,
 * inline retry on mistyped PIN, and safe session cleanup.
 */
private val pairingInFlight: MutableSet<Activity> =
    Collections.synchronizedSet(Collections.newSetFromMap(WeakHashMap()))

internal fun ComponentActivity.showWifiPcPairDialog(
    prefs: SharedPreferences,
    deviceId: String?,
    ip: String,
    name: String,
    onDialogChanged: ((AlertDialog?) -> Unit)? = null,
    onPaired: ((token: String) -> Unit)? = null,
) {
    val cleanIp = ip.trim()
    if (cleanIp.isEmpty() || !isAlive()) return
    if (!pairingInFlight.add(this)) return

    val displayName = name.ifBlank { cleanIp }
    val wifiPc = WifiPcClient.getInstance(this)
    Toast.makeText(this, getString(R.string.pc_requesting_pin_fmt, displayName), Toast.LENGTH_SHORT).show()

    AppExecutors.io {
        val res = wifiPc.startPairing(cleanIp)
        runOnUiThread {
            pairingInFlight.remove(this)
            if (!isAlive()) {
                res.getOrNull()?.let { session -> AppExecutors.io { session.close() } }
                return@runOnUiThread
            }
            val session = res.getOrNull()
            if (session == null) {
                val reason = res.exceptionOrNull()?.message?.takeIf {
                    it.isNotBlank() && !it.contains("failed to connect", ignoreCase = true)
                }
                val msg = reason ?: getString(R.string.pc_cant_reach_server_fmt, cleanIp)
                Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
                return@runOnUiThread
            }

            val theme = ThemeManager.getActiveTheme(this)
            val pinInput = UiKit.themedEditText(this, theme, hintText = "123456").apply {
                inputType = InputType.TYPE_CLASS_NUMBER
                filters = arrayOf(InputFilter.LengthFilter(6))
                gravity = Gravity.CENTER
                textSize = 20f
                letterSpacing = 0.25f
                imeOptions = EditorInfo.IME_ACTION_DONE
            }
            val errorText = TextView(this).apply {
                textSize = 12.5f
                setTextColor(com.nic.lgpower.ui.theme.ColorUtil.dangerText(theme.surfaceBg))
                gravity = Gravity.CENTER_HORIZONTAL
                visibility = View.GONE
                setPadding(0, dp(8), 0, 0)
            }
            val container = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(20), dp(12), dp(20), dp(4))
                addView(pinInput)
                addView(errorText)
            }

            val sessionClosed = AtomicBoolean(false)
            fun closeSessionAsync() {
                if (sessionClosed.compareAndSet(false, true)) {
                    AppExecutors.io { session.close() }
                }
            }

            val dialog = AlertDialog.Builder(this)
                .setTitle(getString(R.string.pc_pair_with_fmt, displayName))
                .setMessage(R.string.pc_pair_pin_message)
                .setView(container)
                .setPositiveButton(R.string.common_pair, null)
                .setNegativeButton(R.string.common_cancel) { _, _ -> closeSessionAsync() }
                .setOnCancelListener { closeSessionAsync() }
                .setOnDismissListener {
                    closeSessionAsync()
                    onDialogChanged?.invoke(null)
                }
                .create()

            UiKit.bindDestroyAutoDismiss(dialog)
            onDialogChanged?.invoke(dialog)
            dialog.show()
            UiKit.styleAlertDialog(dialog, theme)

            val pairButton = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            val verifying = AtomicBoolean(false)

            fun submitPin() {
                if (!verifying.compareAndSet(false, true)) return
                val pin = pinInput.text.toString().trim()
                if (pin.length != 6 || !pin.all { it.isDigit() }) {
                    verifying.set(false)
                    errorText.text = getString(R.string.setup_pc_enter_6_digits)
                    errorText.visibility = View.VISIBLE
                    return
                }
                errorText.visibility = View.GONE
                pairButton?.isEnabled = false
                pairButton?.text = getString(R.string.setup_pairing)

                AppExecutors.io {
                    val tokenRes = session.submitPin(pin)
                    runOnUiThread {
                        if (!isAlive()) {
                            closeSessionAsync()
                            return@runOnUiThread
                        }
                        val token = tokenRes.getOrNull()
                        if (token != null) {
                            closeSessionAsync()
                            // Only write live client_key if the same PC is still active so switching
                            // to another device mid-PIN never overwrites its saved pairing key.
                            when {
                                deviceId != null && TvStore.activeId(prefs) == deviceId -> {
                                    prefs.edit().putString(com.nic.lgpower.core.AppPrefs.KEY_CLIENT_KEY, token).apply()
                                    TvStore.syncFromLive(prefs)
                                    wifiPc.connect(cleanIp, token, displayName)
                                }
                                deviceId != null -> {
                                    TvStore.updateClientKey(prefs, deviceId, token)
                                }
                                else -> {
                                    wifiPc.connect(cleanIp, token, displayName)
                                }
                            }
                            dialog.dismiss()
                            Toast.makeText(
                                this,
                                getString(R.string.pc_paired_success_fmt, displayName),
                                Toast.LENGTH_SHORT,
                            ).show()
                            onPaired?.invoke(token)
                        } else {
                            verifying.set(false)
                            val errMsg = tokenRes.exceptionOrNull()?.message.orEmpty()
                            if (errMsg.contains("Connection closed", ignoreCase = true) ||
                                errMsg.contains("EOF", ignoreCase = true) ||
                                errMsg.contains("timed out", ignoreCase = true)
                            ) {
                                closeSessionAsync()
                                dialog.dismiss()
                                Toast.makeText(
                                    this,
                                    getString(R.string.pc_pair_session_expired),
                                    Toast.LENGTH_LONG,
                                ).show()
                            } else {
                                pairButton?.isEnabled = true
                                pairButton?.text = getString(R.string.common_pair)
                                errorText.text = errMsg.ifBlank { getString(R.string.pc_pair_pin_mismatch) }
                                errorText.visibility = View.VISIBLE
                                pinInput.selectAll()
                            }
                        }
                    }
                }
            }

            pairButton?.setOnClickListener { submitPin() }
            pinInput.setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_DONE || actionId == EditorInfo.IME_NULL) {
                    submitPin()
                    true
                } else {
                    false
                }
            }
            pinInput.requestFocus()
            dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        }
    }
}
