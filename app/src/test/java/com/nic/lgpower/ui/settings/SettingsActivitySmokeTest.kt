package com.nic.lgpower.ui.settings

import android.view.View
import androidx.test.core.app.ApplicationProvider
import com.nic.lgpower.core.AppPrefs
import com.nic.lgpower.core.DemoMode
import com.nic.lgpower.core.TvStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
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
            "Apps & Shortcuts",
            activity.findViewById<android.widget.TextView>(com.nic.lgpower.R.id.tv_hub_shortcuts_title).text.toString(),
        )
        assertEquals(View.VISIBLE, activity.findViewById<View>(com.nic.lgpower.R.id.hub_row_pc_features).visibility)
        assertEquals(
            "TV HDMI Link",
            activity.findViewById<android.widget.TextView>(com.nic.lgpower.R.id.tv_hub_pc_features_title).text.toString(),
        )
        for (page in listOf(SettingsPage.CONTROLS, SettingsPage.SHORTCUTS, SettingsPage.PC_FEATURES)) {
            activity.hubController.openPage(page)
            ShadowLooper.idleMainLooper()
            assertEquals(View.VISIBLE, activity.findViewById<View>(page.containerId).visibility)
            assertEquals(View.VISIBLE, activity.findViewById<View>(com.nic.lgpower.R.id.settings_device_switcher_scroll).visibility)
        }
        // PC Controls live inside page_controls; PC Apps picker lives inside page_shortcuts
        assertEquals(View.VISIBLE, activity.findViewById<View>(com.nic.lgpower.R.id.group_pc_controls).visibility)
        assertEquals(View.VISIBLE, activity.findViewById<View>(com.nic.lgpower.R.id.row_pc_apps_picker).visibility)
        // Global pages hide the device switcher pill bar
        activity.hubController.openPage(SettingsPage.APPEARANCE_GENERAL)
        ShadowLooper.idleMainLooper()
        assertEquals(View.GONE, activity.findViewById<View>(com.nic.lgpower.R.id.settings_device_switcher_scroll).visibility)

        // Switch active device to Demo NVIDIA Shield and verify TV HDMI Link + inline shortcut style toggle
        val shield = TvStore.list(activity.prefs).first { TvStore.isShield(it) }
        TvStore.switchTo(activity.prefs, shield.id)
        activity.refreshDeviceSpecificUi()
        activity.hubController.openPage(SettingsPage.HUB)
        ShadowLooper.idleMainLooper()
        assertEquals(View.VISIBLE, activity.findViewById<View>(com.nic.lgpower.R.id.hub_row_pc_features).visibility)
        assertEquals(
            "TV HDMI Link",
            activity.findViewById<android.widget.TextView>(com.nic.lgpower.R.id.tv_hub_pc_features_title).text.toString(),
        )
        activity.hubController.openPage(SettingsPage.PC_FEATURES)
        ShadowLooper.idleMainLooper()
        assertEquals(View.GONE, activity.findViewById<View>(com.nic.lgpower.R.id.group_pc_controls).visibility)
        assertEquals(View.VISIBLE, activity.findViewById<View>(com.nic.lgpower.R.id.group_tv_hdmi_link).visibility)

        // Verify grouped Controls & Gestures sections adapt cleanly per device
        activity.hubController.openPage(SettingsPage.CONTROLS)
        ShadowLooper.idleMainLooper()
        assertEquals(View.VISIBLE, activity.findViewById<View>(com.nic.lgpower.R.id.group_controls).visibility)
        assertEquals(View.VISIBLE, activity.findViewById<View>(com.nic.lgpower.R.id.group_controls_sliders).visibility)
        assertEquals(View.VISIBLE, activity.findViewById<View>(com.nic.lgpower.R.id.group_controls_buttons).visibility)
        assertEquals(View.GONE, activity.findViewById<View>(com.nic.lgpower.R.id.group_controls_power).visibility)
        assertEquals(
            activity.getString(com.nic.lgpower.R.string.settings_section_controls_volume),
            activity.findViewById<android.widget.TextView>(com.nic.lgpower.R.id.tv_section_controls_sliders).text.toString(),
        )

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
        assertEquals(true, com.nic.lgpower.core.AppUpdater.isAutoCheckEnabled(activity.prefs))
        updateSwitch.isChecked = false
        assertEquals(false, com.nic.lgpower.core.AppUpdater.isAutoCheckEnabled(activity.prefs))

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
}
