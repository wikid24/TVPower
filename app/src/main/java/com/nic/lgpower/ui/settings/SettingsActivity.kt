package com.nic.lgpower.ui.settings

import android.Manifest
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.ProgressBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.nic.lgpower.BuildConfig
import com.nic.lgpower.ui.main.MainActivity
import com.nic.lgpower.R
import com.nic.lgpower.core.AppExecutors
import com.nic.lgpower.core.AppUpdater
import com.nic.lgpower.core.DeviceCapabilities
import com.nic.lgpower.core.HeadlessIdleReaper
import com.nic.lgpower.core.ContactMail
import com.nic.lgpower.core.PlayStoreMetadata
import com.nic.lgpower.core.ReleaseNotes
import com.nic.lgpower.core.RightPill
import com.nic.lgpower.core.TvStore
import com.nic.lgpower.core.WakeAction
import com.nic.lgpower.devices.androidtv.ShieldAdbClient
import com.nic.lgpower.devices.androidtv.ShieldClient
import com.nic.lgpower.devices.androidtv.ShieldMouseClient
import com.nic.lgpower.devices.androidtv.showShieldServicePairDialog
import com.nic.lgpower.devices.pc.PcExperimental
import com.nic.lgpower.devices.pc.PcShortcutStore
import com.nic.lgpower.devices.pc.WifiPcClient
import com.nic.lgpower.devices.pc.showPcOrganizeShortcutsSheet
import com.nic.lgpower.devices.roku.RokuClient
import com.nic.lgpower.devices.samsung.SamsungTvClient
import com.nic.lgpower.ui.widgets.WidgetRenderer
import com.nic.lgpower.devices.smarthome.SmartDriverRegistry
import com.nic.lgpower.devices.smarthome.SmartHomeStore
import com.nic.lgpower.devices.smarthome.SmartHomeUi
import com.nic.lgpower.devices.smarthome.showGroupEditorDialog
import com.nic.lgpower.devices.smarthome.showManagePresetsDialog
import com.nic.lgpower.devices.smarthome.showScanAndAddDialog
import com.nic.lgpower.devices.webos.WebOsClient
import com.nic.lgpower.quickaccess.NotificationMiniRemote
import com.nic.lgpower.quickaccess.QuickAccessPrefs
import com.nic.lgpower.ui.setup.SetupActivity
import com.nic.lgpower.ui.theme.ColorUtil
import com.nic.lgpower.ui.theme.SystemBars
import com.nic.lgpower.ui.theme.ThemeConfig
import com.nic.lgpower.ui.theme.ThemeManager
import com.nic.lgpower.ui.theme.showColorPicker
import com.nic.lgpower.ui.views.UiKit
import com.nic.lgpower.ui.views.showPickerSheet
import com.nic.lgpower.ui.views.showWarningSheet

class SettingsActivity : AppCompatActivity() {

    internal val prefs by lazy { getSharedPreferences("webos", MODE_PRIVATE) }
    private val client by lazy { WebOsClient(this) }
    private val samsungClient by lazy { SamsungTvClient(this) }
    private val rokuClient by lazy { RokuClient(this) }
    private val shieldClient by lazy { ShieldClient(this) }
    private val shieldMouseClient by lazy { ShieldMouseClient.getInstance(this) }
    private var shieldPairDialog: AlertDialog? = null
    private var lastLoadedDeviceId: String? = null
    private var pendingBackupBytes: ByteArray? = null

