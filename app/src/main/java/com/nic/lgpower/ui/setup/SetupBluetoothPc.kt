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
import com.nic.lgpower.ui.main.MainActivity
import com.nic.lgpower.R
import com.nic.lgpower.core.AppExecutors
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
import com.nic.lgpower.devices.webos.WebOsDiscovery
import com.nic.lgpower.devices.webos.WebOsClient
import com.nic.lgpower.ui.settings.SettingsBackupUi
import com.nic.lgpower.ui.theme.ColorUtil
import com.nic.lgpower.ui.theme.SystemBars
import com.nic.lgpower.ui.theme.ThemeConfig
import com.nic.lgpower.ui.theme.ThemeManager
import com.nic.lgpower.ui.views.showWarningSheet

// ── Bluetooth PC HID setup & pairing flow extracted from SetupActivity ──

// ── Bluetooth PC (HID Mouse & Keyboard) ───────────────────────────────────

internal fun SetupActivity.openBluetoothPcSetup() {
    if (!BluetoothHidClient.isSupported()) {
        Toast.makeText(this, "Bluetooth HID requires Android 9 or newer", Toast.LENGTH_LONG).show()
        return
    }
    showScreen(SetupActivity.Screen.BT_PC)
    val missing = BluetoothHidClient.requiredPermissions().filter {
        checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED
    }
    if (missing.isNotEmpty()) {
        requestPermissions(missing.toTypedArray(), SetupActivity.REQ_BT_PERMS)
        return
    }
    startBluetoothHidSetup()
}

@SuppressLint("MissingPermission")
@Suppress("DEPRECATION")
internal fun SetupActivity.startBluetoothHidSetup() {
    if (!btHid.isBluetoothEnabled()) {
        startActivityForResult(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE), SetupActivity.REQ_BT_ENABLE)
        return
    }
    registerBtReceiver()
    btPairingPending = true
    btHid.onRegistrationChanged = {
        runOnUiThread {
            if (!isFinishing && currentScreen == SetupActivity.Screen.BT_PC) updateBluetoothStatusBanner()
        }
    }
    btHid.onAnyHostConnected = { address, name ->
        runOnUiThread {
            if (!btPairingPending || isFinishing || addCancelled) return@runOnUiThread
            val repairTarget = repairBtId?.let { id -> TvStore.list(prefs).firstOrNull { it.id == id } }
            if (repairTarget != null) {
                finishBluetoothPcRepair(repairTarget, address)
                return@runOnUiThread
            }
            val existing = TvStore.match(prefs, address, address, TvStore.TYPE_BT_PC)
            if (existing != null) {
                // Re-pairing an already saved/restored Bluetooth PC keeps its shortcuts & settings
                if (addMode) TvStore.cancelAdd(prefs)
                finishBluetoothPcRepair(existing, address)
                return@runOnUiThread
            }
            completeBluetoothPcPairing(address, name)
        }
    }
    btHid.prepareForPairing()
    updateBluetoothStatusBanner()
    refreshBluetoothDevices()
    if (btDiscoverableAfterPerm) {
        btDiscoverableAfterPerm = false
        launchDiscoverableWhenReady()
    }
    if (btScanAfterPerm) {
        btScanAfterPerm = false
        beginNearbyPcScan()
    }
}

internal fun SetupActivity.startNearbyPcScan() {
    val missing = BluetoothHidClient.requiredPermissions().filter {
        checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED
    }
    if (missing.isNotEmpty()) {
        btScanAfterPerm = true
        requestPermissions(missing.toTypedArray(), SetupActivity.REQ_BT_PERMS)
        return
    }
    if (!btHid.isBluetoothEnabled()) {
        btScanAfterPerm = true
        @Suppress("DEPRECATION")
        startActivityForResult(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE), SetupActivity.REQ_BT_ENABLE)
        return
    }
    registerBtReceiver()
    beginNearbyPcScan()
}

