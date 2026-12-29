package com.nic.lgpower.devices.sony

import com.nic.lgpower.core.DeviceApp
import com.nic.lgpower.core.DeviceInputSource
import org.json.JSONArray
import org.json.JSONObject

/**
 * Pure-Kotlin Sony Bravia IP Control protocol helpers:
 * - HTTP JSON-RPC on port 80 (`/sony/system`, `/sony/audio`, `/sony/avContent`, `/sony/appControl`)
 * - IRCC-IP SOAP commands (`/sony/IRCC`) authenticated with Pre-Shared Key (`X-Auth-PSK`)
 *
 * Zero Android dependencies — 100% JVM unit-testable.
 */
internal object SonyProto {

    const val HTTP_PORT = 80
    const val SOAP_ACTION_IRCC = "\"urn:schemas-sony-com:service:IRCC:1#X_SendIRCC\""

    // Standard Sony Bravia IRCC-IP command codes
    const val IRCC_POWER = "AAAAAQAAAAEAAAAVAw=="
    const val IRCC_UP = "AAAAAQAAAAEAAAB0Aw=="
    const val IRCC_DOWN = "AAAAAQAAAAEAAAB1Aw=="
    const val IRCC_LEFT = "AAAAAQAAAAEAAAA0Aw=="
    const val IRCC_RIGHT = "AAAAAQAAAAEAAAAzAw=="
    const val IRCC_CONFIRM = "AAAAAQAAAAEAAABlAw=="
    const val IRCC_HOME = "AAAAAQAAAAEAAABgAw=="
    const val IRCC_RETURN = "AAAAAgAAAJcAAAAjAw=="
    const val IRCC_EXIT = "AAAAAQAAAAEAAABjAw=="
    const val IRCC_OPTIONS = "AAAAAgAAAJcAAAA2Aw=="
    const val IRCC_INPUT = "AAAAAQAAAAEAAAAlAw=="
    const val IRCC_VOL_UP = "AAAAAQAAAAEAAAASAw=="
    const val IRCC_VOL_DOWN = "AAAAAQAAAAEAAAATAw=="
    const val IRCC_MUTE = "AAAAAQAAAAEAAAAUAw=="
    const val IRCC_CH_UP = "AAAAAQAAAAEAAAAQAw=="
    const val IRCC_CH_DOWN = "AAAAAQAAAAEAAAARAw=="
    const val IRCC_PLAY = "AAAAAgAAAJcAAAAaAw=="
    const val IRCC_PAUSE = "AAAAAgAAAJcAAAAZAw=="
    const val IRCC_STOP = "AAAAAgAAAJcAAAAYAw=="
    const val IRCC_REWIND = "AAAAAgAAAJcAAAAbAw=="
    const val IRCC_FORWARD = "AAAAAgAAAJcAAAAcAw=="
    const val IRCC_RED = "AAAAAgAAAJcAAAAlAw=="
    const val IRCC_GREEN = "AAAAAgAAAJcAAAAmAw=="
    const val IRCC_YELLOW = "AAAAAgAAAJcAAAAnAw=="
    const val IRCC_BLUE = "AAAAAgAAAJcAAAAkAw=="
    const val IRCC_GUIDE = "AAAAAgAAAKQAAABbAw=="
    const val IRCC_DISPLAY = "AAAAAQAAAAEAAAA6Aw=="
    const val IRCC_CC = "AAAAAgAAAJcAAAAoAw=="
    const val IRCC_TV = "AAAAAQAAAAEAAAAkAw=="
    const val IRCC_DOT = "AAAAAgAAAJcAAAAdAw=="

    private val DIGIT_IRCC = arrayOf(
        "AAAAAQAAAAEAAAAJAw==", // 0
        "AAAAAQAAAAEAAAAAAw==", // 1
        "AAAAAQAAAAEAAAABAw==", // 2
        "AAAAAQAAAAEAAAACAw==", // 3
        "AAAAAQAAAAEAAAADAw==", // 4
        "AAAAAQAAAAEAAAAEAw==", // 5
        "AAAAAQAAAAEAAAAFAw==", // 6
        "AAAAAQAAAAEAAAAGAw==", // 7
        "AAAAAQAAAAEAAAAHAw==", // 8
        "AAAAAQAAAAEAAAAIAw==", // 9
    )

    fun digitIrcc(digit: Int): String? = DIGIT_IRCC.getOrNull(digit)

    fun serviceUrl(ip: String, service: String): String =
        "http://${com.nic.lgpower.core.network.LanHostValidator.formatUrlHost(ip)}/sony/$service"

    private val IRCC_BASE64_REGEX = Regex("^[A-Za-z0-9+/=]{4,128}$")

