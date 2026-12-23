package com.nic.lgpower.ui.setup

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import com.nic.lgpower.R
import com.nic.lgpower.core.AppExecutors
import com.nic.lgpower.core.AppPrefs
import com.nic.lgpower.core.TvStore
import com.nic.lgpower.devices.androidtv.ShieldClient
import com.nic.lgpower.devices.androidtv.ShieldDiscovery
import com.nic.lgpower.devices.pc.BluetoothHidClient
import com.nic.lgpower.devices.pc.PcShortcutStore
import com.nic.lgpower.devices.pc.WifiPcClient
import com.nic.lgpower.devices.pc.WifiPcDiscovery
import com.nic.lgpower.devices.pc.WifiPcProto
import com.nic.lgpower.devices.roku.RokuClient
import com.nic.lgpower.devices.roku.RokuDiscovery
import com.nic.lgpower.devices.samsung.SamsungDiscovery
import com.nic.lgpower.devices.samsung.SamsungProto
import com.nic.lgpower.devices.samsung.SamsungClient
import com.nic.lgpower.devices.smarthome.SmartDiscoveredDevice
import com.nic.lgpower.devices.smarthome.SmartDriverRegistry
import com.nic.lgpower.devices.smarthome.SmartHomeStore
import com.nic.lgpower.devices.smarthome.YeelightDriver
import com.nic.lgpower.devices.smarthome.YeelightProto
import com.nic.lgpower.devices.webos.WebOsClient
import com.nic.lgpower.devices.webos.WebOsDiscovery
import com.nic.lgpower.ui.main.MainActivity
import com.nic.lgpower.ui.settings.SettingsBackupUi
import com.nic.lgpower.ui.theme.ColorUtil
import com.nic.lgpower.ui.theme.SystemBars
import com.nic.lgpower.ui.theme.ThemeConfig
import com.nic.lgpower.ui.theme.ThemeManager
import com.nic.lgpower.ui.views.showWarningSheet
import com.nic.lgpower.ui.setup.SetupActivity.Screen


/** Per-ecosystem pairing flows (webOS, Samsung, Roku, Fire TV, Vizio, Sony, Kodi, Shield, Wi-Fi PC) and success screen. */

// ── Pairing ───────────────────────────────────────────────────────────────


internal fun SetupActivity.selectRoku(ip: String, suggestedName: String?) {
    showPairingScreen(ip, connecting = true, deviceType = TvStore.TYPE_ROKU)
    pairingTimeout?.let { timeoutHandler.removeCallbacks(it) }
    val cancelled = java.util.concurrent.atomic.AtomicBoolean(false)
    stopPairing = { cancelled.set(true) }
    pairingTimeout = Runnable {
        cancelled.set(true)
        stopPairing = null
        showPairingFailed(ip, deviceType = TvStore.TYPE_ROKU, suggestedName = suggestedName)
    }.also { timeoutHandler.postDelayed(it, 10_000) }

    AppExecutors.io {
        val info = RokuDiscovery.probe(this, ip)
        runOnUiThread {
            pairingTimeout?.let { timeoutHandler.removeCallbacks(it) }
            if (cancelled.get() || addCancelled || isFinishing) return@runOnUiThread
            if (info != null) {
                rokuInfos[ip] = info
                prefs.edit()
                    .putString("tv_ip", ip)
                    .putString("tv_mac", info.mac)
                    .putString("client_key", if (info.isTv) "roku_tv" else "roku")
                    .putString("device_type", TvStore.TYPE_ROKU)
                    .apply()
                pairedUdn = info.udn.ifBlank { null } ?: udns[ip]
                showSuccess(ip, TvStore.TYPE_ROKU, suggestedName ?: info.name)
            } else {
                showPairingFailed(ip, deviceType = TvStore.TYPE_ROKU, suggestedName = suggestedName)
            }
        }
    }
}

