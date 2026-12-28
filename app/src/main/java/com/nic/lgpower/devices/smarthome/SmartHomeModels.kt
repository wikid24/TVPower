package com.nic.lgpower.devices.smarthome

import android.content.Context
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import com.nic.lgpower.core.AppExecutors

/**
 * Protocol-agnostic Smart Home domain model & driver contract.
 *
 * Adding a new smart-home ecosystem (WiZ, WLED, Govee LAN, Philips Hue, Shelly,
 * Tasmota, Home Assistant, smart plugs/switches/blinds) only requires implementing
 * [SmartDeviceDriver] and registering it in [SmartDriverRegistry] — the UI, groups,
 * scenes, and store work automatically across all drivers.
 */

enum class SmartDeviceKind(val id: String, val label: String) {
    LIGHT("light", "Light"),
    SWITCH("switch", "Switch"),
    PLUG("plug", "Plug"),
    BLIND("blind", "Blind"),
    FAN("fan", "Fan"),
    CLIMATE("climate", "Climate"),
    SCENE("scene", "Scene"),
    OTHER("other", "Device");

    /** True for device kinds that support On/Off toggling inside a Room Group. */
    val supportsGroupToggle: Boolean
        get() = this != CLIMATE && this != SCENE

    companion object {
        fun fromId(id: String?): SmartDeviceKind =
            entries.firstOrNull { it.id == id } ?: LIGHT
    }
}

enum class SmartCapability(val id: String) {
    POWER("power"),
    BRIGHTNESS("brightness"),
    COLOR_TEMP("color_temp"),
    COLOR_RGB("color_rgb"),
    POSITION("position"),
    FAN_SPEED("fan_speed"),
    CLIMATE("climate");

    companion object {
        fun fromId(id: String?): SmartCapability? =
            entries.firstOrNull { it.id == id }
    }
}

data class SmartDevice(
    val id: String,
    val name: String,
    val driverId: String,
    val kind: SmartDeviceKind = SmartDeviceKind.LIGHT,
    val host: String,
    val port: Int,
    val model: String = "",
    val capabilities: Set<SmartCapability> = setOf(SmartCapability.POWER),
    val minColorTemp: Int = 1700,
    val maxColorTemp: Int = 6500,
    val extra: Map<String, String> = emptyMap(),
) {
    fun supports(cap: SmartCapability): Boolean = cap in capabilities
}

data class SmartDeviceState(
    val online: Boolean = false,
    val isOn: Boolean = false,
    val brightness: Int = 100,
    val colorTemp: Int = 4000,
    val rgb: Int = 0xFFFFFF,
    val colorMode: Int = COLOR_MODE_CT,
    val updatedAtMs: Long = 0L,
    /** 0–100% open position for covers/blinds, or 0–100% speed for fans. */
    val position: Int = 100,
    /** Live measured temperature for `climate.*` thermostats. */
    val currentTemp: Float? = null,
    /** Target setpoint temperature for `climate.*` thermostats. */
    val targetTemp: Float? = null,
    /** Current HVAC mode (`off`, `heat`, `cool`, `heat_cool`, `auto`, `dry`, `fan_only`). */
    val hvacMode: String = "",
    /** Supported HVAC modes advertised by the thermostat. */
    val hvacModes: List<String> = emptyList(),
    val minTemp: Float = 15f,
    val maxTemp: Float = 30f,
    val tempStep: Float = 0.5f,
    val tempUnit: String = "°C",
) {
    companion object {
        const val COLOR_MODE_RGB = 1
        const val COLOR_MODE_CT = 2
    }
}

data class SmartGroup(
    val id: String,
    val name: String,
    val deviceIds: List<String>,
)

data class SmartScene(
    val id: String,
    val name: String,
    val powerOn: Boolean = true,
    val brightness: Int? = null,
    val colorTemp: Int? = null,
    val rgb: Int? = null,
) {
    companion object {
        val QUICK_PRESETS: List<SmartScene> = listOf(
            SmartScene("bright", "Bright", powerOn = true, brightness = 100, colorTemp = 5000),
            SmartScene("relax", "Relax", powerOn = true, brightness = 45, colorTemp = 2700),
            SmartScene("movie", "Movie", powerOn = true, brightness = 15, colorTemp = 2200),
            SmartScene("night", "Night", powerOn = true, brightness = 5, colorTemp = 1900),
        )

        /** Fast curated RGB color swatches for color-capable lights. */
        val COLOR_SWATCHES: List<Pair<String, Int>> = listOf(
            "Warm White" to 0xFFD699,
            "Daylight"   to 0xFFF5E6,
            "Amber"      to 0xFF9F1C,
            "Coral"      to 0xFF5A36,
            "Crimson"    to 0xE63946,
            "Rose"       to 0xFF4D94,
            "Violet"     to 0x8B5CF6,
            "Cobalt"     to 0x3B82F6,
            "Cyan"       to 0x06B6D4,
            "Emerald"    to 0x10B981,
        )
    }
}

