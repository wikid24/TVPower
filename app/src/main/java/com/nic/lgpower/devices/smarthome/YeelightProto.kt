package com.nic.lgpower.devices.smarthome

import org.json.JSONArray
import org.json.JSONObject
import java.nio.charset.StandardCharsets
import java.util.Base64
import java.util.Locale

/**
 * Pure-Kotlin Yeelight LAN Control protocol implementation (zero Android framework deps).
 *
 * Discovery: UDP multicast `M-SEARCH` to `239.255.255.250:1982` with `ST: wifi_bulb`.
 * Control: Newline-delimited (`\r\n`) JSON-RPC over TCP port `55443`.
 */
object YeelightProto {

    const val DRIVER_ID = "yeelight"
    const val MULTICAST_HOST = "239.255.255.250"
    const val MULTICAST_PORT = 1982
    const val DEFAULT_TCP_PORT = 55443
    const val MIN_COLOR_TEMP = 1700
    const val MAX_COLOR_TEMP = 6500

    val MSEARCH_PAYLOAD: String =
        "M-SEARCH * HTTP/1.1\r\n" +
            "HOST: $MULTICAST_HOST:$MULTICAST_PORT\r\n" +
            "MAN: \"ssdp:discover\"\r\n" +
            "ST: wifi_bulb\r\n\r\n"

    /** Validates that [host] is a literal private/local IPv4 address to prevent unintended WAN connections. */
    fun isPrivateIpv4(host: String): Boolean {
        val parts = host.trim().split('.')
        if (parts.size != 4) return false
        val octets = parts.map { it.toIntOrNull() ?: return false }
        if (octets.any { it !in 0..255 }) return false
        val (a, b, _, _) = octets
        return a == 10 ||
            (a == 172 && b in 16..31) ||
            (a == 192 && b == 168) ||
            (a == 169 && b == 254) ||
            (a == 100 && b in 64..127)
    }

    /**
     * Parses a Yeelight SSDP UDP discovery response into a [SmartDiscoveredDevice].
     * Returns null for malformed packets or non-LAN locations.
     */
    fun parseDiscoveryPacket(raw: String, sourceIp: String? = null): SmartDiscoveredDevice? {
        if (raw.isBlank()) return null
        val headers = HashMap<String, String>()
        for (line in raw.split('\n')) {
            val trimmed = line.trim()
            val colon = trimmed.indexOf(':')
            if (colon <= 0) continue
            val key = trimmed.substring(0, colon).trim().lowercase(Locale.US)
            val value = trimmed.substring(colon + 1).trim()
            headers[key] = value
        }

        val loc = headers["location"] ?: return null
        if (!loc.startsWith("yeelight://", ignoreCase = true)) return null
        val hostPort = loc.substring("yeelight://".length).substringBefore('/')
        val host = hostPort.substringBefore(':').ifBlank { sourceIp.orEmpty() }
        val port = hostPort.substringAfter(':', "").toIntOrNull()?.takeIf { it in 1..65535 } ?: DEFAULT_TCP_PORT
        if (!isPrivateIpv4(host)) return null

        val hwId = headers["id"].orEmpty().trim()
        val deviceId = if (hwId.isNotEmpty()) "$DRIVER_ID:$hwId" else "$DRIVER_ID:$host:$port"
        val model = headers["model"].orEmpty().trim()
        val supportTokens = headers["support"].orEmpty()
            .split(' ')
            .map { it.trim().lowercase(Locale.US) }
            .filter { it.isNotEmpty() }
            .toSet()

        val capabilities = LinkedHashSet<SmartCapability>()
        capabilities.add(SmartCapability.POWER)
        if ("set_bright" in supportTokens || headers.containsKey("bright")) {
            capabilities.add(SmartCapability.BRIGHTNESS)
        }
        if ("set_ct_abx" in supportTokens) {
            capabilities.add(SmartCapability.COLOR_TEMP)
        }
        if ("set_rgb" in supportTokens) {
            capabilities.add(SmartCapability.COLOR_RGB)
        }

        val decodedName = decodeBase64Name(headers["name"])
        val displayName = decodedName?.takeIf { it.isNotBlank() } ?: friendlyModelName(model, host)

        val powerOn = headers["power"].equals("on", ignoreCase = true)
        val bright = headers["bright"]?.toIntOrNull()?.coerceIn(1, 100) ?: 100
        val ct = headers["ct"]?.toIntOrNull()?.coerceIn(MIN_COLOR_TEMP, MAX_COLOR_TEMP) ?: 4000
        val rgb = headers["rgb"]?.toIntOrNull()?.and(0xFFFFFF) ?: 0xFFFFFF
        val colorMode = headers["color_mode"]?.toIntOrNull() ?: SmartDeviceState.COLOR_MODE_CT

        val device = SmartDevice(
            id = deviceId,
            name = displayName,
            driverId = DRIVER_ID,
            kind = SmartDeviceKind.LIGHT,
            host = host,
            port = port,
            model = model,
            capabilities = capabilities,
            minColorTemp = MIN_COLOR_TEMP,
            maxColorTemp = MAX_COLOR_TEMP,
            extra = buildMap {
                if (hwId.isNotEmpty()) put("hw_id", hwId)
                headers["fw_ver"]?.takeIf { it.isNotBlank() }?.let { put("fw_ver", it) }
            },
        )
        val state = SmartDeviceState(
            online = true,
            isOn = powerOn,
            brightness = bright,
            colorTemp = ct,
            rgb = rgb,
            colorMode = colorMode,
            updatedAtMs = System.currentTimeMillis(),
        )
        return SmartDiscoveredDevice(device, state)
    }

