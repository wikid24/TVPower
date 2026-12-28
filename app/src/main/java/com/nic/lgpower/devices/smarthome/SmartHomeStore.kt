package com.nic.lgpower.devices.smarthome

import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import com.nic.lgpower.core.TvStore

/**
 * Persists smart-home devices (lights, future switches/plugs/blinds) and groups
 * per Smart Home profile in [SharedPreferences]. Pure JSON serialization so it is
 * lightweight and 100% JVM unit-testable.
 */
object SmartHomeStore {

    private const val KEY_DEVICES_PREFIX = "smart_devices_"
    private const val KEY_GROUPS_PREFIX = "smart_groups_"
    private const val KEY_SCENES_PREFIX = "smart_scenes_"
    private const val KEY_LIGHTS_COLLAPSED_PREFIX = "smart_lights_collapsed_"
    private const val MAX_DEVICES = 128
    private const val MAX_GROUPS = 64
    private const val MAX_SCENES = 32

    private val devicesCache = java.util.concurrent.ConcurrentHashMap<String, Pair<String, List<SmartDevice>>>()
    private val groupsCache = java.util.concurrent.ConcurrentHashMap<String, Pair<String, List<SmartGroup>>>()
    private val scenesCache = java.util.concurrent.ConcurrentHashMap<String, Pair<String, List<SmartScene>>>()

    fun loadDevices(prefs: SharedPreferences, profileId: String): List<SmartDevice> {
        val raw = prefs.getString("$KEY_DEVICES_PREFIX$profileId", null) ?: return emptyList()
        devicesCache[profileId]?.let { (cachedRaw, cachedList) ->
            if (cachedRaw == raw) return cachedList
        }
        val parsed = parseDevicesJson(raw)
        devicesCache[profileId] = raw to parsed
        return parsed
    }

    @Synchronized
    fun saveDevices(prefs: SharedPreferences, profileId: String, devices: List<SmartDevice>) {
        val trimmed = devices.take(MAX_DEVICES)
        val json = serializeDevicesJson(trimmed)
        devicesCache[profileId] = json to trimmed
        prefs.edit().putString("$KEY_DEVICES_PREFIX$profileId", json).apply()
    }

    /**
     * Inserts or updates [device]. When a device with the same ID already exists,
     * its network host/port/model/capabilities are refreshed while keeping any custom
     * name the user already gave it.
     */
    @Synchronized
    fun upsertDevice(prefs: SharedPreferences, profileId: String, device: SmartDevice): List<SmartDevice> =
        upsertDevices(prefs, profileId, listOf(device))

    @Synchronized
    fun upsertDevices(prefs: SharedPreferences, profileId: String, incoming: List<SmartDevice>): List<SmartDevice> {
        if (incoming.isEmpty()) return loadDevices(prefs, profileId)
        val current = loadDevices(prefs, profileId).toMutableList()
        for (dev in incoming) {
            val isBridgeEntity = !dev.extra[HomeAssistantProto.EXTRA_ENTITY_ID].isNullOrBlank()
            val idx = current.indexOfFirst {
                it.id == dev.id || (
                    !isBridgeEntity &&
                        it.extra[HomeAssistantProto.EXTRA_ENTITY_ID].isNullOrBlank() &&
                        it.driverId == dev.driverId &&
                        it.host == dev.host &&
                        it.port == dev.port
                    )
            }
            if (idx >= 0) {
                val existing = current[idx]
                current[idx] = existing.copy(
                    id = dev.id.ifBlank { existing.id },
                    host = dev.host,
                    port = dev.port,
                    model = dev.model.ifBlank { existing.model },
                    capabilities = if (dev.capabilities.isNotEmpty()) dev.capabilities else existing.capabilities,
                    minColorTemp = dev.minColorTemp,
                    maxColorTemp = dev.maxColorTemp,
                    extra = existing.extra + dev.extra,
                )
            } else if (current.size < MAX_DEVICES) {
                current.add(dev)
            }
        }
        saveDevices(prefs, profileId, current)
        return current
    }

    @Synchronized
    fun renameDevice(prefs: SharedPreferences, profileId: String, deviceId: String, newName: String) {
        val clean = newName.trim()
        if (clean.isEmpty()) return
        val updated = loadDevices(prefs, profileId).map {
            if (it.id == deviceId) it.copy(name = clean) else it
        }
        saveDevices(prefs, profileId, updated)
    }

