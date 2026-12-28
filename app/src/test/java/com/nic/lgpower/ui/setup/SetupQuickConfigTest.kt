package com.nic.lgpower.ui.setup

import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.nic.lgpower.R
import com.nic.lgpower.core.AppPrefs
import com.nic.lgpower.core.TvStore
import com.nic.lgpower.devices.common.TvHdmiLink
import com.nic.lgpower.devices.pc.PcModePrefs
import com.nic.lgpower.quickaccess.QuickAccessPrefs
import com.nic.lgpower.quickaccess.QuickAccessPrefs.PadStartMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
class SetupQuickConfigTest {

    @Before
    fun clearPrefs() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        AppPrefs.get(ctx).edit().clear().commit()
    }

    private fun collectTexts(root: View): List<String> {
        val out = ArrayList<String>()
        if (root is TextView) out.add(root.text.toString())
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) out.addAll(collectTexts(root.getChildAt(i)))
        }
        return out
    }

    @Test
    fun quickConfig_showsAllApplicableNavModesAndHint_andPersistsSwipePad() {
        val controller = Robolectric.buildActivity(SetupActivity::class.java).setup()
        val activity = controller.get()
        ShadowLooper.idleMainLooper()

        assertEquals(View.VISIBLE, activity.findViewById<View>(R.id.setup_app_icon).visibility)

        // LG webOS supports D-Pad, Touchpad, AND Swipe Pad
        activity.prefs.edit().putString("tv_ip", "192.168.1.50").putString("client_key", "k1").commit()
        activity.showPairingScreen("192.168.1.50", connecting = false, deviceType = TvStore.TYPE_WEBOS)
        activity.showSuccess("192.168.1.50", TvStore.TYPE_WEBOS, "Living Room LG")
        ShadowLooper.idleMainLooper()

        val quickContainer = activity.findViewById<LinearLayout>(R.id.quick_config_container)
        val lgTexts = collectTexts(quickContainer)
        assertTrue("Expected D-Pad for LG", "D-Pad" in lgTexts)
        assertTrue("Expected Touchpad for LG", "Touchpad" in lgTexts)
        assertTrue("Expected Swipe Pad for LG", "Swipe Pad" in lgTexts)
        assertTrue(
            "Expected App Shortcuts section for LG",
            activity.getString(R.string.settings_hub_app_shortcuts) in lgTexts,
        )
        assertTrue(
            "Expected Controls & Gestures section for LG",
            activity.getString(R.string.settings_hub_controls) in lgTexts,
        )
        assertTrue(
            "Expected later-editable hint text",
            activity.getString(R.string.setup_quick_settings_hint) in lgTexts,
        )
        // Suggested accent color is live-previewed as the top gradient backdrop, and tapping Off removes it
        val setupRoot = activity.findViewById<View>(R.id.setup_root)
        assertTrue(
            "Expected ambient accent LayerDrawable backdrop on Quick Setup",
            setupRoot.background is android.graphics.drawable.LayerDrawable,
        )
        fun findByDesc(root: View, desc: String): View? {
            if (root.contentDescription == desc) return root
            if (root is ViewGroup) {
                for (i in 0 until root.childCount) findByDesc(root.getChildAt(i), desc)?.let { return it }
            }
            return null
        }
        fun findByText(root: View, text: String): View? {
            if (root is TextView && root.text.toString() == text) return root
            if (root is ViewGroup) {
                for (i in 0 until root.childCount) findByText(root.getChildAt(i), text)?.let { return it }
            }
            return null
        }
        val cobaltDot = findByDesc(quickContainer, "Cobalt")
        assertTrue("Expected Cobalt accent swatch in Quick Setup", cobaltDot != null)
        cobaltDot!!.performClick()
        assertTrue(setupRoot.background is android.graphics.drawable.LayerDrawable)
        val offPill = findByText(quickContainer, activity.getString(R.string.common_off))
        assertTrue("Expected Off accent pill in Quick Setup", offPill != null)
        offPill!!.performClick()
        assertFalse(
            "Selecting Off should clear the gradient backdrop",
            setupRoot.background is android.graphics.drawable.LayerDrawable,
        )

        val tv = TvStore.addFromLive(activity.prefs, "Living Room LG", "udn-1", TvStore.TYPE_WEBOS)
        val pickedApps = listOf(
            com.nic.lgpower.core.DeviceApp("youtube", "YouTube"),
            com.nic.lgpower.core.DeviceApp("netflix", "Netflix"),
        )
        activity.applyQuickConfig(
            tv,
            QuickConfigSelection(
                accentColor = TvStore.ACCENT_SWATCHES.first().second,
                defaultNavPad = PadStartMode.SWIPE,
                appsLoaded = true,
                userEditedApps = true,
                selectedApps = pickedApps.toMutableList(),
            ),
        )
        val reloadedTv = TvStore.list(activity.prefs).first { it.id == tv.id }
        assertEquals(TvStore.ACCENT_SWATCHES.first().second, reloadedTv.accentColor)
        assertEquals(PadStartMode.SWIPE, QuickAccessPrefs.getInAppPreferredPadMode(activity.prefs, reloadedTv))
        assertEquals(
            pickedApps,
            com.nic.lgpower.devices.common.DeviceShortcutStore.loadForDevice(activity.prefs, tv.id),
        )

        // Samsung TV supports D-Pad and Swipe Pad (no Touchpad)
        activity.showSuccess("192.168.1.51", TvStore.TYPE_SAMSUNG, "Bedroom Samsung")
        ShadowLooper.idleMainLooper()
        val samsungTexts = collectTexts(quickContainer)
        assertTrue("Expected D-Pad for Samsung", "D-Pad" in samsungTexts)
        assertFalse("Samsung should not show Touchpad", "Touchpad" in samsungTexts)
        assertTrue("Expected Swipe Pad for Samsung", "Swipe Pad" in samsungTexts)

        // Plex shows Library Shortcuts (not generic App Shortcuts)
        activity.showSuccess("192.168.1.52", TvStore.TYPE_PLEX, "Living Room Plex")
        ShadowLooper.idleMainLooper()
        val plexTexts = collectTexts(quickContainer)
        assertFalse(
            "Plex should not show generic App Shortcuts section",
            activity.getString(R.string.settings_hub_app_shortcuts) in plexTexts,
        )
        assertTrue(
            "Expected Library Shortcuts section for Plex",
            activity.getString(R.string.settings_hub_library_shortcuts) in plexTexts,
        )

        // Wi-Fi PC: default Suggested accent + "+ Pair Another Device" chaining + Couch Mode + HDMI Link
        activity.prefs.edit()
            .putString("tv_ip", "192.168.1.128")
            .putString("client_key", "tok-pc")
            .putString("device_type", TvStore.TYPE_WIFI_PC)
            .commit()
        activity.showPairingScreen("192.168.1.128", connecting = false, deviceType = TvStore.TYPE_WIFI_PC)
        activity.showSuccess("192.168.1.128", TvStore.TYPE_WIFI_PC, "Gaming PC")
        ShadowLooper.idleMainLooper()
        val pcTexts = collectTexts(quickContainer)
        assertTrue(
            "Expected PC Apps & Steam Games section for Wi-Fi PC",
            activity.getString(R.string.settings_pc_apps_games) in pcTexts,
        )

        assertEquals("Gaming PC", activity.findViewById<EditText>(R.id.edit_tv_name).text.toString())
        assertEquals(View.VISIBLE, activity.findViewById<Button>(R.id.btn_pair_another).visibility)

        activity.findViewById<Button>(R.id.btn_pair_another).performClick()
        ShadowLooper.idleMainLooper()

        assertFalse("SetupActivity should stay open to pair another device", activity.isFinishing)
        assertTrue(activity.inAddSession)
        val savedPc = TvStore.list(activity.prefs).first { it.name == "Gaming PC" }
        assertEquals(TvStore.TYPE_WIFI_PC, savedPc.type)
        assertEquals(TvStore.defaultAccentForType(TvStore.TYPE_WIFI_PC), savedPc.accentColor)

        activity.applyQuickConfig(
            savedPc,
            QuickConfigSelection(
                pcCouchMode = true,
                defaultNavPad = PadStartMode.SWIPE,
                linkedTvId = tv.id,
                linkedHdmiInput = "HDMI_2",
            ),
        )
        assertTrue(PcModePrefs.isCouchMode(activity.prefs, savedPc.id))
        assertEquals(PadStartMode.SWIPE, QuickAccessPrefs.getInAppPreferredPadMode(activity.prefs, savedPc))
        assertEquals(tv.id, TvHdmiLink.getLinkedTvId(activity.prefs, savedPc.id))
        assertEquals("HDMI_2", TvHdmiLink.getLinkedHdmiInput(activity.prefs, savedPc.id))
        assertTrue(TvHdmiLink.isAutoSwitchHdmi(activity.prefs, savedPc.id))

        controller.pause().stop().destroy()
    }

    @Test
    fun suggestMatchingInput_andDiscoverySorting_workCleanly() {
        val choices = listOf(
            "HDMI_1" to "HDMI 1 · PlayStation 5",
            "HDMI_2" to "HDMI 2 · Gaming PC",
            "HDMI_3" to "HDMI 3 · NVIDIA Shield",
        )
        assertEquals(
            "HDMI_2" to "HDMI 2 · Gaming PC",
            TvHdmiLink.suggestMatchingInput(choices, TvStore.TYPE_WIFI_PC, "Office Desktop"),
        )
        assertEquals(
            "HDMI_3" to "HDMI 3 · NVIDIA Shield",
            TvHdmiLink.suggestMatchingInput(choices, TvStore.TYPE_SHIELD, "Living Room"),
        )
        assertEquals(
            null,
            TvHdmiLink.suggestMatchingInput(choices, TvStore.TYPE_ROKU, "Roku Stick"),
        )

        val controller = Robolectric.buildActivity(SetupActivity::class.java).setup()
        val activity = controller.get()
        ShadowLooper.idleMainLooper()

        // Add LG TV so it appears as already added, then render a mixed discovery list
        activity.prefs.edit().putString("tv_ip", "192.168.1.50").putString("client_key", "k1").commit()
        TvStore.addFromLive(activity.prefs, "Living Room LG", "udn-lg", TvStore.TYPE_WEBOS)

        val firstList = listOf(
            SetupActivity.DiscoveredDevice("192.168.1.50", "LG TV", "udn-lg", TvStore.TYPE_WEBOS),
            SetupActivity.DiscoveredDevice("192.168.1.128", "Workstation", null, TvStore.TYPE_WIFI_PC),
        )
        activity.showTvList(firstList, scanning = true)
        ShadowLooper.idleMainLooper()

        assertEquals(
            activity.getString(R.string.setup_devices_scanning),
            activity.findViewById<TextView>(R.id.tv_list_label).text.toString(),
        )
        val container = activity.findViewById<LinearLayout>(R.id.tv_items_container)
        val firstCard = container.getChildAt(0) as LinearLayout
        val initialFirstRow = firstCard.getChildAt(0)
        val texts = collectTexts(container)
        // Strict arrival order (no mid-scan re-sorting that would shift rows under a user's finger)
        assertTrue(texts.indexOf("Living Room LG") < texts.indexOf("Workstation"))
        assertTrue(activity.getString(R.string.setup_device_already_added) in texts)

        // When a third device arrives later in the scan, it must append in place without tearing down existing rows
        activity.showTvList(
            firstList + SetupActivity.DiscoveredDevice("192.168.1.99", "NVIDIA Shield", "sh-1", TvStore.TYPE_SHIELD),
            scanning = false,
        )
        ShadowLooper.idleMainLooper()
        assertTrue("Existing row view should stay intact during incremental append", container.getChildAt(0) === firstCard)
        assertTrue("First row should remain at index 0 untouched", firstCard.getChildAt(0) === initialFirstRow)
        val finalTexts = collectTexts(container)
        assertTrue(finalTexts.indexOf("Workstation") < finalTexts.indexOf("NVIDIA Shield"))

        controller.pause().stop().destroy()
    }
}
