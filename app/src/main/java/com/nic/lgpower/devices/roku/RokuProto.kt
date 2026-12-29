package com.nic.lgpower.devices.roku

import java.net.URI
import java.nio.charset.StandardCharsets
import java.util.Locale

/**
 * Pure-Kotlin Roku External Control Protocol (ECP, local HTTP port 8060) builders & XML parsers.
 * Zero Android dependencies so every parser and URL helper is JVM unit-testable.
 */
object RokuProto {

    const val ECP_PORT = 8060
    const val SSDP_PORT = 1900
    const val SSDP_ST = "roku:ecp"

    // Standard Roku ECP keypress names
    const val KEY_HOME = "Home"
    const val KEY_BACK = "Back"
    const val KEY_UP = "Up"
    const val KEY_DOWN = "Down"
    const val KEY_LEFT = "Left"
    const val KEY_RIGHT = "Right"
    const val KEY_SELECT = "Select"
    const val KEY_INFO = "Info"
    const val KEY_PLAY = "Play"
    const val KEY_REV = "Rev"
    const val KEY_FWD = "Fwd"
    const val KEY_INSTANT_REPLAY = "InstantReplay"
    const val KEY_BACKSPACE = "Backspace"
    const val KEY_ENTER = "Enter"
    const val KEY_SEARCH = "Search"
    const val KEY_VOLUME_UP = "VolumeUp"
    const val KEY_VOLUME_DOWN = "VolumeDown"
    const val KEY_VOLUME_MUTE = "VolumeMute"
    const val KEY_POWER = "Power"
    const val KEY_POWER_ON = "PowerOn"
    const val KEY_POWER_OFF = "PowerOff"
    const val KEY_CHANNEL_UP = "ChannelUp"
    const val KEY_CHANNEL_DOWN = "ChannelDown"
    const val KEY_INPUT_TUNER = "InputTuner"
    const val KEY_INPUT_HDMI1 = "InputHDMI1"
    const val KEY_INPUT_HDMI2 = "InputHDMI2"
    const val KEY_INPUT_HDMI3 = "InputHDMI3"
    const val KEY_INPUT_HDMI4 = "InputHDMI4"
    const val KEY_FIND_REMOTE = "FindRemote"

    data class DeviceInfo(
        val udn: String,
        val friendlyName: String,
        val modelName: String,
        val wifiMac: String,
        val ethernetMac: String,
        val isTv: Boolean,
        val powerMode: String,
        val softwareVersion: String,
        val supportsWakeOnWlan: Boolean,
    ) {
        val displayName: String
            get() = friendlyName.ifBlank { modelName }.ifBlank { "Roku" }

        val bestMac: String
            get() = ethernetMac.ifBlank { wifiMac }

        val isPoweredOn: Boolean
            get() = powerMode.isBlank() || powerMode.equals("PowerOn", ignoreCase = true)
    }

    data class RokuApp(
        val id: String,
        val title: String,
        val type: String = "appl",
    )

    /**
     * Validates a single Roku ECP URL path segment (`key` or `appId`).
     * Allows standard alphanumerics, dots, underscores, hyphens, and percent-encoded bytes
     * (`Lit_%20`), rejecting path traversal (`..`), slashes, query/fragment injection, or CR/LF.
     */
    fun isSafeEcpSegment(segment: String): Boolean {
        if (segment.isEmpty() || segment.length > 128) return false
        if (segment.contains("..")) return false
        for (c in segment) {
            val ok = (c in 'a'..'z') || (c in 'A'..'Z') || (c in '0'..'9') ||
                c == '.' || c == '_' || c == '-' || c == '%'
            if (!ok) return false
        }
        return true
    }

    private fun origin(ip: String, port: Int): String =
        "http://${com.nic.lgpower.core.network.LanHostValidator.formatUrlHost(ip)}:$port"

