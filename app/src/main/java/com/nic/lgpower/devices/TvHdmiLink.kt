package com.nic.lgpower.devices

import android.content.Context
import android.content.SharedPreferences
import com.nic.lgpower.core.AppExecutors
import com.nic.lgpower.core.CommandResult
import com.nic.lgpower.core.DemoMode
import com.nic.lgpower.core.DeviceCapabilities
import com.nic.lgpower.core.TvStore
import com.nic.lgpower.devices.androidtv.ShieldClient
import com.nic.lgpower.devices.androidtv.ShieldProto
import com.nic.lgpower.devices.roku.RokuClient
import com.nic.lgpower.devices.samsung.SamsungTvClient
import com.nic.lgpower.devices.sony.SonyClient
import com.nic.lgpower.devices.vizio.VizioClient
import com.nic.lgpower.devices.webos.WebOsClient
import java.util.Locale

/**
 * Cross-device TV HDMI Link & Auto-Switch coordinator.
 *
 * Lets any external HDMI source device (Wi-Fi/Bluetooth PCs, NVIDIA Shield, Amazon Fire TV,
 * Kodi, Plex, Jellyfin, and Roku streaming sticks/boxes) link to a saved TV (LG webOS, Samsung,
 * Sony Bravia, Vizio SmartCast, Roku TV, or Android TV / Google TV) and automatically switch
 * that TV's HDMI input on the first remote interaction from MainActivity, Home-Screen Widgets,
 * Lock Screen Remote, or QuickPad.
 */
object TvHdmiLink {

    private const val PREF_LINKED_TV_ID = "tv_hdmi_link_tv_"
    private const val PREF_LINKED_HDMI = "tv_hdmi_link_input_"
    private const val PREF_AUTO_HDMI = "tv_hdmi_link_auto_"

    internal const val HEADLESS_RECHECK_MS = 30_000L

    private val autoSwitchLock = Any()
    @Volatile private var lastAutoSwitchSourceId: String? = null
    @Volatile private var lastAutoSwitchAtMs: Long = 0L
    @Volatile private var inFlightSourceId: String? = null
    @Volatile internal var clockMsProvider: () -> Long = { System.currentTimeMillis() }
    @Volatile internal var switchExecutorForTest: (
        (Context, SharedPreferences, String, (ok: Boolean, switched: Boolean, message: String) -> Unit) -> Unit
    )? = null

    val DEFAULT_HDMI_INPUTS: List<Pair<String, String>> = listOf(
        "HDMI_1" to "HDMI 1",
        "HDMI_2" to "HDMI 2",
        "HDMI_3" to "HDMI 3",
        "HDMI_4" to "HDMI 4",
    )

    fun getLinkedTvId(prefs: SharedPreferences, deviceId: String? = TvStore.activeId(prefs)): String? {
        val id = deviceId ?: return null
        return prefs.getString("$PREF_LINKED_TV_ID$id", null)?.takeIf { it.isNotBlank() }
    }

    fun setLinkedTvId(prefs: SharedPreferences, deviceId: String, tvId: String?) {
        val ed = prefs.edit()
        if (tvId.isNullOrBlank()) ed.remove("$PREF_LINKED_TV_ID$deviceId")
        else ed.putString("$PREF_LINKED_TV_ID$deviceId", tvId)
        ed.apply()
    }

    fun getLinkedHdmiInput(prefs: SharedPreferences, deviceId: String? = TvStore.activeId(prefs)): String {
        val id = deviceId ?: return "HDMI_1"
        return prefs.getString("$PREF_LINKED_HDMI$id", null)?.takeIf { it.isNotBlank() } ?: "HDMI_1"
    }

    fun setLinkedHdmiInput(prefs: SharedPreferences, deviceId: String, hdmiId: String) {
        prefs.edit().putString("$PREF_LINKED_HDMI$deviceId", hdmiId).apply()
    }

    fun isAutoSwitchHdmi(prefs: SharedPreferences, deviceId: String? = TvStore.activeId(prefs)): Boolean {
        val id = deviceId ?: return false
        return prefs.getBoolean("$PREF_AUTO_HDMI$id", false)
    }

    fun setAutoSwitchHdmi(prefs: SharedPreferences, deviceId: String, enabled: Boolean) {
        prefs.edit().putBoolean("$PREF_AUTO_HDMI$deviceId", enabled).apply()
    }