    /** Safely decodes Yeelight's Base64-encoded UTF-8 `name` header, returning null if blank or invalid. */
    fun decodeBase64Name(encoded: String?): String? {
        val clean = encoded?.trim().orEmpty()
        if (clean.isEmpty()) return null
        return runCatching {
            val bytes = Base64.getDecoder().decode(clean)
            String(bytes, StandardCharsets.UTF_8)
                .replace(Regex("[\\r\\n\\t]+"), " ")
                .trim()
                .take(48)
                .takeIf { it.isNotEmpty() }
        }.getOrNull()
    }

    fun friendlyModelName(model: String, host: String): String {
        val lastOctet = host.substringAfterLast('.', "")
        val suffix = if (lastOctet.isNotEmpty()) " ($lastOctet)" else ""
        val m = model.lowercase(Locale.US)
        return when {
            m.startsWith("strip") -> "Yeelight Strip$suffix"
            m.startsWith("ceiling") || m.startsWith("ceila") -> "Yeelight Ceiling$suffix"
            m.startsWith("lamp") || m.startsWith("desklamp") -> "Yeelight Lamp$suffix"
            m.startsWith("bslamp") -> "Yeelight Bedside$suffix"
            m.startsWith("color") -> "Yeelight Color$suffix"
            m.startsWith("ct_bulb") || m.startsWith("tunable") -> "Yeelight White$suffix"
            m.startsWith("mono") -> "Yeelight Bulb$suffix"
            m.isNotEmpty() -> "Yeelight ${model.replace('_', ' ')}$suffix"
            else -> "Yeelight$suffix"
        }
    }

    /** Builds a `get_prop` JSON-RPC request terminated with `\r\n`. */
    fun buildGetPropJson(requestId: Int): String =
        JSONObject()
            .put("id", requestId)
            .put("method", "get_prop")
            .put("params", JSONArray(listOf("power", "bright", "ct", "rgb", "color_mode", "name")))
            .toString() + "\r\n"

