package com.nic.lgpower.devices.samsung

import org.json.JSONObject
import java.nio.charset.StandardCharsets
import java.util.Base64
import java.util.Locale

/**
 * Pure-Kotlin Samsung Smart TV (Tizen 2016+) WebSocket & REST `/api/v2/` protocol encoder/decoder,
 * plus Samsung32 IR pulse builder for phones equipped with an IR blaster.
 *
 * Incorporates optimizations from `samsung-tv-ws-api`, `homebridge-samsung-tizen`, and Home Assistant:
 * - Single-call `/api/v2/` capability detection (`TokenAuthSupport`, `FrameTVSupport`, `wifiMac`, `PowerState`)
 * - Native `Click`, `Press`, and `Release` remote key commands for low-latency D-pad / volume hold
 * - Base64 `SendInputString` + `SendInputEnd` for direct text entry into Tizen IME fields
 * - Hybrid `ed.installedApp.get` + curated Tizen app catalog / REST probe for 2020+ firmware
 */
object SamsungProto {

    const val PORT_WS = 8001
    const val PORT_WSS = 8002
    const val DEFAULT_CLIENT_NAME = "TV Power"

    // Standard Samsung Tizen remote key codes
    const val KEY_POWER = "KEY_POWER"
    const val KEY_POWEROFF = "KEY_POWEROFF"
    const val KEY_HOME = "KEY_HOME"
    const val KEY_RETURN = "KEY_RETURN"
    const val KEY_EXIT = "KEY_EXIT"
    const val KEY_MENU = "KEY_MENU"
    const val KEY_SOURCE = "KEY_SOURCE"
    const val KEY_GUIDE = "KEY_GUIDE"
    const val KEY_INFO = "KEY_INFO"
    const val KEY_TOOLS = "KEY_TOOLS"
    const val KEY_AMBIENT = "KEY_AMBIENT"
    const val KEY_UP = "KEY_UP"
    const val KEY_DOWN = "KEY_DOWN"
    const val KEY_LEFT = "KEY_LEFT"
    const val KEY_RIGHT = "KEY_RIGHT"
    const val KEY_ENTER = "KEY_ENTER"
    const val KEY_VOLUP = "KEY_VOLUP"
    const val KEY_VOLDOWN = "KEY_VOLDOWN"
    const val KEY_MUTE = "KEY_MUTE"
    const val KEY_CHUP = "KEY_CHUP"
    const val KEY_CHDOWN = "KEY_CHDOWN"
    const val KEY_CH_LIST = "KEY_CH_LIST"
    const val KEY_PRECH = "KEY_PRECH"
    const val KEY_MINUS = "KEY_MINUS"
    const val KEY_CAPTION = "KEY_CAPTION"
    const val KEY_TV = "KEY_TV"
    const val KEY_PLAY = "KEY_PLAY"
    const val KEY_PAUSE = "KEY_PAUSE"
    const val KEY_PLAY_BACK = "KEY_PLAY_BACK"
    const val KEY_STOP = "KEY_STOP"
    const val KEY_REWIND = "KEY_REWIND"
    const val KEY_FF = "KEY_FF"
    const val KEY_RED = "KEY_RED"
    const val KEY_GREEN = "KEY_GREEN"
    const val KEY_YELLOW = "KEY_YELLOW"
    const val KEY_BLUE = "KEY_BLUE"

    /** Samsung32 IR Power Toggle code (address 0x07, command 0x02 -> 0xE0E040BF). */
    val SAMSUNG_IR_POWER_PATTERN: IntArray = buildSamsungIrPattern(0xE0E040BFL)

    data class DeviceInfo(
        val name: String,
        val udn: String,
        val wifiMac: String,
        val modelName: String,
        val tokenAuthSupport: Boolean,
        val frameTvSupport: Boolean,
        val powerState: String, // "on", "standby", or ""
    ) {
        val isStandby: Boolean get() = powerState.equals("standby", ignoreCase = true)
    }

    data class InstalledApp(
        val id: String,
        val title: String,
        val appType: Int = 2, // 2 = DEEP_LINK (web/streaming), 4 = NATIVE_LAUNCH
    ) {
        val actionType: String get() = if (appType == 4 || id.startsWith("org.tizen.")) "NATIVE_LAUNCH" else "DEEP_LINK"
    }

    sealed class IncomingEvent {
        data class Connected(val token: String?) : IncomingEvent()
        data class AppsList(val apps: List<InstalledApp>) : IncomingEvent()
        data object Unauthorized : IncomingEvent()
        data object Timeout : IncomingEvent()
        data object Other : IncomingEvent()
    }

