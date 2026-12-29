package com.nic.lgpower.devices.vizio

import com.nic.lgpower.core.DeviceApp
import com.nic.lgpower.core.DeviceInputSource
import org.json.JSONArray
import org.json.JSONObject

/**
 * Pure-Kotlin Vizio SmartCast HTTPS REST protocol helpers (ports 7345 primary, 9000 fallback).
 *
 * Zero Android dependencies — 100% JVM unit-testable.
 */
internal object VizioProto {

    const val PORT_PRIMARY = 7345
    const val PORT_LEGACY = 9000

    data class KeyCode(val codeset: Int, val code: Int)

    // Verified SmartCast codeset / code pairs
    val KEY_POWER_OFF = KeyCode(11, 0)
    val KEY_POWER_ON = KeyCode(11, 1)
    val KEY_POWER_TOGGLE = KeyCode(11, 2)

    val KEY_VOL_DOWN = KeyCode(5, 0)
    val KEY_VOL_UP = KeyCode(5, 1)
    val KEY_MUTE_TOGGLE = KeyCode(5, 4)

    val KEY_CH_DOWN = KeyCode(8, 0)
    val KEY_CH_UP = KeyCode(8, 1)

    val KEY_DOWN = KeyCode(3, 0)
    val KEY_LEFT = KeyCode(3, 1)
    val KEY_OK = KeyCode(3, 2)
    val KEY_RIGHT = KeyCode(3, 7)
    val KEY_UP = KeyCode(3, 8)

    val KEY_BACK = KeyCode(4, 0)
    val KEY_HOME = KeyCode(4, 3)
    val KEY_CC = KeyCode(4, 4)
    val KEY_INFO = KeyCode(4, 6)
    val KEY_MENU = KeyCode(4, 8)
    val KEY_EXIT = KeyCode(9, 0)
    val KEY_INPUT_CYCLE = KeyCode(7, 1)

    val KEY_FAST_FORWARD = KeyCode(2, 0)
    val KEY_REWIND = KeyCode(2, 1)
    val KEY_PAUSE = KeyCode(2, 2)
    val KEY_PLAY = KeyCode(2, 3)

    fun digitKey(digit: Int): KeyCode? =
        if (digit in 0..9) KeyCode(0, 48 + digit) else null

    fun baseUrl(ip: String, port: Int = PORT_PRIMARY): String =
        "https://${com.nic.lgpower.core.network.LanHostValidator.formatUrlHost(ip)}:$port"

    fun pairingStartJson(deviceId: String, deviceName: String = "TV Power"): String =
        JSONObject()
            .put("DEVICE_NAME", deviceName)
            .put("DEVICE_ID", deviceId)
            .toString()

    fun pairingCompleteJson(
        deviceId: String,
        challengeType: Int,
        reqToken: Long,
        pin: String,
    ): String =
        JSONObject()
            .put("DEVICE_ID", deviceId)
            .put("CHALLENGE_TYPE", challengeType)
            .put("RESPONSE_VALUE", pin.trim())
            .put("PAIRING_REQ_TOKEN", reqToken)
            .toString()

    fun keyCommandJson(key: KeyCode, action: String = "KEYPRESS"): String {
        val item = JSONObject()
            .put("CODESET", key.codeset)
            .put("CODE", key.code)
            .put("ACTION", action)
        return JSONObject()
            .put("KEYLIST", JSONArray().put(item))
            .toString()
    }

    fun switchInputJson(inputName: String, hashVal: Long): String =
        modifyStringSettingJson(inputName, hashVal)

    fun modifyStringSettingJson(value: String, hashVal: Long): String =
        JSONObject()
            .put("REQUEST", "MODIFY")
            .put("VALUE", value)
            .put("HASHVAL", hashVal)
            .toString()

    fun modifyIntSettingJson(value: Int, hashVal: Long): String =
        JSONObject()
            .put("REQUEST", "MODIFY")
            .put("VALUE", value)
            .put("HASHVAL", hashVal)
            .toString()