internal fun SetupActivity.beginNearbyPcScan() {
    nearbyBtDevices.clear()
    btScanning = true
    findViewById<android.widget.Button>(R.id.btn_bt_scan).text = "Scanning…"
    refreshNearbyBluetoothDevices()
    btHid.whenRegistered {
        timeoutHandler.post {
            if (isFinishing || currentScreen != SetupActivity.Screen.BT_PC) return@post
            updateBluetoothStatusBanner()
            if (!btHid.startDiscoveryScan()) {
                btScanning = false
                findViewById<android.widget.Button>(R.id.btn_bt_scan).text = "Scan for PCs"
                Toast.makeText(this, "Could not start Bluetooth scan — check Bluetooth permissions", Toast.LENGTH_SHORT).show()
            }
        }
    }
}

internal fun SetupActivity.refreshNearbyBluetoothDevices() {
    val label = findViewById<TextView>(R.id.bt_nearby_label)
    val container = findViewById<LinearLayout>(R.id.bt_nearby_container)
    if (!btScanning && nearbyBtDevices.isEmpty()) {
        label.visibility = View.GONE
        container.visibility = View.GONE
        return
    }
    label.visibility = View.VISIBLE
    container.visibility = View.VISIBLE
    container.removeAllViews()

    val theme = ThemeManager.getActiveTheme(this)
    val d = resources.displayMetrics.density
    val card = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = GradientDrawable().apply {
            setColor(theme.surfaceBg)
            cornerRadius = 14 * d
        }
    }
    val bondedAddrs = btHid.bondedDevices().map { it.address.uppercase() }.toSet()
    val deduped = BluetoothHidClient.deduplicateNearbyHosts(nearbyBtDevices.values, bondedAddrs)
    if (deduped.isEmpty()) {
        card.addView(TextView(this).apply {
            text = "Searching… Make sure Bluetooth is open on your Windows PC."
            textSize = 13f
            setTextColor(theme.secondaryText)
            setPadding((16 * d).toInt(), (14 * d).toInt(), (16 * d).toInt(), (14 * d).toInt())
        })
    } else {
        deduped.forEachIndexed { idx, host ->
            if (idx > 0) {
                card.addView(View(this).apply {
                    setBackgroundColor(theme.divider)
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, 1
                    ).also { it.marginStart = (16 * d).toInt() }
                })
            }
            val isBonded = host.address.uppercase() in bondedAddrs
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                isClickable = true
                isFocusable = true
                setPadding((16 * d).toInt(), 0, (16 * d).toInt(), 0)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, (58 * d).toInt()
                )
                setOnClickListener { pairAndConnectBluetoothPc(host.address, host.name) }
            }
            row.addView(LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                addView(TextView(context).apply {
                    text = host.name
                    textSize = 15f
                    setTextColor(theme.primaryText)
                })
                addView(TextView(context).apply {
                    text = if (isBonded) "${host.address} · Paired (tap to connect)" else "${host.address} · Tap to pair as Mouse & Keyboard"
                    textSize = 12f
                    setTextColor(theme.secondaryText)
                })
            })
            card.addView(row)
        }
    }
    container.addView(card)
}

internal fun SetupActivity.pairAndConnectBluetoothPc(address: String, name: String) {
    btHid.stopDiscoveryScan()
    btScanning = false
    findViewById<android.widget.Button>(R.id.btn_bt_scan).text = "Scan for PCs"
    btHid.prepareForPairing()
    selectBluetoothPc(address, name, initiateBond = true)
}

internal fun SetupActivity.requestDiscoverableForPc() {
    val missing = BluetoothHidClient.requiredPermissions().filter {
        checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED
    }
    if (missing.isNotEmpty()) {
        btDiscoverableAfterPerm = true
        requestPermissions(missing.toTypedArray(), SetupActivity.REQ_BT_PERMS)
        return
    }
    if (!btHid.isBluetoothEnabled()) {
        btDiscoverableAfterPerm = true
        @Suppress("DEPRECATION")
        startActivityForResult(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE), SetupActivity.REQ_BT_ENABLE)
        return
    }
    registerBtReceiver()
    btHid.prepareForPairing()
    launchDiscoverableWhenReady()
}

internal fun SetupActivity.launchDiscoverableWhenReady() {
    updateBluetoothStatusBanner()
    var launched = false
    val fire = Runnable {
        if (launched || isFinishing || currentScreen != SetupActivity.Screen.BT_PC) return@Runnable
        launched = true
        updateBluetoothStatusBanner()
        launchDiscoverablePrompt()
    }
    btHid.whenRegistered {
        timeoutHandler.postDelayed(fire, 250L)
    }
    // Fallback so tapping Make Phone Discoverable never hangs silently
    timeoutHandler.postDelayed(fire, 1500L)
}

