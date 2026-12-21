package com.nic.lgpower.ui.main

import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.nic.lgpower.R
import com.nic.lgpower.core.AppPrefs
import com.nic.lgpower.core.DemoMode
import com.nic.lgpower.core.RemoteExtraButton
import com.nic.lgpower.core.TvStore
import com.nic.lgpower.ui.views.showExtraButtonsSheet
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MainActivitySmokeTest {

    @Before
    fun seedDemoDevices() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val prefs = AppPrefs.get(ctx)
        prefs.edit().clear().commit()
        DemoMode.setEnabled(prefs, true)
    }

    @Test
    fun portrait_cyclesAllDemoEcosystems_andOpensNumpadAndExtrasSheets() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        ShadowLooper.idleMainLooper()

        val devices = TvStore.list(activity.appPrefs)
        assertTrue("Expected at least 10 demo devices, found ${devices.size}", devices.size >= 10)

        for (dev in devices) {
            activity.switchActiveDeviceInPlace(dev.id)
            ShadowLooper.idleMainLooper()

            assertEquals(dev.name, activity.findViewById<TextView>(R.id.tv_main_title).text.toString())

            when {
                TvStore.isSmartHome(dev) -> {
                    assertEquals(View.VISIBLE, activity.findViewById<View>(R.id.lights_remote_body).visibility)
                }
                TvStore.isPc(dev) -> {
                    val pcBody = activity.findViewById<View>(R.id.pc_remote_body)
                    assertNotNull("PC body should be inflated for ${dev.name}", pcBody)
                    assertEquals(View.VISIBLE, pcBody.visibility)
                }
                else -> {
                    assertEquals(View.VISIBLE, activity.findViewById<View>(R.id.tv_remote_body).visibility)
                }
            }

            if (RemoteExtraButton.availableFor(dev.type).isNotEmpty()) {
                activity.showExtraButtonsSheet(activity.appPrefs, dev) {
                    activity.renderRemoteExtrasBar(force = true)
                }
                val dialog = ShadowDialog.getLatestDialog()
                assertNotNull("Extra buttons sheet should open for ${dev.name}", dialog)
                assertTrue(dialog.isShowing)
                dialog.dismiss()
            }

            if (RemoteExtraButton.NUMPAD in RemoteExtraButton.availableFor(dev.type)) {
                activity.showNumpadSheet()
                assertNotNull("Numpad sheet should open for ${dev.name}", activity.numpadDialog)
                assertTrue(activity.numpadDialog!!.isShowing)
                activity.numpadDialog?.dismiss()
            }
        }

        controller.pause().stop().destroy()
    }

    @Test
    @Config(sdk = [34], qualifiers = "land")
    fun landscape_inflatesTwoColumnRemoteAndPcBodyWithoutCrash() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        ShadowLooper.idleMainLooper()

        val tvBody = activity.findViewById<LinearLayout>(R.id.tv_remote_body)
        assertEquals(LinearLayout.HORIZONTAL, tvBody.orientation)

        val devices = TvStore.list(activity.appPrefs)
        val targets = listOfNotNull(
            devices.firstOrNull { it.type == TvStore.TYPE_WEBOS },
            devices.firstOrNull { it.type == TvStore.TYPE_SHIELD },
            devices.firstOrNull { it.type == TvStore.TYPE_KODI },
            devices.firstOrNull { it.type == TvStore.TYPE_WIFI_PC },
            devices.firstOrNull { it.type == TvStore.TYPE_SMART_HOME },
        )
        assertTrue(targets.size >= 4)

        for (dev in targets) {
            activity.switchActiveDeviceInPlace(dev.id)
            ShadowLooper.idleMainLooper()
            if (TvStore.isPc(dev)) {
                val pcBody = activity.findViewById<LinearLayout>(R.id.pc_remote_body)
                assertNotNull(pcBody)
                assertEquals(LinearLayout.HORIZONTAL, pcBody.orientation)
            }
        }

        controller.pause().stop().destroy()
    }

    @Test
    @Config(sdk = [34], qualifiers = "sw600dp-land")
    fun tablet_sw600dp_usesTabletDimensWithoutCrash() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        ShadowLooper.idleMainLooper()

        val padPx = activity.resources.getDimensionPixelSize(R.dimen.main_pad_h)
        val expectedPx = (48f * activity.resources.displayMetrics.density).toInt()
        assertEquals(expectedPx, padPx)

        controller.pause().stop().destroy()
    }

    @Test
    @Config(sdk = [34], qualifiers = "sw410dp-w914dp-h412dp-land-420dpi")
    fun pixel8Landscape_fitsAllControlsWithoutVerticalScrolling() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        ShadowLooper.idleMainLooper()

        val d = activity.resources.displayMetrics.density
        val widthPx = (914f * d).toInt()
        // Pixel 8 landscape height = 412dp minus ~48dp status + gesture bars = ~364dp usable
        val maxUsableHeightPx = (364f * d).toInt()

        val devices = TvStore.list(activity.appPrefs)
        val targets = listOfNotNull(
            devices.firstOrNull { it.type == TvStore.TYPE_WEBOS },
            devices.firstOrNull { it.type == TvStore.TYPE_SHIELD },
            devices.firstOrNull { it.type == TvStore.TYPE_ROKU },
            devices.firstOrNull { it.type == TvStore.TYPE_KODI },
        )
        assertTrue(targets.size == 4)

        val inner = activity.findViewById<View>(R.id.main_scroll_inner)
        for (dev in targets) {
            activity.switchActiveDeviceInPlace(dev.id)
            ShadowLooper.idleMainLooper()

            inner.measure(
                View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
            )
            val measuredDp = inner.measuredHeight / d
            assertTrue(
                "Expected ${dev.name} landscape content (${measuredDp}dp) to fit within 364dp without scrolling",
                inner.measuredHeight <= maxUsableHeightPx,
            )
        }

        controller.pause().stop().destroy()
    }
}