    /** Removes a device and prunes it from every group in the same profile. */
    @Synchronized
    fun removeDevice(prefs: SharedPreferences, profileId: String, deviceId: String) {
        val rest = loadDevices(prefs, profileId).filter { it.id != deviceId }
        saveDevices(prefs, profileId, rest)
        val groups = loadGroups(prefs, profileId)
        val cleanedGroups = groups.map { g ->
            if (deviceId in g.deviceIds) g.copy(deviceIds = g.deviceIds.filter { it != deviceId }) else g
        }
        if (cleanedGroups != groups) {
            saveGroups(prefs, profileId, cleanedGroups)
        }
    }

    @Synchronized
    fun reorderDevices(prefs: SharedPreferences, profileId: String, orderedIds: List<String>) {
        val current = loadDevices(prefs, profileId)
        if (current.size <= 1 || orderedIds.isEmpty()) return
        val byId = current.associateBy { it.id }
        val seen = LinkedHashSet<String>(current.size)
        val result = ArrayList<SmartDevice>(current.size)
        for (id in orderedIds) {
            if (seen.add(id)) byId[id]?.let { result.add(it) }
        }
        for (dev in current) {
            if (seen.add(dev.id)) result.add(dev)
        }
        saveDevices(prefs, profileId, result)
    }

    fun loadGroups(prefs: SharedPreferences, profileId: String): List<SmartGroup> {
        val raw = prefs.getString("$KEY_GROUPS_PREFIX$profileId", null) ?: return emptyList()
        groupsCache[profileId]?.let { (cachedRaw, cachedList) ->
            if (cachedRaw == raw) return cachedList
        }
        val parsed = parseGroupsJson(raw)
        groupsCache[profileId] = raw to parsed
        return parsed
    }

    @Synchronized
    fun saveGroups(prefs: SharedPreferences, profileId: String, groups: List<SmartGroup>) {
        val trimmed = groups.take(MAX_GROUPS)
        val json = serializeGroupsJson(trimmed)
        groupsCache[profileId] = json to trimmed
        prefs.edit().putString("$KEY_GROUPS_PREFIX$profileId", json).apply()
    }

    @Synchronized
    fun upsertGroup(prefs: SharedPreferences, profileId: String, group: SmartGroup): List<SmartGroup> {
        val cleanName = group.name.trim()
        if (cleanName.isEmpty()) return loadGroups(prefs, profileId)
        val validIds = loadDevices(prefs, profileId).filter { it.kind.supportsGroupToggle }.map { it.id }.toSet()
        val memberIds = group.deviceIds.distinct().filter { it in validIds }
        val normalized = group.copy(
            id = group.id.ifBlank { UUID.randomUUID().toString() },
            name = cleanName,
            deviceIds = memberIds,
        )
        val current = loadGroups(prefs, profileId).toMutableList()
        val idx = current.indexOfFirst { it.id == normalized.id }
        if (idx >= 0) current[idx] = normalized
        else if (current.size < MAX_GROUPS) current.add(normalized)
        saveGroups(prefs, profileId, current)
        return current
    }

    /** Generates the next unused default group name ("Group 1", "Group 2", ...). */
    fun nextDefaultGroupName(prefs: SharedPreferences, profileId: String): String {
        val used = loadGroups(prefs, profileId).map { it.name.lowercase() }.toSet()
        var n = 1
        while ("group $n" in used) n++
        return "Group $n"
    }

    /** Immediately creates and persists a new group with a default name so lights can be dragged in right away. */
    @Synchronized
    fun createDefaultGroup(
        prefs: SharedPreferences,
        profileId: String,
        initialDeviceIds: List<String> = emptyList(),
    ): SmartGroup {
        val name = nextDefaultGroupName(prefs, profileId)
        val validIds = loadDevices(prefs, profileId).filter { it.kind.supportsGroupToggle }.map { it.id }.toSet()
        val group = SmartGroup(
            id = UUID.randomUUID().toString(),
            name = name,
            deviceIds = initialDeviceIds.distinct().filter { it in validIds },
        )
        val current = loadGroups(prefs, profileId).toMutableList()
        if (current.size < MAX_GROUPS) {
            current.add(group)
            saveGroups(prefs, profileId, current)
        }
        return group
    }