@SuppressLint("MissingPermission")
@Suppress("DEPRECATION")
internal fun SetupActivity.launchDiscoverablePrompt() {
    val intent = Intent(BluetoothAdapter.ACTION_REQUEST_DISCOVERABLE).apply {
        putExtra(BluetoothAdapter.EXTRA_DISCOVERABLE_DURATION, 300)
    }
    runCatching { startActivityForResult(intent, SetupActivity.REQ_BT_DISCOVERABLE) }
        .onFailure {
            Toast.makeText(this, "Open Android Bluetooth settings to pair your PC", Toast.LENGTH_LONG).show()
        }
}

internal fun SetupActivity.updateBluetoothStatusBanner() {
    val banner = findViewById<TextView>(R.id.bt_pc_status)
    val visibleName = btHid.getLocalDeviceName() ?: BluetoothHidClient.localDeviceName(this)
    val theme = ThemeManager.getActiveTheme(this)
    when {
        !btHid.isAppRegistered() -> {
            banner.text = "Preparing Bluetooth Mouse & Keyboard profile…"
            banner.setTextColor(theme.secondaryText)
        }
        btHid.isDiscoverable() -> {
            banner.text = "Discoverable as \"$visibleName\" (HID Mouse & Keyboard active)"
            banner.setTextColor(theme.btnAccentBg)
        }
        else -> {
            banner.text = "HID Mouse & Keyboard ready · Name: \"$visibleName\""
            banner.setTextColor(theme.primaryText)
        }
    }
}

internal fun SetupActivity.createBtStateReceiver(): BroadcastReceiver = object : BroadcastReceiver() {
    @SuppressLint("MissingPermission")
    override fun onReceive(context: Context?, intent: Intent?) {
        when (intent?.action) {
            BluetoothAdapter.ACTION_SCAN_MODE_CHANGED,
            BluetoothAdapter.ACTION_LOCAL_NAME_CHANGED -> {
                if (currentScreen == SetupActivity.Screen.BT_PC) updateBluetoothStatusBanner()
            }
            BluetoothDevice.ACTION_FOUND -> {
                val dev = androidx.core.content.IntentCompat.getParcelableExtra(
                    intent,
                    BluetoothDevice.EXTRA_DEVICE,
                    BluetoothDevice::class.java,
                ) ?: return
                val devType = runCatching { dev.type }.getOrDefault(BluetoothDevice.DEVICE_TYPE_UNKNOWN)
                // Ignore BLE-only beacons — Bluetooth HID Mouse & Keyboard requires Classic/Dual-mode
                if (devType == BluetoothDevice.DEVICE_TYPE_LE) return
                val name = runCatching { dev.name }.getOrNull()?.takeIf { it.isNotBlank() } ?: return
                val majorClass = runCatching { dev.bluetoothClass?.majorDeviceClass }.getOrNull() ?: 0
                val candidate = BluetoothHidClient.NearbyHost(dev.address, name, devType, majorClass)
                if (nearbyBtDevices[dev.address] != candidate) {
                    nearbyBtDevices[dev.address] = candidate
                    if (currentScreen == SetupActivity.Screen.BT_PC) refreshNearbyBluetoothDevices()
                }
            }
            BluetoothAdapter.ACTION_DISCOVERY_FINISHED -> {
                btScanning = false
                findViewById<android.widget.Button>(R.id.btn_bt_scan).text = "Scan for PCs"
                if (currentScreen == SetupActivity.Screen.BT_PC) refreshNearbyBluetoothDevices()
            }
            BluetoothDevice.ACTION_BOND_STATE_CHANGED -> {
                val state = intent.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, BluetoothDevice.ERROR)
                if (state == BluetoothDevice.BOND_BONDED || state == BluetoothDevice.BOND_NONE) {
                    if (currentScreen == SetupActivity.Screen.BT_PC) {
                        refreshBluetoothDevices()
                        if (nearbyBtDevices.isNotEmpty()) refreshNearbyBluetoothDevices()
                    }
                }
                if (state == BluetoothDevice.BOND_BONDED) {
                    val dev = androidx.core.content.IntentCompat.getParcelableExtra(
                        intent,
                        BluetoothDevice.EXTRA_DEVICE,
                        BluetoothDevice::class.java,
                    )
                    if (dev != null && btPairingPending) {
                        val devName = runCatching { dev.name }.getOrNull()?.takeIf { it.isNotBlank() }
                            ?: btPairingTargetName.ifBlank { dev.address }
                        if (currentScreen == SetupActivity.Screen.PAIRING) {
                            findViewById<TextView>(R.id.pairing_message).text =
                                "Paired with $devName!\nConnecting Mouse & Keyboard…"
                            // Reset timeout after bonding completes so time spent accepting OS
                            // pairing prompts never cuts short Windows HID driver initialization.
                            armBluetoothPairingTimeout(dev.address, devName, initiateBond = false, timeoutMs = 15_000L)
                        }
                        // Windows takes 1-6s after bonding to load hidbth.sys + mouhid/kbdhid;
                        // retry HID connect gently (connectAddress safely no-ops if already connecting).
                        scheduleBtConnectRetries(dev.address, delaysMs = longArrayOf(800L, 2800L, 5500L, 9000L))
                    }
                }
            }
        }
    }
}

