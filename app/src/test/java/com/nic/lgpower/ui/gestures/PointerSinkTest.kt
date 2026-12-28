package com.nic.lgpower.ui.gestures

import com.nic.lgpower.core.TvStore
import org.junit.Assert.assertEquals
import org.junit.Test

class PointerSinkTest {

    @Test
    fun `baseGainForType returns consistent calibrated cursor gains per pointer ecosystem`() {
        assertEquals(PointerSinks.GAIN_LG_WEBOS, PointerSinks.baseGainForType(TvStore.TYPE_WEBOS), 0.001f)
        assertEquals(PointerSinks.GAIN_SHIELD, PointerSinks.baseGainForType(TvStore.TYPE_SHIELD), 0.001f)
        assertEquals(PointerSinks.GAIN_PC, PointerSinks.baseGainForType(TvStore.TYPE_WIFI_PC), 0.001f)
        assertEquals(PointerSinks.GAIN_PC, PointerSinks.baseGainForType(TvStore.TYPE_BT_PC), 0.001f)
    }
}
