package com.nic.lgpower.devices.smarthome

import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * Fast, protocol-agnostic runtime controller for the active Smart Home / Lights profile.
 *
 * - Dispatches commands to individual lights or whole groups in parallel.
 * - Applies instant optimistic state updates so 1-tap power toggles & sliders feel zero-latency.
 * - Throttles continuous slider drags (brightness / color temp) so bulbs with strict rate limits
 *   (like Yeelight's ~60 commands/min) stay smooth and responsive without dropping commands.
 */
class SmartHomeController(
    context: Context,
    private val prefs: SharedPreferences,
    private val profileId: String,
    private val onStateChanged: () -> Unit,
) {
    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val executor = com.nic.lgpower.core.AppExecutors.scan

    private val states = ConcurrentHashMap<String, SmartDeviceState>()
    private val pendingSliderJobs = ConcurrentHashMap<String, Runnable>()
    private val lastSliderSentAt = ConcurrentHashMap<String, Long>()
    private val refreshGeneration = AtomicInteger(0)

    private val isDemo = com.nic.lgpower.core.DemoMode.isDemoId(profileId)
    @Volatile private var closed = false

    init {
        SmartDriverRegistry.bindContext(appContext)
        if (isDemo) {
            com.nic.lgpower.core.DemoMode.ensureDemoSmartHomeReady(prefs, profileId)
            states.putAll(com.nic.lgpower.core.DemoMode.demoSmartHomeStates())
        }
    }

    fun devices(): List<SmartDevice> = SmartHomeStore.loadDevices(prefs, profileId)

    fun groups(): List<SmartGroup> = SmartHomeStore.loadGroups(prefs, profileId)

    fun stateOf(deviceId: String): SmartDeviceState? = states[deviceId]

    fun statesSnapshot(): Map<String, SmartDeviceState> = HashMap(states)

    fun anyOnline(): Boolean = states.values.any { it.online }

    fun seedState(deviceId: String, state: SmartDeviceState) {
        states[deviceId] = state
    }

    /** Queries every saved device in parallel to sync real power/brightness/color state. */
    fun refreshAll(onDone: ((onlineCount: Int, totalCount: Int) -> Unit)? = null) {
        if (closed) return
        val gen = refreshGeneration.incrementAndGet()
        val list = devices()
        if (list.isEmpty()) {
            mainHandler.post {
                if (!closed) {
                    onStateChanged()
                    onDone?.invoke(0, 0)
                }
            }
            return
        }
        if (isDemo) {
            com.nic.lgpower.core.DemoMode.demoSmartHomeStates().forEach { (id, st) ->
                states.putIfAbsent(id, st)
            }
            mainHandler.post {
                if (!closed) {
                    onStateChanged()
                    onDone?.invoke(list.size, list.size)
                }
            }
            return
        }
        val remaining = AtomicInteger(list.size)
        val onlineCount = AtomicInteger(0)

        fun recordFetched(dev: SmartDevice, startedAtMs: Long, fetched: SmartDeviceState?) {
            if (!closed && gen == refreshGeneration.get()) {
                val prev = states[dev.id]
                // Never overwrite a newer optimistic user toggle/slider update with a stale poll result
                if (prev == null || prev.updatedAtMs <= startedAtMs) {
                    if (fetched != null) {
                        states[dev.id] = fetched
                        if (fetched.online) onlineCount.incrementAndGet()
                    } else {
                        states[dev.id] = prev?.copy(online = false) ?: SmartDeviceState(online = false)
                    }
                } else if (fetched != null && fetched.online) {
                    onlineCount.incrementAndGet()
                }
            }
            if (remaining.decrementAndGet() == 0 && !closed && gen == refreshGeneration.get()) {
                mainHandler.post {
                    if (!closed) {
                        onStateChanged()
                        onDone?.invoke(onlineCount.get(), list.size)
                    }
                }
            }
        }

        val byDriver = list.groupBy { it.driverId }
        for ((driverId, groupDevs) in byDriver) {
            val driver = SmartDriverRegistry.byId(driverId)
            if (driver != null && groupDevs.size > 1) {
                executor.execute {
                    val startedAtMs = System.currentTimeMillis()
                    val batch = runCatching { driver.fetchStatesBatch(groupDevs) }.getOrNull()
                    if (batch != null) {
                        for (dev in groupDevs) {
                            recordFetched(dev, startedAtMs, batch[dev.id])
                        }
                    } else {
                        for (dev in groupDevs) {
                            executor.execute {
                                val t0 = System.currentTimeMillis()
                                val fetched = runCatching { driver.fetchState(dev) }.getOrNull()
                                recordFetched(dev, t0, fetched)
                            }
                        }
                    }
                }
            } else {
                for (dev in groupDevs) {
                    executor.execute {
                        val startedAtMs = System.currentTimeMillis()
                        val fetched = runCatching { driver?.fetchState(dev) }.getOrNull()
                        recordFetched(dev, startedAtMs, fetched)
                    }
                }
            }
        }
    }

    /** Instant 1-tap toggle for a single device with optimistic UI feedback. */
    fun toggleDevice(device: SmartDevice) {
        if (closed) return
        if (device.kind == SmartDeviceKind.SCENE) {
            triggerScene(device)
            return
        }
        if (device.kind == SmartDeviceKind.CLIMATE) return
        val current = states[device.id]
        val nextOn = !(current?.isOn ?: false)
        setDevicePower(device, nextOn)
    }

    /** Triggers a stateless Home Assistant scene or script without leaving a sticky ON state. */
    fun triggerScene(device: SmartDevice) {
        if (closed) return
        val prev = states[device.id] ?: SmartDeviceState(online = true)
        states[device.id] = prev.copy(online = true, isOn = false, updatedAtMs = System.currentTimeMillis())
        notifyUi()
        dispatchToDevices(listOf(device), SmartCommand.SetPower(true))
    }

    fun setDevicePower(device: SmartDevice, on: Boolean) {
        if (closed) return
        if (device.kind == SmartDeviceKind.SCENE) {
            if (on) triggerScene(device)
            return
        }
        val prev = states[device.id] ?: SmartDeviceState(online = true)
        states[device.id] = prev.copy(
            online = true,
            isOn = on,
            position = if (device.kind == SmartDeviceKind.BLIND) (if (on) 100 else 0) else prev.position,
            hvacMode = if (device.kind == SmartDeviceKind.CLIMATE && !on) "off" else prev.hvacMode,
            updatedAtMs = System.currentTimeMillis(),
        )
        notifyUi()
        dispatchToDevices(listOf(device), SmartCommand.SetPower(on))
    }

    /** Throttled cover position (0–100%) or fan speed (0–100%) update for one or more devices. */
    fun setDevicesPosition(targets: List<SmartDevice>, percent: Int, key: String, immediate: Boolean) {
        val capable = targets.filter { it.supports(SmartCapability.POSITION) || it.supports(SmartCapability.FAN_SPEED) }
        if (closed || capable.isEmpty()) return
        val clamped = percent.coerceIn(0, 100)
        val now = System.currentTimeMillis()
        for (dev in capable) {
            val prev = states[dev.id] ?: SmartDeviceState(online = true)
            states[dev.id] = prev.copy(
                online = true,
                isOn = clamped > 0,
                position = clamped,
                updatedAtMs = now,
            )
        }
        notifyUi()
        throttleSlider("pos:$key", immediate) {
            dispatchToDevices(capable, SmartCommand.SetPosition(clamped))
        }
    }

    /** Throttled cover position (0–100%) or fan speed (0–100%) update. */
    fun setDevicePosition(device: SmartDevice, percent: Int, key: String, immediate: Boolean) {
        setDevicesPosition(listOf(device), percent, key, immediate)
    }

    /** Immediately stops one or more moving blinds/covers. */
    fun stopCovers(targets: List<SmartDevice>) {
        val covers = targets.filter { it.kind == SmartDeviceKind.BLIND }
        if (closed || covers.isEmpty()) return
        dispatchToDevices(covers, SmartCommand.StopCover)
    }

    /** Immediately stops a moving blind/cover. */
    fun stopCover(device: SmartDevice) {
        stopCovers(listOf(device))
    }

    /** Updates target temperature on a `climate.*` thermostat with optimistic feedback. */
    fun setClimateTargetTemp(device: SmartDevice, temperature: Float) {
        if (closed) return
        val prev = states[device.id] ?: SmartDeviceState(online = true)
        val clamped = temperature.coerceIn(prev.minTemp, prev.maxTemp)
        states[device.id] = prev.copy(
            online = true,
            targetTemp = clamped,
            updatedAtMs = System.currentTimeMillis(),
        )
        notifyUi()
        throttleSlider("clim:${device.id}", immediate = false) {
            dispatchToDevices(listOf(device), SmartCommand.SetClimateTemp(clamped))
        }
    }

    /** Switches the active HVAC mode (`off`, `heat`, `cool`, `auto`, etc.) on a thermostat. */
    fun setClimateHvacMode(device: SmartDevice, mode: String) {
        if (closed) return
        val clean = mode.trim().lowercase()
        val prev = states[device.id] ?: SmartDeviceState(online = true)
        states[device.id] = prev.copy(
            online = true,
            isOn = clean != "off",
            hvacMode = clean,
            updatedAtMs = System.currentTimeMillis(),
        )
        notifyUi()
        dispatchToDevices(listOf(device), SmartCommand.SetHvacMode(clean))
    }

    /**
     * 1-tap toggle for a group: if any light in the group is ON, turns the whole group OFF;
     * otherwise turns the whole group ON in parallel.
     */
    fun toggleGroup(group: SmartGroup) {
        val byId = devices().associateBy { it.id }
        val members = group.deviceIds.mapNotNull { byId[it] }
        if (members.isEmpty()) return
        val anyOn = members.any { states[it.id]?.isOn == true }
        setDevicesPower(members, !anyOn)
    }

    /**
     * Safely targets only lights when a profile mixes lights with plugs/blinds/thermostats/scenes
     * (so tapping "All Off" never unplugs a TV or opens blinds). Falls back to non-scene devices
     * when the profile contains no lights.
     */
    fun allPowerTargets(all: List<SmartDevice> = devices()): List<SmartDevice> {
        val lights = all.filter { it.kind == SmartDeviceKind.LIGHT }
        return if (lights.isNotEmpty()) lights else all.filter { it.kind.supportsGroupToggle }
    }

    fun setAllPower(on: Boolean) {
        setDevicesPower(allPowerTargets(), on)
    }

    fun setDevicesPower(targets: List<SmartDevice>, on: Boolean) {
        val eligible = targets.filter { it.kind.supportsGroupToggle }
        if (closed || eligible.isEmpty()) return
        val now = System.currentTimeMillis()
        for (dev in eligible) {
            val prev = states[dev.id] ?: SmartDeviceState(online = true)
            states[dev.id] = prev.copy(
                online = true,
                isOn = on,
                position = if (dev.kind == SmartDeviceKind.BLIND) (if (on) 100 else 0) else prev.position,
                updatedAtMs = now,
            )
        }
        notifyUi()
        dispatchToDevices(eligible, SmartCommand.SetPower(on))
    }

    private val pendingTurnOnIds = java.util.Collections.synchronizedSet(HashSet<String>())

    /** Throttled brightness update for smooth dragging (set [immediate] = true on touch release). */
    fun setDevicesBrightness(targets: List<SmartDevice>, percent: Int, key: String, immediate: Boolean) {
        val capable = targets.filter { it.supports(SmartCapability.BRIGHTNESS) }
        if (closed || capable.isEmpty()) return
        val clamped = percent.coerceIn(1, 100)
        val now = System.currentTimeMillis()
        for (dev in capable) {
            val prev = states[dev.id]
            val wasOff = prev == null || !prev.isOn
            if (wasOff) pendingTurnOnIds.add(dev.id)
            states[dev.id] = (prev ?: SmartDeviceState(online = true))
                .copy(online = true, isOn = true, brightness = clamped, updatedAtMs = now)
        }
        notifyUi()

        val sendNow = {
            val toTurnOn = capable.filter { pendingTurnOnIds.remove(it.id) }
            if (toTurnOn.isNotEmpty()) {
                // Ensure off bulbs turn on first so Yeelight accepts set_bright
                for (dev in toTurnOn) {
                    submit {
                        val driver = SmartDriverRegistry.byId(dev.driverId) ?: return@submit
                        val ok1 = runCatching { driver.sendCommand(dev, SmartCommand.SetPower(true, 150)) }.getOrDefault(false)
                        val ok2 = ok1 && runCatching { driver.sendCommand(dev, SmartCommand.SetBrightness(clamped, 150)) }.getOrDefault(false)
                        if (!ok2 && !closed) markOffline(dev.id)
                    }
                }
                val alreadyOn = capable.filter { it !in toTurnOn }
                if (alreadyOn.isNotEmpty()) {
                    dispatchToDevices(alreadyOn, SmartCommand.SetBrightness(clamped, 150))
                }
            } else {
                dispatchToDevices(capable, SmartCommand.SetBrightness(clamped, 150))
            }
        }
        throttleSlider("bright:$key", immediate, sendNow)
    }

    /** Throttled color temperature update in Kelvin (set [immediate] = true on touch release). */
    fun setDevicesColorTemp(targets: List<SmartDevice>, kelvin: Int, key: String, immediate: Boolean) {
        if (closed) return
        val now = System.currentTimeMillis()
        val capable = targets.filter { it.supports(SmartCapability.COLOR_TEMP) }
        if (capable.isEmpty()) return
        for (dev in capable) {
            val ct = kelvin.coerceIn(dev.minColorTemp, dev.maxColorTemp)
            val prev = states[dev.id] ?: SmartDeviceState(online = true)
            states[dev.id] = prev.copy(
                online = true,
                isOn = true,
                colorTemp = ct,
                colorMode = SmartDeviceState.COLOR_MODE_CT,
                updatedAtMs = now,
            )
        }
        notifyUi()
        throttleSlider("ct:$key", immediate) {
            for (dev in capable) {
                submit {
                    val driver = SmartDriverRegistry.byId(dev.driverId) ?: return@submit
                    val ct = kelvin.coerceIn(dev.minColorTemp, dev.maxColorTemp)
                    val bright = states[dev.id]?.brightness?.coerceIn(1, 100) ?: 100
                    // Atomic set_scene turns bulb on and sets CT in 1 command
                    val scene = SmartScene("ct_live", "CT", powerOn = true, brightness = bright, colorTemp = ct)
                    val ok = runCatching { driver.sendCommand(dev, SmartCommand.ApplyScene(scene, 180)) }.getOrDefault(false)
                    if (!ok && !closed) markOffline(dev.id)
                }
            }
        }
    }

    /** Instant RGB color update for color-capable devices. */
    fun setDevicesRgb(targets: List<SmartDevice>, rgb24: Int) {
        if (closed) return
        val rgb = rgb24 and 0xFFFFFF
        val now = System.currentTimeMillis()
        val capable = targets.filter { it.supports(SmartCapability.COLOR_RGB) }
        if (capable.isEmpty()) return
        for (dev in capable) {
            val prev = states[dev.id] ?: SmartDeviceState(online = true)
            states[dev.id] = prev.copy(
                online = true,
                isOn = true,
                rgb = rgb,
                colorMode = SmartDeviceState.COLOR_MODE_RGB,
                updatedAtMs = now,
            )
        }
        notifyUi()
        for (dev in capable) {
            submit {
                val driver = SmartDriverRegistry.byId(dev.driverId) ?: return@submit
                val bright = states[dev.id]?.brightness?.coerceIn(1, 100) ?: 100
                val scene = SmartScene("rgb_live", "RGB", powerOn = true, brightness = bright, rgb = rgb)
                val ok = runCatching { driver.sendCommand(dev, SmartCommand.ApplyScene(scene, 200)) }.getOrDefault(false)
                if (!ok && !closed) markOffline(dev.id)
            }
        }
    }

    /** Applies a 1-tap lighting preset across [targets] (lights only, never toggles blinds/fans/plugs). */
    fun applyScene(scene: SmartScene, targets: List<SmartDevice> = devices()) {
        val lights = targets.filter { it.kind == SmartDeviceKind.LIGHT }
        if (closed || lights.isEmpty()) return
        val now = System.currentTimeMillis()
        for (dev in lights) {
            val prev = states[dev.id] ?: SmartDeviceState(online = true)
            val sceneRgb = scene.rgb
            val sceneCt = scene.colorTemp
            val sceneBright = scene.brightness
            val applyRgb = sceneRgb != null && dev.supports(SmartCapability.COLOR_RGB)
            val applyCt = !applyRgb && sceneCt != null && dev.supports(SmartCapability.COLOR_TEMP)
            val applyBright = sceneBright != null && dev.supports(SmartCapability.BRIGHTNESS)
            states[dev.id] = prev.copy(
                online = true,
                isOn = scene.powerOn,
                brightness = if (applyBright) sceneBright.coerceIn(1, 100) else prev.brightness,
                colorTemp = if (applyCt) sceneCt.coerceIn(dev.minColorTemp, dev.maxColorTemp) else prev.colorTemp,
                rgb = if (applyRgb) sceneRgb and 0xFFFFFF else prev.rgb,
                colorMode = when {
                    applyRgb -> SmartDeviceState.COLOR_MODE_RGB
                    applyCt -> SmartDeviceState.COLOR_MODE_CT
                    else -> prev.colorMode
                },
                updatedAtMs = now,
            )
        }
        notifyUi()
        dispatchToDevices(lights, SmartCommand.ApplyScene(scene, 280))
    }

    private fun submit(task: () -> Unit) {
        if (closed || isDemo || executor.isShutdown) return
        runCatching {
            executor.execute {
                if (!closed) task()
            }
        }
    }

    private fun markOffline(deviceId: String) {
        val prev = states[deviceId] ?: return
        states[deviceId] = prev.copy(online = false)
        notifyUi()
    }

    private fun dispatchToDevices(targets: List<SmartDevice>, command: SmartCommand) {
        if (closed) return
        for (dev in targets) {
            submit {
                val driver = SmartDriverRegistry.byId(dev.driverId) ?: return@submit
                val ok = runCatching { driver.sendCommand(dev, command) }.getOrDefault(false)
                if (!ok && !closed) {
                    markOffline(dev.id)
                }
            }
        }
    }

    private fun throttleSlider(slot: String, immediate: Boolean, action: () -> Unit) {
        if (closed) return
        pendingSliderJobs.remove(slot)?.let { mainHandler.removeCallbacks(it) }
        val now = System.currentTimeMillis()
        val last = lastSliderSentAt[slot] ?: 0L
        val elapsed = now - last
        if (immediate || elapsed >= SLIDER_THROTTLE_MS) {
            lastSliderSentAt[slot] = now
            action()
        } else {
            val delay = (SLIDER_THROTTLE_MS - elapsed).coerceAtLeast(30L)
            lateinit var job: Runnable
            job = Runnable {
                pendingSliderJobs.remove(slot, job)
                lastSliderSentAt[slot] = System.currentTimeMillis()
                if (!closed) action()
            }
            pendingSliderJobs[slot] = job
            mainHandler.postDelayed(job, delay)
        }
    }

    private fun notifyUi() {
        mainHandler.post {
            if (!closed) onStateChanged()
        }
    }

    fun close(closeSockets: Boolean = true) {
        closed = true
        pendingSliderJobs.values.forEach { mainHandler.removeCallbacks(it) }
        pendingSliderJobs.clear()
        if (closeSockets) {
            SmartDriverRegistry.closeAll()
        }
    }

    companion object {
        private const val SLIDER_THROTTLE_MS = 160L
    }
}