    @Synchronized
    fun renameGroup(prefs: SharedPreferences, profileId: String, groupId: String, newName: String) {
        val clean = newName.trim()
        if (clean.isEmpty()) return
        val updated = loadGroups(prefs, profileId).map {
            if (it.id == groupId) it.copy(name = clean) else it
        }
        saveGroups(prefs, profileId, updated)
    }

    @Synchronized
    fun addDeviceToGroup(prefs: SharedPreferences, profileId: String, groupId: String, deviceId: String): Boolean {
        val validIds = loadDevices(prefs, profileId).filter { it.kind.supportsGroupToggle }.map { it.id }.toSet()
        if (deviceId !in validIds) return false
        var changed = false
        val updated = loadGroups(prefs, profileId).map { g ->
            if (g.id == groupId && deviceId !in g.deviceIds) {
                changed = true
                g.copy(deviceIds = g.deviceIds + deviceId)
            } else g
        }
        if (changed) saveGroups(prefs, profileId, updated)
        return changed
    }

    @Synchronized
    fun removeDeviceFromGroup(prefs: SharedPreferences, profileId: String, groupId: String, deviceId: String): Boolean {
        var changed = false
        val updated = loadGroups(prefs, profileId).map { g ->
            if (g.id == groupId && deviceId in g.deviceIds) {
                changed = true
                g.copy(deviceIds = g.deviceIds.filter { it != deviceId })
            } else g
        }
        if (changed) saveGroups(prefs, profileId, updated)
        return changed
    }

    @Synchronized
    fun moveDeviceBetweenGroups(
        prefs: SharedPreferences,
        profileId: String,
        fromGroupId: String,
        toGroupId: String,
        deviceId: String,
    ): Boolean {
        if (fromGroupId == toGroupId) return false
        val validIds = loadDevices(prefs, profileId).filter { it.kind.supportsGroupToggle }.map { it.id }.toSet()
        if (deviceId !in validIds) return false
        var changed = false
        val updated = loadGroups(prefs, profileId).map { g ->
            when {
                g.id == fromGroupId && deviceId in g.deviceIds -> {
                    changed = true
                    g.copy(deviceIds = g.deviceIds.filter { it != deviceId })
                }
                g.id == toGroupId && deviceId !in g.deviceIds -> {
                    changed = true
                    g.copy(deviceIds = g.deviceIds + deviceId)
                }
                else -> g
            }
        }
        if (changed) saveGroups(prefs, profileId, updated)
        return changed
    }

    @Synchronized
    fun removeGroup(prefs: SharedPreferences, profileId: String, groupId: String) {
        val rest = loadGroups(prefs, profileId).filter { it.id != groupId }
        saveGroups(prefs, profileId, rest)
    }

    @Synchronized
    fun removeForProfile(prefs: SharedPreferences, profileId: String) {
        prefs.edit()
            .remove("$KEY_DEVICES_PREFIX$profileId")
            .remove("$KEY_GROUPS_PREFIX$profileId")
            .remove("$KEY_SCENES_PREFIX$profileId")
            .remove("$KEY_LIGHTS_COLLAPSED_PREFIX$profileId")
            .apply()
    }

    // ── Light Presets / Profiles (user-editable per Smart Home profile) ──────

    fun loadScenes(prefs: SharedPreferences, profileId: String): List<SmartScene> {
        val key = "$KEY_SCENES_PREFIX$profileId"
        if (!prefs.contains(key)) return SmartScene.QUICK_PRESETS
        val raw = prefs.getString(key, null) ?: return SmartScene.QUICK_PRESETS
        scenesCache[profileId]?.let { (cachedRaw, cachedList) ->
            if (cachedRaw == raw) return cachedList
        }
        val parsed = parseScenesJson(raw)
        scenesCache[profileId] = raw to parsed
        return parsed
    }

    @Synchronized
    fun saveScenes(prefs: SharedPreferences, profileId: String, scenes: List<SmartScene>) {
        val trimmed = scenes.take(MAX_SCENES)
        val json = serializeScenesJson(trimmed)
        scenesCache[profileId] = json to trimmed
        prefs.edit().putString("$KEY_SCENES_PREFIX$profileId", json).apply()
    }

