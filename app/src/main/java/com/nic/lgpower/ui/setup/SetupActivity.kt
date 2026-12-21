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

class SetupActivity : AppCompatActivity() {

    private val client by lazy { WebOsClient(this) }
    private val samsungClient by lazy { SamsungTvClient(this) }
    private val rokuClient by lazy { RokuClient(this) }
    private val shieldClient by lazy { ShieldClient(this) }
    internal val btHid by lazy { BluetoothHidClient.getInstance(this) }
    private val wifiPc by lazy { WifiPcClient.getInstance(this) }
    internal val prefs by lazy { AppPrefs.get(this) }
    // Adding a second device from the remote, as opposed to first-run setup
    internal val addMode by lazy { intent.getBooleanExtra(EXTRA_ADD_TV, false) }
    // Re-pairing an existing Bluetooth PC or Shield/Android TV profile in place (keeps shortcuts & settings)
    internal val repairBtId by lazy { intent.getStringExtra(EXTRA_REPAIR_BT_ID)?.takeIf { it.isNotBlank() } }
    private val repairShieldId by lazy { intent.getStringExtra(EXTRA_REPAIR_SHIELD_ID)?.takeIf { it.isNotBlank() } }
    // Set once the new device is saved; until then backing out must restore the device that was active,
    // even after pairing has already overwritten the live connection prefs
    internal var added = false
    internal var addCancelled = false
    // Fingerprints from discovery, and the one for the TV being paired (fetched for manual entries)
    private val udns = java.util.concurrent.ConcurrentHashMap<String, String>()
    private val pcMacs = java.util.concurrent.ConcurrentHashMap<String, String>()
    private val samsungInfos = java.util.concurrent.ConcurrentHashMap<String, SamsungProto.DeviceInfo>()
    private val rokuInfos = java.util.concurrent.ConcurrentHashMap<String, RokuDiscovery.FoundRoku>()
    private val discoveryGen = java.util.concurrent.atomic.AtomicInteger(0)
    @Volatile private var discoveredSmartLights: List<SmartDiscoveredDevice> = emptyList()
    @Volatile internal var pairedUdn: String? = null
    internal var stopPairing: (() -> Unit)? = null
    internal val timeoutHandler = android.os.Handler(android.os.Looper.getMainLooper())
    internal var pairingTimeout: Runnable? = null
    internal val btRetryRunnables = ArrayList<Runnable>()
    private var manualType: String = TvStore.TYPE_WEBOS
    internal var currentScreen: Screen = Screen.SEARCHING
    internal var btPairingPending = false
    internal var btDiscoverableAfterPerm = false
    internal var btScanAfterPerm = false
    internal var btScanning = false
    internal val nearbyBtDevices = LinkedHashMap<String, BluetoothHidClient.NearbyHost>()
    internal var btPairingTargetName: String = ""
    internal var btReceiverRegistered = false

