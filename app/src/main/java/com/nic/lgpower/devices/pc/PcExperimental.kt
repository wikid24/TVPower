package com.nic.lgpower.devices.pc

import android.content.Context
import android.content.SharedPreferences
import com.nic.lgpower.core.AppExecutors
import com.nic.lgpower.core.CommandResult
import com.nic.lgpower.core.TvStore
import com.nic.lgpower.devices.androidtv.ShieldClient
import com.nic.lgpower.devices.androidtv.ShieldProto
import com.nic.lgpower.devices.roku.RokuClient
import com.nic.lgpower.devices.samsung.SamsungTvClient
import com.nic.lgpower.devices.webos.WebOsClient

/**
 * Per-PC extended features:
 * - Graduated (standard): Linked TV + HDMI Input auto-switch, and PC Apps & Steam Games picker.
 * - Experimental (opt-in): Shield-style Couch Remote layout toggle for PCs.
 */
object PcExperimental {

    private const val PREF_EXP_ENABLED = "exp_pc_enabled_"
    private const val PREF_COUCH_MODE = "exp_pc_couch_mode_"
    private const val PREF_LINKED_TV_ID = "exp_pc_linked_tv_"
    private const val PREF_LINKED_HDMI = "exp_pc_linked_hdmi_"
    private const val PREF_AUTO_HDMI = "exp_pc_auto_hdmi_"

    val DEFAULT_HDMI_INPUTS: List<Pair<String, String>> = listOf(
        "HDMI_1" to "HDMI 1",
        "HDMI_2" to "HDMI 2",
        "HDMI_3" to "HDMI 3",
        "HDMI_4" to "HDMI 4",
    )

    fun isExperimentalEnabled(prefs: SharedPreferences, pcId: String? = TvStore.activeId(prefs)): Boolean {
        val id = pcId ?: return false
        return prefs.getBoolean("$PREF_EXP_ENABLED$id", false)
    }

    fun setExperimentalEnabled(prefs: SharedPreferences, pcId: String, enabled: Boolean) {
        prefs.edit().putBoolean("$PREF_EXP_ENABLED$pcId", enabled).apply()
    }

    fun isCouchMode(prefs: SharedPreferences, pcId: String? = TvStore.activeId(prefs)): Boolean {
        val id = pcId ?: return false
        if (!isExperimentalEnabled(prefs, id)) return false
        return prefs.getBoolean("$PREF_COUCH_MODE$id", false)
    }

    fun setCouchMode(prefs: SharedPreferences, pcId: String, enabled: Boolean) {
        prefs.edit().putBoolean("$PREF_COUCH_MODE$pcId", enabled).apply()
    }

    fun getLinkedTvId(prefs: SharedPreferences, pcId: String? = TvStore.activeId(prefs)): String? {
        val id = pcId ?: return null
        return prefs.getString("$PREF_LINKED_TV_ID$id", null)?.takeIf { it.isNotBlank() }
    }

    fun setLinkedTvId(prefs: SharedPreferences, pcId: String, tvId: String?) {
        val ed = prefs.edit()
        if (tvId.isNullOrBlank()) ed.remove("$PREF_LINKED_TV_ID$pcId")
        else ed.putString("$PREF_LINKED_TV_ID$pcId", tvId)
        ed.apply()
    }

    fun getLinkedHdmiInput(prefs: SharedPreferences, pcId: String? = TvStore.activeId(prefs)): String {
        val id = pcId ?: return "HDMI_1"
        return prefs.getString("$PREF_LINKED_HDMI$id", null)?.takeIf { it.isNotBlank() } ?: "HDMI_1"
    }

    fun setLinkedHdmiInput(prefs: SharedPreferences, pcId: String, hdmiId: String) {
        prefs.edit().putString("$PREF_LINKED_HDMI$pcId", hdmiId).apply()
    }

    fun isAutoSwitchHdmi(prefs: SharedPreferences, pcId: String? = TvStore.activeId(prefs)): Boolean {
        val id = pcId ?: return false
        return prefs.getBoolean("$PREF_AUTO_HDMI$id", false)
    }

    fun setAutoSwitchHdmi(prefs: SharedPreferences, pcId: String, enabled: Boolean) {
        prefs.edit().putBoolean("$PREF_AUTO_HDMI$pcId", enabled).apply()
    }

    fun removeForDevice(prefs: SharedPreferences, deviceId: String) {
        prefs.edit()
            .remove("$PREF_EXP_ENABLED$deviceId")
            .remove("$PREF_COUCH_MODE$deviceId")
            .remove("$PREF_LINKED_TV_ID$deviceId")
            .remove("$PREF_LINKED_HDMI$deviceId")
            .remove("$PREF_AUTO_HDMI$deviceId")
            .apply()
    }

    /** Returns all saved TVs that can be linked as a PC's display target. */
    fun linkableTvs(prefs: SharedPreferences): List<TvStore.Tv> =
        TvStore.list(prefs).filter { com.nic.lgpower.core.DeviceCapabilities.forDevice(it).supportsAutoHdmiTarget }

    /** Returns input choices for [tv], using LG webOS cached custom labels when available. */
    fun inputChoicesForTv(context: Context, tv: TvStore.Tv?): List<Pair<String, String>> {
        if (tv != null && TvStore.isLgTv(tv)) {
            val cached = WebOsClient(context).cachedInputsForTv(tv.id)
            if (cached.isNotEmpty()) {
                return cached.map { it.id to if (it.label == it.id) it.label else "${it.id.replace('_', ' ')} · ${it.label}" }
            }
        }
        return DEFAULT_HDMI_INPUTS
    }

    fun hdmiLabel(inputId: String): String =
        inputId.replace("_", " ").replaceFirstChar { it.uppercase() }

