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
import com.nic.lgpower.core.AppUpdater
import com.nic.lgpower.core.DeviceApp
import com.nic.lgpower.core.DeviceCapabilities
import com.nic.lgpower.core.HeadlessIdleReaper
import com.nic.lgpower.core.ReleaseNotes
import com.nic.lgpower.core.RemoteExtraButton
import com.nic.lgpower.core.TvStore
import com.nic.lgpower.devices.androidtv.PlayStoreMetadata
import com.nic.lgpower.devices.androidtv.ShieldAdbClient
import com.nic.lgpower.devices.androidtv.ShieldClient
import com.nic.lgpower.devices.androidtv.ShieldMouseClient
import com.nic.lgpower.devices.TvHdmiLink
import com.nic.lgpower.devices.pc.PcModePrefs
import com.nic.lgpower.devices.pc.PcShortcutStore
import com.nic.lgpower.devices.pc.WifiPcClient
import com.nic.lgpower.devices.roku.RokuClient
import com.nic.lgpower.devices.samsung.SamsungTvClient
import com.nic.lgpower.devices.smarthome.SmartDriverRegistry
import com.nic.lgpower.devices.smarthome.SmartHomeStore
import com.nic.lgpower.core.AppIconCache
import com.nic.lgpower.devices.webos.WakeAction
import com.nic.lgpower.quickaccess.NotificationMiniRemote
import com.nic.lgpower.quickaccess.QuickAccessPrefs
import com.nic.lgpower.core.RemotePrefs
import com.nic.lgpower.core.RightPill
import com.nic.lgpower.ui.pc.showPcAppPickerDialog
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
import com.nic.lgpower.ui.views.showExtraButtonsSheet
import com.nic.lgpower.ui.views.showPickerSheet
import com.nic.lgpower.ui.views.showWarningSheet
import com.nic.lgpower.ui.widgets.WidgetRenderer

// ── Per-device settings UI & shortcuts management extracted from SettingsActivity ──

internal fun SettingsActivity.refreshShortcutStyleLabel() {
    findViewById<TextView>(R.id.tv_shortcut_style).text = when (RemotePrefs.getShortcutStyle(prefs)) {
        RemotePrefs.STYLE_BUTTONS -> getString(R.string.settings_shortcut_style_buttons)
        else -> getString(R.string.settings_shortcut_style_icons_short)
    }
}

