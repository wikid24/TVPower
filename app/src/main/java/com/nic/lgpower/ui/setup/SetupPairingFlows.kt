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
        SamsungClient.resetConnection()
    }
    pairingTimeout = Runnable {
        cancelled.set(true)
        stopPairing = null
        SamsungClient.resetConnection()
        showPairingFailed(ip, deviceType = TvStore.TYPE_SAMSUNG, suggestedName = suggestedName)
    }.also { timeoutHandler.postDelayed(it, 40_000) }

    AppExecutors.io {
        val res = samsungClient.pair(ip, timeoutMs = 35_000L)
        runOnUiThread {
            pairingTimeout?.let { timeoutHandler.removeCallbacks(it) }
            if (cancelled.get() || addCancelled || isFinishing) return@runOnUiThread
            when (res) {
                is SamsungClient.PairResult.Paired -> {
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
                is SamsungClient.PairResult.Denied -> {
                    showPairingFailed(ip, deviceType = TvStore.TYPE_SAMSUNG, suggestedName = suggestedName, customError = "Pairing was declined on your Samsung TV.\nTap Retry and select Allow on the TV.")
                }
                is SamsungClient.PairResult.Error -> {
                    showPairingFailed(ip, deviceType = TvStore.TYPE_SAMSUNG, suggestedName = suggestedName)
                }
            }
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
    val needsCompanionStep = deviceType == TvStore.TYPE_SHIELD &&
        repairShieldId == null &&
        !shieldMouseClient.isPaired(ip)
    findViewById<ProgressBar>(R.id.pairing_spinner).visibility = View.GONE
    findViewById<TextView>(R.id.pairing_message).apply {
        text = getString(
            if (needsCompanionStep) R.string.setup_shield_step1_prompt
            else R.string.setup_shield_code_prompt,
        )
        setTextColor(theme.secondaryText)
    }
    val pinGroup = findViewById<View>(R.id.pin_group)
    val (pinField, pinError, pinSubmit) = configurePinGroup(
        labelText = if (needsCompanionStep) "STEP 1 OF 2 · PAIRING CODE" else "PAIRING CODE",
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
                                if (needsCompanionStep) {
                                    startShieldCompanionStep(ip, suggestedName)
                                } else {
                                    showSuccess(ip, deviceType, suggestedName)
                                }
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

/**
 * Integrated optional Step 2 of NVIDIA Shield onboarding (Companion service for Trackpad,
 * Air Mouse, Settings, and live installed app discovery) so users aren't blindsided by a
 * second pairing popup after Setup finishes.
 */
private fun SetupActivity.startShieldCompanionStep(ip: String, suggestedName: String?) {
    val theme = ThemeManager.getActiveTheme(this)
    val spinner = findViewById<ProgressBar>(R.id.pairing_spinner)
    val msgTv = findViewById<TextView>(R.id.pairing_message)
    val pinGroup = findViewById<View>(R.id.pin_group)

    spinner.visibility = View.VISIBLE
    msgTv.text = getString(R.string.setup_shield_step2_connecting)
    msgTv.setTextColor(theme.secondaryText)

    val stepDone = java.util.concurrent.atomic.AtomicBoolean(false)
    fun finishCompanionStep(skipped: Boolean) {
        if (!stepDone.compareAndSet(false, true)) return
        pairingTimeout?.let { timeoutHandler.removeCallbacks(it) }
        stopPairing = null
        if (skipped) {
            shieldMouseClient.disconnect()
            // Don't interrupt the user again on MainActivity right after they chose Skip
            prefs.edit().putBoolean("shield_companion_prompted_$ip", true).apply()
        }
        (getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager)
            .hideSoftInputFromWindow(pinGroup.windowToken, 0)
        pinGroup.visibility = View.GONE
        spinner.visibility = View.GONE
        showSuccess(ip, TvStore.TYPE_SHIELD, suggestedName)
    }

    stopPairing = {
        stepDone.set(true)
        shieldMouseClient.disconnect()
    }
    pairingTimeout?.let { timeoutHandler.removeCallbacks(it) }
    pairingTimeout = Runnable {
        if (!addCancelled && !isFinishing && !isDestroyed) finishCompanionStep(skipped = true)
    }.also { timeoutHandler.postDelayed(it, 10_000) }

    shieldMouseClient.startPairing(
        ip = ip,
        onPinShown = {
            runOnUiThread {
                if (stepDone.get() || addCancelled || isFinishing || isDestroyed) return@runOnUiThread
                pairingTimeout?.let { timeoutHandler.removeCallbacks(it) }
                spinner.visibility = View.GONE
                msgTv.text = getString(R.string.setup_shield_step2_prompt)
                msgTv.setTextColor(theme.secondaryText)
                val (pinField, pinError, pinSubmit) = configurePinGroup(
                    labelText = getString(R.string.setup_shield_step2_label),
                    hintText = getString(R.string.setup_shield_pin_hint),
                    inputType = android.text.InputType.TYPE_CLASS_TEXT or
                        android.text.InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS or
                        android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS,
                    maxLength = 6,
                    letterSpacing = 0.2f,
                    textSizeSp = 20f,
                    centered = true,
                    submitLabel = getString(R.string.common_pair),
                    cancelLabel = getString(R.string.setup_shield_step2_skip),
                    onCancel = { finishCompanionStep(skipped = true) },
                )
                val submitCompanion = {
                    val code = pinField.text.toString().trim()
                    if (code.isEmpty()) {
                        pinError.text = getString(R.string.setup_shield_pin_hint)
                        pinError.visibility = View.VISIBLE
                    } else {
                        pinError.visibility = View.GONE
                        pinSubmit.isEnabled = false
                        pinSubmit.text = getString(R.string.setup_verifying_pin)
                        shieldMouseClient.submitPin(
                            pinCode = code,
                            onSuccess = {
                                runOnUiThread {
                                    if (!addCancelled && !isFinishing && !isDestroyed) {
                                        finishCompanionStep(skipped = false)
                                    }
                                }
                            },
                            onFailed = { errMsg ->
                                runOnUiThread {
                                    if (stepDone.get() || addCancelled || isFinishing || isDestroyed) return@runOnUiThread
                                    pinSubmit.isEnabled = true
                                    pinSubmit.text = getString(R.string.common_pair)
                                    pinError.text = errMsg
                                    pinError.visibility = View.VISIBLE
                                    pinField.selectAll()
                                }
                            },
                        )
                    }
                }
                pinSubmit.setOnClickListener { submitCompanion() }
                pinField.setOnEditorActionListener { _, _, _ -> submitCompanion(); true }
                pinField.requestFocus()
                (getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager)
                    .showSoftInput(pinField, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
                scrollToReveal(pinSubmit)
            }
        },
        onPaired = {
            runOnUiThread {
                if (!addCancelled && !isFinishing && !isDestroyed) {
                    finishCompanionStep(skipped = false)
                }
            }
        },
        onFailed = {
            runOnUiThread {
                if (!addCancelled && !isFinishing && !isDestroyed) {
                    // Gracefully fall through to Quick Setup if companion service isn't reachable
                    finishCompanionStep(skipped = true)
                }
            }
        },
    )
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

internal fun SetupActivity.showSuccess(
    ip: String,
    type: String,
    suggestedName: String?,
    alreadySavedDevice: TvStore.Tv? = null,
) {
    stopPairing = null
    val theme = ThemeManager.getActiveTheme(this)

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
    val pairAnother = findViewById<android.widget.Button>(R.id.btn_pair_another)
    findViewById<TextView>(R.id.name_label).apply {
        text = when (type) {
            TvStore.TYPE_SHIELD -> getString(R.string.setup_name_this_shield)
            TvStore.TYPE_FIRE_TV -> getString(R.string.setup_name_this_fire_tv)
            TvStore.TYPE_KODI -> getString(R.string.setup_name_this_kodi)
            TvStore.TYPE_PLEX -> getString(R.string.setup_name_this_plex)
            TvStore.TYPE_JELLYFIN -> getString(R.string.setup_name_this_jellyfin)
            TvStore.TYPE_ROKU -> getString(R.string.setup_name_this_roku)
            TvStore.TYPE_BT_PC, TvStore.TYPE_WIFI_PC -> getString(R.string.setup_name_this_pc)
            TvStore.TYPE_SMART_HOME -> getString(R.string.setup_label_name_lights)
            else -> getString(R.string.setup_label_name_tv)
        }
    }
    field.setText(suggestedName?.takeIf { it.isNotBlank() } ?: TvStore.nextDefaultName(prefs, type))
    field.selectAll()
    done.isEnabled = true
    done.text = getString(R.string.setup_start_using_remote)
    pairAnother.isEnabled = true
    pairAnother.text = getString(R.string.setup_pair_another)
    stylePairingSuccessCard(theme)
    val quickSelection = buildQuickConfigUi(ip, type, theme, excludeDeviceId = alreadySavedDevice?.id)
    group.visibility = View.VISIBLE

    var finishing = false
    val isPcType = type == TvStore.TYPE_BT_PC || type == TvStore.TYPE_WIFI_PC
    val isSmartHome = type == TvStore.TYPE_SMART_HOME
    val finishSetup: (Boolean) -> Unit = { wantAnother ->
        if (!finishing) {
            finishing = true
            (getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager)
                .hideSoftInputFromWindow(field.windowToken, 0)
            val enteredName = field.text.toString().trim()
            val saved = if (alreadySavedDevice != null) {
                val finalName = enteredName.ifBlank { alreadySavedDevice.name }
                TvStore.rename(prefs, alreadySavedDevice.id, finalName)
                TvStore.switchTo(prefs, alreadySavedDevice.id)
                alreadySavedDevice.copy(name = finalName)
            } else {
                TvStore.addFromLive(prefs, enteredName, pairedUdn ?: "", type, id = quickSelection.draftDeviceId)
            }
            applyQuickConfig(saved, quickSelection)
            if (type == TvStore.TYPE_SAMSUNG) {
                samsungClient.isFrameTv = samsungInfos[ip]?.frameTvSupport == true
            }
            added = true
            done.isEnabled = false
            pairAnother.isEnabled = false
            done.text = getString(R.string.setup_setting_up)

            val completeNavigation = {
                if (wantAnother) {
                    if (type == TvStore.TYPE_WIFI_PC) wifiPc.disconnect()
                    Toast.makeText(
                        this,
                        getString(R.string.setup_device_added_fmt, saved.name),
                        Toast.LENGTH_SHORT,
                    ).show()
                    inAddSession = true
                    added = false
                    addCancelled = false
                    pairedUdn = null
                    TvStore.beginAdd(prefs)
                    findViewById<TextView>(R.id.setup_subtitle).text =
                        getString(R.string.setup_add_another_subtitle)
                    startDiscovery()
                } else {
                    startActivity(
                        Intent(this, MainActivity::class.java)
                            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    )
                    finish()
                }
            }

            val shortcutsAlreadyHandled = quickSelection.appsLoaded || quickSelection.userEditedApps
            val needsLiveInputCache = type in setOf(
                TvStore.TYPE_WEBOS, TvStore.TYPE_ROKU, TvStore.TYPE_VIZIO, TvStore.TYPE_SONY
            )
            if ((isPcType || isSmartHome) || (shortcutsAlreadyHandled && !needsLiveInputCache)) {
                if (isPcType) PcShortcutStore.list(prefs)
                completeNavigation()
            } else {
                AppExecutors.io {
                    if (!shortcutsAlreadyHandled) {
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
                                    val kodiOrigin = kodiClient.endpointOrigin(ip)
                                    picked.forEach { app -> app.iconUrl?.let { com.nic.lgpower.core.AppIconCache.cacheIcon(this, app.id, it, auth, kodiOrigin) } }
                                }
                            }
                            TvStore.TYPE_PLEX, TvStore.TYPE_JELLYFIN -> Unit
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
                    }
                    when (type) {
                        TvStore.TYPE_WEBOS -> {
                            val (inputs, _) = client.getExternalInputList()
                            if (inputs.isNotEmpty()) com.nic.lgpower.devices.TvHdmiLink.cacheInputsForTv(prefs, saved.id, inputs)
                        }
                        TvStore.TYPE_ROKU -> {
                            val inputs = rokuClient.listInputs(ip)
                            if (inputs.isNotEmpty()) com.nic.lgpower.devices.TvHdmiLink.cacheInputsForTv(prefs, saved.id, inputs)
                        }
                        TvStore.TYPE_VIZIO -> {
                            val inputs = vizioClient.listInputs(ip, saved.clientKey)
                            if (inputs.isNotEmpty()) com.nic.lgpower.devices.TvHdmiLink.cacheInputsForTv(prefs, saved.id, inputs)
                        }
                        TvStore.TYPE_SONY -> {
                            val inputs = sonyClient.listInputs(ip, saved.clientKey)
                            if (inputs.isNotEmpty()) com.nic.lgpower.devices.TvHdmiLink.cacheInputsForTv(prefs, saved.id, inputs)
                        }
                    }
                    runOnUiThread {
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        completeNavigation()
                    }
                }
            }
        }
    }
    done.setOnClickListener { finishSetup(false) }
    pairAnother.setOnClickListener { finishSetup(true) }
    field.setOnEditorActionListener { _, _, _ -> finishSetup(false); true }
    field.setOnFocusChangeListener { _, hasFocus -> if (hasFocus) scrollToReveal(done) }
}

