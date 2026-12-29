package com.nic.lgpower.devices.smarthome

import com.nic.lgpower.core.network.LanHostValidator
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Pure-Kotlin Home Assistant REST API protocol codec & entity mapper.
 *
 * Zero Android Context/UI dependencies so every endpoint parser, entity capability mapping,
 * color/brightness conversion, and `/api/services/{domain}/{service}` payload builder is
 * 100% JVM unit-testable.
 */
object HomeAssistantProto {

    const val DRIVER_ID = "homeassistant"
    const val DEFAULT_PORT = 8123
    const val MDNS_SERVICE_TYPE = "_home-assistant._tcp."

    const val EXTRA_ENTITY_ID = "entity_id"
    const val EXTRA_SCHEME = "scheme"

    const val MIN_COLOR_TEMP = 1500
    const val MAX_COLOR_TEMP = 9000
    const val DEFAULT_MIN_COLOR_TEMP = 2000
    const val DEFAULT_MAX_COLOR_TEMP = 6500

    /** Home Assistant domains supported cleanly by TVPower's Smart Home UI & widgets. */
    val SUPPORTED_DOMAINS: Set<String> = setOf(
        "light",
        "switch",
        "fan",
        "input_boolean",
        "cover",
        "climate",
        "scene",
        "script",
    )

    /** Strict Home Assistant `domain.object_id` format (prevents URL path traversal). */
    private val ENTITY_ID_RE = Regex("^[a-z0-9_]{1,64}\\.[a-z0-9_]{1,128}$")

    fun isValidEntityId(raw: String?): Boolean =
        raw != null && ENTITY_ID_RE.matches(raw.trim().lowercase(Locale.US))

    data class Endpoint(
        val scheme: String,
        val host: String,
        val port: Int,
    ) {
        val baseUrl: String
            get() {
                val formattedHost = if (host.contains(':') && !host.startsWith("[")) "[$host]" else host
                return "$scheme://$formattedHost:$port"
            }

        val hostPort: String
            get() {
                val formattedHost = if (host.contains(':') && !host.startsWith("[")) "[$host]" else host
                return "$formattedHost:$port"
            }

        val tokenPrefKey: String
            get() = "ha_token_${host.lowercase(Locale.US)}_$port"
    }

    data class HubInfo(
        val endpoint: Endpoint,
        val name: String,
        val version: String,
    )

    data class ServiceCall(
        val domain: String,
        val service: String,
        val bodyJson: String,
    )

    sealed class FetchResult {
        data class Success(val devices: List<SmartDiscoveredDevice>) : FetchResult()
        data object Unauthorized : FetchResult()
        data class Error(val message: String) : FetchResult()
    }

