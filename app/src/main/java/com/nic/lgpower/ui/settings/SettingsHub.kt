package com.nic.lgpower.ui.settings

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
import com.nic.lgpower.core.RemotePrefs
import com.nic.lgpower.core.RightPill
import com.nic.lgpower.core.TvStore
import com.nic.lgpower.devices.TvHdmiLink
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
    val title: String,
    val deviceScoped: Boolean = false,
) {
    HUB(R.id.page_settings_hub, "Settings"),
    DEVICES(R.id.page_devices, "Manage Devices"),
    CONTROLS(R.id.page_controls, "Controls & Gestures", deviceScoped = true),
    SHORTCUTS(R.id.page_shortcuts, "App Shortcuts", deviceScoped = true),
    PC_FEATURES(R.id.page_pc_features, "PC Controls & Features", deviceScoped = true),
    SMART_HOME(R.id.page_smart_home, "Smart Lights", deviceScoped = true),
    DEVICE_APPEARANCE(R.id.page_device_appearance, "Theme & Accent", deviceScoped = true),
    QUICK_ACCESS(R.id.page_quick_access, "Lock Screen Remote"),
    APPEARANCE_GENERAL(R.id.page_appearance_general, "Appearance & Display"),
    BACKUP(R.id.page_backup, "Backup & Restore"),
    ABOUT(R.id.page_about, "About & Updates"),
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
        activity.findViewById<View>(R.id.hub_row_pc_apps).setOnClickListener {
            activity.findViewById<View>(R.id.row_pc_apps_picker)?.performClick()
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
            titleTv.text = "Settings"
            titleTv.textSize = 30f
            subtitleTv.visibility = View.GONE
            return
        }

        backBtn.visibility = View.VISIBLE
        titleTv.textSize = 24f
        titleTv.text = when {
            page == SettingsPage.SHORTCUTS && activeDev != null && TvStore.isPc(activeDev) ->
                "Keyboard Shortcuts"
            page == SettingsPage.SHORTCUTS && activeDev != null && TvStore.isKodi(activeDev) ->
                "Kodi Add-ons"
            page == SettingsPage.PC_FEATURES && activeDev != null && !TvStore.isPc(activeDev) ->
                "TV HDMI Link"
            else -> page.title
        }

        val subText = when {
            page.deviceScoped && activeDev != null ->
                "${activeDev.name} · ${DeviceCapabilities.forDevice(activeDev).displayLabel}"
            page == SettingsPage.DEVICES ->
                "Add, reorder, hide, or edit saved devices"
            page == SettingsPage.QUICK_ACCESS || page == SettingsPage.APPEARANCE_GENERAL || page == SettingsPage.BACKUP ->
                "Applies across all devices"
            page == SettingsPage.ABOUT ->
                "TV Power v${BuildConfig.VERSION_NAME}"
            else -> ""
        }
        subtitleTv.text = subText
        subtitleTv.visibility = if (subText.isNotEmpty()) View.VISIBLE else View.GONE
    }

    fun refreshSummaries() {
        val prefs = activity.prefs
        val devices = TvStore.list(prefs)
        val activeDev = TvStore.active(prefs)

        // Ensure current sub-page is still valid for the active device
        if (activeDev == null && currentPage.deviceScoped) {
            openPage(SettingsPage.HUB, restoreScroll = false)
            return
        }
        if (activeDev != null) {
            val isPc = TvStore.isPc(activeDev)
            val isPcCouch = isPc && PcModePrefs.isCouchMode(prefs, activeDev.id)
            val isSmartHome = TvStore.isSmartHome(activeDev)
            val controlsValid = (!isPc || isPcCouch) && !isSmartHome
            val shortcutsValid = !isSmartHome
            val pcFeaturesValid = isPc || TvHdmiLink.supportsTvHdmiLink(activeDev, prefs)
            if ((currentPage == SettingsPage.CONTROLS && !controlsValid) ||
                (currentPage == SettingsPage.SHORTCUTS && !shortcutsValid) ||
                (currentPage == SettingsPage.PC_FEATURES && !pcFeaturesValid) ||
                (currentPage == SettingsPage.SMART_HOME && !isSmartHome)
            ) {
                openPage(SettingsPage.HUB, restoreScroll = false)
                return
            }
        }

        // 1. Manage Devices summary
        activity.findViewById<TextView>(R.id.tv_hub_devices_summary).text = when {
            devices.isEmpty() -> "No devices saved — tap to add one"
            devices.size == 1 -> "1 device · ${devices.first().name}"
            else -> "${devices.size} devices · Active: ${activeDev?.name ?: devices.first().name}"
        }

        // 2. Active Device hub card
        if (activeDev != null) {
            val caps = DeviceCapabilities.forDevice(activeDev)
            val isPc = TvStore.isPc(activeDev)
            val isPcCouch = isPc && PcModePrefs.isCouchMode(prefs, activeDev.id)
            val isSmartHome = TvStore.isSmartHome(activeDev)
            val isLgTv = TvStore.isLgTv(activeDev)

            activity.findViewById<TextView>(R.id.tv_hub_device_section).text =
                "${activeDev.name.uppercase()} · SETTINGS"

            val showControls = (!isPc || isPcCouch) && !isSmartHome
            val showPcApps = TvStore.isWifiPc(activeDev)
            val showShortcuts = !isSmartHome
            val showPcFeatures = isPc || TvHdmiLink.supportsTvHdmiLink(activeDev, prefs)
            val showSmartHome = isSmartHome

            activity.findViewById<View>(R.id.hub_row_controls).visibility =
                if (showControls) View.VISIBLE else View.GONE
            activity.findViewById<View>(R.id.hub_row_pc_apps).visibility =
                if (showPcApps) View.VISIBLE else View.GONE
            activity.findViewById<View>(R.id.hub_row_shortcuts).visibility =
                if (showShortcuts) View.VISIBLE else View.GONE
            activity.findViewById<View>(R.id.hub_row_pc_features).visibility =
                if (showPcFeatures) View.VISIBLE else View.GONE
            activity.findViewById<View>(R.id.hub_row_smart_home).visibility =
                if (showSmartHome) View.VISIBLE else View.GONE

            // Controls summary
            if (showControls) {
                val padLabel = QuickAccessPrefs.padModeFullLabel(
                    QuickAccessPrefs.getInAppPreferredPadMode(prefs, activeDev),
                    caps,
                )
                val extras = buildList {
                    add(padLabel)
                    if (isLgTv) {
                        add(if (RightPill.get(prefs) == RightPill.CHANNEL) "Channel pill" else "Brightness pill")
                    }
                    if (!TvStore.devBool(prefs, RemotePrefs.PREF_SHOW_VOLUME_BUTTONS, true)) {
                        add("Volume hidden")
                    }
                }
                activity.findViewById<TextView>(R.id.tv_hub_controls_summary).text =
                    extras.joinToString(" · ")
            }

            // Wi-Fi PC App Shortcuts summary (matches dedicated App Shortcuts row on TVs/Shield)
            if (showPcApps) {
                val pinnedText = activity.findViewById<TextView>(R.id.tv_pc_apps_count)?.text?.toString()
                    ?.ifBlank { "0/8 pinned" } ?: "0/8 pinned"
                activity.findViewById<TextView>(R.id.tv_hub_pc_apps_summary).text =
                    "$pinnedText · PC apps & Steam games"
            }

            // App Shortcuts (TV/Shield) or Keyboard Shortcuts (PC)
            if (showShortcuts) {
                val titleTv = activity.findViewById<TextView>(R.id.tv_hub_shortcuts_title)
                val sumTv = activity.findViewById<TextView>(R.id.tv_hub_shortcuts_summary)
                val iconIv = activity.findViewById<ImageView>(R.id.iv_hub_shortcuts)
                if (isPc) {
                    titleTv.text = "Keyboard Shortcuts"
                    iconIv.setImageResource(R.drawable.ic_android_keyboard)
                    val keyCount = PcShortcutStore.list(prefs).size
                    val sizeLabel = PcShortcutStore.getButtonSize(prefs).label
                    sumTv.text = "$keyCount shortcuts · $sizeLabel buttons"
                } else {
                    val isKodi = TvStore.isKodi(activeDev)
                    titleTv.text = if (isKodi) "Kodi Add-ons" else "App Shortcuts"
                    iconIv.setImageResource(R.drawable.ic_tune)
                    val curText = activity.findViewById<TextView>(R.id.tv_shortcuts_summary)?.text?.toString().orEmpty()
                    val selectedMatch = Regex("(\\d+/\\d+) selected").find(curText)?.groupValues?.getOrNull(1)
                    sumTv.text = if (selectedMatch != null) {
                        "$selectedMatch pinned · Style & layout"
                    } else if (isKodi) {
                        "Pin favorite Kodi add-ons and choose shortcut style"
                    } else {
                        "Pin favorite apps and choose shortcut style"
                    }
                }
            }

            // PC Controls & Features (PCs) or TV HDMI Link (external streaming/media devices)
            if (showPcFeatures) {
                val titleTv = activity.findViewById<TextView>(R.id.tv_hub_pc_features_title)
                val sumTv = activity.findViewById<TextView>(R.id.tv_hub_pc_features_summary)
                val autoHdmi = TvHdmiLink.isAutoSwitchHdmi(prefs, activeDev.id)
                val linkedTvId = TvHdmiLink.getLinkedTvId(prefs, activeDev.id)
                val linkedTvName = linkedTvId?.let { id -> devices.firstOrNull { it.id == id }?.name }
                if (isPc) {
                    titleTv.text = "PC Controls & Features"
                    val parts = buildList {
                        if (com.nic.lgpower.ui.gestures.AirMouseController.isSupported(activity)) {
                            if (com.nic.lgpower.core.AirMouseEngine.isEnabled(prefs, activeDev.id)) {
                                val sens = com.nic.lgpower.core.AirMouseEngine.getSensitivity(prefs, activeDev.id)
                                val label = com.nic.lgpower.core.AirMouseEngine.sensitivityLabel(sens)
                                    .substringBefore(" (")
                                add("Air Mouse: $label")
                            } else {
                                add("Air Mouse off")
                            }
                        }
                        if (autoHdmi && linkedTvName != null) add("Auto-HDMI: $linkedTvName")
                        else if (linkedTvName != null) add("Linked: $linkedTvName")
                        else add("Auto-HDMI off")
                        add(if (isPcCouch) "Couch Remote on" else "Couch Remote off")
                    }
                    sumTv.text = parts.joinToString(" · ")
                } else {
                    titleTv.text = "TV HDMI Link"
                    val hdmiLabel = TvHdmiLink.hdmiLabel(TvHdmiLink.getLinkedHdmiInput(prefs, activeDev.id))
                    sumTv.text = when {
                        autoHdmi && linkedTvName != null -> "Auto-HDMI: $linkedTvName ($hdmiLabel)"
                        linkedTvName != null -> "Linked: $linkedTvName ($hdmiLabel)"
                        else -> "Auto-switch your TV's HDMI input"
                    }
                }
            }

            // Smart Lights summary
            if (showSmartHome) {
                val nLights = SmartHomeStore.loadDevices(prefs, activeDev.id).size
                val nGroups = SmartHomeStore.loadGroups(prefs, activeDev.id).size
                val nPresets = SmartHomeStore.loadScenes(prefs, activeDev.id).size
                activity.findViewById<TextView>(R.id.tv_hub_smart_home_summary).text =
                    "$nLights ${if (nLights == 1) "light" else "lights"} · " +
                        "$nGroups ${if (nGroups == 1) "group" else "groups"} · " +
                        "$nPresets ${if (nPresets == 1) "preset" else "presets"}"
            }

            // Device Appearance summary
            val devTheme = activity.findViewById<TextView>(R.id.tv_device_theme_settings_value)?.text?.toString().orEmpty()
            val devAccent = activity.findViewById<TextView>(R.id.tv_device_accent_summary)?.text?.toString().orEmpty()
            val accentPart = if (devAccent.isNotBlank() && !devAccent.equals("Off", ignoreCase = true)) {
                "Accent: $devAccent"
            } else {
                "No custom accent"
            }
            activity.findViewById<TextView>(R.id.tv_hub_device_appearance_summary).text =
                listOf(devTheme, accentPart).filter { it.isNotBlank() }.joinToString(" · ")
                    .ifBlank { "Per-device theme & accent color" }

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
                else -> "Tap to edit or remove"
            }
            activity.findViewById<TextView>(R.id.tv_device_scope_subtitle).text =
                "${caps.displayLabel} · $endpoint"

            activity.syncCardDividers(activity.findViewById(R.id.group_hub_device))
        }

        // 3. App Settings hub card summaries
        val miniEnabled = QuickAccessPrefs.isMiniRemoteEnabled(prefs) &&
            NotificationMiniRemote.hasNotificationPermission(activity)
        activity.findViewById<TextView>(R.id.tv_hub_quick_access_summary).text = if (miniEnabled) {
            val targetLabel = QuickAccessPrefs.targetDisplayLabel(prefs, QuickAccessPrefs.getMiniRemoteTargetId(prefs))
            "On · $targetLabel"
        } else {
            "Off · Tap to show quick controls on your lock screen"
        }

        val globalThemeName = activity.findViewById<TextView>(R.id.tv_current_theme)?.text?.toString()
            ?.ifBlank { "Dark" } ?: "Dark"
        val keepScreenOn = prefs.getBoolean("keep_screen_on", false)
        activity.findViewById<TextView>(R.id.tv_hub_appearance_summary).text =
            if (keepScreenOn) "$globalThemeName · Keep screen on" else "$globalThemeName · Normal screen timeout"

        activity.findViewById<TextView>(R.id.tv_hub_about_summary).text =
            "v${BuildConfig.VERSION_NAME} · Updates, release notes & feedback"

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
            R.id.iv_hub_pc_apps,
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