    fun removeForDevice(prefs: SharedPreferences, deviceId: String) {
        prefs.edit()
            .remove("$PREF_LINKED_TV_ID$deviceId")
            .remove("$PREF_LINKED_HDMI$deviceId")
            .remove("$PREF_AUTO_HDMI$deviceId")
            .apply()
        synchronized(autoSwitchLock) {
            if (lastAutoSwitchSourceId == deviceId) {
                lastAutoSwitchSourceId = null
                lastAutoSwitchAtMs = 0L
            }
            if (inFlightSourceId == deviceId) {
                inFlightSourceId = null
            }
        }
    }

    /**
     * Returns true for devices that can plug into a TV's HDMI input and auto-switch that TV:
     * PCs, external streaming boxes / media players (NVIDIA Shield, Fire TV, Kodi, Plex, Jellyfin),
     * and Roku streaming sticks/boxes when another linkable TV exists.
     */
    fun supportsTvHdmiLink(device: TvStore.Tv?, prefs: SharedPreferences? = null): Boolean {
        device ?: return false
        val caps = DeviceCapabilities.forDevice(device)
        if (caps.isPc || caps.category == DeviceCapabilities.DeviceCategory.STREAMING_BOX) return true
        if (device.type == TvStore.TYPE_ROKU) {
            return prefs == null || linkableTvs(prefs, excludeDeviceId = device.id).isNotEmpty()
        }
        return false
    }

    /** Returns all saved TVs that can be linked as a display target (excluding [excludeDeviceId]). */
    fun linkableTvs(prefs: SharedPreferences, excludeDeviceId: String? = null): List<TvStore.Tv> =
        TvStore.list(prefs).filter {
            it.id != excludeDeviceId && DeviceCapabilities.forDevice(it).supportsAutoHdmiTarget
        }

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

    /** Clears the auto-switch dedup tracker (e.g. after editing TV HDMI Link settings). */
    fun resetAutoSwitchTracker() {
        synchronized(autoSwitchLock) {
            lastAutoSwitchSourceId = null
            lastAutoSwitchAtMs = 0L
            inFlightSourceId = null
        }
    }

    /**
     * Records that the user switched to or interacted with [deviceId]. If [deviceId] is different
     * from the last auto-switched source (e.g. user tapped their LG TV remote or widget), resets
     * the tracker so returning to a linked PC/Shield/etc. will switch HDMI again.
     */
    fun notifyDeviceActivity(deviceId: String?) {
        val prev = lastAutoSwitchSourceId ?: return
        if (deviceId != prev) {
            synchronized(autoSwitchLock) {
                if (lastAutoSwitchSourceId == prev) {
                    lastAutoSwitchSourceId = null
                    lastAutoSwitchAtMs = 0L
                }
            }
        }
    }

    /** Fast eligibility check used to gate high-frequency input paths (trackpad / Air Mouse). */
    fun isAutoSwitchPending(
        prefs: SharedPreferences,
        sourceId: String?,
        fromHeadless: Boolean = false,
    ): Boolean {
        val id = sourceId?.takeIf { it.isNotBlank() } ?: return false
        if (!isAutoSwitchHdmi(prefs, id)) return false
        val linkedTvId = getLinkedTvId(prefs, id) ?: return false
        if (linkedTvId == id) return false
        val last = lastAutoSwitchSourceId
        if (last != id) return true
        return fromHeadless && (clockMsProvider() - lastAutoSwitchAtMs) >= HEADLESS_RECHECK_MS
    }