    /**
     * Parses a user-entered Home Assistant address such as:
     * - `192.168.1.50`
     * - `192.168.1.50:8123`
     * - `http://192.168.1.50:8123`
     * - `https://homeassistant.local:8123`
     * - `[fd00::1]:8123`
     *
     * Strictly rejects public internet hosts via [LanHostValidator.isPrivateLanHost].
     */
    fun parseEndpoint(raw: String): Endpoint? {
        val trimmed = raw.trim().trimEnd('/')
        if (trimmed.isEmpty()) return null
        val withScheme = if (trimmed.contains("://")) trimmed else "http://$trimmed"
        val uri = runCatching { URI(withScheme) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase(Locale.US) ?: return null
        if (scheme != "http" && scheme != "https") return null
        val rawHost = uri.host?.trim()?.removePrefix("[")?.removeSuffix("]") ?: return null
        if (rawHost.isEmpty()) return null
        if (!LanHostValidator.isPrivateLanHost(rawHost)) return null
        val port = when {
            uri.port in 1..65535 -> uri.port
            uri.port == -1 -> DEFAULT_PORT
            else -> return null
        }
        return Endpoint(scheme = scheme, host = rawHost, port = port)
    }

    /** Reconstructs an [Endpoint] from a persisted Home Assistant [SmartDevice]. */
    fun endpointForDevice(device: SmartDevice): Endpoint? {
        val host = device.host.trim()
        if (host.isEmpty() || !LanHostValidator.isPrivateLanHost(host)) return null
        val scheme = device.extra[EXTRA_SCHEME]?.lowercase(Locale.US)
            ?.takeIf { it == "http" || it == "https" }
            ?: "http"
        val port = device.port.takeIf { it in 1..65535 } ?: DEFAULT_PORT
        return Endpoint(scheme = scheme, host = host, port = port)
    }

    /** Extracts the validated Home Assistant `entity_id` (e.g. `light.living_room`) from [device]. */
    fun entityIdForDevice(device: SmartDevice): String? {
        val fromExtra = device.extra[EXTRA_ENTITY_ID]?.trim()?.lowercase(Locale.US)
            ?.takeIf { isValidEntityId(it) }
        if (fromExtra != null) return fromExtra
        return device.id.removePrefix("ha:").trim().lowercase(Locale.US)
            .takeIf { isValidEntityId(it) }
    }

    /** Builds a deterministic, collision-free device ID for a Home Assistant entity. */
    fun deviceIdForEntity(entityId: String): String = "ha:${entityId.trim().lowercase(Locale.US)}"

    /** Parses `GET /api/config` into a [HubInfo] summary. */
    fun parseConfigInfo(rawJson: String, endpoint: Endpoint): HubInfo? {
        val obj = runCatching { JSONObject(rawJson) }.getOrNull() ?: return null
        val version = obj.optString("version").trim()
        if (version.isEmpty() && !obj.has("location_name")) return null
        val name = obj.optString("location_name").trim().ifEmpty { "Home Assistant" }
        return HubInfo(endpoint = endpoint, name = name, version = version)
    }

    /** Parses `GET /api/states` JSON array into supported [SmartDiscoveredDevice] items. */
    fun parseStatesArray(
        rawJson: String,
        endpoint: Endpoint,
        nowMs: Long = System.currentTimeMillis(),
    ): List<SmartDiscoveredDevice> {
        val arr = runCatching { JSONArray(rawJson) }.getOrNull() ?: return emptyList()
        val out = ArrayList<SmartDiscoveredDevice>(arr.length())
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            parseEntityState(obj, endpoint, nowMs)?.let { out.add(it) }
        }
        return out.sortedWith(
            compareBy<SmartDiscoveredDevice>({ kindSortOrder(it.device.kind) }, { it.device.name.lowercase(Locale.US) })
        )
    }

    private fun kindSortOrder(kind: SmartDeviceKind): Int = when (kind) {
        SmartDeviceKind.LIGHT -> 0
        SmartDeviceKind.CLIMATE -> 1
        SmartDeviceKind.FAN -> 2
        SmartDeviceKind.BLIND -> 3
        SmartDeviceKind.PLUG -> 4
        SmartDeviceKind.SWITCH -> 5
        SmartDeviceKind.SCENE -> 6
        SmartDeviceKind.OTHER -> 7
    }