internal fun SettingsActivity.showAddManualShieldAppDialog() {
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
        .setTitle(if (isGenericAndroidTv) R.string.settings_add_android_tv_app else R.string.settings_add_shield_app)
        .setView(wrap)
        .setPositiveButton(R.string.common_add) { _, _ ->
            val rawName = nameField.text.toString().trim()
            val pkg = pkgField.text.toString().trim()
            if (pkg.isEmpty()) return@setPositiveButton
            val targetDeviceId = TvStore.activeId(prefs)
            AppExecutors.io {
                val meta = PlayStoreMetadata.fetch(pkg)
                val title = rawName.ifEmpty {
                    meta?.title ?: ShieldAdbClient.KNOWN_APPS[pkg]?.first ?: ShieldAdbClient.fallbackTitle(pkg)
                }
                val newApp = DeviceApp(pkg, title, meta?.iconUrl)
                newApp.iconUrl?.let { client.cacheIcon(newApp.id, it) }
                runOnUiThread {
                    if (isFinishing || isDestroyed || TvStore.activeId(prefs) != targetDeviceId) return@runOnUiThread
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
        .setNegativeButton(R.string.common_cancel, null)
        .create()
    dialog.window?.setBackgroundDrawable(android.graphics.drawable.GradientDrawable().apply {
        setColor(theme.surfaceBg); cornerRadius = 16 * d
    })
    dialog.show()
    dialog.findViewById<TextView>(androidx.appcompat.R.id.alertTitle)?.setTextColor(theme.primaryText)
    dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE)?.setTextColor(theme.btnAccentBg)
    dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_NEGATIVE)?.setTextColor(theme.secondaryText)
}

internal fun SettingsActivity.refreshDeviceSpecificUi() {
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
    val isFireTv = TvStore.activeIsFireTv(prefs)
    val isVizio = TvStore.activeIsVizio(prefs)
    val isSony = TvStore.activeIsSony(prefs)
    val isKodi = TvStore.activeIsKodi(prefs)
    val isPc = TvStore.activeIsPc(prefs)
    val isSmartHome = TvStore.activeIsSmartHome(prefs)
    val isLgTv = TvStore.activeIsLgTv(prefs)

    val devPrefix = activeDev.name.uppercase()
    findViewById<TextView>(R.id.tv_section_device_appearance).text = "$devPrefix · APPEARANCE"
    findViewById<TextView>(R.id.tv_section_controls).text = "$devPrefix · CONTROLS"
    findViewById<TextView>(R.id.tv_section_smart_home).text = "$devPrefix · SMART LIGHTS"
    findViewById<TextView>(R.id.tv_section_pc_controls).text = "$devPrefix · PC CONTROLS"
    findViewById<TextView>(R.id.tv_section_tv_hdmi_link).text = "$devPrefix · TV HDMI LINK"
    findViewById<TextView>(R.id.tv_section_shortcuts).text = when {
        isPc -> "$devPrefix · PC KEYBOARD SHORTCUTS"
        isKodi -> "$devPrefix · KODI ADD-ONS"
        else -> "$devPrefix · APP SHORTCUTS"
    }

    val caps = DeviceCapabilities.forDevice(activeDev)
    val isPcCouch = isPc && PcModePrefs.isCouchMode(prefs, activeDev.id)
    // Hide device-irrelevant Controls & Shortcuts rows so Settings stays clean for the active device
    val lgOnlyVis = if (isLgTv) View.VISIBLE else View.GONE
    val tvOrShieldVis = if ((isPc && !isPcCouch) || isSmartHome) View.GONE else View.VISIBLE
    val hasTouchpadVis = if (isPcCouch || (!isPc && caps.supportsPointerTouchpad)) View.VISIBLE else View.GONE
    val swipePadVis = if (caps.supportsSwipePad) View.VISIBLE else View.GONE
    val smartHomeVis = if (isSmartHome) View.VISIBLE else View.GONE
    val pcVis = if (isPc) View.VISIBLE else View.GONE
    val showHdmiLink = TvHdmiLink.supportsTvHdmiLink(activeDev, prefs)
    val hdmiLinkVis = if (showHdmiLink) View.VISIBLE else View.GONE
    val shortcutsSectionVis = if (isSmartHome) View.GONE else View.VISIBLE
    findViewById<View>(R.id.tv_section_controls).visibility = tvOrShieldVis
    findViewById<View>(R.id.group_controls).visibility = tvOrShieldVis
    findViewById<View>(R.id.tv_section_smart_home).visibility = smartHomeVis
    findViewById<View>(R.id.group_smart_home).visibility = smartHomeVis
    findViewById<View>(R.id.tv_section_pc_controls).visibility = pcVis
    findViewById<View>(R.id.group_pc_controls).visibility = pcVis
    findViewById<View>(R.id.tv_section_tv_hdmi_link).visibility = hdmiLinkVis
    findViewById<View>(R.id.group_tv_hdmi_link).visibility = hdmiLinkVis
    findViewById<View>(R.id.tv_section_shortcuts).visibility = shortcutsSectionVis
    findViewById<View>(R.id.group_shortcuts).visibility = shortcutsSectionVis
    findViewById<View>(R.id.row_channel_pill).visibility = lgOnlyVis
    findViewById<View>(R.id.row_wake_action).visibility = lgOnlyVis

    val isBrightnessMode = isLgTv && RightPill.get(prefs) != RightPill.CHANNEL
    val showBrightness = TvStore.devBool(prefs, RemotePrefs.PREF_SHOW_BRIGHTNESS_SLIDER, true)
    val showVolume = TvStore.devBool(prefs, RemotePrefs.PREF_SHOW_VOLUME_BUTTONS, true)
    val defaultNavPad = QuickAccessPrefs.getInAppPreferredPadMode(prefs, activeDev)

    findViewById<Switch>(R.id.switch_channel_pill).isChecked = RightPill.get(prefs) == RightPill.CHANNEL
    findViewById<TextView>(R.id.tv_default_nav_pad_value).text =
        QuickAccessPrefs.padModeFullLabel(defaultNavPad, caps)
    findViewById<Switch>(R.id.switch_fullscreen_touchpad).isChecked =
        TvStore.devBool(prefs, RemotePrefs.PREF_FULLSCREEN_TOUCHPAD, false)
    findViewById<Switch>(R.id.switch_touchpad_haptic).isChecked =
        TvStore.devBool(prefs, RemotePrefs.PREF_TOUCHPAD_HAPTIC, false)
    findViewById<Switch>(R.id.switch_swipe_pad_haptic).isChecked =
        TvStore.devBool(prefs, RemotePrefs.PREF_SWIPE_PAD_HAPTIC, false)
    findViewById<Switch>(R.id.switch_show_volume_buttons).isChecked = showVolume
    findViewById<Switch>(R.id.switch_volume_swipe).isChecked =
        TvStore.devBool(prefs, RemotePrefs.PREF_VOLUME_SWIPE, true)
    findViewById<Switch>(R.id.switch_show_brightness_slider).isChecked = showBrightness
    findViewById<Switch>(R.id.switch_brightness_swipe).isChecked =
        TvStore.devBool(prefs, RemotePrefs.PREF_BRIGHTNESS_SWIPE, true)
    refreshWakeActionLabel()

    val showBrightnessVis = if (isBrightnessMode) View.VISIBLE else View.GONE
    findViewById<View>(R.id.row_show_brightness_slider).visibility = showBrightnessVis
    val brightnessSwipeVis = if (isBrightnessMode && showBrightness) View.VISIBLE else View.GONE
    findViewById<View>(R.id.row_brightness_swipe).visibility = brightnessSwipeVis

    findViewById<View>(R.id.row_pad_instead_of_dpad).visibility =
        if (caps.supportsSwipePad || isPcCouch) View.VISIBLE else View.GONE
    findViewById<View>(R.id.row_fullscreen_touchpad).visibility =
        if (hasTouchpadVis == View.VISIBLE && defaultNavPad == QuickAccessPrefs.PadStartMode.DPAD) View.VISIBLE else View.GONE
    findViewById<View>(R.id.row_touchpad_haptic).visibility = hasTouchpadVis
    val gyroSupported = com.nic.lgpower.ui.gestures.AirMouseController.isSupported(this)
    // TVs/Shield configure Air Mouse under Controls & Gestures; PCs (both Trackpad and Couch Mode)
    // always configure it in one place under PC Controls & Features so it never appears twice.
    val hasTvAirMouse = gyroSupported && !isPc && hasTouchpadVis == View.VISIBLE
    val airMouseShown = com.nic.lgpower.core.AirMouseEngine.isEnabled(prefs, activeDev.id)
    val airSensLabel = com.nic.lgpower.core.AirMouseEngine.sensitivityLabel(
        com.nic.lgpower.core.AirMouseEngine.getSensitivity(prefs, activeDev.id)
    )

    val switchShowAir = findViewById<Switch>(R.id.switch_show_air_mouse)
    val switchPcShowAir = findViewById<Switch>(R.id.switch_pc_show_air_mouse)
    fun applyAirMouseRowVisibility(enabled: Boolean) {
        findViewById<View>(R.id.row_show_air_mouse).visibility =
            if (hasTvAirMouse) View.VISIBLE else View.GONE
        findViewById<View>(R.id.row_air_mouse_sensitivity).visibility =
            if (hasTvAirMouse && enabled) View.VISIBLE else View.GONE
        findViewById<View>(R.id.row_pc_show_air_mouse).visibility =
            if (gyroSupported && isPc) View.VISIBLE else View.GONE
        findViewById<View>(R.id.row_pc_air_mouse_sensitivity).visibility =
            if (gyroSupported && isPc && enabled) View.VISIBLE else View.GONE
        syncCardDividers(findViewById(R.id.group_controls))
        syncCardDividers(findViewById(R.id.group_pc_controls))
    }
    switchShowAir.setOnCheckedChangeListener(null)
    switchPcShowAir.setOnCheckedChangeListener(null)
    switchShowAir.isChecked = airMouseShown
    switchPcShowAir.isChecked = airMouseShown
    var syncingAirToggle = false
    val airToggleListener = android.widget.CompoundButton.OnCheckedChangeListener { _, checked ->
        if (syncingAirToggle) return@OnCheckedChangeListener
        syncingAirToggle = true
        try {
            com.nic.lgpower.core.AirMouseEngine.setEnabled(prefs, activeDev.id, checked)
            if (switchShowAir.isChecked != checked) switchShowAir.isChecked = checked
            if (switchPcShowAir.isChecked != checked) switchPcShowAir.isChecked = checked
            applyAirMouseRowVisibility(checked)
        } finally {
            syncingAirToggle = false
        }
    }
    switchShowAir.setOnCheckedChangeListener(airToggleListener)
    switchPcShowAir.setOnCheckedChangeListener(airToggleListener)
    findViewById<TextView>(R.id.tv_air_mouse_sensitivity_value).text = airSensLabel
    findViewById<TextView>(R.id.tv_pc_air_mouse_sensitivity_value).text = airSensLabel
    applyAirMouseRowVisibility(airMouseShown)
    findViewById<View>(R.id.row_swipe_pad_haptic).visibility = swipePadVis
    findViewById<View>(R.id.row_show_volume_buttons).visibility = tvOrShieldVis
    val volSwipeVis = if (tvOrShieldVis == View.VISIBLE && showVolume) View.VISIBLE else View.GONE
    findViewById<View>(R.id.row_volume_swipe).visibility = volSwipeVis
    val hasExtras = !isPc && RemoteExtraButton.availableFor(activeDev.type).isNotEmpty()
    val extraRow = findViewById<View>(R.id.row_extra_buttons)
    val extraVal = findViewById<TextView>(R.id.tv_extra_buttons_value)
    extraRow.visibility = if (hasExtras) View.VISIBLE else View.GONE
    if (hasExtras) {
        extraVal.text = RemoteExtraButton.summaryFor(prefs, activeDev.id, activeDev.type)
        extraRow.setOnClickListener {
            showExtraButtonsSheet(prefs, activeDev) {
                extraVal.text = RemoteExtraButton.summaryFor(prefs, activeDev.id, activeDev.type)
                hubController.refreshSummaries()
            }
        }
    }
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

    if (showHdmiLink) {
        val sourceId = activeDev.id
        fun refreshTvHdmiLinkCard() {
            // Keep row_pc_apps_picker hidden inside TV HDMI Link since App Shortcuts has its own Hub row
            findViewById<View>(R.id.row_pc_apps_picker).visibility = View.GONE

            val linkedTvId = TvHdmiLink.getLinkedTvId(prefs, sourceId)
            val linkableTvs = TvHdmiLink.linkableTvs(prefs, excludeDeviceId = sourceId)
            val linkedTv = linkableTvs.firstOrNull { it.id == linkedTvId }
            findViewById<TextView>(R.id.tv_hdmi_linked_tv_value).text = linkedTv?.name ?: getString(R.string.common_none)
            findViewById<View>(R.id.row_hdmi_linked_tv).setOnClickListener {
                val items = listOf(Triple("", getString(R.string.common_none), linkedTv == null)) +
                    linkableTvs.map { Triple(it.id, it.name, it.id == linkedTv?.id) }
                showPickerSheet(getString(R.string.settings_linked_tv_for_fmt, activeDev.name), items) { chosenId ->
                    val newTvId = chosenId.ifBlank { null }
                    TvHdmiLink.setLinkedTvId(prefs, sourceId, newTvId)
                    // Reset saved input if it isn't valid on the newly linked TV brand (e.g. LG AV_1 -> Samsung/Roku)
                    val newTv = linkableTvs.firstOrNull { it.id == newTvId }
                    if (newTv != null) {
                        val validIds = TvHdmiLink.inputChoicesForTv(this, newTv).map { it.first }
                        val savedInput = TvHdmiLink.getLinkedHdmiInput(prefs, sourceId)
                        if (savedInput !in validIds) {
                            TvHdmiLink.setLinkedHdmiInput(prefs, sourceId, validIds.firstOrNull() ?: "HDMI_1")
                        }
                    }
                    TvHdmiLink.resetAutoSwitchTracker()
                    refreshTvHdmiLinkCard()
                    hubController.refreshSummaries()
                }
            }

            val hasLinked = linkedTv != null
            findViewById<View>(R.id.row_hdmi_linked_input).visibility = if (hasLinked) View.VISIBLE else View.GONE
            findViewById<View>(R.id.row_hdmi_auto_switch).visibility = if (hasLinked) View.VISIBLE else View.GONE
            if (hasLinked) {
                val currentHdmi = TvHdmiLink.getLinkedHdmiInput(prefs, sourceId)
                val choices = TvHdmiLink.inputChoicesForTv(this, linkedTv)
                val currentLabel = choices.firstOrNull { it.first == currentHdmi }?.second
                    ?: TvHdmiLink.hdmiLabel(currentHdmi)
                findViewById<TextView>(R.id.tv_hdmi_linked_input_value).text = currentLabel
                findViewById<View>(R.id.row_hdmi_linked_input).setOnClickListener {
                    val items = choices.map { Triple(it.first, it.second, it.first == currentHdmi) }
                    showPickerSheet(getString(R.string.settings_hdmi_input_on_fmt, linkedTv.name), items) { chosenHdmi ->
                        TvHdmiLink.setLinkedHdmiInput(prefs, sourceId, chosenHdmi)
                        TvHdmiLink.resetAutoSwitchTracker()
                        refreshTvHdmiLinkCard()
                        hubController.refreshSummaries()
                    }
                }

                val autoSwitch = findViewById<Switch>(R.id.switch_hdmi_auto_switch)
                autoSwitch.setOnCheckedChangeListener(null)
                autoSwitch.isChecked = TvHdmiLink.isAutoSwitchHdmi(prefs, sourceId)
                autoSwitch.setOnCheckedChangeListener { _, checked ->
                    TvHdmiLink.setAutoSwitchHdmi(prefs, sourceId, checked)
                    if (checked) TvHdmiLink.resetAutoSwitchTracker()
                    hubController.refreshSummaries()
                }
            }
            syncCardDividers(findViewById(R.id.group_tv_hdmi_link))
        }
        refreshTvHdmiLinkCard()
    }

    if (isPc) {
        val pcId = activeDev.id
        val isWifiPc = TvStore.isWifiPc(activeDev)
        val wifiPc = WifiPcClient.getInstance(this)
        if (isWifiPc && !wifiPc.isConnectedTo(activeDev.ip)) {
            wifiPc.connect(activeDev.ip, activeDev.clientKey, activeDev.name)
        }

        if (isWifiPc) {
            fun refreshPcAppsCount() {
                val pinnedCount = wifiPc.loadShortcuts().size
                findViewById<TextView>(R.id.tv_pc_apps_count).text = getString(R.string.settings_pc_apps_pinned_fmt, pinnedCount)
            }
            refreshPcAppsCount()
            findViewById<View>(R.id.row_pc_apps_picker).setOnClickListener {
                showPcAppPickerDialog(this, wifiPc) {
                    refreshPcAppsCount()
                    hubController.refreshSummaries()
                    WidgetRenderer.refreshAllAsync(this)
                }
            }
        }

        // Standard Couch Remote layout toggle for PCs
        val couchSwitch = findViewById<Switch>(R.id.switch_pc_couch_mode)
        couchSwitch.setOnCheckedChangeListener(null)
        couchSwitch.isChecked = PcModePrefs.isCouchMode(prefs, pcId)
        couchSwitch.setOnCheckedChangeListener { _, checked ->
            PcModePrefs.setCouchMode(prefs, pcId, checked)
            refreshDeviceSpecificUi()
            hubController.refreshSummaries()
        }
        syncCardDividers(findViewById(R.id.group_pc_controls))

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
            showPickerSheet(getString(R.string.settings_pc_shortcut_size), items) { key ->
                val chosen = PcShortcutStore.ButtonSize.fromKey(key)
                PcShortcutStore.setButtonSize(prefs, chosen)
                findViewById<TextView>(R.id.tv_pc_shortcut_size).text = chosen.label
                refreshSettingsPcShortcuts()
            }
        }
        findViewById<View>(R.id.row_reset_pc_defaults).setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle(R.string.settings_reset_categories_title)
                .setMessage(
                    "Restore the default Top Bar, Media, Miscellaneous, Display, and Power categories " +
                        "(their original shortcuts, order, and visibility)?\n\n" +
                        "Your custom categories will be kept."
                )
                .setPositiveButton(R.string.common_reset) { _, _ ->
                    PcShortcutStore.resetDefaultCategories(prefs)
                    refreshSettingsPcShortcuts()
                    Toast.makeText(this, getString(R.string.settings_reset_categories_done), Toast.LENGTH_SHORT).show()
                }
                .setNegativeButton(R.string.common_cancel, null)
                .show()
        }
        refreshSettingsPcShortcuts()
        lastLoadedDeviceId = activeId
        return
    }

    findViewById<Button>(R.id.btn_load_apps).text = when {
        isShield -> getString(R.string.settings_load_apps_shield)
        isAndroidTv -> getString(R.string.settings_browse_apps_android_tv)
        isRoku -> getString(R.string.settings_load_channels_roku)
        isFireTv -> getString(R.string.settings_load_apps_fire_tv)
        isVizio -> getString(R.string.settings_browse_apps_vizio)
        isSony -> getString(R.string.settings_load_apps_sony)
        isKodi -> getString(R.string.settings_load_addons_kodi)
        else -> getString(R.string.settings_load_apps_from_tv)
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
        isFireTv -> {
            val saved = fireTvClient.loadShortcuts()
            ShieldAdbClient.seedAppColors(prefs, saved)
            saved
        }
        isVizio -> vizioClient.loadShortcuts()
        isSony -> sonyClient.loadShortcuts()
        isKodi -> kodiClient.loadShortcuts()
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
                    if (!url.isNullOrEmpty() && AppIconCache.loadCachedIcon(this, app.id) == null) {
                        AppIconCache.cacheIcon(this, app.id, url)
                    }
                }
                runOnUiThread {
                    if (!isFinishing && !isDestroyed && activeId == TvStore.activeId(prefs)) {
                        if (changed) {
                            adapter.setApps(enriched, enriched)
                            updateSummary(enriched)
                        } else {
                            enriched.forEach { adapter.refreshItem(it.id) }
                        }
                    }
                }
            }
        } else if (isKodi) {
            AppExecutors.io {
                val auth = kodiClient.authHeader()
                var freshUrls: Map<String, String?>? = null
                current.forEach { app ->
                    if (AppIconCache.loadCachedIcon(this, app.id) != null) return@forEach
                    var url = app.iconUrl
                    if (url.isNullOrBlank()) {
                        val urls = freshUrls ?: kodiClient.listAddons().first
                            .associate { it.id to it.iconUrl }
                            .also { freshUrls = it }
                        url = urls[app.id]
                    }
                    if (!url.isNullOrBlank() && AppIconCache.cacheIcon(this, app.id, url, auth) != null) {
                        runOnUiThread {
                            if (!isFinishing && !isDestroyed && activeId == TvStore.activeId(prefs)) {
                                adapter.refreshItem(app.id)
                            }
                        }
                    }
                }
            }
        }
    } else {
        adapter.setApps(emptyList(), emptyList())
        appsGrid.visibility = View.GONE
        tvShortcutsSummary.text = when {
            isShield -> getString(R.string.settings_no_shortcuts_shield)
            isAndroidTv -> getString(R.string.settings_no_shortcuts_android_tv)
            isRoku -> getString(R.string.settings_no_shortcuts_roku)
            isFireTv -> getString(R.string.settings_no_shortcuts_fire_tv)
            isVizio -> getString(R.string.settings_no_shortcuts_vizio)
            isSony -> getString(R.string.settings_no_shortcuts_sony)
            isKodi -> getString(R.string.settings_no_addons_kodi_empty)
            else -> getString(R.string.settings_no_shortcuts_tv)
        }
    }
}

internal fun SettingsActivity.refreshSettingsPcShortcuts() {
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