    fun deviceInfoUrl(ip: String, port: Int = ECP_PORT): String =
        "${origin(ip, port)}/query/device-info"

    fun appsUrl(ip: String, port: Int = ECP_PORT): String =
        "${origin(ip, port)}/query/apps"

    fun activeAppUrl(ip: String, port: Int = ECP_PORT): String =
        "${origin(ip, port)}/query/active-app"

    fun iconUrl(ip: String, appId: String, port: Int = ECP_PORT): String? =
        if (isSafeEcpSegment(appId)) "${origin(ip, port)}/query/icon/$appId" else null

    fun keypressUrl(ip: String, key: String, port: Int = ECP_PORT): String? =
        if (isSafeEcpSegment(key)) "${origin(ip, port)}/keypress/$key" else null

    fun keydownUrl(ip: String, key: String, port: Int = ECP_PORT): String? =
        if (isSafeEcpSegment(key)) "${origin(ip, port)}/keydown/$key" else null

    fun keyupUrl(ip: String, key: String, port: Int = ECP_PORT): String? =
        if (isSafeEcpSegment(key)) "${origin(ip, port)}/keyup/$key" else null

    fun launchUrl(ip: String, appId: String, port: Int = ECP_PORT): String? =
        if (isSafeEcpSegment(appId)) "${origin(ip, port)}/launch/$appId" else null

    /**
     * Encodes a single character as a Roku ECP `Lit_` path segment (UTF-8 percent-encoded
     * for non-alphanumeric characters so spaces, punctuation, and symbols transmit reliably).
     */
    fun encodeLiteralKey(ch: Char): String {
        if (ch in 'a'..'z' || ch in 'A'..'Z' || ch in '0'..'9') {
            return "Lit_$ch"
        }
        val bytes = ch.toString().toByteArray(StandardCharsets.UTF_8)
        return buildString(4 + bytes.size * 3) {
            append("Lit_")
            for (b in bytes) {
                val u = b.toInt() and 0xFF
                append('%')
                append("0123456789ABCDEF"[u ushr 4])
                append("0123456789ABCDEF"[u and 0x0F])
            }
        }
    }

    /** Maps a normalized HDMI input ID (e.g. `HDMI_1`) to its Roku ECP keypress or launch app ID. */
    fun hdmiKeyFor(hdmiId: String): String = when (hdmiId.uppercase(Locale.ROOT)) {
        "HDMI_1" -> KEY_INPUT_HDMI1
        "HDMI_2" -> KEY_INPUT_HDMI2
        "HDMI_3" -> KEY_INPUT_HDMI3
        "HDMI_4" -> KEY_INPUT_HDMI4
        "TUNER", "TV" -> KEY_INPUT_TUNER
        else -> KEY_INPUT_HDMI1
    }

    fun hdmiAppIdFor(hdmiId: String): String {
        val trimmed = hdmiId.trim()
        if (trimmed.startsWith("tvinput.", ignoreCase = true)) {
            return trimmed.lowercase(Locale.ROOT)
        }
        return when (trimmed.uppercase(Locale.ROOT)) {
            "HDMI_1" -> "tvinput.hdmi1"
            "HDMI_2" -> "tvinput.hdmi2"
            "HDMI_3" -> "tvinput.hdmi3"
            "HDMI_4" -> "tvinput.hdmi4"
            "TUNER", "TV" -> "tvinput.dtv"
            else -> "tvinput.hdmi1"
        }
    }

    /** Extracts a host IP from a Roku SSDP `LOCATION: http://<ip>:8060/` response packet. */
    fun parseSsdpLocationHost(packet: String): String? {
        if (!packet.contains("roku:ecp", ignoreCase = true)) return null
        val locLine = packet.lineSequence().firstOrNull {
            it.trim().startsWith("LOCATION:", ignoreCase = true)
        } ?: return null
        val url = locLine.substringAfter(':').trim()
        return runCatching { URI(url).host?.takeIf { it.isNotBlank() } }.getOrNull()
    }