    /** Parses a single Home Assistant state JSON object (`GET /api/states/<entity_id>` or array element). */
    fun parseEntityState(
        obj: JSONObject,
        endpoint: Endpoint,
        nowMs: Long = System.currentTimeMillis(),
    ): SmartDiscoveredDevice? {
        val entityId = obj.optString("entity_id").trim().lowercase(Locale.US)
        if (!isValidEntityId(entityId)) return null
        val dot = entityId.indexOf('.')
        val domain = entityId.substring(0, dot)
        if (domain !in SUPPORTED_DOMAINS) return null

        val stateStr = obj.optString("state").trim().lowercase(Locale.US)
        val attrs = obj.optJSONObject("attributes") ?: JSONObject()
        val friendlyName = attrs.optString("friendly_name").trim()
            .ifEmpty { humanizeEntityId(entityId.substring(dot + 1)) }
        val deviceClass = attrs.optString("device_class").trim().lowercase(Locale.US)

        val kind = when (domain) {
            "light" -> SmartDeviceKind.LIGHT
            "switch" -> if (deviceClass == "outlet") SmartDeviceKind.PLUG else SmartDeviceKind.SWITCH
            "input_boolean" -> SmartDeviceKind.SWITCH
            "cover" -> SmartDeviceKind.BLIND
            "fan" -> SmartDeviceKind.FAN
            "climate" -> SmartDeviceKind.CLIMATE
            "scene", "script" -> SmartDeviceKind.SCENE
            else -> SmartDeviceKind.OTHER
        }

        val caps = LinkedHashSet<SmartCapability>().apply { add(SmartCapability.POWER) }
        var minCt = DEFAULT_MIN_COLOR_TEMP
        var maxCt = DEFAULT_MAX_COLOR_TEMP

        when (domain) {
            "light" -> {
                val colorModes = readStringSet(attrs.optJSONArray("supported_color_modes"))
                if (colorModes.isNotEmpty()) {
                    val hasColor = colorModes.any { it in setOf("rgb", "rgbw", "rgbww", "hs", "xy") }
                    val hasCt = "color_temp" in colorModes || "rgbww" in colorModes
                    val hasBright = hasColor || hasCt || "brightness" in colorModes
                    if (hasBright) caps.add(SmartCapability.BRIGHTNESS)
                    if (hasCt) caps.add(SmartCapability.COLOR_TEMP)
                    if (hasColor) caps.add(SmartCapability.COLOR_RGB)
                } else {
                    val features = attrs.optInt("supported_features", 0)
                    if ((features and 1) != 0 || !attrs.isNull("brightness")) caps.add(SmartCapability.BRIGHTNESS)
                    if ((features and 2) != 0 || !attrs.isNull("color_temp_kelvin") || !attrs.isNull("color_temp")) {
                        caps.add(SmartCapability.COLOR_TEMP)
                    }
                    if ((features and 16) != 0 || attrs.has("rgb_color") || attrs.has("hs_color")) {
                        caps.add(SmartCapability.COLOR_RGB)
                    }
                }

                val attrMinK = attrs.optInt("min_color_temp_kelvin", 0)
                val attrMaxK = attrs.optInt("max_color_temp_kelvin", 0)
                if (attrMinK in MIN_COLOR_TEMP..MAX_COLOR_TEMP && attrMaxK in attrMinK..MAX_COLOR_TEMP) {
                    minCt = attrMinK
                    maxCt = attrMaxK
                } else {
                    val minMireds = attrs.optInt("min_mireds", 0)
                    val maxMireds = attrs.optInt("max_mireds", 0)
                    if (minMireds in 50..1000 && maxMireds in minMireds..1000) {
                        minCt = (1_000_000 / maxMireds).coerceIn(MIN_COLOR_TEMP, MAX_COLOR_TEMP)
                        maxCt = (1_000_000 / minMireds).coerceIn(minCt, MAX_COLOR_TEMP)
                    }
                }
            }
            "cover" -> {
                val features = attrs.optInt("supported_features", 0)
                if ((features and 4) != 0 || !attrs.isNull("current_position")) {
                    caps.add(SmartCapability.POSITION)
                }
            }
            "fan" -> {
                val features = attrs.optInt("supported_features", 0)
                if ((features and 1) != 0 || !attrs.isNull("percentage")) {
                    caps.add(SmartCapability.FAN_SPEED)
                }
            }
            "climate" -> {
                caps.add(SmartCapability.CLIMATE)
            }
        }

        val state = parseLiveStateOnly(domain, stateStr, attrs, minCt, maxCt, nowMs)
        val device = SmartDevice(
            id = deviceIdForEntity(entityId),
            name = friendlyName,
            driverId = DRIVER_ID,
            kind = kind,
            host = endpoint.host,
            port = endpoint.port,
            model = domain,
            capabilities = caps,
            minColorTemp = minCt,
            maxColorTemp = maxCt,
            extra = mapOf(
                EXTRA_ENTITY_ID to entityId,
                EXTRA_SCHEME to endpoint.scheme,
            ),
        )
        return SmartDiscoveredDevice(device = device, initialState = state)
    }

