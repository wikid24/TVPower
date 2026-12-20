package com.nic.lgpower.devices.roku

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RokuProtoTest {

    @Test
    fun parseDeviceInfoExtractsTvMetadataAndMac() {
        val xml = """
            <?xml version="1.0" encoding="UTF-8" ?>
            <device-info>
                <udn>29700000-0000-1000-8000-aabbccddeeff</udn>
                <user-device-name>Living Room TCL</user-device-name>
                <model-name>65R635</model-name>
                <wifi-mac>aa:bb:cc:dd:ee:ff</wifi-mac>
                <ethernet-mac>11:22:33:44:55:66</ethernet-mac>
                <is-tv>true</is-tv>
                <power-mode>PowerOn</power-mode>
                <software-version>13.1.4</software-version>
                <software-build>1510</software-build>
                <supports-wake-on-wlan>true</supports-wake-on-wlan>
            </device-info>
        """.trimIndent()
        val info = RokuProto.parseDeviceInfo(xml)!!
        assertEquals("Living Room TCL", info.displayName)
        assertEquals("65R635", info.modelName)
        assertEquals("11:22:33:44:55:66", info.bestMac)
        assertTrue(info.isTv)
        assertTrue(info.isPoweredOn)
        assertTrue(info.supportsWakeOnWlan)
        assertEquals("13.1.4.1510", info.softwareVersion)
    }

    @Test
    fun parseDeviceInfoDetectsStandbyAndRejectsNonRokuXml() {
        val standby = """<device-info><model-name>Roku Ultra</model-name><is-tv>false</is-tv><power-mode>DisplayOff</power-mode></device-info>"""
        val info = RokuProto.parseDeviceInfo(standby)!!
        assertEquals("Roku Ultra", info.displayName)
        assertFalse(info.isTv)
        assertFalse(info.isPoweredOn)
        assertNull(RokuProto.parseDeviceInfo("<html><body>Not a Roku</body></html>"))
    }

    @Test
    fun parseAppsAndActiveAppDecodeXmlEntities() {
        val xml = """
            <apps>
                <app id="12" type="appl" version="5.1">Netflix</app>
                <app id="291097" type="appl">Disney+ &amp; Hulu</app>
                <app id="tvinput.hdmi1" type="tvin">PlayStation &apos;5&apos;</app>
            </apps>
        """.trimIndent()
        val apps = RokuProto.parseApps(xml)
        assertEquals(3, apps.size)
        assertEquals("Netflix", apps[0].title)
        assertEquals("Disney+ & Hulu", apps[1].title)
        assertEquals("tvinput.hdmi1", apps[2].id)
        assertEquals("tvin", apps[2].type)
        assertEquals("PlayStation '5'", apps[2].title)

        val active = """<active-app><app id="tvinput.hdmi2" type="tvin">PC</app></active-app>"""
        assertEquals("tvinput.hdmi2", RokuProto.parseActiveAppId(active))
    }

    @Test
    fun encodeLiteralKeyHandlesAsciiAndPunctuation() {
        assertEquals("Lit_a", RokuProto.encodeLiteralKey('a'))
        assertEquals("Lit_9", RokuProto.encodeLiteralKey('9'))
        assertEquals("Lit_%20", RokuProto.encodeLiteralKey(' '))
        assertEquals("Lit_%2F", RokuProto.encodeLiteralKey('/'))
        assertEquals("Lit_%3F", RokuProto.encodeLiteralKey('?'))
    }

    @Test
    fun parseSsdpLocationHostExtractsRokuIp() {
        val pkt = "HTTP/1.1 200 OK\r\nLOCATION: http://192.168.1.42:8060/\r\nST: roku:ecp\r\n\r\n"
        assertEquals("192.168.1.42", RokuProto.parseSsdpLocationHost(pkt))
        assertNull(RokuProto.parseSsdpLocationHost("HTTP/1.1 200 OK\r\nST: upnp:rootdevice\r\n"))
    }

    @Test
    fun ecpUrlsRejectPathTraversalAndInjection() {
        assertEquals("http://192.168.1.42:8060/keypress/Home", RokuProto.keypressUrl("192.168.1.42", "Home"))
        assertEquals("http://192.168.1.42:8060/keypress/Lit_%20", RokuProto.keypressUrl("192.168.1.42", "Lit_%20"))
        assertEquals("http://192.168.1.42:8060/launch/tvinput.hdmi1", RokuProto.launchUrl("192.168.1.42", "tvinput.hdmi1"))

        assertNull(RokuProto.launchUrl("192.168.1.42", "../../reboot"))
        assertNull(RokuProto.launchUrl("192.168.1.42", "12?param=1"))
        assertNull(RokuProto.keypressUrl("192.168.1.42", "Home\r\nX-Inject: 1"))
        assertNull(RokuProto.iconUrl("192.168.1.42", "12/../../secret"))
        assertNull(RokuProto.launchUrl("192.168.1.42", ""))
    }
}
