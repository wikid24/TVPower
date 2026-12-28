package com.nic.lgpower.ui.settings

import com.nic.lgpower.ui.display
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
import android.app.AlertDialog
import androidx.activity.ComponentActivity
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.nic.lgpower.BuildConfig
import com.nic.lgpower.R
import com.nic.lgpower.core.AppExecutors
import com.nic.lgpower.core.AppPrefs
import com.nic.lgpower.core.update.AppUpdater
import com.nic.lgpower.core.DeviceApp
import com.nic.lgpower.core.DeviceCapabilities
import com.nic.lgpower.core.DeviceInputSource
import com.nic.lgpower.core.HeadlessIdleReaper
import com.nic.lgpower.core.update.ReleaseNotes
import com.nic.lgpower.core.TvStore
import com.nic.lgpower.devices.androidtv.ShieldAdbClient
import com.nic.lgpower.devices.androidtv.ShieldClient
import com.nic.lgpower.devices.androidtv.ShieldMouseClient
import com.nic.lgpower.devices.pc.PcModePrefs
import com.nic.lgpower.devices.pc.PcShortcutStore
import com.nic.lgpower.devices.pc.WifiPcClient
import com.nic.lgpower.devices.roku.RokuClient
import com.nic.lgpower.devices.samsung.SamsungClient
import com.nic.lgpower.devices.smarthome.SmartDriverRegistry
import com.nic.lgpower.devices.smarthome.SmartHomeStore
import com.nic.lgpower.devices.webos.WakeAction
import com.nic.lgpower.devices.webos.WebOsClient
import com.nic.lgpower.quickaccess.NotificationMiniRemote
import com.nic.lgpower.quickaccess.QuickAccessPrefs
import com.nic.lgpower.ui.main.MainActivity
import com.nic.lgpower.core.RemotePrefs
import com.nic.lgpower.core.RightPill
import com.nic.lgpower.ui.pc.showPcOrganizeShortcutsSheet
import com.nic.lgpower.ui.setup.SetupActivity
import com.nic.lgpower.ui.views.showShieldServicePairDialog
import com.nic.lgpower.ui.smarthome.SmartHomeUi
import com.nic.lgpower.ui.smarthome.showGroupEditorDialog
import com.nic.lgpower.ui.smarthome.showManagePresetsDialog
import com.nic.lgpower.ui.smarthome.showScanAndAddDialog
import com.nic.lgpower.ui.theme.ColorUtil
import com.nic.lgpower.ui.theme.SystemBars
import com.nic.lgpower.ui.theme.ThemeConfig
import com.nic.lgpower.ui.theme.ThemeManager
import com.nic.lgpower.ui.theme.showColorPicker
import com.nic.lgpower.ui.views.UiKit
import com.nic.lgpower.ui.views.showPickerSheet
import com.nic.lgpower.ui.views.showWarningSheet
import com.nic.lgpower.ui.widgets.WidgetRenderer