    /** Parses just the live [SmartDeviceState] from a single HA state JSON payload. */
    fun parseStateJson(
        rawJson: String,
        device: SmartDevice,
        nowMs: Long = System.currentTimeMillis(),
    ): SmartDeviceState? {
        val obj = runCatching { JSONObject(rawJson) }.getOrNull() ?: return null
        val entityId = obj.optString("entity_id").trim().lowercase(Locale.US)
        val domain = entityId.substringBefore('.', device.model.lowercase(Locale.US))
        val stateStr = obj.optString("state").trim().lowercase(Locale.US)
        val attrs = obj.optJSONObject("attributes") ?: JSONObject()
        return parseLiveStateOnly(domain, stateStr, attrs, device.minColorTemp, device.maxColorTemp, nowMs)
    }

    private fun parseLiveStateOnly(
        domain: String,
        stateStr: String,
        attrs: JSONObject,
        minCt: Int,
        maxCt: Int,
        nowMs: Long,
    ): SmartDeviceState {
        val online = stateStr.isNotEmpty() && stateStr != "unavailable" && stateStr != "unknown"
        val isOn = when (domain) {
            "cover" -> stateStr == "open" || stateStr == "opening"
            "climate" -> online && stateStr != "off"
            "scene" -> false
            else -> stateStr == "on"
        }

        val brightness = if (!attrs.isNull("brightness")) {
            val raw = attrs.optInt("brightness", 255).coerceIn(0, 255)
            ((raw * 100 + 127) / 255).coerceIn(1, 100)
        } else {
            100
        }

        val colorTemp = when {
            !attrs.isNull("color_temp_kelvin") ->
                attrs.optInt("color_temp_kelvin", 4000).coerceIn(minCt, maxCt)
            !attrs.isNull("color_temp") -> {
                val mireds = attrs.optInt("color_temp", 250).coerceIn(50, 1000)
                (1_000_000 / mireds).coerceIn(minCt, maxCt)
            }
            else -> 4000.coerceIn(minCt, maxCt)
        }

        val rgb = parseRgbAttribute(attrs) ?: 0xFFFFFF
        val activeColorMode = attrs.optString("color_mode").trim().lowercase(Locale.US)
        val colorMode = when (activeColorMode) {
            "rgb", "rgbw", "rgbww", "hs", "xy" -> SmartDeviceState.COLOR_MODE_RGB
            "color_temp" -> SmartDeviceState.COLOR_MODE_CT
            else -> if (attrs.has("rgb_color") && !attrs.isNull("rgb_color") && attrs.isNull("color_temp_kelvin") && attrs.isNull("color_temp")) {
                SmartDeviceState.COLOR_MODE_RGB
            } else {
                SmartDeviceState.COLOR_MODE_CT
            }
        }

        val position = when (domain) {
            "cover" -> if (!attrs.isNull("current_position")) attrs.optInt("current_position", if (isOn) 100 else 0).coerceIn(0, 100) else if (isOn) 100 else 0
            "fan" -> if (!attrs.isNull("percentage")) attrs.optInt("percentage", if (isOn) 100 else 0).coerceIn(0, 100) else if (isOn) 100 else 0
            else -> 100
        }

        var currentTemp: Float? = null
        var targetTemp: Float? = null
        var hvacMode = ""
        var hvacModes: List<String> = emptyList()
        var minTemp = 15f
        var maxTemp = 30f
        var tempStep = 0.5f
        var tempUnit = "°C"

        if (domain == "climate") {
            hvacMode = if (online) stateStr else "off"
            hvacModes = readStringSet(attrs.optJSONArray("hvac_modes")).toList()
            currentTemp = optFloatOrNull(attrs, "current_temperature")
            targetTemp = optFloatOrNull(attrs, "temperature")
                ?: optFloatOrNull(attrs, "target_temp_high")
                ?: optFloatOrNull(attrs, "target_temp_low")
            val rawMin = optFloatOrNull(attrs, "min_temp")
            val rawMax = optFloatOrNull(attrs, "max_temp")
            val looksFahrenheit = (rawMin != null && rawMin > 40f) ||
                (rawMax != null && rawMax > 45f) ||
                (targetTemp != null && targetTemp > 45f) ||
                (currentTemp != null && currentTemp > 45f)
            tempUnit = if (looksFahrenheit) "°F" else "°C"
            minTemp = rawMin ?: if (looksFahrenheit) 50f else 15f
            maxTemp = (rawMax ?: if (looksFahrenheit) 90f else 30f).coerceAtLeast(minTemp + 1f)
            val rawStep = optFloatOrNull(attrs, "target_temp_step")
            tempStep = when {
                rawStep != null && rawStep in 0.1f..5f -> rawStep
                looksFahrenheit -> 1f
                else -> 0.5f
            }
        }

        return SmartDeviceState(
            online = online,
            isOn = isOn,
            brightness = brightness,
            colorTemp = colorTemp,
            rgb = rgb,
            colorMode = colorMode,
            updatedAtMs = nowMs,
            position = position,
            currentTemp = currentTemp,
            targetTemp = targetTemp,
            hvacMode = hvacMode,
            hvacModes = hvacModes,
            minTemp = minTemp,
            maxTemp = maxTemp,
            tempStep = tempStep,
            tempUnit = tempUnit,
        )
    }