    /**
     * Builds the `/app/launch` JSON payload from an encoded [appSpec] (`"<namespace>:<appId>"`,
     * defaulting to namespace `2` when no colon is present).
     */
    fun launchAppJson(appSpec: String): String {
        val colon = appSpec.indexOf(':')
        val nameSpace = if (colon > 0) appSpec.substring(0, colon).toIntOrNull() ?: 2 else 2
        val appId = if (colon > 0) appSpec.substring(colon + 1) else appSpec
        val value = JSONObject()
            .put("APP_ID", appId)
            .put("NAME_SPACE", nameSpace)
            .put("MESSAGE", JSONObject.NULL)
        return JSONObject().put("VALUE", value).toString()
    }

    data class PairingChallenge(
        val challengeType: Int,
        val reqToken: Long,
    )

    data class VolumeState(
        val volume: Int,
        val muted: Boolean,
        val volumeHashVal: Long? = null,
    )

    data class SettingList(
        val currentValue: String?,
        val hashVal: Long?,
        val options: List<Pair<String, String>>,
    )

    fun isStatusSuccess(json: String): Boolean = runCatching {
        val status = JSONObject(json).optJSONObject("STATUS")
        status?.optString("RESULT").equals("SUCCESS", ignoreCase = true)
    }.getOrDefault(false)

    fun parsePairingStart(json: String): PairingChallenge? = runCatching {
        val root = JSONObject(json)
        if (!root.optJSONObject("STATUS")?.optString("RESULT").equals("SUCCESS", ignoreCase = true)) {
            return null
        }
        val item = root.optJSONObject("ITEM") ?: return null
        val reqToken = item.optLong("PAIRING_REQ_TOKEN", -1L)
        if (reqToken < 0L) return null
        val challengeType = item.optInt("CHALLENGE_TYPE", 1)
        PairingChallenge(challengeType = challengeType, reqToken = reqToken)
    }.getOrNull()

    fun parsePairingComplete(json: String): String? = runCatching {
        val root = JSONObject(json)
        if (!root.optJSONObject("STATUS")?.optString("RESULT").equals("SUCCESS", ignoreCase = true)) {
            return null
        }
        root.optJSONObject("ITEM")?.optString("AUTH_TOKEN")?.takeIf { it.isNotBlank() }
    }.getOrNull()

    /** Returns `true` if ON, `false` if standby/OFF, `null` if unparseable. */
    fun parsePowerMode(json: String): Boolean? = runCatching {
        val items = JSONObject(json).optJSONArray("ITEMS") ?: return null
        if (items.length() == 0) return null
        items.getJSONObject(0).optInt("VALUE", -1).let { v ->
            when (v) {
                1 -> true
                0 -> false
                else -> null
            }
        }
    }.getOrNull()

    fun parseHashVal(json: String): Long? = runCatching {
        val items = JSONObject(json).optJSONArray("ITEMS") ?: return null
        if (items.length() == 0) return null
        val obj = items.getJSONObject(0)
        if (obj.has("HASHVAL")) obj.optLong("HASHVAL") else null
    }.getOrNull()

    /**
     * Parses volume (0..100), mute state, and the volume `HASHVAL` from either
     * `/menu_native/dynamic/tv_settings/audio` (multi-item) or `.../audio/volume` (single-item).
     */
    fun parseVolumeState(json: String): VolumeState? = runCatching {
        val items = JSONObject(json).optJSONArray("ITEMS") ?: return@runCatching null
        var vol: Int? = null
        var volHash: Long? = null
        var muted = false
        for (i in 0 until items.length()) {
            val item = items.getJSONObject(i)
            val cname = item.optString("CNAME").lowercase()
            when {
                cname == "volume" || (items.length() == 1 && cname.isEmpty()) -> {
                    val v = item.optInt("VALUE", -1)
                    if (v in 0..100) {
                        vol = v
                        if (item.has("HASHVAL")) volHash = item.optLong("HASHVAL")
                    }
                }
                cname == "mute" -> {
                    val raw = item.opt("VALUE")
                    muted = when (raw) {
                        is Boolean -> raw
                        is Number -> raw.toInt() != 0
                        is String -> raw.equals("on", ignoreCase = true) ||
                            raw.equals("true", ignoreCase = true) ||
                            raw == "1"
                        else -> false
                    }
                }
            }
        }
        vol?.let { VolumeState(volume = it, muted = muted, volumeHashVal = volHash) }
    }.getOrNull()