    fun buildIrccEnvelope(irccCode: String): String {
        val clean = irccCode.trim()
        require(IRCC_BASE64_REGEX.matches(clean)) { "Invalid IRCC code" }
        return "<?xml version=\"1.0\"?>" +
            "<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" " +
            "s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\">" +
            "<s:Body>" +
            "<u:X_SendIRCC xmlns:u=\"urn:schemas-sony-com:service:IRCC:1\">" +
            "<IRCCCode>$clean</IRCCCode>" +
            "</u:X_SendIRCC>" +
            "</s:Body>" +
            "</s:Envelope>"
    }

    private fun rpcBody(method: String, params: JSONArray = JSONArray(), version: String = "1.0"): String =
        JSONObject()
            .put("method", method)
            .put("id", 1)
            .put("params", params)
            .put("version", version)
            .toString()

    fun getPowerStatusJson(): String = rpcBody("getPowerStatus")

    fun setPowerStatusJson(on: Boolean): String =
        rpcBody("setPowerStatus", JSONArray().put(JSONObject().put("status", on)))

    fun getSystemInformationJson(): String = rpcBody("getSystemInformation")

    fun getVolumeInformationJson(): String = rpcBody("getVolumeInformation")

    fun setAudioVolumeJson(volume: String, target: String = "speaker"): String =
        rpcBody(
            "setAudioVolume",
            JSONArray().put(JSONObject().put("target", target).put("volume", volume)),
        )

    fun setAudioMuteJson(muted: Boolean): String =
        rpcBody("setAudioMute", JSONArray().put(JSONObject().put("status", muted)))

    fun getSoundSettingsJson(target: String = "outputTerminal"): String =
        rpcBody(
            "getSoundSettings",
            JSONArray().put(JSONObject().put("target", target)),
            version = "1.1",
        )

    fun setSoundSettingsJson(value: String, target: String = "outputTerminal"): String =
        rpcBody(
            "setSoundSettings",
            JSONArray().put(
                JSONObject().put(
                    "settings",
                    JSONArray().put(JSONObject().put("target", target).put("value", value)),
                ),
            ),
            version = "1.1",
        )

    fun getPowerSavingModeJson(): String = rpcBody("getPowerSavingMode")

    fun setPowerSavingModeJson(mode: String): String =
        rpcBody("setPowerSavingMode", JSONArray().put(JSONObject().put("mode", mode)))

    fun getExternalInputsJson(): String = rpcBody("getCurrentExternalInputsStatus")

    fun setPlayContentJson(uri: String): String =
        rpcBody("setPlayContent", JSONArray().put(JSONObject().put("uri", uri)))

    fun getApplicationListJson(): String = rpcBody("getApplicationList")

    fun setActiveAppJson(uri: String): String =
        rpcBody("setActiveApp", JSONArray().put(JSONObject().put("uri", uri)))

    fun setTextFormJson(text: String): String =
        rpcBody("setTextForm", JSONArray().put(text))

    data class VolumeState(val volume: Int, val muted: Boolean)

    data class SoundOutputOption(val value: String, val label: String, val isCurrent: Boolean)

    data class SystemInfo(val model: String, val mac: String, val name: String)

    fun hasRpcError(json: String): Boolean = runCatching {
        JSONObject(json).has("error")
    }.getOrDefault(true)

    /** Returns `true` if `"active"`, `false` if `"standby"`, `null` if unparseable/error. */
    fun parsePowerStatus(json: String): Boolean? = runCatching {
        val root = JSONObject(json)
        if (root.has("error")) return null
        val res = root.optJSONArray("result") ?: return null
        if (res.length() == 0) return null
        val status = res.getJSONObject(0).optString("status")
        when {
            status.equals("active", ignoreCase = true) -> true
            status.equals("standby", ignoreCase = true) -> false
            else -> null
        }
    }.getOrNull()

    fun parseSystemInfo(json: String): SystemInfo? = runCatching {
        val root = JSONObject(json)
        if (root.has("error")) return null
        val res = root.optJSONArray("result") ?: return null
        if (res.length() == 0) return null
        val obj = res.getJSONObject(0)
        val model = obj.optString("model").trim()
        val mac = obj.optString("macAddr").trim()
        val name = obj.optString("name").trim().ifBlank { model.ifBlank { "Sony Bravia" } }
        SystemInfo(model = model, mac = mac, name = name)
    }.getOrNull()

    fun parseVolumeState(json: String): VolumeState? = runCatching {
        val root = JSONObject(json)
        if (root.has("error")) return null
        val outer = root.optJSONArray("result") ?: return null
        if (outer.length() == 0) return null
        val list = outer.optJSONArray(0) ?: return null
        var chosen: JSONObject? = null
        for (i in 0 until list.length()) {
            val item = list.getJSONObject(i)
            if (chosen == null || item.optString("target").equals("speaker", ignoreCase = true)) {
                chosen = item
            }
        }
        val obj = chosen ?: return null
        VolumeState(
            volume = obj.optInt("volume", 0).coerceIn(0, 100),
            muted = obj.optBoolean("mute", false),
        )
    }.getOrNull()