    private val saveBackupLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val bytes = pendingBackupBytes
        pendingBackupBytes = null
        val uri = result.data?.data
        if (result.resultCode == RESULT_OK && bytes != null && uri != null) {
            SettingsBackupUi.writeBackupToUri(this, uri, bytes)
        }
    }

    private val restoreBackupLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val uri = result.data?.data
        if (result.resultCode == RESULT_OK && uri != null) {
            SettingsBackupUi.handleRestoreUri(this, prefs, uri)
        }
    }

    internal val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            QuickAccessPrefs.setMiniRemoteEnabled(prefs, true)
            NotificationMiniRemote.sync(this, prefs)
        } else {
            QuickAccessPrefs.setMiniRemoteEnabled(prefs, false)
            Toast.makeText(
                this,
                "Notification permission is needed to show the Lock Screen Remote",
                Toast.LENGTH_LONG,
            ).show()
        }
        refreshQuickAccessUi()
    }

    private lateinit var tvsList:            RecyclerView
    private lateinit var tvsAdapter:         DeviceOrderAdapter
    private lateinit var tvShortcutsSummary: TextView
    private lateinit var appsGrid:           RecyclerView
    private lateinit var adapter:            AppGridAdapter
    internal val hubController by lazy { SettingsHubController(this) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)
        SystemBars.applyTo(this, findViewById(R.id.settings_root), ThemeManager.getActiveTheme(this).windowBg)
        hubController.attach()
        applyTheme()
        setupDeviceOrderList()

        findViewById<View>(R.id.row_add_tv).setOnClickListener {
            startActivity(android.content.Intent(this, SetupActivity::class.java)
                .putExtra(SetupActivity.EXTRA_ADD_TV, true))
        }

        // Controls toggles (all device controls are scoped per active device profile)
        val switchKeepScreenOn     = findViewById<Switch>(R.id.switch_keep_screen_on)
        switchKeepScreenOn.isChecked     = prefs.getBoolean("keep_screen_on", false)
        refreshWakeActionLabel()
        findViewById<View>(R.id.row_wake_action).setOnClickListener { openWakeActionPicker() }
        val switchChannelPill = findViewById<Switch>(R.id.switch_channel_pill)
        switchChannelPill.isChecked = RightPill.get(prefs) == RightPill.CHANNEL
        val switchFullscreenPad = findViewById<Switch>(R.id.switch_fullscreen_touchpad)
        switchFullscreenPad.isChecked = TvStore.devBool(prefs, MainActivity.PREF_FULLSCREEN_TOUCHPAD, false)
        fun refreshDefaultNavPadRow() {
            val activeDev = TvStore.active(prefs)
            val caps = activeDev?.let { DeviceCapabilities.forDevice(it) }
            val isPcCouch = TvStore.isPc(activeDev) && PcExperimental.isCouchMode(prefs, activeDev?.id)
            val hasTouchpad = isPcCouch || (!TvStore.isPc(activeDev) && DeviceCapabilities.forDevice(activeDev).supportsPointerTouchpad)
            val prefPad = QuickAccessPrefs.getInAppPreferredPadMode(prefs, activeDev)
            findViewById<TextView>(R.id.tv_default_nav_pad_value).text =
                QuickAccessPrefs.padModeFullLabel(prefPad, caps)
            findViewById<View>(R.id.row_fullscreen_touchpad).visibility =
                if (hasTouchpad && prefPad == QuickAccessPrefs.PadStartMode.DPAD) View.VISIBLE else View.GONE
            syncCardDividers(findViewById(R.id.group_controls))
        }
        findViewById<View>(R.id.row_pad_instead_of_dpad).setOnClickListener {
            val activeDev = TvStore.active(prefs) ?: return@setOnClickListener
            val caps = DeviceCapabilities.forDevice(activeDev)
            val isPcCouch = TvStore.isPc(activeDev) && PcExperimental.isCouchMode(prefs, activeDev.id)
            val hasTouchpad = isPcCouch || (!TvStore.isPc(activeDev) && caps.supportsPointerTouchpad)
            val options = buildList {
                add(QuickAccessPrefs.PadStartMode.DPAD)
                if (hasTouchpad) add(QuickAccessPrefs.PadStartMode.TOUCHPAD)
                add(QuickAccessPrefs.PadStartMode.SWIPE)
            }
            val current = QuickAccessPrefs.getInAppPreferredPadMode(prefs, activeDev)
            val items = options.map { mode ->
                Triple(mode.id, QuickAccessPrefs.padModeFullLabel(mode, caps), mode == current)
            }
            showPickerSheet("Default Navigation Pad", items) { id ->
                QuickAccessPrefs.setInAppPreferredPadMode(prefs, activeDev.id, QuickAccessPrefs.PadStartMode.fromId(id))
                refreshDefaultNavPadRow()
                refreshQuickAccessUi()
                WidgetRenderer.refreshAll(this)
                NotificationMiniRemote.sync(this, prefs)
            }
        }
        switchFullscreenPad.setOnCheckedChangeListener { _, v ->
            TvStore.setDevBool(prefs, MainActivity.PREF_FULLSCREEN_TOUCHPAD, v)
        }
        val switchTouchpadHaptic = findViewById<Switch>(R.id.switch_touchpad_haptic)
        switchTouchpadHaptic.isChecked = TvStore.devBool(prefs, MainActivity.PREF_TOUCHPAD_HAPTIC, false)
        switchTouchpadHaptic.setOnCheckedChangeListener { _, v ->
            TvStore.setDevBool(prefs, MainActivity.PREF_TOUCHPAD_HAPTIC, v)
        }
        val switchSwipePadHaptic = findViewById<Switch>(R.id.switch_swipe_pad_haptic)
        switchSwipePadHaptic.isChecked = TvStore.devBool(prefs, MainActivity.PREF_SWIPE_PAD_HAPTIC, false)
        switchSwipePadHaptic.setOnCheckedChangeListener { _, v ->
            TvStore.setDevBool(prefs, MainActivity.PREF_SWIPE_PAD_HAPTIC, v)
        }
        val switchShowVolumeButtons = findViewById<Switch>(R.id.switch_show_volume_buttons)
        switchShowVolumeButtons.isChecked = TvStore.devBool(prefs, MainActivity.PREF_SHOW_VOLUME_BUTTONS, true)
        val switchVolumeSwipe = findViewById<Switch>(R.id.switch_volume_swipe)
        switchVolumeSwipe.isChecked = TvStore.devBool(prefs, MainActivity.PREF_VOLUME_SWIPE, true)
        switchVolumeSwipe.setOnCheckedChangeListener { _, v ->
            TvStore.setDevBool(prefs, MainActivity.PREF_VOLUME_SWIPE, v)
        }
        fun showVolumeSwipeRow(show: Boolean) {
            findViewById<View>(R.id.row_volume_swipe).visibility = if (show) View.VISIBLE else View.GONE
            syncCardDividers(findViewById(R.id.group_controls))
        }
        showVolumeSwipeRow(switchShowVolumeButtons.isChecked)
        switchShowVolumeButtons.setOnCheckedChangeListener { _, v ->
            TvStore.setDevBool(prefs, MainActivity.PREF_SHOW_VOLUME_BUTTONS, v)
            showVolumeSwipeRow(v)
        }
        val switchShowBrightnessSlider = findViewById<Switch>(R.id.switch_show_brightness_slider)
        switchShowBrightnessSlider.isChecked = TvStore.devBool(prefs, MainActivity.PREF_SHOW_BRIGHTNESS_SLIDER, true)
        val switchBrightnessSwipe = findViewById<Switch>(R.id.switch_brightness_swipe)
        switchBrightnessSwipe.isChecked = TvStore.devBool(prefs, MainActivity.PREF_BRIGHTNESS_SWIPE, true)
        switchBrightnessSwipe.setOnCheckedChangeListener { _, v ->
            TvStore.setDevBool(prefs, MainActivity.PREF_BRIGHTNESS_SWIPE, v)
        }
        // Brightness slider and swipe only exist on LG TV when the right pill isn't Channel.
        fun refreshBrightnessRows() {
            val isLgTv = TvStore.activeIsLgTv(prefs)
            val showSliderRow = isLgTv && !switchChannelPill.isChecked
            findViewById<View>(R.id.row_show_brightness_slider).visibility = if (showSliderRow) View.VISIBLE else View.GONE
            findViewById<View>(R.id.row_brightness_swipe).visibility =
                if (showSliderRow && switchShowBrightnessSlider.isChecked) View.VISIBLE else View.GONE
            syncCardDividers(findViewById(R.id.group_controls))
        }
        refreshBrightnessRows()
        switchShowBrightnessSlider.setOnCheckedChangeListener { _, v ->
            TvStore.setDevBool(prefs, MainActivity.PREF_SHOW_BRIGHTNESS_SLIDER, v)
            refreshBrightnessRows()
        }
        switchChannelPill.setOnCheckedChangeListener { _, v ->
            RightPill.set(prefs, if (v) RightPill.CHANNEL else RightPill.BRIGHTNESS)
            refreshBrightnessRows()
        }
        listOf(
            switchKeepScreenOn,
            switchChannelPill,
            switchFullscreenPad,
            switchTouchpadHaptic,
            switchSwipePadHaptic,
            switchShowVolumeButtons,
            switchVolumeSwipe,
            switchShowBrightnessSlider,
            switchBrightnessSwipe,
        ).forEach { makeRowToggle(it) }
        switchKeepScreenOn.setOnCheckedChangeListener { sw, v ->
            if (!v) { prefs.edit().putBoolean("keep_screen_on", false).apply(); return@setOnCheckedChangeListener }
            if (prefs.getBoolean("keep_screen_on", false)) return@setOnCheckedChangeListener
            // A static remote left on for hours is exactly what burns in an OLED phone
            showWarningSheet(
                chipText = "SCREEN STAYS ON",
                title = "Careful with OLED screens",
                body = "The remote will keep the screen awake for as long as it's open, even if you put the phone down. " +
                    "On an OLED phone that can burn the remote layout into the panel over time, and it drains the battery. " +
                    "Meant for a spare phone used as a dedicated remote.",
                buttonText = "Keep screen on",
                cancelClosesScreen = false,
                onAccept = { prefs.edit().putBoolean("keep_screen_on", true).apply() },
                onCancel = { sw.isChecked = false }
            )
        }
        tvShortcutsSummary  = findViewById(R.id.tv_shortcuts_summary)
        appsGrid            = findViewById(R.id.apps_grid)

        // Auto-save on every selection/reorder change
        adapter = AppGridAdapter(this, client) { chosen ->
            when {
                TvStore.activeIsAndroidTvFamily(prefs) -> shieldClient.saveShortcuts(chosen)
                TvStore.activeIsSamsung(prefs) -> samsungClient.saveShortcuts(chosen)
                TvStore.activeIsRoku(prefs) -> rokuClient.saveShortcuts(chosen)
                else -> client.saveShortcuts(chosen)
            }
            updateSummary(chosen)
            AppExecutors.io {
                chosen.forEach { app ->
                    if (!app.iconUrl.isNullOrEmpty() && client.loadCachedIcon(app.id) == null)
                        client.cacheIcon(app.id, app.iconUrl)
                }
            }
        }

        appsGrid.adapter = adapter
        appsGrid.layoutManager = GridLayoutManager(this, 4)
        (appsGrid.itemAnimator as? androidx.recyclerview.widget.SimpleItemAnimator)?.supportsChangeAnimations = false

        val touchHelper = ItemTouchHelper(object : ItemTouchHelper.SimpleCallback(
            ItemTouchHelper.UP or ItemTouchHelper.DOWN or ItemTouchHelper.LEFT or ItemTouchHelper.RIGHT, 0
        ) {
            override fun getMovementFlags(rv: RecyclerView, vh: RecyclerView.ViewHolder): Int {
                val pos = vh.bindingAdapterPosition
                val drag = if (pos >= 0 && adapter.isSelected(pos))
                    ItemTouchHelper.UP or ItemTouchHelper.DOWN or ItemTouchHelper.LEFT or ItemTouchHelper.RIGHT
                else 0
                return makeMovementFlags(drag, 0)
            }
            override fun onMove(rv: RecyclerView, from: RecyclerView.ViewHolder, to: RecyclerView.ViewHolder): Boolean {
                val f = from.bindingAdapterPosition
                val t = to.bindingAdapterPosition
                if (f < 0 || t < 0 || t >= adapter.selectedCount) return false
                adapter.moveItem(f, t)
                return true
            }
            override fun onSelectedChanged(vh: RecyclerView.ViewHolder?, actionState: Int) {
                super.onSelectedChanged(vh, actionState)
                if (actionState == ItemTouchHelper.ACTION_STATE_DRAG && vh != null) {
                    vh.itemView.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
                    vh.itemView.animate().scaleX(1.12f).scaleY(1.12f).alpha(0.85f).setDuration(120).start()
                    // The grid sits inside the settings scroll view, which otherwise steals the drag
                    appsGrid.parent.requestDisallowInterceptTouchEvent(true)
                }
            }
            override fun clearView(rv: RecyclerView, vh: RecyclerView.ViewHolder) {
                super.clearView(rv, vh)
                vh.itemView.animate().cancel()
                vh.itemView.scaleX = 1f; vh.itemView.scaleY = 1f; vh.itemView.alpha = 1f
                appsGrid.parent.requestDisallowInterceptTouchEvent(false)
                adapter.commitOrder()
            }
            override fun isLongPressDragEnabled() = false
            override fun onSwiped(vh: RecyclerView.ViewHolder, dir: Int) {}
        })
        touchHelper.attachToRecyclerView(appsGrid)
        adapter.onStartDrag = { vh -> touchHelper.startDrag(vh) }

        // Pre-populate grid with current shortcuts so user can reorder without loading all apps
        refreshDeviceSpecificUi()

        findViewById<TextView>(R.id.tv_app_status).text =
            "Version ${BuildConfig.VERSION_NAME} · free, open source, no ads"
        findViewById<TextView>(R.id.tv_current_version).text = "Installed: v${BuildConfig.VERSION_NAME}"
        findViewById<View>(R.id.row_check_updates).setOnClickListener {
            AppUpdater.checkInteractive(this, prefs)
        }
        findViewById<View>(R.id.row_release_notes).setOnClickListener {
            showReleaseNotesDialog("Release notes", ReleaseNotes.all, "Close", markLatest = true)
        }
        setupQuickAccessControls()

        findViewById<View>(R.id.row_backup_settings).setOnClickListener {
            SettingsBackupUi.showBackupSheet(this, prefs) { bytes, fileName ->
                pendingBackupBytes = bytes
                runCatching {
                    saveBackupLauncher.launch(SettingsBackupUi.createSaveDocumentIntent(fileName))
                }.onFailure {
                    pendingBackupBytes = null
                    Toast.makeText(this, "Could not open file picker", Toast.LENGTH_SHORT).show()
                }
            }
        }
        findViewById<View>(R.id.row_restore_settings).setOnClickListener {
            runCatching {
                restoreBackupLauncher.launch(SettingsBackupUi.createOpenDocumentIntent())
            }.onFailure {
                Toast.makeText(this, "Could not open file picker", Toast.LENGTH_SHORT).show()
            }
        }
        findViewById<View>(R.id.row_contact).setOnClickListener { ContactMail.open(this) }

        // Theme picker & per-device appearance settings
        refreshThemeLabel()
        refreshDeviceProfileSwitcher()
        refreshDeviceAppearanceRows()
        findViewById<View>(R.id.row_theme).setOnClickListener { openThemePicker() }
        findViewById<View>(R.id.row_device_theme_settings).setOnClickListener {
            openActiveDeviceThemePicker()
        }
        findViewById<View>(R.id.row_device_accent).setOnClickListener {
            openDeviceAccentDialog()
        }
        findViewById<View>(R.id.btn_edit_active_device).setOnClickListener {
            val activeId = TvStore.activeId(prefs) ?: return@setOnClickListener
            startActivity(
                android.content.Intent(this@SettingsActivity, TvDetailActivity::class.java)
                    .putExtra(TvDetailActivity.EXTRA_TV_ID, activeId)
            )
        }
        findViewById<Switch>(R.id.switch_accent_ok_button).apply {
            isChecked = ThemeManager.isAccentOkButtonEnabled(this@SettingsActivity)
            setOnCheckedChangeListener { _, checked ->
                val activeId = TvStore.activeId(prefs) ?: return@setOnCheckedChangeListener
                TvStore.updateAccentOkButton(prefs, activeId, checked)
            }
        }

        // Load full app list from TV or NVIDIA Shield (without requiring Network Debugging)
        val loadAppsSpinner = findViewById<ProgressBar>(R.id.load_apps_spinner)
        val btnLoadApps = findViewById<Button>(R.id.btn_load_apps)
        findViewById<View>(R.id.row_add_shield_app).setOnClickListener {
            showAddManualShieldAppDialog()
        }
        refreshShortcutStyleLabel()
        findViewById<View>(R.id.row_shortcut_style).setOnClickListener {
            val active = TvStore.active(prefs) ?: return@setOnClickListener
            val currentStyle = MainActivity.getShortcutStyle(prefs)
            showPickerSheet(
                title = "${active.name} Shortcut Style",
                items = listOf(
                    Triple(MainActivity.STYLE_ICONS, "Compact icons (saves space)", currentStyle == MainActivity.STYLE_ICONS),
                    Triple(MainActivity.STYLE_BUTTONS, "Large buttons", currentStyle == MainActivity.STYLE_BUTTONS),
                )
            ) { choice ->
                TvStore.updateShortcutStyle(prefs, active.id, choice)
                refreshShortcutStyleLabel()
            }
        }

        fun downloadMissingIcons(apps: List<WebOsClient.TvApp>) {
            val pool = java.util.concurrent.Executors.newFixedThreadPool(8)
            apps.forEach { app ->
                val url = app.iconUrl
                if (url.isNullOrEmpty()) return@forEach
                if (client.loadCachedIcon(app.id) != null) return@forEach
                pool.submit {
                    client.cacheIcon(app.id, url)
                    runOnUiThread { adapter.refreshItem(app.id) }
                }
            }
            pool.shutdown()
        }

        btnLoadApps.setOnClickListener { loadBtn ->
            if (TvStore.activeIsAndroidTvFamily(prefs)) {
                val isGenericAndroidTv = TvStore.activeIsAndroidTv(prefs)
                if (!isGenericAndroidTv && !shieldClient.isServicePaired()) {
                    showShieldServicePairDialog(
                        shieldMouseClient = shieldMouseClient,
                        ip = shieldClient.deviceIp,
                        existingDialog = shieldPairDialog,
                        onDialogShown = { shieldPairDialog = it },
                        onPaired = { btnLoadApps.performClick() },
                    )
                    return@setOnClickListener
                }
                loadAppsSpinner.visibility = View.VISIBLE
                loadBtn.isEnabled = false
                AppExecutors.io {
                    val apps = shieldClient.listApps()
                    runOnUiThread {
                        loadAppsSpinner.visibility = View.GONE
                        loadBtn.isEnabled = true
                        if (apps.isEmpty()) {
                            Toast.makeText(
                                this,
                                if (isGenericAndroidTv) "No Android TV apps available"
                                else "No installed Shield apps found — check connection",
                                Toast.LENGTH_SHORT,
                            ).show()
                            return@runOnUiThread
                        }
                        val saved = shieldClient.loadShortcuts()
                        val current = if (isGenericAndroidTv) {
                            adapter.selectedApps.ifEmpty { saved }
                        } else {
                            val installedIds = apps.map { it.id }.toSet()
                            val filtered = adapter.selectedApps.ifEmpty { saved }.filter { it.id in installedIds }
                            if (saved.any { it.id !in installedIds }) {
                                shieldClient.saveShortcuts(filtered)
                            }
                            filtered
                        }
                        adapter.setApps(apps, current)
                        appsGrid.visibility = View.VISIBLE
                        updateSummary(adapter.selectedApps)
                        downloadMissingIcons(apps)
                    }
                }
                return@setOnClickListener
            }
            if (TvStore.activeIsSamsung(prefs)) {
                loadAppsSpinner.visibility = View.VISIBLE
                loadBtn.isEnabled = false
                AppExecutors.io {
                    val apps = samsungClient.fetchInstalledApps()
                    runOnUiThread {
                        loadAppsSpinner.visibility = View.GONE
                        loadBtn.isEnabled = true
                        if (apps.isEmpty()) {
                            Toast.makeText(this, "No apps returned by Samsung TV", Toast.LENGTH_SHORT).show()
                            return@runOnUiThread
                        }
                        adapter.setApps(apps, adapter.selectedApps.ifEmpty { samsungClient.loadShortcuts() })
                        appsGrid.visibility = View.VISIBLE
                        updateSummary(adapter.selectedApps)
                    }
                }
                return@setOnClickListener
            }
            if (TvStore.activeIsRoku(prefs)) {
                loadAppsSpinner.visibility = View.VISIBLE
                loadBtn.isEnabled = false
                AppExecutors.io {
                    val (apps, error) = rokuClient.listApps()
                    runOnUiThread {
                        loadAppsSpinner.visibility = View.GONE
                        loadBtn.isEnabled = true
                        if (error != null) {
                            Toast.makeText(this, error, Toast.LENGTH_LONG).show()
                            return@runOnUiThread
                        }
                        if (apps.isEmpty()) {
                            Toast.makeText(this, "No apps returned by Roku", Toast.LENGTH_SHORT).show()
                            return@runOnUiThread
                        }
                        adapter.setApps(apps, adapter.selectedApps.ifEmpty { rokuClient.loadShortcuts() })
                        appsGrid.visibility = View.VISIBLE
                        updateSummary(adapter.selectedApps)
                        downloadMissingIcons(apps)
                    }
                }
                return@setOnClickListener
            }
            loadAppsSpinner.visibility = View.VISIBLE
            loadBtn.isEnabled = false
            AppExecutors.io {
                val (apps, error) = client.listApps()
                runOnUiThread {
                    loadAppsSpinner.visibility = View.GONE
                    loadBtn.isEnabled = true
                    if (error != null) {
                        Toast.makeText(this, error, Toast.LENGTH_LONG).show()
                        return@runOnUiThread
                    }
                    if (apps.isEmpty()) {
                        Toast.makeText(this, "No apps returned by TV", Toast.LENGTH_SHORT).show()
                        return@runOnUiThread
                    }
                    adapter.setApps(apps, adapter.selectedApps.ifEmpty { client.loadShortcuts() })
                    appsGrid.visibility = View.VISIBLE
                    downloadMissingIcons(apps)
                }
            }
        }
    }

    private fun refreshShortcutStyleLabel() {
        findViewById<TextView>(R.id.tv_shortcut_style).text = when (MainActivity.getShortcutStyle(prefs)) {
            MainActivity.STYLE_BUTTONS -> "Large buttons"
            else -> "Compact icons"
        }
    }

    private fun showAddManualShieldAppDialog() {
        val theme = ThemeManager.getActiveTheme(this)
        val d = resources.displayMetrics.density
        val wrap = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding((20 * d).toInt(), (10 * d).toInt(), (20 * d).toInt(), 0)
        }
        fun styledField(hintText: String) = android.widget.EditText(this).apply {
            hint = hintText
            setSingleLine()
            setTextColor(theme.primaryText)
            setHintTextColor(ColorUtil.withAlpha(theme.secondaryText, 0x78))
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(theme.windowBg); cornerRadius = 10 * d
                setStroke((1f * d).toInt(), theme.btnGhostBorder)
            }
            setPadding((12 * d).toInt(), (10 * d).toInt(), (12 * d).toInt(), (10 * d).toInt())
        }
        val isGenericAndroidTv = TvStore.activeIsAndroidTv(prefs)
        val nameField = styledField("App name (optional if package is on Play Store)")
        val pkgField = styledField(
            if (isGenericAndroidTv) "App URL/link or package (e.g. plex:// or https://...)"
            else "Package or link (e.g. com.plexapp.android)"
        )
        wrap.addView(pkgField)
        wrap.addView(nameField, android.widget.LinearLayout.LayoutParams(
            android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
            android.widget.LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = (10 * d).toInt() })

        val dialog = androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle(if (isGenericAndroidTv) "Add Android TV App" else "Add Shield App")
            .setView(wrap)
            .setPositiveButton("Add") { _, _ ->
                val rawName = nameField.text.toString().trim()
                val pkg = pkgField.text.toString().trim()
                if (pkg.isEmpty()) return@setPositiveButton
                AppExecutors.io {
                    val meta = PlayStoreMetadata.fetch(pkg)
                    val title = rawName.ifEmpty {
                        meta?.title ?: ShieldAdbClient.KNOWN_APPS[pkg]?.first ?: ShieldAdbClient.fallbackTitle(pkg)
                    }
                    val newApp = WebOsClient.TvApp(pkg, title, meta?.iconUrl)
                    newApp.iconUrl?.let { client.cacheIcon(newApp.id, it) }
                    runOnUiThread {
                        val current = adapter.selectedApps.ifEmpty { shieldClient.loadShortcuts() }.toMutableList()
                        if (current.none { it.id == newApp.id }) {
                            current.add(newApp)
                            shieldClient.saveShortcuts(current)
                            adapter.setApps(current, current)
                            appsGrid.visibility = View.VISIBLE
                            updateSummary(current)
                        }
                    }
                }
            }
            .setNegativeButton("Cancel", null)
            .create()
        dialog.window?.setBackgroundDrawable(android.graphics.drawable.GradientDrawable().apply {
            setColor(theme.surfaceBg); cornerRadius = 16 * d
        })
        dialog.show()
        dialog.findViewById<TextView>(androidx.appcompat.R.id.alertTitle)?.setTextColor(theme.primaryText)
        dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE)?.setTextColor(theme.btnAccentBg)
        dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_NEGATIVE)?.setTextColor(theme.secondaryText)
    }

    private fun refreshDeviceSpecificUi() {
        val activeId = TvStore.activeId(prefs)
        val activeDev = TvStore.active(prefs)
        val hasDevice = activeDev != null
        findViewById<View>(R.id.zone_device_settings).visibility = if (hasDevice) View.VISIBLE else View.GONE
        if (!hasDevice) return

        val isShield = TvStore.activeIsShield(prefs)
        val isAndroidTv = TvStore.activeIsAndroidTv(prefs)
        val isAndroidTvFamily = TvStore.activeIsAndroidTvFamily(prefs)
        val isSamsung = TvStore.activeIsSamsung(prefs)
        val isRoku = TvStore.activeIsRoku(prefs)
        val isPc = TvStore.activeIsPc(prefs)
        val isSmartHome = TvStore.activeIsSmartHome(prefs)
        val isLgTv = TvStore.activeIsLgTv(prefs)

        val devPrefix = activeDev.name.uppercase()
        findViewById<TextView>(R.id.tv_section_device_appearance).text = "$devPrefix · APPEARANCE"
        findViewById<TextView>(R.id.tv_section_controls).text = "$devPrefix · CONTROLS"
        findViewById<TextView>(R.id.tv_section_smart_home).text = "$devPrefix · SMART LIGHTS"
        findViewById<TextView>(R.id.tv_section_pc_features).text = "$devPrefix · TV HDMI LINK"
        findViewById<TextView>(R.id.tv_section_pc_experimental).text = "$devPrefix · EXPERIMENTAL"
        findViewById<TextView>(R.id.tv_section_shortcuts).text =
            if (isPc) "$devPrefix · PC KEYBOARD SHORTCUTS" else "$devPrefix · APP SHORTCUTS"

        val caps = DeviceCapabilities.forDevice(activeDev)
        val isPcCouch = isPc && PcExperimental.isCouchMode(prefs, activeDev.id)
        // Hide device-irrelevant Controls & Shortcuts rows so Settings stays clean for the active device
        val lgOnlyVis = if (isLgTv) View.VISIBLE else View.GONE
        val tvOrShieldVis = if ((isPc && !isPcCouch) || isSmartHome) View.GONE else View.VISIBLE
        val hasTouchpadVis = if (isPcCouch || (!isPc && caps.supportsPointerTouchpad)) View.VISIBLE else View.GONE
        val swipePadVis = if (caps.supportsSwipePad) View.VISIBLE else View.GONE
        val smartHomeVis = if (isSmartHome) View.VISIBLE else View.GONE
        val pcVis = if (isPc) View.VISIBLE else View.GONE
        val shortcutsSectionVis = if (isSmartHome) View.GONE else View.VISIBLE
        findViewById<View>(R.id.tv_section_controls).visibility = tvOrShieldVis
        findViewById<View>(R.id.group_controls).visibility = tvOrShieldVis
        findViewById<View>(R.id.tv_section_smart_home).visibility = smartHomeVis
        findViewById<View>(R.id.group_smart_home).visibility = smartHomeVis
        findViewById<View>(R.id.tv_section_pc_features).visibility = pcVis
        findViewById<View>(R.id.group_pc_features).visibility = pcVis
        findViewById<View>(R.id.tv_section_pc_experimental).visibility = pcVis
        findViewById<View>(R.id.group_pc_experimental).visibility = pcVis
        findViewById<View>(R.id.tv_section_shortcuts).visibility = shortcutsSectionVis
        findViewById<View>(R.id.group_shortcuts).visibility = shortcutsSectionVis
        findViewById<View>(R.id.row_channel_pill).visibility = lgOnlyVis
        findViewById<View>(R.id.row_wake_action).visibility = lgOnlyVis

        val isBrightnessMode = isLgTv && RightPill.get(prefs) != RightPill.CHANNEL
        val showBrightness = TvStore.devBool(prefs, MainActivity.PREF_SHOW_BRIGHTNESS_SLIDER, true)
        val showVolume = TvStore.devBool(prefs, MainActivity.PREF_SHOW_VOLUME_BUTTONS, true)
        val defaultNavPad = QuickAccessPrefs.getInAppPreferredPadMode(prefs, activeDev)

        findViewById<Switch>(R.id.switch_channel_pill).isChecked = RightPill.get(prefs) == RightPill.CHANNEL
        findViewById<TextView>(R.id.tv_default_nav_pad_value).text =
            QuickAccessPrefs.padModeFullLabel(defaultNavPad, caps)
        findViewById<Switch>(R.id.switch_fullscreen_touchpad).isChecked =
            TvStore.devBool(prefs, MainActivity.PREF_FULLSCREEN_TOUCHPAD, false)
        findViewById<Switch>(R.id.switch_touchpad_haptic).isChecked =
            TvStore.devBool(prefs, MainActivity.PREF_TOUCHPAD_HAPTIC, false)
        findViewById<Switch>(R.id.switch_swipe_pad_haptic).isChecked =
            TvStore.devBool(prefs, MainActivity.PREF_SWIPE_PAD_HAPTIC, false)
        findViewById<Switch>(R.id.switch_show_volume_buttons).isChecked = showVolume
        findViewById<Switch>(R.id.switch_volume_swipe).isChecked =
            TvStore.devBool(prefs, MainActivity.PREF_VOLUME_SWIPE, true)
        findViewById<Switch>(R.id.switch_show_brightness_slider).isChecked = showBrightness
        findViewById<Switch>(R.id.switch_brightness_swipe).isChecked =
            TvStore.devBool(prefs, MainActivity.PREF_BRIGHTNESS_SWIPE, true)
        refreshWakeActionLabel()

        val showBrightnessVis = if (isBrightnessMode) View.VISIBLE else View.GONE
        findViewById<View>(R.id.row_show_brightness_slider).visibility = showBrightnessVis
        val brightnessSwipeVis = if (isBrightnessMode && showBrightness) View.VISIBLE else View.GONE
        findViewById<View>(R.id.row_brightness_swipe).visibility = brightnessSwipeVis

        findViewById<View>(R.id.row_pad_instead_of_dpad).visibility = swipePadVis
        findViewById<View>(R.id.row_fullscreen_touchpad).visibility =
            if (hasTouchpadVis == View.VISIBLE && defaultNavPad == QuickAccessPrefs.PadStartMode.DPAD) View.VISIBLE else View.GONE
        findViewById<View>(R.id.row_touchpad_haptic).visibility = hasTouchpadVis
        findViewById<View>(R.id.row_swipe_pad_haptic).visibility = swipePadVis
        findViewById<View>(R.id.row_show_volume_buttons).visibility = tvOrShieldVis
        val volSwipeVis = if (tvOrShieldVis == View.VISIBLE && showVolume) View.VISIBLE else View.GONE
        findViewById<View>(R.id.row_volume_swipe).visibility = volSwipeVis
        syncCardDividers(findViewById(R.id.group_controls))

        findViewById<View>(R.id.row_accent_ok_button).visibility = tvOrShieldVis
        findViewById<View>(R.id.divider_accent_ok_button).visibility = tvOrShieldVis
        findViewById<Switch>(R.id.switch_accent_ok_button).isChecked = activeDev.accentOkButton

        if (isSmartHome) {
            val profileId = activeDev.id
            fun refreshSmartCounts() {
                val nLights = SmartHomeStore.loadDevices(prefs, profileId).size
                val nGroups = SmartHomeStore.loadGroups(prefs, profileId).size
                val nPresets = SmartHomeStore.loadScenes(prefs, profileId).size
                findViewById<TextView>(R.id.tv_smart_lights_count).text =
                    "$nLights ${if (nLights == 1) "light" else "lights"}"
                findViewById<TextView>(R.id.tv_smart_groups_count).text =
                    "$nGroups ${if (nGroups == 1) "group" else "groups"}"
                findViewById<TextView>(R.id.tv_smart_presets_count).text =
                    "$nPresets ${if (nPresets == 1) "preset" else "presets"}"
                val drivers = SmartDriverRegistry.all().joinToString(", ") { it.displayName }
                findViewById<TextView>(R.id.tv_smart_drivers_summary).text =
                    "Supported protocols: $drivers. Built on an extensible local driver architecture for future smart-home devices."
            }
            refreshSmartCounts()
            findViewById<View>(R.id.row_smart_scan).setOnClickListener {
                SmartHomeUi.showScanAndAddDialog(this, prefs, profileId) { refreshSmartCounts() }
            }
            findViewById<View>(R.id.row_smart_new_group).setOnClickListener {
                SmartHomeUi.showGroupEditorDialog(this, prefs, profileId, existing = null) { refreshSmartCounts() }
            }
            findViewById<View>(R.id.row_smart_presets).setOnClickListener {
                SmartHomeUi.showManagePresetsDialog(this, prefs, profileId) { refreshSmartCounts() }
            }
            lastLoadedDeviceId = activeId
            return
        }

        findViewById<View>(R.id.row_load_apps).visibility = if (isPc) View.GONE else View.VISIBLE
        findViewById<View>(R.id.divider_load_apps).visibility = if (isPc) View.GONE else View.VISIBLE
        findViewById<View>(R.id.row_shortcut_style).visibility = if (isPc) View.GONE else View.VISIBLE
        findViewById<View>(R.id.divider_shortcut_style).visibility = if (isPc) View.GONE else View.VISIBLE
        findViewById<View>(R.id.divider_organize_pc_shortcuts).visibility = if (isPc) View.VISIBLE else View.GONE
        findViewById<View>(R.id.row_organize_pc_shortcuts).visibility = if (isPc) View.VISIBLE else View.GONE
        findViewById<View>(R.id.divider_pc_shortcut_size).visibility = if (isPc) View.VISIBLE else View.GONE
        findViewById<View>(R.id.row_pc_shortcut_size).visibility = if (isPc) View.VISIBLE else View.GONE
        findViewById<View>(R.id.divider_reset_pc_defaults).visibility = if (isPc) View.VISIBLE else View.GONE
        findViewById<View>(R.id.row_reset_pc_defaults).visibility = if (isPc) View.VISIBLE else View.GONE

        if (isPc) {
            val pcId = activeDev.id
            val isWifiPc = TvStore.isWifiPc(activeDev)
            val wifiPc = WifiPcClient.getInstance(this)
            if (isWifiPc && !wifiPc.isConnected()) {
                wifiPc.connect(activeDev.ip, activeDev.clientKey, activeDev.name)
            }

            // Graduated PC features: PC Apps & Steam Games (launched via dedicated Hub row) + TV HDMI Link
            fun refreshPcFeaturesCard() {
                // Keep row_pc_apps_picker hidden inside TV HDMI Link since App Shortcuts has its own Hub row
                findViewById<View>(R.id.row_pc_apps_picker).visibility = View.GONE
                if (isWifiPc) {
                    val pinnedCount = wifiPc.loadShortcuts().size
                    findViewById<TextView>(R.id.tv_pc_apps_count).text = "$pinnedCount/8 pinned"
                    findViewById<View>(R.id.row_pc_apps_picker).setOnClickListener {
                        PcExperimental.showPcAppPickerDialog(this, wifiPc) {
                            refreshPcFeaturesCard()
                            hubController.refreshSummaries()
                            WidgetRenderer.refreshAll(this)
                        }
                    }
                }

                val linkedTvId = PcExperimental.getLinkedTvId(prefs, pcId)
                val linkableTvs = PcExperimental.linkableTvs(prefs)
                val linkedTv = linkableTvs.firstOrNull { it.id == linkedTvId }
                findViewById<TextView>(R.id.tv_pc_linked_tv_value).text = linkedTv?.name ?: "None"
                findViewById<View>(R.id.row_pc_linked_tv).setOnClickListener {
                    val items = listOf(Triple("", "None", linkedTv == null)) +
                        linkableTvs.map { Triple(it.id, it.name, it.id == linkedTv?.id) }
                    showPickerSheet("Linked TV for ${activeDev.name}", items) { chosenId ->
                        PcExperimental.setLinkedTvId(prefs, pcId, chosenId.ifBlank { null })
                        MainActivity.resetAutoHdmiTracker()
                        refreshPcFeaturesCard()
                    }
                }

                val hasLinked = linkedTv != null
                findViewById<View>(R.id.row_pc_linked_hdmi).visibility = if (hasLinked) View.VISIBLE else View.GONE
                findViewById<View>(R.id.row_pc_auto_hdmi).visibility = if (hasLinked) View.VISIBLE else View.GONE
                if (hasLinked) {
                    val currentHdmi = PcExperimental.getLinkedHdmiInput(prefs, pcId)
                    val choices = PcExperimental.inputChoicesForTv(this, linkedTv)
                    val currentLabel = choices.firstOrNull { it.first == currentHdmi }?.second
                        ?: PcExperimental.hdmiLabel(currentHdmi)
                    findViewById<TextView>(R.id.tv_pc_linked_hdmi_value).text = currentLabel
                    findViewById<View>(R.id.row_pc_linked_hdmi).setOnClickListener {
                        val items = choices.map { Triple(it.first, it.second, it.first == currentHdmi) }
                        showPickerSheet("HDMI Input on ${linkedTv!!.name}", items) { chosenHdmi ->
                            PcExperimental.setLinkedHdmiInput(prefs, pcId, chosenHdmi)
                            MainActivity.resetAutoHdmiTracker()
                            refreshPcFeaturesCard()
                        }
                    }

                    val autoSwitch = findViewById<Switch>(R.id.switch_pc_auto_hdmi)
                    autoSwitch.setOnCheckedChangeListener(null)
                    autoSwitch.isChecked = PcExperimental.isAutoSwitchHdmi(prefs, pcId)
                    autoSwitch.setOnCheckedChangeListener { _, checked ->
                        PcExperimental.setAutoSwitchHdmi(prefs, pcId, checked)
                        if (checked) MainActivity.resetAutoHdmiTracker()
                    }
                }
                syncCardDividers(findViewById(R.id.group_pc_features))
            }
            refreshPcFeaturesCard()

            // Remaining experimental feature: Shield-style Couch Remote layout
            fun refreshPcExperimentalCard() {
                val expEnabled = PcExperimental.isExperimentalEnabled(prefs, pcId)
                val expSwitch = findViewById<Switch>(R.id.switch_pc_experimental_enable)
                expSwitch.setOnCheckedChangeListener(null)
                expSwitch.isChecked = expEnabled
                expSwitch.setOnCheckedChangeListener { _, checked ->
                    PcExperimental.setExperimentalEnabled(prefs, pcId, checked)
                    refreshDeviceSpecificUi()
                }

                findViewById<View>(R.id.row_pc_couch_mode).visibility = if (expEnabled) View.VISIBLE else View.GONE
                if (expEnabled) {
                    val couchSwitch = findViewById<Switch>(R.id.switch_pc_couch_mode)
                    couchSwitch.setOnCheckedChangeListener(null)
                    couchSwitch.isChecked = PcExperimental.isCouchMode(prefs, pcId)
                    couchSwitch.setOnCheckedChangeListener { _, checked ->
                        PcExperimental.setCouchMode(prefs, pcId, checked)
                        refreshDeviceSpecificUi()
                    }
                }
                syncCardDividers(findViewById(R.id.group_pc_experimental))
            }
            refreshPcExperimentalCard()

            findViewById<View>(R.id.row_shortcut_style).visibility = if (isPcCouch) View.VISIBLE else View.GONE
            findViewById<View>(R.id.divider_shortcut_style).visibility = if (isPcCouch) View.VISIBLE else View.GONE
            if (isPcCouch) refreshShortcutStyleLabel()

            findViewById<View>(R.id.divider_add_shield_app).visibility = View.GONE
            findViewById<View>(R.id.row_add_shield_app).visibility = View.GONE
            appsGrid.visibility = View.GONE
            syncCardDividers(findViewById(R.id.group_shortcuts))
            findViewById<View>(R.id.row_organize_pc_shortcuts).setOnClickListener {
                showPcOrganizeShortcutsSheet(prefs) {
                    refreshSettingsPcShortcuts()
                    hubController.refreshSummaries()
                }
            }
            findViewById<TextView>(R.id.tv_pc_shortcut_size).text = PcShortcutStore.getButtonSize(prefs).label
            findViewById<View>(R.id.row_pc_shortcut_size).setOnClickListener {
                val current = PcShortcutStore.getButtonSize(prefs)
                val items = PcShortcutStore.ButtonSize.entries.map {
                    Triple(it.key, it.label, it == current)
                }
                showPickerSheet("Shortcut Button Size", items) { key ->
                    val chosen = PcShortcutStore.ButtonSize.fromKey(key)
                    PcShortcutStore.setButtonSize(prefs, chosen)
                    findViewById<TextView>(R.id.tv_pc_shortcut_size).text = chosen.label
                    refreshSettingsPcShortcuts()
                }
            }
            findViewById<View>(R.id.row_reset_pc_defaults).setOnClickListener {
                AlertDialog.Builder(this)
                    .setTitle("Reset Default Categories?")
                    .setMessage(
                        "Restore the default Top Bar, Media, Miscellaneous, Display, and Power categories " +
                            "(their original shortcuts, order, and visibility)?\n\n" +
                            "Your custom categories will be kept."
                    )
                    .setPositiveButton("Reset") { _, _ ->
                        PcShortcutStore.resetDefaultCategories(prefs)
                        refreshSettingsPcShortcuts()
                        Toast.makeText(this, "Default categories reset", Toast.LENGTH_SHORT).show()
                    }
                    .setNegativeButton("Cancel", null)
                    .show()
            }
            refreshSettingsPcShortcuts()
            lastLoadedDeviceId = activeId
            return
        }

        findViewById<Button>(R.id.btn_load_apps).text = when {
            isShield -> "Load Apps from Shield"
            isAndroidTv -> "Browse Android TV Apps"
            else -> "Load Apps from TV"
        }
        val manualVis = if (isAndroidTvFamily) View.VISIBLE else View.GONE
        findViewById<View>(R.id.divider_add_shield_app).visibility = manualVis
        findViewById<View>(R.id.row_add_shield_app).visibility = manualVis
        refreshShortcutStyleLabel()
        if (activeId == lastLoadedDeviceId) return
        lastLoadedDeviceId = activeId

        val current = when {
            isAndroidTvFamily -> {
                val saved = shieldClient.loadShortcuts()
                ShieldAdbClient.seedAppColors(prefs, saved)
                saved
            }
            isSamsung -> samsungClient.loadShortcuts()
            isRoku -> rokuClient.loadShortcuts()
            else -> client.loadShortcuts()
        }
        if (current.isNotEmpty()) {
            adapter.setApps(current, current)
            appsGrid.visibility = View.VISIBLE
            updateSummary(current)
            if (isAndroidTvFamily) {
                AppExecutors.io {
                    val enriched = shieldClient.enrichWithPlayStore(current)
                    val changed = enriched != current
                    if (changed) shieldClient.saveShortcuts(enriched)
                    enriched.forEach { app ->
                        val url = app.iconUrl
                        if (!url.isNullOrEmpty() && client.loadCachedIcon(app.id) == null) {
                            client.cacheIcon(app.id, url)
                        }
                    }
                    runOnUiThread {
                        if (!isFinishing && activeId == TvStore.activeId(prefs)) {
                            if (changed) {
                                adapter.setApps(enriched, enriched)
                                updateSummary(enriched)
                            } else {
                                enriched.forEach { adapter.refreshItem(it.id) }
                            }
                        }
                    }
                }
            }
        } else {
            adapter.setApps(emptyList(), emptyList())
            appsGrid.visibility = View.GONE
            tvShortcutsSummary.text = when {
                isShield -> "No shortcuts configured — load apps from Shield to pick some"
                isAndroidTv -> "No shortcuts configured — browse Android TV apps to pick some"
                isRoku -> "No shortcuts configured — load channels from Roku to pick some"
                else -> "No shortcuts configured — load apps from TV to pick some"
            }
        }
    }

    private fun refreshSettingsPcShortcuts() {
        val topBarKey = PcShortcutStore.Category.CUSTOM.key
        val topBarShown = PcShortcutStore.isCategoryVisible(prefs, topBarKey)
        val items = PcShortcutStore.list(prefs)
        val topCount = items.count { it.categoryKey == topBarKey }
        val moreCount = items.size - topCount
        val visibleMoreCats = PcShortcutStore.visibleMoreCategories(prefs).size
        val catWord = if (visibleMoreCats == 1) "category" else "categories"

        tvShortcutsSummary.text = if (topBarShown) {
            "$topCount on Top Bar · $moreCount in More ($visibleMoreCats $catWord)"
        } else {
            "Top Bar in More · ${items.size} shortcuts ($visibleMoreCats $catWord)"
        }
        findViewById<TextView>(R.id.tv_pc_shortcut_size).text = PcShortcutStore.getButtonSize(prefs).label
    }

    private var appliedVisualSig = ""

    internal fun syncCardDividers(card: android.view.ViewGroup) {
        val children = (0 until card.childCount).map { card.getChildAt(it) }
        var seenVisibleRow = false
        for (i in children.indices) {
            val v = children[i]
            if (v.tag == "divider") {
                val hasRowAfter = children.subList(i + 1, children.size)
                    .any { it.tag != "divider" && it.visibility == View.VISIBLE }
                v.visibility = if (seenVisibleRow && hasRowAfter) View.VISIBLE else View.GONE
            } else if (v.visibility == View.VISIBLE) {
                seenVisibleRow = true
            }
        }
    }

    private fun refreshThemeLabel() {
        val themes = ThemeManager.listThemes(this)
        val globalId = ThemeManager.getGlobalThemeId(this)
        findViewById<TextView>(R.id.tv_current_theme).text =
            themes.firstOrNull { it.id == globalId }?.name ?: "Dark"
    }

    private fun refreshDeviceProfileSwitcher() {
        val devices = TvStore.list(prefs)
        val scroll = findViewById<View>(R.id.settings_device_switcher_scroll) ?: return
        val strip = findViewById<android.widget.LinearLayout>(R.id.settings_device_switcher) ?: return
        val active = TvStore.active(prefs)
        if (active == null || devices.size <= 1) {
            scroll.visibility = View.GONE
            return
        }
        scroll.visibility = View.VISIBLE
        strip.removeAllViews()
        val theme = ThemeManager.getActiveTheme(this)
        val d = resources.displayMetrics.density
        fun dp(v: Float) = (v * d).toInt()
        devices.forEachIndexed { idx, dev ->
            val selected = dev.id == active.id
            val isWifiPc = TvStore.isWifiPc(dev)
            val isBtPc = TvStore.isBtPc(dev)
            val isSmartHome = TvStore.isSmartHome(dev)
            val devAccent = TvStore.effectiveAccent(dev)
            val selectedFg = if (devAccent != null) ColorUtil.contrastText(devAccent) else theme.btnAccentText
            val pill = android.widget.LinearLayout(this).apply {
                orientation = android.widget.LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
                setPadding(dp(11f), dp(7f), dp(12f), dp(7f))
                isClickable = !selected
                isFocusable = !selected
                background = GradientDrawable().apply {
                    cornerRadius = 15f * d
                    setColor(
                        when {
                            selected && devAccent != null -> devAccent
                            selected -> theme.btnAccentBg
                            else -> theme.surfaceBg
                        }
                    )
                    if (!selected) setStroke(dp(1f), theme.btnGhostBorder)
                }
                layoutParams = android.widget.LinearLayout.LayoutParams(
                    android.widget.LinearLayout.LayoutParams.WRAP_CONTENT,
                    android.widget.LinearLayout.LayoutParams.WRAP_CONTENT,
                ).also { if (idx > 0) it.marginStart = dp(8f) }
            }
            when {
                isSmartHome -> {
                    val iconTint = when {
                        selected -> selectedFg
                        devAccent != null -> devAccent
                        else -> 0xFFF59E0B.toInt()
                    }
                    pill.addView(android.widget.ImageView(this).apply {
                        setImageResource(R.drawable.ic_lightbulb)
                        imageTintList = ColorStateList.valueOf(iconTint)
                        layoutParams = android.widget.LinearLayout.LayoutParams(dp(13f), dp(13f)).also {
                            it.marginEnd = dp(5f)
                        }
                    })
                }
                isWifiPc || isBtPc -> {
                    val iconRes = if (isWifiPc) R.drawable.ic_transport_wifi else R.drawable.ic_transport_bluetooth
                    val iconTint = when {
                        selected -> selectedFg
                        devAccent != null -> devAccent
                        isWifiPc -> 0xFF34C759.toInt()
                        else -> 0xFF5AC8FA.toInt()
                    }
                    pill.addView(android.widget.ImageView(this).apply {
                        setImageResource(iconRes)
                        imageTintList = ColorStateList.valueOf(iconTint)
                        layoutParams = android.widget.LinearLayout.LayoutParams(dp(13f), dp(13f)).also {
                            it.marginEnd = dp(5f)
                        }
                    })
                }
                !selected && devAccent != null -> {
                    pill.addView(View(this).apply {
                        background = GradientDrawable().apply {
                            shape = GradientDrawable.OVAL
                            setColor(devAccent)
                        }
                        layoutParams = android.widget.LinearLayout.LayoutParams(dp(8f), dp(8f)).also {
                            it.marginEnd = dp(6f)
                        }
                    })
                }
            }
            pill.addView(TextView(this).apply {
                text = dev.name
                textSize = 13f
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                setTypeface(null, if (selected) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
                setTextColor(if (selected) selectedFg else theme.secondaryText)
            })
            if (!selected) {
                pill.setOnClickListener {
                    TvStore.switchTo(prefs, dev.id)
                    QuickAccessPrefs.notifyActiveDeviceChanged(this, prefs)
                    refreshSettingsInPlace()
                }
            }
            strip.addView(pill)
        }
    }

    private fun refreshDeviceAppearanceRows() {
        val active = TvStore.active(prefs) ?: return
        val themes = ThemeManager.listThemes(this)
        val globalId = ThemeManager.getGlobalThemeId(this)
        val globalName = themes.firstOrNull { it.id == globalId }?.name ?: "Dark"
        val overrideName = active.themeId?.let { id -> themes.firstOrNull { it.id == id }?.name }
        findViewById<TextView>(R.id.tv_device_theme_settings_value)?.text =
            overrideName ?: "Follow app ($globalName)"

        val dot = findViewById<View>(R.id.view_device_accent_dot) ?: return
        val label = findViewById<TextView>(R.id.tv_device_accent_summary) ?: return
        val activeAccent = TvStore.effectiveAccent(active)
        if (activeAccent != null) {
            dot.visibility = View.VISIBLE
            dot.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(activeAccent)
            }
            label.text = TvStore.ACCENT_SWATCHES.firstOrNull { it.second == activeAccent }?.first
                ?: ColorUtil.toHex(activeAccent)
        } else {
            dot.visibility = View.GONE
            label.text = "Off"
        }
    }

    private fun openActiveDeviceThemePicker() {
        val active = TvStore.active(prefs) ?: return
        val themes = ThemeManager.listThemes(this)
        val globalId = ThemeManager.getGlobalThemeId(this)
        val globalName = themes.firstOrNull { it.id == globalId }?.name ?: "Dark"
        val items = buildList {
            add(Triple("__follow", "Follow app theme ($globalName)", active.themeId.isNullOrBlank()))
            themes.forEach { t -> add(Triple(t.id, t.name, t.id == active.themeId)) }
        }
        showPickerSheet("${active.name} Theme", items) { picked ->
            val newThemeId = if (picked == "__follow") null else picked
            TvStore.updateAppearance(prefs, active.id, active.accentColor, newThemeId)
            refreshSettingsInPlace()
        }
    }

    private fun refreshDeviceAccentSummary() {
        refreshDeviceAppearanceRows()
        refreshDeviceProfileSwitcher()
    }

    private fun openDeviceAccentDialog() {
        val devices = TvStore.list(prefs)
        if (devices.isEmpty()) {
            Toast.makeText(this, "Add a device first to customize its accent color", Toast.LENGTH_SHORT).show()
            return
        }
        val theme = ThemeManager.getActiveTheme(this)
        val d = resources.displayMetrics.density
        fun dp(v: Float) = (v * d).toInt()

        var selectedDeviceId = TvStore.activeId(prefs)?.takeIf { id -> devices.any { it.id == id } }
            ?: devices.first().id

        val dialog = android.app.Dialog(this)
        dialog.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)

        val root = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(dp(20f), dp(20f), dp(20f), dp(16f))
            background = GradientDrawable().apply {
                setColor(theme.surfaceBg)
                cornerRadius = 22f * d
            }
            layoutParams = android.widget.LinearLayout.LayoutParams(
                android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                android.widget.LinearLayout.LayoutParams.WRAP_CONTENT,
            ).also { it.setMargins(dp(20f), 0, dp(20f), 0) }
        }

        root.addView(TextView(this).apply {
            text = "Device Accent Colors"
            textSize = 18f
            setTypeface(null, android.graphics.Typeface.BOLD)
            setTextColor(theme.primaryText)
        })
        root.addView(TextView(this).apply {
            text = "Off by default. Choose a color per device so each remote stands out."
            textSize = 12.5f
            setTextColor(theme.secondaryText)
            layoutParams = android.widget.LinearLayout.LayoutParams(
                android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                android.widget.LinearLayout.LayoutParams.WRAP_CONTENT,
            ).also { it.topMargin = dp(4f) }
        })

        val deviceTabsScroll = android.widget.HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            layoutParams = android.widget.LinearLayout.LayoutParams(
                android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                android.widget.LinearLayout.LayoutParams.WRAP_CONTENT,
            ).also { it.topMargin = dp(14f) }
        }
        val deviceTabs = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.HORIZONTAL
        }
        deviceTabsScroll.addView(deviceTabs)
        root.addView(deviceTabsScroll)

        val modesRow = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.HORIZONTAL
            layoutParams = android.widget.LinearLayout.LayoutParams(
                android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                android.widget.LinearLayout.LayoutParams.WRAP_CONTENT,
            ).also { it.topMargin = dp(14f) }
        }
        root.addView(modesRow)

        val swatchGrid = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            layoutParams = android.widget.LinearLayout.LayoutParams(
                android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                android.widget.LinearLayout.LayoutParams.WRAP_CONTENT,
            ).also { it.topMargin = dp(12f) }
        }
        root.addView(swatchGrid)

        lateinit var renderContent: () -> Unit
        renderContent = {
            val latestDevices = TvStore.list(prefs)
            val currentDev = latestDevices.firstOrNull { it.id == selectedDeviceId } ?: latestDevices.first()
            selectedDeviceId = currentDev.id
            val effective = TvStore.effectiveAccent(currentDev)
            val suggested = TvStore.defaultAccentForType(currentDev.type)

            deviceTabs.removeAllViews()
            latestDevices.forEachIndexed { idx, dev ->
                val activeTab = dev.id == selectedDeviceId
                val devColor = TvStore.effectiveAccent(dev)
                val tab = android.widget.LinearLayout(this).apply {
                    orientation = android.widget.LinearLayout.HORIZONTAL
                    gravity = android.view.Gravity.CENTER_VERTICAL
                    setPadding(dp(11f), dp(6f), dp(12f), dp(6f))
                    isClickable = true
                    isFocusable = true
                    background = GradientDrawable().apply {
                        cornerRadius = 14f * d
                        setColor(
                            when {
                                activeTab && devColor != null -> devColor
                                activeTab -> theme.btnAccentBg
                                else -> ColorUtil.mix(theme.surfaceBg, theme.primaryText, 0.08f)
                            }
                        )
                    }
                    layoutParams = android.widget.LinearLayout.LayoutParams(
                        android.widget.LinearLayout.LayoutParams.WRAP_CONTENT,
                        android.widget.LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).also { if (idx > 0) it.marginStart = dp(8f) }
                }
                if (!activeTab && devColor != null) {
                    tab.addView(View(this).apply {
                        background = GradientDrawable().apply {
                            shape = GradientDrawable.OVAL
                            setColor(devColor)
                        }
                        layoutParams = android.widget.LinearLayout.LayoutParams(dp(8f), dp(8f)).also {
                            it.marginEnd = dp(6f)
                        }
                    })
                }
                tab.addView(TextView(this).apply {
                    text = dev.name
                    textSize = 12.5f
                    maxLines = 1
                    setTypeface(null, if (activeTab) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
                    setTextColor(
                        when {
                            activeTab && devColor != null -> ColorUtil.contrastText(devColor)
                            activeTab -> theme.btnAccentText
                            else -> theme.secondaryText
                        }
                    )
                })
                tab.setOnClickListener {
                    selectedDeviceId = dev.id
                    renderContent()
                }
                deviceTabs.addView(tab)
            }

            fun applyColor(color: Int?) {
                TvStore.updateAppearance(prefs, currentDev.id, color, currentDev.themeId)
                refreshTvRows()
                refreshDeviceAccentSummary()
                renderContent()
            }

            modesRow.removeAllViews()
            fun modeBtn(label: String, dotColor: Int?, selected: Boolean, onClick: () -> Unit): View {
                val chip = android.widget.LinearLayout(this).apply {
                    orientation = android.widget.LinearLayout.HORIZONTAL
                    gravity = android.view.Gravity.CENTER
                    setPadding(dp(10f), dp(8f), dp(10f), dp(8f))
                    isClickable = true
                    isFocusable = true
                    background = GradientDrawable().apply {
                        cornerRadius = 10f * d
                        setColor(
                            if (selected) ColorUtil.mix(theme.surfaceBg, dotColor ?: theme.btnAccentBg, 0.22f)
                            else ColorUtil.mix(theme.surfaceBg, theme.primaryText, 0.06f)
                        )
                        setStroke(
                            dp(if (selected) 1.5f else 1f),
                            if (selected) (dotColor ?: theme.btnAccentBg) else theme.btnGhostBorder,
                        )
                    }
                    layoutParams = android.widget.LinearLayout.LayoutParams(
                        0, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT, 1f
                    )
                }
                if (dotColor != null) {
                    chip.addView(View(this).apply {
                        background = GradientDrawable().apply {
                            shape = GradientDrawable.OVAL
                            setColor(dotColor)
                        }
                        layoutParams = android.widget.LinearLayout.LayoutParams(dp(12f), dp(12f)).also {
                            it.marginEnd = dp(6f)
                        }
                    })
                }
                chip.addView(TextView(this).apply {
                    text = label
                    textSize = 13f
                    setTypeface(null, if (selected) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
                    setTextColor(if (selected) theme.primaryText else theme.secondaryText)
                })
                chip.setOnClickListener { onClick() }
                return chip
            }
            modesRow.addView(modeBtn("Off (default)", null, effective == null) { applyColor(null) })
            modesRow.addView(View(this).apply { layoutParams = android.widget.LinearLayout.LayoutParams(dp(10f), 1) })
            modesRow.addView(modeBtn("Suggested", suggested, effective == suggested) { applyColor(suggested) })

            swatchGrid.removeAllViews()
            TvStore.ACCENT_SWATCHES.chunked(5).forEachIndexed { rowIdx, chunk ->
                val row = android.widget.LinearLayout(this).apply {
                    orientation = android.widget.LinearLayout.HORIZONTAL
                    gravity = android.view.Gravity.CENTER_VERTICAL
                    layoutParams = android.widget.LinearLayout.LayoutParams(
                        android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                        android.widget.LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).also { if (rowIdx > 0) it.topMargin = dp(10f) }
                }
                chunk.forEach { (name, color) ->
                    val chosen = effective == color
                    val cell = android.widget.FrameLayout(this).apply {
                        layoutParams = android.widget.LinearLayout.LayoutParams(0, dp(40f), 1f)
                        isClickable = true
                        isFocusable = true
                        contentDescription = name
                    }
                    val circle = TextView(this).apply {
                        text = if (chosen) "✓" else ""
                        textSize = 15f
                        gravity = android.view.Gravity.CENTER
                        setTextColor(ColorUtil.contrastText(color))
                        setTypeface(null, android.graphics.Typeface.BOLD)
                        background = GradientDrawable().apply {
                            shape = GradientDrawable.OVAL
                            setColor(color)
                            if (chosen) setStroke(dp(2.5f), theme.primaryText)
                        }
                        layoutParams = android.widget.FrameLayout.LayoutParams(
                            dp(34f), dp(34f), android.view.Gravity.CENTER
                        )
                    }
                    cell.addView(circle)
                    cell.setOnClickListener { applyColor(color) }
                    row.addView(cell)
                }
                swatchGrid.addView(row)
            }

            val isCustom = effective != null && TvStore.ACCENT_SWATCHES.none { it.second == effective }
            val customRow = android.widget.LinearLayout(this).apply {
                orientation = android.widget.LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
                setPadding(dp(12f), dp(8f), dp(12f), dp(8f))
                isClickable = true
                isFocusable = true
                background = GradientDrawable().apply {
                    cornerRadius = 10f * d
                    setColor(ColorUtil.mix(theme.surfaceBg, theme.primaryText, 0.06f))
                    if (isCustom && effective != null) setStroke(dp(1.5f), effective)
                }
                layoutParams = android.widget.LinearLayout.LayoutParams(
                    android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                    android.widget.LinearLayout.LayoutParams.WRAP_CONTENT,
                ).also { it.topMargin = dp(12f) }
            }
            customRow.addView(View(this).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(effective ?: suggested)
                    setStroke(dp(1f), ColorUtil.withAlpha(theme.primaryText, 0x33))
                }
                layoutParams = android.widget.LinearLayout.LayoutParams(dp(18f), dp(18f))
            })
            customRow.addView(TextView(this).apply {
                text = if (isCustom) "Custom (${ColorUtil.toHex(effective!!)})" else "Pick a custom color…"
                textSize = 13f
                setTextColor(if (isCustom) theme.primaryText else theme.secondaryText)
                layoutParams = android.widget.LinearLayout.LayoutParams(
                    0, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT, 1f
                ).also { it.marginStart = dp(10f) }
            })
            customRow.setOnClickListener {
                showColorPicker("${currentDev.name} Accent", effective ?: suggested) { picked ->
                    applyColor(picked or 0xFF000000.toInt())
                }
            }
            swatchGrid.addView(customRow)
        }

        renderContent()

        val btnDone = Button(this).apply {
            text = "Done"
            isAllCaps = false
            textSize = 15f
            setTypeface(null, android.graphics.Typeface.BOLD)
            setTextColor(theme.btnAccentText)
            background = GradientDrawable().apply {
                cornerRadius = 12f * d
                setColor(theme.btnAccentBg)
            }
            layoutParams = android.widget.LinearLayout.LayoutParams(
                android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                dp(44f),
            ).also { it.topMargin = dp(16f) }
            setOnClickListener { dialog.dismiss() }
        }
        root.addView(btnDone)

        dialog.setContentView(root)
        dialog.window?.apply {
            setBackgroundDrawableResource(android.R.color.transparent)
            setLayout(
                android.view.WindowManager.LayoutParams.MATCH_PARENT,
                android.view.WindowManager.LayoutParams.WRAP_CONTENT,
            )
            setGravity(android.view.Gravity.CENTER)
            addFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            setDimAmount(0.55f)
        }
        dialog.show()
    }

    // The whole row is the touch target; the Switch only draws state, so a tap on it reaches the row
    // once instead of toggling twice.
    private fun makeRowToggle(sw: Switch) {
        val row = sw.parent as View
        val tv = android.util.TypedValue()
        theme.resolveAttribute(android.R.attr.selectableItemBackground, tv, true)
        row.background = androidx.core.content.ContextCompat.getDrawable(this, tv.resourceId)
        row.isClickable = true
        row.isFocusable = true
        sw.isClickable = false
        sw.isFocusable = false
        sw.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        row.setOnClickListener { sw.toggle() }
        row.accessibilityDelegate = object : View.AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: android.view.accessibility.AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                info.className = Switch::class.java.name
                info.isCheckable = true
                info.isChecked = sw.isChecked
            }
        }
    }

    private fun refreshWakeActionLabel() {
        findViewById<TextView>(R.id.tv_wake_action).text = WakeAction.get(prefs).display
    }

    // Inputs come from the TV when it answers, otherwise from the last list it gave us,
    // so the picker still works with the TV off. Shortcuts are local.
    private fun openWakeActionPicker() {
        AppExecutors.io {
            val live = client.getExternalInputList().first
            val inputs = live.ifEmpty { client.cachedInputs() }
            val apps = client.loadShortcuts()
            runOnUiThread {
                if (inputs.isEmpty()) Toast.makeText(this, "Turn the TV on once to list its inputs here", Toast.LENGTH_LONG).show()
                showWakeActionPicker(inputs, apps)
            }
        }
    }

    private fun showWakeActionPicker(inputs: List<WebOsClient.InputSource>, apps: List<WebOsClient.TvApp>) {
        val current = WakeAction.get(prefs)
        val options = mutableListOf(
            WakeAction.Action(WakeAction.HOME),
            WakeAction.Action(WakeAction.STAY),
        )
        inputs.forEach { options.add(WakeAction.Action(WakeAction.INPUT, it.id, it.label)) }
        apps.forEach { options.add(WakeAction.Action(WakeAction.APP, it.id, it.title)) }
        val keyOf = { a: WakeAction.Action -> "${a.kind}:${a.id}" }
        showPickerSheet(
            "After waking the TV",
            options.map { Triple(keyOf(it), it.display, keyOf(it) == keyOf(current)) }
        ) { key ->
            options.firstOrNull { keyOf(it) == key }?.let { WakeAction.set(prefs, it) }
            refreshWakeActionLabel()
        }
    }

    private fun openThemePicker() {
        val themes = ThemeManager.listThemes(this)
        val globalId = ThemeManager.getGlobalThemeId(this)
        showPickerSheet(
            "App Theme",
            themes.map { Triple(it.id, it.name, it.id == globalId) },
        ) { id ->
            ThemeManager.setActiveThemeId(this, id)
            refreshSettingsInPlace()
        }
    }

    /** Refreshes device selection, controls, shortcuts, and theme in-place with zero Activity flash. */
    @Suppress("NotifyDataSetChanged")
    private fun refreshSettingsInPlace() {
        val newSig = ThemeManager.getActiveVisualSignature(this)
        val themeChanged = appliedVisualSig != newSig
        if (themeChanged) {
            SystemBars.applyTo(this, findViewById(R.id.settings_root), ThemeManager.getActiveTheme(this).windowBg)
            applyTheme()
        }
        refreshTvRows()
        refreshThemeLabel()
        refreshDeviceAccentSummary()
        refreshDeviceSpecificUi()
        if (themeChanged) {
            tvsAdapter.notifyDataSetChanged()
            adapter.notifyDataSetChanged()
        }
        refreshQuickAccessUi()
        hubController.refreshSummaries()
    }

    override fun onResume() {
        super.onResume()
        val sig = ThemeManager.getActiveVisualSignature(this)
        if (appliedVisualSig.isNotEmpty() && appliedVisualSig != sig) {
            refreshSettingsInPlace()
        } else {
            refreshTvRows()
            refreshThemeLabel()
            refreshDeviceAccentSummary()
            refreshDeviceSpecificUi()
            refreshQuickAccessUi()
            hubController.refreshSummaries()
        }
    }

    private fun applyTheme() {
        appliedVisualSig = ThemeManager.getActiveVisualSignature(this)
        val theme = ThemeManager.getActiveTheme(this)
        ThemeManager.applyToRoot(findViewById(R.id.settings_root), theme)
        SystemBars.styleWindow(this, theme)
        val trackCsl = ColorStateList(
            arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
            intArrayOf(theme.switchTrackOn, theme.switchTrackOff)
        )
        val thumbCsl = ColorStateList(
            arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
            intArrayOf(theme.switchThumbOn, theme.switchThumbOff)
        )
        listOf(
            R.id.switch_channel_pill,
            R.id.switch_fullscreen_touchpad,
            R.id.switch_touchpad_haptic,
            R.id.switch_swipe_pad_haptic,
            R.id.switch_show_volume_buttons,
            R.id.switch_volume_swipe,
            R.id.switch_show_brightness_slider,
            R.id.switch_brightness_swipe,
            R.id.switch_keep_screen_on,
            R.id.switch_accent_ok_button,
            R.id.switch_pc_experimental_enable,
            R.id.switch_pc_couch_mode,
            R.id.switch_pc_auto_hdmi,
            R.id.switch_mini_remote_enabled,
            R.id.switch_mini_remote_dpad,
            R.id.switch_mini_remote_lockscreen,
            R.id.switch_mini_remote_persistent,
            R.id.switch_qa_auto_hide_away,
        ).forEach { id ->
            val sw = findViewById<Switch>(id) ?: return@forEach
            sw.trackTintList = trackCsl
            sw.thumbTintList = thumbCsl
        }
        val chevronTint = if (theme.statusBarLightIcons) 0xFFAAAAAA.toInt() else 0xFF555555.toInt()
        findViewById<Button>(R.id.btn_load_apps)
            ?.compoundDrawableTintList = ColorStateList.valueOf(chevronTint)
        hubController.applyTheme(theme)
        refreshQuickAccessUi()
    }

    private fun setupDeviceOrderList() {
        tvsList = findViewById(R.id.tvs_list)
        lateinit var tvDragHelper: ItemTouchHelper
        tvsAdapter = DeviceOrderAdapter(
            context = this,
            onStartDrag = { vh -> tvDragHelper.startDrag(vh) },
            onClick = { tv ->
                startActivity(
                    android.content.Intent(this@SettingsActivity, TvDetailActivity::class.java)
                        .putExtra(TvDetailActivity.EXTRA_TV_ID, tv.id)
                )
            },
            onTogglePillVisibility = { tv ->
                TvStore.setHiddenFromPills(prefs, tv.id, !tv.hiddenFromPills)
                refreshTvRows()
            },
            onOrderChanged = { orderedIds ->
                TvStore.reorder(prefs, orderedIds)
            },
        )
        tvsList.adapter = tvsAdapter
        tvsList.layoutManager = LinearLayoutManager(this)
        (tvsList.itemAnimator as? androidx.recyclerview.widget.SimpleItemAnimator)
            ?.supportsChangeAnimations = false

        tvDragHelper = ItemTouchHelper(object : ItemTouchHelper.SimpleCallback(
            ItemTouchHelper.UP or ItemTouchHelper.DOWN,
            0,
        ) {
            override fun getMovementFlags(rv: RecyclerView, vh: RecyclerView.ViewHolder): Int {
                val drag = if (tvsAdapter.itemCount > 1) ItemTouchHelper.UP or ItemTouchHelper.DOWN else 0
                return makeMovementFlags(drag, 0)
            }

            override fun onMove(
                rv: RecyclerView,
                from: RecyclerView.ViewHolder,
                to: RecyclerView.ViewHolder,
            ): Boolean {
                val f = from.bindingAdapterPosition
                val t = to.bindingAdapterPosition
                if (f < 0 || t < 0 || f == t) return false
                tvsAdapter.moveItem(f, t)
                from.itemView.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
                return true
            }

            override fun onSelectedChanged(vh: RecyclerView.ViewHolder?, actionState: Int) {
                super.onSelectedChanged(vh, actionState)
                if (actionState == ItemTouchHelper.ACTION_STATE_DRAG && vh != null) {
                    vh.itemView.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
                    vh.itemView.animate().scaleX(1.02f).scaleY(1.02f).alpha(0.92f).setDuration(100).start()
                    tvsList.parent?.requestDisallowInterceptTouchEvent(true)
                }
            }

            override fun clearView(rv: RecyclerView, vh: RecyclerView.ViewHolder) {
                super.clearView(rv, vh)
                vh.itemView.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(120).start()
                tvsList.parent?.requestDisallowInterceptTouchEvent(false)
                tvsAdapter.commitOrder()
            }

            override fun isLongPressDragEnabled() = false
            override fun onSwiped(vh: RecyclerView.ViewHolder, dir: Int) {}
        })
        tvDragHelper.attachToRecyclerView(tvsList)
    }

    private fun refreshTvRows() {
        tvsAdapter.submit(
            devices = TvStore.list(prefs),
            activeId = TvStore.activeId(prefs),
            theme = ThemeManager.getActiveTheme(this),
        )
    }

    override fun onStart() {
        super.onStart()
        HeadlessIdleReaper.onUiStarted(this)
    }

    override fun onStop() {
        super.onStop()
        HeadlessIdleReaper.onUiStopped(this)
    }

    override fun onDestroy() {
        shieldPairDialog?.dismiss()
        shieldPairDialog = null
        super.onDestroy()
    }

    private fun updateSummary(chosen: List<WebOsClient.TvApp>) {
        tvShortcutsSummary.text = "Tap to add or remove · Long-press to reorder · ${chosen.size}/8 selected"
    }
}
