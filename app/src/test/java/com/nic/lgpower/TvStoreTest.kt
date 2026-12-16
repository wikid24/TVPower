package com.nic.lgpower

import org.junit.Assert.assertEquals
import org.junit.Test

class TvStoreTest {

    @Test
    fun reorderList_reordersByIdsAndPreservesUnlistedItems() {
        val lg = TvStore.Tv("1", "LG TV", "192.168.1.10", "", "", type = TvStore.TYPE_WEBOS)
        val shield = TvStore.Tv("2", "Shield", "192.168.1.20", "", "", type = TvStore.TYPE_SHIELD)
        val samsung = TvStore.Tv("3", "Samsung", "192.168.1.30", "", "", type = TvStore.TYPE_SAMSUNG)
        val pc = TvStore.Tv("4", "PC", "192.168.1.40", "", "", type = TvStore.TYPE_WIFI_PC)

        val reordered = TvStore.reorderList(listOf(lg, shield, samsung, pc), listOf("4", "2", "1", "3"))
        assertEquals(listOf("4", "2", "1", "3"), reordered.map { it.id })

        // Partial list, duplicates, and unknown IDs are handled safely without dropping any device
        val partial = TvStore.reorderList(listOf(lg, shield, samsung, pc), listOf("3", "unknown", "3", "1"))
        assertEquals(listOf("3", "1", "2", "4"), partial.map { it.id })
    }
}