    /**
     * Curated catalog of popular Samsung Tizen streaming apps used as a REST-probed fallback
     * on 2020–2026 Tizen firmware where `ed.installedApp.get` is restricted or returns empty.
     */
    val POPULAR_TIZEN_APPS: List<InstalledApp> = listOf(
        InstalledApp("111299001912", "YouTube", 2),
        InstalledApp("3201907018807", "Netflix", 2),
        InstalledApp("3201910019365", "Prime Video", 2),
        InstalledApp("3201901017640", "Disney+", 2),
        InstalledApp("3201807016597", "Apple TV", 2),
        InstalledApp("3201601007625", "Hulu", 2),
        InstalledApp("3202301029760", "Max", 2),
        InstalledApp("3202006020991", "Peacock", 2),
        InstalledApp("3201710014981", "Paramount+", 2),
        InstalledApp("3201512006963", "Plex", 2),
        InstalledApp("3201606009684", "Spotify", 2),
        InstalledApp("3202203026841", "Twitch", 2),
        InstalledApp("3201707014489", "YouTube TV", 2),
        InstalledApp("3201504001965", "Tubi", 2),
        InstalledApp("3201808016802", "Pluto TV", 2),
        InstalledApp("3201710015037", "Samsung TV Plus", 2),
        InstalledApp("3201908019041", "Crunchyroll", 2),
        InstalledApp("3201708014618", "ESPN", 2),
        InstalledApp("3201702011851", "Steam Link", 2),
        InstalledApp("org.tizen.browser", "Internet", 4),
    )

    fun base64Encode(text: String): String =
        Base64.getEncoder().encodeToString(text.toByteArray(StandardCharsets.UTF_8))

    fun remoteUrl(
        ip: String,
        clientName: String = DEFAULT_CLIENT_NAME,
        token: String = "",
        secure: Boolean = true,
    ): String {
        val scheme = if (secure) "wss" else "ws"
        val port = if (secure) PORT_WSS else PORT_WS
        val encodedName = base64Encode(clientName)
        val host = com.nic.lgpower.core.network.LanHostValidator.formatUrlHost(ip)
        return buildString {
            append(scheme).append("://").append(host).append(':').append(port)
            append("/api/v2/channels/samsung.remote.control?name=").append(encodedName)
            if (secure && token.isNotBlank()) {
                val safeTok = token.trim().filter { it.code in 0x21..0x7E }
                if (safeTok.isNotEmpty()) {
                    append("&token=").append(java.net.URLEncoder.encode(safeTok, "UTF-8"))
                }
            }
        }
    }

    fun sendKeyJson(keyCode: String, cmd: String = "Click"): String =
        JSONObject()
            .put("method", "ms.remote.control")
            .put(
                "params",
                JSONObject()
                    .put("Cmd", cmd)
                    .put("DataOfCmd", keyCode)
                    .put("Option", "false")
                    .put("TypeOfRemote", "SendRemoteKey"),
            )
            .toString()

    fun sendInputStringJson(text: String): String =
        JSONObject()
            .put("method", "ms.remote.control")
            .put(
                "params",
                JSONObject()
                    .put("Cmd", base64Encode(text))
                    .put("DataOfCmd", "base64")
                    .put("TypeOfRemote", "SendInputString"),
            )
            .toString()

    fun sendInputEndJson(): String =
        JSONObject()
            .put("method", "ms.remote.control")
            .put("params", JSONObject().put("TypeOfRemote", "SendInputEnd"))
            .toString()

    fun getInstalledAppsJson(): String =
        JSONObject()
            .put("method", "ms.channel.emit")
            .put(
                "params",
                JSONObject()
                    .put("event", "ed.installedApp.get")
                    .put("to", "host"),
            )
            .toString()

    fun launchAppJson(appId: String, actionType: String = "DEEP_LINK"): String =
        JSONObject()
            .put("method", "ms.channel.emit")
            .put(
                "params",
                JSONObject()
                    .put("event", "ed.apps.launch")
                    .put("to", "host")
                    .put(
                        "data",
                        JSONObject()
                            .put("action_type", actionType)
                            .put("appId", appId)
                            .put("metaTag", ""),
                    ),
            )
            .toString()

    /** Parses `GET http://<ip>:8001/api/v2/` JSON into [DeviceInfo]. */
    fun parseDeviceInfo(json: String): DeviceInfo? = runCatching {
        val root = JSONObject(json)
        val dev = root.optJSONObject("device")
        val typeStr = dev?.optString("type").orEmpty().ifBlank { root.optString("type") }
        val osStr = dev?.optString("OS").orEmpty()
        // Must look like a Samsung TV / Tizen device
        val looksSamsung = typeStr.contains("Samsung", ignoreCase = true) ||
            osStr.equals("Tizen", ignoreCase = true) ||
            root.has("isSupport")
        if (!looksSamsung) return null

        val rawName = dev?.optString("name").orEmpty().ifBlank { root.optString("name") }.trim()
        val cleanName = rawName.removePrefix("[TV] ").removePrefix("[TV]").trim().ifBlank { "Samsung TV" }
        val udn = root.optString("id").trim().removePrefix("uuid:")
            .ifBlank { dev?.optString("duid").orEmpty().trim().removePrefix("uuid:") }
        val wifiMac = dev?.optString("wifiMac").orEmpty().trim()
            .takeIf { it.isNotBlank() && !it.equals("none", ignoreCase = true) }
            .orEmpty()
        val modelName = dev?.optString("modelName").orEmpty().trim()
        val powerState = dev?.optString("PowerState").orEmpty().trim()

        val supportObj = runCatching {
            val raw = root.optString("isSupport")
            if (raw.startsWith("{")) JSONObject(raw) else null
        }.getOrNull()

        fun boolFlag(key: String, default: Boolean): Boolean {
            val d = dev?.optString(key).orEmpty()
            if (d.equals("true", ignoreCase = true)) return true
            if (d.equals("false", ignoreCase = true)) return false
            val s = supportObj?.optString(key).orEmpty()
            if (s.equals("true", ignoreCase = true)) return true
            if (s.equals("false", ignoreCase = true)) return false
            return default
        }

        DeviceInfo(
            name = cleanName,
            udn = udn,
            wifiMac = wifiMac,
            modelName = modelName,
            tokenAuthSupport = boolFlag("TokenAuthSupport", true),
            frameTvSupport = boolFlag("FrameTVSupport", false),
            powerState = powerState,
        )
    }.getOrNull()

