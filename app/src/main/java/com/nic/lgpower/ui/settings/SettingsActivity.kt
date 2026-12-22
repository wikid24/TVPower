package com.nic.lgpower.ui.settings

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
import com.nic.lgpower.R
import com.nic.lgpower.core.AppExecutors
import com.nic.lgpower.core.AppPrefs
import com.nic.lgpower.core.AppUpdater
import com.nic.lgpower.core.DeviceApp
import com.nic.lgpower.core.DeviceCapabilities
import com.nic.lgpower.core.DeviceInputSource
import com.nic.lgpower.core.HeadlessIdleReaper
import com.nic.lgpower.core.ReleaseNotes
import com.nic.lgpower.core.TvStore
import com.nic.lgpower.devices.androidtv.PlayStoreMetadata
import com.nic.lgpower.devices.androidtv.ShieldAdbClient
import com.nic.lgpower.devices.androidtv.ShieldClient
import com.nic.lgpower.devices.androidtv.ShieldMouseClient
import com.nic.lgpower.devices.pc.PcModePrefs
import com.nic.lgpower.devices.pc.PcShortcutStore
import com.nic.lgpower.devices.pc.WifiPcClient
import com.nic.lgpower.devices.roku.RokuClient
import com.nic.lgpower.devices.samsung.SamsungTvClient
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
import com.nic.lgpower.ui.setup.showShieldServicePairDialog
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

class SettingsActivity : AppCompatActivity() {

    internal val prefs by lazy { AppPrefs.get(this) }
    internal val client by lazy { WebOsClient(this) }
    internal val samsungClient by lazy { SamsungTvClient(this) }
    internal val rokuClient by lazy { RokuClient(this) }
    internal val fireTvClient by lazy { com.nic.lgpower.devices.firetv.FireTvClient(this) }
    internal val vizioClient by lazy { com.nic.lgpower.devices.vizio.VizioClient(this) }
    internal val sonyClient by lazy { com.nic.lgpower.devices.sony.SonyClient(this) }
    internal val kodiClient by lazy { com.nic.lgpower.devices.kodi.KodiClient(this) }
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
                "Notification permission is needed to show the Lock Screen Remote",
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

