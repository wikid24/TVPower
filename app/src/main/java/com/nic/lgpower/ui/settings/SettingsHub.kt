package com.nic.lgpower.ui.settings

import com.nic.lgpower.ui.label
import android.content.res.ColorStateList
import android.os.Bundle
import android.view.View
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.core.widget.NestedScrollView
import com.nic.lgpower.BuildConfig
import com.nic.lgpower.R
import com.nic.lgpower.core.DeviceCapabilities
import com.nic.lgpower.core.RightPill
import com.nic.lgpower.core.TvStore
import com.nic.lgpower.devices.common.TvHdmiLink
import com.nic.lgpower.devices.pc.PcModePrefs
import com.nic.lgpower.devices.pc.PcShortcutStore
import com.nic.lgpower.devices.smarthome.SmartHomeStore
import com.nic.lgpower.quickaccess.NotificationMiniRemote
import com.nic.lgpower.quickaccess.QuickAccessPrefs
import com.nic.lgpower.ui.theme.ThemeConfig
import com.nic.lgpower.ui.views.UiKit

/**
 * Navigation pages inside [SettingsActivity]: a compact 1-screen [HUB] with live category
 * summaries plus focused drill-down sub-pages so users never have to scroll past unrelated options.
 */
internal enum class SettingsPage(
    val containerId: Int,
    @param:androidx.annotation.StringRes val titleRes: Int,
    val deviceScoped: Boolean = false,
) {
    HUB(R.id.page_settings_hub, R.string.common_settings),
    DEVICES(R.id.page_devices, R.string.settings_hub_manage_devices),
    CONTROLS(R.id.page_controls, R.string.settings_hub_controls, deviceScoped = true),
    SHORTCUTS(R.id.page_shortcuts, R.string.settings_hub_app_shortcuts, deviceScoped = true),
    PC_FEATURES(R.id.page_pc_features, R.string.settings_hub_tv_hdmi_link, deviceScoped = true),
    SMART_HOME(R.id.page_smart_home, R.string.settings_page_smart_home, deviceScoped = true),
    DEVICE_APPEARANCE(R.id.page_device_appearance, R.string.settings_hub_device_appearance, deviceScoped = true),
    QUICK_ACCESS(R.id.page_quick_access, R.string.settings_hub_lock_screen),
    APPEARANCE_GENERAL(R.id.page_appearance_general, R.string.settings_hub_appearance),
    BACKUP(R.id.page_backup, R.string.settings_hub_backup),
    ABOUT(R.id.page_about, R.string.settings_hub_about),
}

internal class SettingsHubController(private val activity: SettingsActivity) {

    var currentPage: SettingsPage = SettingsPage.HUB
        private set
    private var hubScrollY: Int = 0