sealed class SmartCommand {
    data class SetPower(val on: Boolean, val transitionMs: Int = 250) : SmartCommand()
    data object Toggle : SmartCommand()
    data class SetBrightness(val percent: Int, val transitionMs: Int = 150) : SmartCommand()
    data class SetColorTemp(val kelvin: Int, val transitionMs: Int = 200) : SmartCommand()
    data class SetRgb(val rgb: Int, val transitionMs: Int = 200) : SmartCommand()
    data class ApplyScene(val scene: SmartScene, val transitionMs: Int = 300) : SmartCommand()
    data class SetPosition(val percent: Int) : SmartCommand()
    data object StopCover : SmartCommand()
    data class SetClimateTemp(val temperature: Float) : SmartCommand()
    data class SetHvacMode(val mode: String) : SmartCommand()
}

data class SmartDiscoveredDevice(
    val device: SmartDevice,
    val initialState: SmartDeviceState? = null,
)

data class GroupStateSummary(
    val totalCount: Int,
    val onlineCount: Int,
    val onCount: Int,
    val avgBrightness: Int,
    val avgColorTemp: Int = 4000,
    val lightOnCount: Int = 0,
    val blindCount: Int = 0,
    val blindOnCount: Int = 0,
    val avgBlindPosition: Int = 0,
    val fanCount: Int = 0,
    val fanOnCount: Int = 0,
    val avgFanSpeed: Int = 0,
) {
    val anyOn: Boolean get() = onCount > 0
    val anyLightOn: Boolean get() = lightOnCount > 0
    val anyBlindOpen: Boolean get() = blindOnCount > 0
    val allBlindsClosed: Boolean get() = blindCount > 0 && blindOnCount == 0
    val allBlindsOpen: Boolean get() = blindCount > 0 && blindOnCount == blindCount && avgBlindPosition >= 100
    val anyFanOn: Boolean get() = fanOnCount > 0
}

/**
 * Contract implemented by every smart-home LAN/bridge protocol driver.
 * All methods may perform blocking network I/O and are invoked on worker threads.
 */
interface SmartDeviceDriver {
    val driverId: String
    val displayName: String
    val defaultPort: Int
    val supportedKinds: Set<SmartDeviceKind>
    val setupHint: String

    fun bindContext(context: Context) {}
    fun discover(context: Context, timeoutMs: Long = 2200L): List<SmartDiscoveredDevice>
    fun probeManual(host: String, port: Int = defaultPort): SmartDiscoveredDevice?
    fun fetchState(device: SmartDevice): SmartDeviceState?
    /** Optional single-request batch refresh for bridge/hub drivers (e.g. Home Assistant). */
    fun fetchStatesBatch(devices: List<SmartDevice>): Map<String, SmartDeviceState>? = null
    fun sendCommand(device: SmartDevice, command: SmartCommand): Boolean
    fun closeAll() {}
}

/**
 * Central registry of smart-home drivers. New protocols plug in by registering
 * a [SmartDeviceDriver] implementation here.
 */
object SmartDriverRegistry {
    private val drivers = CopyOnWriteArrayList<SmartDeviceDriver>()

    init {
        register(YeelightDriver)
        register(HomeAssistantDriver)
    }

    fun register(driver: SmartDeviceDriver) {
        if (drivers.none { it.driverId == driver.driverId }) {
            drivers.add(driver)
        }
    }

    fun bindContext(context: Context) {
        val appCtx = context.applicationContext
        drivers.forEach { runCatching { it.bindContext(appCtx) } }
    }

    fun all(): List<SmartDeviceDriver> = drivers.toList()

    fun byId(driverId: String): SmartDeviceDriver? =
        drivers.firstOrNull { it.driverId == driverId }

    /** Runs discovery across all registered drivers in parallel. */
    fun discoverAll(context: Context, timeoutMs: Long = 2200L): List<SmartDiscoveredDevice> {
        val current = all()
        if (current.isEmpty()) return emptyList()
        if (current.size == 1) return runCatching { current[0].discover(context, timeoutMs) }.getOrDefault(emptyList())

        val results = CopyOnWriteArrayList<SmartDiscoveredDevice>()
        val latch = CountDownLatch(current.size)
        for (driver in current) {
            AppExecutors.io {
                try {
                    results.addAll(driver.discover(context, timeoutMs))
                } catch (_: Exception) {
                } finally {
                    latch.countDown()
                }
            }
        }
        latch.await(timeoutMs + 1000L, TimeUnit.MILLISECONDS)
        return results.distinctBy { it.device.id }
    }

    fun closeAll() {
        drivers.forEach { runCatching { it.closeAll() } }
    }
}