        // Controls toggles (all device controls are scoped per active device profile)
        val switchKeepScreenOn     = findViewById<Switch>(R.id.switch_keep_screen_on)
        switchKeepScreenOn.isChecked     = prefs.getBoolean("keep_screen_on", false)
        refreshWakeActionLabel()
        findViewById<View>(R.id.row_wake_action).setOnClickListener { openWakeActionPicker() }
        val switchChannelPill = findViewById<Switch>(R.id.switch_channel_pill)
        switchChannelPill.isChecked = RightPill.get(prefs) == RightPill.CHANNEL
        val switchFullscreenPad = findViewById<Switch>(R.id.switch_fullscreen_touchpad)
        switchFullscreenPad.isChecked = TvStore.devBool(prefs, RemotePrefs.PREF_FULLSCREEN_TOUCHPAD, false)
        fun refreshDefaultNavPadRow() {
            val activeDev = TvStore.active(prefs)
            val caps = activeDev?.let { DeviceCapabilities.forDevice(it) }
            val isPcCouch = TvStore.isPc(activeDev) && PcModePrefs.isCouchMode(prefs, activeDev?.id)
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
            val isPcCouch = TvStore.isPc(activeDev) && PcModePrefs.isCouchMode(prefs, activeDev.id)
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
            showPickerSheet(getString(R.string.settings_default_nav_pad_title), items) { id ->
                QuickAccessPrefs.setInAppPreferredPadMode(prefs, activeDev.id, QuickAccessPrefs.PadStartMode.fromId(id))
                refreshDefaultNavPadRow()
                refreshQuickAccessUi()
                WidgetRenderer.refreshAllAsync(this)
                NotificationMiniRemote.sync(this, prefs)
            }
        }
        switchFullscreenPad.setOnCheckedChangeListener { _, v ->
            TvStore.setDevBool(prefs, RemotePrefs.PREF_FULLSCREEN_TOUCHPAD, v)
        }
        val switchTouchpadHaptic = findViewById<Switch>(R.id.switch_touchpad_haptic)
        switchTouchpadHaptic.isChecked = TvStore.devBool(prefs, RemotePrefs.PREF_TOUCHPAD_HAPTIC, false)
        switchTouchpadHaptic.setOnCheckedChangeListener { _, v ->
            TvStore.setDevBool(prefs, RemotePrefs.PREF_TOUCHPAD_HAPTIC, v)
        }
        val switchShowAirMouse = findViewById<Switch>(R.id.switch_show_air_mouse)
        val switchPcShowAirMouse = findViewById<Switch>(R.id.switch_pc_show_air_mouse)
        val tvAirMouseSens = findViewById<TextView>(R.id.tv_air_mouse_sensitivity_value)
        val tvPcAirMouseSens = findViewById<TextView>(R.id.tv_pc_air_mouse_sensitivity_value)
        fun refreshAirMouseSensLabels() {
            val cur = com.nic.lgpower.core.AirMouseEngine.getSensitivity(prefs, TvStore.activeId(prefs))
            val label = com.nic.lgpower.core.AirMouseEngine.sensitivityLabel(cur)
            tvAirMouseSens.text = label
            tvPcAirMouseSens.text = label
        }
        refreshAirMouseSensLabels()
        val openAirMousePicker = View.OnClickListener {
            val devId = TvStore.activeId(prefs)
            val cur = com.nic.lgpower.core.AirMouseEngine.getSensitivity(prefs, devId)
            val items = com.nic.lgpower.core.AirMouseEngine.SENSITIVITY_PRESETS.map { (v, label) ->
                Triple(v.toString(), label, kotlin.math.abs(v - cur) < 0.05f)
            }
            showPickerSheet(getString(R.string.air_mouse_sensitivity_title), items) { picked ->
                picked.toFloatOrNull()?.let { v ->
                    com.nic.lgpower.core.AirMouseEngine.setSensitivity(prefs, devId, v)
                    refreshAirMouseSensLabels()
                }
            }
        }
        findViewById<View>(R.id.row_air_mouse_sensitivity).setOnClickListener(openAirMousePicker)
        findViewById<View>(R.id.row_pc_air_mouse_sensitivity).setOnClickListener(openAirMousePicker)
        val switchSwipePadHaptic = findViewById<Switch>(R.id.switch_swipe_pad_haptic)
        switchSwipePadHaptic.isChecked = TvStore.devBool(prefs, RemotePrefs.PREF_SWIPE_PAD_HAPTIC, false)
        switchSwipePadHaptic.setOnCheckedChangeListener { _, v ->
            TvStore.setDevBool(prefs, RemotePrefs.PREF_SWIPE_PAD_HAPTIC, v)
        }
        val switchShowVolumeButtons = findViewById<Switch>(R.id.switch_show_volume_buttons)
        switchShowVolumeButtons.isChecked = TvStore.devBool(prefs, RemotePrefs.PREF_SHOW_VOLUME_BUTTONS, true)
        val switchVolumeSwipe = findViewById<Switch>(R.id.switch_volume_swipe)
        switchVolumeSwipe.isChecked = TvStore.devBool(prefs, RemotePrefs.PREF_VOLUME_SWIPE, true)
        switchVolumeSwipe.setOnCheckedChangeListener { _, v ->
            TvStore.setDevBool(prefs, RemotePrefs.PREF_VOLUME_SWIPE, v)
        }
        fun showVolumeSwipeRow(show: Boolean) {
            findViewById<View>(R.id.row_volume_swipe).visibility = if (show) View.VISIBLE else View.GONE
            syncCardDividers(findViewById(R.id.group_controls))
        }
        showVolumeSwipeRow(switchShowVolumeButtons.isChecked)
        switchShowVolumeButtons.setOnCheckedChangeListener { _, v ->
            TvStore.setDevBool(prefs, RemotePrefs.PREF_SHOW_VOLUME_BUTTONS, v)
            showVolumeSwipeRow(v)
        }
        val switchShowBrightnessSlider = findViewById<Switch>(R.id.switch_show_brightness_slider)
        switchShowBrightnessSlider.isChecked = TvStore.devBool(prefs, RemotePrefs.PREF_SHOW_BRIGHTNESS_SLIDER, true)
        val switchBrightnessSwipe = findViewById<Switch>(R.id.switch_brightness_swipe)
        switchBrightnessSwipe.isChecked = TvStore.devBool(prefs, RemotePrefs.PREF_BRIGHTNESS_SWIPE, true)
        switchBrightnessSwipe.setOnCheckedChangeListener { _, v ->
            TvStore.setDevBool(prefs, RemotePrefs.PREF_BRIGHTNESS_SWIPE, v)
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
            TvStore.setDevBool(prefs, RemotePrefs.PREF_SHOW_BRIGHTNESS_SLIDER, v)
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
            switchShowAirMouse,
            switchPcShowAirMouse,
            switchSwipePadHaptic,
            switchShowVolumeButtons,
            switchVolumeSwipe,
            switchShowBrightnessSlider,
            switchBrightnessSwipe,
            findViewById(R.id.switch_accent_ok_button),
            findViewById(R.id.switch_hdmi_auto_switch),
            findViewById(R.id.switch_pc_couch_mode),
        ).forEach { makeRowToggle(it) }
        switchKeepScreenOn.setOnCheckedChangeListener { sw, v ->
            if (!v) { prefs.edit().putBoolean("keep_screen_on", false).apply(); return@setOnCheckedChangeListener }
            if (prefs.getBoolean("keep_screen_on", false)) return@setOnCheckedChangeListener
            // A static remote left on for hours is exactly what burns in an OLED phone
            showWarningSheet(
                chipText = "SCREEN STAYS ON",
                title = getString(R.string.settings_oled_warning_title),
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
        adapter = AppGridAdapter(this) { chosen ->
            when {
                TvStore.activeIsAndroidTvFamily(prefs) -> shieldClient.saveShortcuts(chosen)
                TvStore.activeIsSamsung(prefs) -> samsungClient.saveShortcuts(chosen)
                TvStore.activeIsRoku(prefs) -> rokuClient.saveShortcuts(chosen)
                TvStore.activeIsFireTv(prefs) -> fireTvClient.saveShortcuts(chosen)
                TvStore.activeIsVizio(prefs) -> vizioClient.saveShortcuts(chosen)
                TvStore.activeIsSony(prefs) -> sonyClient.saveShortcuts(chosen)
                TvStore.activeIsKodi(prefs) -> kodiClient.saveShortcuts(chosen)
                else -> client.saveShortcuts(chosen)
            }
            updateSummary(chosen)
            val authHeader = if (TvStore.activeIsKodi(prefs)) kodiClient.authHeader() else null
            val lgOrigin = if (TvStore.activeIsLgTv(prefs)) client.tvIp.takeIf { it.isNotBlank() }?.let { "http://$it:3000" } else null
            AppExecutors.io {
                chosen.forEach { app ->
                    if (!app.iconUrl.isNullOrEmpty() && com.nic.lgpower.core.AppIconCache.loadCachedIcon(this, app.id) == null)
                        com.nic.lgpower.core.AppIconCache.cacheIcon(this, app.id, app.iconUrl, authHeader, lgOrigin)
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
        findViewById<TextView>(R.id.tv_current_version).text = getString(R.string.settings_installed_version_fmt, BuildConfig.VERSION_NAME)
        findViewById<View>(R.id.row_check_updates).setOnClickListener {
            AppUpdater.checkInteractive(this, prefs)
        }
        findViewById<View>(R.id.row_release_notes).setOnClickListener {
            showReleaseNotesDialog("Release notes", ReleaseNotes.all, "Close", markLatest = true)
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
        findViewById<View>(R.id.row_contact).setOnClickListener { ContactMail.open(this) }

        val switchDemoMode = findViewById<Switch>(R.id.switch_demo_mode)
        switchDemoMode.isChecked = com.nic.lgpower.core.DemoMode.isEnabled(prefs)
        switchDemoMode.setOnCheckedChangeListener { _, checked ->
            val count = com.nic.lgpower.core.DemoMode.setEnabled(prefs, checked)
            refreshSettingsInPlace()
            WidgetRenderer.refreshAllAsync(this)
            Toast.makeText(
                this,
                if (checked) "Preview mode on — added $count sample devices to your device list"
                else "Preview mode off — removed demo devices",
                Toast.LENGTH_SHORT,
            ).show()
        }
        findViewById<View>(R.id.row_demo_mode).setOnClickListener { switchDemoMode.toggle() }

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
            val currentStyle = RemotePrefs.getShortcutStyle(prefs)
            showPickerSheet(
                title = getString(R.string.settings_shortcut_style_title_fmt, active.name),
                items = listOf(
                    Triple(RemotePrefs.STYLE_ICONS, getString(R.string.settings_shortcut_style_icons_desc), currentStyle == RemotePrefs.STYLE_ICONS),
                    Triple(RemotePrefs.STYLE_BUTTONS, getString(R.string.settings_shortcut_style_buttons), currentStyle == RemotePrefs.STYLE_BUTTONS),
                )
            ) { choice ->
                TvStore.updateShortcutStyle(prefs, active.id, choice)
                refreshShortcutStyleLabel()
            }
        }

        fun downloadMissingIcons(apps: List<DeviceApp>, forDeviceId: String?) {
            val authHeader = if (TvStore.activeIsKodi(prefs)) kodiClient.authHeader() else null
            val lgOrigin = if (TvStore.activeIsLgTv(prefs)) client.tvIp.takeIf { it.isNotBlank() }?.let { "http://$it:3000" } else null
            val appCtx = applicationContext
            apps.forEach { app ->
                val url = app.iconUrl
                if (url.isNullOrEmpty()) return@forEach
                if (com.nic.lgpower.core.AppIconCache.loadCachedIconMemoryOnly(appCtx, app.id) != null) return@forEach
                AppExecutors.io {
                    if (isFinishing || isDestroyed || TvStore.activeId(prefs) != forDeviceId) return@io
                    if (com.nic.lgpower.core.AppIconCache.loadCachedIcon(appCtx, app.id) != null) return@io
                    com.nic.lgpower.core.AppIconCache.cacheIcon(appCtx, app.id, url, authHeader, lgOrigin)
                    runOnUiThread {
                        if (!isFinishing && !isDestroyed && TvStore.activeId(prefs) == forDeviceId) {
                            adapter.refreshItem(app.id)
                        }
                    }
                }
            }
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
                            Toast.makeText(this, getString(R.string.settings_no_apps_samsung), Toast.LENGTH_SHORT).show()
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
                            Toast.makeText(this, getString(R.string.settings_no_apps_roku), Toast.LENGTH_SHORT).show()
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
                            Toast.makeText(this, getString(R.string.settings_no_apps_sony), Toast.LENGTH_SHORT).show()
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
                        if (error != null) {
                            Toast.makeText(this, error, Toast.LENGTH_LONG).show()
                            return@runOnUiThread
                        }
                        if (addons.isEmpty()) {
                            Toast.makeText(this, getString(R.string.settings_no_addons_kodi), Toast.LENGTH_SHORT).show()
                            return@runOnUiThread
                        }
                        adapter.setApps(addons, adapter.selectedApps.ifEmpty { kodiClient.loadShortcuts() })
                        appsGrid.visibility = View.VISIBLE
                        updateSummary(adapter.selectedApps)
                        downloadMissingIcons(addons, requestDeviceId)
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
                        Toast.makeText(this, getString(R.string.settings_no_apps_tv), Toast.LENGTH_SHORT).show()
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

    // The whole row is the touch target; the Switch only draws state, so a tap on it reaches the row
    // once instead of toggling twice.
    internal fun makeRowToggle(sw: Switch) {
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
                val compat = androidx.core.view.accessibility.AccessibilityNodeInfoCompat.wrap(info)
                compat.className = Switch::class.java.name
                compat.isCheckable = true
                compat.isChecked = sw.isChecked
            }
        }
    }

    internal fun refreshWakeActionLabel() {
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
            "After waking the TV",
            options.map { Triple(keyOf(it), it.display, keyOf(it) == keyOf(current)) }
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
            R.id.switch_accent_ok_button,
            R.id.switch_pc_couch_mode,
            R.id.switch_hdmi_auto_switch,
            R.id.switch_mini_remote_enabled,
            R.id.switch_mini_remote_dpad,
            R.id.switch_qa_auto_hide_away,
            R.id.switch_bt_widget_keep_connected,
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
