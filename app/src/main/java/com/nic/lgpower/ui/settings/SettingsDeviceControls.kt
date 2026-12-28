package com.nic.lgpower.ui.settings

import com.nic.lgpower.ui.label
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
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.nic.lgpower.BuildConfig
import com.nic.lgpower.R
import com.nic.lgpower.core.AppExecutors
import com.nic.lgpower.core.update.AppUpdater
import com.nic.lgpower.core.DeviceApp
import com.nic.lgpower.core.DeviceCapabilities
import com.nic.lgpower.core.HeadlessIdleReaper
import com.nic.lgpower.core.update.ReleaseNotes
import com.nic.lgpower.core.RemoteExtraButton
import com.nic.lgpower.core.TvStore
import com.nic.lgpower.devices.androidtv.ShieldAdbClient
import com.nic.lgpower.devices.androidtv.ShieldClient
import com.nic.lgpower.devices.androidtv.ShieldMouseClient
import com.nic.lgpower.devices.common.TvHdmiLink
import com.nic.lgpower.devices.pc.PcModePrefs
import com.nic.lgpower.devices.pc.PcShortcutStore
import com.nic.lgpower.devices.pc.WifiPcClient
import com.nic.lgpower.devices.roku.RokuClient
import com.nic.lgpower.devices.smarthome.SmartDriverRegistry
import com.nic.lgpower.devices.smarthome.SmartHomeStore
import com.nic.lgpower.core.cache.AppIconCache
import com.nic.lgpower.devices.webos.WakeAction
import com.nic.lgpower.quickaccess.NotificationMiniRemote
import com.nic.lgpower.quickaccess.QuickAccessPrefs
import com.nic.lgpower.core.RemotePrefs
import com.nic.lgpower.core.RightPill
import com.nic.lgpower.ui.pc.showPcAppPickerDialog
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
import com.nic.lgpower.ui.views.showExtraButtonsSheet
import com.nic.lgpower.ui.views.showPickerSheet
import com.nic.lgpower.ui.views.showWarningSheet
import com.nic.lgpower.ui.widgets.WidgetRenderer

// ── Per-device settings UI & shortcuts management extracted from SettingsActivity ──