    /** Parses XML from `GET /query/device-info`. */
    fun parseDeviceInfo(xml: String): DeviceInfo? {
        if (!xml.contains("<device-info", ignoreCase = true)) return null
        val friendly = tagValue(xml, "user-device-name")
            .ifBlank { tagValue(xml, "friendly-device-name") }
            .ifBlank { tagValue(xml, "default-device-name") }
        val model = tagValue(xml, "model-name")
            .ifBlank { tagValue(xml, "friendly-model-name") }
        val udn = tagValue(xml, "udn").ifBlank { tagValue(xml, "serial-number") }
        val wifiMac = normalizeMac(tagValue(xml, "wifi-mac"))
        val ethMac = normalizeMac(tagValue(xml, "ethernet-mac"))
        val isTv = tagValue(xml, "is-tv").equals("true", ignoreCase = true)
        val powerMode = tagValue(xml, "power-mode")
        val sw = buildString {
            val v = tagValue(xml, "software-version")
            val b = tagValue(xml, "software-build")
            if (v.isNotBlank()) append(v)
            if (b.isNotBlank()) {
                if (isNotEmpty()) append('.')
                append(b)
            }
        }
        val wol = tagValue(xml, "supports-wake-on-wlan").equals("true", ignoreCase = true)
        return DeviceInfo(
            udn = udn,
            friendlyName = friendly,
            modelName = model,
            wifiMac = wifiMac,
            ethernetMac = ethMac,
            isTv = isTv,
            powerMode = powerMode,
            softwareVersion = sw,
            supportsWakeOnWlan = wol,
        )
    }

    private val appTagRegex = Regex(
        """<app\b([^>]*)>(.*?)</app>""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
    )
    private val attrIdRegex = Regex("""\bid\s*=\s*"([^"]+)"""", RegexOption.IGNORE_CASE)
    private val attrTypeRegex = Regex("""\btype\s*=\s*"([^"]+)"""", RegexOption.IGNORE_CASE)

    /** Parses XML from `GET /query/apps` into installed Roku channels/inputs. */
    fun parseApps(xml: String): List<RokuApp> {
        val out = ArrayList<RokuApp>()
        val seen = HashSet<String>()
        for (m in appTagRegex.findAll(xml)) {
            val attrs = m.groupValues[1]
            val id = attrIdRegex.find(attrs)?.groupValues?.get(1)?.trim().orEmpty()
            val type = attrTypeRegex.find(attrs)?.groupValues?.get(1)?.trim().orEmpty().ifBlank { "appl" }
            val title = decodeXmlEntities(m.groupValues[2].trim())
            if (id.isNotEmpty() && title.isNotEmpty() && seen.add(id)) {
                out.add(RokuApp(id = id, title = title, type = type))
            }
        }
        return out
    }

    /** Parses XML from `GET /query/active-app` and returns the active app ID (e.g. `12` or `tvinput.hdmi1`). */
    fun parseActiveAppId(xml: String): String? {
        val m = appTagRegex.find(xml) ?: return null
        return attrIdRegex.find(m.groupValues[1])?.groupValues?.get(1)?.trim()?.ifBlank { null }
    }

    private fun tagValue(xml: String, tag: String): String {
        val r = Regex("""<$tag\b[^>]*>(.*?)</$tag>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        return decodeXmlEntities(r.find(xml)?.groupValues?.get(1)?.trim().orEmpty())
    }

    private fun normalizeMac(raw: String): String {
        val hex = raw.filter { it.isDigit() || it.lowercaseChar() in 'a'..'f' }.uppercase(Locale.ROOT)
        if (hex.length != 12) return ""
        return hex.chunked(2).joinToString(":")
    }

    private fun decodeXmlEntities(s: String): String = s
        .replace("&amp;", "&")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&apos;", "'")
        .replace("&#39;", "'")
}
