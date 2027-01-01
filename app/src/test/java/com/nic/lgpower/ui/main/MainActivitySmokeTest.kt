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
import com.nic.lgpower.ui.main.pc.isPcSharingActionDimmed
import com.nic.lgpower.ui.views.showExtraButtonsSheet
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
            devices.firstOrNull { it.type == TvStore.TYPE_APPLE_TV },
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

    @Test
    fun skippedFirstRunSetup_opensEmptyStateWithoutRedirect_andCanEnterDemoMode() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val prefs = AppPrefs.get(ctx)
        prefs.edit().clear().putBoolean(MainActivity.PREF_SKIPPED_SETUP, true).commit()

        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        ShadowLooper.idleMainLooper()

        assertTrue("Activity should stay open in zero-device preview mode", !activity.isFinishing)
        assertEquals(View.VISIBLE, activity.findViewById<View>(R.id.empty_device_body).visibility)
        assertEquals(View.GONE, activity.findViewById<View>(R.id.tv_remote_body).visibility)
        assertEquals(
            activity.getString(R.string.main_no_device_title),
            activity.findViewById<TextView>(R.id.tv_main_title).text.toString(),
        )

        // Switching into Demo Mode from the empty state transitions cleanly to a live demo remote
        DemoMode.setEnabled(prefs, true)
        activity.switchActiveDeviceInPlace(null)
        ShadowLooper.idleMainLooper()

        assertEquals(View.GONE, activity.findViewById<View>(R.id.empty_device_body).visibility)
        assertEquals(View.VISIBLE, activity.findViewById<View>(R.id.tv_remote_body).visibility)

        controller.pause().stop().destroy()
    }

    @Test
    fun zeroDevicePreview_doesNotInterceptHardwareVolumeKeys() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val prefs = AppPrefs.get(ctx)
        prefs.edit().clear().putBoolean(MainActivity.PREF_SKIPPED_SETUP, true).commit()

        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        ShadowLooper.idleMainLooper()

        val volUp = android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_VOLUME_UP)
        val volDown = android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_VOLUME_DOWN)
        org.junit.Assert.assertFalse("Zero-device mode must not hijack Volume Up", activity.onKeyDown(volUp.keyCode, volUp))
        org.junit.Assert.assertFalse("Zero-device mode must not hijack Volume Down", activity.onKeyDown(volDown.keyCode, volDown))

        controller.pause().stop().destroy()
    }

    @Test
    @Config(sdk = [26])
    fun api26MinSdk_launchesMainSettingsSetupAndIconRendererCleanly() {
        val mainCtrl = Robolectric.buildActivity(MainActivity::class.java).setup()
        ShadowLooper.idleMainLooper()
        mainCtrl.pause().stop().destroy()

        val settingsCtrl = Robolectric.buildActivity(com.nic.lgpower.ui.settings.SettingsActivity::class.java).setup()
        ShadowLooper.idleMainLooper()
        settingsCtrl.pause().stop().destroy()

        val setupCtrl = Robolectric.buildActivity(com.nic.lgpower.ui.setup.SetupActivity::class.java).setup()
        ShadowLooper.idleMainLooper()
        setupCtrl.pause().stop().destroy()

        // Exercise IconRenderer wide banner fitting, zero-size clamp, and recycled bitmap guard on API 26
        val wideBanner = android.graphics.Bitmap.createBitmap(320, 180, android.graphics.Bitmap.Config.ARGB_8888)
        wideBanner.eraseColor(android.graphics.Color.rgb(20, 40, 80))
        val circle = com.nic.lgpower.ui.theme.IconRenderer.toCircle(wideBanner, maxSizePx = 144)
        assertEquals(144, circle.width)
        assertEquals(144, circle.height)

        val letter = com.nic.lgpower.ui.theme.IconRenderer.makeLetterCircle("Shield", android.graphics.Color.BLUE, 0)
        assertEquals(1, letter.width)

        wideBanner.recycle()
        assertEquals(wideBanner, com.nic.lgpower.ui.theme.IconRenderer.toCircle(wideBanner))
    }

    @Test
    fun showChannelButtonsPref_hidesAndShowsRightChannelPillPerDevice() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        ShadowLooper.idleMainLooper()

        val devices = TvStore.list(activity.appPrefs)
        val samsung = devices.first { TvStore.isSamsung(it) }
        val roku = devices.first { TvStore.isRoku(it) }
        val lg = devices.first { TvStore.isLgTv(it) }
        val shield = devices.first { TvStore.isShield(it) }
        val appleTv = devices.first { TvStore.isAppleTv(it) }

        // TVs default to channel pill visible, hide when toggled off
        activity.switchActiveDeviceInPlace(samsung.id)
        ShadowLooper.idleMainLooper()
        assertEquals(View.VISIBLE, activity.findViewById<View>(R.id.brightness_pill).visibility)

        TvStore.setDevBoolFor(activity.appPrefs, samsung.id, com.nic.lgpower.core.RemotePrefs.PREF_SHOW_CHANNEL_BUTTONS, false)
        activity.applyVolumeVisibility()
        assertEquals(View.INVISIBLE, activity.findViewById<View>(R.id.brightness_pill).visibility)

        // Roku stays visible independently
        activity.switchActiveDeviceInPlace(roku.id)
        ShadowLooper.idleMainLooper()
        assertEquals(View.VISIBLE, activity.findViewById<View>(R.id.brightness_pill).visibility)

        // Streaming boxes (Shield, Apple TV) default to hidden, and show when opted in
        activity.switchActiveDeviceInPlace(shield.id)
        ShadowLooper.idleMainLooper()
        assertEquals(View.INVISIBLE, activity.findViewById<View>(R.id.brightness_pill).visibility)
        TvStore.setDevBoolFor(activity.appPrefs, shield.id, com.nic.lgpower.core.RemotePrefs.PREF_SHOW_CHANNEL_BUTTONS, true)
        activity.applyVolumeVisibility()
        assertEquals(View.VISIBLE, activity.findViewById<View>(R.id.brightness_pill).visibility)

        activity.switchActiveDeviceInPlace(appleTv.id)
        ShadowLooper.idleMainLooper()
        assertEquals(View.INVISIBLE, activity.findViewById<View>(R.id.brightness_pill).visibility)
        TvStore.setDevBoolFor(activity.appPrefs, appleTv.id, com.nic.lgpower.core.RemotePrefs.PREF_SHOW_CHANNEL_BUTTONS, true)
        activity.applyVolumeVisibility()
        assertEquals(View.VISIBLE, activity.findViewById<View>(R.id.brightness_pill).visibility)

        // LG in Channel mode also respects PREF_SHOW_CHANNEL_BUTTONS
        com.nic.lgpower.core.RightPill.set(activity.appPrefs, com.nic.lgpower.core.RightPill.CHANNEL, lg.id)
        TvStore.setDevBoolFor(activity.appPrefs, lg.id, com.nic.lgpower.core.RemotePrefs.PREF_SHOW_CHANNEL_BUTTONS, false)
        activity.switchActiveDeviceInPlace(lg.id)
        ShadowLooper.idleMainLooper()
        assertEquals(View.INVISIBLE, activity.findViewById<View>(R.id.brightness_pill).visibility)

        TvStore.setDevBoolFor(activity.appPrefs, lg.id, com.nic.lgpower.core.RemotePrefs.PREF_SHOW_CHANNEL_BUTTONS, true)
        activity.applyVolumeVisibility()
        assertEquals(View.VISIBLE, activity.findViewById<View>(R.id.brightness_pill).visibility)

        controller.pause().stop().destroy()
    }

    @Test
    fun wifiPcHostOs_adaptsModifierLabelsAndGamepadModePillForMacOsVsWindows() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val prefs = AppPrefs.get(ctx)
        DemoMode.setEnabled(prefs, false)
        prefs.edit().clear().commit()
        TvStore.writeLiveCredentials(prefs, ip = "192.168.1.50", mac = "", clientKey = "tok-mac", type = TvStore.TYPE_WIFI_PC)
        val macDev = TvStore.addFromLive(prefs, "MacBook Pro", "", TvStore.TYPE_WIFI_PC, id = "mac-1")
        TvStore.writeLiveCredentials(prefs, ip = "192.168.1.51", mac = "", clientKey = "tok-win", type = TvStore.TYPE_WIFI_PC)
        val winDev = TvStore.addFromLive(prefs, "Gaming PC", "", TvStore.TYPE_WIFI_PC, id = "win-1")
        com.nic.lgpower.devices.pc.PcModePrefs.setHostOs(prefs, macDev.id, com.nic.lgpower.devices.pc.PcModePrefs.HostOs.MACOS)
        com.nic.lgpower.devices.pc.PcModePrefs.setHostOs(prefs, winDev.id, com.nic.lgpower.devices.pc.PcModePrefs.HostOs.WINDOWS)
        TvStore.switchTo(prefs, macDev.id)

        // MainActivity renders Opt / Cmd on macOS and Alt / Win on Windows
        val mainCtrl = Robolectric.buildActivity(MainActivity::class.java).setup()
        val main = mainCtrl.get()
        ShadowLooper.idleMainLooper()
        assertEquals("Opt", main.findViewById<TextView>(R.id.btn_pc_mod_alt).text.toString())
        assertEquals("Cmd", main.findViewById<TextView>(R.id.btn_pc_mod_win).text.toString())

        main.switchActiveDeviceInPlace(winDev.id)
        ShadowLooper.idleMainLooper()
        assertEquals("Alt", main.findViewById<TextView>(R.id.btn_pc_mod_alt).text.toString())
        assertEquals("Win", main.findViewById<TextView>(R.id.btn_pc_mod_win).text.toString())
        mainCtrl.pause().stop().destroy()

        // Helper to collect all TextViews in an activity decor view
        fun findTextView(root: View, predicate: (TextView) -> Boolean): TextView? {
            if (root is TextView && predicate(root)) return root
            if (root is android.view.ViewGroup) {
                for (i in 0 until root.childCount) {
                    findTextView(root.getChildAt(i), predicate)?.let { return it }
                }
            }
            return null
        }

        // Save XBOX_360 mode globally — macOS GamepadActivity must still hide the Xbox 360 toggle and stay in KB+Mouse
        com.nic.lgpower.devices.pc.GamepadPrefs.setMode(prefs, com.nic.lgpower.devices.pc.GamepadControlMode.XBOX_360)
        val macGamepadIntent = android.content.Intent(ctx, com.nic.lgpower.ui.pc.GamepadActivity::class.java).apply {
            putExtra(com.nic.lgpower.ui.pc.GamepadActivity.EXTRA_DEVICE_ID, macDev.id)
            putExtra(com.nic.lgpower.ui.pc.GamepadActivity.EXTRA_DEVICE_NAME, macDev.name)
        }
        val macGpCtrl = Robolectric.buildActivity(com.nic.lgpower.ui.pc.GamepadActivity::class.java, macGamepadIntent).setup()
        ShadowLooper.idleMainLooper()
        val macModePill = findTextView(macGpCtrl.get().window.decorView) {
            it.text.toString() == ctx.getString(R.string.pc_gamepad_mode_kbm) ||
                it.text.toString() == ctx.getString(R.string.pc_gamepad_mode_xbox)
        }
        assertNotNull(macModePill)
        assertEquals(View.GONE, macModePill!!.visibility)
        val macMapBtn = findTextView(macGpCtrl.get().window.decorView) {
            it.text.toString() == ctx.getString(R.string.pc_gamepad_remap_button)
        }
        assertNotNull(macMapBtn)
        assertEquals(View.VISIBLE, macMapBtn!!.visibility)
        macGpCtrl.pause().stop().destroy()

        // Windows GamepadActivity keeps the mode toggle visible
        val winGamepadIntent = android.content.Intent(ctx, com.nic.lgpower.ui.pc.GamepadActivity::class.java).apply {
            putExtra(com.nic.lgpower.ui.pc.GamepadActivity.EXTRA_DEVICE_ID, winDev.id)
            putExtra(com.nic.lgpower.ui.pc.GamepadActivity.EXTRA_DEVICE_NAME, winDev.name)
        }
        val winGpCtrl = Robolectric.buildActivity(com.nic.lgpower.ui.pc.GamepadActivity::class.java, winGamepadIntent).setup()
        ShadowLooper.idleMainLooper()
        val winModePill = findTextView(winGpCtrl.get().window.decorView) {
            it.text.toString() == ctx.getString(R.string.pc_gamepad_mode_kbm) ||
                it.text.toString() == ctx.getString(R.string.pc_gamepad_mode_xbox)
        }
        assertNotNull(winModePill)
        assertEquals(View.VISIBLE, winModePill!!.visibility)
        winGpCtrl.pause().stop().destroy()
    }

    @Test
    fun pcTransferBanner_staysVisibleAcrossDeviceSwitches_andShowsRetryOnFailure() {
        com.nic.lgpower.devices.pc.PcFileTransferManager.resetForTest()
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        ShadowLooper.idleMainLooper()

        val devices = TvStore.list(activity.appPrefs)
        val lg = devices.first { TvStore.isLgTv(it) }

        // Start a simulated active transfer batch
        com.nic.lgpower.devices.pc.PcFileTransferManager.enqueueItems(
            deviceId = "pc-demo",
            deviceName = "Gaming PC",
            ip = "192.168.1.99",
            mac = "",
            token = "tok",
            newItems = listOf(
                com.nic.lgpower.devices.pc.PcFileTransferManager.FileItem(
                    id = "f1",
                    uriString = "content://f1",
                    displayName = "clip.mp4",
                    sizeBytes = 10_000_000L,
                    status = com.nic.lgpower.devices.pc.PcFileTransferManager.FileStatus.SENDING,
                    bytesSent = 4_000_000L,
                ),
            ),
        )
        ShadowLooper.idleMainLooper()
        val root = activity.findViewById<android.widget.FrameLayout>(R.id.main_root)
        val banner = root.findViewWithTag<View>("pc_transfer_banner")
        assertNotNull("Transfer banner should be attached while uploading", banner)
        assertEquals(View.VISIBLE, banner.visibility)

        // Switching to LG TV must keep the transfer progress banner visible
        activity.switchActiveDeviceInPlace(lg.id)
        ShadowLooper.idleMainLooper()
        assertEquals(View.VISIBLE, root.findViewWithTag<View>("pc_transfer_banner").visibility)

        // Simulating Wi-Fi drop keeps error banner visible with retry state until dismissed
        com.nic.lgpower.devices.pc.PcFileTransferManager.updateState { cur ->
            cur.copy(
                running = false,
                fatalError = "Wi-Fi connection lost",
                fatalRetryable = true,
                items = cur.items.map {
                    it.copy(
                        status = com.nic.lgpower.devices.pc.PcFileTransferManager.FileStatus.FAILED,
                        errorMessage = "Wi-Fi connection lost",
                        retryable = true,
                    )
                },
            )
        }
        ShadowLooper.idleMainLooper()
        assertEquals(View.VISIBLE, root.findViewWithTag<View>("pc_transfer_banner").visibility)

        com.nic.lgpower.devices.pc.PcFileTransferManager.dismiss()
        ShadowLooper.idleMainLooper()
        assertEquals(View.GONE, root.findViewWithTag<View>("pc_transfer_banner").visibility)

        controller.pause().stop().destroy()
        com.nic.lgpower.devices.pc.PcFileTransferManager.resetForTest()
    }

    @Test
    fun pcTransferBanner_reattachesAfterPauseResume_reusesViews_andDimsOnBtPc() {
        com.nic.lgpower.devices.pc.PcFileTransferManager.resetForTest()
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        ShadowLooper.idleMainLooper()

        // Simulate launching the system file picker (onPause -> onResume) and then starting an upload
        controller.pause()
        controller.resume()
        ShadowLooper.idleMainLooper()

        com.nic.lgpower.devices.pc.PcFileTransferManager.enqueueItems(
            deviceId = "pc-demo",
            deviceName = "Gaming PC",
            ip = "192.168.1.99",
            mac = "",
            token = "tok",
            newItems = listOf(
                com.nic.lgpower.devices.pc.PcFileTransferManager.FileItem(
                    id = "f1",
                    uriString = "content://f1",
                    displayName = "movie.mkv",
                    sizeBytes = 10_000_000L,
                    status = com.nic.lgpower.devices.pc.PcFileTransferManager.FileStatus.SENDING,
                    bytesSent = 2_000_000L,
                ),
            ),
        )
        ShadowLooper.idleMainLooper()

        val inner = activity.findViewById<LinearLayout>(R.id.main_scroll_inner)
        val banner = inner.findViewWithTag<LinearLayout>("pc_transfer_banner")
        assertNotNull("Banner observer must stay attached after onPause -> onResume", banner)
        assertEquals(View.VISIBLE, banner.visibility)
        val bannerIdx = inner.indexOfChild(banner)
        val tvBodyIdx = inner.indexOfChild(activity.findViewById(R.id.tv_remote_body))
        assertTrue("Banner should be docked in-flow above remote body (never floating over controls)", bannerIdx in 1 until tvBodyIdx)

        // Child view stability across progress ticks (prevents dropped Cancel taps)
        val firstChildBefore = banner.getChildAt(0)
        com.nic.lgpower.devices.pc.PcFileTransferManager.updateState { cur ->
            cur.copy(items = cur.items.map { it.copy(bytesSent = 6_000_000L) })
        }
        ShadowLooper.idleMainLooper()
        assertTrue(
            "Progress ticks should update views in-place instead of calling removeAllViews()",
            banner.getChildAt(0) === firstChildBefore,
        )

        // Verify Demo BT PC dims Share & Send Files while Demo Wi-Fi PC keeps them undimmed
        val devices = TvStore.list(activity.appPrefs)
        val btPc = devices.firstOrNull { it.type == TvStore.TYPE_BT_PC }
        val wifiPcDev = devices.firstOrNull { it.type == TvStore.TYPE_WIFI_PC }
        if (btPc != null) {
            activity.switchActiveDeviceInPlace(btPc.id)
            ShadowLooper.idleMainLooper()
            assertTrue(activity.isPcSharingActionDimmed(com.nic.lgpower.devices.pc.PcShortcutStore.SystemAction.SHARE.spec))
            assertTrue(activity.isPcSharingActionDimmed(com.nic.lgpower.devices.pc.PcShortcutStore.SystemAction.SEND_FILES.spec))
        }
        if (wifiPcDev != null) {
            activity.switchActiveDeviceInPlace(wifiPcDev.id)
            ShadowLooper.idleMainLooper()
            assertFalse(activity.isPcSharingActionDimmed(com.nic.lgpower.devices.pc.PcShortcutStore.SystemAction.SHARE.spec))
            assertFalse(activity.isPcSharingActionDimmed(com.nic.lgpower.devices.pc.PcShortcutStore.SystemAction.SEND_FILES.spec))
        }

        controller.pause().stop().destroy()
        com.nic.lgpower.devices.pc.PcFileTransferManager.resetForTest()
    }

    @Test
    fun switchingRemotes_dismissesImeFocusAndPreventsFocusBounceBack() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        ShadowLooper.idleMainLooper()

        val devices = TvStore.list(activity.appPrefs)
        val wifiPc = devices.first { it.type == TvStore.TYPE_WIFI_PC }
        val btPc = devices.first { it.type == TvStore.TYPE_BT_PC }
        val lg = devices.first { TvStore.isLgTv(it) }

        // 1. Switching from TV to PC remote must NOT auto-focus pc_keyboard_input
        activity.switchActiveDeviceInPlace(wifiPc.id)
        ShadowLooper.idleMainLooper()
        val pcInput = activity.findViewById<android.widget.EditText>(R.id.pc_keyboard_input)
        assertNotNull(pcInput)
        assertFalse("pc_keyboard_input must not auto-focus on switch to PC", pcInput.hasFocus())
        assertFalse("pcInputFocused must stay false on switch to PC", activity.pcInputFocused)

        // 2. Focus pc_keyboard_input, then tap the title picker — focus must clear immediately (no bounce-back)
        assertTrue(pcInput.requestFocus())
        assertTrue(pcInput.hasFocus())
        assertTrue(activity.pcInputFocused)
        activity.findViewById<View>(R.id.tv_main_title).performClick()
        ShadowLooper.idleMainLooper()
        assertFalse("Opening device picker must clear focus from pc_keyboard_input", pcInput.hasFocus())
        assertFalse("Opening device picker must clear pcInputFocused", activity.pcInputFocused)
        ShadowDialog.getLatestDialog()?.dismiss()
        ShadowLooper.idleMainLooper()

        // 3. Re-focus pc_keyboard_input and switch PC -> PC — focus must NOT bounce back to pc_keyboard_input
        assertTrue(pcInput.requestFocus())
        assertTrue(pcInput.hasFocus())
        activity.switchActiveDeviceInPlace(btPc.id)
        ShadowLooper.idleMainLooper()
        assertFalse("PC -> PC switch must clear focus from pc_keyboard_input without bounce-back", pcInput.hasFocus())
        assertFalse("PC -> PC switch must clear pcInputFocused", activity.pcInputFocused)

        // 4. Re-focus pc_keyboard_input and switch PC -> TV — focus must clear and stay cleared
        assertTrue(pcInput.requestFocus())
        assertTrue(pcInput.hasFocus())
        activity.switchActiveDeviceInPlace(lg.id)
        ShadowLooper.idleMainLooper()
        assertFalse("PC -> TV switch must clear focus from pc_keyboard_input", pcInput.hasFocus())
        assertFalse("PC -> TV switch must clear pcInputFocused", activity.pcInputFocused)

        controller.pause().stop().destroy()
    }
}