    private fun optFloatOrNull(obj: JSONObject, key: String): Float? {
        if (!obj.has(key) || obj.isNull(key)) return null
        val d = obj.optDouble(key, Double.NaN)
        return if (d.isNaN() || d.isInfinite()) null else d.toFloat()
    }

    /**
     * Builds the Home Assistant `/api/services/{domain}/{service}` call for [command] on [device].
     * Returns `null` when [device] has no valid `entity_id` or the command is an intentional no-op
     * (e.g. turning off a stateless `scene.*`).
     */
    fun buildServiceCall(device: SmartDevice, command: SmartCommand): ServiceCall? {
        val entityId = entityIdForDevice(device) ?: return null
        val domain = entityId.substringBefore('.').lowercase(Locale.US)
        if (domain !in SUPPORTED_DOMAINS) return null

        val payload = JSONObject().put("entity_id", entityId)

        return when (domain) {
            "light" -> buildLightServiceCall(device, payload, command)
            "cover" -> when (command) {
                is SmartCommand.SetPower -> ServiceCall("cover", if (command.on) "open_cover" else "close_cover", payload.toString())
                is SmartCommand.Toggle -> ServiceCall("cover", "toggle", payload.toString())
                is SmartCommand.SetPosition -> {
                    payload.put("position", command.percent.coerceIn(0, 100))
                    ServiceCall("cover", "set_cover_position", payload.toString())
                }
                is SmartCommand.StopCover -> ServiceCall("cover", "stop_cover", payload.toString())
                is SmartCommand.ApplyScene -> ServiceCall("cover", if (command.scene.powerOn) "open_cover" else "close_cover", payload.toString())
                else -> null
            }
            "fan" -> when (command) {
                is SmartCommand.SetPower -> ServiceCall("fan", if (command.on) "turn_on" else "turn_off", payload.toString())
                is SmartCommand.Toggle -> ServiceCall("fan", "toggle", payload.toString())
                is SmartCommand.SetPosition -> {
                    payload.put("percentage", command.percent.coerceIn(0, 100))
                    ServiceCall("fan", "set_percentage", payload.toString())
                }
                is SmartCommand.ApplyScene -> ServiceCall("fan", if (command.scene.powerOn) "turn_on" else "turn_off", payload.toString())
                else -> null
            }
            "climate" -> when (command) {
                is SmartCommand.SetPower -> ServiceCall("climate", if (command.on) "turn_on" else "turn_off", payload.toString())
                is SmartCommand.SetClimateTemp -> {
                    val rounded = (command.temperature * 10f).roundToInt() / 10.0
                    payload.put("temperature", rounded)
                    ServiceCall("climate", "set_temperature", payload.toString())
                }
                is SmartCommand.SetHvacMode -> {
                    payload.put("hvac_mode", command.mode.trim().lowercase(Locale.US))
                    ServiceCall("climate", "set_hvac_mode", payload.toString())
                }
                else -> null
            }
            "scene" -> when (command) {
                is SmartCommand.SetPower -> if (command.on) ServiceCall("scene", "turn_on", payload.toString()) else null
                is SmartCommand.Toggle -> ServiceCall("scene", "turn_on", payload.toString())
                is SmartCommand.ApplyScene -> if (command.scene.powerOn) ServiceCall("scene", "turn_on", payload.toString()) else null
                else -> null
            }
            "script" -> when (command) {
                is SmartCommand.SetPower -> ServiceCall("script", if (command.on) "turn_on" else "turn_off", payload.toString())
                is SmartCommand.Toggle -> ServiceCall("script", "turn_on", payload.toString())
                is SmartCommand.ApplyScene -> ServiceCall("script", if (command.scene.powerOn) "turn_on" else "turn_off", payload.toString())
                else -> null
            }
            else -> when (command) { // switch, input_boolean
                is SmartCommand.SetPower -> ServiceCall(domain, if (command.on) "turn_on" else "turn_off", payload.toString())
                is SmartCommand.Toggle -> ServiceCall(domain, "toggle", payload.toString())
                is SmartCommand.ApplyScene -> ServiceCall(domain, if (command.scene.powerOn) "turn_on" else "turn_off", payload.toString())
                else -> null
            }
        }
    }