internal fun SetupActivity.selectFireTv(ip: String, suggestedName: String?) {
    showPairingScreen(ip, connecting = true, deviceType = TvStore.TYPE_FIRE_TV)
    pairingTimeout?.let { timeoutHandler.removeCallbacks(it) }
    val cancelled = java.util.concurrent.atomic.AtomicBoolean(false)
    stopPairing = { cancelled.set(true) }
    pairingTimeout = Runnable {
        cancelled.set(true)
        stopPairing = null
        showPairingFailed(ip, deviceType = TvStore.TYPE_FIRE_TV, suggestedName = suggestedName)
    }.also { timeoutHandler.postDelayed(it, 32_000) }

    AppExecutors.io {
        val res = fireTvClient.probe(ip) {
            runOnUiThread {
                if (!cancelled.get() && !addCancelled && !isFinishing) {
                    findViewById<TextView>(R.id.pairing_message).text =
                        "Check your Fire TV screen and select\n\"Always allow from this computer\""
                }
            }
        }
        runOnUiThread {
            pairingTimeout?.let { timeoutHandler.removeCallbacks(it) }
            if (cancelled.get() || addCancelled || isFinishing) return@runOnUiThread
            when (res) {
                is com.nic.lgpower.devices.androidtv.ShieldAdbClient.ProbeResult.Connected -> {
                    val info = com.nic.lgpower.devices.firetv.FireTvProto.parseDeviceInfo(res.rawProps)
                    prefs.edit()
                        .putString("tv_ip", ip)
                        .putString("tv_mac", "")
                        .putString("client_key", "adb")
                        .putString("device_type", TvStore.TYPE_FIRE_TV)
                        .apply()
                    showSuccess(ip, TvStore.TYPE_FIRE_TV, suggestedName ?: info.displayName)
                }
                is com.nic.lgpower.devices.androidtv.ShieldAdbClient.ProbeResult.PortClosed ->
                    showPairingFailed(
                        ip,
                        deviceType = TvStore.TYPE_FIRE_TV,
                        suggestedName = suggestedName,
                        customError = "ADB Debugging is not enabled on $ip.\nOn Fire TV go to Settings › My Fire TV › Developer Options › ADB Debugging and turn it ON.",
                    )
                is com.nic.lgpower.devices.androidtv.ShieldAdbClient.ProbeResult.AuthRejected ->
                    showPairingFailed(
                        ip,
                        deviceType = TvStore.TYPE_FIRE_TV,
                        suggestedName = suggestedName,
                        customError = "Debugging approval was declined on Fire TV.\nTap Retry and choose Always allow on your TV.",
                    )
                is com.nic.lgpower.devices.androidtv.ShieldAdbClient.ProbeResult.Error ->
                    showPairingFailed(ip, deviceType = TvStore.TYPE_FIRE_TV, suggestedName = suggestedName, customError = res.message)
            }
        }
    }
}

/**
 * Resets and styles the shared PIN/PSK input card cleanly so filters, keyboard types, hints,
 * and error states never leak between Shield, Wi-Fi PC, Vizio, and Sony pairing flows.
 */
internal fun SetupActivity.configurePinGroup(
    labelText: String,
    hintText: String,
    inputType: Int,
    maxLength: Int? = null,
    letterSpacing: Float = 0.2f,
    textSizeSp: Float = 20f,
    centered: Boolean = true,
    prefill: String = "",
    submitLabel: String = "Pair",
    cancelLabel: String? = null,
    onCancel: (() -> Unit)? = null,
): Triple<android.widget.EditText, TextView, android.widget.Button> {
    val theme = ThemeManager.getActiveTheme(this)
    val d = resources.displayMetrics.density
    findViewById<View>(R.id.kodi_login_group).visibility = View.GONE
    val pinGroup = findViewById<View>(R.id.pin_group)
    val pinField = findViewById<android.widget.EditText>(R.id.edit_shield_pin)
    val pinError = findViewById<TextView>(R.id.pin_error)
    val pinSubmit = findViewById<android.widget.Button>(R.id.btn_pin_submit)
    val pinCancel = findViewById<android.widget.Button>(R.id.btn_pin_cancel)

    findViewById<TextView>(R.id.pin_label).apply {
        text = labelText
        setTextColor(theme.sectionLabel)
    }
    pinField.filters = if (maxLength != null) arrayOf(android.text.InputFilter.LengthFilter(maxLength)) else emptyArray()
    pinField.inputType = inputType
    pinField.hint = hintText
    pinField.letterSpacing = letterSpacing
    pinField.textSize = textSizeSp
    pinField.gravity = if (centered) Gravity.CENTER else (Gravity.START or Gravity.CENTER_VERTICAL)
    pinField.error = null
    pinField.setText(prefill)
    if (prefill.isNotEmpty()) pinField.selectAll()
    pinField.setTextColor(theme.primaryText)
    pinField.setHintTextColor(ColorUtil.withAlpha(theme.secondaryText, 0x78))
    pinField.background = GradientDrawable().apply {
        setColor(theme.windowBg); cornerRadius = 10 * d
        setStroke((1f * d).toInt(), theme.btnGhostBorder)
    }
    pinError.text = ""
    pinError.visibility = View.GONE
    applyButton(pinSubmit, theme, accent = true)
    pinSubmit.isEnabled = true
    pinSubmit.text = submitLabel
    applyButton(pinCancel, theme, accent = false)
    pinCancel.text = cancelLabel
        ?: getString(if (repairShieldId != null || repairVizioId != null) R.string.common_cancel else R.string.setup_back_to_devices)
    pinCancel.setOnClickListener {
        if (onCancel != null) onCancel() else returnFromPairingToList()
    }
    pinGroup.visibility = View.VISIBLE
    return Triple(pinField, pinError, pinSubmit)
}