    fun parsePowerSavingMode(json: String): String? = runCatching {
        val root = JSONObject(json)
        if (root.has("error")) return null
        val res = root.optJSONArray("result") ?: return null
        if (res.length() == 0) return null
        res.getJSONObject(0).optString("mode").trim().ifBlank { null }
    }.getOrNull()

    fun parseSoundOutputOptions(json: String): List<SoundOutputOption> = runCatching {
        val root = JSONObject(json)
        if (root.has("error")) return emptyList()
        val outer = root.optJSONArray("result") ?: return emptyList()
        if (outer.length() == 0) return emptyList()
        val list = outer.optJSONArray(0) ?: return emptyList()
        for (i in 0 until list.length()) {
            val entry = list.getJSONObject(i)
            val target = entry.optString("target")
            if (target.isNotEmpty() && !target.equals("outputTerminal", ignoreCase = true)) continue
            val current = entry.optString("currentValue").trim()
            val candidates = entry.optJSONArray("candidate") ?: continue
            val out = ArrayList<SoundOutputOption>(candidates.length())
            for (j in 0 until candidates.length()) {
                val c = candidates.getJSONObject(j)
                if (!c.optBoolean("isAvailable", true)) continue
                val value = c.optString("value").trim()
                if (value.isEmpty()) continue
                val rawTitle = c.optString("title").trim()
                val label = rawTitle.ifBlank { defaultOutputLabel(value) }
                out.add(SoundOutputOption(value = value, label = label, isCurrent = value.equals(current, ignoreCase = true)))
            }
            if (out.isNotEmpty()) return@runCatching out
        }
        emptyList<SoundOutputOption>()
    }.getOrDefault(emptyList())

    internal fun defaultOutputLabel(value: String): String = when (value.lowercase()) {
        "speaker" -> "TV Speakers"
        "audiosystem" -> "Audio System (HDMI ARC)"
        "hdmi" -> "HDMI"
        "speaker_hdmi" -> "TV Speakers + HDMI"
        "headphone" -> "Headphones"
        else -> value.split('_', '-').filter { it.isNotBlank() }
            .joinToString(" ") { it.replaceFirstChar { ch -> ch.uppercase() } }
            .ifEmpty { value }
    }

    fun parseExternalInputs(json: String): List<DeviceInputSource> = runCatching {
        val root = JSONObject(json)
        if (root.has("error")) return emptyList()
        val outer = root.optJSONArray("result") ?: return emptyList()
        if (outer.length() == 0) return emptyList()
        val list = outer.optJSONArray(0) ?: return emptyList()
        val out = ArrayList<DeviceInputSource>(list.length())
        for (i in 0 until list.length()) {
            val item = list.getJSONObject(i)
            val uri = item.optString("uri").trim()
            if (uri.isEmpty()) continue
            val title = item.optString("title").trim()
            val customLabel = item.optString("label").trim()
            val label = when {
                customLabel.isNotBlank() && title.isNotBlank() && !customLabel.equals(title, ignoreCase = true) ->
                    "$title ($customLabel)"
                title.isNotBlank() -> title
                else -> uri
            }
            out.add(DeviceInputSource(id = uri, label = label))
        }
        out
    }.getOrDefault(emptyList())

    fun parseApplications(json: String): List<DeviceApp> = runCatching {
        val root = JSONObject(json)
        if (root.has("error")) return emptyList()
        val outer = root.optJSONArray("result") ?: return emptyList()
        if (outer.length() == 0) return emptyList()
        val list = outer.optJSONArray(0) ?: return emptyList()
        val out = ArrayList<DeviceApp>(list.length())
        for (i in 0 until list.length()) {
            val item = list.getJSONObject(i)
            val uri = item.optString("uri").trim()
            val title = item.optString("title").trim()
            if (uri.isEmpty() || title.isEmpty()) continue
            val icon = item.optString("icon").trim().ifBlank { null }
            out.add(DeviceApp(id = uri, title = title, iconUrl = icon))
        }
        out.sortedBy { it.title.lowercase() }
    }.getOrDefault(emptyList())

    fun parseSsdpLocationHost(response: String): String? {
        for (line in response.lineSequence()) {
            if (line.startsWith("LOCATION:", ignoreCase = true)) {
                val url = line.substringAfter(':').trim()
                val afterScheme = url.substringAfter("://", "")
                if (afterScheme.isNotEmpty()) {
                    return afterScheme.substringBefore('/').substringBefore(':').trim().ifBlank { null }
                }
            }
        }
        return null
    }
}