    private fun buildLightServiceCall(
        device: SmartDevice,
        payload: JSONObject,
        command: SmartCommand,
    ): ServiceCall? {
        fun addTransition(ms: Int) {
            if (ms > 0) {
                val secs = (ms.coerceIn(50, 5000) / 1000.0)
                payload.put("transition", (secs * 100.0).roundToInt() / 100.0)
            }
        }
        return when (command) {
            is SmartCommand.SetPower -> {
                addTransition(command.transitionMs)
                ServiceCall("light", if (command.on) "turn_on" else "turn_off", payload.toString())
            }
            is SmartCommand.Toggle -> ServiceCall("light", "toggle", payload.toString())
            is SmartCommand.SetBrightness -> {
                if (device.supports(SmartCapability.BRIGHTNESS)) {
                    payload.put("brightness_pct", command.percent.coerceIn(1, 100))
                }
                addTransition(command.transitionMs)
                ServiceCall("light", "turn_on", payload.toString())
            }
            is SmartCommand.SetColorTemp -> {
                if (device.supports(SmartCapability.COLOR_TEMP)) {
                    payload.put("color_temp_kelvin", command.kelvin.coerceIn(device.minColorTemp, device.maxColorTemp))
                }
                addTransition(command.transitionMs)
                ServiceCall("light", "turn_on", payload.toString())
            }
            is SmartCommand.SetRgb -> {
                if (device.supports(SmartCapability.COLOR_RGB)) {
                    val rgb = command.rgb and 0xFFFFFF
                    payload.put(
                        "rgb_color",
                        JSONArray().put((rgb ushr 16) and 0xFF).put((rgb ushr 8) and 0xFF).put(rgb and 0xFF),
                    )
                }
                addTransition(command.transitionMs)
                ServiceCall("light", "turn_on", payload.toString())
            }
            is SmartCommand.ApplyScene -> {
                val s = command.scene
                addTransition(command.transitionMs)
                if (!s.powerOn) {
                    ServiceCall("light", "turn_off", payload.toString())
                } else {
                    if (s.brightness != null && device.supports(SmartCapability.BRIGHTNESS)) {
                        payload.put("brightness_pct", s.brightness.coerceIn(1, 100))
                    }
                    // Home Assistant rejects payloads containing both rgb_color and color_temp_kelvin
                    if (s.rgb != null && device.supports(SmartCapability.COLOR_RGB)) {
                        val rgb = s.rgb and 0xFFFFFF
                        payload.put(
                            "rgb_color",
                            JSONArray().put((rgb ushr 16) and 0xFF).put((rgb ushr 8) and 0xFF).put(rgb and 0xFF),
                        )
                    } else if (s.colorTemp != null && device.supports(SmartCapability.COLOR_TEMP)) {
                        payload.put(
                            "color_temp_kelvin",
                            s.colorTemp.coerceIn(device.minColorTemp, device.maxColorTemp),
                        )
                    }
                    ServiceCall("light", "turn_on", payload.toString())
                }
            }
            else -> null
        }
    }