internal fun SetupActivity.selectVizio(ip: String, suggestedName: String?) {
    showPairingScreen(ip, connecting = true, deviceType = TvStore.TYPE_VIZIO)
    pairingTimeout?.let { timeoutHandler.removeCallbacks(it) }
    val cancelled = java.util.concurrent.atomic.AtomicBoolean(false)
    stopPairing = { cancelled.set(true) }
    pairingTimeout = Runnable {
        cancelled.set(true)
        stopPairing = null
        showPairingFailed(ip, deviceType = TvStore.TYPE_VIZIO, suggestedName = suggestedName)
    }.also { timeoutHandler.postDelayed(it, 12_000) }

    AppExecutors.io {
        val (challenge, err) = vizioClient.startPairing(ip)
        runOnUiThread {
            pairingTimeout?.let { timeoutHandler.removeCallbacks(it) }
            if (cancelled.get() || addCancelled || isFinishing) return@runOnUiThread
            if (challenge == null) {
                showPairingFailed(ip, deviceType = TvStore.TYPE_VIZIO, suggestedName = suggestedName, customError = err)
                return@runOnUiThread
            }
            findViewById<ProgressBar>(R.id.pairing_spinner).visibility = View.GONE
            findViewById<TextView>(R.id.pairing_message).text =
                "Enter the 4-digit PIN shown on your Vizio TV"
            val (pinField, pinError, pinSubmit) = configurePinGroup(
                labelText = "4-DIGIT TV PIN",
                hintText = "1234",
                inputType = android.text.InputType.TYPE_CLASS_NUMBER,
                maxLength = 4,
                letterSpacing = 0.25f,
                textSizeSp = 20f,
                centered = true,
                submitLabel = "Pair",
            )

            val submit = {
                val pin = pinField.text.toString().trim()
                if (pin.length != 4) {
                    pinError.text = getString(R.string.setup_vizio_pin_4_digits)
                    pinError.visibility = View.VISIBLE
                } else {
                    pinError.visibility = View.GONE
                    pinSubmit.isEnabled = false
                    pinSubmit.text = getString(R.string.setup_pairing)
                    AppExecutors.io {
                        val (token, pairErr) = vizioClient.completePairing(ip, challenge, pin)
                        runOnUiThread {
                            if (cancelled.get() || addCancelled || isFinishing) return@runOnUiThread
                            if (!token.isNullOrBlank()) {
                                (getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager)
                                    .hideSoftInputFromWindow(pinField.windowToken, 0)
                                findViewById<View>(R.id.pin_group).visibility = View.GONE
                                val existingVizio = repairVizioId?.let { id ->
                                    TvStore.list(prefs).firstOrNull { it.id == id }
                                }
                                if (existingVizio != null) {
                                    added = true
                                    TvStore.updateClientKey(prefs, existingVizio.id, token)
                                    com.nic.lgpower.quickaccess.QuickAccessPrefs.notifyActiveDeviceChanged(this, prefs)
                                    Toast.makeText(this, getString(R.string.setup_repaired_fmt, existingVizio.name), Toast.LENGTH_SHORT).show()
                                    finish()
                                } else {
                                    prefs.edit()
                                        .putString("tv_ip", ip)
                                        .putString("tv_mac", "")
                                        .putString("client_key", token)
                                        .putString("device_type", TvStore.TYPE_VIZIO)
                                        .apply()
                                    showSuccess(ip, TvStore.TYPE_VIZIO, suggestedName ?: "Vizio TV")
                                }
                            } else {
                                pinSubmit.isEnabled = true
                                pinSubmit.text = getString(R.string.common_pair)
                                pinError.text = pairErr ?: getString(R.string.setup_vizio_wrong_pin)
                                pinError.visibility = View.VISIBLE
                                pinField.selectAll()
                            }
                        }
                    }
                }
            }
            pinSubmit.setOnClickListener { submit() }
            pinField.setOnEditorActionListener { _, _, _ -> submit(); true }
            pinField.requestFocus()
            (getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager)
                .showSoftInput(pinField, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
            scrollToReveal(pinSubmit)
        }
    }
}

internal fun SetupActivity.selectSony(ip: String, suggestedName: String?) {
    showPairingScreen(ip, connecting = false, deviceType = TvStore.TYPE_SONY)
    pairingTimeout?.let { timeoutHandler.removeCallbacks(it) }
    val cancelled = java.util.concurrent.atomic.AtomicBoolean(false)
    stopPairing = { cancelled.set(true) }

    findViewById<ProgressBar>(R.id.pairing_spinner).visibility = View.GONE
    findViewById<TextView>(R.id.pairing_message).text =
        "Enter the Pre-Shared Key (PSK) from\nSettings › Network › IP Control on your Sony TV"
    val (pinField, pinError, pinSubmit) = configurePinGroup(
        labelText = "PRE-SHARED KEY (PSK)",
        hintText = "e.g. 0000",
        inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS,
        maxLength = null,
        letterSpacing = 0.04f,
        textSizeSp = 16f,
        centered = false,
        prefill = "0000",
        submitLabel = "Connect",
    )

    val submit = {
        val psk = pinField.text.toString().trim()
        if (psk.isEmpty()) {
            pinError.text = getString(R.string.setup_sony_enter_psk)
            pinError.visibility = View.VISIBLE
        } else {
            pinError.visibility = View.GONE
            pinSubmit.isEnabled = false
            pinSubmit.text = getString(R.string.setup_checking)
            AppExecutors.io {
                val (info, err) = sonyClient.verifyConnection(ip, psk)
                runOnUiThread {
                    if (cancelled.get() || addCancelled || isFinishing) return@runOnUiThread
                    if (info != null) {
                        (getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager)
                            .hideSoftInputFromWindow(pinField.windowToken, 0)
                        findViewById<View>(R.id.pin_group).visibility = View.GONE
                        prefs.edit()
                            .putString("tv_ip", ip)
                            .putString("tv_mac", info.mac)
                            .putString("client_key", psk)
                            .putString("device_type", TvStore.TYPE_SONY)
                            .apply()
                        showSuccess(ip, TvStore.TYPE_SONY, suggestedName ?: info.name)
                    } else {
                        pinSubmit.isEnabled = true
                        pinSubmit.text = getString(R.string.common_connect)
                        pinError.text = err ?: getString(R.string.setup_sony_psk_verify_failed)
                        pinError.visibility = View.VISIBLE
                    }
                }
            }
        }
    }
    pinSubmit.setOnClickListener { submit() }
    pinField.setOnEditorActionListener { _, _, _ -> submit(); true }
    pinField.requestFocus()
    (getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager)
        .showSoftInput(pinField, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
    scrollToReveal(pinSubmit)
}

internal fun SetupActivity.selectKodi(ip: String, suggestedName: String?) {
    showPairingScreen(ip, connecting = true, deviceType = TvStore.TYPE_KODI)
    pairingTimeout?.let { timeoutHandler.removeCallbacks(it) }
    val cancelled = java.util.concurrent.atomic.AtomicBoolean(false)
    stopPairing = { cancelled.set(true) }
    pairingTimeout = Runnable {
        cancelled.set(true)
        stopPairing = null
        showPairingFailed(ip, deviceType = TvStore.TYPE_KODI, suggestedName = suggestedName)
    }.also { timeoutHandler.postDelayed(it, 10_000) }

    AppExecutors.io {
        var resolvedCreds = ""
        var pingRes = kodiClient.ping(ip, "")
        if (pingRes is com.nic.lgpower.core.CommandResult.NeedsPairing) {
            val defaultRes = kodiClient.ping(ip, "kodi:")
            if (defaultRes is com.nic.lgpower.core.CommandResult.Success) {
                resolvedCreds = "kodi:"
                pingRes = defaultRes
            }
        }
        runOnUiThread {
            pairingTimeout?.let { timeoutHandler.removeCallbacks(it) }
            if (cancelled.get() || addCancelled || isFinishing) return@runOnUiThread
            when (pingRes) {
                is com.nic.lgpower.core.CommandResult.Success -> {
                    prefs.edit()
                        .putString("tv_ip", ip)
                        .putString("tv_mac", "")
                        .putString("client_key", resolvedCreds)
                        .putString("device_type", TvStore.TYPE_KODI)
                        .apply()
                    showSuccess(ip, TvStore.TYPE_KODI, suggestedName ?: "Kodi")
                }
                is com.nic.lgpower.core.CommandResult.NeedsPairing -> {
                    val theme = ThemeManager.getActiveTheme(this)
                    val d = resources.displayMetrics.density
                    findViewById<ProgressBar>(R.id.pairing_spinner).visibility = View.GONE
                    findViewById<View>(R.id.pin_group).visibility = View.GONE
                    findViewById<TextView>(R.id.pairing_message).text =
                        "Enter your Kodi web server credentials\n(Settings › Services › Control)"

                    val loginGroup = findViewById<View>(R.id.kodi_login_group)
                    val userField = findViewById<android.widget.EditText>(R.id.edit_kodi_username)
                    val passField = findViewById<android.widget.EditText>(R.id.edit_kodi_password)
                    val pwToggle = findViewById<TextView>(R.id.btn_kodi_pw_toggle)
                    val loginError = findViewById<TextView>(R.id.kodi_login_error)
                    val loginSubmit = findViewById<android.widget.Button>(R.id.btn_kodi_submit)
                    val loginCancel = findViewById<android.widget.Button>(R.id.btn_kodi_cancel)

                    findViewById<TextView>(R.id.kodi_user_label).setTextColor(theme.sectionLabel)
                    findViewById<TextView>(R.id.kodi_pass_label).setTextColor(theme.sectionLabel)
                    pwToggle.setTextColor(theme.btnAccentBg)
                    fun styleField(f: android.widget.EditText) {
                        f.setTextColor(theme.primaryText)
                        f.setHintTextColor(ColorUtil.withAlpha(theme.secondaryText, 0x78))
                        f.background = GradientDrawable().apply {
                            setColor(theme.windowBg); cornerRadius = 10 * d
                            setStroke((1f * d).toInt(), theme.btnGhostBorder)
                        }
                    }
                    styleField(userField)
                    styleField(passField)
                    userField.setText("kodi")
                    userField.setSelection(userField.text.length)
                    passField.setText("")
                    var passwordVisible = false
                    passField.inputType = android.text.InputType.TYPE_CLASS_TEXT or
                        android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
                    pwToggle.text = getString(R.string.common_show)
                    pwToggle.setOnClickListener {
                        passwordVisible = !passwordVisible
                        val sel = passField.selectionEnd.coerceAtLeast(0)
                        passField.inputType = android.text.InputType.TYPE_CLASS_TEXT or if (passwordVisible) {
                            android.text.InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                        } else {
                            android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
                        }
                        passField.setSelection(sel.coerceAtMost(passField.text.length))
                        pwToggle.text = getString(if (passwordVisible) R.string.common_hide else R.string.common_show)
                    }
                    loginError.text = ""
                    loginError.visibility = View.GONE
                    applyButton(loginSubmit, theme, accent = true)
                    loginSubmit.isEnabled = true
                    loginSubmit.text = getString(R.string.common_connect)
                    applyButton(loginCancel, theme, accent = false)
                    loginCancel.setOnClickListener { returnFromPairingToList() }
                    loginGroup.visibility = View.VISIBLE

                    val submit = {
                        val user = userField.text.toString().trim()
                        val pass = passField.text.toString()
                        if (user.isEmpty()) {
                            loginError.text = getString(R.string.setup_kodi_enter_user)
                            loginError.visibility = View.VISIBLE
                            userField.requestFocus()
                        } else {
                            loginError.visibility = View.GONE
                            loginSubmit.isEnabled = false
                            loginSubmit.text = getString(R.string.setup_checking)
                            val creds = "$user:$pass"
                            AppExecutors.io {
                                val res = kodiClient.ping(ip, creds)
                                runOnUiThread {
                                    if (cancelled.get() || addCancelled || isFinishing) return@runOnUiThread
                                    when (res) {
                                        is com.nic.lgpower.core.CommandResult.Success -> {
                                            (getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager)
                                                .hideSoftInputFromWindow(passField.windowToken, 0)
                                            loginGroup.visibility = View.GONE
                                            prefs.edit()
                                                .putString("tv_ip", ip)
                                                .putString("tv_mac", "")
                                                .putString("client_key", creds)
                                                .putString("device_type", TvStore.TYPE_KODI)
                                                .apply()
                                            showSuccess(ip, TvStore.TYPE_KODI, suggestedName ?: "Kodi")
                                        }
                                        is com.nic.lgpower.core.CommandResult.NeedsPairing -> {
                                            loginSubmit.isEnabled = true
                                            loginSubmit.text = getString(R.string.common_connect)
                                            loginError.text = getString(R.string.setup_kodi_wrong_creds)
                                            loginError.visibility = View.VISIBLE
                                            passField.selectAll()
                                            passField.requestFocus()
                                        }
                                        is com.nic.lgpower.core.CommandResult.Error -> {
                                            loginSubmit.isEnabled = true
                                            loginSubmit.text = getString(R.string.common_connect)
                                            loginError.text = res.message
                                            loginError.visibility = View.VISIBLE
                                        }
                                    }
                                }
                            }
                        }
                    }
                    loginSubmit.setOnClickListener { submit() }
                    passField.setOnEditorActionListener { _, _, _ -> submit(); true }
                    userField.setOnFocusChangeListener { _, hasFocus -> if (hasFocus) scrollToReveal(loginSubmit) }
                    passField.setOnFocusChangeListener { _, hasFocus -> if (hasFocus) scrollToReveal(loginSubmit) }
                    passField.requestFocus()
                    (getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager)
                        .showSoftInput(passField, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
                    scrollToReveal(loginSubmit)
                }
                is com.nic.lgpower.core.CommandResult.Error ->
                    showPairingFailed(ip, deviceType = TvStore.TYPE_KODI, suggestedName = suggestedName, customError = pingRes.message)
            }
        }
    }
}

internal fun SetupActivity.selectPlex(ip: String, suggestedName: String?) {
    showPairingScreen(ip, connecting = true, deviceType = TvStore.TYPE_PLEX)
    pairingTimeout?.let { timeoutHandler.removeCallbacks(it) }
    val cancelled = java.util.concurrent.atomic.AtomicBoolean(false)
    stopPairing = { cancelled.set(true) }
    pairingTimeout = Runnable {
        cancelled.set(true)
        stopPairing = null
        showPairingFailed(ip, deviceType = TvStore.TYPE_PLEX, suggestedName = suggestedName)
    }.also { timeoutHandler.postDelayed(it, 10_000) }

    AppExecutors.io {
        val knownId = plexResourceIds[ip].orEmpty()
        val probed = plexClient.probePlayer(ip, knownId)
        runOnUiThread {
            pairingTimeout?.let { timeoutHandler.removeCallbacks(it) }
            if (cancelled.get() || addCancelled || isFinishing) return@runOnUiThread
            if (probed != null) {
                val resolvedName = formatMediaAppName(
                    "Plex",
                    suggestedName?.takeIf { it.isNotBlank() } ?: probed.first,
                )
                val resolvedId = knownId.ifBlank { probed.second }
                prefs.edit()
                    .putString("tv_ip", ip)
                    .putString("tv_mac", "")
                    .putString("client_key", resolvedId)
                    .putString("device_type", TvStore.TYPE_PLEX)
                    .apply()
                showSuccess(ip, TvStore.TYPE_PLEX, resolvedName)
            } else {
                showPairingFailed(ip, deviceType = TvStore.TYPE_PLEX, suggestedName = suggestedName)
            }
        }
    }
}

internal fun SetupActivity.selectJellyfin(ip: String, suggestedName: String?) {
    showPairingScreen(ip, connecting = true, deviceType = TvStore.TYPE_JELLYFIN)
    pairingTimeout?.let { timeoutHandler.removeCallbacks(it) }
    val cancelled = java.util.concurrent.atomic.AtomicBoolean(false)
    stopPairing = { cancelled.set(true) }
    pairingTimeout = Runnable {
        cancelled.set(true)
        stopPairing = null
        showPairingFailed(ip, deviceType = TvStore.TYPE_JELLYFIN, suggestedName = suggestedName)
    }.also { timeoutHandler.postDelayed(it, 10_000) }

    AppExecutors.io {
        val publicInfo = jellyfinClient.probePublicInfo(ip)
        runOnUiThread {
            pairingTimeout?.let { timeoutHandler.removeCallbacks(it) }
            if (cancelled.get() || addCancelled || isFinishing) return@runOnUiThread
            if (publicInfo == null) {
                showPairingFailed(ip, deviceType = TvStore.TYPE_JELLYFIN, suggestedName = suggestedName)
                return@runOnUiThread
            }
            val serverName = formatMediaAppName(
                "Jellyfin",
                suggestedName?.takeIf { it.isNotBlank() } ?: publicInfo.first,
            )
            val theme = ThemeManager.getActiveTheme(this)
            val d = resources.displayMetrics.density
            findViewById<ProgressBar>(R.id.pairing_spinner).visibility = View.GONE
            findViewById<View>(R.id.pin_group).visibility = View.GONE
            findViewById<TextView>(R.id.pairing_message).text =
                "Sign in to $serverName\n(or leave Password blank and paste an API Key as Username)"

            val loginGroup = findViewById<View>(R.id.kodi_login_group)
            val userField = findViewById<android.widget.EditText>(R.id.edit_kodi_username)
            val passField = findViewById<android.widget.EditText>(R.id.edit_kodi_password)
            val pwToggle = findViewById<TextView>(R.id.btn_kodi_pw_toggle)
            val loginError = findViewById<TextView>(R.id.kodi_login_error)
            val loginSubmit = findViewById<android.widget.Button>(R.id.btn_kodi_submit)
            val loginCancel = findViewById<android.widget.Button>(R.id.btn_kodi_cancel)

            findViewById<TextView>(R.id.kodi_user_label).apply {
                text = getString(R.string.setup_jellyfin_user_or_key)
                setTextColor(theme.sectionLabel)
            }
            findViewById<TextView>(R.id.kodi_pass_label).apply {
                text = getString(R.string.setup_label_password)
                setTextColor(theme.sectionLabel)
            }
            pwToggle.setTextColor(theme.btnAccentBg)
            fun styleField(f: android.widget.EditText) {
                f.setTextColor(theme.primaryText)
                f.setHintTextColor(ColorUtil.withAlpha(theme.secondaryText, 0x78))
                f.background = GradientDrawable().apply {
                    setColor(theme.windowBg); cornerRadius = 10 * d
                    setStroke((1f * d).toInt(), theme.btnGhostBorder)
                }
            }
            styleField(userField)
            styleField(passField)
            userField.hint = getString(R.string.setup_jellyfin_user_hint)
            userField.setText("")
            passField.hint = getString(R.string.setup_jellyfin_pass_hint)
            passField.setText("")
            var passwordVisible = false
            passField.inputType = android.text.InputType.TYPE_CLASS_TEXT or
                android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
            pwToggle.text = getString(R.string.common_show)
            pwToggle.setOnClickListener {
                passwordVisible = !passwordVisible
                val sel = passField.selectionEnd.coerceAtLeast(0)
                passField.inputType = android.text.InputType.TYPE_CLASS_TEXT or if (passwordVisible) {
                    android.text.InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                } else {
                    android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
                }
                passField.setSelection(sel.coerceAtMost(passField.text.length))
                pwToggle.text = getString(if (passwordVisible) R.string.common_hide else R.string.common_show)
            }
            loginError.text = ""
            loginError.visibility = View.GONE
            applyButton(loginSubmit, theme, accent = true)
            loginSubmit.isEnabled = true
            loginSubmit.text = getString(R.string.common_connect)
            applyButton(loginCancel, theme, accent = false)
            loginCancel.setOnClickListener { returnFromPairingToList() }
            loginGroup.visibility = View.VISIBLE

            val submit = {
                val userOrKey = userField.text.toString().trim()
                val pass = passField.text.toString()
                if (userOrKey.isEmpty()) {
                    loginError.text = getString(R.string.setup_jellyfin_enter_user)
                    loginError.visibility = View.VISIBLE
                    userField.requestFocus()
                } else {
                    loginError.visibility = View.GONE
                    loginSubmit.isEnabled = false
                    loginSubmit.text = getString(R.string.setup_signing_in)
                    AppExecutors.io {
                        val isRawApiKey = pass.isEmpty() && userOrKey.matches(Regex("[0-9a-fA-F]{32}"))
                        val (token, authRes) = if (isRawApiKey) {
                            val (_, checkRes) = jellyfinClient.listControllableSessions(
                                ip,
                                com.nic.lgpower.devices.jellyfin.JellyfinProto.encodeAuth(
                                    com.nic.lgpower.devices.jellyfin.JellyfinProto.AuthConfig(token = userOrKey),
                                ),
                            )
                            (if (checkRes is com.nic.lgpower.core.CommandResult.Success) userOrKey else null) to checkRes
                        } else {
                            jellyfinClient.authenticate(ip, userOrKey, pass)
                        }
                        val firstSession = if (token != null) {
                            jellyfinClient.listControllableSessions(
                                ip,
                                com.nic.lgpower.devices.jellyfin.JellyfinProto.encodeAuth(
                                    com.nic.lgpower.devices.jellyfin.JellyfinProto.AuthConfig(token = token),
                                ),
                            ).first.firstOrNull()
                        } else null
                        runOnUiThread {
                            if (cancelled.get() || addCancelled || isFinishing) return@runOnUiThread
                            when {
                                token != null && authRes is com.nic.lgpower.core.CommandResult.Success -> {
                                    (getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager)
                                        .hideSoftInputFromWindow(passField.windowToken, 0)
                                    loginGroup.visibility = View.GONE
                                    val encodedAuth = com.nic.lgpower.devices.jellyfin.JellyfinProto.encodeAuth(
                                        com.nic.lgpower.devices.jellyfin.JellyfinProto.AuthConfig(
                                            token = token,
                                            sessionId = firstSession?.id.orEmpty(),
                                            clientLabel = firstSession?.displayLabel.orEmpty(),
                                            username = if (isRawApiKey) "" else userOrKey,
                                        ),
                                    )
                                    prefs.edit()
                                        .putString("tv_ip", ip)
                                        .putString("tv_mac", "")
                                        .putString("client_key", encodedAuth)
                                        .putString("device_type", TvStore.TYPE_JELLYFIN)
                                        .apply()
                                    showSuccess(ip, TvStore.TYPE_JELLYFIN, serverName)
                                }
                                authRes is com.nic.lgpower.core.CommandResult.NeedsPairing -> {
                                    loginSubmit.isEnabled = true
                                    loginSubmit.text = getString(R.string.common_connect)
                                    loginError.text = getString(R.string.setup_jellyfin_invalid_creds)
                                    loginError.visibility = View.VISIBLE
                                    passField.selectAll()
                                    passField.requestFocus()
                                }
                                authRes is com.nic.lgpower.core.CommandResult.Error -> {
                                    loginSubmit.isEnabled = true
                                    loginSubmit.text = getString(R.string.common_connect)
                                    loginError.text = authRes.message
                                    loginError.visibility = View.VISIBLE
                                }
                                else -> {
                                    loginSubmit.isEnabled = true
                                    loginSubmit.text = getString(R.string.common_connect)
                                    loginError.text = getString(R.string.setup_jellyfin_signin_failed)
                                    loginError.visibility = View.VISIBLE
                                }
                            }
                        }
                    }
                }
            }
            loginSubmit.setOnClickListener { submit() }
            passField.setOnEditorActionListener { _, _, _ -> submit(); true }
            userField.setOnFocusChangeListener { _, hasFocus -> if (hasFocus) scrollToReveal(loginSubmit) }
            passField.setOnFocusChangeListener { _, hasFocus -> if (hasFocus) scrollToReveal(loginSubmit) }
            userField.requestFocus()
            (getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager)
                .showSoftInput(userField, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
            scrollToReveal(loginSubmit)
        }
    }
}

