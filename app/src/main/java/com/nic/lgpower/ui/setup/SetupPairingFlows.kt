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
import androidx.appcompat.app.AppCompatActivity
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
import com.nic.lgpower.devices.samsung.SamsungTvClient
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

internal fun SetupActivity.selectTv(ip: String) {
    showPairingScreen(ip, connecting = true)
    // If the TV never answers the registration (off, unreachable, or webOS
    // rejecting the handshake), fail visibly instead of spinning forever
    pairingTimeout?.let { timeoutHandler.removeCallbacks(it) }
    pairingTimeout = Runnable {
        stopPairing?.invoke()
        stopPairing = null
        showPairingFailed(ip, isShield = false, suggestedName = null)
    }.also { timeoutHandler.postDelayed(it, 30_000) }

    stopPairing = client.watchForPairing(
        ip = ip,
        onPromptShown = {
            // Prompt is on the TV screen — the user may take a while, stop the clock
            pairingTimeout?.let { timeoutHandler.removeCallbacks(it) }
            runOnUiThread { showPairingScreen(ip, connecting = false) }
        },
        onPaired = {
            pairingTimeout?.let { timeoutHandler.removeCallbacks(it) }
            // Backing out restores the active TV's prefs on the UI thread, so these writes go
            // there too and are skipped once that has happened
            runOnUiThread {
                if (addCancelled) return@runOnUiThread
                client.saveTvIp(ip)
                prefs.edit().putString("device_type", TvStore.TYPE_WEBOS).apply()
                pairedUdn = udns[ip]
                // Grab MAC (and the fingerprint, if discovery did not have it) while the name step shows
                AppExecutors.io {
                    val mac = client.getMacFromDevice()
                    if (mac != null) runOnUiThread { if (!addCancelled) client.saveTvMac(mac) }
                    if (pairedUdn == null) pairedUdn = WebOsDiscovery.fingerprint(this, ip)
                }
                showSuccess(ip, TvStore.TYPE_WEBOS, null)
            }
        }
    )
}

internal fun SetupActivity.selectSamsung(ip: String, suggestedName: String?) {
    showPairingScreen(ip, connecting = false, deviceType = TvStore.TYPE_SAMSUNG)
    pairingTimeout?.let { timeoutHandler.removeCallbacks(it) }
    val cancelled = java.util.concurrent.atomic.AtomicBoolean(false)
    stopPairing = {
        cancelled.set(true)
        SamsungTvClient.resetConnection()
    }
    pairingTimeout = Runnable {
        cancelled.set(true)
        stopPairing = null
        SamsungTvClient.resetConnection()
        showPairingFailed(ip, deviceType = TvStore.TYPE_SAMSUNG, suggestedName = suggestedName)
    }.also { timeoutHandler.postDelayed(it, 40_000) }

    AppExecutors.io {
        val res = samsungClient.pair(ip, timeoutMs = 35_000L)
        runOnUiThread {
            pairingTimeout?.let { timeoutHandler.removeCallbacks(it) }
            if (cancelled.get() || addCancelled || isFinishing) return@runOnUiThread
            when (res) {
                is SamsungTvClient.PairResult.Paired -> {
                    val info = res.info ?: samsungInfos[ip]
                    if (info != null) samsungInfos[ip] = info
                    val mac = info?.wifiMac.orEmpty()
                    prefs.edit()
                        .putString("tv_ip", ip)
                        .putString("tv_mac", mac)
                        .putString("client_key", res.token)
                        .putString("device_type", TvStore.TYPE_SAMSUNG)
                        .apply()
                    pairedUdn = info?.udn?.ifBlank { null } ?: udns[ip]
                    showSuccess(
                        ip,
                        TvStore.TYPE_SAMSUNG,
                        suggestedName ?: info?.name?.takeIf { it.isNotBlank() }
                    )
                }
                is SamsungTvClient.PairResult.Denied -> {
                    showPairingFailed(ip, deviceType = TvStore.TYPE_SAMSUNG, suggestedName = suggestedName, customError = "Pairing was declined on your Samsung TV.\nTap Retry and select Allow on the TV.")
                }
                is SamsungTvClient.PairResult.Error -> {
                    showPairingFailed(ip, deviceType = TvStore.TYPE_SAMSUNG, suggestedName = suggestedName)
                }
            }
        }
    }
}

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
    pinCancel.text = getString(if (repairShieldId != null || repairVizioId != null) R.string.common_cancel else R.string.setup_back_to_devices)
    pinCancel.setOnClickListener { returnFromPairingToList() }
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