    fun nextDefaultSceneName(prefs: SharedPreferences, profileId: String): String {
        val used = loadScenes(prefs, profileId).map { it.name.lowercase() }.toSet()
        var n = 1
        while ("preset $n" in used) n++
        return "Preset $n"
    }

    @Synchronized
    fun upsertScene(prefs: SharedPreferences, profileId: String, scene: SmartScene): List<SmartScene> {
        val cleanName = scene.name.trim()
        if (cleanName.isEmpty()) return loadScenes(prefs, profileId)
        val normalized = scene.copy(
            id = scene.id.ifBlank { UUID.randomUUID().toString() },
            name = cleanName,
            brightness = scene.brightness?.coerceIn(1, 100),
            colorTemp = scene.colorTemp?.coerceIn(YeelightProto.MIN_COLOR_TEMP, YeelightProto.MAX_COLOR_TEMP),
            rgb = scene.rgb?.and(0xFFFFFF),
        )
        val current = loadScenes(prefs, profileId).toMutableList()
        val idx = current.indexOfFirst { it.id == normalized.id }
        if (idx >= 0) current[idx] = normalized
        else if (current.size < MAX_SCENES) current.add(normalized)
        saveScenes(prefs, profileId, current)
        return current
    }

    @Synchronized
    fun removeScene(prefs: SharedPreferences, profileId: String, sceneId: String): List<SmartScene> {
        val rest = loadScenes(prefs, profileId).filter { it.id != sceneId }
        saveScenes(prefs, profileId, rest)
        return rest
    }

    @Synchronized
    fun resetDefaultScenes(prefs: SharedPreferences, profileId: String): List<SmartScene> {
        saveScenes(prefs, profileId, SmartScene.QUICK_PRESETS)
        return SmartScene.QUICK_PRESETS
    }

    // ── Collapsible Individual Lights Section ────────────────────────────────

    fun isLightsListCollapsed(prefs: SharedPreferences, profileId: String): Boolean =
        prefs.getBoolean("$KEY_LIGHTS_COLLAPSED_PREFIX$profileId", false)

    fun setLightsListCollapsed(prefs: SharedPreferences, profileId: String, collapsed: Boolean) {
        prefs.edit().putBoolean("$KEY_LIGHTS_COLLAPSED_PREFIX$profileId", collapsed).apply()
    }

    /**
     * Returns an existing Smart Home profile in [TvStore] or creates a new `"Smart Home"`
     * profile and switches to it.
     */
    @Synchronized
    fun ensureLightsProfile(prefs: SharedPreferences, name: String = "Smart Home"): TvStore.Tv {
        val existing = TvStore.list(prefs).firstOrNull { TvStore.isSmartHome(it) }
        if (existing != null) {
            TvStore.switchTo(prefs, existing.id)
            return existing
        }
        TvStore.writeLiveCredentials(prefs, ip = "lan", mac = "", clientKey = "", type = TvStore.TYPE_SMART_HOME)
        return TvStore.addFromLive(prefs, name.ifBlank { "Smart Home" }, type = TvStore.TYPE_SMART_HOME)
    }

