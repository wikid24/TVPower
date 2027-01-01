package com.nic.lgpower.ui.gestures

import com.nic.lgpower.core.SettingsBackup
import com.nic.lgpower.core.TvStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AirMouseEngineTest {

    @Test
    fun deadzone_filtersMicroTremorNoise() {
        val engine = AirMouseEngine(sensitivity = 1.0f)
        engine.updateGravity(0f, 0f, 9.81f) // flat face-up
        assertNull(engine.onGyroSample(0f, 0f, 0f, 1_000_000_000L, 1000L))
        // 0.02 rad/s is below DEADZONE_RAD_S (0.038)
        assertNull(engine.onGyroSample(0.015f, 0.01f, -0.02f, 1_020_000_000L, 1020L))
        assertNull(engine.onGyroSample(-0.01f, 0.005f, 0.02f, 1_040_000_000L, 1040L))
    }

    @Test
    fun yawRight_movesCursorRightAcrossFlatCouchAndUprightHolds() {
        // 1. Flat face-up: turning right is negative Z rotation
        val flat = AirMouseEngine()
        flat.updateGravity(0f, 0f, 9.81f)
        flat.onGyroSample(0f, 0f, 0f, 1_000_000_000L, 1000L)
        val dFlat = flat.onGyroSample(0f, 0f, -0.8f, 1_020_000_000L, 1020L)
        assertNotNull(dFlat)
        assertTrue("Expected dx > 0 when turning right flat, got $dFlat", dFlat!!.first > 0)
        assertEquals(0, dFlat.second)

        // 2. Upright portrait: turning right is negative Y rotation
        val upright = AirMouseEngine()
        upright.updateGravity(0f, 9.81f, 0f)
        upright.onGyroSample(0f, 0f, 0f, 1_000_000_000L, 1000L)
        val dUp = upright.onGyroSample(0f, -0.8f, 0f, 1_020_000_000L, 1020L)
        assertNotNull(dUp)
        assertTrue("Expected dx > 0 when turning right upright, got $dUp", dUp!!.first > 0)
        assertEquals(0, dUp.second)
    }

    @Test
    fun pitchUp_movesCursorUpwardEvenWhenPhoneIsRolled() {
        val engine = AirMouseEngine()
        // Phone held upright and rolled ~30° (gravity has X and Y components)
        engine.updateGravity(-4.9f, 8.5f, 0f)
        engine.onGyroSample(0f, 0f, 0f, 1_000_000_000L, 1000L)
        // Pure pitch up around horizontal right axis should produce dy < 0 and minimal dx drift
        val d = engine.onGyroSample(0.866f, 0.5f, 0f, 1_020_000_000L, 1020L)
        assertNotNull(d)
        assertTrue("Expected dy < 0 when pitching up, got $d", d!!.second < 0)
        assertEquals(0, d.first)
    }

    @Test
    fun clutchPause_andClickStabilization_suppressMotionCleanly() {
        val engine = AirMouseEngine()
        engine.updateGravity(0f, 0f, 9.81f)
        engine.onGyroSample(0f, 0f, 0f, 1_000_000_000L, 1000L)

        // Clutch pause blocks motion
        engine.setPaused(true)
        assertNull(engine.onGyroSample(0f, 0f, -1.5f, 1_020_000_000L, 1020L))
        engine.setPaused(false)

        // Click stabilization blocks jitter for 120ms, then resumes cleanly
        engine.suppressForClick(nowMs = 2000L, durationMs = 120L)
        assertNull(engine.onGyroSample(0.5f, 0f, -1.2f, 2_050_000_000L, 2050L))
        assertNull(engine.onGyroSample(0.5f, 0f, -1.2f, 2_100_000_000L, 2100L))
        val resumed = engine.onGyroSample(0f, 0f, -1.0f, 2_140_000_000L, 2140L)
        assertNotNull(resumed)
        assertTrue(resumed!!.first > 0)
    }

    @Test
    fun remapForDisplayRotation_mapsAllFourOrientations() {
        assertEquals(Triple(1f, 2f, 3f), AirMouseEngine.remapForDisplayRotation(1f, 2f, 3f, 0))
        assertEquals(Triple(2f, -1f, 3f), AirMouseEngine.remapForDisplayRotation(1f, 2f, 3f, 1))
        assertEquals(Triple(-1f, -2f, 3f), AirMouseEngine.remapForDisplayRotation(1f, 2f, 3f, 2))
        assertEquals(Triple(-2f, 1f, 3f), AirMouseEngine.remapForDisplayRotation(1f, 2f, 3f, 3))
    }

    @Test
    fun sensitivityLabel_andPerDevicePrefs_workCorrectly() {
        assertEquals(com.nic.lgpower.R.string.air_mouse_preset_low, AirMouseEngine.sensitivityLabelRes(0.65f))
        assertEquals(com.nic.lgpower.R.string.settings_air_mouse_balanced, AirMouseEngine.sensitivityLabelRes(1.0f))
        assertEquals(com.nic.lgpower.R.string.air_mouse_preset_fast, AirMouseEngine.sensitivityLabelRes(1.4f))
        assertEquals(com.nic.lgpower.R.string.air_mouse_preset_very_fast, AirMouseEngine.sensitivityLabelRes(1.85f))
        assertEquals(com.nic.lgpower.R.string.air_mouse_preset_ultra, AirMouseEngine.sensitivityLabelRes(2.35f))

        val prefs = com.nic.lgpower.testutil.InMemorySharedPreferences()
        assertEquals(AirMouseEngine.DEFAULT_SENSITIVITY, AirMouseEngine.getSensitivity(prefs, "pc-1"), 0.001f)
        AirMouseEngine.setSensitivity(prefs, "pc-1", 1.85f)
        assertEquals(1.85f, AirMouseEngine.getSensitivity(prefs, "pc-1"), 0.001f)
        assertEquals(AirMouseEngine.DEFAULT_SENSITIVITY, AirMouseEngine.getSensitivity(prefs, "lg-1"), 0.001f)

        assertTrue(AirMouseEngine.isEnabled(prefs, "pc-1"))
        AirMouseEngine.setEnabled(prefs, "pc-1", false)
        assertEquals(false, AirMouseEngine.isEnabled(prefs, "pc-1"))
        assertTrue(AirMouseEngine.isEnabled(prefs, "lg-1"))

        AirMouseEngine.removeForDevice(prefs, "pc-1")
        assertTrue(AirMouseEngine.isEnabled(prefs, "pc-1"))
        assertEquals(AirMouseEngine.DEFAULT_SENSITIVITY, AirMouseEngine.getSensitivity(prefs, "pc-1"), 0.001f)
    }

    @Test
    fun resumeAfterPause_doesNotJumpOnFirstSample() {
        val engine = AirMouseEngine(sensitivity = 1.0f)
        engine.updateGravity(0f, 0f, 9.81f)
        engine.onGyroSample(0f, 0f, 0f, 1_000_000_000L, 1000L)

        engine.setPaused(true)
        assertNull(engine.onGyroSample(0f, 0f, -2.0f, 1_500_000_000L, 1500L))
        engine.setPaused(false)

        // First sample after unpausing establishes fresh timestamp baseline (no huge dt jump)
        assertNull(engine.onGyroSample(0f, 0f, -1.5f, 2_000_000_000L, 2000L))
        // Next sample moves smoothly
        val moved = engine.onGyroSample(0f, 0f, -1.5f, 2_020_000_000L, 2020L)
        assertNotNull(moved)
        assertTrue(moved!!.first in 1..AirMouseEngine.MAX_STEP_PX)

        // Redundant setPaused(false) while already unpaused must NOT reset timestamp/smoothing state
        engine.setPaused(false)
        val continuous = engine.onGyroSample(0f, 0f, -1.5f, 2_040_000_000L, 2040L)
        assertNotNull("Redundant setPaused(false) should not drop the next gyro sample", continuous)
        assertTrue(continuous!!.first in 1..AirMouseEngine.MAX_STEP_PX)
    }

    @Test
    fun concurrentAccess_isThreadSafe() {
        val engine = AirMouseEngine(sensitivity = 1.4f, baseGainPxPerRad = 1750f)
        val errors = java.util.concurrent.CopyOnWriteArrayList<Throwable>()
        val t1 = Thread {
            runCatching {
                var ts = 1_000_000_000L
                repeat(2_000) { i ->
                    engine.updateGravity(0f, 6.9f, 6.9f)
                    val delta = engine.onGyroSample(0.1f, -0.5f, -0.3f, ts, 1000L + i)
                    if (delta != null) {
                        assertTrue(delta.first in -AirMouseEngine.MAX_STEP_PX..AirMouseEngine.MAX_STEP_PX)
                        assertTrue(delta.second in -AirMouseEngine.MAX_STEP_PX..AirMouseEngine.MAX_STEP_PX)
                    }
                    ts += 10_000_000L
                }
            }.onFailure { errors.add(it) }
        }
        val t2 = Thread {
            runCatching {
                repeat(500) { i ->
                    engine.setPaused(i % 2 == 0)
                    engine.suppressForClick(1000L + i * 2L, 30L)
                }
                engine.setPaused(false)
            }.onFailure { errors.add(it) }
        }
        t1.start(); t2.start()
        t1.join(); t2.join()
        assertTrue("Unexpected thread errors: $errors", errors.isEmpty())
    }

    @Test
    fun scrollWheelSide_cyclesAndMapsVisibilityCorrectly() {
        val right = AirMouseEngine.ScrollWheelSide.RIGHT
        val left = right.next()
        val both = left.next()
        val off = both.next()
        assertEquals(AirMouseEngine.ScrollWheelSide.LEFT, left)
        assertEquals(AirMouseEngine.ScrollWheelSide.BOTH, both)
        assertEquals(AirMouseEngine.ScrollWheelSide.OFF, off)
        assertEquals(AirMouseEngine.ScrollWheelSide.RIGHT, off.next())

        assertFalse(right.showLeft); assertTrue(right.showRight)
        assertTrue(left.showLeft); assertFalse(left.showRight)
        assertTrue(both.showLeft); assertTrue(both.showRight)
        assertFalse(off.showLeft); assertFalse(off.showRight)

        assertEquals(right, AirMouseEngine.ScrollWheelSide.fromKey(null))
        assertEquals(right, AirMouseEngine.ScrollWheelSide.fromKey("unknown"))
        assertEquals(left, AirMouseEngine.ScrollWheelSide.fromKey("left"))
        assertEquals(both, AirMouseEngine.ScrollWheelSide.fromKey("both"))
        assertEquals(off, AirMouseEngine.ScrollWheelSide.fromKey("off"))
    }

    @Test
    fun scrollWheelSide_isScopedPerDeviceWithPcOnAndTvOffDefaults() {
        val prefs = com.nic.lgpower.testutil.InMemorySharedPreferences()

        // Defaults: RIGHT on PCs, OFF on LG TV & Shield
        assertEquals(
            AirMouseEngine.ScrollWheelSide.RIGHT,
            AirMouseEngine.getScrollWheelSide(prefs, "pc1", TvStore.TYPE_WIFI_PC),
        )
        assertEquals(
            AirMouseEngine.ScrollWheelSide.RIGHT,
            AirMouseEngine.getScrollWheelSide(prefs, "bt1", TvStore.TYPE_BT_PC),
        )
        assertEquals(
            AirMouseEngine.ScrollWheelSide.OFF,
            AirMouseEngine.getScrollWheelSide(prefs, "lg1", TvStore.TYPE_WEBOS),
        )
        assertEquals(
            AirMouseEngine.ScrollWheelSide.OFF,
            AirMouseEngine.getScrollWheelSide(prefs, "sh1", TvStore.TYPE_SHIELD),
        )

        // Legacy global key carries over to PCs only, never forcing scroll wheel onto TVs/Shield
        prefs.edit().putString(AirMouseEngine.PREF_SCROLL_WHEEL_SIDE, "both").apply()
        assertEquals(
            AirMouseEngine.ScrollWheelSide.BOTH,
            AirMouseEngine.getScrollWheelSide(prefs, "pc1", TvStore.TYPE_WIFI_PC),
        )
        assertEquals(
            AirMouseEngine.ScrollWheelSide.OFF,
            AirMouseEngine.getScrollWheelSide(prefs, "lg1", TvStore.TYPE_WEBOS),
        )

        // Cycling on one device does not affect other devices
        val nextLg = AirMouseEngine.cycleScrollWheelSide(prefs, "lg1", TvStore.TYPE_WEBOS)
        assertEquals(AirMouseEngine.ScrollWheelSide.RIGHT, nextLg)
        assertEquals(
            AirMouseEngine.ScrollWheelSide.RIGHT,
            AirMouseEngine.getScrollWheelSide(prefs, "lg1", TvStore.TYPE_WEBOS),
        )
        assertEquals(
            AirMouseEngine.ScrollWheelSide.OFF,
            AirMouseEngine.getScrollWheelSide(prefs, "sh1", TvStore.TYPE_SHIELD),
        )

        AirMouseEngine.setScrollWheelSide(prefs, "pc1", AirMouseEngine.ScrollWheelSide.LEFT)
        assertEquals(
            AirMouseEngine.ScrollWheelSide.LEFT,
            AirMouseEngine.getScrollWheelSide(prefs, "pc1", TvStore.TYPE_WIFI_PC),
        )
        assertEquals(
            AirMouseEngine.ScrollWheelSide.RIGHT,
            AirMouseEngine.getScrollWheelSide(prefs, "lg1", TvStore.TYPE_WEBOS),
        )

        // Removing device cleans up its per-device scroll wheel pref
        AirMouseEngine.removeForDevice(prefs, "lg1")
        assertEquals(
            AirMouseEngine.ScrollWheelSide.OFF,
            AirMouseEngine.getScrollWheelSide(prefs, "lg1", TvStore.TYPE_WEBOS),
        )
    }

    @Test
    fun clickButtonSize_computesMonotonicHeightsAndRespectsTopReserve() {
        val density = 3f
        val basePx = (40f * density).toInt()
        val surfaceH = (420f * density).toInt()
        val topReserve = (98f * density).toInt()

        val compact = AirMouseEngine.ClickButtonSize.COMPACT.computeHeightPx(basePx, surfaceH, density, topReserve)
        val medium = AirMouseEngine.ClickButtonSize.MEDIUM.computeHeightPx(basePx, surfaceH, density, topReserve)
        val large = AirMouseEngine.ClickButtonSize.LARGE.computeHeightPx(basePx, surfaceH, density, topReserve)
        val xl = AirMouseEngine.ClickButtonSize.EXTRA_LARGE.computeHeightPx(basePx, surfaceH, density, topReserve)

        assertEquals(basePx, compact)
        assertTrue("Expected compact < medium < large < xl ($compact, $medium, $large, $xl)", compact < medium && medium < large && large < xl)
        assertTrue("Expected xl <= surfaceH - topReserve", xl <= surfaceH - topReserve)

        // Tight/short surface (e.g. IME open) clamps cleanly without intruding on topReserve
        val shortSurface = (160f * density).toInt()
        val clampedXl = AirMouseEngine.ClickButtonSize.EXTRA_LARGE.computeHeightPx(basePx, shortSurface, density, topReserve)
        assertTrue("Clamped height ($clampedXl) must respect topReserve", clampedXl <= shortSurface - topReserve)
        assertTrue("Clamped height ($clampedXl) must be at least basePx", clampedXl >= basePx)

        // Unlaid-out surface (height == 0) falls back to minDp rather than shrinking below basePx
        val preLayoutLarge = AirMouseEngine.ClickButtonSize.LARGE.computeHeightPx(basePx, 0, density, topReserve)
        assertEquals((AirMouseEngine.ClickButtonSize.LARGE.minDp * density).toInt(), preLayoutLarge)
    }

    @Test
    fun clickButtonSize_persistsPerDeviceAndCleansUpOnRemove() {
        val prefs = com.nic.lgpower.testutil.InMemorySharedPreferences()

        assertEquals(AirMouseEngine.ClickButtonSize.LARGE, AirMouseEngine.getClickButtonSize(prefs, "pc1"))
        assertEquals(AirMouseEngine.ClickButtonSize.LARGE, AirMouseEngine.ClickButtonSize.fromKey(null))
        assertEquals(AirMouseEngine.ClickButtonSize.LARGE, AirMouseEngine.ClickButtonSize.fromKey("bogus"))

        AirMouseEngine.setClickButtonSize(prefs, "pc1", AirMouseEngine.ClickButtonSize.EXTRA_LARGE)
        AirMouseEngine.setClickButtonSize(prefs, "sh1", AirMouseEngine.ClickButtonSize.COMPACT)

        assertEquals(AirMouseEngine.ClickButtonSize.EXTRA_LARGE, AirMouseEngine.getClickButtonSize(prefs, "pc1"))
        assertEquals(AirMouseEngine.ClickButtonSize.COMPACT, AirMouseEngine.getClickButtonSize(prefs, "sh1"))
        assertEquals(AirMouseEngine.ClickButtonSize.LARGE, AirMouseEngine.getClickButtonSize(prefs, "pc2"))

        assertFalse(
            "air_mouse_click_size pref should be included in .tvpower backups",
            SettingsBackup.isExcludedKey("${AirMouseEngine.PREF_CLICK_BUTTON_SIZE}_pc1"),
        )

        AirMouseEngine.removeForDevice(prefs, "pc1")
        assertEquals(AirMouseEngine.ClickButtonSize.LARGE, AirMouseEngine.getClickButtonSize(prefs, "pc1"))
        assertEquals(AirMouseEngine.ClickButtonSize.COMPACT, AirMouseEngine.getClickButtonSize(prefs, "sh1"))
    }
}