    /**
     * Switches the linked TV for [pcId] to its configured HDMI input on a background thread.
     * On LG webOS, checks the active input first and skips switching if already on that HDMI port.
     * [onDone] receives `(ok, switched, message)` where `switched == false` with `ok == true`
     * means the TV was already on that HDMI input.
     */
    fun switchLinkedTvIfConfigured(
        context: Context,
        prefs: SharedPreferences,
        pcId: String?,
        onDone: ((ok: Boolean, switched: Boolean, message: String) -> Unit)? = null,
    ) {
        val id = pcId ?: return
        val linkedTvId = getLinkedTvId(prefs, id) ?: return
        val linkedTv = TvStore.list(prefs).firstOrNull { it.id == linkedTvId } ?: return
        val hdmiId = getLinkedHdmiInput(prefs, id)
        val appCtx = context.applicationContext

        AppExecutors.io {
            val (ok, switched, msg) = when {
                TvStore.isLgTv(linkedTv) -> {
                    val (res, alreadyOn) = WebOsClient(appCtx).switchInputForLinkedTv(linkedTv.ip, linkedTv.clientKey, hdmiId)
                    when (res) {
                        is WebOsClient.Result.Success ->
                            if (alreadyOn) Triple(true, false, "${linkedTv.name} is already on ${hdmiLabel(hdmiId)}")
                            else Triple(true, true, "Switched ${linkedTv.name} to ${hdmiLabel(hdmiId)}")
                        is WebOsClient.Result.NeedsPairing -> Triple(false, false, "${linkedTv.name} needs pairing")
                        is WebOsClient.Result.Error -> Triple(false, false, res.message)
                    }
                }
                TvStore.isSamsung(linkedTv) -> {
                    val key = when (hdmiId.uppercase()) {
                        "HDMI_1" -> "KEY_HDMI1"
                        "HDMI_2" -> "KEY_HDMI2"
                        "HDMI_3" -> "KEY_HDMI3"
                        "HDMI_4" -> "KEY_HDMI4"
                        else -> "KEY_HDMI"
                    }
                    // Best-effort Samsung discrete HDMI switch via WebSocket
                    val okSend = SamsungTvClient(appCtx).sendKeyToTarget(linkedTv.ip, linkedTv.clientKey, key)
                    if (okSend) Triple(true, true, "Sent ${hdmiLabel(hdmiId)} to ${linkedTv.name}")
                    else Triple(false, false, "Could not reach ${linkedTv.name}")
                }
                TvStore.isAndroidTv(linkedTv) -> {
                    val keyCode = when (hdmiId.uppercase()) {
                        "HDMI_1" -> ShieldProto.KEYCODE_TV_INPUT_HDMI_1
                        "HDMI_2" -> ShieldProto.KEYCODE_TV_INPUT_HDMI_2
                        "HDMI_3" -> ShieldProto.KEYCODE_TV_INPUT_HDMI_3
                        "HDMI_4" -> ShieldProto.KEYCODE_TV_INPUT_HDMI_4
                        else -> ShieldProto.KEYCODE_TV_INPUT
                    }
                    // Best-effort Android TV / Google TV discrete HDMI switch via Remote Protocol v2
                    val okSend = ShieldClient(appCtx).sendKeyToTarget(linkedTv.ip, keyCode)
                    if (okSend) Triple(true, true, "Sent ${hdmiLabel(hdmiId)} to ${linkedTv.name}")
                    else Triple(false, false, "Could not reach ${linkedTv.name}")
                }
                TvStore.isRoku(linkedTv) -> {
                    val (res, alreadyOn) = RokuClient(appCtx, pinnedTarget = linkedTv).switchInputForLinkedTv(linkedTv.ip, hdmiId)
                    when (res) {
                        is CommandResult.Success ->
                            if (alreadyOn) Triple(true, false, "${linkedTv.name} is already on ${hdmiLabel(hdmiId)}")
                            else Triple(true, true, "Switched ${linkedTv.name} to ${hdmiLabel(hdmiId)}")
                        is CommandResult.NeedsPairing -> Triple(false, false, "${linkedTv.name} needs pairing")
                        is CommandResult.Error -> Triple(false, false, res.message)
                    }
                }
                TvStore.isVizio(linkedTv) -> {
                    val res = com.nic.lgpower.devices.vizio.VizioClient(appCtx, pinnedTarget = linkedTv)
                        .switchInputForLinkedTv(linkedTv.ip, linkedTv.clientKey, hdmiId)
                    when (res) {
                        is CommandResult.Success -> Triple(true, true, "Switched ${linkedTv.name} to ${hdmiLabel(hdmiId)}")
                        is CommandResult.NeedsPairing -> Triple(false, false, "${linkedTv.name} needs PIN pairing")
                        is CommandResult.Error -> Triple(false, false, res.message)
                    }
                }
                TvStore.isSony(linkedTv) -> {
                    val res = com.nic.lgpower.devices.sony.SonyClient(appCtx, pinnedTarget = linkedTv)
                        .switchInputForLinkedTv(linkedTv.ip, linkedTv.clientKey, hdmiId)
                    when (res) {
                        is CommandResult.Success -> Triple(true, true, "Switched ${linkedTv.name} to ${hdmiLabel(hdmiId)}")
                        is CommandResult.NeedsPairing -> Triple(false, false, "Check Pre-Shared Key on ${linkedTv.name}")
                        is CommandResult.Error -> Triple(false, false, res.message)
                    }
                }
                else -> Triple(false, false, "Auto-switch not supported on ${TvStore.deviceTypeLabel(linkedTv.type)}")
            }
            onDone?.invoke(ok, switched, msg)
        }
    }
}