    /** Computes live aggregate state for a group of devices (lights, blinds, fans, switches). */
    fun computeGroupSummary(
        group: SmartGroup,
        devicesById: Map<String, SmartDevice>,
        statesById: Map<String, SmartDeviceState>,
    ): GroupStateSummary {
        val members = group.deviceIds.mapNotNull { devicesById[it] }
        if (members.isEmpty()) return GroupStateSummary(0, 0, 0, 0, 4000)
        var onlineCount = 0
        var onCount = 0
        var lightOnCount = 0
        var brightSum = 0
        var brightCount = 0
        var ctSum = 0
        var ctCount = 0
        var blindCount = 0
        var blindOnCount = 0
        var posBlindCount = 0
        var blindPosSum = 0
        var fanCount = 0
        var fanOnCount = 0
        var fanSpeedSum = 0
        var fanSpeedCount = 0
        for (dev in members) {
            val st = statesById[dev.id]
            if (st != null && st.online) onlineCount++
            val devOn = st?.isOn == true
            if (devOn) onCount++
            when (dev.kind) {
                SmartDeviceKind.BLIND -> {
                    blindCount++
                    if (dev.supports(SmartCapability.POSITION)) {
                        val pos = (st?.position ?: 0).coerceIn(0, 100)
                        if (devOn || pos > 0) blindOnCount++
                        blindPosSum += pos
                        posBlindCount++
                    } else {
                        if (devOn) blindOnCount++
                    }
                }
                SmartDeviceKind.FAN -> {
                    fanCount++
                    if (devOn && st != null) {
                        fanOnCount++
                        if (dev.supports(SmartCapability.FAN_SPEED)) {
                            fanSpeedSum += st.position.coerceIn(0, 100)
                            fanSpeedCount++
                        }
                    }
                }
                else -> {
                    if (dev.kind == SmartDeviceKind.LIGHT && devOn) lightOnCount++
                }
            }
            if (devOn && st != null) {
                if (dev.supports(SmartCapability.BRIGHTNESS)) {
                    brightSum += st.brightness.coerceIn(1, 100)
                    brightCount++
                }
                if (dev.supports(SmartCapability.COLOR_TEMP)) {
                    ctSum += st.colorTemp.coerceIn(dev.minColorTemp, dev.maxColorTemp)
                    ctCount++
                }
            }
        }
        if (brightCount == 0) {
            // Preserve last known brightness across dimmable members when the group is off instead of jumping to 100%
            for (dev in members) {
                if (!dev.supports(SmartCapability.BRIGHTNESS)) continue
                val st = statesById[dev.id] ?: continue
                brightSum += st.brightness.coerceIn(1, 100)
                brightCount++
            }
        }
        if (ctCount == 0) {
            // Fall back to last known CT of any member so the slider stays meaningful while off
            for (dev in members) {
                val st = statesById[dev.id] ?: continue
                if (dev.supports(SmartCapability.COLOR_TEMP)) {
                    ctSum += st.colorTemp.coerceIn(dev.minColorTemp, dev.maxColorTemp)
                    ctCount++
                }
            }
        }
        if (fanSpeedCount == 0 && fanCount > 0) {
            // Preserve last known speed across fans when all fans are off
            for (dev in members) {
                if (dev.kind != SmartDeviceKind.FAN || !dev.supports(SmartCapability.FAN_SPEED)) continue
                val st = statesById[dev.id] ?: continue
                fanSpeedSum += st.position.coerceIn(0, 100)
                fanSpeedCount++
            }
        }
        val avgBright = if (brightCount > 0) brightSum / brightCount else 100
        val avgCt = if (ctCount > 0) ctSum / ctCount else 4000
        val avgBlindPos = when {
            posBlindCount > 0 -> blindPosSum / posBlindCount
            blindCount > 0 && blindOnCount == blindCount -> 100
            else -> 0
        }
        return GroupStateSummary(
            totalCount = members.size,
            onlineCount = onlineCount,
            onCount = onCount,
            avgBrightness = avgBright,
            avgColorTemp = avgCt,
            lightOnCount = lightOnCount,
            blindCount = blindCount,
            blindOnCount = blindOnCount,
            avgBlindPosition = avgBlindPos,
            fanCount = fanCount,
            fanOnCount = fanOnCount,
            avgFanSpeed = if (fanSpeedCount > 0) fanSpeedSum / fanSpeedCount else 0,
        )
    }

    // ── Pure JSON helpers (unit-testable) ────────────────────────────────────

