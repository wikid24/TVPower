package com.nic.lgpower.devices.common

import android.content.Context
import android.content.SharedPreferences
import androidx.test.core.app.ApplicationProvider
import com.nic.lgpower.core.AppPrefs
import com.nic.lgpower.core.TvStore
import com.nic.lgpower.devices.pc.PcModePrefs
import com.nic.lgpower.devices.pc.PcShortcutStore
import com.nic.lgpower.quickaccess.QuickAccessPrefs
import com.nic.lgpower.quickaccess.QuickActionExecutor
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TvHdmiLinkTest {

    private lateinit var ctx: Context
    private lateinit var prefs: SharedPreferences
    private var fakeClockMs = 1_000_000L

    private val lgTv = TvStore.Tv(id = "lg-1", name = "Living Room LG", ip = "192.168.1.10", mac = "", clientKey = "", type = TvStore.TYPE_WEBOS)
    private val sonyTv = TvStore.Tv(id = "sony-1", name = "Bedroom Sony", ip = "192.168.1.11", mac = "", clientKey = "", type = TvStore.TYPE_SONY)
    private val shield = TvStore.Tv(id = "shield-1", name = "NVIDIA Shield", ip = "192.168.1.20", mac = "", clientKey = "", type = TvStore.TYPE_SHIELD)
    private val fireTv = TvStore.Tv(id = "fire-1", name = "Fire TV", ip = "192.168.1.21", mac = "", clientKey = "", type = TvStore.TYPE_FIRE_TV)
    private val kodi = TvStore.Tv(id = "kodi-1", name = "Kodi", ip = "192.168.1.22", mac = "", clientKey = "", type = TvStore.TYPE_KODI)
    private val plex = TvStore.Tv(id = "plex-1", name = "Plex", ip = "192.168.1.23", mac = "", clientKey = "", type = TvStore.TYPE_PLEX)
    private val jellyfin = TvStore.Tv(id = "jf-1", name = "Jellyfin", ip = "192.168.1.24", mac = "", clientKey = "", type = TvStore.TYPE_JELLYFIN)
    private val roku = TvStore.Tv(id = "roku-1", name = "Roku Stick", ip = "192.168.1.25", mac = "", clientKey = "", type = TvStore.TYPE_ROKU)
    private val wifiPc = TvStore.Tv(id = "pc-1", name = "Gaming PC", ip = "192.168.1.30", mac = "AA:BB:CC:DD:EE:01", clientKey = "tok", type = TvStore.TYPE_WIFI_PC)
    private val btPc = TvStore.Tv(id = "bt-1", name = "HTPC", ip = "AA:BB:CC:DD:EE:FF", mac = "", clientKey = "", type = TvStore.TYPE_BT_PC)
    private val lights = TvStore.Tv(id = "lights-1", name = "Smart Lights", ip = "", mac = "", clientKey = "", type = TvStore.TYPE_SMART_HOME)

    @Before
    fun setUp() {
        ctx = ApplicationProvider.getApplicationContext()
        prefs = AppPrefs.get(ctx)
        prefs.edit().clear().commit()
        fakeClockMs = 1_000_000L
        TvHdmiLink.clockMsProvider = { fakeClockMs }
        TvHdmiLink.switchExecutorForTest = null
        TvHdmiLink.resetAutoSwitchTracker()
    }

    @After
    fun tearDown() {
        TvHdmiLink.switchExecutorForTest = null
        TvHdmiLink.clockMsProvider = { System.currentTimeMillis() }
        TvHdmiLink.resetAutoSwitchTracker()
    }

    private fun saveDevices(vararg devices: TvStore.Tv) {
        for (d in devices) {
            TvStore.upsertEntry(prefs, d)
        }
    }

    @Test
    fun supportsTvHdmiLink_allowsPcsStreamingBoxesAndRokuWithOtherTv_excludesPureTvsAndLights() {
        saveDevices(lgTv, sonyTv, shield, fireTv, kodi, plex, jellyfin, roku, wifiPc, btPc, lights)

        assertTrue(TvHdmiLink.supportsTvHdmiLink(wifiPc, prefs))
        assertTrue(TvHdmiLink.supportsTvHdmiLink(btPc, prefs))
        assertTrue(TvHdmiLink.supportsTvHdmiLink(shield, prefs))
        assertTrue(TvHdmiLink.supportsTvHdmiLink(fireTv, prefs))
        assertTrue(TvHdmiLink.supportsTvHdmiLink(kodi, prefs))
        assertTrue(TvHdmiLink.supportsTvHdmiLink(plex, prefs))
        assertTrue(TvHdmiLink.supportsTvHdmiLink(jellyfin, prefs))
        assertTrue(TvHdmiLink.supportsTvHdmiLink(roku, prefs))

        assertFalse(TvHdmiLink.supportsTvHdmiLink(lgTv, prefs))
        assertFalse(TvHdmiLink.supportsTvHdmiLink(sonyTv, prefs))
        assertFalse(TvHdmiLink.supportsTvHdmiLink(lights, prefs))

        // Standalone Roku TV with no other linkable TV should not show TV HDMI Link
        prefs.edit().clear().commit()
        saveDevices(roku)
        assertFalse(TvHdmiLink.supportsTvHdmiLink(roku, prefs))
    }

    @Test
    fun linkableTvs_excludesSelfId() {
        saveDevices(lgTv, sonyTv, roku, shield)
        val targetsForRoku = TvHdmiLink.linkableTvs(prefs, excludeDeviceId = roku.id).map { it.id }
        assertEquals(listOf(lgTv.id, sonyTv.id), targetsForRoku)
    }

    @Test
    fun maybeTriggerAutoSwitch_dedupsWithinSession_resetsOnOtherDevice_andRechecksAfterHeadlessCooldown() {
        saveDevices(lgTv, shield, wifiPc)
        TvHdmiLink.setLinkedTvId(prefs, shield.id, lgTv.id)
        TvHdmiLink.setLinkedHdmiInput(prefs, shield.id, "HDMI_2")
        TvHdmiLink.setAutoSwitchHdmi(prefs, shield.id, true)

        val triggered = mutableListOf<String>()
        TvHdmiLink.switchExecutorForTest = { _, _, sourceId, onDone ->
            triggered.add(sourceId)
            onDone(true, true, "Switched")
        }

        // First trigger on Shield (non-TV device) fires immediately
        assertTrue(TvHdmiLink.maybeTriggerAutoSwitch(ctx, prefs, shield.id, fromHeadless = true))
        assertEquals(listOf(shield.id), triggered)

        // Rapid second widget tap within cooldown is deduped
        fakeClockMs += 5_000L
        assertFalse(TvHdmiLink.maybeTriggerAutoSwitch(ctx, prefs, shield.id, fromHeadless = true))
        assertEquals(1, triggered.size)

        // After 30s headless cooldown, widget tap re-verifies and switches
        fakeClockMs += TvHdmiLink.HEADLESS_RECHECK_MS
        assertTrue(TvHdmiLink.maybeTriggerAutoSwitch(ctx, prefs, shield.id, fromHeadless = true))
        assertEquals(2, triggered.size)

        // Interacting with the LG TV clears the tracker so returning to Shield switches immediately
        assertFalse(TvHdmiLink.maybeTriggerAutoSwitch(ctx, prefs, lgTv.id, fromHeadless = true))
        fakeClockMs += 1_000L
        assertTrue(TvHdmiLink.maybeTriggerAutoSwitch(ctx, prefs, shield.id, fromHeadless = false))
        assertEquals(3, triggered.size)
    }

    @Test
    fun maybeTriggerAutoSwitch_failedSwitchAllowsImmediateRetry() {
        saveDevices(lgTv, wifiPc)
        TvHdmiLink.setLinkedTvId(prefs, wifiPc.id, lgTv.id)
        TvHdmiLink.setAutoSwitchHdmi(prefs, wifiPc.id, true)

        var attempts = 0
        TvHdmiLink.switchExecutorForTest = { _, _, _, onDone ->
            attempts++
            onDone(attempts >= 2, attempts >= 2, if (attempts >= 2) "OK" else "Offline")
        }

        assertTrue(TvHdmiLink.maybeTriggerAutoSwitch(ctx, prefs, wifiPc.id, fromHeadless = false))
        assertEquals(1, attempts)
        // Because attempt 1 failed, tracker reset so next input retries immediately
        assertTrue(TvHdmiLink.maybeTriggerAutoSwitch(ctx, prefs, wifiPc.id, fromHeadless = false))
        assertEquals(2, attempts)
        // Once succeeded, immediate follow-up input is deduped
        assertFalse(TvHdmiLink.maybeTriggerAutoSwitch(ctx, prefs, wifiPc.id, fromHeadless = false))
        assertEquals(2, attempts)
    }

    @Test
    fun widgetPcShortcut_triggersAutoSwitchForNormalShortcuts_skipsPowerDownActions() {
        saveDevices(lgTv, wifiPc)
        TvHdmiLink.setLinkedTvId(prefs, wifiPc.id, lgTv.id)
        TvHdmiLink.setAutoSwitchHdmi(prefs, wifiPc.id, true)

        val triggered = mutableListOf<String>()
        TvHdmiLink.switchExecutorForTest = { _, _, sourceId, onDone ->
            triggered.add(sourceId)
            onDone(true, true, "Switched")
        }

        // Power-down shortcuts (Sleep / Shutdown / Lock / Screen Off) should NOT switch TV to PC HDMI
        QuickActionExecutor.executePcShortcut(ctx, prefs, wifiPc.id, PcShortcutStore.SystemAction.SLEEP.spec)
        QuickActionExecutor.executePcShortcut(ctx, prefs, wifiPc.id, PcShortcutStore.SystemAction.SHUTDOWN.spec)
        QuickActionExecutor.executePcShortcut(ctx, prefs, wifiPc.id, PcShortcutStore.SystemAction.LOCK.spec)
        QuickActionExecutor.executePcShortcut(ctx, prefs, wifiPc.id, PcShortcutStore.SystemAction.MONITOR_OFF.spec)
        assertTrue("Power-down actions must not trigger auto-HDMI", triggered.isEmpty())

        // Wake-on-LAN widget shortcut SHOULD trigger auto-HDMI
        QuickActionExecutor.executePcShortcut(ctx, prefs, wifiPc.id, PcShortcutStore.SystemAction.WAKE_ON_LAN.spec)
        assertEquals(listOf(wifiPc.id), triggered)
    }

    @Test
    fun widgetActionForNonTvDevice_triggersAutoSwitchHdmi() {
        saveDevices(lgTv, kodi)
        TvHdmiLink.setLinkedTvId(prefs, kodi.id, lgTv.id)
        TvHdmiLink.setLinkedHdmiInput(prefs, kodi.id, "HDMI_3")
        TvHdmiLink.setAutoSwitchHdmi(prefs, kodi.id, true)

        val triggered = mutableListOf<String>()
        TvHdmiLink.switchExecutorForTest = { _, _, sourceId, onDone ->
            triggered.add(sourceId)
            onDone(true, true, "Switched")
        }

        QuickActionExecutor.executeActionForTarget(
            ctx,
            prefs,
            kodi,
            QuickAccessPrefs.MiniAction.PLAY_PAUSE,
            deadlineMs = System.currentTimeMillis() + 50L,
        )
        assertEquals(listOf(kodi.id), triggered)
    }

    @Test
    fun removeForDevice_clearsTvHdmiLinkAndPcModePrefs() {
        TvHdmiLink.setLinkedTvId(prefs, wifiPc.id, lgTv.id)
        TvHdmiLink.setLinkedHdmiInput(prefs, wifiPc.id, "HDMI_4")
        TvHdmiLink.setAutoSwitchHdmi(prefs, wifiPc.id, true)
        PcModePrefs.setCouchMode(prefs, wifiPc.id, true)

        TvHdmiLink.removeForDevice(prefs, wifiPc.id)
        PcModePrefs.removeForDevice(prefs, wifiPc.id)

        assertNull(TvHdmiLink.getLinkedTvId(prefs, wifiPc.id))
        assertEquals("HDMI_1", TvHdmiLink.getLinkedHdmiInput(prefs, wifiPc.id))
        assertFalse(TvHdmiLink.isAutoSwitchHdmi(prefs, wifiPc.id))
        assertFalse(PcModePrefs.isCouchMode(prefs, wifiPc.id))
    }
}