    /**
     * Builds one or more `\r\n`-terminated Yeelight JSON-RPC command lines for [command].
     * Uses Yeelight's atomic `set_scene` for [SmartCommand.ApplyScene] so a scene applies
     * power + brightness + color in a single command (minimizing latency and rate-limit usage).
     */
    fun buildCommandJson(requestId: Int, command: SmartCommand, device: SmartDevice? = null): List<String> {
        val minCt = device?.minColorTemp ?: MIN_COLOR_TEMP
        val maxCt = device?.maxColorTemp ?: MAX_COLOR_TEMP
        return when (command) {
            is SmartCommand.SetPower -> {
                val dur = command.transitionMs.coerceIn(30, 5000)
                val stateStr = if (command.on) "on" else "off"
                listOf(rpc(requestId, "set_power", listOf(stateStr, "smooth", dur)))
            }
            is SmartCommand.Toggle -> {
                listOf(rpc(requestId, "toggle", emptyList()))
            }
            is SmartCommand.SetBrightness -> {
                val pct = command.percent.coerceIn(1, 100)
                val dur = command.transitionMs.coerceIn(30, 5000)
                listOf(rpc(requestId, "set_bright", listOf(pct, "smooth", dur)))
            }
            is SmartCommand.SetColorTemp -> {
                val ct = command.kelvin.coerceIn(minCt, maxCt)
                val dur = command.transitionMs.coerceIn(30, 5000)
                listOf(rpc(requestId, "set_ct_abx", listOf(ct, "smooth", dur)))
            }
            is SmartCommand.SetRgb -> {
                val rgb = command.rgb.coerceIn(0, 0xFFFFFF)
                val dur = command.transitionMs.coerceIn(30, 5000)
                listOf(rpc(requestId, "set_rgb", listOf(rgb, "smooth", dur)))
            }
            is SmartCommand.ApplyScene -> {
                val scene = command.scene
                val dur = command.transitionMs.coerceIn(30, 5000)
                if (!scene.powerOn) {
                    listOf(rpc(requestId, "set_power", listOf("off", "smooth", dur)))
                } else {
                    val bright = (scene.brightness ?: 100).coerceIn(1, 100)
                    when {
                        scene.rgb != null && (device == null || device.supports(SmartCapability.COLOR_RGB)) -> {
                            val rgb = scene.rgb.coerceIn(0, 0xFFFFFF)
                            listOf(rpc(requestId, "set_scene", listOf("color", rgb, bright)))
                        }
                        scene.colorTemp != null && (device == null || device.supports(SmartCapability.COLOR_TEMP)) -> {
                            val ct = scene.colorTemp.coerceIn(minCt, maxCt)
                            listOf(rpc(requestId, "set_scene", listOf("ct", ct, bright)))
                        }
                        else -> {
                            listOf(
                                rpc(requestId, "set_power", listOf("on", "smooth", dur)),
                                rpc(requestId + 1, "set_bright", listOf(bright, "smooth", dur)),
                            )
                        }
                    }
                }
            }
        }
    }

    /** Parses a `get_prop` JSON-RPC response line into a [SmartDeviceState], or null if invalid. */
    fun parseGetPropResponse(line: String): SmartDeviceState? {
        if (line.isBlank()) return null
        return runCatching {
            val obj = JSONObject(line)
            val arr = obj.optJSONArray("result") ?: return@runCatching null
            if (arr.length() < 2) return@runCatching null
            val powerOn = arr.optString(0).equals("on", ignoreCase = true)
            val bright = arr.optString(1).toIntOrNull()?.coerceIn(1, 100) ?: 100
            val ct = arr.optString(2).toIntOrNull()?.coerceIn(MIN_COLOR_TEMP, MAX_COLOR_TEMP) ?: 4000
            val rgb = arr.optString(3).toIntOrNull()?.and(0xFFFFFF) ?: 0xFFFFFF
            val colorMode = arr.optString(4).toIntOrNull() ?: SmartDeviceState.COLOR_MODE_CT
            SmartDeviceState(
                online = true,
                isOn = powerOn,
                brightness = bright,
                colorTemp = ct,
                rgb = rgb,
                colorMode = colorMode,
                updatedAtMs = System.currentTimeMillis(),
            )
        }.getOrNull()
    }

    /** Returns true if the bulb replied with a JSON-RPC `result` (no `error`). */
    fun isSuccessResponse(line: String?): Boolean {
        if (line.isNullOrBlank()) return false
        return runCatching {
            val obj = JSONObject(line)
            obj.has("result") && !obj.has("error")
        }.getOrDefault(false)
    }

    private fun rpc(id: Int, method: String, params: List<Any>): String {
        val arr = JSONArray()
        for (p in params) arr.put(p)
        return JSONObject()
            .put("id", id)
            .put("method", method)
            .put("params", arr)
            .toString() + "\r\n"
    }
}