internal fun SetupActivity.registerBtReceiver() {
    if (btReceiverRegistered) return
    val filter = IntentFilter().apply {
        addAction(BluetoothAdapter.ACTION_SCAN_MODE_CHANGED)
        addAction(BluetoothAdapter.ACTION_LOCAL_NAME_CHANGED)
        addAction(BluetoothDevice.ACTION_FOUND)
        addAction(BluetoothAdapter.ACTION_DISCOVERY_FINISHED)
        addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED)
    }
    androidx.core.content.ContextCompat.registerReceiver(
        this,
        btStateReceiver,
        filter,
        androidx.core.content.ContextCompat.RECEIVER_EXPORTED,
    )
    btReceiverRegistered = true
}

internal fun SetupActivity.unregisterBtReceiver() {
    if (!btReceiverRegistered) return
    btReceiverRegistered = false
    runCatching { unregisterReceiver(btStateReceiver) }
}

internal fun SetupActivity.refreshBluetoothDevices() {
    val theme = ThemeManager.getActiveTheme(this)
    val d = resources.displayMetrics.density
    val container = findViewById<LinearLayout>(R.id.bt_devices_container)
    container.removeAllViews()

    val hosts = btHid.bondedDevices()
    val card = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = GradientDrawable().apply {
            setColor(theme.surfaceBg)
            cornerRadius = 14 * d
        }
    }
    if (hosts.isEmpty()) {
        card.addView(TextView(this).apply {
            text = "No paired Bluetooth devices found yet.\nTap \"Make Phone Discoverable\" above, then add this phone from your PC's Bluetooth settings."
            textSize = 13f
            setTextColor(theme.secondaryText)
            setPadding((16 * d).toInt(), (16 * d).toInt(), (16 * d).toInt(), (16 * d).toInt())
        })
    } else {
        hosts.forEachIndexed { idx, host ->
            if (idx > 0) {
                card.addView(View(this).apply {
                    setBackgroundColor(theme.divider)
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, 1
                    ).also { it.marginStart = (16 * d).toInt() }
                })
            }
            val already = TvStore.match(prefs, host.address, host.address, TvStore.TYPE_BT_PC)
            val displayName = already?.name ?: host.name
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                isClickable = true
                isFocusable = true
                setPadding((16 * d).toInt(), 0, (8 * d).toInt(), 0)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, (60 * d).toInt()
                )
                setOnClickListener { selectBluetoothPc(host.address, displayName) }
            }
            row.addView(LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                addView(TextView(context).apply {
                    text = displayName
                    textSize = 16f
                    setTextColor(theme.primaryText)
                })
                addView(TextView(context).apply {
                    text = when {
                        repairBtId != null -> "Bluetooth · ${host.address} · tap to pair & connect"
                        already != null -> "Bluetooth PC · ${host.address} · saved (tap to reconnect)"
                        else -> "Bluetooth · ${host.address}"
                    }
                    textSize = 13f
                    setTextColor(theme.secondaryText)
                })
            })
            // Subtle unpair button so stale/hidden OS bonds can be cleared directly
            row.addView(android.widget.ImageView(this).apply {
                setImageResource(R.drawable.ic_close)
                setColorFilter(ColorUtil.withAlpha(theme.secondaryText, 0xAA))
                contentDescription = "Unpair $displayName"
                scaleType = android.widget.ImageView.ScaleType.CENTER_INSIDE
                val pad = (10 * d).toInt()
                setPadding(pad, pad, pad, pad)
                layoutParams = LinearLayout.LayoutParams((40 * d).toInt(), (40 * d).toInt())
                isClickable = true
                isFocusable = true
                setOnClickListener { confirmUnpairBluetoothHost(host.address, displayName) }
            })
            card.addView(row)
        }
    }
    container.addView(card)
}