internal fun SettingsActivity.refreshShortcutStyleToggle() {
    val sw = findViewById<Switch>(R.id.switch_shortcut_style) ?: return
    sw.setOnCheckedChangeListener(null)
    sw.isChecked = RemotePrefs.getShortcutStyle(prefs) == RemotePrefs.STYLE_BUTTONS
    sw.setOnCheckedChangeListener { _, checked ->
        val active = TvStore.active(prefs) ?: return@setOnCheckedChangeListener
        val style = if (checked) RemotePrefs.STYLE_BUTTONS else RemotePrefs.STYLE_ICONS
        TvStore.updateShortcutStyle(prefs, active.id, style)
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
    val isAppleTv = TvStore.activeIsAppleTv(prefs)
    val nameField = styledField(getString(R.string.settings_shield_app_name_hint))
    val pkgField = styledField(
        getString(
            when {
                isAppleTv -> R.string.settings_apple_tv_app_pkg_hint
                isGenericAndroidTv -> R.string.settings_android_tv_app_pkg_hint
                else -> R.string.settings_shield_app_pkg_hint
            },
        ),
    )
    wrap.addView(pkgField)
    wrap.addView(nameField, android.widget.LinearLayout.LayoutParams(
        android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
        android.widget.LinearLayout.LayoutParams.WRAP_CONTENT
    ).apply { topMargin = (10 * d).toInt() })

    val dialog = AlertDialog.Builder(this)
        .setTitle(R.string.settings_add_app_manually)
        .setView(wrap)
        .setPositiveButton(R.string.common_add) { _, _ ->
            val rawName = nameField.text.toString().trim()
            val pkg = pkgField.text.toString().trim()
            if (pkg.isEmpty()) return@setPositiveButton
            val targetDeviceId = TvStore.activeId(prefs)
            AppExecutors.io {
                val installedMatch = if (isAppleTv) {
                    val activeAtv = TvStore.active(prefs)
                    if (activeAtv != null) {
                        com.nic.lgpower.devices.appletv.AppleTvDriver.listApps(this, prefs, activeAtv)
                            .first.firstOrNull { it.id == pkg }
                    } else null
                } else if (!isGenericAndroidTv && shieldClient.isServicePaired()) {
                    shieldClient.listApps().firstOrNull { it.id == pkg }
                } else {
                    null
                }
                val title = rawName.ifEmpty {
                    installedMatch?.title ?: ShieldAdbClient.KNOWN_APPS[pkg]?.first ?: ShieldAdbClient.fallbackTitle(pkg)
                }
                val newApp = DeviceApp(pkg, title, installedMatch?.iconUrl)
                newApp.iconUrl?.let { AppIconCache.cacheIcon(this, newApp.id, it) }
                runOnUiThread {
                    if (isFinishing || isDestroyed || TvStore.activeId(prefs) != targetDeviceId) return@runOnUiThread
                    val current = adapter.selectedApps.ifEmpty {
                        if (isAppleTv) com.nic.lgpower.devices.common.DeviceShortcutStore.loadActive(prefs)
                        else shieldClient.loadShortcuts()
                    }.toMutableList()
                    if (current.none { it.id == newApp.id }) {
                        current.add(newApp)
                        if (isAppleTv) {
                            com.nic.lgpower.devices.common.DeviceShortcutStore.saveActive(prefs, current)
                        } else {
                            shieldClient.saveShortcuts(current)
                        }
                        adapter.setApps(current, current)
                        appsGrid.visibility = View.VISIBLE
                        updateSummary(current)
                    }
                }
            }
        }
        .setNegativeButton(R.string.common_cancel, null)
        .create()
    UiKit.bindDestroyAutoDismiss(dialog)
    dialog.show()
    UiKit.styleAlertDialog(dialog, theme)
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
    val isAppleTv = TvStore.activeIsAppleTv(prefs)
    val isVizio = TvStore.activeIsVizio(prefs)
    val isSony = TvStore.activeIsSony(prefs)
    val isKodi = TvStore.activeIsKodi(prefs)
    val isPc = TvStore.activeIsPc(prefs)
    val isSmartHome = TvStore.activeIsSmartHome(prefs)

    val isPcCouch = isPc && PcModePrefs.isCouchMode(prefs, activeDev.id)
    val devPrefix = activeDev.name.uppercase()
    findViewById<TextView>(R.id.tv_section_device_appearance).text =
        getString(R.string.settings_section_fmt, devPrefix, getString(R.string.settings_section_appearance))
    findViewById<TextView>(R.id.tv_section_smart_home).text =
        getString(R.string.settings_section_fmt, devPrefix, getString(R.string.settings_page_smart_home))
    findViewById<TextView>(R.id.tv_section_pc_controls).text = getString(R.string.settings_section_pc_trackpad_layout)
    findViewById<TextView>(R.id.tv_section_tv_hdmi_link).text =
        getString(R.string.settings_section_fmt, devPrefix, getString(R.string.settings_hub_tv_hdmi_link))
    findViewById<TextView>(R.id.tv_section_shortcuts).text = getString(
        R.string.settings_section_fmt,
        devPrefix,
        getString(
            when {
                TvStore.isWifiPc(activeDev) -> R.string.settings_hub_apps_and_shortcuts
                isPc -> R.string.settings_hub_keyboard_shortcuts
                isKodi -> R.string.settings_hub_kodi_library_addons
                TvStore.isPlex(activeDev) || TvStore.isJellyfin(activeDev) -> R.string.settings_hub_library_shortcuts
                else -> R.string.settings_hub_app_shortcuts
            },
        ),
    )

    // Hide device-irrelevant Controls & Shortcuts rows so Settings stays clean for the active device
    val tvOrShieldVis = if ((isPc && !isPcCouch) || isSmartHome) View.GONE else View.VISIBLE
    val smartHomeVis = if (isSmartHome) View.VISIBLE else View.GONE
    val pcVis = if (isPc) View.VISIBLE else View.GONE
    val showHdmiLink = TvHdmiLink.supportsTvHdmiLink(activeDev, prefs)
    val hdmiLinkVis = if (showHdmiLink) View.VISIBLE else View.GONE
    val shortcutsSectionVis = if (isSmartHome) View.GONE else View.VISIBLE
    findViewById<View>(R.id.tv_section_smart_home).visibility = smartHomeVis
    findViewById<View>(R.id.group_smart_home).visibility = smartHomeVis
    findViewById<View>(R.id.tv_section_pc_controls).visibility = pcVis
    findViewById<View>(R.id.group_pc_controls).visibility = pcVis
    findViewById<View>(R.id.tv_section_tv_hdmi_link).visibility = hdmiLinkVis
    findViewById<View>(R.id.group_tv_hdmi_link).visibility = hdmiLinkVis
    findViewById<View>(R.id.tv_section_shortcuts).visibility = shortcutsSectionVis
    findViewById<View>(R.id.group_shortcuts).visibility = shortcutsSectionVis

    // Delegate the entire Controls & Gestures card (values, visibility, dividers) to the shared binder
    controlsBinder.refresh()

    val gyroSupported = com.nic.lgpower.ui.gestures.AirMouseController.isSupported(this)
    val airMouseShown = com.nic.lgpower.ui.gestures.AirMouseEngine.isEnabled(prefs, activeDev.id)
    val airSensLabel = com.nic.lgpower.ui.gestures.AirMouseEngine.sensitivityLabel(
        this,
        com.nic.lgpower.ui.gestures.AirMouseEngine.getSensitivity(prefs, activeDev.id),
    )
    val airClickSizeLabel = com.nic.lgpower.ui.gestures.AirMouseEngine.clickButtonSizeLabel(
        this,
        com.nic.lgpower.ui.gestures.AirMouseEngine.getClickButtonSize(prefs, activeDev.id),
    )
    val switchPcShowAir = findViewById<Switch>(R.id.switch_pc_show_air_mouse)
    fun applyPcAirMouseRowVisibility(enabled: Boolean) {
        val showAirCard = gyroSupported && isPc
        findViewById<View>(R.id.tv_section_pc_air_mouse)?.visibility = if (showAirCard) View.VISIBLE else View.GONE
        findViewById<View>(R.id.group_pc_air_mouse)?.visibility = if (showAirCard) View.VISIBLE else View.GONE
        findViewById<View>(R.id.row_pc_show_air_mouse).visibility =
            if (showAirCard) View.VISIBLE else View.GONE
        findViewById<View>(R.id.row_pc_air_mouse_sensitivity).visibility =
            if (showAirCard && enabled) View.VISIBLE else View.GONE
        findViewById<View>(R.id.row_pc_air_mouse_click_size).visibility =
            if (showAirCard && enabled) View.VISIBLE else View.GONE
        syncCardDividers(findViewById(R.id.group_pc_air_mouse))
    }
    switchPcShowAir.setOnCheckedChangeListener(null)
    switchPcShowAir.isChecked = airMouseShown
    switchPcShowAir.setOnCheckedChangeListener { _, checked ->
        com.nic.lgpower.ui.gestures.AirMouseEngine.setEnabled(prefs, activeDev.id, checked)
        controlsBinder.refreshAirMouseFromExternal(checked)
        applyPcAirMouseRowVisibility(checked)
    }
    findViewById<TextView>(R.id.tv_pc_air_mouse_sensitivity_value).text = airSensLabel
    findViewById<TextView>(R.id.tv_pc_air_mouse_click_size_value).text = airClickSizeLabel

    val pcVolTargets = com.nic.lgpower.devices.common.VolumeTargetLink.eligibleTargets(prefs, activeDev.id)
    val showPcVolTarget = isPc && !isPcCouch && pcVolTargets.isNotEmpty()
    findViewById<View>(R.id.tv_section_pc_volume)?.visibility = if (showPcVolTarget) View.VISIBLE else View.GONE
    findViewById<View>(R.id.group_pc_volume)?.visibility = if (showPcVolTarget) View.VISIBLE else View.GONE
    findViewById<View>(R.id.row_pc_volume_target)?.visibility = if (showPcVolTarget) View.VISIBLE else View.GONE
    if (showPcVolTarget) {
        val resolvedVol = com.nic.lgpower.devices.common.VolumeTargetLink.resolveTarget(prefs, activeDev)
        findViewById<TextView>(R.id.tv_pc_volume_target_value)?.text =
            if (resolvedVol.id == activeDev.id) getString(R.string.settings_volume_target_default) else resolvedVol.name
        syncCardDividers(findViewById(R.id.group_pc_volume))
    }
    applyPcAirMouseRowVisibility(airMouseShown)

    findViewById<View>(R.id.row_accent_ok_button).visibility = tvOrShieldVis
    findViewById<View>(R.id.divider_accent_ok_button).visibility = tvOrShieldVis
    findViewById<Switch>(R.id.switch_accent_ok_button).apply {
        setOnCheckedChangeListener(null)
        isChecked = activeDev.accentOkButton
        setOnCheckedChangeListener { _, checked ->
            val id = TvStore.activeId(prefs) ?: return@setOnCheckedChangeListener
            TvStore.updateAccentOkButton(prefs, id, checked)
        }
    }
    syncCardDividers(findViewById(R.id.group_device_appearance))

    if (isSmartHome) {
        val profileId = activeDev.id
        fun refreshSmartCounts() {
            val nLights = SmartHomeStore.loadDevices(prefs, profileId).size
            val nGroups = SmartHomeStore.loadGroups(prefs, profileId).size
            val nPresets = SmartHomeStore.loadScenes(prefs, profileId).size
            findViewById<TextView>(R.id.tv_smart_lights_count).text =
                resources.getQuantityString(R.plurals.settings_count_lights, nLights, nLights)
            findViewById<TextView>(R.id.tv_smart_groups_count).text =
                resources.getQuantityString(R.plurals.settings_count_groups, nGroups, nGroups)
            findViewById<TextView>(R.id.tv_smart_presets_count).text =
                resources.getQuantityString(R.plurals.settings_count_presets, nPresets, nPresets)
            val drivers = SmartDriverRegistry.all().joinToString(", ") { it.displayName }
            findViewById<TextView>(R.id.tv_smart_drivers_summary).text =
                getString(R.string.settings_smart_drivers_summary_fmt, drivers)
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

    val isWifiPc = TvStore.isWifiPc(activeDev)
    findViewById<View>(R.id.row_load_apps).visibility = if (isPc) View.GONE else View.VISIBLE
    findViewById<View>(R.id.row_pc_apps_picker).visibility = if (isWifiPc) View.VISIBLE else View.GONE
    findViewById<View>(R.id.row_shortcut_style).visibility = if (!isPc || isPcCouch) View.VISIBLE else View.GONE
    findViewById<View>(R.id.row_organize_pc_shortcuts).visibility = if (isPc) View.VISIBLE else View.GONE
    findViewById<View>(R.id.row_pc_shortcut_size).visibility = if (isPc) View.VISIBLE else View.GONE
    findViewById<View>(R.id.row_reset_pc_defaults).visibility = if (isPc) View.VISIBLE else View.GONE
    if (!isPc || isPcCouch) refreshShortcutStyleToggle()

    if (showHdmiLink) {
        val sourceId = activeDev.id
        fun refreshTvHdmiLinkCard() {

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
                    TvHdmiLink.fetchInputChoicesForTv(this, prefs, linkedTv) { liveChoices ->
                        runOnUiThread {
                            if (isFinishing || isDestroyed) return@runOnUiThread
                            val items = liveChoices.map { Triple(it.first, it.second, it.first == currentHdmi) }
                            showPickerSheet(getString(R.string.settings_hdmi_input_on_fmt, linkedTv.name), items) { chosenHdmi ->
                                TvHdmiLink.setLinkedHdmiInput(prefs, sourceId, chosenHdmi)
                                TvHdmiLink.resetAutoSwitchTracker()
                                refreshTvHdmiLinkCard()
                                hubController.refreshSummaries()
                            }
                        }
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

        // PC mouse click bar toggle (Trackpad mode only — hidden in Couch Remote mode)
        findViewById<View>(R.id.row_pc_show_mouse_buttons)?.visibility = if (!isPcCouch) View.VISIBLE else View.GONE
        val showMouseBtnsSwitch = findViewById<Switch>(R.id.switch_pc_show_mouse_buttons)
        showMouseBtnsSwitch.setOnCheckedChangeListener(null)
        showMouseBtnsSwitch.isChecked = PcModePrefs.isShowMouseButtons(prefs, pcId)
        showMouseBtnsSwitch.setOnCheckedChangeListener { _, checked ->
            PcModePrefs.setShowMouseButtons(prefs, pcId, checked)
        }

        // Per-device PC Scroll Wheel & Landscape side swap
        val pcWheel = com.nic.lgpower.ui.gestures.AirMouseEngine.getScrollWheelSide(prefs, pcId, activeDev.type)
        findViewById<TextView>(R.id.tv_pc_scroll_wheel_value)?.text = getString(pcWheel.shortLabelRes)

        val landscapeSwapRow = findViewById<View>(R.id.row_pc_landscape_swap)
        landscapeSwapRow?.visibility = if (!isPcCouch) View.VISIBLE else View.GONE
        val landscapeSwapSwitch = findViewById<Switch>(R.id.switch_pc_landscape_swap)
        landscapeSwapSwitch?.setOnCheckedChangeListener(null)
        landscapeSwapSwitch?.isChecked = PcModePrefs.isLandscapeSwapped(prefs, pcId)
        landscapeSwapSwitch?.setOnCheckedChangeListener { _, checked ->
            PcModePrefs.setLandscapeSwapped(prefs, pcId, checked)
        }

        // Wi-Fi PC Audio, Gamepad & Now Playing visibility toggles (Trackpad mode only)
        val wifiTrackpadToolsVis = if (isWifiPc && !isPcCouch) View.VISIBLE else View.GONE
        findViewById<View>(R.id.row_pc_show_audio).visibility = wifiTrackpadToolsVis
        findViewById<View>(R.id.row_pc_show_gamepad).visibility = wifiTrackpadToolsVis
        findViewById<View>(R.id.row_pc_show_now_playing).visibility = wifiTrackpadToolsVis
        val showAudioSwitch = findViewById<Switch>(R.id.switch_pc_show_audio)
        showAudioSwitch.setOnCheckedChangeListener(null)
        showAudioSwitch.isChecked = PcModePrefs.isShowAudioButton(prefs, pcId)
        showAudioSwitch.setOnCheckedChangeListener { _, checked ->
            PcModePrefs.setShowAudioButton(prefs, pcId, checked)
        }
        val showGamepadSwitch = findViewById<Switch>(R.id.switch_pc_show_gamepad)
        showGamepadSwitch.setOnCheckedChangeListener(null)
        showGamepadSwitch.isChecked = PcModePrefs.isShowGamepadButton(prefs, pcId)
        showGamepadSwitch.setOnCheckedChangeListener { _, checked ->
            PcModePrefs.setShowGamepadButton(prefs, pcId, checked)
        }
        val nowPlayingRow = findViewById<View>(R.id.row_pc_show_now_playing)
        val nowPlayingVal = findViewById<TextView>(R.id.tv_pc_now_playing_value)
        fun nowPlayingLocLabel(loc: PcModePrefs.NowPlayingLocation): String = getString(
            when (loc) {
                PcModePrefs.NowPlayingLocation.TRACKPAD -> R.string.settings_pc_now_playing_trackpad
                PcModePrefs.NowPlayingLocation.MORE_MENU -> R.string.settings_pc_now_playing_more
                PcModePrefs.NowPlayingLocation.HIDDEN -> R.string.settings_pc_now_playing_off
            },
        )
        nowPlayingVal.text = nowPlayingLocLabel(PcModePrefs.getNowPlayingLocation(prefs, pcId))
        nowPlayingRow.setOnClickListener {
            val cur = PcModePrefs.getNowPlayingLocation(prefs, pcId)
            val items = PcModePrefs.NowPlayingLocation.entries.map { loc ->
                Triple(loc.key, nowPlayingLocLabel(loc), loc == cur)
            }
            showPickerSheet(getString(R.string.settings_pc_now_playing_bar), items) { key ->
                val chosen = PcModePrefs.NowPlayingLocation.fromKey(key) ?: return@showPickerSheet
                PcModePrefs.setNowPlayingLocation(prefs, pcId, chosen)
                nowPlayingVal.text = nowPlayingLocLabel(chosen)
            }
        }
        syncCardDividers(findViewById(R.id.group_pc_controls))

        findViewById<View>(R.id.row_add_shield_app).visibility = View.GONE
        appsGrid.visibility = View.GONE
        syncCardDividers(findViewById(R.id.group_shortcuts))
        findViewById<View>(R.id.row_organize_pc_shortcuts).setOnClickListener {
            showPcOrganizeShortcutsSheet(prefs) {
                refreshSettingsPcShortcuts()
                hubController.refreshSummaries()
            }
        }
        findViewById<TextView>(R.id.tv_pc_shortcut_size).text = PcShortcutStore.getButtonSize(prefs).label(this)
        findViewById<View>(R.id.row_pc_shortcut_size).setOnClickListener {
            val current = PcShortcutStore.getButtonSize(prefs)
            val items = PcShortcutStore.ButtonSize.entries.map {
                Triple(it.key, it.label(this), it == current)
            }
            showPickerSheet(getString(R.string.settings_pc_shortcut_size), items) { key ->
                val chosen = PcShortcutStore.ButtonSize.fromKey(key)
                PcShortcutStore.setButtonSize(prefs, chosen)
                findViewById<TextView>(R.id.tv_pc_shortcut_size).text = chosen.label(this)
                refreshSettingsPcShortcuts()
            }
        }
        findViewById<View>(R.id.row_reset_pc_defaults).setOnClickListener {
            showWarningSheet(
                chipText = getString(R.string.common_reset),
                title = getString(R.string.settings_reset_categories_title),
                body = getString(R.string.settings_reset_categories_msg),
                buttonText = getString(R.string.common_reset),
                cancelClosesScreen = false,
                onAccept = {
                    PcShortcutStore.resetDefaultCategories(prefs)
                    refreshSettingsPcShortcuts()
                    Toast.makeText(this, getString(R.string.settings_reset_categories_done), Toast.LENGTH_SHORT).show()
                },
            )
        }
        refreshSettingsPcShortcuts()
        lastLoadedDeviceId = activeId
        return
    }

    findViewById<Button>(R.id.btn_load_apps).text = when {
        isAndroidTv || isVizio -> getString(R.string.settings_browse_apps)
        isRoku -> getString(R.string.settings_load_channels_roku)
        isKodi -> getString(R.string.settings_load_addons_kodi)
        TvStore.isPlex(activeDev) || TvStore.isJellyfin(activeDev) -> getString(R.string.settings_load_library_sections)
        else -> getString(R.string.settings_load_apps)
    }
    val manualVis = if (isAndroidTvFamily || isAppleTv) View.VISIBLE else View.GONE
    findViewById<View>(R.id.row_add_shield_app).visibility = manualVis
    refreshShortcutStyleToggle()
    syncCardDividers(findViewById(R.id.group_shortcuts))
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
        isAppleTv -> com.nic.lgpower.devices.common.DeviceShortcutStore.loadActive(prefs)
        isVizio -> vizioClient.loadShortcuts()
        isSony -> sonyClient.loadShortcuts()
        isKodi -> kodiClient.loadShortcuts()
        TvStore.isPlex(activeDev) -> plexClient.loadShortcuts(activeId)
        TvStore.isJellyfin(activeDev) -> jellyfinClient.loadShortcuts(activeId)
        else -> client.loadShortcuts()
    }
    if (current.isNotEmpty()) {
        adapter.setApps(current, current)
        appsGrid.visibility = View.VISIBLE
        updateSummary(current)
        if (isShield && !isAndroidTv && shieldClient.isServicePaired()) {
            AppExecutors.io {
                val missing = current.filter { AppIconCache.loadCachedIcon(this, it.id) == null }
                if (missing.isEmpty()) return@io
                val liveById = shieldClient.listApps().associateBy { it.id }
                val updated = current.map { app ->
                    val liveUrl = liveById[app.id]?.iconUrl
                    if (!liveUrl.isNullOrBlank()) app.copy(iconUrl = liveUrl) else app
                }
                val changed = updated != current
                if (changed && !activeId.isNullOrBlank()) {
                    com.nic.lgpower.devices.common.DeviceShortcutStore.saveForDevice(prefs, activeId, updated)
                }
                AppExecutors.runParallel(missing, timeoutMs = 10_000L) { app ->
                    val url = liveById[app.id]?.iconUrl ?: app.iconUrl ?: return@runParallel
                    if (AppIconCache.cacheIcon(this, app.id, url) != null) {
                        runOnUiThread {
                            if (!isFinishing && !isDestroyed && activeId == TvStore.activeId(prefs)) {
                                adapter.refreshItem(app.id)
                            }
                        }
                    }
                }
            }
        } else if (isKodi) {
            AppExecutors.io {
                val auth = kodiClient.authHeader()
                val kodiOrigin = kodiClient.endpointOrigin()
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
                    if (!url.isNullOrBlank() && AppIconCache.cacheIcon(this, app.id, url, auth, kodiOrigin) != null) {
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
            isAndroidTv || isVizio -> getString(R.string.settings_no_shortcuts_browse)
            isRoku -> getString(R.string.settings_no_shortcuts_roku)
            isKodi -> getString(R.string.settings_no_addons_kodi_empty)
            TvStore.isPlex(activeDev) || TvStore.isJellyfin(activeDev) -> getString(R.string.settings_no_shortcuts_library)
            else -> getString(R.string.settings_no_shortcuts_load)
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
    val catCountText = resources.getQuantityString(R.plurals.settings_count_categories, visibleMoreCats, visibleMoreCats)

    tvShortcutsSummary.text = if (topBarShown) {
        getString(R.string.settings_pc_shortcuts_summary_fmt, topCount, moreCount, catCountText)
    } else {
        getString(R.string.settings_pc_shortcuts_moved_summary_fmt, items.size, catCountText)
    }
    findViewById<TextView>(R.id.tv_pc_shortcut_size).text = PcShortcutStore.getButtonSize(prefs).label(this)
}