    private val restoreBackupLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val uri = result.data?.data
        if (result.resultCode == RESULT_OK && uri != null) {
            SettingsBackupUi.handleRestoreUri(this, prefs, uri)
        }
    }

    private data class DiscoveredDevice(
        val ip: String,
        val name: String,
        val udn: String?,
        val type: String,
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_setup)
        SystemBars.applyTo(this, findViewById(R.id.setup_root), ThemeManager.getActiveTheme(this).windowBg)
        applyTheme()
        // Settles the saved-TV list before pairing writes the live prefs, so a fresh
        // install is not mistaken for an upgrade with an unnamed TV
        TvStore.list(prefs)
        val repairTarget = repairBtId?.let { id -> TvStore.list(prefs).firstOrNull { it.id == id } }
        val repairShieldTarget = repairShieldId?.let { id -> TvStore.list(prefs).firstOrNull { it.id == id } }
        if (repairTarget != null) {
            findViewById<TextView>(R.id.setup_subtitle).text = "Pair this phone with ${repairTarget.name}"
            findViewById<TextView>(R.id.bt_pc_hint).text =
                "Bluetooth pairings don't transfer between phones. Pair this phone with ${repairTarget.name} using Scan for PCs or Make Discoverable — all your shortcuts and settings will be kept."
            findViewById<TextView>(R.id.btn_bt_back_network).text = "Cancel"
        } else if (repairShieldTarget != null) {
            findViewById<TextView>(R.id.setup_subtitle).text = "Re-pair ${repairShieldTarget.name}"
        } else if (addMode) {
            // A recreated activity (rotation) must not run this again: by then the live prefs may
            // already hold the new TV, and beginAdd would copy them into the active entry
            if (savedInstanceState == null) TvStore.beginAdd(prefs)
            findViewById<TextView>(R.id.setup_subtitle).text = "Add a TV, Shield, PC, or Lights"
        }
        findViewById<View>(R.id.btn_bt_pc_mode).setOnClickListener { openBluetoothPcSetup() }
        findViewById<View>(R.id.btn_smart_lights_mode).setOnClickListener { openSmartLightsSetup(discoveredSmartLights) }
        findViewById<View>(R.id.btn_restore_backup).setOnClickListener {
            runCatching {
                restoreBackupLauncher.launch(SettingsBackupUi.createOpenDocumentIntent())
            }.onFailure {
                Toast.makeText(this, "Could not open file picker", Toast.LENGTH_SHORT).show()
            }
        }
        findViewById<View>(R.id.btn_bt_scan).setOnClickListener { startNearbyPcScan() }
        findViewById<View>(R.id.btn_bt_discoverable).setOnClickListener { requestDiscoverableForPc() }
        findViewById<View>(R.id.btn_bt_refresh).setOnClickListener { refreshBluetoothDevices() }
        findViewById<View>(R.id.btn_bt_back_network).setOnClickListener {
            btPairingPending = false
            btHid.cancelPendingConnection()
            btHid.onAnyHostConnected = null
            btHid.onRegistrationChanged = null
            unregisterBtReceiver()
            if (repairTarget != null) {
                finish()
            } else {
                startDiscovery()
            }
        }
        if (repairTarget != null) {
            openBluetoothPcSetup()
        } else if (repairShieldTarget != null && repairShieldTarget.ip.isNotBlank()) {
            selectShield(repairShieldTarget.ip, repairShieldTarget.name, repairShieldTarget.type)
        } else {
            startDiscovery()
            // If user tapped a .tvpower file on a fresh install, open the restore sheet immediately
            if (intent?.action == Intent.ACTION_VIEW && intent.data != null) {
                val uri = intent.data!!
                intent.data = null
                SettingsBackupUi.handleRestoreUri(this, prefs, uri)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (btPairingPending) {
            btHid.syncConnectedHost()
        }
        if (currentScreen == Screen.BT_PC) {
            updateBluetoothStatusBanner()
            refreshBluetoothDevices()
            if (nearbyBtDevices.isNotEmpty()) refreshNearbyBluetoothDevices()
        }
    }

    // The remote below resumes before this activity is destroyed and copies the live prefs into
    // the active TV, so leaving has to restore them from onPause
    override fun onPause() {
        super.onPause()
        cancelAddIfAbandoned()
    }

    override fun onDestroy() {
        super.onDestroy()
        btHid.onAnyHostConnected = null
        btHid.onRegistrationChanged = null
        unregisterBtReceiver()
        pairingTimeout?.let { timeoutHandler.removeCallbacks(it) }
        clearBtRetryRunnables()
        timeoutHandler.removeCallbacksAndMessages(null)
        if (!isChangingConfigurations) {
            btHid.stopDiscoveryScan()
            if (!added) {
                if (TvStore.list(prefs).none { TvStore.isBtPc(it) }) {
                    btHid.stopAndUnregister()
                } else {
                    btHid.cancelPendingConnection()
                }
            }
            stopPairing?.invoke()
            cancelAddIfAbandoned()
        }
    }

    private fun cancelAddIfAbandoned() {
        if (added || addCancelled || !isFinishing) return
        if (!addMode) {
            // First-run setup backed out after pairing (before tapping Done): clear orphaned live
            // prefs so next launch returns to Setup instead of opening a ghost LG remote.
            if (TvStore.list(prefs).isEmpty()) {
                addCancelled = true
                stopPairing?.invoke()
                stopPairing = null
                prefs.edit()
                    .remove("tv_ip")
                    .remove("tv_mac")
                    .remove("client_key")
                    .remove("device_type")
                    .apply()
            }
            return
        }
        addCancelled = true
        // Stopped before the restore: a key stored after it would pair the active entry with the new TV
        stopPairing?.invoke()
        stopPairing = null
        TvStore.cancelAdd(prefs)
    }



    // ── Discovery ─────────────────────────────────────────────────────────────

    private fun startDiscovery() {
        val scanGen = discoveryGen.incrementAndGet()
        showScreen(Screen.SEARCHING)
        AppExecutors.io {
            val tvList = java.util.concurrent.atomic.AtomicReference<List<WebOsDiscovery.Found>>(emptyList())
            val samsungList = java.util.concurrent.atomic.AtomicReference<List<SamsungDiscovery.FoundSamsung>>(emptyList())
            val rokuList = java.util.concurrent.atomic.AtomicReference<List<RokuDiscovery.FoundRoku>>(emptyList())
            val shieldList = java.util.concurrent.atomic.AtomicReference<List<ShieldDiscovery.FoundShield>>(emptyList())
            val pcList = java.util.concurrent.atomic.AtomicReference<List<WifiPcProto.DiscoveredPc>>(emptyList())
            val lightsList = java.util.concurrent.atomic.AtomicReference<List<SmartDiscoveredDevice>>(emptyList())
            val latch = java.util.concurrent.CountDownLatch(6)
            AppExecutors.io { tvList.set(WebOsDiscovery.discoverDetailed(this)); latch.countDown() }
            AppExecutors.io { samsungList.set(SamsungDiscovery.discover(this)); latch.countDown() }
            AppExecutors.io { rokuList.set(RokuDiscovery.discover(this)); latch.countDown() }
            AppExecutors.io { shieldList.set(ShieldDiscovery.discover(this)); latch.countDown() }
            AppExecutors.io { pcList.set(WifiPcDiscovery.discover(this)); latch.countDown() }
            AppExecutors.io { lightsList.set(SmartDriverRegistry.discoverAll(this, timeoutMs = 2200L)); latch.countDown() }
            latch.await()
            if (discoveryGen.get() != scanGen) return@io

            val devices = ArrayList<DiscoveredDevice>()
            tvList.get().forEach { f ->
                f.udn?.let { udns[f.ip] = it }
                devices.add(DiscoveredDevice(f.ip, "LG TV", f.udn, TvStore.TYPE_WEBOS))
            }
            samsungList.get().forEach { s ->
                samsungInfos[s.ip] = s.info
                val udn = s.info.udn.ifBlank { null }
                udn?.let { udns[s.ip] = it }
                devices.add(DiscoveredDevice(s.ip, s.info.name.ifBlank { "Samsung TV" }, udn, TvStore.TYPE_SAMSUNG))
            }
            rokuList.get().forEach { r ->
                rokuInfos[r.ip] = r
                val udn = r.udn.ifBlank { null }
                udn?.let { udns[r.ip] = it }
                devices.add(DiscoveredDevice(r.ip, r.name.ifBlank { "Roku" }, udn, TvStore.TYPE_ROKU))
            }
            shieldList.get().forEach { s ->
                val type = if (s.isShield) TvStore.TYPE_SHIELD else TvStore.TYPE_ANDROID_TV
                val fallbackName = if (s.isShield) "NVIDIA Shield" else "Android TV"
                devices.add(DiscoveredDevice(s.ip, s.name ?: fallbackName, s.serviceName, type))
            }
            pcList.get().forEach { p ->
                val label = p.hostname.ifBlank { "PC" }
                if (p.mac.isNotBlank()) pcMacs[p.ip] = p.mac
                devices.add(DiscoveredDevice(p.ip, label, null, TvStore.TYPE_WIFI_PC))
            }
            val foundLights = lightsList.get()
            discoveredSmartLights = foundLights
            if (foundLights.isNotEmpty()) {
                val countLabel = if (foundLights.size == 1) "1 light found" else "${foundLights.size} lights found"
                devices.add(DiscoveredDevice("lan", "Smart Lights ($countLabel)", null, TvStore.TYPE_SMART_HOME))
            }
            runOnUiThread {
                if (currentScreen == Screen.SEARCHING) showTvList(devices)
            }
        }
    }

    private fun showTvList(devices: List<DiscoveredDevice>) {
        showScreen(Screen.TV_LIST)
        val theme = ThemeManager.getActiveTheme(this)
        val d = resources.displayMetrics.density

        val label = findViewById<TextView>(R.id.tv_list_label)
        label.setTextColor(theme.sectionLabel)

        val container = findViewById<LinearLayout>(R.id.tv_items_container)
        val noTvs = findViewById<View>(R.id.no_tvs_layout)

        setupManualEntry(theme, d)

        if (devices.isEmpty()) {
            label.text = ""
            noTvs.visibility = View.VISIBLE
            container.removeAllViews()
            applyButton(
                findViewById(R.id.btn_search_again), theme,
                accent = false
            )
            findViewById<View>(R.id.btn_search_again).setOnClickListener { startDiscovery() }
            return
        }

        label.text = if (devices.size == 1) "DEVICE FOUND" else "DEVICES FOUND"
        noTvs.visibility = View.GONE

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(theme.surfaceBg)
                cornerRadius = 14 * d
            }
            clipToOutline = true
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        devices.forEachIndexed { i, dev ->
            if (i > 0) {
                card.addView(View(this).apply {
                    setBackgroundColor(theme.divider)
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, 1
                    ).also { it.marginStart = (16 * d).toInt() }
                })
            }
            val already = if (dev.type == TvStore.TYPE_SMART_HOME) null else TvStore.match(prefs, dev.ip, dev.udn, dev.type)
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                isClickable = already == null; isFocusable = already == null
                alpha = if (already == null) 1f else 0.45f
                setPadding((16 * d).toInt(), 0, (16 * d).toInt(), 0)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, (60 * d).toInt()
                )
                if (already == null) {
                    setOnClickListener {
                        when (dev.type) {
                            TvStore.TYPE_SMART_HOME -> openSmartLightsSetup(discoveredSmartLights)
                            TvStore.TYPE_SAMSUNG -> selectSamsung(dev.ip, dev.name)
                            TvStore.TYPE_ROKU -> selectRoku(dev.ip, dev.name)
                            TvStore.TYPE_SHIELD -> selectShield(dev.ip, dev.name, TvStore.TYPE_SHIELD)
                            TvStore.TYPE_ANDROID_TV -> selectShield(dev.ip, dev.name, TvStore.TYPE_ANDROID_TV)
                            TvStore.TYPE_WIFI_PC -> selectWifiPc(dev.ip, dev.name)
                            else -> selectTv(dev.ip)
                        }
                    }
                }
            }
            val typeTag = when (dev.type) {
                TvStore.TYPE_SMART_HOME -> "Yeelight LAN"
                TvStore.TYPE_SAMSUNG -> "Samsung TV"
                TvStore.TYPE_ROKU -> if (rokuInfos[dev.ip]?.isTv == true) "Roku TV" else "Roku"
                TvStore.TYPE_SHIELD -> "NVIDIA Shield"
                TvStore.TYPE_ANDROID_TV -> "Android TV / Google TV"
                TvStore.TYPE_WIFI_PC -> "Wi-Fi PC"
                else -> "LG TV"
            }
            row.addView(LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                addView(TextView(this@SetupActivity).apply {
                    text = already?.name ?: dev.name
                    textSize = 16f
                    setTextColor(theme.primaryText)
                })
                addView(TextView(this@SetupActivity).apply {
                    text = when {
                        dev.type == TvStore.TYPE_SMART_HOME -> "$typeTag · Tap to add & control"
                        already == null -> "$typeTag · ${dev.ip}"
                        else -> "$typeTag · ${dev.ip} · already added"
                    }
                    textSize = 13f
                    setTextColor(theme.secondaryText)
                })
            })
            card.addView(row)
        }

        container.removeAllViews()
        container.addView(card)
    }

    private fun setupManualEntry(theme: ThemeConfig, d: Float) {
        val toggle = findViewById<android.widget.Button>(R.id.btn_manual_ip)
        val card = findViewById<LinearLayout>(R.id.manual_ip_card)
        val field = findViewById<android.widget.EditText>(R.id.edit_manual_ip)
        val connect = findViewById<android.widget.Button>(R.id.btn_manual_connect)
        val btnTv = findViewById<android.widget.Button>(R.id.btn_manual_type_tv)
        val btnSamsung = findViewById<android.widget.Button>(R.id.btn_manual_type_samsung)
        val btnRoku = findViewById<android.widget.Button>(R.id.btn_manual_type_roku)
        val btnAndroidTv = findViewById<android.widget.Button>(R.id.btn_manual_type_android_tv)
        val btnShield = findViewById<android.widget.Button>(R.id.btn_manual_type_shield)
        val btnWifiPc = findViewById<android.widget.Button>(R.id.btn_manual_type_wifi_pc)
        val btnLights = findViewById<android.widget.Button>(R.id.btn_manual_type_lights)
        val hint = findViewById<TextView>(R.id.manual_ip_hint)

        fun refreshManualType() {
            applyButton(btnTv, theme, accent = manualType == TvStore.TYPE_WEBOS)
            applyButton(btnSamsung, theme, accent = manualType == TvStore.TYPE_SAMSUNG)
            applyButton(btnRoku, theme, accent = manualType == TvStore.TYPE_ROKU)
            applyButton(btnAndroidTv, theme, accent = manualType == TvStore.TYPE_ANDROID_TV)
            applyButton(btnShield, theme, accent = manualType == TvStore.TYPE_SHIELD)
            applyButton(btnWifiPc, theme, accent = manualType == TvStore.TYPE_WIFI_PC)
            applyButton(btnLights, theme, accent = manualType == TvStore.TYPE_SMART_HOME)
            hint.text = when (manualType) {
                TvStore.TYPE_SMART_HOME ->
                    "Enter a Yeelight bulb's IPv4 address (port 55443). Make sure LAN Control is enabled for that bulb in the Yeelight app."
                TvStore.TYPE_SAMSUNG ->
                    "Find it under Settings › General › Network › Network Status on your Samsung TV (ports 8001 / 8002)."
                TvStore.TYPE_ROKU ->
                    "Find it under Settings › Network › About on your Roku TV or streaming device (port 8060, no PIN required). Make sure Control by mobile apps is Enabled."
                TvStore.TYPE_ANDROID_TV ->
                    "Find it under Settings › Network & Internet on your Android TV / Google TV (Google TV Streamer, Sony Bravia, Onn, etc.). Ports 6466 / 6467 must be reachable."
                TvStore.TYPE_SHIELD ->
                    "Find it under Settings › Network & Internet on your NVIDIA Shield. Port 6466 / 6467 must be reachable."
                TvStore.TYPE_WIFI_PC ->
                    "Run TV Power PC Server on your Windows or Linux PC and check its taskbar icon for the IP (TCP 47891 / UDP 47892)."
                else ->
                    "Find it under Settings › General › Network on the TV. The phone must be able to reach the TV on port 3001."
            }
        }
        refreshManualType()
        btnTv.setOnClickListener { manualType = TvStore.TYPE_WEBOS; refreshManualType() }
        btnSamsung.setOnClickListener { manualType = TvStore.TYPE_SAMSUNG; refreshManualType() }
        btnRoku.setOnClickListener { manualType = TvStore.TYPE_ROKU; refreshManualType() }
        btnAndroidTv.setOnClickListener { manualType = TvStore.TYPE_ANDROID_TV; refreshManualType() }
        btnShield.setOnClickListener { manualType = TvStore.TYPE_SHIELD; refreshManualType() }
        btnWifiPc.setOnClickListener { manualType = TvStore.TYPE_WIFI_PC; refreshManualType() }
        btnLights.setOnClickListener { manualType = TvStore.TYPE_SMART_HOME; refreshManualType() }

        applyButton(toggle, theme, accent = false)
        applyButton(connect, theme, accent = true)
        card.background = GradientDrawable().apply { setColor(theme.surfaceBg); cornerRadius = 14 * d }
        findViewById<TextView>(R.id.manual_ip_label).setTextColor(theme.sectionLabel)
        hint.setTextColor(theme.secondaryText)
        field.setTextColor(theme.primaryText)
        field.setHintTextColor(ColorUtil.withAlpha(theme.secondaryText, 0x78))
        field.background = GradientDrawable().apply {
            setColor(theme.windowBg); cornerRadius = 10 * d
            setStroke((1f * d).toInt(), theme.btnGhostBorder)
        }

        card.visibility = View.GONE
        toggle.visibility = View.VISIBLE
        toggle.setOnClickListener {
            toggle.visibility = View.GONE
            card.visibility = View.VISIBLE
            field.requestFocus()
            (getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager)
                .showSoftInput(field, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
        }
        val go = {
            val ip = field.text.toString().trim()
            if (com.nic.lgpower.core.network.LanHostValidator.isPrivateLanHost(ip)) {
                (getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager)
                    .hideSoftInputFromWindow(field.windowToken, 0)
                when (manualType) {
                    TvStore.TYPE_SMART_HOME -> addManualSmartLight(ip, field)
                    TvStore.TYPE_SAMSUNG -> selectSamsung(ip, null)
                    TvStore.TYPE_ROKU -> selectRoku(ip, null)
                    TvStore.TYPE_ANDROID_TV -> selectShield(ip, null, TvStore.TYPE_ANDROID_TV)
                    TvStore.TYPE_SHIELD -> selectShield(ip, null, TvStore.TYPE_SHIELD)
                    TvStore.TYPE_WIFI_PC -> selectWifiPc(ip, null)
                    else -> selectTv(ip)
                }
            } else {
                field.error = "Enter a valid IPv4 address"
            }
        }
        connect.setOnClickListener { go() }
        field.setOnEditorActionListener { _, _, _ -> go(); true }
    }

    private fun openSmartLightsSetup(found: List<SmartDiscoveredDevice>) {
        if (addCancelled) return
        val profile = SmartHomeStore.ensureLightsProfile(prefs, "Lights")
        if (found.isNotEmpty()) {
            SmartHomeStore.upsertDevices(prefs, profile.id, found.map { it.device })
            Toast.makeText(
                this,
                "Added ${found.size} ${if (found.size == 1) "light" else "lights"}",
                Toast.LENGTH_SHORT,
            ).show()
        }
        added = true
        val intent = Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_NEW_TASK)
        startActivity(intent)
        finish()
    }

    private fun addManualSmartLight(ip: String, field: android.widget.EditText) {
        if (!YeelightProto.isPrivateIpv4(ip)) {
            field.error = "Enter a local network IPv4 address"
            return
        }
        Toast.makeText(this, "Connecting to Yeelight at $ip…", Toast.LENGTH_SHORT).show()
        AppExecutors.io {
            YeelightDriver.bindContext(this)
            val probed = YeelightDriver.probeManual(ip)
            runOnUiThread {
                if (addCancelled || isFinishing) return@runOnUiThread
                if (probed != null) {
                    openSmartLightsSetup(listOf(probed))
                } else {
                    field.error = "No Yeelight LAN response on $ip:55443"
                }
            }
        }
    }

    // ── Pairing ───────────────────────────────────────────────────────────────

    private fun selectTv(ip: String) {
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

    private fun selectSamsung(ip: String, suggestedName: String?) {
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

    private fun selectRoku(ip: String, suggestedName: String?) {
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

    private fun selectShield(ip: String, suggestedName: String?, deviceType: String = TvStore.TYPE_SHIELD) {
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
                    if (addCancelled || isFinishing) { session.close(); return@runOnUiThread }
                    showShieldPinPrompt(ip, session, suggestedName, deviceType)
                }
            },
            onError = { _ ->
                pairingTimeout?.let { timeoutHandler.removeCallbacks(it) }
                runOnUiThread {
                    if (!addCancelled && !isFinishing) {
                        showPairingFailed(ip, deviceType = deviceType, suggestedName = suggestedName)
                    }
                }
            }
        )
    }

    private fun showShieldPinPrompt(
        ip: String,
        session: ShieldClient.PairingSession,
        suggestedName: String?,
        deviceType: String = TvStore.TYPE_SHIELD,
    ) {
        val theme = ThemeManager.getActiveTheme(this)
        val d = resources.displayMetrics.density
        findViewById<ProgressBar>(R.id.pairing_spinner).visibility = View.GONE
        findViewById<TextView>(R.id.pairing_message).apply {
            text = "Enter the 6-character code\nshown on your TV"
            setTextColor(theme.secondaryText)
        }

        val pinGroup = findViewById<View>(R.id.pin_group)
        val pinField = findViewById<android.widget.EditText>(R.id.edit_shield_pin)
        val pinError = findViewById<TextView>(R.id.pin_error)
        val pinSubmit = findViewById<android.widget.Button>(R.id.btn_pin_submit)

        findViewById<TextView>(R.id.pin_label).setTextColor(theme.sectionLabel)
        pinField.setTextColor(theme.primaryText)
        pinField.setHintTextColor(ColorUtil.withAlpha(theme.secondaryText, 0x78))
        pinField.background = GradientDrawable().apply {
            setColor(theme.windowBg); cornerRadius = 10 * d
            setStroke((1f * d).toInt(), theme.btnGhostBorder)
        }
        pinField.setText("")
        pinError.visibility = View.GONE
        applyButton(pinSubmit, theme, accent = true)
        pinSubmit.isEnabled = true
        pinSubmit.text = "Pair"
        pinGroup.visibility = View.VISIBLE

        stopPairing = { session.close() }

        val submit = {
            val pin = pinField.text.toString().trim()
            if (pin.length != 6) {
                pinError.text = "Enter all 6 characters shown on your TV"
                pinError.visibility = View.VISIBLE
            } else {
                pinError.visibility = View.GONE
                pinSubmit.isEnabled = false
                pinSubmit.text = "Pairing…"
                AppExecutors.io {
                    val res = session.submitPin(pin)
                    runOnUiThread {
                        if (addCancelled || isFinishing) return@runOnUiThread
                        when (res) {
                            is ShieldClient.PinResult.Success -> {
                                (getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager)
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
                                    Toast.makeText(this, "Re-paired ${existingShield.name}", Toast.LENGTH_SHORT).show()
                                    finish()
                                } else {
                                    shieldClient.savePairedDevice(ip, session.fingerprint(), deviceType)
                                    showSuccess(ip, deviceType, suggestedName)
                                }
                            }
                            is ShieldClient.PinResult.InvalidPin -> {
                                pinSubmit.isEnabled = true
                                pinSubmit.text = "Pair"
                                pinError.text = "Code didn't match — check your TV and try again"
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
        (getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager)
            .showSoftInput(pinField, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
    }

    private fun selectWifiPc(ip: String, suggestedName: String?) {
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

    private fun showWifiPcPinPrompt(
        ip: String,
        session: WifiPcClient.PairingSession,
        suggestedName: String?,
    ) {
        val theme = ThemeManager.getActiveTheme(this)
        val d = resources.displayMetrics.density
        findViewById<ProgressBar>(R.id.pairing_spinner).visibility = View.GONE
        findViewById<TextView>(R.id.pairing_message).apply {
            text = "Enter the 6-digit PIN shown\nin your PC's taskbar notification"
            setTextColor(theme.secondaryText)
        }

        val pinGroup = findViewById<View>(R.id.pin_group)
        val pinField = findViewById<android.widget.EditText>(R.id.edit_shield_pin)
        val pinError = findViewById<TextView>(R.id.pin_error)
        val pinSubmit = findViewById<android.widget.Button>(R.id.btn_pin_submit)

        findViewById<TextView>(R.id.pin_label).setTextColor(theme.sectionLabel)
        pinField.setTextColor(theme.primaryText)
        pinField.setHintTextColor(ColorUtil.withAlpha(theme.secondaryText, 0x78))
        pinField.background = GradientDrawable().apply {
            setColor(theme.windowBg); cornerRadius = 10 * d
            setStroke((1f * d).toInt(), theme.btnGhostBorder)
        }
        pinField.setText("")
        pinError.visibility = View.GONE
        applyButton(pinSubmit, theme, accent = true)
        pinSubmit.isEnabled = true
        pinSubmit.text = "Pair"
        pinGroup.visibility = View.VISIBLE

        stopPairing = { session.close() }

        val submit = {
            val pin = pinField.text.toString().trim()
            if (pin.length != 6 || !pin.all { it.isDigit() }) {
                pinError.text = "Enter the 6-digit PIN shown on your PC"
                pinError.visibility = View.VISIBLE
            } else {
                pinError.visibility = View.GONE
                pinSubmit.isEnabled = false
                pinSubmit.text = "Pairing…"
                AppExecutors.io {
                    val res = session.submitPin(pin)
                    runOnUiThread {
                        if (addCancelled || isFinishing) {
                            session.close()
                            return@runOnUiThread
                        }
                        val token = res.getOrNull()
                        if (token != null) {
                            session.close()
                            (getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager)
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
                            pinSubmit.text = "Pair"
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
        (getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager)
            .showSoftInput(pinField, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
    }

    internal fun showPairingFailed(
        ip: String,
        isShield: Boolean = false,
        suggestedName: String? = null,
        deviceType: String = if (isShield) TvStore.TYPE_SHIELD else TvStore.TYPE_WEBOS,
        customError: String? = null,
    ) {
        val theme = ThemeManager.getActiveTheme(this)
        findViewById<View>(R.id.pin_group).visibility = View.GONE
        findViewById<TextView>(R.id.pairing_message).apply {
            text = customError ?: when (deviceType) {
                TvStore.TYPE_SAMSUNG ->
                    "Can't reach the Samsung TV at $ip.\nMake sure it's powered on, on the same Wi-Fi network, and External Device Manager allows connections."
                TvStore.TYPE_ROKU ->
                    "Can't reach the Roku device at $ip.\nMake sure it's powered on, on the same Wi-Fi network, and Settings › System › Advanced system settings › Control by mobile apps is set to Enabled."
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
                TvStore.TYPE_ANDROID_TV -> selectShield(ip, suggestedName, TvStore.TYPE_ANDROID_TV)
                TvStore.TYPE_SHIELD -> selectShield(ip, suggestedName, TvStore.TYPE_SHIELD)
                TvStore.TYPE_WIFI_PC -> selectWifiPc(ip, suggestedName)
                else -> selectTv(ip)
            }
        }
        if (repairShieldId != null) {
            search.text = "Cancel"
            search.setOnClickListener { finish() }
        } else {
            search.text = "Search again"
            search.setOnClickListener { startDiscovery() }
        }
    }

    internal fun showPairingScreen(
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
                deviceType == TvStore.TYPE_SAMSUNG -> "Accept the Allow prompt\non your Samsung TV to pair"
                deviceType == TvStore.TYPE_ROKU -> "Connecting to Roku…"
                deviceType == TvStore.TYPE_ANDROID_TV -> "Connecting to Android TV…"
                deviceType == TvStore.TYPE_SHIELD -> "Connecting to NVIDIA Shield…"
                deviceType == TvStore.TYPE_WIFI_PC -> "Connecting to TV Power PC Server…"
                connecting -> "Connecting…"
                else -> "Accept the pairing prompt\non your TV to continue"
            }
            setTextColor(theme.secondaryText)
        }
        findViewById<ProgressBar>(R.id.pairing_spinner).visibility = View.VISIBLE
        findViewById<View>(R.id.pin_group).visibility = View.GONE
        findViewById<View>(R.id.name_group).visibility = View.GONE
        findViewById<View>(R.id.btn_pairing_retry).visibility = View.GONE
        findViewById<View>(R.id.btn_pairing_search).visibility = View.GONE
    }

    internal fun showSuccess(ip: String, type: String, suggestedName: String?) {
        stopPairing = null
        val theme = ThemeManager.getActiveTheme(this)
        val d = resources.displayMetrics.density

        findViewById<TextView>(R.id.pairing_message).apply {
            text = "Connected!"
            setTextColor(theme.btnAccentBg)
        }
        findViewById<ProgressBar>(R.id.pairing_spinner).visibility = View.GONE

        val group = findViewById<LinearLayout>(R.id.name_group)
        val field = findViewById<android.widget.EditText>(R.id.edit_tv_name)
        val done  = findViewById<android.widget.Button>(R.id.btn_name_done)
        findViewById<TextView>(R.id.name_label).apply {
            text = when (type) {
                TvStore.TYPE_SHIELD -> "NAME THIS SHIELD"
                TvStore.TYPE_BT_PC, TvStore.TYPE_WIFI_PC -> "NAME THIS PC"
                else -> "NAME THIS TV"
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
                (getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager)
                    .hideSoftInputFromWindow(field.windowToken, 0)
                TvStore.addFromLive(prefs, field.text.toString(), pairedUdn ?: "", type)
                if (type == TvStore.TYPE_SAMSUNG) {
                    samsungClient.isFrameTv = samsungInfos[ip]?.frameTvSupport == true
                }
                added = true
                done.isEnabled = false
                done.text = "Setting up…"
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
                                    picked.forEach { app -> app.iconUrl?.let { client.cacheIcon(app.id, it) } }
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
                                    picked.forEach { app -> app.iconUrl?.let { client.cacheIcon(app.id, it) } }
                                }
                            }
                            else -> {
                                val (apps, _) = client.listApps()
                                val picked = client.pickDefaultShortcuts(apps)
                                if (picked.isNotEmpty()) {
                                    client.saveShortcuts(picked)
                                    picked.forEach { app -> app.iconUrl?.let { client.cacheIcon(app.id, it) } }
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
    }

    internal val btStateReceiver: BroadcastReceiver by lazy { createBtStateReceiver() }


    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_BT_PERMS) {
            if (BluetoothHidClient.hasConnectPermission(this)) {
                startBluetoothHidSetup()
            } else {
                Toast.makeText(this, "Bluetooth permission is required to connect as a PC mouse & keyboard", Toast.LENGTH_LONG).show()
            }
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_BT_ENABLE && btHid.isBluetoothEnabled()) {
            startBluetoothHidSetup()
        } else if (requestCode == REQ_BT_DISCOVERABLE && currentScreen == Screen.BT_PC) {
            updateBluetoothStatusBanner()
            refreshBluetoothDevices()
        }
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    internal enum class Screen { SEARCHING, TV_LIST, PAIRING, BT_PC }

    companion object {
        const val EXTRA_ADD_TV = "add_tv"
        const val EXTRA_REPAIR_BT_ID = "repair_bt_id"
        const val EXTRA_REPAIR_SHIELD_ID = "repair_shield_id"
        internal const val REQ_BT_PERMS = 401
        internal const val REQ_BT_ENABLE = 402
        internal const val REQ_BT_DISCOVERABLE = 403
    }

    internal fun showScreen(s: Screen) {
        currentScreen = s
        findViewById<View>(R.id.screen_searching).visibility = if (s == Screen.SEARCHING) View.VISIBLE else View.GONE
        findViewById<View>(R.id.screen_tv_list).visibility   = if (s == Screen.TV_LIST)   View.VISIBLE else View.GONE
        findViewById<View>(R.id.screen_pairing).visibility   = if (s == Screen.PAIRING)   View.VISIBLE else View.GONE
        findViewById<View>(R.id.screen_bt_pc).visibility     = if (s == Screen.BT_PC)     View.VISIBLE else View.GONE
        findViewById<View>(R.id.btn_bt_pc_mode).visibility   =
            if (s == Screen.SEARCHING || s == Screen.TV_LIST) View.VISIBLE else View.GONE
        findViewById<View>(R.id.btn_smart_lights_mode).visibility =
            if (s == Screen.SEARCHING || s == Screen.TV_LIST) View.VISIBLE else View.GONE
        findViewById<View>(R.id.btn_restore_backup).visibility =
            if (!addMode && (s == Screen.SEARCHING || s == Screen.TV_LIST)) View.VISIBLE else View.GONE
    }

    internal fun applyButton(btn: View, theme: ThemeConfig, accent: Boolean) {
        val d = resources.displayMetrics.density
        (btn as? android.widget.Button)?.apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 10 * d
                setColor(if (accent) theme.btnAccentBg else 0)
                if (!accent) setStroke((1f * d).toInt(), theme.btnGhostBorder)
            }
            setTextColor(if (accent) theme.btnAccentText else theme.secondaryText)
        }
    }

    private fun applyTheme() {
        val theme = ThemeManager.getActiveTheme(this)
        ThemeManager.applyToRoot(findViewById(R.id.setup_root), theme)
        SystemBars.styleWindow(this, theme)

        findViewById<TextView>(R.id.setup_title).setTextColor(theme.primaryText)
        findViewById<TextView>(R.id.setup_subtitle).setTextColor(theme.secondaryText)
        findViewById<TextView>(R.id.search_label).setTextColor(theme.secondaryText)
        findViewById<TextView>(R.id.no_tvs_label).setTextColor(theme.secondaryText)
        val d = resources.displayMetrics.density
        findViewById<View>(R.id.bt_info_card).background = GradientDrawable().apply {
            setColor(theme.surfaceBg)
            cornerRadius = 14 * d
        }
        findViewById<TextView>(R.id.bt_pc_status).setTextColor(theme.primaryText)
        findViewById<TextView>(R.id.bt_pc_hint).setTextColor(theme.secondaryText)
        findViewById<TextView>(R.id.bt_nearby_label).setTextColor(theme.sectionLabel)
        findViewById<TextView>(R.id.bt_devices_label).setTextColor(theme.sectionLabel)
        findViewById<TextView>(R.id.btn_bt_refresh).setTextColor(theme.btnAccentBg)
        applyButton(findViewById(R.id.btn_bt_pc_mode), theme, accent = false)
        applyButton(findViewById(R.id.btn_smart_lights_mode), theme, accent = false)
        applyButton(findViewById(R.id.btn_restore_backup), theme, accent = false)
        applyButton(findViewById(R.id.btn_bt_scan), theme, accent = true)
        applyButton(findViewById(R.id.btn_bt_discoverable), theme, accent = false)
        findViewById<TextView>(R.id.btn_bt_back_network).apply {
            setTextColor(theme.secondaryText)
            paintFlags = paintFlags or android.graphics.Paint.UNDERLINE_TEXT_FLAG
        }
    }
}