internal fun SetupActivity.confirmUnpairBluetoothHost(address: String, name: String) {
    showWarningSheet(
        chipText = "UNPAIR BLUETOOTH",
        title = "Forget $name on this phone?",
        body = "Removes the Android Bluetooth pairing for $name ($address) so you can pair fresh as a Mouse & Keyboard.",
        buttonText = "Unpair",
        cancelClosesScreen = false,
        onAccept = {
            val started = btHid.unpairDevice(address)
            if (started) {
                Toast.makeText(this, "Unpairing $name…", Toast.LENGTH_SHORT).show()
                timeoutHandler.postDelayed({
                    if (!isFinishing && currentScreen == SetupActivity.Screen.BT_PC) {
                        refreshBluetoothDevices()
                        if (nearbyBtDevices.isNotEmpty()) refreshNearbyBluetoothDevices()
                    }
                }, 500L)
            } else {
                Toast.makeText(
                    this,
                    "Open Bluetooth settings → Previously connected devices to forget $name",
                    Toast.LENGTH_LONG,
                ).show()
                runCatching {
                    startActivity(Intent(android.provider.Settings.ACTION_BLUETOOTH_SETTINGS))
                }
            }
        },
    )
}

internal fun SetupActivity.selectBluetoothPc(address: String, name: String, initiateBond: Boolean = false) {
    val theme = ThemeManager.getActiveTheme(this)
    val d = resources.displayMetrics.density
    showScreen(SetupActivity.Screen.PAIRING)
    findViewById<LinearLayout>(R.id.pairing_card).background = GradientDrawable().apply {
        setColor(theme.surfaceBg); cornerRadius = 18 * d
    }
    findViewById<TextView>(R.id.pairing_ip).apply {
        text = name
        setTextColor(theme.primaryText)
    }
    findViewById<TextView>(R.id.pairing_message).apply {
        text = if (initiateBond) {
            "Pairing as Bluetooth Mouse & Keyboard…\nAccept the pairing prompt on your phone and Windows PC."
        } else {
            "Connecting via Bluetooth HID…\nMake sure Bluetooth is on on your PC."
        }
        setTextColor(theme.secondaryText)
    }
    findViewById<ProgressBar>(R.id.pairing_spinner).visibility = View.VISIBLE
    findViewById<View>(R.id.pin_group).visibility = View.GONE
    findViewById<View>(R.id.name_group).visibility = View.GONE
    val retryBtn = findViewById<android.widget.Button>(R.id.btn_pairing_retry)
    val backBtn = findViewById<android.widget.Button>(R.id.btn_pairing_search)
    retryBtn.visibility = View.GONE
    backBtn.visibility = View.GONE

    btPairingTargetName = name
    btPairingPending = true
    clearBtRetryRunnables()
    armBluetoothPairingTimeout(
        address = address,
        name = name,
        initiateBond = initiateBond,
        timeoutMs = if (initiateBond) 30_000L else 15_000L,
    )

    btHid.whenRegistered {
        if (initiateBond) {
            btHid.bondDevice(address)
        } else {
            btHid.connectAddress(address)
            runOnUiThread {
                if (btPairingPending && !isFinishing && !addCancelled && !btHid.isConnected()) {
                    scheduleBtConnectRetries(address, delaysMs = longArrayOf(2500L, 5500L, 9000L))
                }
            }
        }
    }
}