internal fun SetupActivity.selectShield(ip: String, suggestedName: String?, deviceType: String = TvStore.TYPE_SHIELD) {
    showPairingScreen(ip, connecting = true, deviceType = deviceType)
    pairingTimeout?.let { timeoutHandler.removeCallbacks(it) }
    pairingTimeout = Runnable {
        stopPairing?.invoke()
        stopPairing = null
        showPairingFailed(ip, deviceType = deviceType, suggestedName = suggestedName)
    }.also { timeoutHandler.postDelayed(it, 15_000) }

    stopPairing = shieldClient.startPairing(
        ip = ip,
        onPinPrompt = { session ->
            pairingTimeout?.let { timeoutHandler.removeCallbacks(it) }
            runOnUiThread {
                if (addCancelled || isFinishing || isDestroyed) { session.close(); return@runOnUiThread }
                showShieldPinPrompt(ip, session, suggestedName, deviceType)
            }
        },
        onError = { _ ->
            pairingTimeout?.let { timeoutHandler.removeCallbacks(it) }
            runOnUiThread {
                if (!addCancelled && !isFinishing && !isDestroyed) {
                    showPairingFailed(ip, deviceType = deviceType, suggestedName = suggestedName)
                }
            }
        }
    )
}

internal fun SetupActivity.showShieldPinPrompt(
    ip: String,
    session: ShieldClient.PairingSession,
    suggestedName: String?,
    deviceType: String = TvStore.TYPE_SHIELD,
) {
    val theme = ThemeManager.getActiveTheme(this)
    findViewById<ProgressBar>(R.id.pairing_spinner).visibility = View.GONE
    findViewById<TextView>(R.id.pairing_message).apply {
        text = getString(R.string.setup_shield_code_prompt)
        setTextColor(theme.secondaryText)
    }
    val pinGroup = findViewById<View>(R.id.pin_group)
    val (pinField, pinError, pinSubmit) = configurePinGroup(
        labelText = "PAIRING CODE",
        hintText = "A1B2C3",
        inputType = android.text.InputType.TYPE_CLASS_TEXT or
            android.text.InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS or
            android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS,
        maxLength = 6,
        letterSpacing = 0.2f,
        textSizeSp = 20f,
        centered = true,
        submitLabel = "Pair",
    )

    stopPairing = { session.close() }

    val submit = {
        val pin = pinField.text.toString().trim()
        if (pin.length != 6) {
            pinError.text = getString(R.string.setup_shield_enter_6_chars)
            pinError.visibility = View.VISIBLE
        } else {
            pinError.visibility = View.GONE
            pinSubmit.isEnabled = false
            pinSubmit.text = getString(R.string.setup_pairing)
            AppExecutors.io {
                val res = session.submitPin(pin)
                runOnUiThread {
                    if (addCancelled || isFinishing || isDestroyed) return@runOnUiThread
                    when (res) {
                        is ShieldClient.PinResult.Success -> {
                            (getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager)
                                .hideSoftInputFromWindow(pinField.windowToken, 0)
                            pinGroup.visibility = View.GONE
                            val existingShield = repairShieldId?.let { id ->
                                TvStore.list(prefs).firstOrNull { it.id == id }
                            }
                            if (existingShield != null) {
                                added = true
                                TvStore.switchTo(prefs, existingShield.id)
                                shieldClient.savePairedDevice(ip, session.fingerprint(), existingShield.type)
                                TvStore.syncFromLive(prefs)
                                com.nic.lgpower.quickaccess.QuickAccessPrefs.notifyActiveDeviceChanged(this, prefs)
                                Toast.makeText(this, getString(R.string.setup_repaired_fmt, existingShield.name), Toast.LENGTH_SHORT).show()
                                finish()
                            } else {
                                shieldClient.savePairedDevice(ip, session.fingerprint(), deviceType)
                                showSuccess(ip, deviceType, suggestedName)
                            }
                        }
                        is ShieldClient.PinResult.InvalidPin -> {
                            pinSubmit.isEnabled = true
                            pinSubmit.text = getString(R.string.common_pair)
                            pinError.text = getString(R.string.setup_shield_code_mismatch)
                            pinError.visibility = View.VISIBLE
                            pinField.selectAll()
                        }
                        is ShieldClient.PinResult.Error -> {
                            pinGroup.visibility = View.GONE
                            showPairingFailed(ip, deviceType = deviceType, suggestedName = suggestedName)
                        }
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

internal fun SetupActivity.selectWifiPc(ip: String, suggestedName: String?) {
    showPairingScreen(ip, connecting = true, deviceType = TvStore.TYPE_WIFI_PC)
    pairingTimeout?.let { timeoutHandler.removeCallbacks(it) }
    val cancelled = java.util.concurrent.atomic.AtomicBoolean(false)
    stopPairing = { cancelled.set(true) }
    pairingTimeout = Runnable {
        cancelled.set(true)
        stopPairing = null
        showPairingFailed(ip, deviceType = TvStore.TYPE_WIFI_PC, suggestedName = suggestedName)
    }.also { timeoutHandler.postDelayed(it, 10_000) }

    AppExecutors.io {
        val res = wifiPc.startPairing(ip)
        runOnUiThread {
            pairingTimeout?.let { timeoutHandler.removeCallbacks(it) }
            if (cancelled.get() || addCancelled || isFinishing) {
                res.getOrNull()?.close()
                return@runOnUiThread
            }
            val session = res.getOrNull()
            if (session == null) {
                showPairingFailed(ip, deviceType = TvStore.TYPE_WIFI_PC, suggestedName = suggestedName)
            } else {
                showWifiPcPinPrompt(ip, session, suggestedName)
            }
        }
    }
}

internal fun SetupActivity.showWifiPcPinPrompt(
    ip: String,
    session: WifiPcClient.PairingSession,
    suggestedName: String?,
) {
    val theme = ThemeManager.getActiveTheme(this)
    findViewById<ProgressBar>(R.id.pairing_spinner).visibility = View.GONE
    findViewById<TextView>(R.id.pairing_message).apply {
        text = getString(R.string.setup_pc_pin_prompt)
        setTextColor(theme.secondaryText)
    }
    val pinGroup = findViewById<View>(R.id.pin_group)
    val (pinField, pinError, pinSubmit) = configurePinGroup(
        labelText = "6-DIGIT PC PIN",
        hintText = "123456",
        inputType = android.text.InputType.TYPE_CLASS_NUMBER,
        maxLength = 6,
        letterSpacing = 0.25f,
        textSizeSp = 20f,
        centered = true,
        submitLabel = "Pair",
    )

    stopPairing = { session.close() }

    val submit = {
        val pin = pinField.text.toString().trim()
        if (pin.length != 6 || !pin.all { it.isDigit() }) {
            pinError.text = getString(R.string.setup_pc_enter_6_digits)
            pinError.visibility = View.VISIBLE
        } else {
            pinError.visibility = View.GONE
            pinSubmit.isEnabled = false
            pinSubmit.text = getString(R.string.setup_pairing)
            AppExecutors.io {
                val res = session.submitPin(pin)
                runOnUiThread {
                    if (addCancelled || isFinishing || isDestroyed) {
                        session.close()
                        return@runOnUiThread
                    }
                    val token = res.getOrNull()
                    if (token != null) {
                        session.close()
                        (getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager)
                            .hideSoftInputFromWindow(pinField.windowToken, 0)
                        pinGroup.visibility = View.GONE
                        prefs.edit()
                            .putString("tv_ip", ip)
                            .putString("tv_mac", pcMacs[ip].orEmpty())
                            .putString("client_key", token)
                            .putString("device_type", TvStore.TYPE_WIFI_PC)
                            .apply()
                        pairedUdn = null
                        showSuccess(ip, TvStore.TYPE_WIFI_PC, suggestedName)
                    } else {
                        pinSubmit.isEnabled = true
                        pinSubmit.text = getString(R.string.common_pair)
                        pinError.text = res.exceptionOrNull()?.message
                            ?: "PIN didn't match — check your PC taskbar and try again"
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

internal fun SetupActivity.showPairingFailed(
    ip: String,
    isShield: Boolean = false,
    suggestedName: String? = null,
    deviceType: String = if (isShield) TvStore.TYPE_SHIELD else TvStore.TYPE_WEBOS,
    customError: String? = null,
) {
    val theme = ThemeManager.getActiveTheme(this)
    findViewById<View>(R.id.pin_group).visibility = View.GONE
    findViewById<View>(R.id.kodi_login_group).visibility = View.GONE
    findViewById<TextView>(R.id.pairing_message).apply {
        text = customError ?: when (deviceType) {
            TvStore.TYPE_SAMSUNG ->
                "Can't reach the Samsung TV at $ip.\nMake sure it's powered on, on the same Wi-Fi network, and External Device Manager allows connections."
            TvStore.TYPE_ROKU ->
                "Can't reach the Roku device at $ip.\nMake sure it's powered on, on the same Wi-Fi network, and Settings › System › Advanced system settings › Control by mobile apps is set to Enabled."
            TvStore.TYPE_FIRE_TV ->
                "Can't reach Fire TV at $ip.\nEnable Settings › My Fire TV › Developer Options › ADB Debugging and accept the prompt on your TV."
            TvStore.TYPE_VIZIO ->
                "Can't reach the Vizio TV at $ip.\nMake sure it's powered on and on the same Wi-Fi network (port 7345)."
            TvStore.TYPE_SONY ->
                "Can't reach the Sony Bravia TV at $ip.\nEnable Settings › Network › Home Network › IP Control › Pre-Shared Key on your TV."
            TvStore.TYPE_KODI ->
                "Can't reach Kodi at $ip.\nEnable Settings › Services › Control › Allow remote control via HTTP in Kodi."
            TvStore.TYPE_PLEX ->
                "Can't reach Plex player at $ip.\nOpen Plex on your TV, Shield, or PC and enable \"Advertise as player\" (port 32500)."
            TvStore.TYPE_JELLYFIN ->
                "Can't reach Jellyfin server at $ip.\nMake sure your Jellyfin server is running and reachable on your LAN (default port 8096)."
            TvStore.TYPE_ANDROID_TV ->
                "Can't reach the Android TV at $ip.\nMake sure it's awake and on the same Wi-Fi network, then try again."
            TvStore.TYPE_SHIELD ->
                "Can't reach the NVIDIA Shield.\nMake sure it's awake and on the same network,\nthen try again."
            TvStore.TYPE_WIFI_PC ->
                "Can't reach TV Power PC Server at $ip.\nMake sure tvpower-server is running, allowed through Windows Firewall (click its tray icon → Allow Through Windows Firewall), and on the same network."
            else ->
                "Can't reach the TV.\nMake sure it's on, restart it,\nthen try again."
        }
        setTextColor(theme.secondaryText)
    }
    findViewById<ProgressBar>(R.id.pairing_spinner).visibility = View.GONE
    val retry  = findViewById<android.widget.Button>(R.id.btn_pairing_retry)
    val search = findViewById<android.widget.Button>(R.id.btn_pairing_search)
    applyButton(retry, theme, accent = true)
    applyButton(search, theme, accent = false)
    retry.visibility = View.VISIBLE
    search.visibility = View.VISIBLE
    retry.setOnClickListener {
        when (deviceType) {
            TvStore.TYPE_SAMSUNG -> selectSamsung(ip, suggestedName)
            TvStore.TYPE_ROKU -> selectRoku(ip, suggestedName)
            TvStore.TYPE_FIRE_TV -> selectFireTv(ip, suggestedName)
            TvStore.TYPE_VIZIO -> selectVizio(ip, suggestedName)
            TvStore.TYPE_SONY -> selectSony(ip, suggestedName)
            TvStore.TYPE_KODI -> selectKodi(ip, suggestedName)
            TvStore.TYPE_PLEX -> selectPlex(ip, suggestedName)
            TvStore.TYPE_JELLYFIN -> selectJellyfin(ip, suggestedName)
            TvStore.TYPE_ANDROID_TV -> selectShield(ip, suggestedName, TvStore.TYPE_ANDROID_TV)
            TvStore.TYPE_SHIELD -> selectShield(ip, suggestedName, TvStore.TYPE_SHIELD)
            TvStore.TYPE_WIFI_PC -> selectWifiPc(ip, suggestedName)
            else -> selectTv(ip)
        }
    }
    if (repairShieldId != null) {
        search.text = getString(R.string.common_cancel)
        search.setOnClickListener { finish() }
    } else {
        search.text = getString(R.string.common_search_again)
        search.setOnClickListener { startDiscovery() }
    }
}

internal fun SetupActivity.showPairingScreen(
    ip: String,
    connecting: Boolean,
    isShield: Boolean = false,
    deviceType: String = if (isShield) TvStore.TYPE_SHIELD else TvStore.TYPE_WEBOS,
) {
    showScreen(Screen.PAIRING)
    val theme = ThemeManager.getActiveTheme(this)
    val d = resources.displayMetrics.density

    val card = findViewById<LinearLayout>(R.id.pairing_card)
    card.background = GradientDrawable().apply {
        setColor(theme.surfaceBg)
        cornerRadius = 16 * d
    }

    findViewById<TextView>(R.id.pairing_ip).apply {
        text = ip
        setTextColor(theme.primaryText)
    }
    findViewById<TextView>(R.id.pairing_message).apply {
        text = when {
            deviceType == TvStore.TYPE_SAMSUNG -> getString(R.string.setup_samsung_allow_prompt)
            deviceType == TvStore.TYPE_ROKU -> getString(R.string.quickpad_connecting_fmt, "Roku")
            deviceType == TvStore.TYPE_FIRE_TV -> getString(R.string.quickpad_connecting_fmt, "Amazon Fire TV")
            deviceType == TvStore.TYPE_VIZIO -> getString(R.string.setup_vizio_starting_pin)
            deviceType == TvStore.TYPE_SONY -> getString(R.string.quickpad_connecting_fmt, "Sony Bravia")
            deviceType == TvStore.TYPE_KODI -> getString(R.string.quickpad_connecting_fmt, "Kodi")
            deviceType == TvStore.TYPE_PLEX -> getString(R.string.quickpad_connecting_fmt, "Plex player")
            deviceType == TvStore.TYPE_JELLYFIN -> getString(R.string.quickpad_connecting_fmt, "Jellyfin server")
            deviceType == TvStore.TYPE_ANDROID_TV -> getString(R.string.quickpad_connecting_fmt, "Android TV")
            deviceType == TvStore.TYPE_SHIELD -> getString(R.string.quickpad_connecting_fmt, "NVIDIA Shield")
            deviceType == TvStore.TYPE_WIFI_PC -> getString(R.string.quickpad_connecting_fmt, "TV Power PC Server")
            connecting -> getString(R.string.setup_connecting)
            else -> getString(R.string.setup_accept_tv_pairing)
        }
        setTextColor(theme.secondaryText)
    }
    findViewById<ProgressBar>(R.id.pairing_spinner).visibility = View.VISIBLE
    findViewById<View>(R.id.pin_group).visibility = View.GONE
    findViewById<View>(R.id.kodi_login_group).visibility = View.GONE
    findViewById<View>(R.id.name_group).visibility = View.GONE
    findViewById<View>(R.id.btn_pairing_retry).visibility = View.GONE
    findViewById<View>(R.id.btn_pairing_search).visibility = View.GONE
}

internal fun SetupActivity.showSuccess(ip: String, type: String, suggestedName: String?) {
    stopPairing = null
    val theme = ThemeManager.getActiveTheme(this)
    val d = resources.displayMetrics.density

    findViewById<View>(R.id.pin_group).visibility = View.GONE
    findViewById<View>(R.id.kodi_login_group).visibility = View.GONE
    findViewById<TextView>(R.id.pairing_message).apply {
        text = getString(R.string.setup_connected_bang)
        setTextColor(theme.btnAccentBg)
    }
    findViewById<ProgressBar>(R.id.pairing_spinner).visibility = View.GONE

    val group = findViewById<LinearLayout>(R.id.name_group)
    val field = findViewById<android.widget.EditText>(R.id.edit_tv_name)
    val done  = findViewById<android.widget.Button>(R.id.btn_name_done)
    findViewById<TextView>(R.id.name_label).apply {
        text = when (type) {
            TvStore.TYPE_SHIELD -> getString(R.string.setup_name_this_shield)
            TvStore.TYPE_FIRE_TV -> getString(R.string.setup_name_this_fire_tv)
            TvStore.TYPE_KODI -> getString(R.string.setup_name_this_kodi)
            TvStore.TYPE_PLEX -> getString(R.string.setup_name_this_plex)
            TvStore.TYPE_JELLYFIN -> getString(R.string.setup_name_this_jellyfin)
            TvStore.TYPE_ROKU -> getString(R.string.setup_name_this_roku)
            TvStore.TYPE_BT_PC, TvStore.TYPE_WIFI_PC -> getString(R.string.setup_name_this_pc)
            else -> getString(R.string.setup_label_name_tv)
        }
        setTextColor(theme.sectionLabel)
    }
    field.setTextColor(theme.primaryText)
    field.setHintTextColor(ColorUtil.withAlpha(theme.secondaryText, 0x78))
    field.background = GradientDrawable().apply {
        setColor(theme.windowBg); cornerRadius = 10 * d
        setStroke((1f * d).toInt(), theme.btnGhostBorder)
    }
    field.setText(suggestedName?.takeIf { it.isNotBlank() } ?: TvStore.nextDefaultName(prefs, type))
    field.selectAll()
    applyButton(done, theme, accent = true)
    group.visibility = View.VISIBLE

    var finishing = false
    val isPcType = type == TvStore.TYPE_BT_PC || type == TvStore.TYPE_WIFI_PC
    val finishSetup = {
        if (!finishing) {
            finishing = true
            (getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager)
                .hideSoftInputFromWindow(field.windowToken, 0)
            TvStore.addFromLive(prefs, field.text.toString(), pairedUdn ?: "", type)
            if (type == TvStore.TYPE_SAMSUNG) {
                samsungClient.isFrameTv = samsungInfos[ip]?.frameTvSupport == true
            }
            added = true
            done.isEnabled = false
            done.text = getString(R.string.setup_setting_up)
            if (isPcType) {
                PcShortcutStore.list(prefs)
                startActivity(
                    Intent(this, MainActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                )
                finish()
            } else {
                AppExecutors.io {
                    when (type) {
                        TvStore.TYPE_SHIELD, TvStore.TYPE_ANDROID_TV -> {
                            val apps = shieldClient.listApps()
                            val picked = ShieldClient.pickDefaultShortcuts(apps)
                            if (picked.isNotEmpty()) {
                                shieldClient.saveShortcuts(picked)
                                picked.forEach { app -> app.iconUrl?.let { com.nic.lgpower.core.AppIconCache.cacheIcon(this, app.id, it) } }
                            }
                        }
                        TvStore.TYPE_SAMSUNG -> {
                            val apps = samsungClient.fetchInstalledApps()
                            val preferred = listOf("YouTube", "Netflix", "Prime Video", "Disney+", "Plex", "Spotify")
                            val picked = preferred.mapNotNull { name ->
                                apps.firstOrNull { it.title.equals(name, ignoreCase = true) }
                            }.take(4).ifEmpty { apps.take(4) }
                            if (picked.isNotEmpty()) samsungClient.saveShortcuts(picked)
                        }
                        TvStore.TYPE_ROKU -> {
                            val (apps, _) = rokuClient.listApps(ip)
                            val preferred = listOf("YouTube", "Netflix", "Prime Video", "Disney+", "Plex", "Spotify")
                            val picked = preferred.mapNotNull { name ->
                                apps.firstOrNull { it.title.equals(name, ignoreCase = true) }
                            }.take(4).ifEmpty { apps.take(4) }
                            if (picked.isNotEmpty()) {
                                rokuClient.saveShortcuts(picked)
                                picked.forEach { app -> app.iconUrl?.let { com.nic.lgpower.core.AppIconCache.cacheIcon(this, app.id, it) } }
                            }
                        }
                        TvStore.TYPE_FIRE_TV -> {
                            val (apps, _) = fireTvClient.listApps(ip)
                            val preferred = listOf("Prime Video", "YouTube", "Netflix", "Disney+", "Plex", "Spotify")
                            val picked = preferred.mapNotNull { name ->
                                apps.firstOrNull { it.title.equals(name, ignoreCase = true) }
                            }.take(4).ifEmpty { apps.take(4) }
                            if (picked.isNotEmpty()) fireTvClient.saveShortcuts(picked)
                        }
                        TvStore.TYPE_VIZIO -> {
                            vizioClient.saveShortcuts(com.nic.lgpower.devices.vizio.VizioProto.DEFAULT_SHORTCUTS)
                        }
                        TvStore.TYPE_SONY -> {
                            val (apps, _) = sonyClient.listApps(ip)
                            val preferred = listOf("YouTube", "Netflix", "Prime Video", "Disney+", "Plex", "Spotify")
                            val picked = preferred.mapNotNull { name ->
                                apps.firstOrNull { it.title.equals(name, ignoreCase = true) }
                            }.take(4).ifEmpty { apps.take(4) }
                            if (picked.isNotEmpty()) {
                                sonyClient.saveShortcuts(picked)
                                picked.forEach { app -> app.iconUrl?.let { com.nic.lgpower.core.AppIconCache.cacheIcon(this, app.id, it) } }
                            }
                        }
                        TvStore.TYPE_KODI -> {
                            val (addons, _) = kodiClient.listAddons(ip)
                            val picked = addons.take(4)
                            if (picked.isNotEmpty()) {
                                kodiClient.saveShortcuts(picked)
                                val auth = kodiClient.authHeader()
                                picked.forEach { app -> app.iconUrl?.let { com.nic.lgpower.core.AppIconCache.cacheIcon(this, app.id, it, auth) } }
                            }
                        }
                        TvStore.TYPE_PLEX, TvStore.TYPE_JELLYFIN -> {
                            // Media player clients don't have separate app launchers
                        }
                        else -> {
                            val (apps, _) = client.listApps()
                            val picked = client.pickDefaultShortcuts(apps)
                            if (picked.isNotEmpty()) {
                                client.saveShortcuts(picked)
                                val lgOrigin = client.tvIp.takeIf { it.isNotBlank() }?.let { "http://$it:3000" }
                                picked.forEach { app -> app.iconUrl?.let { com.nic.lgpower.core.AppIconCache.cacheIcon(this, app.id, it, relativeLanOrigin = lgOrigin) } }
                            }
                        }
                    }
                    runOnUiThread {
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        startActivity(
                            Intent(this, MainActivity::class.java)
                                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                        )
                        finish()
                    }
                }
            }
        }
    }
    done.setOnClickListener { finishSetup() }
    field.setOnEditorActionListener { _, _, _ -> finishSetup(); true }
    field.setOnFocusChangeListener { _, hasFocus -> if (hasFocus) scrollToReveal(done) }
}

