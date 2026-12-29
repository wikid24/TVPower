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
import androidx.activity.ComponentActivity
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

class SetupActivity : ComponentActivity() {

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(com.nic.lgpower.core.AppLocaleManager.wrapContext(newBase))
    }

    internal val client by lazy { WebOsClient(this) }
    internal val samsungClient by lazy { SamsungClient(this) }
    internal val rokuClient by lazy { RokuClient(this) }
    internal val fireTvClient by lazy { com.nic.lgpower.devices.firetv.FireTvClient(this) }
    internal val vizioClient by lazy { com.nic.lgpower.devices.vizio.VizioClient(this) }
    internal val sonyClient by lazy { com.nic.lgpower.devices.sony.SonyClient(this) }
    internal val kodiClient by lazy { com.nic.lgpower.devices.kodi.KodiClient(this) }
    internal val plexClient by lazy { com.nic.lgpower.devices.plex.PlexClient(this) }
    internal val jellyfinClient by lazy { com.nic.lgpower.devices.jellyfin.JellyfinClient(this) }
    internal val shieldClient by lazy { ShieldClient(this) }
    internal val shieldMouseClient by lazy { com.nic.lgpower.devices.androidtv.ShieldMouseClient.getInstance(this) }
    internal val btHid by lazy { BluetoothHidClient.getInstance(this) }
    internal val wifiPc by lazy { WifiPcClient.getInstance(this) }
    internal val prefs by lazy { AppPrefs.get(this) }
    // Adding a second device from the remote, as opposed to first-run setup
    internal val addMode by lazy { intent.getBooleanExtra(EXTRA_ADD_TV, false) }
    // Becomes true when in addMode OR after pairing a device and tapping "+ Pair Another Device"
    internal var inAddSession: Boolean = false
    // Re-pairing an existing Bluetooth PC or Shield/Android TV profile in place (keeps shortcuts & settings)
    internal val repairBtId by lazy { intent.getStringExtra(EXTRA_REPAIR_BT_ID)?.takeIf { it.isNotBlank() } }
    internal val repairShieldId by lazy { intent.getStringExtra(EXTRA_REPAIR_SHIELD_ID)?.takeIf { it.isNotBlank() } }
    internal val repairAppleTvId by lazy { intent.getStringExtra(EXTRA_REPAIR_APPLE_TV_ID)?.takeIf { it.isNotBlank() } }
    @Volatile internal var pendingAppleTvCredentials: com.nic.lgpower.devices.appletv.HapCredentials? = null
    // Set once the new device is saved; until then backing out must restore the device that was active,
    // even after pairing has already overwritten the live connection prefs
    internal var added = false
    internal var addCancelled = false
    // Fingerprints from discovery, and the one for the TV being paired (fetched for manual entries)
    internal val udns = java.util.concurrent.ConcurrentHashMap<String, String>()
    internal val pcMacs = java.util.concurrent.ConcurrentHashMap<String, String>()
    internal val pcOses = java.util.concurrent.ConcurrentHashMap<String, String>()
    internal val samsungInfos = java.util.concurrent.ConcurrentHashMap<String, SamsungProto.DeviceInfo>()
    internal val rokuInfos = java.util.concurrent.ConcurrentHashMap<String, RokuDiscovery.FoundRoku>()
    internal val plexResourceIds = java.util.concurrent.ConcurrentHashMap<String, String>()
    internal val discoveryGen = java.util.concurrent.atomic.AtomicInteger(0)
    @Volatile internal var discoveredSmartLights: List<SmartDiscoveredDevice> = emptyList()
    @Volatile internal var pairedUdn: String? = null
    internal var stopPairing: (() -> Unit)? = null
    internal val timeoutHandler = android.os.Handler(android.os.Looper.getMainLooper())
    internal var pairingTimeout: Runnable? = null
    internal val btRetryRunnables = ArrayList<Runnable>()
    internal var manualType: String = TvStore.TYPE_WEBOS
    internal var currentScreen: Screen = Screen.SEARCHING
    internal var btPairingPending = false
    internal var btDiscoverableAfterPerm = false
    internal var btScanAfterPerm = false
    internal var btScanning = false
    internal val nearbyBtDevices = LinkedHashMap<String, BluetoothHidClient.NearbyHost>()
    internal val shownDiscoveryKeys = ArrayList<String>()
    internal var shownDiscoveryCard: LinearLayout? = null
    internal val shownNearbyBtKeys = ArrayList<String>()
    internal var shownNearbyBtCard: LinearLayout? = null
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

    internal data class DiscoveredDevice(
        val ip: String,
        val name: String,
        val udn: String?,
        val type: String,
    )

    private var setupBackCallback: androidx.activity.OnBackPressedCallback? = null
    private var repairModeActive: Boolean = false

    private fun updateBackCallback() {
        setupBackCallback?.isEnabled = !repairModeActive &&
            (currentScreen == Screen.PAIRING || currentScreen == Screen.BT_PC)
        val showBack = inAddSession || repairModeActive ||
            currentScreen == Screen.PAIRING || currentScreen == Screen.BT_PC
        findViewById<View>(R.id.btn_setup_back)?.visibility = if (showBack) View.VISIBLE else View.GONE
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("setup_screen", currentScreen.name)
        outState.putBoolean("setup_in_add_session", inAddSession)
        pendingAppleTvCredentials?.let { outState.putString("setup_pending_atv_creds", it.serialize()) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        savedInstanceState?.getString("setup_pending_atv_creds")?.let {
            pendingAppleTvCredentials = com.nic.lgpower.devices.appletv.HapCredentials.parse(it)
        }
        setContentView(R.layout.activity_setup)
        SystemBars.applyTo(
            this,
            findViewById(R.id.setup_root),
            ThemeManager.getActiveTheme(this).windowBg,
            includeIme = true,
        )
        applyTheme()
        setupManualEntry(ThemeManager.getActiveTheme(this), resources.displayMetrics.density)
        // Settles the saved-TV list before pairing writes the live prefs, so a fresh
        // install is not mistaken for an upgrade with an unnamed TV
        TvStore.list(prefs)
        inAddSession = savedInstanceState?.getBoolean("setup_in_add_session", addMode) ?: addMode
        val repairTarget = repairBtId?.let { id -> TvStore.list(prefs).firstOrNull { it.id == id } }
        val repairShieldTarget = repairShieldId?.let { id -> TvStore.list(prefs).firstOrNull { it.id == id } }
        if (repairTarget != null) {
            findViewById<TextView>(R.id.setup_subtitle).text = getString(R.string.setup_pair_phone_with_fmt, repairTarget.name)
            findViewById<TextView>(R.id.bt_pc_hint).text =
                getString(R.string.setup_bt_repair_hint_fmt, repairTarget.name)
            findViewById<TextView>(R.id.btn_bt_back_network).text = getString(R.string.common_cancel)
        } else if (repairShieldTarget != null) {
            findViewById<TextView>(R.id.setup_subtitle).text = getString(R.string.setup_repair_device_fmt, repairShieldTarget.name)
        } else if (addMode) {
            // A recreated activity (rotation) must not run this again: by then the live prefs may
            // already hold the new TV, and beginAdd would copy them into the active entry
            if (savedInstanceState == null && TvStore.list(prefs).isNotEmpty()) TvStore.beginAdd(prefs)
            findViewById<TextView>(R.id.setup_subtitle).text = getString(R.string.setup_add_device_subtitle)
        }
        findViewById<View>(R.id.btn_setup_back).setOnClickListener {
            it.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY)
            onBackPressedDispatcher.onBackPressed()
        }
        findViewById<View>(R.id.btn_bt_pc_mode).setOnClickListener { openBluetoothPcSetup() }
        findViewById<View>(R.id.btn_smart_lights_mode).setOnClickListener { openSmartLightsSetup(discoveredSmartLights) }
        findViewById<View>(R.id.btn_restore_backup).setOnClickListener {
            runCatching {
                restoreBackupLauncher.launch(SettingsBackupUi.createOpenDocumentIntent())
            }.onFailure {
                Toast.makeText(this, getString(R.string.settings_file_picker_failed), Toast.LENGTH_SHORT).show()
            }
        }
        findViewById<View>(R.id.btn_skip_setup).setOnClickListener {
            discoveryGen.incrementAndGet()
            prefs.edit().putBoolean(MainActivity.PREF_SKIPPED_SETUP, true).apply()
            startActivity(
                Intent(this, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            )
            finish()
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
        repairModeActive = repairTarget != null || repairShieldTarget != null || repairVizioId != null || repairAppleTvId != null
        val backCb = object : androidx.activity.OnBackPressedCallback(false) {
            override fun handleOnBackPressed() {
                when (currentScreen) {
                    Screen.PAIRING -> returnFromPairingToList()
                    Screen.BT_PC -> {
                        btPairingPending = false
                        btHid.cancelPendingConnection()
                        btHid.onAnyHostConnected = null
                        btHid.onRegistrationChanged = null
                        unregisterBtReceiver()
                        startDiscovery()
                    }
                    else -> {
                        isEnabled = false
                        onBackPressedDispatcher.onBackPressed()
                    }
                }
            }
        }
        setupBackCallback = backCb
        onBackPressedDispatcher.addCallback(this, backCb)
        val repairVizioTarget = repairVizioId?.let { id -> TvStore.list(prefs).firstOrNull { it.id == id } }
        val repairAppleTvTarget = repairAppleTvId?.let { id -> TvStore.list(prefs).firstOrNull { it.id == id } }
        val restoredScreen = savedInstanceState?.getString("setup_screen")
        if (repairTarget != null) {
            openBluetoothPcSetup()
        } else if (repairShieldTarget != null && repairShieldTarget.ip.isNotBlank()) {
            selectShield(repairShieldTarget.ip, repairShieldTarget.name, repairShieldTarget.type)
        } else if (repairVizioTarget != null && repairVizioTarget.ip.isNotBlank()) {
            findViewById<TextView>(R.id.setup_subtitle).text = getString(R.string.setup_repair_device_fmt, repairVizioTarget.name)
            selectVizio(repairVizioTarget.ip, repairVizioTarget.name)
        } else if (repairAppleTvTarget != null && repairAppleTvTarget.ip.isNotBlank()) {
            findViewById<TextView>(R.id.setup_subtitle).text = getString(R.string.setup_repair_device_fmt, repairAppleTvTarget.name)
            selectAppleTv(repairAppleTvTarget.ip, repairAppleTvTarget.name)
        } else if (restoredScreen == Screen.BT_PC.name) {
            openBluetoothPcSetup()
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

    internal val repairVizioId by lazy { intent.getStringExtra(EXTRA_REPAIR_VIZIO_ID)?.takeIf { it.isNotBlank() } }

    internal fun returnFromPairingToList() {
        pairingTimeout?.let { timeoutHandler.removeCallbacks(it) }
        stopPairing?.invoke()
        stopPairing = null
        currentFocus?.let { focused ->
            (getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager)
                .hideSoftInputFromWindow(focused.windowToken, 0)
        }
        findViewById<View>(R.id.pin_group).visibility = View.GONE
        findViewById<View>(R.id.kodi_login_group).visibility = View.GONE
        if (repairShieldId != null || repairVizioId != null || repairAppleTvId != null) {
            finish()
        } else {
            startDiscovery()
        }
    }

    /**
     * Keeps the primary action button scrolled into view above the soft keyboard when a form card
     * opens or an input gains focus (runs immediately and once more after IME insets settle).
     */
    internal fun scrollToReveal(target: View) {
        val scroll = findViewById<android.widget.ScrollView>(R.id.setup_root) ?: return
        val marginPx = (16 * resources.displayMetrics.density).toInt()
        val doScroll = Runnable {
            if (isFinishing || isDestroyed || !target.isShown || target.height <= 0) return@Runnable
            val rect = android.graphics.Rect(0, 0, target.width, target.height)
            scroll.offsetDescendantRectToMyCoords(target, rect)
            val visibleHeight = scroll.height - scroll.paddingTop - scroll.paddingBottom
            if (visibleHeight <= 0) return@Runnable
            val desiredY = (rect.bottom + marginPx - visibleHeight).coerceAtLeast(0)
            if (desiredY > scroll.scrollY) {
                scroll.smoothScrollTo(0, desiredY)
            }
        }
        scroll.post(doScroll)
        timeoutHandler.postDelayed(doScroll, 280L)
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
        discoveryGen.incrementAndGet()
        btHid.onAnyHostConnected = null
        btHid.onRegistrationChanged = null
        unregisterBtReceiver()
        pairingTimeout?.let { timeoutHandler.removeCallbacks(it) }
        clearBtRetryRunnables()
        timeoutHandler.removeCallbacksAndMessages(null)
        stopPairing?.invoke()
        stopPairing = null
        if (!isChangingConfigurations) {
            btHid.stopDiscoveryScan()
            if (!added) {
                if (TvStore.list(prefs).none { TvStore.isBtPc(it) }) {
                    btHid.stopAndUnregister()
                } else {
                    btHid.cancelPendingConnection()
                }
            }
            cancelAddIfAbandoned()
        }
    }

    private fun cancelAddIfAbandoned() {
        if (added || addCancelled || !isFinishing) return
        if (!inAddSession) {
            // First-run setup backed out after pairing (before tapping Done): clear orphaned live
            // prefs so next launch returns to Setup instead of opening a ghost LG remote.
            if (TvStore.list(prefs).isEmpty()) {
                addCancelled = true
                stopPairing?.invoke()
                stopPairing = null
                TvStore.clearLiveCredentials(prefs)
            }
            return
        }
        addCancelled = true
        // Stopped before the restore: a key stored after it would pair the active entry with the new TV
        stopPairing?.invoke()
        stopPairing = null
        TvStore.cancelAdd(prefs)
        if (!addMode && TvStore.list(prefs).isNotEmpty()) {
            startActivity(
                Intent(this, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            )
        }
    }



    internal val btStateReceiver: BroadcastReceiver by lazy { createBtStateReceiver() }


    @Deprecated("Deprecated in Java")
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<String>, grantResults: IntArray) {
        @Suppress("DEPRECATION")
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_BT_PERMS) {
            if (BluetoothHidClient.hasConnectPermission(this)) {
                startBluetoothHidSetup()
            } else {
                Toast.makeText(this, getString(R.string.setup_bt_perm_required), Toast.LENGTH_LONG).show()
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
        const val EXTRA_REPAIR_VIZIO_ID = "repair_vizio_id"
        const val EXTRA_REPAIR_APPLE_TV_ID = "repair_apple_tv_id"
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
        findViewById<View>(R.id.manual_ip_container).visibility =
            if (s == Screen.SEARCHING || s == Screen.TV_LIST) View.VISIBLE else View.GONE
        findViewById<View>(R.id.btn_bt_pc_mode).visibility   =
            if (s == Screen.SEARCHING || s == Screen.TV_LIST) View.VISIBLE else View.GONE
        findViewById<View>(R.id.btn_smart_lights_mode).visibility =
            if (s == Screen.SEARCHING || s == Screen.TV_LIST) View.VISIBLE else View.GONE
        findViewById<View>(R.id.btn_restore_backup).visibility =
            if (!inAddSession && (s == Screen.SEARCHING || s == Screen.TV_LIST)) View.VISIBLE else View.GONE
        findViewById<View>(R.id.btn_skip_setup).visibility =
            if (!inAddSession && (s == Screen.SEARCHING || s == Screen.TV_LIST)) View.VISIBLE else View.GONE
        if (s != Screen.PAIRING) {
            applyQuickAccentBackdrop(ThemeManager.getActiveTheme(this), null)
        }
        updateBackCallback()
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

    internal fun applyTheme() {
        val theme = ThemeManager.getActiveTheme(this)
        ThemeManager.applyToRoot(findViewById(R.id.setup_root), theme)
        SystemBars.styleWindow(this, theme)

        findViewById<TextView>(R.id.setup_title).setTextColor(theme.primaryText)
        findViewById<android.widget.ImageButton>(R.id.btn_setup_back)?.imageTintList =
            android.content.res.ColorStateList.valueOf(theme.primaryText)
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
        findViewById<TextView>(R.id.btn_skip_setup).apply {
            setTextColor(theme.secondaryText)
            paintFlags = paintFlags or android.graphics.Paint.UNDERLINE_TEXT_FLAG
        }
        findViewById<TextView>(R.id.btn_bt_back_network).apply {
            setTextColor(theme.secondaryText)
            paintFlags = paintFlags or android.graphics.Paint.UNDERLINE_TEXT_FLAG
        }
    }
}