class SettingsActivity : ComponentActivity() {

    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(com.nic.lgpower.core.AppLocaleManager.wrapContext(newBase))
    }

    internal val prefs by lazy { AppPrefs.get(this) }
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
    internal val shieldMouseClient by lazy { ShieldMouseClient.getInstance(this) }
    internal var shieldPairDialog: AlertDialog? = null
    internal var lastLoadedDeviceId: String? = null
    private var pendingBackupPath: String? = null

    private val saveBackupLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val tempFile = pendingBackupPath?.let { java.io.File(it) }
        pendingBackupPath = null
        val uri = result.data?.data
        if (result.resultCode == RESULT_OK && tempFile != null && tempFile.exists() && uri != null) {
            AppExecutors.io {
                val bytes = runCatching { tempFile.readBytes() }.getOrNull()
                runCatching { tempFile.delete() }
                if (bytes != null) {
                    SettingsBackupUi.writeBackupToUri(this, uri, bytes)
                } else {
                    runOnUiThread {
                        if (!isFinishing && !isDestroyed) {
                            Toast.makeText(this, getString(R.string.settings_backup_temp_expired), Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            }
        } else {
            tempFile?.let { runCatching { it.delete() } }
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
                getString(R.string.settings_notif_perm_needed),
                Toast.LENGTH_LONG,
            ).show()
        }
        refreshQuickAccessUi()
    }

    private lateinit var tvsList:            RecyclerView
    private lateinit var tvsAdapter:         DeviceOrderAdapter
    internal lateinit var tvShortcutsSummary: TextView
    internal lateinit var appsGrid:           RecyclerView
    internal lateinit var adapter:            AppGridAdapter
    internal lateinit var controlsBinder:     DeviceControlsBinder
    internal val hubController by lazy { SettingsHubController(this) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        pendingBackupPath = savedInstanceState?.getString(STATE_PENDING_BACKUP_PATH)
        setContentView(R.layout.activity_settings)
        SystemBars.applyTo(
            this,
            findViewById(R.id.settings_root),
            ThemeManager.getActiveTheme(this).windowBg,
            includeIme = true,
        )
        hubController.attach(savedInstanceState)
        applyTheme()
        setupDeviceOrderList()

        findViewById<View>(R.id.row_add_tv).setOnClickListener {
            startActivity(android.content.Intent(this, SetupActivity::class.java)
                .putExtra(SetupActivity.EXTRA_ADD_TV, true))
        }

        // Controls toggles (all device controls are scoped per active device profile via DeviceControlsBinder)
        val switchKeepScreenOn = findViewById<Switch>(R.id.switch_keep_screen_on)
        switchKeepScreenOn.isChecked = prefs.getBoolean("keep_screen_on", false)
        val switchSwapPills = findViewById<Switch>(R.id.switch_swap_pills)
        switchSwapPills.isChecked = RemotePrefs.isSwapPills(prefs)
        val switchPcShowAirMouse = findViewById<Switch>(R.id.switch_pc_show_air_mouse)
        val tvPcAirMouseSens = findViewById<TextView>(R.id.tv_pc_air_mouse_sensitivity_value)
        val tvPcAirMouseClickSize = findViewById<TextView>(R.id.tv_pc_air_mouse_click_size_value)

        controlsBinder = DeviceControlsBinder(
            activity = this,
            root = findViewById(R.id.page_controls),
            prefs = prefs,
            getDevice = { TvStore.active(prefs) },
            onWakeActionClick = { openWakeActionPicker() },
            onChanged = {
                val devId = TvStore.activeId(prefs)
                tvPcAirMouseSens.text = com.nic.lgpower.ui.gestures.AirMouseEngine.sensitivityLabel(
                    this,
                    com.nic.lgpower.ui.gestures.AirMouseEngine.getSensitivity(prefs, devId),
                )
                tvPcAirMouseClickSize.text = com.nic.lgpower.ui.gestures.AirMouseEngine.clickButtonSizeLabel(
                    this,
                    com.nic.lgpower.ui.gestures.AirMouseEngine.getClickButtonSize(prefs, devId),
                )
                hubController.refreshSummaries()
            },
            onNavPadChanged = {
                refreshQuickAccessUi()
                WidgetRenderer.refreshAllAsync(this)
                NotificationMiniRemote.sync(this, prefs)
            },
            onAirMouseChanged = { checked ->
                if (TvStore.active(prefs)?.let { TvStore.isPc(it) } == true && switchPcShowAirMouse.isChecked != checked) {
                    switchPcShowAirMouse.isChecked = checked
                }
            },
        )
        findViewById<View>(R.id.row_pc_air_mouse_sensitivity).setOnClickListener {
            val devId = TvStore.activeId(prefs)
            val cur = com.nic.lgpower.ui.gestures.AirMouseEngine.getSensitivity(prefs, devId)
            val items = com.nic.lgpower.ui.gestures.AirMouseEngine.SENSITIVITY_PRESETS.map { preset ->
                Triple(preset.multiplier.toString(), getString(preset.labelRes), kotlin.math.abs(preset.multiplier - cur) < 0.05f)
            }
            showPickerSheet(getString(R.string.settings_air_mouse_sensitivity), items) { picked ->
                picked.toFloatOrNull()?.let { v ->
                    com.nic.lgpower.ui.gestures.AirMouseEngine.setSensitivity(prefs, devId, v)
                    tvPcAirMouseSens.text = com.nic.lgpower.ui.gestures.AirMouseEngine.sensitivityLabel(this, v)
                    controlsBinder.refreshAirMouseFromExternal(com.nic.lgpower.ui.gestures.AirMouseEngine.isEnabled(prefs, devId))
                }
            }
        }
        findViewById<View>(R.id.row_pc_air_mouse_click_size).setOnClickListener {
            val devId = TvStore.activeId(prefs)
            val cur = com.nic.lgpower.ui.gestures.AirMouseEngine.getClickButtonSize(prefs, devId)
            val items = com.nic.lgpower.ui.gestures.AirMouseEngine.ClickButtonSize.entries.map { preset ->
                Triple(preset.key, getString(preset.labelRes), preset == cur)
            }
            showPickerSheet(getString(R.string.settings_air_mouse_click_size), items) { picked ->
                val chosen = com.nic.lgpower.ui.gestures.AirMouseEngine.ClickButtonSize.fromKey(picked)
                com.nic.lgpower.ui.gestures.AirMouseEngine.setClickButtonSize(prefs, devId, chosen)
                tvPcAirMouseClickSize.text = com.nic.lgpower.ui.gestures.AirMouseEngine.clickButtonSizeLabel(this, chosen)
                controlsBinder.refreshAirMouseFromExternal(com.nic.lgpower.ui.gestures.AirMouseEngine.isEnabled(prefs, devId))
            }
        }
        findViewById<View>(R.id.row_pc_scroll_wheel)?.setOnClickListener {
            val dev = TvStore.active(prefs) ?: return@setOnClickListener
            val cur = com.nic.lgpower.ui.gestures.AirMouseEngine.getScrollWheelSide(prefs, dev.id, dev.type)
            val items = com.nic.lgpower.ui.gestures.AirMouseEngine.ScrollWheelSide.entries.map { side ->
                Triple(side.key, getString(side.shortLabelRes), side == cur)
            }
            showPickerSheet(getString(R.string.settings_scroll_wheel), items) { picked ->
                val chosen = com.nic.lgpower.ui.gestures.AirMouseEngine.ScrollWheelSide.fromKey(picked)
                com.nic.lgpower.ui.gestures.AirMouseEngine.setScrollWheelSide(prefs, dev.id, chosen)
                findViewById<TextView>(R.id.tv_pc_scroll_wheel_value)?.text = getString(chosen.shortLabelRes)
            }
        }
        findViewById<View>(R.id.row_pc_volume_target)?.setOnClickListener {
            val dev = TvStore.active(prefs) ?: return@setOnClickListener
            val targets = com.nic.lgpower.devices.common.VolumeTargetLink.eligibleTargets(prefs, dev.id)
            val currentId = com.nic.lgpower.devices.common.VolumeTargetLink.getTargetId(prefs, dev.id)
            val items = buildList {
                add(Triple("", getString(R.string.settings_volume_target_default), currentId == null))
                targets.forEach { t -> add(Triple(t.id, t.name, t.id == currentId)) }
            }
            showPickerSheet(getString(R.string.settings_volume_target), items) { picked ->
                com.nic.lgpower.devices.common.VolumeTargetLink.setTargetId(prefs, dev.id, picked.ifBlank { null })
                val resolved = com.nic.lgpower.devices.common.VolumeTargetLink.resolveTarget(prefs, dev)
                findViewById<TextView>(R.id.tv_pc_volume_target_value)?.text =
                    if (resolved.id == dev.id) getString(R.string.settings_volume_target_default) else resolved.name
                hubController.refreshSummaries()
            }
        }
        listOf(
            switchKeepScreenOn,
            switchSwapPills,
            switchPcShowAirMouse,
            findViewById(R.id.switch_pc_show_mouse_buttons),
            findViewById(R.id.switch_pc_landscape_swap),
            findViewById(R.id.switch_pc_show_audio),
            findViewById(R.id.switch_pc_show_gamepad),
            findViewById(R.id.switch_accent_ok_button),
            findViewById(R.id.switch_hdmi_auto_switch),
            findViewById(R.id.switch_pc_couch_mode),
        ).forEach { makeRowToggle(it) }
        switchSwapPills.setOnCheckedChangeListener { _, checked ->
            RemotePrefs.setSwapPills(prefs, checked)
        }
        switchKeepScreenOn.setOnCheckedChangeListener { sw, v ->
            if (!v) { prefs.edit().putBoolean("keep_screen_on", false).apply(); return@setOnCheckedChangeListener }
            if (prefs.getBoolean("keep_screen_on", false)) return@setOnCheckedChangeListener
            // A static remote left on for hours is exactly what burns in an OLED phone
            showWarningSheet(
                chipText = getString(R.string.settings_keep_screen_chip),
                title = getString(R.string.settings_oled_warning_title),
                body = getString(R.string.settings_keep_screen_warn),
                buttonText = getString(R.string.settings_keep_screen_on),
                cancelClosesScreen = false,
                onAccept = { prefs.edit().putBoolean("keep_screen_on", true).apply() },
                onCancel = { sw.isChecked = false }
            )
        }
        tvShortcutsSummary  = findViewById(R.id.tv_shortcuts_summary)
        appsGrid            = findViewById(R.id.apps_grid)

        // Auto-save on every selection/reorder change
        adapter = AppGridAdapter(this) { chosen ->
            when {
                TvStore.activeIsAndroidTvFamily(prefs) -> shieldClient.saveShortcuts(chosen)
                TvStore.activeIsSamsung(prefs) -> samsungClient.saveShortcuts(chosen)
                TvStore.activeIsRoku(prefs) -> rokuClient.saveShortcuts(chosen)
                TvStore.activeIsFireTv(prefs) -> fireTvClient.saveShortcuts(chosen)
                TvStore.activeIsAppleTv(prefs) -> com.nic.lgpower.devices.common.DeviceShortcutStore.saveActive(prefs, chosen)
                TvStore.activeIsVizio(prefs) -> vizioClient.saveShortcuts(chosen)
                TvStore.activeIsSony(prefs) -> sonyClient.saveShortcuts(chosen)
                TvStore.activeIsKodi(prefs) -> kodiClient.saveShortcuts(chosen)
                TvStore.activeIsPlex(prefs) -> plexClient.saveShortcuts(chosen)
                TvStore.activeIsJellyfin(prefs) -> jellyfinClient.saveShortcuts(chosen)
                else -> client.saveShortcuts(chosen)
            }
            updateSummary(chosen)
            val isKodi = TvStore.activeIsKodi(prefs)
            val authHeader = if (isKodi) kodiClient.authHeader() else null
            val lanOrigin = when {
                isKodi -> kodiClient.endpointOrigin()
                TvStore.activeIsLgTv(prefs) -> client.tvIp.takeIf { it.isNotBlank() }?.let { "http://$it:3000" }
                else -> null
            }
            AppExecutors.io {
                chosen.forEach { app ->
                    if (!app.iconUrl.isNullOrEmpty() && com.nic.lgpower.core.cache.AppIconCache.loadCachedIcon(this, app.id) == null)
                        com.nic.lgpower.core.cache.AppIconCache.cacheIcon(this, app.id, app.iconUrl, authHeader, lanOrigin)
                }
            }
        }

        adapter.attachToGrid(appsGrid)

        // Pre-populate grid with current shortcuts so user can reorder without loading all apps
        refreshDeviceSpecificUi()

        findViewById<TextView>(R.id.tv_app_status).text =
            getString(R.string.settings_app_status_fmt, BuildConfig.VERSION_NAME)
        findViewById<TextView>(R.id.tv_current_version).text = getString(R.string.settings_installed_version_fmt, BuildConfig.VERSION_NAME)
        findViewById<View>(R.id.row_check_updates).setOnClickListener {
            AppUpdaterUi.checkInteractive(this, prefs)
        }
        val switchAutoUpdates = findViewById<Switch>(R.id.switch_auto_check_updates)
        switchAutoUpdates.isChecked = AppUpdater.isAutoCheckEnabled(prefs)
        switchAutoUpdates.setOnCheckedChangeListener { _, checked ->
            AppUpdater.setAutoCheckEnabled(prefs, checked)
        }
        makeRowToggle(switchAutoUpdates)
        findViewById<View>(R.id.row_release_notes).setOnClickListener {
            showReleaseNotesDialog(
                getString(R.string.settings_release_notes),
                ReleaseNotes.all,
                getString(R.string.common_close),
                markLatest = true,
            )
        }
        setupQuickAccessControls()

        findViewById<View>(R.id.row_backup_settings).setOnClickListener {
            SettingsBackupUi.showBackupSheet(this, prefs) { bytes, fileName ->
                val staged = runCatching {
                    val dir = java.io.File(cacheDir, "backups").apply { mkdirs() }
                    java.io.File(dir, "pending_export.tvpower").apply { writeBytes(bytes) }
                }.getOrNull()
                if (staged == null) {
                    Toast.makeText(this, getString(R.string.settings_backup_prepare_failed), Toast.LENGTH_SHORT).show()
                    return@showBackupSheet
                }
                pendingBackupPath = staged.absolutePath
                runCatching {
                    saveBackupLauncher.launch(SettingsBackupUi.createSaveDocumentIntent(fileName))
                }.onFailure {
                    pendingBackupPath = null
                    runCatching { staged.delete() }
                    Toast.makeText(this, getString(R.string.settings_file_picker_failed), Toast.LENGTH_SHORT).show()
                }
            }
        }
        findViewById<View>(R.id.row_restore_settings).setOnClickListener {
            runCatching {
                restoreBackupLauncher.launch(SettingsBackupUi.createOpenDocumentIntent())
            }.onFailure {
                Toast.makeText(this, getString(R.string.settings_file_picker_failed), Toast.LENGTH_SHORT).show()
            }
        }
        findViewById<View>(R.id.row_contact).setOnClickListener { FeedbackLinks.open(this) }

        val switchDemoMode = findViewById<Switch>(R.id.switch_demo_mode)
        switchDemoMode.isChecked = com.nic.lgpower.core.DemoMode.isEnabled(prefs)
        switchDemoMode.setOnCheckedChangeListener { _, checked ->
            val count = com.nic.lgpower.core.DemoMode.setEnabled(prefs, checked)
            refreshSettingsInPlace()
            WidgetRenderer.refreshAllAsync(this)
            Toast.makeText(
                this,
                if (checked) getString(R.string.settings_demo_on_fmt, count)
                else getString(R.string.settings_demo_off),
                Toast.LENGTH_SHORT,
            ).show()
        }
        makeRowToggle(switchDemoMode)

        // Theme picker & per-device appearance settings
        refreshThemeLabel()
        refreshLanguageLabel()
        refreshDeviceProfileSwitcher()
        refreshDeviceAppearanceRows()
        findViewById<View>(R.id.row_theme).setOnClickListener { openThemePicker() }
        findViewById<View>(R.id.row_language).setOnClickListener { openLanguagePicker() }
        findViewById<View>(R.id.row_device_theme_settings).setOnClickListener {
            openActiveDeviceThemePicker()
        }
        findViewById<View>(R.id.row_device_accent).setOnClickListener {
            openDeviceAccentDialog()
        }
        findViewById<View>(R.id.btn_edit_active_device).setOnClickListener {
            val activeId = TvStore.activeId(prefs) ?: return@setOnClickListener
            startActivity(
                android.content.Intent(this@SettingsActivity, DeviceDetailActivity::class.java)
                    .putExtra(DeviceDetailActivity.EXTRA_TV_ID, activeId)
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
        refreshShortcutStyleToggle()
        makeRowToggle(findViewById(R.id.switch_shortcut_style))

        fun downloadMissingIcons(apps: List<DeviceApp>, forDeviceId: String?) {
            val isKodi = TvStore.activeIsKodi(prefs)
            val authHeader = if (isKodi) kodiClient.authHeader() else null
            val lanOrigin = when {
                isKodi -> kodiClient.endpointOrigin()
                TvStore.activeIsLgTv(prefs) -> client.tvIp.takeIf { it.isNotBlank() }?.let { "http://$it:3000" }
                else -> null
            }
            adapter.prefetchIcons(
                apps = apps,
                authHeader = authHeader,
                relativeLanOrigin = lanOrigin,
                isAlive = { !isFinishing && !isDestroyed && TvStore.activeId(prefs) == forDeviceId },
            )
        }

        btnLoadApps.setOnClickListener { loadBtn ->
            val requestDeviceId = TvStore.activeId(prefs)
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
                        if (isFinishing || isDestroyed || TvStore.activeId(prefs) != requestDeviceId) return@runOnUiThread
                        loadAppsSpinner.visibility = View.GONE
                        loadBtn.isEnabled = true
                        if (apps.isEmpty()) {
                            Toast.makeText(
                                this,
                                getString(if (isGenericAndroidTv) R.string.settings_no_android_tv_apps else R.string.settings_no_shield_apps),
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
                        downloadMissingIcons(apps, requestDeviceId)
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
                        if (isFinishing || isDestroyed || TvStore.activeId(prefs) != requestDeviceId) return@runOnUiThread
                        loadAppsSpinner.visibility = View.GONE
                        loadBtn.isEnabled = true
                        if (apps.isEmpty()) {
                            Toast.makeText(this, getString(R.string.settings_no_apps_device), Toast.LENGTH_SHORT).show()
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
                        if (isFinishing || isDestroyed || TvStore.activeId(prefs) != requestDeviceId) return@runOnUiThread
                        loadAppsSpinner.visibility = View.GONE
                        loadBtn.isEnabled = true
                        if (error != null) {
                            Toast.makeText(this, error, Toast.LENGTH_LONG).show()
                            return@runOnUiThread
                        }
                        if (apps.isEmpty()) {
                            Toast.makeText(this, getString(R.string.settings_no_apps_device), Toast.LENGTH_SHORT).show()
                            return@runOnUiThread
                        }
                        adapter.setApps(apps, adapter.selectedApps.ifEmpty { rokuClient.loadShortcuts() })
                        appsGrid.visibility = View.VISIBLE
                        updateSummary(adapter.selectedApps)
                        downloadMissingIcons(apps, requestDeviceId)
                    }
                }
                return@setOnClickListener
            }
            if (TvStore.activeIsFireTv(prefs)) {
                loadAppsSpinner.visibility = View.VISIBLE
                loadBtn.isEnabled = false
                AppExecutors.io {
                    val (apps, error) = fireTvClient.listApps()
                    runOnUiThread {
                        if (isFinishing || isDestroyed || TvStore.activeId(prefs) != requestDeviceId) return@runOnUiThread
                        loadAppsSpinner.visibility = View.GONE
                        loadBtn.isEnabled = true
                        if (error != null) Toast.makeText(this, error, Toast.LENGTH_SHORT).show()
                        adapter.setApps(apps, adapter.selectedApps.ifEmpty { fireTvClient.loadShortcuts() })
                        appsGrid.visibility = View.VISIBLE
                        updateSummary(adapter.selectedApps)
                    }
                }
                return@setOnClickListener
            }
            if (TvStore.activeIsAppleTv(prefs)) {
                val targetAtv = TvStore.active(prefs) ?: return@setOnClickListener
                loadAppsSpinner.visibility = View.VISIBLE
                loadBtn.isEnabled = false
                AppExecutors.io {
                    val (apps, error) = com.nic.lgpower.devices.appletv.AppleTvDriver.listApps(this, prefs, targetAtv)
                    runOnUiThread {
                        if (isFinishing || isDestroyed || TvStore.activeId(prefs) != requestDeviceId) return@runOnUiThread
                        loadAppsSpinner.visibility = View.GONE
                        loadBtn.isEnabled = true
                        if (error != null) {
                            Toast.makeText(this, error, Toast.LENGTH_LONG).show()
                            return@runOnUiThread
                        }
                        if (apps.isEmpty()) {
                            Toast.makeText(this, getString(R.string.settings_no_apps_device), Toast.LENGTH_SHORT).show()
                            return@runOnUiThread
                        }
                        val saved = com.nic.lgpower.devices.common.DeviceShortcutStore.loadActive(prefs)
                        adapter.setApps(apps, adapter.selectedApps.ifEmpty { saved })
                        appsGrid.visibility = View.VISIBLE
                        updateSummary(adapter.selectedApps)
                    }
                }
                return@setOnClickListener
            }
            if (TvStore.activeIsVizio(prefs)) {
                val apps = com.nic.lgpower.devices.vizio.VizioProto.POPULAR_APPS
                adapter.setApps(apps, adapter.selectedApps.ifEmpty { vizioClient.loadShortcuts() })
                appsGrid.visibility = View.VISIBLE
                updateSummary(adapter.selectedApps)
                return@setOnClickListener
            }
            if (TvStore.activeIsSony(prefs)) {
                loadAppsSpinner.visibility = View.VISIBLE
                loadBtn.isEnabled = false
                AppExecutors.io {
                    val (apps, error) = sonyClient.listApps()
                    runOnUiThread {
                        if (isFinishing || isDestroyed || TvStore.activeId(prefs) != requestDeviceId) return@runOnUiThread
                        loadAppsSpinner.visibility = View.GONE
                        loadBtn.isEnabled = true
                        if (error != null) {
                            Toast.makeText(this, error, Toast.LENGTH_LONG).show()
                            return@runOnUiThread
                        }
                        if (apps.isEmpty()) {
                            Toast.makeText(this, getString(R.string.settings_no_apps_device), Toast.LENGTH_SHORT).show()
                            return@runOnUiThread
                        }
                        adapter.setApps(apps, adapter.selectedApps.ifEmpty { sonyClient.loadShortcuts() })
                        appsGrid.visibility = View.VISIBLE
                        updateSummary(adapter.selectedApps)
                        downloadMissingIcons(apps, requestDeviceId)
                    }
                }
                return@setOnClickListener
            }
            if (TvStore.activeIsKodi(prefs)) {
                loadAppsSpinner.visibility = View.VISIBLE
                loadBtn.isEnabled = false
                AppExecutors.io {
                    val (addons, error) = kodiClient.listAddons()
                    runOnUiThread {
                        if (isFinishing || isDestroyed || TvStore.activeId(prefs) != requestDeviceId) return@runOnUiThread
                        loadAppsSpinner.visibility = View.GONE
                        loadBtn.isEnabled = true
                        val combined = com.nic.lgpower.devices.media.MediaLibraryShortcuts.defaultShortcuts() + addons
                        adapter.setApps(combined, adapter.selectedApps.ifEmpty { kodiClient.loadShortcuts() })
                        appsGrid.visibility = View.VISIBLE
                        updateSummary(adapter.selectedApps)
                        if (error != null) {
                            Toast.makeText(this, error, Toast.LENGTH_LONG).show()
                        } else if (addons.isEmpty()) {
                            Toast.makeText(this, getString(R.string.settings_no_addons_kodi), Toast.LENGTH_SHORT).show()
                        } else {
                            downloadMissingIcons(addons, requestDeviceId)
                        }
                    }
                }
                return@setOnClickListener
            }
            if (TvStore.activeIsPlex(prefs) || TvStore.activeIsJellyfin(prefs)) {
                val isPlex = TvStore.activeIsPlex(prefs)
                loadAppsSpinner.visibility = View.VISIBLE
                loadBtn.isEnabled = false
                AppExecutors.io {
                    val (options, error) = if (isPlex) {
                        plexClient.listShortcutOptions(requestDeviceId)
                    } else {
                        jellyfinClient.listShortcutOptions()
                    }
                    runOnUiThread {
                        if (isFinishing || isDestroyed || TvStore.activeId(prefs) != requestDeviceId) return@runOnUiThread
                        loadAppsSpinner.visibility = View.GONE
                        loadBtn.isEnabled = true
                        if (error != null) {
                            Toast.makeText(this, error, Toast.LENGTH_LONG).show()
                            return@runOnUiThread
                        }
                        val currentSaved = if (isPlex) plexClient.loadShortcuts(requestDeviceId) else jellyfinClient.loadShortcuts(requestDeviceId)
                        adapter.setApps(options, adapter.selectedApps.ifEmpty { currentSaved })
                        appsGrid.visibility = View.VISIBLE
                        updateSummary(adapter.selectedApps)
                    }
                }
                return@setOnClickListener
            }
            loadAppsSpinner.visibility = View.VISIBLE
            loadBtn.isEnabled = false
            AppExecutors.io {
                val (apps, error) = client.listApps()
                runOnUiThread {
                    if (isFinishing || isDestroyed || TvStore.activeId(prefs) != requestDeviceId) return@runOnUiThread
                    loadAppsSpinner.visibility = View.GONE
                    loadBtn.isEnabled = true
                    if (error != null) {
                        Toast.makeText(this, error, Toast.LENGTH_LONG).show()
                        return@runOnUiThread
                    }
                    if (apps.isEmpty()) {
                        Toast.makeText(this, getString(R.string.settings_no_apps_device), Toast.LENGTH_SHORT).show()
                        return@runOnUiThread
                    }
                    adapter.setApps(apps, adapter.selectedApps.ifEmpty { client.loadShortcuts() })
                    appsGrid.visibility = View.VISIBLE
                    updateSummary(adapter.selectedApps)
                    downloadMissingIcons(apps, requestDeviceId)
                }
            }
        }
    }


    private var appliedVisualSig = ""

    internal fun refreshWakeActionLabel() {
        controlsBinder.refreshWakeActionLabel()
    }

    // Inputs come from the TV when it answers, otherwise from the last list it gave us,
    // so the picker still works with the TV off. Shortcuts are local.
    private fun openWakeActionPicker() {
        AppExecutors.io {
            val live = client.getExternalInputList().first
            val inputs = live.ifEmpty { client.cachedInputs() }
            val apps = client.loadShortcuts()
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (inputs.isEmpty()) Toast.makeText(this, getString(R.string.settings_turn_tv_on_inputs), Toast.LENGTH_LONG).show()
                showWakeActionPicker(inputs, apps)
            }
        }
    }

    private fun showWakeActionPicker(inputs: List<DeviceInputSource>, apps: List<DeviceApp>) {
        val current = WakeAction.get(prefs)
        val options = mutableListOf(
            WakeAction.Action(WakeAction.HOME),
            WakeAction.Action(WakeAction.STAY),
        )
        inputs.forEach { options.add(WakeAction.Action(WakeAction.INPUT, it.id, it.label)) }
        apps.forEach { options.add(WakeAction.Action(WakeAction.APP, it.id, it.title)) }
        val keyOf = { a: WakeAction.Action -> "${a.kind}:${a.id}" }
        showPickerSheet(
            getString(R.string.settings_wake_action),
            options.map { Triple(keyOf(it), it.display(this), keyOf(it) == keyOf(current)) }
        ) { key ->
            options.firstOrNull { keyOf(it) == key }?.let { WakeAction.set(prefs, it) }
            refreshWakeActionLabel()
        }
    }

    /** Refreshes device selection, controls, shortcuts, and theme in-place with zero Activity flash. */
    @Suppress("NotifyDataSetChanged")
    internal fun refreshSettingsInPlace() {
        val newSig = ThemeManager.getActiveVisualSignature(this)
        val themeChanged = appliedVisualSig != newSig
        if (themeChanged) {
            SystemBars.applyTo(
                this,
                findViewById(R.id.settings_root),
                ThemeManager.getActiveTheme(this).windowBg,
                includeIme = true,
            )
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
        AppUpdaterUi.resumePendingInstallIfReady(this, prefs)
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
            R.id.switch_show_air_mouse,
            R.id.switch_pc_show_air_mouse,
            R.id.switch_swipe_pad_haptic,
            R.id.switch_show_volume_buttons,
            R.id.switch_volume_swipe,
            R.id.switch_show_brightness_slider,
            R.id.switch_brightness_swipe,
            R.id.switch_keep_screen_on,
            R.id.switch_swap_pills,
            R.id.switch_accent_ok_button,
            R.id.switch_pc_couch_mode,
            R.id.switch_pc_show_mouse_buttons,
            R.id.switch_pc_landscape_swap,
            R.id.switch_pc_show_audio,
            R.id.switch_pc_show_gamepad,
            R.id.switch_shortcut_style,
            R.id.switch_hdmi_auto_switch,
            R.id.switch_mini_remote_enabled,
            R.id.switch_mini_remote_dpad,
            R.id.switch_qa_auto_hide_away,
            R.id.switch_bt_widget_keep_connected,
            R.id.switch_auto_check_updates,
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
                    android.content.Intent(this@SettingsActivity, DeviceDetailActivity::class.java)
                        .putExtra(DeviceDetailActivity.EXTRA_TV_ID, tv.id)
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

    internal fun refreshTvRows() {
        tvsAdapter.submit(
            devices = TvStore.list(prefs),
            activeId = TvStore.activeId(prefs),
            theme = ThemeManager.getActiveTheme(this),
        )
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        pendingBackupPath?.let { outState.putString(STATE_PENDING_BACKUP_PATH, it) }
        hubController.saveState(outState)
    }

    override fun onDestroy() {
        shieldPairDialog?.dismiss()
        shieldPairDialog = null
        super.onDestroy()
    }

    internal fun updateSummary(chosen: List<DeviceApp>) {
        tvShortcutsSummary.text = getString(R.string.settings_shortcuts_selected_fmt, chosen.size)
    }

    companion object {
        private const val STATE_PENDING_BACKUP_PATH = "settings_pending_backup_path"
    }
}
