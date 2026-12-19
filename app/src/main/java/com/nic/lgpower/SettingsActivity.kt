package com.nic.lgpower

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

class SettingsActivity : AppCompatActivity() {

    private val prefs  by lazy { getSharedPreferences("webos", MODE_PRIVATE) }
    private val client by lazy { WebOsClient(this) }
    private val samsungClient by lazy { SamsungTvClient(this) }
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

    private lateinit var tvsList:            RecyclerView
    private lateinit var tvsAdapter:         DeviceOrderAdapter
    private lateinit var tvShortcutsSummary: TextView
    private lateinit var appsGrid:           RecyclerView
    private lateinit var adapter:            AppGridAdapter

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)
        SystemBars.applyTo(this, findViewById(R.id.settings_root), ThemeManager.getActiveTheme(this).windowBg)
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
        val switchPad = findViewById<Switch>(R.id.switch_pad_instead_of_dpad)
        switchPad.isChecked = TvStore.devBool(prefs, MainActivity.PREF_PAD_INSTEAD_OF_DPAD, false)
        val switchFullscreenPad = findViewById<Switch>(R.id.switch_fullscreen_touchpad)
        switchFullscreenPad.isChecked = TvStore.devBool(prefs, MainActivity.PREF_FULLSCREEN_TOUCHPAD, false)
        fun refreshFullscreenPadRow() {
            val hasTouchpad = !TvStore.activeIsPc(prefs) && !TvStore.activeIsSamsung(prefs) && !TvStore.activeIsAndroidTv(prefs)
            findViewById<View>(R.id.row_fullscreen_touchpad).visibility =
                if (hasTouchpad && !switchPad.isChecked) View.VISIBLE else View.GONE
            syncCardDividers(findViewById(R.id.group_controls))
        }
        switchPad.setOnCheckedChangeListener { _, v ->
            TvStore.setDevBool(prefs, MainActivity.PREF_PAD_INSTEAD_OF_DPAD, v)
            refreshFullscreenPadRow()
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
            switchPad,
            switchFullscreenPad,
            switchTouchpadHaptic,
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

        findViewById<View>(R.id.row_service_wifi).setOnClickListener {
            startActivity(android.content.Intent(this, ServiceMenuWifiActivity::class.java))
        }
        // The IR page does nothing on a phone without a blaster, so the row is not offered there
        val hasIr = (getSystemService(CONSUMER_IR_SERVICE) as? android.hardware.ConsumerIrManager)
            ?.hasIrEmitter() == true
        val irVisibility = if (hasIr) View.VISIBLE else View.GONE
        findViewById<View>(R.id.divider_service_ir).visibility = irVisibility
        findViewById<View>(R.id.row_service_ir).apply {
            visibility = irVisibility
            setOnClickListener {
                startActivity(android.content.Intent(this@SettingsActivity, ServiceRemoteActivity::class.java))
            }
        }

        findViewById<TextView>(R.id.tv_app_status).text =
            "Version ${BuildConfig.VERSION_NAME} · free, open source, no ads"
        // The tour runs on the remote itself, so hand back to it
        findViewById<View>(R.id.row_tour).setOnClickListener {
            prefs.edit().putBoolean("tour_pending", true).apply()
            finish()
        }
        findViewById<TextView>(R.id.tv_current_version).text = "Installed: v${BuildConfig.VERSION_NAME}"
        findViewById<View>(R.id.row_check_updates).setOnClickListener {
            AppUpdater.checkInteractive(this, prefs)
        }
        findViewById<View>(R.id.row_release_notes).setOnClickListener {
            showReleaseNotesDialog("Release notes", ReleaseNotes.all, "Close", markLatest = true)
        }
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
        findViewById<View>(R.id.row_conn_report).setOnClickListener { showConnReportSheet(client) }
        // Hidden: a long press on the app header opens the keyboard test
        findViewById<View>(R.id.row_app_header).setOnLongClickListener {
            it.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
            startActivity(android.content.Intent(this, KeyboardTestActivity::class.java))
            true
        }

        // Theme picker & per-device appearance settings
        refreshThemeLabel()
        refreshDeviceProfileSwitcher()
        refreshDeviceAppearanceRows()
        findViewById<View>(R.id.row_theme).setOnClickListener { openThemePicker() }
        findViewById<View>(R.id.row_create_theme).setOnClickListener {
            openThemeEditor(baseId = ThemeManager.getActiveThemeId(this), editId = null)
        }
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
        val isPc = TvStore.activeIsPc(prefs)
        val isSmartHome = TvStore.activeIsSmartHome(prefs)
        val isLgTv = TvStore.activeIsLgTv(prefs)

        val devPrefix = activeDev.name.uppercase()
        findViewById<TextView>(R.id.tv_section_device_appearance).text = "$devPrefix · APPEARANCE"
        findViewById<TextView>(R.id.tv_section_controls).text = "$devPrefix · CONTROLS"
        findViewById<TextView>(R.id.tv_section_smart_home).text = "$devPrefix · SMART LIGHTS"
        findViewById<TextView>(R.id.tv_section_pc_experimental).text = "$devPrefix · EXPERIMENTAL (DEV)"
        findViewById<TextView>(R.id.tv_section_shortcuts).text =
            if (isPc) "$devPrefix · PC KEYBOARD SHORTCUTS" else "$devPrefix · APP SHORTCUTS"
        findViewById<TextView>(R.id.tv_section_advanced).text = "$devPrefix · ADVANCED"

        val isPcCouch = isPc && PcExperimental.isCouchMode(prefs, activeDev.id)
        // Hide device-irrelevant Controls, Shortcuts & Advanced rows so Settings stays clean for the active device
        val lgOnlyVis = if (isLgTv) View.VISIBLE else View.GONE
        val tvOrShieldVis = if ((isPc && !isPcCouch) || isSmartHome) View.GONE else View.VISIBLE
        val hasTouchpadVis = if ((isPc && !isPcCouch) || isSmartHome || isSamsung || isAndroidTv) View.GONE else View.VISIBLE
        val smartHomeVis = if (isSmartHome) View.VISIBLE else View.GONE
        val pcExpVis = if (isPc) View.VISIBLE else View.GONE
        val shortcutsSectionVis = if (isSmartHome) View.GONE else View.VISIBLE
        findViewById<View>(R.id.tv_section_controls).visibility = tvOrShieldVis
        findViewById<View>(R.id.group_controls).visibility = tvOrShieldVis
        findViewById<View>(R.id.tv_section_smart_home).visibility = smartHomeVis
        findViewById<View>(R.id.group_smart_home).visibility = smartHomeVis
        findViewById<View>(R.id.tv_section_pc_experimental).visibility = pcExpVis
        findViewById<View>(R.id.group_pc_experimental).visibility = pcExpVis
        findViewById<View>(R.id.tv_section_shortcuts).visibility = shortcutsSectionVis
        findViewById<View>(R.id.group_shortcuts).visibility = shortcutsSectionVis
        findViewById<View>(R.id.row_channel_pill).visibility = lgOnlyVis
        findViewById<View>(R.id.row_wake_action).visibility = lgOnlyVis
        findViewById<View>(R.id.tv_section_advanced).visibility = lgOnlyVis
        findViewById<View>(R.id.group_advanced).visibility = lgOnlyVis

        val isBrightnessMode = isLgTv && RightPill.get(prefs) != RightPill.CHANNEL
        val showBrightness = TvStore.devBool(prefs, MainActivity.PREF_SHOW_BRIGHTNESS_SLIDER, true)
        val showVolume = TvStore.devBool(prefs, MainActivity.PREF_SHOW_VOLUME_BUTTONS, true)
        val padInstead = TvStore.devBool(prefs, MainActivity.PREF_PAD_INSTEAD_OF_DPAD, false)

        findViewById<Switch>(R.id.switch_channel_pill).isChecked = RightPill.get(prefs) == RightPill.CHANNEL
        findViewById<Switch>(R.id.switch_pad_instead_of_dpad).isChecked = padInstead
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

        findViewById<View>(R.id.row_pad_instead_of_dpad).visibility = hasTouchpadVis
        findViewById<View>(R.id.row_fullscreen_touchpad).visibility =
            if (hasTouchpadVis == View.VISIBLE && !padInstead) View.VISIBLE else View.GONE
        findViewById<View>(R.id.row_touchpad_haptic).visibility = hasTouchpadVis
        findViewById<View>(R.id.row_swipe_pad_haptic).visibility = tvOrShieldVis
        findViewById<View>(R.id.row_show_volume_buttons).visibility = tvOrShieldVis
        val volSwipeVis = if (!isPc && !isSmartHome && showVolume) View.VISIBLE else View.GONE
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

            fun refreshPcExperimentalCard() {
                val expEnabled = PcExperimental.isExperimentalEnabled(prefs, pcId)
                val expSwitch = findViewById<Switch>(R.id.switch_pc_experimental_enable)
                expSwitch.setOnCheckedChangeListener(null)
                expSwitch.isChecked = expEnabled
                expSwitch.setOnCheckedChangeListener { _, checked ->
                    PcExperimental.setExperimentalEnabled(prefs, pcId, checked)
                    refreshDeviceSpecificUi()
                }

                val subVis = if (expEnabled) View.VISIBLE else View.GONE
                findViewById<View>(R.id.row_pc_couch_mode).visibility = subVis
                findViewById<View>(R.id.row_pc_apps_picker).visibility = if (expEnabled && isWifiPc) View.VISIBLE else View.GONE
                findViewById<View>(R.id.row_pc_linked_tv).visibility = subVis

                if (expEnabled) {
                    val couchSwitch = findViewById<Switch>(R.id.switch_pc_couch_mode)
                    couchSwitch.setOnCheckedChangeListener(null)
                    couchSwitch.isChecked = PcExperimental.isCouchMode(prefs, pcId)
                    couchSwitch.setOnCheckedChangeListener { _, checked ->
                        PcExperimental.setCouchMode(prefs, pcId, checked)
                        refreshDeviceSpecificUi()
                    }

                    val pinnedCount = if (isWifiPc) wifiPc.loadShortcuts().size else 0
                    findViewById<TextView>(R.id.tv_pc_apps_count).text = "$pinnedCount/8 pinned"
                    findViewById<View>(R.id.row_pc_apps_picker).setOnClickListener {
                        PcExperimental.showPcAppPickerDialog(this, wifiPc) { refreshPcExperimentalCard() }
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
                            refreshPcExperimentalCard()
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
                                refreshPcExperimentalCard()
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
                } else {
                    findViewById<View>(R.id.row_pc_linked_hdmi).visibility = View.GONE
                    findViewById<View>(R.id.row_pc_auto_hdmi).visibility = View.GONE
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
                showPcOrganizeShortcutsSheet(prefs) { refreshSettingsPcShortcuts() }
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

    private var pendingThemeRefresh = false
    private var appliedVisualSig = ""

    private fun syncCardDividers(card: android.view.ViewGroup) {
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
        val subtitle = findViewById<TextView>(R.id.tv_device_scope_subtitle)
        val active = TvStore.active(prefs)
        if (active == null) {
            scroll.visibility = View.GONE
            return
        }
        val kind = when {
            TvStore.isSmartHome(active) -> "Smart Lights"
            TvStore.isWifiPc(active) -> "Wi-Fi PC"
            TvStore.isBtPc(active) -> "Bluetooth PC"
            TvStore.isShield(active) -> "NVIDIA Shield"
            TvStore.isAndroidTv(active) -> "Android TV"
            TvStore.isSamsung(active) -> "Samsung TV"
            else -> "LG TV"
        }
        subtitle?.text = if (devices.size > 1) {
            "Editing ${active.name} ($kind) — tap another device to switch"
        } else {
            "Applies only to ${active.name} ($kind)"
        }
        if (devices.size <= 1) {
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
            add(Triple("__create", "Create custom theme…", false))
        }
        showPickerSheet("${active.name} Theme", items) { picked ->
            if (picked == "__create") {
                pendingThemeRefresh = true
                startActivity(android.content.Intent(this, ThemeEditorActivity::class.java).apply {
                    putExtra(ThemeEditorActivity.EXTRA_BASE_ID, active.themeId ?: globalId)
                    putExtra(ThemeEditorActivity.EXTRA_ASSIGN_DEVICE_ID, active.id)
                })
                return@showPickerSheet
            }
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
            onLongPress = { id -> showThemeActions(id) }
        ) { id ->
            ThemeManager.setActiveThemeId(this, id)
            refreshSettingsInPlace()
        }
    }

    /** Long-press a theme to duplicate it, or edit/delete it if it's custom. */
    private fun showThemeActions(id: String) {
        val theme = ThemeManager.listThemes(this).firstOrNull { it.id == id } ?: return
        val actions = buildList {
            add(Triple("duplicate", "Duplicate", false))
            if (theme.editable) {
                add(Triple("edit", "Edit", false))
                add(Triple("delete", "Delete", false))
            }
        }
        showPickerSheet(theme.name, actions) { action ->
            when (action) {
                "duplicate" -> openThemeEditor(baseId = id, editId = null)
                "edit"      -> openThemeEditor(baseId = id, editId = id)
                "delete"    -> {
                    ThemeManager.deleteCustom(this, id)
                    refreshSettingsInPlace()
                }
            }
        }
    }

    private fun openThemeEditor(baseId: String, editId: String?) {
        pendingThemeRefresh = true
        startActivity(android.content.Intent(this, ThemeEditorActivity::class.java).apply {
            putExtra(ThemeEditorActivity.EXTRA_BASE_ID, baseId)
            if (editId != null) putExtra(ThemeEditorActivity.EXTRA_EDIT_ID, editId)
        })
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
    }

    override fun onResume() {
        super.onResume()
        val sig = ThemeManager.getActiveVisualSignature(this)
        if (pendingThemeRefresh || (appliedVisualSig.isNotEmpty() && appliedVisualSig != sig)) {
            pendingThemeRefresh = false
            refreshSettingsInPlace()
        } else {
            refreshTvRows()
            refreshThemeLabel()
            refreshDeviceAccentSummary()
            refreshDeviceSpecificUi()
        }
        if (prefs.getBoolean(Tour.PREF_SETTINGS, false)) {
            prefs.edit().putBoolean(Tour.PREF_SETTINGS, false).apply()
            val tourKind = when {
                TvStore.activeIsSmartHome(prefs) -> Tour.DeviceKind.SMART_HOME
                TvStore.activeIsWifiPc(prefs) -> Tour.DeviceKind.WIFI_PC
                TvStore.activeIsPc(prefs) -> Tour.DeviceKind.BLUETOOTH_PC
                TvStore.activeIsAndroidTv(prefs) -> Tour.DeviceKind.ANDROID_TV
                TvStore.activeIsShield(prefs) -> Tour.DeviceKind.SHIELD
                TvStore.activeIsSamsung(prefs) -> Tour.DeviceKind.SAMSUNG_TV
                else -> Tour.DeviceKind.LG_TV
            }
            findViewById<View>(R.id.settings_root).postDelayed({
                if (!isFinishing) showSpotlightTour(Tour.settingsSteps(tourKind))
            }, 450)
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
            R.id.switch_pad_instead_of_dpad,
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
        ).forEach { id ->
            val sw = findViewById<Switch>(id) ?: return@forEach
            sw.trackTintList = trackCsl
            sw.thumbTintList = thumbCsl
        }
        val chevronTint = if (theme.statusBarLightIcons) 0xFFAAAAAA.toInt() else 0xFF555555.toInt()
        findViewById<Button>(R.id.btn_load_apps)
            ?.compoundDrawableTintList = ColorStateList.valueOf(chevronTint)
        findViewById<TextView>(R.id.btn_edit_active_device)?.setTextColor(
            ThemeManager.getActiveAccentColor(this) ?: theme.btnAccentBg
        )
    }

    private fun setupDeviceOrderList() {
        tvsList = findViewById(R.id.tvs_list)
        lateinit var tvDragHelper: ItemTouchHelper
        tvsAdapter = DeviceOrderAdapter(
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

    private inner class DeviceOrderAdapter(
        private val onStartDrag: (RecyclerView.ViewHolder) -> Unit,
        private val onClick: (TvStore.Tv) -> Unit,
        private val onTogglePillVisibility: (TvStore.Tv) -> Unit,
        private val onOrderChanged: (List<String>) -> Unit,
    ) : RecyclerView.Adapter<DeviceOrderAdapter.Holder>() {

        private val items = ArrayList<TvStore.Tv>()
        private var activeId: String? = null
        private var theme: ThemeConfig = ThemeManager.getActiveTheme(this@SettingsActivity)
        private var orderDirty = false

        inner class Holder(
            val container: android.widget.LinearLayout,
            val row: android.widget.LinearLayout,
            val handle: TextView,
            val badge: android.widget.ImageView,
            val title: TextView,
            val subtitle: TextView,
            val inUse: TextView,
            val pillEye: android.widget.ImageButton,
            val chevron: android.widget.ImageView,
            val divider: View,
        ) : RecyclerView.ViewHolder(container)

        fun submit(devices: List<TvStore.Tv>, activeId: String?, theme: ThemeConfig) {
            this.items.clear()
            this.items.addAll(devices)
            this.activeId = activeId
            this.theme = theme
            this.orderDirty = false
            notifyDataSetChanged()
        }

        fun moveItem(from: Int, to: Int) {
            if (from !in items.indices || to !in items.indices) return
            val moved = items.removeAt(from)
            items.add(to, moved)
            orderDirty = true
            notifyItemMoved(from, to)
            onOrderChanged(items.map { it.id })
        }

        fun commitOrder() {
            if (!orderDirty) return
            orderDirty = false
            onOrderChanged(items.map { it.id })
        }

        override fun getItemCount(): Int = items.size

        @android.annotation.SuppressLint("ClickableViewAccessibility")
        override fun onCreateViewHolder(parent: android.view.ViewGroup, viewType: Int): Holder {
            val d = resources.displayMetrics.density
            val container = android.widget.LinearLayout(this@SettingsActivity).apply {
                orientation = android.widget.LinearLayout.VERTICAL
                layoutParams = RecyclerView.LayoutParams(
                    RecyclerView.LayoutParams.MATCH_PARENT,
                    RecyclerView.LayoutParams.WRAP_CONTENT,
                )
            }
            val row = android.widget.LinearLayout(this@SettingsActivity).apply {
                orientation = android.widget.LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
                setPadding((12 * d).toInt(), 0, (12 * d).toInt(), 0)
                layoutParams = android.widget.LinearLayout.LayoutParams(
                    android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                    (56 * d).toInt(),
                )
                isClickable = true
                isFocusable = true
                val out = android.util.TypedValue()
                getTheme().resolveAttribute(android.R.attr.selectableItemBackground, out, true)
                setBackgroundResource(out.resourceId)
            }
            val handle = TextView(this@SettingsActivity).apply {
                text = "≡"
                textSize = 20f
                gravity = android.view.Gravity.CENTER
                contentDescription = "Drag to reorder"
                layoutParams = android.widget.LinearLayout.LayoutParams(
                    (32 * d).toInt(),
                    android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                ).also { it.marginEnd = (4 * d).toInt() }
            }
            val badge = android.widget.ImageView(this@SettingsActivity).apply {
                val pad = (6 * d).toInt()
                setPadding(pad, pad, pad, pad)
                layoutParams = android.widget.LinearLayout.LayoutParams(
                    (28 * d).toInt(),
                    (28 * d).toInt(),
                ).also { it.marginEnd = (12 * d).toInt() }
            }
            val title = TextView(this@SettingsActivity).apply { textSize = 15f }
            val subtitle = TextView(this@SettingsActivity).apply { textSize = 12f }
            val textCol = android.widget.LinearLayout(this@SettingsActivity).apply {
                orientation = android.widget.LinearLayout.VERTICAL
                layoutParams = android.widget.LinearLayout.LayoutParams(
                    0,
                    android.widget.LinearLayout.LayoutParams.WRAP_CONTENT,
                    1f,
                )
                addView(title)
                addView(subtitle)
            }
            val inUse = TextView(this@SettingsActivity).apply {
                text = "In use"
                textSize = 12f
                setPadding(0, 0, (4 * d).toInt(), 0)
            }
            val pillEye = android.widget.ImageButton(this@SettingsActivity).apply {
                val pad = (7 * d).toInt()
                setPadding(pad, pad, pad, pad)
                scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
                background = null
                layoutParams = android.widget.LinearLayout.LayoutParams(
                    (34 * d).toInt(),
                    (34 * d).toInt(),
                ).also { it.marginEnd = (4 * d).toInt() }
            }
            val chevron = android.widget.ImageView(this@SettingsActivity).apply {
                setImageResource(R.drawable.ic_chevron_right)
                layoutParams = android.widget.LinearLayout.LayoutParams((16 * d).toInt(), (16 * d).toInt())
            }
            row.addView(handle)
            row.addView(badge)
            row.addView(textCol)
            row.addView(inUse)
            row.addView(pillEye)
            row.addView(chevron)
            val divider = View(this@SettingsActivity).apply {
                layoutParams = android.widget.LinearLayout.LayoutParams(
                    android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                    1,
                ).also { it.marginStart = (16 * d).toInt() }
            }
            container.addView(row)
            container.addView(divider)
            val vh = Holder(container, row, handle, badge, title, subtitle, inUse, pillEye, chevron, divider)
            handle.setOnTouchListener { _, event ->
                if (event.actionMasked == android.view.MotionEvent.ACTION_DOWN && items.size > 1) {
                    onStartDrag(vh)
                    true
                } else {
                    false
                }
            }
            return vh
        }

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val tv = items[position]
            val d = resources.displayMetrics.density
            val isBtPc = TvStore.isBtPc(tv)
            val isWifiPc = TvStore.isWifiPc(tv)
            val isSmartHome = TvStore.isSmartHome(tv)
            val showHandle = items.size > 1
            holder.handle.visibility = if (showHandle) View.VISIBLE else View.GONE
            holder.handle.setTextColor(ColorUtil.withAlpha(theme.secondaryText, 0xAA))
            holder.row.setPadding(
                if (showHandle) (8 * d).toInt() else (16 * d).toInt(),
                0,
                (12 * d).toInt(),
                0,
            )

            val devAccent = TvStore.effectiveAccent(tv)
            val badgeTint = devAccent ?: when {
                isSmartHome -> 0xFFF59E0B.toInt()
                isWifiPc -> 0xFF34C759.toInt()
                isBtPc -> 0xFF5AC8FA.toInt()
                else -> theme.secondaryText
            }
            holder.badge.setImageResource(
                when {
                    isSmartHome -> R.drawable.ic_lightbulb
                    isBtPc -> R.drawable.ic_transport_bluetooth
                    else -> R.drawable.ic_transport_wifi
                }
            )
            holder.badge.imageTintList = ColorStateList.valueOf(badgeTint)
            holder.badge.background = GradientDrawable().apply {
                cornerRadius = 8f * d
                setColor(ColorUtil.withAlpha(badgeTint, 0x26))
            }

            holder.title.text = tv.name
            holder.title.setTextColor(theme.primaryText)
            val kind = when {
                isSmartHome -> "Smart Lights"
                isWifiPc -> "Wi-Fi PC"
                isBtPc -> "Bluetooth PC"
                TvStore.isShield(tv) -> "NVIDIA Shield"
                TvStore.isAndroidTv(tv) -> "Android TV"
                TvStore.isSamsung(tv) -> "Samsung TV"
                else -> "LG TV"
            }
            val themeSuffix = tv.themeId?.let { ThemeManager.getThemeById(this@SettingsActivity, it)?.name }
                ?.let { " · $it" } ?: ""
            val hiddenSuffix = if (tv.hiddenFromPills) " · hidden from bar" else ""
            val ipPart = if (tv.ip.isBlank() || isSmartHome) "" else " · ${tv.ip}"
            holder.subtitle.text = "$kind$ipPart$themeSuffix$hiddenSuffix"
            holder.subtitle.setTextColor(theme.secondaryText)

            holder.inUse.visibility = if (tv.id == activeId) View.VISIBLE else View.GONE
            holder.inUse.setTextColor(devAccent ?: theme.btnAccentBg)

            // 1-tap eye toggle to show or hide this device on the top remote pill bar (when 2+ devices exist)
            holder.pillEye.visibility = if (items.size > 1) View.VISIBLE else View.GONE
            holder.pillEye.setImageResource(
                if (tv.hiddenFromPills) R.drawable.ic_visibility_off else R.drawable.ic_visibility
            )
            val eyeTint = if (tv.hiddenFromPills) {
                ColorUtil.withAlpha(theme.secondaryText, 0x77)
            } else {
                devAccent ?: theme.secondaryText
            }
            holder.pillEye.imageTintList = ColorStateList.valueOf(eyeTint)
            holder.pillEye.contentDescription = if (tv.hiddenFromPills) {
                "Hidden from device pill bar. Tap to show."
            } else {
                "Shown on device pill bar. Tap to hide."
            }
            holder.pillEye.setOnClickListener {
                it.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY)
                onTogglePillVisibility(tv)
            }

            holder.chevron.imageTintList = ColorStateList.valueOf(
                if (theme.statusBarLightIcons) 0xFFAAAAAA.toInt() else 0xFF555555.toInt()
            )
            holder.divider.setBackgroundColor(theme.divider)
            holder.row.setOnClickListener { onClick(tv) }
        }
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
