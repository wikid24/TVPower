package com.nic.lgpower.devices.sony

import android.content.Context
import com.nic.lgpower.core.AppPrefs
import com.nic.lgpower.core.CommandResult
import com.nic.lgpower.core.DeviceApp
import com.nic.lgpower.core.DeviceInputSource
import com.nic.lgpower.core.TvStore
import com.nic.lgpower.core.network.AppHttp
import com.nic.lgpower.core.network.LanHostValidator
import com.nic.lgpower.core.network.WakeOnLan
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * Local-LAN Sony Bravia IP Control client (JSON-RPC + IRCC-IP on HTTP port 80 with Pre-Shared Key).
 *
 * Accepts an optional [pinnedTarget] for headless widget & overlay calls without mutating
 * active device prefs.
 */
class SonyClient(
    context: Context,
    private val pinnedTarget: TvStore.Tv? = null,
) {

    private val appContext = context.applicationContext
    private val prefs = AppPrefs.get(appContext)

    val tvIp: String get() = pinnedTarget?.ip ?: (prefs.getString(AppPrefs.KEY_TV_IP, "") ?: "")
    val tvMac: String get() = pinnedTarget?.mac ?: (prefs.getString(AppPrefs.KEY_TV_MAC, "") ?: "")
    val psk: String get() = pinnedTarget?.clientKey ?: (prefs.getString(AppPrefs.KEY_CLIENT_KEY, "") ?: "")

    companion object {
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
        private val XML_MEDIA = "text/xml; charset=utf-8".toMediaType()
        private const val MAX_BODY_BYTES = 512 * 1024
    }

    private fun lanClientFor(ip: String, timeoutMs: Long = 3_000L): OkHttpClient =
        AppHttp.lanClientFor(
            context = appContext,
            targetIp = ip,
            trustAll = false,
            connectTimeoutMs = timeoutMs,
            readTimeoutMs = timeoutMs + 1_000L,
        )

    private fun sanitizeHeader(raw: String): String =
        raw.trim().filter { it.code in 0x21..0x7E }

    private fun postRpc(
        service: String,
        body: String,
        ip: String = tvIp,
        key: String = psk,
        timeoutMs: Long = 3_000L,
    ): Pair<Int, String?> {
        if (ip.isBlank() || !LanHostValidator.isPrivateLanHost(ip)) return -1 to null
        return runCatching {
            val rb = Request.Builder()
                .url(SonyProto.serviceUrl(ip, service))
                .post(body.toRequestBody(JSON_MEDIA))
            val safeKey = sanitizeHeader(key)
            if (safeKey.isNotEmpty()) rb.header("X-Auth-PSK", safeKey)
            lanClientFor(ip, timeoutMs).newCall(rb.build()).execute().use { resp ->
                resp.code to AppHttp.readBoundedUtf8(resp.body, MAX_BODY_BYTES)
            }
        }.getOrDefault(-1 to null)
    }

    fun sendIrcc(irccCode: String, ip: String = tvIp, key: String = psk): CommandResult {
        if (ip.isBlank() || !LanHostValidator.isPrivateLanHost(ip)) {
            return CommandResult.Error("No Sony TV IP configured")
        }
        return runCatching {
            val rb = Request.Builder()
                .url(SonyProto.serviceUrl(ip, "IRCC"))
                .header("SOAPACTION", SonyProto.SOAP_ACTION_IRCC)
                .post(SonyProto.buildIrccEnvelope(irccCode).toRequestBody(XML_MEDIA))
            val safeKey = sanitizeHeader(key)
            if (safeKey.isNotEmpty()) rb.header("X-Auth-PSK", safeKey)
            lanClientFor(ip).newCall(rb.build()).execute().use { resp ->
                when {
                    resp.isSuccessful -> CommandResult.Success
                    resp.code == 401 || resp.code == 403 -> CommandResult.NeedsPairing
                    else -> CommandResult.Error("Sony TV rejected command (HTTP ${resp.code})")
                }
            }
        }.getOrElse { e ->
            CommandResult.Error(e.message ?: "Could not reach Sony TV")
        }
    }

    /** Returns `true` if active, `false` if standby, `null` if unreachable or auth rejected. */
    fun getPowerStatus(ip: String = tvIp, key: String = psk): Boolean? {
        val (code, text) = postRpc("system", SonyProto.getPowerStatusJson(), ip, key, timeoutMs = 1_800L)
        if (code !in 200..299 || text == null) return null
        return SonyProto.parsePowerStatus(text)
    }

    /** Verifies IP + Pre-Shared Key and returns [SonyProto.SystemInfo] on success. */
    internal fun verifyConnection(ip: String, key: String): Pair<SonyProto.SystemInfo?, String?> {
        if (!LanHostValidator.isPrivateLanHost(ip)) return null to "Invalid TV IP address"
        val (code, text) = postRpc("system", SonyProto.getSystemInformationJson(), ip, key, timeoutMs = 3_000L)
        return when {
            code == 401 || code == 403 ->
                null to "Pre-Shared Key rejected — check Settings › Network › IP Control › Pre-Shared Key"
            code in 200..299 && text != null -> {
                val info = SonyProto.parseSystemInfo(text)
                if (info != null) info to null
                else null to "TV replied, but IP Control returned an error"
            }
            else -> null to "Could not reach Sony TV — make sure IP Control is enabled"
        }
    }

    fun togglePower(ip: String = tvIp, mac: String = tvMac, key: String = psk): CommandResult {
        val powerOn = getPowerStatus(ip, key)
        if (powerOn == null) {
            val wolOk = mac.isNotBlank() && WakeOnLan.send(appContext, ip, mac)
            val (code, text) = postRpc("system", SonyProto.setPowerStatusJson(true), ip, key)
            return when {
                code in 200..299 && text != null && !SonyProto.hasRpcError(text) -> CommandResult.Success
                wolOk -> CommandResult.Success
                code == 401 || code == 403 -> CommandResult.NeedsPairing
                else -> CommandResult.Error("Could not wake Sony TV")
            }
        }
        val targetOn = !powerOn
        if (targetOn && mac.isNotBlank()) {
            WakeOnLan.send(appContext, ip, mac)
        }
        val (code, text) = postRpc("system", SonyProto.setPowerStatusJson(targetOn), ip, key)
        return when {
            code in 200..299 && text != null && !SonyProto.hasRpcError(text) -> CommandResult.Success
            code == 401 || code == 403 -> CommandResult.NeedsPairing
            else -> sendIrcc(SonyProto.IRCC_POWER, ip, key)
        }
    }

    internal fun getVolumeState(ip: String = tvIp, key: String = psk): SonyProto.VolumeState? {
        val (code, text) = postRpc("audio", SonyProto.getVolumeInformationJson(), ip, key, timeoutMs = 1_800L)
        if (code !in 200..299 || text == null) return null
        return SonyProto.parseVolumeState(text)
    }

    fun setVolume(level: Int, ip: String = tvIp, key: String = psk): CommandResult {
        val clamped = level.coerceIn(0, 100)
        val (code, text) = postRpc("audio", SonyProto.setAudioVolumeJson(clamped.toString()), ip, key)
        return mapRpcResult(code, text, "Could not set volume")
    }

    fun stepVolume(delta: Int, ip: String = tvIp, key: String = psk): CommandResult {
        val token = if (delta >= 0) "+${delta.coerceAtLeast(1)}" else "${delta.coerceAtMost(-1)}"
        val (code, text) = postRpc("audio", SonyProto.setAudioVolumeJson(token), ip, key)
        if (code in 200..299 && text != null && !SonyProto.hasRpcError(text)) return CommandResult.Success
        return sendIrcc(if (delta >= 0) SonyProto.IRCC_VOL_UP else SonyProto.IRCC_VOL_DOWN, ip, key)
    }

    fun toggleMute(ip: String = tvIp, key: String = psk): CommandResult {
        val current = getVolumeState(ip, key)
        if (current != null) {
            val (code, text) = postRpc("audio", SonyProto.setAudioMuteJson(!current.muted), ip, key)
            if (code in 200..299 && text != null && !SonyProto.hasRpcError(text)) return CommandResult.Success
        }
        return sendIrcc(SonyProto.IRCC_MUTE, ip, key)
    }

    internal fun getSoundOutputs(ip: String = tvIp, key: String = psk): List<SonyProto.SoundOutputOption> {
        val (code, text) = postRpc("audio", SonyProto.getSoundSettingsJson(), ip, key, timeoutMs = 2_500L)
        val parsed = if (code in 200..299 && text != null) SonyProto.parseSoundOutputOptions(text) else emptyList()
        if (parsed.isNotEmpty()) return parsed
        return listOf(
            SonyProto.SoundOutputOption("speaker", SonyProto.defaultOutputLabel("speaker"), false),
            SonyProto.SoundOutputOption("audioSystem", SonyProto.defaultOutputLabel("audioSystem"), false),
        )
    }

    fun setSoundOutput(value: String, ip: String = tvIp, key: String = psk): CommandResult {
        val (code, text) = postRpc("audio", SonyProto.setSoundSettingsJson(value), ip, key)
        return mapRpcResult(code, text, "Could not switch audio output")
    }

    /** Returns `true` when Sony Power Saving is currently in `"pictureOff"` (screen blanked). */
    fun isScreenOff(ip: String = tvIp, key: String = psk): Boolean? {
        val (code, text) = postRpc("system", SonyProto.getPowerSavingModeJson(), ip, key, timeoutMs = 1_800L)
        if (code !in 200..299 || text == null) return null
        return SonyProto.parsePowerSavingMode(text)?.equals("pictureOff", ignoreCase = true)
    }

    /** Turns the panel off while keeping audio active (`"pictureOff"`), or restores normal display (`"off"`). */
    fun setScreenOff(off: Boolean, ip: String = tvIp, key: String = psk): CommandResult {
        val mode = if (off) "pictureOff" else "off"
        val (code, text) = postRpc("system", SonyProto.setPowerSavingModeJson(mode), ip, key)
        return mapRpcResult(code, text, if (off) "Could not turn off screen" else "Could not turn on screen")
    }

    fun listInputs(ip: String = tvIp, key: String = psk): List<DeviceInputSource> {
        val (code, text) = postRpc("avContent", SonyProto.getExternalInputsJson(), ip, key, timeoutMs = 2_500L)
        if (code !in 200..299 || text == null) return emptyList()
        return SonyProto.parseExternalInputs(text)
    }

    fun switchInput(uri: String, ip: String = tvIp, key: String = psk): CommandResult {
        val (code, text) = postRpc("avContent", SonyProto.setPlayContentJson(uri), ip, key)
        return mapRpcResult(code, text, "Could not switch input")
    }

    /** Switches a linked Sony Bravia TV to the requested HDMI port (used by PC Auto-HDMI). */
    fun switchInputForLinkedTv(ip: String, key: String, hdmiId: String): CommandResult {
        val portNum = Regex("(\\d+)").find(hdmiId)?.groupValues?.getOrNull(1)
        val uri = if (hdmiId.startsWith("extInput:", ignoreCase = true)) {
            hdmiId
        } else if (portNum != null) {
            "extInput:hdmi?port=$portNum"
        } else {
            return sendIrcc(SonyProto.IRCC_INPUT, ip, key)
        }
        return switchInput(uri, ip, key)
    }

    fun listApps(ip: String = tvIp, key: String = psk): Pair<List<DeviceApp>, String?> {
        val (code, text) = postRpc("appControl", SonyProto.getApplicationListJson(), ip, key, timeoutMs = 4_000L)
        return when {
            code == 401 || code == 403 -> emptyList<DeviceApp>() to "Check Pre-Shared Key on Sony TV"
            code in 200..299 && text != null -> SonyProto.parseApplications(text) to null
            else -> emptyList<DeviceApp>() to "Could not load apps from Sony TV"
        }
    }

    fun launchApp(uri: String, ip: String = tvIp, key: String = psk): CommandResult {
        val (code, text) = postRpc("appControl", SonyProto.setActiveAppJson(uri), ip, key)
        return mapRpcResult(code, text, "Could not launch app")
    }

    fun sendText(text: String, ip: String = tvIp, key: String = psk): CommandResult {
        if (text.isEmpty()) return CommandResult.Success
        val (code, body) = postRpc("appControl", SonyProto.setTextFormJson(text), ip, key)
        return mapRpcResult(code, body, "Could not send text (open a search field on TV first)")
    }

    fun loadShortcuts(deviceId: String? = pinnedTarget?.id): List<DeviceApp> {
        val key = if (deviceId != null) TvStore.shortcutsKeyFor(deviceId) else TvStore.shortcutsKey(prefs)
        return com.nic.lgpower.devices.common.DeviceShortcutStore.loadForKey(prefs, key)
    }

    fun saveShortcuts(apps: List<DeviceApp>) {
        val key = pinnedTarget?.let { TvStore.shortcutsKeyFor(it.id) } ?: TvStore.shortcutsKey(prefs)
        com.nic.lgpower.devices.common.DeviceShortcutStore.saveForKey(prefs, key, apps)
    }

    private fun mapRpcResult(code: Int, text: String?, fallbackMsg: String): CommandResult = when {
        code in 200..299 && text != null && !SonyProto.hasRpcError(text) -> CommandResult.Success
        code == 401 || code == 403 -> CommandResult.NeedsPairing
        code < 0 -> CommandResult.Error("Could not reach Sony TV")
        else -> CommandResult.Error(fallbackMsg)
    }
}