internal fun SetupActivity.armBluetoothPairingTimeout(
    address: String,
    name: String,
    initiateBond: Boolean,
    timeoutMs: Long,
) {
    val theme = ThemeManager.getActiveTheme(this)
    val retryBtn = findViewById<android.widget.Button>(R.id.btn_pairing_retry)
    val backBtn = findViewById<android.widget.Button>(R.id.btn_pairing_search)
    pairingTimeout?.let { timeoutHandler.removeCallbacks(it) }
    pairingTimeout = Runnable {
        if (!btPairingPending || isFinishing || addCancelled) return@Runnable
        if (btHid.syncConnectedHost() != null) return@Runnable
        clearBtRetryRunnables()
        btHid.cancelPendingConnection(address)
        findViewById<ProgressBar>(R.id.pairing_spinner).visibility = View.GONE
        findViewById<TextView>(R.id.pairing_message).apply {
            val diag = btHid.diagnosticSummary(address)
            text = "Could not connect HID Mouse & Keyboard to $name.\nIf $name has an older \"TV Power Remote\" or phone pairing in Windows Bluetooth settings, remove all old entries on both devices, then pair from here.\n\n($diag)"
            setTextColor(theme.secondaryText)
        }
        applyButton(retryBtn, theme, accent = true)
        applyButton(backBtn, theme, accent = false)
        retryBtn.text = "Try again"
        retryBtn.visibility = View.VISIBLE
        retryBtn.setOnClickListener { selectBluetoothPc(address, name, initiateBond = initiateBond) }
        backBtn.text = "Back to Bluetooth list"
        backBtn.visibility = View.VISIBLE
        backBtn.setOnClickListener {
            clearBtRetryRunnables()
            btHid.cancelPendingConnection(address)
            showScreen(SetupActivity.Screen.BT_PC)
            refreshBluetoothDevices()
        }
    }.also { timeoutHandler.postDelayed(it, timeoutMs) }
}

internal fun SetupActivity.scheduleBtConnectRetries(address: String, delaysMs: LongArray) {
    clearBtRetryRunnables()
    for (delay in delaysMs) {
        val r = Runnable {
            if (btPairingPending && !isFinishing && !addCancelled && !btHid.isConnected()) {
                btHid.connectAddress(address)
            }
        }
        btRetryRunnables.add(r)
        timeoutHandler.postDelayed(r, delay)
    }
}

internal fun SetupActivity.clearBtRetryRunnables() {
    for (r in btRetryRunnables) timeoutHandler.removeCallbacks(r)
    btRetryRunnables.clear()
}

internal fun SetupActivity.stopBluetoothPairingSession() {
    btPairingPending = false
    btHid.onAnyHostConnected = null
    pairingTimeout?.let { timeoutHandler.removeCallbacks(it) }
    clearBtRetryRunnables()
}

internal fun SetupActivity.completeBluetoothPcPairing(address: String, name: String) {
    stopBluetoothPairingSession()
    val theme = ThemeManager.getActiveTheme(this)
    val d = resources.displayMetrics.density
    showScreen(SetupActivity.Screen.PAIRING)
    findViewById<LinearLayout>(R.id.pairing_card).background = GradientDrawable().apply {
        setColor(theme.surfaceBg); cornerRadius = 18 * d
    }
    findViewById<TextView>(R.id.pairing_ip).apply {
        text = name
        setTextColor(theme.primaryText)
    }
    findViewById<View>(R.id.pin_group).visibility = View.GONE
    findViewById<View>(R.id.btn_pairing_retry).visibility = View.GONE
    findViewById<View>(R.id.btn_pairing_search).visibility = View.GONE
    prefs.edit()
        .putString("tv_ip", address)
        .putString("tv_mac", address)
        .putString("client_key", "bt_hid")
        .putString("device_type", TvStore.TYPE_BT_PC)
        .apply()
    pairedUdn = address
    showSuccess(address, TvStore.TYPE_BT_PC, name)
}

internal fun SetupActivity.finishBluetoothPcRepair(existing: TvStore.Tv, address: String) {
    stopBluetoothPairingSession()
    added = true
    TvStore.update(prefs, existing.id, existing.name, address, address)
    TvStore.switchTo(prefs, existing.id)
    com.nic.lgpower.quickaccess.QuickAccessPrefs.notifyActiveDeviceChanged(this, prefs)
    Toast.makeText(this, "Paired ${existing.name} with this phone", Toast.LENGTH_SHORT).show()
    finish()
}
