package com.nic.lgpower.devices.common

import com.nic.lgpower.core.SettingsBackup
import com.nic.lgpower.core.TvStore
import com.nic.lgpower.testutil.InMemorySharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VolumeTargetLinkTest {

    private fun seedDevices(prefs: InMemorySharedPreferences): List<TvStore.Tv> {
        fun addDev(name: String, ip: String, type: String): TvStore.Tv {
            prefs.edit().putString("tv_ip", ip).putString("tv_mac", "").putString("client_key", "").putString("device_type", type).apply()
            return TvStore.addFromLive(prefs, name, type = type)
        }
        val lg = addDev("LG TV", "192.168.1.10", TvStore.TYPE_WEBOS)
        val shield = addDev("SHIELD", "192.168.1.20", TvStore.TYPE_SHIELD)
        val pc = addDev("Living Room PC", "192.168.1.30", TvStore.TYPE_WIFI_PC)
        val kodi = addDev("Kodi", "192.168.1.40", TvStore.TYPE_KODI)
        val lights = addDev("Lights", "smart:1", TvStore.TYPE_SMART_HOME)
        return listOf(lg, shield, pc, kodi, lights)
    }

    @Test
    fun resolveTarget_defaultsToSourceAndRoutesWhenConfigured() {
        val prefs = InMemorySharedPreferences()
        val (lg, shield, pc, kodi, lights) = seedDevices(prefs)

        assertEquals(shield.id, VolumeTargetLink.resolveTarget(prefs, shield).id)
        assertFalse(VolumeTargetLink.isRedirected(prefs, shield))

        // Route Shield volume to LG TV
        VolumeTargetLink.setTargetId(prefs, shield.id, lg.id)
        assertEquals(lg.id, VolumeTargetLink.resolveTarget(prefs, shield).id)
        assertTrue(VolumeTargetLink.isRedirected(prefs, shield))

        // Route Kodi volume to Living Room PC
        VolumeTargetLink.setTargetId(prefs, kodi.id, pc.id)
        assertEquals(pc.id, VolumeTargetLink.resolveTarget(prefs, kodi).id)

        // Setting target to self clears redirection
        VolumeTargetLink.setTargetId(prefs, shield.id, shield.id)
        assertNull(VolumeTargetLink.getTargetId(prefs, shield.id))
        assertFalse(VolumeTargetLink.isRedirected(prefs, shield))

        // Smart Home cannot be resolved as a volume target
        VolumeTargetLink.setTargetId(prefs, kodi.id, lights.id)
        assertEquals(kodi.id, VolumeTargetLink.resolveTarget(prefs, kodi).id)
    }

    @Test
    fun eligibleTargets_excludesSelfAndSmartHomeAndSortsTvsFirst() {
        val prefs = InMemorySharedPreferences()
        val (lg, shield, pc, kodi, lights) = seedDevices(prefs)

        val targets = VolumeTargetLink.eligibleTargets(prefs, excludeDeviceId = shield.id)
        assertEquals(listOf(lg.id, pc.id, kodi.id), targets.map { it.id })
        assertFalse(targets.any { it.id == lights.id || it.id == shield.id })
    }

    @Test
    fun removeForDevice_clearsOwnPrefAndInboundReferences() {
        val prefs = InMemorySharedPreferences()
        val (lg, shield, pc, kodi, _) = seedDevices(prefs)

        VolumeTargetLink.setTargetId(prefs, shield.id, lg.id)
        VolumeTargetLink.setTargetId(prefs, kodi.id, lg.id)
        VolumeTargetLink.setTargetId(prefs, pc.id, shield.id)

        // Removing LG clears both Shield and Kodi's inbound volume target pointers
        VolumeTargetLink.removeForDevice(prefs, lg.id)
        assertNull(VolumeTargetLink.getTargetId(prefs, shield.id))
        assertNull(VolumeTargetLink.getTargetId(prefs, kodi.id))
        assertEquals(shield.id, VolumeTargetLink.getTargetId(prefs, pc.id))

        assertFalse(
            "volume_target_device_ pref should be included in .tvpower backups",
            SettingsBackup.isExcludedKey("${VolumeTargetLink.PREF_PREFIX}${pc.id}"),
        )
    }
}