    /**
     * Parses a `T_LIST_V1` setting (such as `picture_mode`, `speakers`, or `eq`) from either
     * a direct item endpoint or a parent category response (matched by [targetCname]).
     * Supports both string `ELEMENTS` (`["Standard","Game"]`) and object `ELEMENTS`
     * (`[{"NAME":"Game","VALUE":"Game"}]`).
     */
    fun parseSettingList(json: String, targetCname: String? = null): SettingList? = runCatching {
        val items = JSONObject(json).optJSONArray("ITEMS") ?: return@runCatching null
        var matched: JSONObject? = null
        for (i in 0 until items.length()) {
            val item = items.getJSONObject(i)
            val cname = item.optString("CNAME")
            if (targetCname == null || cname.equals(targetCname, ignoreCase = true)) {
                matched = item
                break
            }
        }
        val obj = matched ?: return@runCatching null
        val current = obj.optString("VALUE").trim().ifBlank { null }
        val hashVal = if (obj.has("HASHVAL")) obj.optLong("HASHVAL") else null
        val elements = obj.optJSONArray("ELEMENTS")
        val options = ArrayList<Pair<String, String>>()
        if (elements != null) {
            for (i in 0 until elements.length()) {
                val elem = elements.opt(i) ?: continue
                val pair = when (elem) {
                    is String -> elem.trim().takeIf { it.isNotEmpty() }?.let { it to it }
                    is JSONObject -> {
                        val value = elem.optString("VALUE").trim()
                            .ifBlank { elem.optString("NAME").trim() }
                        val label = elem.optString("NAME").trim().ifBlank { value }
                        if (value.isNotEmpty()) value to label else null
                    }
                    else -> null
                }
                if (pair != null && options.none { it.first == pair.first }) {
                    options.add(pair)
                }
            }
        }
        if (current != null && options.none { it.first.equals(current, ignoreCase = true) }) {
            options.add(current to current)
        }
        if (options.isEmpty() && current == null) return@runCatching null
        SettingList(currentValue = current, hashVal = hashVal, options = options)
    }.getOrNull()

    fun parseInputs(json: String): List<DeviceInputSource> = runCatching {
        val items = JSONObject(json).optJSONArray("ITEMS") ?: return emptyList()
        val out = ArrayList<DeviceInputSource>(items.length())
        for (i in 0 until items.length()) {
            val item = items.getJSONObject(i)
            val rawName = item.optString("NAME").trim()
            if (rawName.isEmpty()) continue
            val valueObj = item.optJSONObject("VALUE")
            val customName = valueObj?.optString("NAME")?.trim().orEmpty()
            val label = when {
                customName.isNotBlank() && !customName.equals(rawName, ignoreCase = true) ->
                    "$rawName ($customName)"
                else -> rawName
            }
            out.add(DeviceInputSource(id = rawName, label = label))
        }
        out
    }.getOrDefault(emptyList())

    fun parseDeviceName(json: String): String? = runCatching {
        val root = JSONObject(json)
        val direct = root.optString("NAME").trim()
        if (direct.isNotEmpty()) return direct
        val items = root.optJSONArray("ITEMS") ?: return null
        for (i in 0 until items.length()) {
            val item = items.getJSONObject(i)
            val cname = item.optString("CNAME")
            if (cname.equals("tv_name", ignoreCase = true) || cname.equals("name", ignoreCase = true)) {
                val v = item.optString("VALUE").trim()
                if (v.isNotEmpty()) return v
            }
        }
        null
    }.getOrNull()

    val DEFAULT_SHORTCUTS: List<DeviceApp> = listOf(
        DeviceApp("3:1", "Netflix"),
        DeviceApp("5:1", "YouTube"),
        DeviceApp("2:4", "Prime Video"),
        DeviceApp("4:75", "Disney+"),
    )

    val POPULAR_APPS: List<DeviceApp> = listOf(
        DeviceApp("3:1", "Netflix"),
        DeviceApp("5:1", "YouTube"),
        DeviceApp("5:3", "YouTube TV"),
        DeviceApp("2:4", "Prime Video"),
        DeviceApp("4:75", "Disney+"),
        DeviceApp("2:3", "Hulu"),
        DeviceApp("4:80", "Max"),
        DeviceApp("4:72", "Apple TV"),
        DeviceApp("4:78", "Peacock"),
        DeviceApp("2:37", "Paramount+"),
        DeviceApp("2:9", "Plex"),
        DeviceApp("4:27", "Tubi"),
        DeviceApp("2:65", "Pluto TV"),
    )
}