    fun parseIncomingEvent(json: String): IncomingEvent = runCatching {
        val obj = JSONObject(json)
        when (obj.optString("event")) {
            "ms.channel.connect" -> {
                val data = obj.optJSONObject("data")
                val token = data?.optString("token")?.trim()?.takeIf { it.isNotEmpty() }
                IncomingEvent.Connected(token)
            }
            "ms.channel.unauthorized" -> IncomingEvent.Unauthorized
            "ms.channel.timeOut" -> IncomingEvent.Timeout
            "ed.installedApp.get" -> {
                val arr = obj.optJSONObject("data")?.optJSONArray("data")
                val out = mutableListOf<InstalledApp>()
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        val a = arr.optJSONObject(i) ?: continue
                        val id = a.optString("appId").trim()
                        val name = a.optString("name").trim()
                        if (id.isNotEmpty() && name.isNotEmpty()) {
                            out += InstalledApp(id, name, a.optInt("app_type", 2))
                        }
                    }
                }
                IncomingEvent.AppsList(out)
            }
            else -> IncomingEvent.Other
        }
    }.getOrDefault(IncomingEvent.Other)

    /**
     * Maps a logical remote key name (as used in `MainActivity`) to its Samsung Tizen `KEY_*` code.
     */
    fun mapKey(logicalKey: String): String = when (logicalKey.uppercase(Locale.ROOT)) {
        "POWER" -> KEY_POWER
        "HOME" -> KEY_HOME
        "BACK" -> KEY_RETURN
        "EXIT" -> KEY_EXIT
        "MENU", "SETTINGS" -> KEY_MENU
        "SOURCE", "INPUTS" -> KEY_SOURCE
        "GUIDE" -> KEY_GUIDE
        "INFO" -> KEY_INFO
        "TOOLS" -> KEY_TOOLS
        "AMBIENT" -> KEY_AMBIENT
        "UP" -> KEY_UP
        "DOWN" -> KEY_DOWN
        "LEFT" -> KEY_LEFT
        "RIGHT" -> KEY_RIGHT
        "ENTER", "OK" -> KEY_ENTER
        "VOLUMEUP", "VOL_UP" -> KEY_VOLUP
        "VOLUMEDOWN", "VOL_DOWN" -> KEY_VOLDOWN
        "MUTE" -> KEY_MUTE
        "CHANNELUP", "CH_UP" -> KEY_CHUP
        "CHANNELDOWN", "CH_DOWN" -> KEY_CHDOWN
        "CH_LIST" -> KEY_CH_LIST
        "PRECH" -> KEY_PRECH
        "PLAY" -> KEY_PLAY
        "PAUSE" -> KEY_PAUSE
        "STOP" -> KEY_STOP
        "REWIND" -> KEY_REWIND
        "FASTFORWARD", "FF" -> KEY_FF
        "RED" -> KEY_RED
        "GREEN" -> KEY_GREEN
        "YELLOW" -> KEY_YELLOW
        "BLUE" -> KEY_BLUE
        else -> if (logicalKey.startsWith("KEY_")) logicalKey else "KEY_${logicalKey.uppercase(Locale.ROOT)}"
    }

    /**
     * Builds a Samsung32 IR pulse pattern (38 kHz): 4500/4500 us leader, 32 bits MSB-first
     * (560 us mark + 1690 us space for 1, 560 us space for 0), plus stop mark.
     */
    fun buildSamsungIrPattern(code: Long): IntArray {
        val buf = IntArray(2 + 32 * 2 + 2)
        var i = 0
        buf[i++] = 4500
        buf[i++] = 4500
        for (bit in 31 downTo 0) {
            buf[i++] = 560
            buf[i++] = if (((code ushr bit) and 1L) == 1L) 1690 else 560
        }
        buf[i++] = 560
        buf[i] = 560
        return buf
    }
}
