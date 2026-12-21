package com.nic.lgpower.devices

import com.nic.lgpower.core.CommandResult
import com.nic.lgpower.core.DeviceApp
import com.nic.lgpower.core.DeviceCapabilities
import com.nic.lgpower.core.DeviceInputSource
import com.nic.lgpower.core.TvStore
import com.nic.lgpower.core.toCommandResult
import com.nic.lgpower.core.toWebOsResult
import com.nic.lgpower.devices.androidtv.AndroidTvDriver
import com.nic.lgpower.devices.firetv.FireTvDriver
import com.nic.lgpower.devices.jellyfin.JellyfinDriver
import com.nic.lgpower.devices.kodi.KodiDriver
import com.nic.lgpower.devices.pc.BluetoothPcDriver
import com.nic.lgpower.devices.pc.WifiPcDriver
import com.nic.lgpower.devices.pc.WifiPcProto
import com.nic.lgpower.devices.plex.PlexDriver
import com.nic.lgpower.devices.roku.RokuDriver
import com.nic.lgpower.devices.samsung.SamsungDriver
import com.nic.lgpower.devices.samsung.SamsungTvClient
import com.nic.lgpower.devices.sony.SonyDriver
import com.nic.lgpower.devices.vizio.VizioDriver
import com.nic.lgpower.devices.webos.WebOsClient
import com.nic.lgpower.devices.webos.WebOsDriver
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class RemoteDriverRegistryTest {

    private fun device(type: String, ip: String = "192.0.2.10", clientKey: String = "") = TvStore.Tv(
        id = "dev-$type",
        name = "Test $type",
        ip = ip,
        mac = "AA:BB:CC:DD:EE:FF",
        clientKey = clientKey,
        type = type,
    )

    @Test
    fun `every controllable device type resolves to its dedicated RemoteDriver`() {
        assertSame(WebOsDriver, RemoteDriverRegistry.forType(TvStore.TYPE_WEBOS))
        assertSame(SamsungDriver, RemoteDriverRegistry.forType(TvStore.TYPE_SAMSUNG))
        assertSame(RokuDriver, RemoteDriverRegistry.forType(TvStore.TYPE_ROKU))
        assertSame(AndroidTvDriver, RemoteDriverRegistry.forType(TvStore.TYPE_SHIELD))
        assertSame(AndroidTvDriver, RemoteDriverRegistry.forType(TvStore.TYPE_ANDROID_TV))
        assertSame(FireTvDriver, RemoteDriverRegistry.forType(TvStore.TYPE_FIRE_TV))
        assertSame(VizioDriver, RemoteDriverRegistry.forType(TvStore.TYPE_VIZIO))
        assertSame(SonyDriver, RemoteDriverRegistry.forType(TvStore.TYPE_SONY))
        assertSame(KodiDriver, RemoteDriverRegistry.forType(TvStore.TYPE_KODI))
        assertSame(PlexDriver, RemoteDriverRegistry.forType(TvStore.TYPE_PLEX))
        assertSame(JellyfinDriver, RemoteDriverRegistry.forType(TvStore.TYPE_JELLYFIN))
        assertSame(WifiPcDriver, RemoteDriverRegistry.forType(TvStore.TYPE_WIFI_PC))
        assertSame(BluetoothPcDriver, RemoteDriverRegistry.forType(TvStore.TYPE_BT_PC))
        assertNull(RemoteDriverRegistry.forType(TvStore.TYPE_SMART_HOME))
    }

    @Test
    fun `forDevice delegates by type and supports all non-smart-home capability entries`() {
        val controllableTypes = listOf(
            TvStore.TYPE_WEBOS,
            TvStore.TYPE_SAMSUNG,
            TvStore.TYPE_ROKU,
            TvStore.TYPE_SHIELD,
            TvStore.TYPE_ANDROID_TV,
            TvStore.TYPE_FIRE_TV,
            TvStore.TYPE_VIZIO,
            TvStore.TYPE_SONY,
            TvStore.TYPE_KODI,
            TvStore.TYPE_PLEX,
            TvStore.TYPE_JELLYFIN,
            TvStore.TYPE_WIFI_PC,
            TvStore.TYPE_BT_PC,
        )
        for (type in controllableTypes) {
            val dev = device(type)
            val driver = RemoteDriverRegistry.forDevice(dev)
            assertTrue("Missing driver for $type", driver != null && type in driver.supportedTypes)
            assertEquals(DeviceCapabilities.forType(type), dev.capabilities)
        }
    }

    @Test
    fun `probePorts returns expected LAN ports per device driver`() {
        assertArrayEquals(intArrayOf(3001), WebOsDriver.probePorts(device(TvStore.TYPE_WEBOS)))
        assertArrayEquals(intArrayOf(8060), RokuDriver.probePorts(device(TvStore.TYPE_ROKU)))
        assertArrayEquals(intArrayOf(6466, 8987), AndroidTvDriver.probePorts(device(TvStore.TYPE_SHIELD)))
        assertArrayEquals(intArrayOf(6466), AndroidTvDriver.probePorts(device(TvStore.TYPE_ANDROID_TV)))
        assertArrayEquals(intArrayOf(5555), FireTvDriver.probePorts(device(TvStore.TYPE_FIRE_TV)))
        assertArrayEquals(intArrayOf(7345, 9000), VizioDriver.probePorts(device(TvStore.TYPE_VIZIO)))
        assertArrayEquals(intArrayOf(80), SonyDriver.probePorts(device(TvStore.TYPE_SONY)))
        assertArrayEquals(intArrayOf(8080), KodiDriver.probePorts(device(TvStore.TYPE_KODI, ip = "192.168.1.50")))
        assertArrayEquals(intArrayOf(8088), KodiDriver.probePorts(device(TvStore.TYPE_KODI, ip = "192.168.1.50:8088")))
        assertArrayEquals(intArrayOf(WifiPcProto.TCP_PORT), WifiPcDriver.probePorts(device(TvStore.TYPE_WIFI_PC)))
        assertArrayEquals(intArrayOf(), BluetoothPcDriver.probePorts(device(TvStore.TYPE_BT_PC, ip = "11:22:33:44:55:66")))
        assertArrayEquals(intArrayOf(8001, 8002), SamsungDriver.probePorts(device(TvStore.TYPE_SAMSUNG, clientKey = "")))
        assertArrayEquals(intArrayOf(8002, 8001), SamsungDriver.probePorts(device(TvStore.TYPE_SAMSUNG, clientKey = "tok")))
    }

    @Test
    fun `Tv semantic address accessors separate LAN hosts from Bluetooth addresses`() {
        val lanTv = device(TvStore.TYPE_ROKU, ip = " 198.51.100.5 ")
        assertEquals("198.51.100.5", lanTv.hostAddress)
        assertEquals("", lanTv.bluetoothAddress)

        val kodiCustomPort = device(TvStore.TYPE_KODI, ip = " 192.168.1.50:8088 ")
        assertEquals("192.168.1.50", kodiCustomPort.hostAddress)
        assertEquals("", kodiCustomPort.bluetoothAddress)

        val btPc = device(TvStore.TYPE_BT_PC, ip = " 11:22:33:44:55:66 ")
        assertEquals("", btPc.hostAddress)
        assertEquals("11:22:33:44:55:66", btPc.bluetoothAddress)

        val lights = device(TvStore.TYPE_SMART_HOME, ip = "")
        assertEquals("", lights.hostAddress)
        assertEquals("", lights.bluetoothAddress)
    }

    @Test
    fun `CommandResult bridges preserve Success, NeedsPairing, and Error fidelity`() {
        assertTrue(CommandResult.Success.isSuccess)
        assertNull(CommandResult.Success.errorMessageOrNull("Living Room TV"))
        assertEquals(CommandResult.Success, WebOsClient.Result.Success.toCommandResult())
        assertEquals(WebOsClient.Result.Success, CommandResult.Success.toWebOsResult())

        assertFalse(CommandResult.NeedsPairing.isSuccess)
        assertEquals("Living Room TV needs pairing — open the app", CommandResult.NeedsPairing.errorMessageOrNull("Living Room TV"))
        assertEquals(CommandResult.NeedsPairing, WebOsClient.Result.NeedsPairing.toCommandResult())
        assertEquals(WebOsClient.Result.NeedsPairing, CommandResult.NeedsPairing.toWebOsResult())

        val err = WebOsClient.Result.Error("Timeout").toCommandResult()
        assertEquals(CommandResult.Error("Timeout"), err)
        assertEquals("Timeout", err.errorMessageOrNull("Living Room TV"))
        assertEquals(WebOsClient.Result.Error("Timeout"), err.toWebOsResult())

        assertEquals(CommandResult.Success, SamsungTvClient.Result.Success.toCommandResult())
        assertEquals(CommandResult.Error("Auth denied"), SamsungTvClient.Result.Error("Auth denied").toCommandResult())
    }

    @Test
    fun `DeviceApp and DeviceInputSource models and shortcut JSON parsing`() {
        val app = DeviceApp(id = "youtube.leanback.v4", title = "YouTube", iconUrl = "https://example.invalid/yt.png")
        val input = DeviceInputSource(id = "HDMI_1", label = "PS5")
        assertEquals("YouTube", app.title)
        assertEquals("HDMI_1", input.id)

        val json = """[
            {"id":"app.one","title":"App One","iconUrl":"https://example.invalid/1.png"},
            {"id":"app.two","title":"App Two","icon":"https://example.invalid/2.png"},
            {"id":"","title":"Blank"}
        ]"""
        val parsed = WebOsDriver.parseShortcutsJson(json)
        assertEquals(2, parsed.size)
        assertEquals("https://example.invalid/1.png", parsed[0].iconUrl)
        assertEquals("https://example.invalid/2.png", parsed[1].iconUrl)
    }
}