    private fun parseRgbAttribute(attrs: JSONObject): Int? {
        val rgbArr = attrs.optJSONArray("rgb_color")
        if (rgbArr != null && rgbArr.length() >= 3) {
            val r = rgbArr.optInt(0, -1)
            val g = rgbArr.optInt(1, -1)
            val b = rgbArr.optInt(2, -1)
            if (r in 0..255 && g in 0..255 && b in 0..255) {
                return (r shl 16) or (g shl 8) or b
            }
        }
        val hsArr = attrs.optJSONArray("hs_color")
        if (hsArr != null && hsArr.length() >= 2) {
            val h = hsArr.optDouble(0, Double.NaN)
            val s = hsArr.optDouble(1, Double.NaN)
            if (!h.isNaN() && !s.isNaN()) {
                return hsToRgb24(h, s)
            }
        }
        return null
    }

    /** Converts Home Assistant `(hue 0..360, saturation 0..100)` into a 24-bit RGB integer. */
    fun hsToRgb24(hueDeg: Double, satPct: Double): Int {
        val h = ((hueDeg % 360.0) + 360.0) % 360.0
        val s = (satPct / 100.0).coerceIn(0.0, 1.0)
        val c = s
        val x = c * (1.0 - abs((h / 60.0) % 2.0 - 1.0))
        val m = 1.0 - c
        val (rf, gf, bf) = when {
            h < 60.0 -> Triple(c, x, 0.0)
            h < 120.0 -> Triple(x, c, 0.0)
            h < 180.0 -> Triple(0.0, c, x)
            h < 240.0 -> Triple(0.0, x, c)
            h < 300.0 -> Triple(x, 0.0, c)
            else -> Triple(c, 0.0, x)
        }
        val r = ((rf + m) * 255.0).roundToInt().coerceIn(0, 255)
        val g = ((gf + m) * 255.0).roundToInt().coerceIn(0, 255)
        val b = ((bf + m) * 255.0).roundToInt().coerceIn(0, 255)
        return (r shl 16) or (g shl 8) or b
    }

    private fun readStringSet(arr: JSONArray?): Set<String> {
        if (arr == null || arr.length() == 0) return emptySet()
        val out = LinkedHashSet<String>(arr.length())
        for (i in 0 until arr.length()) {
            val v = arr.optString(i).trim().lowercase(Locale.US)
            if (v.isNotEmpty()) out.add(v)
        }
        return out
    }

    private fun humanizeEntityId(objectId: String): String =
        objectId.split('_')
            .filter { it.isNotEmpty() }
            .joinToString(" ") { part ->
                part.replaceFirstChar { ch -> if (ch.isLowerCase()) ch.titlecase(Locale.US) else ch.toString() }
            }
            .ifEmpty { objectId }
}
