package com.nic.lgpower.devices.vizio

import android.content.Context
import com.nic.lgpower.core.AppPrefs
import com.nic.lgpower.core.CommandResult
import com.nic.lgpower.core.DeviceApp
import com.nic.lgpower.core.DeviceInputSource
import com.nic.lgpower.core.TvStore
import com.nic.lgpower.core.network.AppHttp
import com.nic.lgpower.core.network.LanHostValidator
import com.nic.lgpower.core.network.WakeOnLan
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * Local-LAN Vizio SmartCast TV HTTPS REST client (port 7345 primary, automatic 9000 fallback).
 *
 * Accepts an optional [pinnedTarget] for headless widget & overlay calls without mutating
 * active device prefs.
 */
class VizioClient(
    context: Context,
    private val pinnedTarget: TvStore.Tv? = null,
) {

    private val appContext = context.applicationContext
    private val prefs = AppPrefs.get(appContext)

    val tvIp: String get() = pinnedTarget?.ip ?: (prefs.getString(AppPrefs.KEY_TV_IP, "") ?: "")
    val tvMac: String get() = pinnedTarget?.mac ?: (prefs.getString(AppPrefs.KEY_TV_MAC, "") ?: "")
    val authToken: String get() = pinnedTarget?.clientKey ?: (prefs.getString(AppPrefs.KEY_CLIENT_KEY, "") ?: "")

    companion object {
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
        private const val MAX_JSON_BYTES = 256 * 1024
        private const val PREF_PAIR_DEVICE_ID = "vizio_pair_device_id"
        private val portCache = ConcurrentHashMap<String, Int>()
    }

    private fun lanClientFor(ip: String, timeoutMs: Long = 3_000L): OkHttpClient =
        AppHttp.lanClientFor(
            context = appContext,
            targetIp = ip,
            trustAll = true,
            connectTimeoutMs = timeoutMs,
            readTimeoutMs = timeoutMs + 1_000L,
        )

    private fun pairDeviceId(): String {
        val existing = prefs.getString(PREF_PAIR_DEVICE_ID, null)
        if (!existing.isNullOrBlank()) return existing
        val created = "tvpower-${UUID.randomUUID().toString().take(8)}"
        prefs.edit().putString(PREF_PAIR_DEVICE_ID, created).apply()
        return created
    }

    private fun resolvedPort(ip: String): Int = portCache[ip] ?: VizioProto.PORT_PRIMARY

    private fun executeRequest(
        ip: String,
        path: String,
        method: String,
        jsonBody: String? = null,
        token: String = authToken,
        timeoutMs: Long = 3_000L,
    ): Pair<Int, String?> {
        if (ip.isBlank() || !LanHostValidator.isPrivateLanHost(ip)) {
            return -1 to null
        }
        val firstPort = resolvedPort(ip)
        val ports = if (firstPort == VizioProto.PORT_PRIMARY) {
            intArrayOf(VizioProto.PORT_PRIMARY, VizioProto.PORT_LEGACY)
        } else {
            intArrayOf(VizioProto.PORT_LEGACY, VizioProto.PORT_PRIMARY)
        }
        val client = lanClientFor(ip, timeoutMs)
        for (port in ports) {
            try {
                val rb = Request.Builder().url("${VizioProto.baseUrl(ip, port)}$path")
                val safeToken = token.trim().filter { it.code in 0x21..0x7E }
                if (safeToken.isNotEmpty()) rb.header("AUTH", safeToken)
                if (method == "PUT") {
                    rb.put((jsonBody ?: "{}").toRequestBody(JSON_MEDIA))
                } else {
                    rb.get()
                }
                client.newCall(rb.build()).execute().use { resp ->
                    portCache[ip] = port
                    val text = AppHttp.readBoundedUtf8(resp.body, MAX_JSON_BYTES)
                    return resp.code to text
                }
            } catch (_: Exception) {
                // Try fallback port on connect error
            }
        }
        return -1 to null
    }

    /** Step 1 of SmartCast PIN pairing: triggers the 4-digit PIN overlay on the Vizio TV. */
    internal fun startPairing(ip: String): Pair<VizioProto.PairingChallenge?, String?> {
        if (!LanHostValidator.isPrivateLanHost(ip)) return null to "Invalid TV IP address"
        val body = VizioProto.pairingStartJson(pairDeviceId())
        val (code, text) = executeRequest(ip, "/pairing/start", "PUT", body, token = "", timeoutMs = 4_000L)
        if (code < 0 || text == null) return null to "Could not reach Vizio TV on port 7345"
        val challenge = VizioProto.parsePairingStart(text)
            ?: return null to "Vizio TV rejected pairing start (make sure TV is powered on)"
        return challenge to null
    }

    /** Step 2 of SmartCast PIN pairing: submits the 4-digit PIN and returns the persistent AUTH token. */
    internal fun completePairing(
        ip: String,
        challenge: VizioProto.PairingChallenge,
        pin: String,
    ): Pair<String?, String?> {
        if (!LanHostValidator.isPrivateLanHost(ip)) return null to "Invalid TV IP address"
        val body = VizioProto.pairingCompleteJson(pairDeviceId(), challenge.challengeType, challenge.reqToken, pin)
        val (code, text) = executeRequest(ip, "/pairing/pair", "PUT", body, token = "", timeoutMs = 4_000L)
        if (code < 0 || text == null) return null to "Could not reach Vizio TV"
        val token = VizioProto.parsePairingComplete(text)
            ?: return null to "Incorrect PIN — check the 4-digit code shown on your TV"
        return token to null
    }

    /** Returns `true` if ON, `false` if standby, `null` if unreachable. */
    fun probePowerMode(ip: String = tvIp, token: String = authToken): Boolean? {
        val (code, text) = executeRequest(ip, "/state/device/power_mode", "GET", token = token, timeoutMs = 1_800L)
        if (code !in 200..299 || text == null) return null
        return VizioProto.parsePowerMode(text)
    }

    internal fun getVolumeState(ip: String = tvIp, token: String = authToken): VizioProto.VolumeState? {
        val (code, text) = executeRequest(
            ip,
            "/menu_native/dynamic/tv_settings/audio",
            "GET",
            token = token,
            timeoutMs = 2_000L,
        )
        if (code in 200..299 && text != null) {
            VizioProto.parseVolumeState(text)?.let { return it }
        }
        val (vCode, vText) = executeRequest(
            ip,
            "/menu_native/dynamic/tv_settings/audio/volume",
            "GET",
            token = token,
            timeoutMs = 2_000L,
        )
        if (vCode !in 200..299 || vText == null) return null
        return VizioProto.parseVolumeState(vText)
    }

    fun setVolume(level: Int, ip: String = tvIp, token: String = authToken): CommandResult {
        if (ip.isBlank() || !LanHostValidator.isPrivateLanHost(ip)) {
            return CommandResult.Error("No Vizio TV IP configured")
        }
        val clamped = level.coerceIn(0, 100)
        val (hCode, hText) = executeRequest(
            ip,
            "/menu_native/dynamic/tv_settings/audio/volume",
            "GET",
            token = token,
            timeoutMs = 2_000L,
        )
        if (hCode == 401 || hCode == 403) return CommandResult.NeedsPairing
        val hashVal = hText?.let { VizioProto.parseHashVal(it) }
            ?: return CommandResult.Error("Could not read Vizio volume")
        val (code, text) = executeRequest(
            ip,
            "/menu_native/dynamic/tv_settings/audio/volume",
            "PUT",
            VizioProto.modifyIntSettingJson(clamped, hashVal),
            token = token,
        )
        return when {
            code in 200..299 && text != null && VizioProto.isStatusSuccess(text) -> CommandResult.Success
            code == 401 || code == 403 -> CommandResult.NeedsPairing
            else -> CommandResult.Error("Could not set Vizio volume")
        }
    }

    internal fun getPictureModes(ip: String = tvIp, token: String = authToken): VizioProto.SettingList? {
        val (code, text) = executeRequest(
            ip,
            "/menu_native/dynamic/tv_settings/picture/picture_mode",
            "GET",
            token = token,
            timeoutMs = 2_500L,
        )
        if (code in 200..299 && text != null) {
            VizioProto.parseSettingList(text, targetCname = "picture_mode")?.let { return it }
            VizioProto.parseSettingList(text)?.let { return it }
        }
        return null
    }

    fun setPictureMode(mode: String, ip: String = tvIp, token: String = authToken): CommandResult =
        modifyStringSetting(
            path = "/menu_native/dynamic/tv_settings/picture/picture_mode",
            value = mode,
            errorMsg = "Could not set Vizio picture mode",
            ip = ip,
            token = token,
        )

    internal data class SoundContext(
        val speakers: VizioProto.SettingList?,
        val eq: VizioProto.SettingList?,
    )

    internal fun getSoundContext(ip: String = tvIp, token: String = authToken): SoundContext {
        val (code, text) = executeRequest(
            ip,
            "/menu_native/dynamic/tv_settings/audio",
            "GET",
            token = token,
            timeoutMs = 2_500L,
        )
        var speakers = if (code in 200..299 && text != null) {
            VizioProto.parseSettingList(text, targetCname = "speakers")
        } else null
        var eq = if (code in 200..299 && text != null) {
            VizioProto.parseSettingList(text, targetCname = "eq")
        } else null
        if (speakers == null) {
            val (sCode, sText) = executeRequest(
                ip,
                "/menu_native/dynamic/tv_settings/audio/speakers",
                "GET",
                token = token,
                timeoutMs = 2_000L,
            )
            if (sCode in 200..299 && sText != null) {
                speakers = VizioProto.parseSettingList(sText)
            }
        }
        if (eq == null) {
            val (eCode, eText) = executeRequest(
                ip,
                "/menu_native/dynamic/tv_settings/audio/eq",
                "GET",
                token = token,
                timeoutMs = 2_000L,
            )
            if (eCode in 200..299 && eText != null) {
                eq = VizioProto.parseSettingList(eText)
            }
        }
        return SoundContext(speakers = speakers, eq = eq)
    }

    fun setAudioSpeakers(value: String, ip: String = tvIp, token: String = authToken): CommandResult =
        modifyStringSetting(
            path = "/menu_native/dynamic/tv_settings/audio/speakers",
            value = value,
            errorMsg = "Could not change Vizio audio output",
            ip = ip,
            token = token,
        )

    fun setSoundMode(mode: String, ip: String = tvIp, token: String = authToken): CommandResult =
        modifyStringSetting(
            path = "/menu_native/dynamic/tv_settings/audio/eq",
            value = mode,
            errorMsg = "Could not change Vizio sound mode",
            ip = ip,
            token = token,
        )

    private fun modifyStringSetting(
        path: String,
        value: String,
        errorMsg: String,
        ip: String = tvIp,
        token: String = authToken,
    ): CommandResult {
        if (ip.isBlank() || !LanHostValidator.isPrivateLanHost(ip)) {
            return CommandResult.Error("No Vizio TV IP configured")
        }
        val (hCode, hText) = executeRequest(ip, path, "GET", token = token, timeoutMs = 2_500L)
        if (hCode == 401 || hCode == 403) return CommandResult.NeedsPairing
        val hashVal = hText?.let { VizioProto.parseHashVal(it) }
            ?: return CommandResult.Error(errorMsg)
        val (code, text) = executeRequest(
            ip,
            path,
            "PUT",
            VizioProto.modifyStringSettingJson(value, hashVal),
            token = token,
        )
        return when {
            code in 200..299 && text != null && VizioProto.isStatusSuccess(text) -> CommandResult.Success
            code == 401 || code == 403 -> CommandResult.NeedsPairing
            else -> CommandResult.Error(errorMsg)
        }
    }

    internal fun sendKey(key: VizioProto.KeyCode, ip: String = tvIp, token: String = authToken): CommandResult {
        if (ip.isBlank() || !LanHostValidator.isPrivateLanHost(ip)) {
            return CommandResult.Error("No Vizio TV IP configured")
        }
        val (code, text) = executeRequest(ip, "/key_command/", "PUT", VizioProto.keyCommandJson(key), token)
        return when {
            code in 200..299 && text != null && VizioProto.isStatusSuccess(text) -> CommandResult.Success
            code == 401 || code == 403 -> CommandResult.NeedsPairing
            code in 200..299 && text != null && text.contains("REQUIRES_PAIRING", ignoreCase = true) ->
                CommandResult.NeedsPairing
            code < 0 -> CommandResult.Error("Could not reach Vizio TV")
            else -> CommandResult.Error("Vizio TV rejected command (HTTP $code)")
        }
    }

    fun togglePower(ip: String = tvIp, mac: String = tvMac, token: String = authToken): CommandResult {
        val powerOn = probePowerMode(ip, token)
        if (powerOn == null) {
            val wolOk = mac.isNotBlank() && WakeOnLan.send(appContext, ip, mac)
            val keyRes = sendKey(VizioProto.KEY_POWER_ON, ip, token)
            return if (keyRes is CommandResult.Success || wolOk) CommandResult.Success else keyRes
        }
        return if (powerOn) {
            sendKey(VizioProto.KEY_POWER_OFF, ip, token)
        } else {
            val wolOk = mac.isNotBlank() && WakeOnLan.send(appContext, ip, mac)
            val keyRes = sendKey(VizioProto.KEY_POWER_ON, ip, token)
            if (keyRes is CommandResult.Success || wolOk) CommandResult.Success else keyRes
        }
    }

    fun listInputs(ip: String = tvIp, token: String = authToken): List<DeviceInputSource> {
        val (code, text) = executeRequest(
            ip,
            "/menu_native/dynamic/tv_settings/devices/name_input",
            "GET",
            token = token,
            timeoutMs = 2_500L,
        )
        if (code !in 200..299 || text == null) return emptyList()
        return VizioProto.parseInputs(text)
    }

    fun switchInput(inputName: String, ip: String = tvIp, token: String = authToken): CommandResult {
        if (ip.isBlank() || !LanHostValidator.isPrivateLanHost(ip)) {
            return CommandResult.Error("No Vizio TV IP configured")
        }
        val (hCode, hText) = executeRequest(
            ip,
            "/menu_native/dynamic/tv_settings/devices/current_input",
            "GET",
            token = token,
            timeoutMs = 2_500L,
        )
        if (hCode == 401 || hCode == 403) return CommandResult.NeedsPairing
        val hashVal = hText?.let { VizioProto.parseHashVal(it) }
            ?: return CommandResult.Error("Could not read current Vizio input")
        val (code, text) = executeRequest(
            ip,
            "/menu_native/dynamic/tv_settings/devices/current_input",
            "PUT",
            VizioProto.switchInputJson(inputName, hashVal),
            token = token,
        )
        return when {
            code in 200..299 && text != null && VizioProto.isStatusSuccess(text) -> CommandResult.Success
            code == 401 || code == 403 -> CommandResult.NeedsPairing
            else -> CommandResult.Error("Could not switch Vizio input")
        }
    }

    /** Switches a linked Vizio TV to the requested HDMI input (used by PC Auto-HDMI). */
    fun switchInputForLinkedTv(ip: String, token: String, hdmiId: String): CommandResult {
        // Normalize "HDMI_1" -> "HDMI-1" if needed, or match against live inputs
        val live = listInputs(ip, token)
        val normalized = hdmiId.replace('_', '-')
        val matched = live.firstOrNull {
            it.id.equals(hdmiId, ignoreCase = true) ||
                it.id.equals(normalized, ignoreCase = true) ||
                it.label.contains(normalized, ignoreCase = true)
        }?.id ?: normalized
        return switchInput(matched, ip, token)
    }

    fun launchApp(appSpec: String, ip: String = tvIp, token: String = authToken): CommandResult {
        if (ip.isBlank() || !LanHostValidator.isPrivateLanHost(ip)) {
            return CommandResult.Error("No Vizio TV IP configured")
        }
        val (code, text) = executeRequest(
            ip,
            "/app/launch",
            "PUT",
            VizioProto.launchAppJson(appSpec),
            token = token,
        )
        return when {
            code in 200..299 && text != null && VizioProto.isStatusSuccess(text) -> CommandResult.Success
            code == 401 || code == 403 -> CommandResult.NeedsPairing
            code < 0 -> CommandResult.Error("Could not reach Vizio TV")
            else -> CommandResult.Error("Could not launch app on Vizio TV")
        }
    }

    fun loadShortcuts(deviceId: String? = pinnedTarget?.id): List<DeviceApp> {
        val key = if (deviceId != null) TvStore.shortcutsKeyFor(deviceId) else TvStore.shortcutsKey(prefs)
        if (!prefs.contains(key)) return VizioProto.DEFAULT_SHORTCUTS
        return com.nic.lgpower.devices.common.DeviceShortcutStore.loadForKey(prefs, key)
    }

    fun saveShortcuts(apps: List<DeviceApp>) {
        val key = pinnedTarget?.let { TvStore.shortcutsKeyFor(it.id) } ?: TvStore.shortcutsKey(prefs)
        com.nic.lgpower.devices.common.DeviceShortcutStore.saveForKey(prefs, key, apps)
    }
}
