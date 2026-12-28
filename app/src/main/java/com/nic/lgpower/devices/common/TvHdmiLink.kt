package com.nic.lgpower.devices.common

import android.content.Context
import android.content.SharedPreferences
import com.nic.lgpower.core.AppExecutors
import com.nic.lgpower.core.DemoMode
import com.nic.lgpower.core.DeviceCapabilities
import com.nic.lgpower.core.TvStore
import com.nic.lgpower.devices.RemoteDriverRegistry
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

    /** Caches live external inputs for [tvId] (shared key format with WebOsClient). */
    fun cacheInputsForTv(
        prefs: SharedPreferences,
        tvId: String,
        inputs: List<com.nic.lgpower.core.DeviceInputSource>,
    ) {
        if (tvId.isBlank() || inputs.isEmpty()) return
        val arr = org.json.JSONArray()
        for (inp in inputs) {
            arr.put(org.json.JSONObject().put("id", inp.id).put("label", inp.label))
        }
        prefs.edit().putString("inputs_cache_$tvId", arr.toString()).apply()
    }

    /** Reads cached external inputs for [tvId], or empty when none have been fetched yet. */
    fun cachedInputsForTv(
        prefs: SharedPreferences,
        tvId: String?,
    ): List<com.nic.lgpower.core.DeviceInputSource> {
        if (tvId.isNullOrBlank()) return emptyList()
        val json = prefs.getString("inputs_cache_$tvId", null) ?: return emptyList()
        return runCatching {
            val arr = org.json.JSONArray(json)
            (0 until arr.length()).map {
                val o = arr.getJSONObject(it)
                com.nic.lgpower.core.DeviceInputSource(o.getString("id"), o.getString("label"))
            }
        }.getOrDefault(emptyList())
    }

    private fun formatInputChoices(
        tv: TvStore.Tv,
        inputs: List<com.nic.lgpower.core.DeviceInputSource>,
    ): List<Pair<String, String>> = inputs.map { inp ->
        val niceId = inp.id.replace('_', ' ')
        val label = when {
            inp.label.isBlank() -> niceId
            TvStore.isLgTv(tv) && !inp.label.equals(inp.id, ignoreCase = true) && !inp.label.equals(niceId, ignoreCase = true) ->
                "$niceId · ${inp.label}"
            else -> inp.label
        }
        inp.id to label
    }

    /** Returns input choices for [tv], using cached custom labels (LG, Sony, Vizio, Roku TV) when available. */
    fun inputChoicesForTv(context: Context, tv: TvStore.Tv?): List<Pair<String, String>> {
        if (tv != null) {
            val cached = cachedInputsForTv(com.nic.lgpower.core.AppPrefs.get(context), tv.id)
            if (cached.isNotEmpty()) return formatInputChoices(tv, cached)
        }
        return DEFAULT_HDMI_INPUTS
    }

    /**
     * Returns cached labeled inputs for [tv] immediately if available; otherwise fetches live inputs
     * from [tv] on a background thread (LG webOS, Sony Bravia, Vizio SmartCast, Roku TV), caches
     * them for future use, and invokes [onResult] with the choices (falling back to [DEFAULT_HDMI_INPUTS]).
     */
    fun fetchInputChoicesForTv(
        context: Context,
        prefs: SharedPreferences,
        tv: TvStore.Tv,
        onResult: (List<Pair<String, String>>) -> Unit,
    ) {
        val cached = cachedInputsForTv(prefs, tv.id)
        if (cached.isNotEmpty()) {
            onResult(formatInputChoices(tv, cached))
            return
        }
        val caps = DeviceCapabilities.forDevice(tv)
        if (!caps.supportsLiveInputPicker || DemoMode.isDemoDevice(tv)) {
            onResult(DEFAULT_HDMI_INPUTS)
            return
        }
        val appCtx = context.applicationContext
        AppExecutors.io {
            val live = runCatching {
                RemoteDriverRegistry.forDevice(tv)?.listInputs(appCtx, prefs, tv)?.first.orEmpty()
            }.getOrDefault(emptyList())
            if (live.isNotEmpty()) {
                cacheInputsForTv(prefs, tv.id, live)
            }
            val choices = if (live.isNotEmpty()) formatInputChoices(tv, live) else DEFAULT_HDMI_INPUTS
            onResult(choices)
        }
    }

    /** Friendly display label for [inputId] on [tv], preferring its cached custom label when known. */
    fun displayLabelForInput(context: Context, tv: TvStore.Tv?, inputId: String): String {
        if (tv != null) {
            inputChoicesForTv(context, tv).firstOrNull { it.first.equals(inputId, ignoreCase = true) }
                ?.let { return it.second }
        }
        return hdmiLabel(inputId)
    }

    /**
     * Best-effort match of a TV's labeled HDMI inputs against the paired source device's type or
     * name (e.g. matching `"HDMI 2 · PC"` for a Wi-Fi/BT PC or `"HDMI 3 · Shield"` for Shield).
     */
    fun suggestMatchingInput(
        choices: List<Pair<String, String>>,
        sourceType: String,
        sourceName: String = "",
    ): Pair<String, String>? {
        if (choices.isEmpty()) return null
        val typeKeywords: List<String> = when (sourceType) {
            TvStore.TYPE_WIFI_PC, TvStore.TYPE_BT_PC ->
                listOf("pc", "computer", "desktop", "htpc", "laptop", "windows", "linux", "gaming")
            TvStore.TYPE_SHIELD -> listOf("shield", "nvidia")
            TvStore.TYPE_ANDROID_TV -> listOf("android", "google", "chromecast", "streamer", "onn")
            TvStore.TYPE_FIRE_TV -> listOf("fire", "firetv", "firestick", "amazon")
            TvStore.TYPE_APPLE_TV -> listOf("apple", "appletv", "atv")
            TvStore.TYPE_ROKU -> listOf("roku")
            TvStore.TYPE_KODI -> listOf("kodi", "htpc", "shield", "pc")
            TvStore.TYPE_PLEX -> listOf("plex", "shield", "pc")
            TvStore.TYPE_JELLYFIN -> listOf("jellyfin", "shield", "pc")
            else -> emptyList()
        }
        val stopWords = setOf("the", "my", "room", "living", "bedroom", "tv", "demo")
        val nameTokens = sourceName.lowercase(Locale.ROOT)
            .split(Regex("[^a-z0-9]+"))
            .filter { it.length >= 3 && it !in stopWords }

        fun matchesWord(labelLower: String, kw: String): Boolean {
            val tokens = labelLower.split(Regex("[^a-z0-9]+"))
            return tokens.any { it == kw || (kw.length >= 4 && it.contains(kw)) }
        }

        // 1. Prefer exact name-token match (e.g. "Gaming PC" matching "HDMI 2 · Gaming")
        if (nameTokens.isNotEmpty()) {
            choices.firstOrNull { (_, lbl) ->
                val low = lbl.lowercase(Locale.ROOT)
                nameTokens.any { matchesWord(low, it) }
            }?.let { return it }
        }
        // 2. Fall back to device-type keywords (e.g. "PC", "Shield", "Fire", "Roku")
        if (typeKeywords.isNotEmpty()) {
            choices.firstOrNull { (_, lbl) ->
                val low = lbl.lowercase(Locale.ROOT)
                typeKeywords.any { matchesWord(low, it) }
            }?.let { return it }
        }
        return null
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
                val driver = RemoteDriverRegistry.forDevice(linkedTv)
                driver?.switchLinkedHdmi(appCtx, prefs, linkedTv, hdmiId)
                    ?: Triple(false, false, "Auto-switch not supported on ${TvStore.deviceTypeLabel(linkedTv.type)}")
            } catch (e: Exception) {
                Triple(false, false, e.message ?: "Auto-switch failed")
            }
            onDone?.invoke(ok, switched, msg)
        }
    }
}
