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

        // Switch active device to Demo Wi-Fi PC and verify PC-specific settings pages refresh cleanly
        val wifiPc = TvStore.list(activity.prefs).first { TvStore.isWifiPc(it) }
        TvStore.switchTo(activity.prefs, wifiPc.id)
        activity.refreshDeviceSpecificUi()
        for (page in listOf(SettingsPage.CONTROLS, SettingsPage.SHORTCUTS, SettingsPage.PC_FEATURES)) {
            activity.hubController.openPage(page)
            ShadowLooper.idleMainLooper()
            assertEquals(View.VISIBLE, activity.findViewById<View>(page.containerId).visibility)
        }

        // Switch active device to Demo NVIDIA Shield and verify TV HDMI Link is exposed without PC Controls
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
}