    /**
     * Triggers linked-TV HDMI auto-switching for [sourceId] if enabled and not already switched
     * for the current session. Shared across MainActivity, Home-Screen Widgets, Lock Screen Remote,
     * and QuickPad so widgets and overlays behave identically to the main app.
     *
     * Returns `true` if a switch dispatch was initiated.
     */
    fun maybeTriggerAutoSwitch(
        context: Context,
        prefs: SharedPreferences,
        sourceId: String?,
        fromHeadless: Boolean = false,
        onResult: ((ok: Boolean, switched: Boolean, message: String) -> Unit)? = null,
    ): Boolean {
        val id = sourceId?.takeIf { it.isNotBlank() } ?: return false
        val now = clockMsProvider()
        if (inFlightSourceId == id) return false
        if (lastAutoSwitchSourceId == id && (!fromHeadless || (now - lastAutoSwitchAtMs) < HEADLESS_RECHECK_MS)) {
            return false
        }
        val sourceDev = TvStore.list(prefs).firstOrNull { it.id == id }
        if (sourceDev != null && DemoMode.isDemoDevice(sourceDev)) {
            notifyDeviceActivity(id)
            return false
        }
        val linkedTvId = getLinkedTvId(prefs, id)
        if (!isAutoSwitchHdmi(prefs, id) || linkedTvId.isNullOrBlank() || linkedTvId == id) {
            notifyDeviceActivity(id)
            return false
        }
        val linkedTv = TvStore.list(prefs).firstOrNull { it.id == linkedTvId }
        if (linkedTv == null || DemoMode.isDemoDevice(linkedTv)) {
            notifyDeviceActivity(id)
            return false
        }

        synchronized(autoSwitchLock) {
            val t = clockMsProvider()
            if (inFlightSourceId == id) return false
            if (lastAutoSwitchSourceId == id && (!fromHeadless || (t - lastAutoSwitchAtMs) < HEADLESS_RECHECK_MS)) {
                return false
            }
            inFlightSourceId = id
            lastAutoSwitchSourceId = id
            lastAutoSwitchAtMs = t
        }

        val completion: (Boolean, Boolean, String) -> Unit = { ok, switched, msg ->
            synchronized(autoSwitchLock) {
                if (inFlightSourceId == id) inFlightSourceId = null
                if (!ok && lastAutoSwitchSourceId == id) {
                    // Allow retry on subsequent input if the linked TV was temporarily unreachable/booting
                    lastAutoSwitchSourceId = null
                    lastAutoSwitchAtMs = 0L
                }
            }
            onResult?.invoke(ok, switched, msg)
        }

        val testExec = switchExecutorForTest
        if (testExec != null) {
            testExec.invoke(context, prefs, id, completion)
        } else {
            switchLinkedTvIfConfigured(context, prefs, id, completion)
        }
        return true
    }

    /**
     * Switches the linked TV for [deviceId] to its configured HDMI input on a background thread.
     * On LG webOS and Roku TV, checks the active input first and skips switching if already on
     * that HDMI port. [onDone] receives `(ok, switched, message)` where `switched == false` with
     * `ok == true` means the TV was already on that HDMI input.
     */
    fun switchLinkedTvIfConfigured(
        context: Context,
        prefs: SharedPreferences,
        deviceId: String?,
        onDone: ((ok: Boolean, switched: Boolean, message: String) -> Unit)? = null,
    ) {
        val id = deviceId ?: run { onDone?.invoke(false, false, ""); return }
        val linkedTvId = getLinkedTvId(prefs, id) ?: run { onDone?.invoke(false, false, ""); return }
        if (linkedTvId == id) { onDone?.invoke(false, false, ""); return }
        val linkedTv = TvStore.list(prefs).firstOrNull { it.id == linkedTvId }
            ?: run { onDone?.invoke(false, false, ""); return }
        if (DemoMode.isDemoDevice(linkedTv)) { onDone?.invoke(false, false, ""); return }
        val hdmiId = getLinkedHdmiInput(prefs, id)
        val appCtx = context.applicationContext

        AppExecutors.io {
            val (ok, switched, msg) = try {
                when {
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
                        val key = when (hdmiId.uppercase(Locale.ROOT)) {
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
                        val keyCode = when (hdmiId.uppercase(Locale.ROOT)) {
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
                        val res = VizioClient(appCtx, pinnedTarget = linkedTv)
                            .switchInputForLinkedTv(linkedTv.ip, linkedTv.clientKey, hdmiId)
                        when (res) {
                            is CommandResult.Success -> Triple(true, true, "Switched ${linkedTv.name} to ${hdmiLabel(hdmiId)}")
                            is CommandResult.NeedsPairing -> Triple(false, false, "${linkedTv.name} needs PIN pairing")
                            is CommandResult.Error -> Triple(false, false, res.message)
                        }
                    }
                    TvStore.isSony(linkedTv) -> {
                        val res = SonyClient(appCtx, pinnedTarget = linkedTv)
                            .switchInputForLinkedTv(linkedTv.ip, linkedTv.clientKey, hdmiId)
                        when (res) {
                            is CommandResult.Success -> Triple(true, true, "Switched ${linkedTv.name} to ${hdmiLabel(hdmiId)}")
                            is CommandResult.NeedsPairing -> Triple(false, false, "Check Pre-Shared Key on ${linkedTv.name}")
                            is CommandResult.Error -> Triple(false, false, res.message)
                        }
                    }
                    else -> Triple(false, false, "Auto-switch not supported on ${TvStore.deviceTypeLabel(linkedTv.type)}")
                }
            } catch (e: Exception) {
                Triple(false, false, e.message ?: "Auto-switch failed")
            }
            onDone?.invoke(ok, switched, msg)
        }
    }
}