    fun parseDevicesJson(raw: String?): List<SmartDevice> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                val id = o.optString("id").trim()
                val host = o.optString("host").trim()
                val driverId = o.optString("driver").trim()
                if (id.isEmpty() || host.isEmpty() || driverId.isEmpty()) return@mapNotNull null
                val capsArr = o.optJSONArray("caps")
                val caps = LinkedHashSet<SmartCapability>()
                if (capsArr != null) {
                    for (j in 0 until capsArr.length()) {
                        SmartCapability.fromId(capsArr.optString(j))?.let { caps.add(it) }
                    }
                }
                if (caps.isEmpty()) caps.add(SmartCapability.POWER)
                val extraObj = o.optJSONObject("extra")
                val extra = LinkedHashMap<String, String>()
                if (extraObj != null) {
                    val keys = extraObj.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        extra[k] = extraObj.optString(k)
                    }
                }
                val rawMinCt = o.optInt("min_ct", 1700).coerceIn(1000, 10000)
                val rawMaxCt = o.optInt("max_ct", 6500).coerceIn(rawMinCt, 10000)
                SmartDevice(
                    id = id,
                    name = o.optString("name").ifBlank { host },
                    driverId = driverId,
                    kind = SmartDeviceKind.fromId(o.optString("kind")),
                    host = host,
                    port = o.optInt("port", YeelightProto.DEFAULT_TCP_PORT),
                    model = o.optString("model"),
                    capabilities = caps,
                    minColorTemp = rawMinCt,
                    maxColorTemp = rawMaxCt,
                    extra = extra,
                )
            }
        }.getOrDefault(emptyList())
    }

    fun serializeDevicesJson(devices: List<SmartDevice>): String {
        val arr = JSONArray()
        for (d in devices) {
            val capsArr = JSONArray()
            d.capabilities.forEach { capsArr.put(it.id) }
            val obj = JSONObject()
                .put("id", d.id)
                .put("name", d.name)
                .put("driver", d.driverId)
                .put("kind", d.kind.id)
                .put("host", d.host)
                .put("port", d.port)
                .put("model", d.model)
                .put("caps", capsArr)
                .put("min_ct", d.minColorTemp)
                .put("max_ct", d.maxColorTemp)
            if (d.extra.isNotEmpty()) {
                val extraObj = JSONObject()
                d.extra.forEach { (k, v) -> extraObj.put(k, v) }
                obj.put("extra", extraObj)
            }
            arr.put(obj)
        }
        return arr.toString()
    }

    fun parseGroupsJson(raw: String?): List<SmartGroup> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                val id = o.optString("id").trim()
                val name = o.optString("name").trim()
                if (id.isEmpty() || name.isEmpty()) return@mapNotNull null
                val idsArr = o.optJSONArray("devices")
                val ids = ArrayList<String>()
                if (idsArr != null) {
                    for (j in 0 until idsArr.length()) {
                        val devId = idsArr.optString(j).trim()
                        if (devId.isNotEmpty()) ids.add(devId)
                    }
                }
                SmartGroup(id = id, name = name, deviceIds = ids)
            }
        }.getOrDefault(emptyList())
    }

    fun serializeGroupsJson(groups: List<SmartGroup>): String {
        val arr = JSONArray()
        for (g in groups) {
            val idsArr = JSONArray()
            g.deviceIds.forEach { idsArr.put(it) }
            arr.put(
                JSONObject()
                    .put("id", g.id)
                    .put("name", g.name)
                    .put("devices", idsArr)
            )
        }
        return arr.toString()
    }

    fun parseScenesJson(raw: String?): List<SmartScene> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                val id = o.optString("id").trim()
                val name = o.optString("name").trim()
                if (id.isEmpty() || name.isEmpty()) return@mapNotNull null
                val bright = if (o.has("bright") && !o.isNull("bright")) o.getInt("bright").coerceIn(1, 100) else null
                val ct = if (o.has("ct") && !o.isNull("ct"))
                    o.getInt("ct").coerceIn(YeelightProto.MIN_COLOR_TEMP, YeelightProto.MAX_COLOR_TEMP) else null
                val rgb = if (o.has("rgb") && !o.isNull("rgb")) o.getInt("rgb") and 0xFFFFFF else null
                SmartScene(
                    id = id,
                    name = name,
                    powerOn = o.optBoolean("power", true),
                    brightness = bright,
                    colorTemp = ct,
                    rgb = rgb,
                )
            }
        }.getOrDefault(emptyList())
    }

    fun serializeScenesJson(scenes: List<SmartScene>): String {
        val arr = JSONArray()
        for (s in scenes) {
            val obj = JSONObject()
                .put("id", s.id)
                .put("name", s.name)
                .put("power", s.powerOn)
            if (s.brightness != null) obj.put("bright", s.brightness)
            if (s.colorTemp != null) obj.put("ct", s.colorTemp)
            if (s.rgb != null) obj.put("rgb", s.rgb and 0xFFFFFF)
            arr.put(obj)
        }
        return arr.toString()
    }
}