    private val backCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            openPage(SettingsPage.HUB)
        }
    }

    fun attach(savedInstanceState: Bundle? = null) {
        activity.onBackPressedDispatcher.addCallback(activity, backCallback)
        activity.findViewById<View>(R.id.btn_settings_back).setOnClickListener {
            openPage(SettingsPage.HUB)
        }
        activity.findViewById<View>(R.id.hub_row_devices).setOnClickListener {
            openPage(SettingsPage.DEVICES)
        }
        activity.findViewById<View>(R.id.hub_row_controls).setOnClickListener {
            openPage(SettingsPage.CONTROLS)
        }
        activity.findViewById<View>(R.id.hub_row_shortcuts).setOnClickListener {
            openPage(SettingsPage.SHORTCUTS)
        }
        activity.findViewById<View>(R.id.hub_row_pc_features).setOnClickListener {
            openPage(SettingsPage.PC_FEATURES)
        }
        activity.findViewById<View>(R.id.hub_row_smart_home).setOnClickListener {
            openPage(SettingsPage.SMART_HOME)
        }
        activity.findViewById<View>(R.id.hub_row_device_appearance).setOnClickListener {
            openPage(SettingsPage.DEVICE_APPEARANCE)
        }
        activity.findViewById<View>(R.id.hub_row_quick_access).setOnClickListener {
            openPage(SettingsPage.QUICK_ACCESS)
        }
        activity.findViewById<View>(R.id.hub_row_appearance).setOnClickListener {
            openPage(SettingsPage.APPEARANCE_GENERAL)
        }
        activity.findViewById<View>(R.id.hub_row_backup).setOnClickListener {
            openPage(SettingsPage.BACKUP)
        }
        activity.findViewById<View>(R.id.hub_row_about).setOnClickListener {
            openPage(SettingsPage.ABOUT)
        }
        hubScrollY = savedInstanceState?.getInt(STATE_HUB_SCROLL_Y, 0) ?: 0
        val savedPage = savedInstanceState?.getString(STATE_CURRENT_PAGE)?.let { name ->
            SettingsPage.entries.firstOrNull { it.name == name }
        } ?: SettingsPage.HUB
        openPage(savedPage, restoreScroll = savedPage == SettingsPage.HUB && hubScrollY > 0)
    }

    fun saveState(outState: Bundle) {
        val scroll = activity.findViewById<NestedScrollView>(R.id.settings_root)
        if (currentPage == SettingsPage.HUB && scroll != null) {
            hubScrollY = scroll.scrollY
        }
        outState.putString(STATE_CURRENT_PAGE, currentPage.name)
        outState.putInt(STATE_HUB_SCROLL_Y, hubScrollY)
    }

    companion object {
        private const val STATE_CURRENT_PAGE = "settings_hub_page"
        private const val STATE_HUB_SCROLL_Y = "settings_hub_scroll_y"
    }

    fun openPage(page: SettingsPage, restoreScroll: Boolean = true) {
        val scroll = activity.findViewById<NestedScrollView>(R.id.settings_root)
        if (currentPage == SettingsPage.HUB && page != SettingsPage.HUB) {
            hubScrollY = scroll.scrollY
        }
        currentPage = page
        backCallback.isEnabled = (page != SettingsPage.HUB)

        SettingsPage.entries.forEach { p ->
            activity.findViewById<View>(p.containerId)?.visibility =
                if (p == page) View.VISIBLE else View.GONE
        }

        updateHeader(page)
        activity.refreshDeviceProfileSwitcher()

        if (page == SettingsPage.HUB) {
            refreshSummaries()
            if (restoreScroll) {
                scroll.post { scroll.scrollTo(0, hubScrollY) }
            }
        } else {
            scroll.post { scroll.scrollTo(0, 0) }
        }
    }

    fun updateHeader(page: SettingsPage = currentPage) {
        val backBtn = activity.findViewById<View>(R.id.btn_settings_back)
        val titleTv = activity.findViewById<TextView>(R.id.tv_settings_title)
        val subtitleTv = activity.findViewById<TextView>(R.id.tv_settings_subtitle)
        val activeDev = TvStore.active(activity.prefs)

        if (page == SettingsPage.HUB) {
            backBtn.visibility = View.GONE
            titleTv.text = activity.getString(R.string.common_settings)
            titleTv.textSize = 30f
            subtitleTv.visibility = View.GONE
            return
        }

        backBtn.visibility = View.VISIBLE
        titleTv.textSize = 24f
        titleTv.text = when {
            page == SettingsPage.SHORTCUTS && activeDev != null && TvStore.isWifiPc(activeDev) ->
                activity.getString(R.string.settings_hub_apps_and_shortcuts)
            page == SettingsPage.SHORTCUTS && activeDev != null && TvStore.isPc(activeDev) ->
                activity.getString(R.string.settings_hub_keyboard_shortcuts)
            page == SettingsPage.SHORTCUTS && activeDev != null && TvStore.isKodi(activeDev) ->
                activity.getString(R.string.settings_hub_kodi_library_addons)
            page == SettingsPage.SHORTCUTS && activeDev != null && (TvStore.isPlex(activeDev) || TvStore.isJellyfin(activeDev)) ->
                activity.getString(R.string.settings_hub_library_shortcuts)
            page == SettingsPage.PC_FEATURES ->
                activity.getString(R.string.settings_hub_tv_hdmi_link)
            else -> activity.getString(page.titleRes)
        }

        val subText = when {
            page.deviceScoped && activeDev != null ->
                "${activeDev.name} · ${DeviceCapabilities.forDevice(activeDev).displayLabel}"
            page == SettingsPage.DEVICES ->
                activity.getString(R.string.settings_sub_devices)
            page == SettingsPage.QUICK_ACCESS || page == SettingsPage.APPEARANCE_GENERAL || page == SettingsPage.BACKUP ->
                activity.getString(R.string.settings_sub_all_devices)
            page == SettingsPage.ABOUT ->
                activity.getString(R.string.settings_sub_about_fmt, BuildConfig.VERSION_NAME)
            else -> ""
        }
        subtitleTv.text = subText
        subtitleTv.visibility = if (subText.isNotEmpty()) View.VISIBLE else View.GONE
    }

    fun refreshSummaries() {
        val prefs = activity.prefs
        val devices = TvStore.list(prefs)
        val activeDev = TvStore.active(prefs)

        // Keep device sub-page navigation frictionless when switching devices via the top pill bar
        if (activeDev == null && currentPage.deviceScoped) {
            openPage(SettingsPage.HUB, restoreScroll = false)
            return
        }
        if (activeDev != null) {
            val isSmartHome = TvStore.isSmartHome(activeDev)
            val controlsValid = !isSmartHome
            val shortcutsValid = !isSmartHome
            val hdmiLinkValid = TvHdmiLink.supportsTvHdmiLink(activeDev, prefs)
            when {
                (currentPage == SettingsPage.CONTROLS || currentPage == SettingsPage.SHORTCUTS) && isSmartHome -> {
                    openPage(SettingsPage.SMART_HOME, restoreScroll = false)
                    return
                }
                currentPage == SettingsPage.SMART_HOME && !isSmartHome -> {
                    openPage(SettingsPage.CONTROLS, restoreScroll = false)
                    return
                }
                (currentPage == SettingsPage.CONTROLS && !controlsValid) ||
                    (currentPage == SettingsPage.SHORTCUTS && !shortcutsValid) ||
                    (currentPage == SettingsPage.PC_FEATURES && !hdmiLinkValid) -> {
                    openPage(SettingsPage.HUB, restoreScroll = false)
                    return
                }
            }
        }

        // 1. Manage Devices summary
        activity.findViewById<TextView>(R.id.tv_hub_devices_summary).text = if (devices.isEmpty()) {
            activity.getString(R.string.settings_hub_no_devices)
        } else {
            activity.resources.getQuantityString(
                R.plurals.settings_hub_devices_summary,
                devices.size,
                devices.size,
                activeDev?.name ?: devices.first().name,
            )
        }

        // 2. Active Device hub card (consistent 5-slot order across all devices)
        if (activeDev != null) {
            val caps = DeviceCapabilities.forDevice(activeDev)
            val isPc = TvStore.isPc(activeDev)
            val isWifiPc = TvStore.isWifiPc(activeDev)
            val isSmartHome = TvStore.isSmartHome(activeDev)

            activity.findViewById<TextView>(R.id.tv_hub_device_section).text =
                activity.getString(R.string.settings_hub_device_section_fmt, activeDev.name.uppercase())

            val showControls = !isSmartHome
            val showShortcuts = !isSmartHome
            val showHdmiLink = TvHdmiLink.supportsTvHdmiLink(activeDev, prefs)
            val showSmartHome = isSmartHome

            activity.findViewById<View>(R.id.hub_row_controls).visibility =
                if (showControls) View.VISIBLE else View.GONE
            activity.findViewById<View>(R.id.hub_row_shortcuts).visibility =
                if (showShortcuts) View.VISIBLE else View.GONE
            activity.findViewById<View>(R.id.hub_row_pc_features).visibility =
                if (showHdmiLink) View.VISIBLE else View.GONE
            activity.findViewById<View>(R.id.hub_row_smart_home).visibility =
                if (showSmartHome) View.VISIBLE else View.GONE

            // Slot 1: Controls & Gestures (all TVs, streamers, media players, and PCs)
            if (showControls) {
                activity.findViewById<TextView>(R.id.tv_hub_controls_summary).text =
                    buildControlsSummary(activity, prefs, activeDev)
            }

            // Slot 2: App Shortcuts / Apps & Shortcuts (Wi-Fi PC) / Keyboard Shortcuts (BT PC) / Kodi Add-ons
            if (showShortcuts) {
                val titleTv = activity.findViewById<TextView>(R.id.tv_hub_shortcuts_title)
                val sumTv = activity.findViewById<TextView>(R.id.tv_hub_shortcuts_summary)
                val iconIv = activity.findViewById<ImageView>(R.id.iv_hub_shortcuts)
                if (isWifiPc) {
                    titleTv.text = activity.getString(R.string.settings_hub_apps_and_shortcuts)
                    iconIv.setImageResource(R.drawable.ic_tune)
                    val pinnedCount = com.nic.lgpower.devices.common.DeviceShortcutStore.loadActive(prefs).size
                    val keyCount = PcShortcutStore.list(prefs).size
                    sumTv.text = activity.getString(R.string.settings_hub_pc_apps_and_keys_fmt, pinnedCount, keyCount)
                } else if (isPc) {
                    titleTv.text = activity.getString(R.string.settings_hub_keyboard_shortcuts)
                    iconIv.setImageResource(R.drawable.ic_android_keyboard)
                    val keyCount = PcShortcutStore.list(prefs).size
                    val sizeLabel = PcShortcutStore.getButtonSize(prefs).label(activity)
                    sumTv.text = activity.resources.getQuantityString(
                        R.plurals.settings_hub_keyboard_shortcuts_summary,
                        keyCount,
                        keyCount,
                        sizeLabel,
                    )
                } else {
                    val isKodi = TvStore.isKodi(activeDev)
                    val isLibShortcut = TvStore.isPlex(activeDev) || TvStore.isJellyfin(activeDev)
                    titleTv.text = activity.getString(
                        when {
                            isKodi -> R.string.settings_hub_kodi_library_addons
                            isLibShortcut -> R.string.settings_hub_library_shortcuts
                            else -> R.string.settings_hub_app_shortcuts
                        },
                    )
                    iconIv.setImageResource(if (isLibShortcut || isKodi) R.drawable.ic_library else R.drawable.ic_tune)
                    val curText = activity.findViewById<TextView>(R.id.tv_shortcuts_summary)?.text?.toString().orEmpty()
                    val selectedMatch = Regex("(\\d+/\\d+)").find(curText)?.groupValues?.getOrNull(1)
                    sumTv.text = when {
                        selectedMatch != null -> activity.getString(R.string.settings_hub_shortcuts_pinned_fmt, selectedMatch)
                        isKodi -> activity.getString(R.string.settings_hub_kodi_library_addons_sub)
                        isLibShortcut -> activity.getString(R.string.settings_hub_library_shortcuts_sub)
                        else -> activity.getString(R.string.settings_hub_app_shortcuts_sub)
                    }
                }
            }

            // Slot 3: TV HDMI Link (consistent across PCs and all external streaming/media devices)
            if (showHdmiLink) {
                val titleTv = activity.findViewById<TextView>(R.id.tv_hub_pc_features_title)
                val sumTv = activity.findViewById<TextView>(R.id.tv_hub_pc_features_summary)
                val autoHdmi = TvHdmiLink.isAutoSwitchHdmi(prefs, activeDev.id)
                val linkedTvId = TvHdmiLink.getLinkedTvId(prefs, activeDev.id)
                val linkedTvName = linkedTvId?.let { id -> devices.firstOrNull { it.id == id }?.name }
                titleTv.text = activity.getString(R.string.settings_hub_tv_hdmi_link)
                val hdmiLabel = TvHdmiLink.hdmiLabel(TvHdmiLink.getLinkedHdmiInput(prefs, activeDev.id))
                sumTv.text = when {
                    autoHdmi && linkedTvName != null -> activity.getString(R.string.settings_hub_auto_hdmi_fmt, linkedTvName, hdmiLabel)
                    linkedTvName != null -> activity.getString(R.string.settings_hub_linked_hdmi_fmt, linkedTvName, hdmiLabel)
                    else -> activity.getString(R.string.settings_hub_auto_hdmi_off_sub)
                }
            }

            // Smart Lights summary
            if (showSmartHome) {
                val nLights = SmartHomeStore.loadDevices(prefs, activeDev.id).size
                val nGroups = SmartHomeStore.loadGroups(prefs, activeDev.id).size
                val nPresets = SmartHomeStore.loadScenes(prefs, activeDev.id).size
                val res = activity.resources
                activity.findViewById<TextView>(R.id.tv_hub_smart_home_summary).text =
                    "${res.getQuantityString(R.plurals.settings_count_lights, nLights, nLights)} · " +
                        "${res.getQuantityString(R.plurals.settings_count_groups, nGroups, nGroups)} · " +
                        res.getQuantityString(R.plurals.settings_count_presets, nPresets, nPresets)
            }

            // Device Appearance summary (check stored accent value rather than comparing English UI text)
            val devTheme = activity.findViewById<TextView>(R.id.tv_device_theme_settings_value)?.text?.toString().orEmpty()
            val devAccent = activity.findViewById<TextView>(R.id.tv_device_accent_summary)?.text?.toString().orEmpty()
            val hasCustomAccent = activeDev.accentColor != null
            val accentPart = if (hasCustomAccent && devAccent.isNotBlank()) {
                activity.getString(R.string.settings_hub_accent_fmt, devAccent)
            } else {
                activity.getString(R.string.settings_hub_no_custom_accent)
            }
            activity.findViewById<TextView>(R.id.tv_hub_device_appearance_summary).text =
                listOf(devTheme, accentPart).filter { it.isNotBlank() }.joinToString(" · ")
                    .ifBlank { activity.getString(R.string.settings_hub_device_appearance_default) }

            // Device info icon + subtitle
            val infoIcon = activity.findViewById<ImageView>(R.id.iv_hub_device_info)
            infoIcon.setImageResource(
                when {
                    TvStore.isBtPc(activeDev) -> R.drawable.ic_transport_bluetooth
                    isSmartHome -> R.drawable.ic_lightbulb
                    else -> R.drawable.ic_transport_wifi
                }
            )
            val endpoint = when {
                activeDev.ip.isNotBlank() -> activeDev.ip
                activeDev.mac.isNotBlank() -> activeDev.mac
                else -> activity.getString(R.string.settings_hub_tap_edit_remove)
            }
            activity.findViewById<TextView>(R.id.tv_device_scope_subtitle).text =
                "${caps.displayLabel} · $endpoint"

            syncCardDividers(activity.findViewById(R.id.group_hub_device))
        }

        // 3. App Settings hub card summaries
        val miniEnabled = QuickAccessPrefs.isMiniRemoteEnabled(prefs) &&
            NotificationMiniRemote.hasNotificationPermission(activity)
        activity.findViewById<TextView>(R.id.tv_hub_quick_access_summary).text = if (miniEnabled) {
            val targetLabel = QuickAccessPrefs.targetDisplayLabel(activity, prefs, QuickAccessPrefs.getMiniRemoteTargetId(prefs))
            activity.getString(R.string.settings_hub_lock_screen_on_fmt, targetLabel)
        } else {
            activity.getString(R.string.settings_hub_lock_screen_off)
        }

        val darkFallback = activity.getString(R.string.settings_theme_dark)
        val globalThemeName = activity.findViewById<TextView>(R.id.tv_current_theme)?.text?.toString()
            ?.ifBlank { darkFallback } ?: darkFallback
        val keepScreenOn = prefs.getBoolean("keep_screen_on", false)
        activity.findViewById<TextView>(R.id.tv_hub_appearance_summary).text = activity.getString(
            if (keepScreenOn) R.string.settings_hub_appearance_keep_on_fmt else R.string.settings_hub_appearance_normal_fmt,
            globalThemeName,
        )

        activity.findViewById<TextView>(R.id.tv_hub_about_summary).text =
            activity.getString(R.string.settings_hub_about_summary_fmt, BuildConfig.VERSION_NAME)

        updateHeader(currentPage)
    }

    fun applyTheme(theme: ThemeConfig) {
        val d = activity.resources.displayMetrics.density
        activity.findViewById<ImageButton>(R.id.btn_settings_back)?.imageTintList =
            ColorStateList.valueOf(theme.primaryText)

        val iconTint = ColorStateList.valueOf(theme.circleBtnIconTint)
        listOf(
            R.id.iv_hub_devices,
            R.id.iv_hub_controls,
            R.id.iv_hub_shortcuts,
            R.id.iv_hub_pc_features,
            R.id.iv_hub_smart_home,
            R.id.iv_hub_device_appearance,
            R.id.iv_hub_device_info,
            R.id.iv_hub_quick_access,
            R.id.iv_hub_appearance,
            R.id.iv_hub_backup,
            R.id.iv_hub_about,
        ).forEach { id ->
            val iv = activity.findViewById<ImageView>(id) ?: return@forEach
            iv.background = UiKit.roundedBg(theme.circleBtnBg, 10f * d)
            iv.imageTintList = iconTint
        }
    }
}
