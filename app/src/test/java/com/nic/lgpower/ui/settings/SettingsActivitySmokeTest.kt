package com.nic.lgpower.ui.settings

import android.view.View
import androidx.test.core.app.ApplicationProvider
import com.nic.lgpower.core.AppPrefs
import com.nic.lgpower.core.DemoMode
import com.nic.lgpower.core.TvStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SettingsActivitySmokeTest {

    @Before
    fun seedDemoDevices() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val prefs = AppPrefs.get(ctx)
        prefs.edit().clear().commit()
        DemoMode.setEnabled(prefs, true)
    }

    @Test
    fun opensEverySettingsSubPage_forTvAndPcDevices() {
        val controller = Robolectric.buildActivity(SettingsActivity::class.java).setup()
        val activity = controller.get()
        ShadowLooper.idleMainLooper()

        // Navigate through every split sub-page from the Settings Hub
        for (page in SettingsPage.entries) {
            activity.hubController.openPage(page)
            ShadowLooper.idleMainLooper()

            val target = activity.findViewById<View>(page.containerId)
            assertNotNull("Expected sub-page container for $page", target)
            assertEquals("Page $page should be VISIBLE", View.VISIBLE, target.visibility)

            for (other in SettingsPage.entries) {
                if (other != page) {
                    assertEquals(
                        "Page $other should be GONE while viewing $page",
                        View.GONE,
                        activity.findViewById<View>(other.containerId).visibility,
                    )
                }
            }
        }

        // Switch active device to Demo Wi-Fi PC and verify unified Controls, Shortcuts & TV HDMI Link
        val wifiPc = TvStore.list(activity.prefs).first { TvStore.isWifiPc(it) }
        TvStore.switchTo(activity.prefs, wifiPc.id)
        activity.refreshDeviceSpecificUi()
        activity.hubController.openPage(SettingsPage.HUB)
        ShadowLooper.idleMainLooper()
        assertEquals(View.VISIBLE, activity.findViewById<View>(com.nic.lgpower.R.id.settings_device_switcher_scroll).visibility)
        assertEquals(View.VISIBLE, activity.findViewById<View>(com.nic.lgpower.R.id.hub_row_controls).visibility)
        assertEquals(View.VISIBLE, activity.findViewById<View>(com.nic.lgpower.R.id.hub_row_shortcuts).visibility)
        assertEquals(
            activity.getString(com.nic.lgpower.R.string.settings_hub_apps_and_shortcuts),
            activity.findViewById<android.widget.TextView>(com.nic.lgpower.R.id.tv_hub_shortcuts_title).text.toString(),
        )
        assertEquals(View.VISIBLE, activity.findViewById<View>(com.nic.lgpower.R.id.hub_row_pc_features).visibility)
        assertEquals(
            activity.getString(com.nic.lgpower.R.string.settings_hub_tv_hdmi_link),
            activity.findViewById<android.widget.TextView>(com.nic.lgpower.R.id.tv_hub_pc_features_title).text.toString(),
        )
        for (page in listOf(SettingsPage.CONTROLS, SettingsPage.SHORTCUTS, SettingsPage.PC_FEATURES)) {
            activity.hubController.openPage(page)
            ShadowLooper.idleMainLooper()
            assertEquals(View.VISIBLE, activity.findViewById<View>(page.containerId).visibility)
            assertEquals(View.VISIBLE, activity.findViewById<View>(com.nic.lgpower.R.id.settings_device_switcher_scroll).visibility)
        }
        // PC Controls live inside page_controls (split into Trackpad & Layout, Air Mouse, Volume); PC Apps picker lives inside page_shortcuts
        assertEquals(View.VISIBLE, activity.findViewById<View>(com.nic.lgpower.R.id.group_pc_controls).visibility)
        val expectedAirVis = if (com.nic.lgpower.ui.gestures.AirMouseController.isSupported(activity)) View.VISIBLE else View.GONE
        assertEquals(expectedAirVis, activity.findViewById<View>(com.nic.lgpower.R.id.group_pc_air_mouse).visibility)
        assertEquals(View.VISIBLE, activity.findViewById<View>(com.nic.lgpower.R.id.group_pc_volume).visibility)
        assertEquals(View.VISIBLE, activity.findViewById<View>(com.nic.lgpower.R.id.row_pc_scroll_wheel).visibility)
        assertEquals(View.VISIBLE, activity.findViewById<View>(com.nic.lgpower.R.id.row_pc_landscape_swap).visibility)
        assertEquals(View.VISIBLE, activity.findViewById<View>(com.nic.lgpower.R.id.row_pc_apps_picker).visibility)
        // Global pages hide the device switcher pill bar and show reorganized cards
        activity.hubController.openPage(SettingsPage.APPEARANCE_GENERAL)
        ShadowLooper.idleMainLooper()
        assertEquals(View.GONE, activity.findViewById<View>(com.nic.lgpower.R.id.settings_device_switcher_scroll).visibility)
        assertEquals(View.VISIBLE, activity.findViewById<View>(com.nic.lgpower.R.id.group_remote_layout).visibility)
        activity.hubController.openPage(SettingsPage.QUICK_ACCESS)
        ShadowLooper.idleMainLooper()
        assertEquals(View.VISIBLE, activity.findViewById<View>(com.nic.lgpower.R.id.group_bt_widgets).visibility)

        // Switch active device to Demo NVIDIA Shield and verify TV HDMI Link + inline shortcut style toggle
        val shield = TvStore.list(activity.prefs).first { TvStore.isShield(it) }
        TvStore.switchTo(activity.prefs, shield.id)
        activity.refreshDeviceSpecificUi()
        activity.hubController.openPage(SettingsPage.HUB)
        ShadowLooper.idleMainLooper()
        assertEquals(View.VISIBLE, activity.findViewById<View>(com.nic.lgpower.R.id.hub_row_pc_features).visibility)
        assertEquals(
            activity.getString(com.nic.lgpower.R.string.settings_hub_tv_hdmi_link),
            activity.findViewById<android.widget.TextView>(com.nic.lgpower.R.id.tv_hub_pc_features_title).text.toString(),
        )
        activity.hubController.openPage(SettingsPage.PC_FEATURES)
        ShadowLooper.idleMainLooper()
        assertEquals(View.GONE, activity.findViewById<View>(com.nic.lgpower.R.id.group_pc_controls).visibility)
        assertEquals(View.GONE, activity.findViewById<View>(com.nic.lgpower.R.id.group_pc_air_mouse).visibility)
        assertEquals(View.GONE, activity.findViewById<View>(com.nic.lgpower.R.id.group_pc_volume).visibility)
        assertEquals(View.VISIBLE, activity.findViewById<View>(com.nic.lgpower.R.id.group_tv_hdmi_link).visibility)

        // Verify grouped Controls & Gestures sections adapt cleanly per device
        activity.hubController.openPage(SettingsPage.CONTROLS)
        ShadowLooper.idleMainLooper()
        assertEquals(View.VISIBLE, activity.findViewById<View>(com.nic.lgpower.R.id.group_controls).visibility)
        assertEquals(View.VISIBLE, activity.findViewById<View>(com.nic.lgpower.R.id.row_scroll_wheel).visibility)
        assertEquals(View.VISIBLE, activity.findViewById<View>(com.nic.lgpower.R.id.group_controls_sliders).visibility)
        assertEquals(View.VISIBLE, activity.findViewById<View>(com.nic.lgpower.R.id.group_controls_buttons).visibility)
        assertEquals(View.GONE, activity.findViewById<View>(com.nic.lgpower.R.id.group_controls_power).visibility)
        assertEquals(
            activity.getString(com.nic.lgpower.R.string.settings_section_volume_channels),
            activity.findViewById<android.widget.TextView>(com.nic.lgpower.R.id.tv_section_controls_sliders).text.toString(),
        )
        assertEquals(View.VISIBLE, activity.findViewById<View>(com.nic.lgpower.R.id.row_show_channel_buttons).visibility)
        assertEquals(false, activity.findViewById<android.widget.Switch>(com.nic.lgpower.R.id.switch_show_channel_buttons).isChecked)

        // Verify Demo Samsung exposes Show channel buttons toggle and persists per-device state
        val samsung = TvStore.list(activity.prefs).first { TvStore.isSamsung(it) }
        TvStore.switchTo(activity.prefs, samsung.id)
        activity.refreshDeviceSpecificUi()
        activity.hubController.openPage(SettingsPage.CONTROLS)
        ShadowLooper.idleMainLooper()
        assertEquals(View.VISIBLE, activity.findViewById<View>(com.nic.lgpower.R.id.row_show_channel_buttons).visibility)
        val chSwitch = activity.findViewById<android.widget.Switch>(com.nic.lgpower.R.id.switch_show_channel_buttons)
        assertEquals(true, chSwitch.isChecked)
        chSwitch.isChecked = false
        assertEquals(
            false,
            TvStore.devBoolFor(activity.prefs, samsung.id, com.nic.lgpower.core.RemotePrefs.PREF_SHOW_CHANNEL_BUTTONS, true),
        )
        assertTrue(
            buildControlsSummary(activity, activity.prefs, samsung)
                .contains(activity.getString(com.nic.lgpower.R.string.settings_hub_channels_hidden)),
        )

        // Verify Demo LG shows channel toggle only when switched to Channel pill mode
        val lg = TvStore.list(activity.prefs).first { TvStore.isLgTv(it) }
        TvStore.switchTo(activity.prefs, lg.id)
        activity.refreshDeviceSpecificUi()
        activity.hubController.openPage(SettingsPage.CONTROLS)
        ShadowLooper.idleMainLooper()
        assertEquals(View.GONE, activity.findViewById<View>(com.nic.lgpower.R.id.row_show_channel_buttons).visibility)
        activity.findViewById<android.widget.Switch>(com.nic.lgpower.R.id.switch_channel_pill).isChecked = true
        assertEquals(View.VISIBLE, activity.findViewById<View>(com.nic.lgpower.R.id.row_show_channel_buttons).visibility)
        assertEquals(View.GONE, activity.findViewById<View>(com.nic.lgpower.R.id.row_show_brightness_slider).visibility)

        // Verify Demo Kodi shows "Library & Add-ons" on Hub and Volume-only sliders header
        val kodi = TvStore.list(activity.prefs).first { TvStore.isKodi(it) }
        TvStore.switchTo(activity.prefs, kodi.id)
        activity.refreshDeviceSpecificUi()
        activity.hubController.openPage(SettingsPage.HUB)
        ShadowLooper.idleMainLooper()
        assertEquals(
            activity.getString(com.nic.lgpower.R.string.settings_hub_kodi_library_addons),
            activity.findViewById<android.widget.TextView>(com.nic.lgpower.R.id.tv_hub_shortcuts_title).text.toString(),
        )
        activity.hubController.openPage(SettingsPage.CONTROLS)
        ShadowLooper.idleMainLooper()
        assertEquals(
            activity.getString(com.nic.lgpower.R.string.settings_section_controls_volume),
            activity.findViewById<android.widget.TextView>(com.nic.lgpower.R.id.tv_section_controls_sliders).text.toString(),
        )
        assertEquals(View.GONE, activity.findViewById<View>(com.nic.lgpower.R.id.row_show_channel_buttons).visibility)
        assertEquals(View.GONE, activity.findViewById<View>(com.nic.lgpower.R.id.row_scroll_wheel).visibility)

        // Verify inline Large text buttons switch inside App Shortcuts updates device preference
        activity.hubController.openPage(SettingsPage.SHORTCUTS)
        ShadowLooper.idleMainLooper()
        val styleSwitch = activity.findViewById<android.widget.Switch>(com.nic.lgpower.R.id.switch_shortcut_style)
        assertNotNull(styleSwitch)
        styleSwitch.isChecked = true
        assertEquals(
            com.nic.lgpower.core.RemotePrefs.STYLE_BUTTONS,
            com.nic.lgpower.core.RemotePrefs.getShortcutStyle(activity.prefs),
        )
        styleSwitch.isChecked = false
        assertEquals(
            com.nic.lgpower.core.RemotePrefs.STYLE_ICONS,
            com.nic.lgpower.core.RemotePrefs.getShortcutStyle(activity.prefs),
        )

        // Verify auto-check updates switch defaults to ON and persists toggle state
        activity.hubController.openPage(SettingsPage.ABOUT)
        ShadowLooper.idleMainLooper()
        val updateSwitch = activity.findViewById<android.widget.Switch>(com.nic.lgpower.R.id.switch_auto_check_updates)
        assertNotNull(updateSwitch)
        assertEquals(true, updateSwitch.isChecked)
        assertEquals(true, com.nic.lgpower.core.update.AppUpdater.isAutoCheckEnabled(activity.prefs))
        updateSwitch.isChecked = false
        assertEquals(false, com.nic.lgpower.core.update.AppUpdater.isAutoCheckEnabled(activity.prefs))

        controller.pause().stop().destroy()
    }

    @Test
    @Config(sdk = [34], qualifiers = "land")
    fun landscape_settingsActivity_navigatesSplitSubPagesWithoutCrash() {
        val controller = Robolectric.buildActivity(SettingsActivity::class.java).setup()
        val activity = controller.get()
        ShadowLooper.idleMainLooper()

        for (page in listOf(
            SettingsPage.DEVICES,
            SettingsPage.CONTROLS,
            SettingsPage.QUICK_ACCESS,
            SettingsPage.BACKUP,
            SettingsPage.ABOUT,
        )) {
            activity.hubController.openPage(page)
            ShadowLooper.idleMainLooper()
            assertEquals(View.VISIBLE, activity.findViewById<View>(page.containerId).visibility)
        }

        controller.pause().stop().destroy()
    }

    @Test
    fun zeroDevicesPaired_opensSettingsHubAndAllGlobalSubPagesWithoutCrash() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        AppPrefs.get(ctx).edit().clear().commit()

        val controller = Robolectric.buildActivity(SettingsActivity::class.java).setup()
        val activity = controller.get()
        ShadowLooper.idleMainLooper()

        for (page in listOf(
            SettingsPage.HUB,
            SettingsPage.DEVICES,
            SettingsPage.QUICK_ACCESS,
            SettingsPage.APPEARANCE_GENERAL,
            SettingsPage.BACKUP,
            SettingsPage.ABOUT,
        )) {
            activity.hubController.openPage(page)
            ShadowLooper.idleMainLooper()
            assertEquals(View.VISIBLE, activity.findViewById<View>(page.containerId).visibility)
        }

        controller.pause().stop().destroy()
    }

    @Test
    fun overloadedPillBar_scrollsSelectedDeviceIntoViewOnOpen() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val prefs = AppPrefs.get(ctx)
        val devices = TvStore.list(prefs)
        val lastDevice = devices.last()
        TvStore.switchTo(prefs, lastDevice.id)

        val controller = Robolectric.buildActivity(SettingsActivity::class.java).setup()
        val activity = controller.get()
        ShadowLooper.idleMainLooper()

        val scroll = activity.findViewById<android.widget.HorizontalScrollView>(
            com.nic.lgpower.R.id.settings_device_switcher_scroll,
        )
        val strip = activity.findViewById<android.widget.LinearLayout>(
            com.nic.lgpower.R.id.settings_device_switcher,
        )
        // Measure and lay out with a constrained viewport so the 14+ demo pills overflow horizontally
        val viewportWidth = 360
        scroll.measure(
            View.MeasureSpec.makeMeasureSpec(viewportWidth, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(120, View.MeasureSpec.AT_MOST),
        )
        scroll.layout(0, 0, viewportWidth, scroll.measuredHeight)
        ShadowLooper.idleMainLooper()

        val selectedPill = strip.getChildAt(devices.size - 1)
        org.junit.Assert.assertTrue(
            "Expected pillbar strip (${strip.width}px) to overflow viewport ($viewportWidth px)",
            strip.width > viewportWidth,
        )
        org.junit.Assert.assertTrue(
            "Expected scrollX (${scroll.scrollX}) > 0 when last device is active",
            scroll.scrollX > 0,
        )
        org.junit.Assert.assertTrue(
            "Selected pill [${selectedPill.left}..${selectedPill.right}] must be onscreen inside [${scroll.scrollX}..${scroll.scrollX + scroll.width}]",
            selectedPill.left >= scroll.scrollX && selectedPill.right <= scroll.scrollX + scroll.width,
        )

        controller.pause().stop().destroy()
    }

    @Test
    fun cardDividersNeverStack_andPcCouchModeDeduplicatesVolumeCard() {
        val controller = Robolectric.buildActivity(SettingsActivity::class.java).setup()
        val activity = controller.get()
        ShadowLooper.idleMainLooper()

        fun assertNoAdjacentVisibleDividers(card: android.view.ViewGroup, name: String) {
            var prevWasVisibleDivider = false
            for (i in 0 until card.childCount) {
                val child = card.getChildAt(i)
                if (child.visibility != View.VISIBLE) continue
                val isDiv = child.tag == "divider"
                org.junit.Assert.assertFalse(
                    "Found consecutive visible dividers in $name at child $i",
                    isDiv && prevWasVisibleDivider,
                )
                prevWasVisibleDivider = isDiv
            }
        }

        // Hub device card on LG TV (has hidden PC Features & Smart Home rows in the middle)
        val lg = TvStore.list(activity.prefs).first { TvStore.isLgTv(it) }
        TvStore.switchTo(activity.prefs, lg.id)
        activity.refreshDeviceSpecificUi()
        activity.hubController.openPage(SettingsPage.HUB)
        ShadowLooper.idleMainLooper()
        assertNoAdjacentVisibleDividers(
            activity.findViewById(com.nic.lgpower.R.id.group_hub_device),
            "group_hub_device (LG)",
        )

        // Wi-Fi PC in Couch Mode: single unified Volume card, trackpad-only rows hidden, no stacked dividers
        val wifiPc = TvStore.list(activity.prefs).first { TvStore.isWifiPc(it) }
        com.nic.lgpower.devices.pc.PcModePrefs.setCouchMode(activity.prefs, wifiPc.id, true)
        TvStore.switchTo(activity.prefs, wifiPc.id)
        activity.refreshDeviceSpecificUi()
        activity.hubController.openPage(SettingsPage.CONTROLS)
        ShadowLooper.idleMainLooper()

        assertEquals(View.GONE, activity.findViewById<View>(com.nic.lgpower.R.id.group_pc_volume).visibility)
        assertEquals(View.VISIBLE, activity.findViewById<View>(com.nic.lgpower.R.id.group_controls_sliders).visibility)
        assertEquals(View.VISIBLE, activity.findViewById<View>(com.nic.lgpower.R.id.row_volume_target).visibility)
        assertEquals(View.GONE, activity.findViewById<View>(com.nic.lgpower.R.id.row_pc_show_mouse_buttons).visibility)
        assertEquals(View.GONE, activity.findViewById<View>(com.nic.lgpower.R.id.row_pc_show_audio).visibility)
        assertEquals(View.GONE, activity.findViewById<View>(com.nic.lgpower.R.id.row_pc_show_gamepad).visibility)
        assertNoAdjacentVisibleDividers(
            activity.findViewById(com.nic.lgpower.R.id.group_pc_controls),
            "group_pc_controls (PC Couch)",
        )

        controller.pause().stop().destroy()
    }
}
