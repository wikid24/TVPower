package com.nic.lgpower.devices.webos

import com.nic.lgpower.TestLog
import com.nic.lgpower.core.AppExecutors
import com.nic.lgpower.core.CommandResult
import com.nic.lgpower.core.DeviceApp
import com.nic.lgpower.core.DeviceInputSource
import com.nic.lgpower.core.TvStore
import com.nic.lgpower.core.network.LanHostValidator
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import java.util.Locale

internal fun WebOsClient.getVolumeImpl(): WebOsClient.VolumeState? {
    if (buildWsRequest() == null) return null
    val reply = commandSession().send("ssap://audio/getVolume", JSONObject())
    val payload = (reply as? WebOsClient.CmdReply.Ok)?.payload ?: return null
    val nested = payload.optJSONObject("volumeStatus")
    noteSoundOutput(nested)
    val src = nested ?: payload
    val vol = src.optInt("volume", -1).takeIf { it >= 0 } ?: return null
    val muted = if (nested != null) nested.optBoolean("muteStatus", false)
                else payload.optBoolean("muted", false)
    return WebOsClient.VolumeState(vol, muted)
}

internal fun WebOsClient.brightnessUpImpl()   = adjustBrightness(+5)
internal fun WebOsClient.brightnessDownImpl() = adjustBrightness(-5)

// Writing picture settings needs WRITE_SETTINGS, which the TV only grants to
// the legacy signed manifest we no longer send (see buildRegistration). The
// Luna alert route works with the plain registration on every firmware.
internal fun WebOsClient.setBrightnessImpl(level: Int) = lunaRequest(
    "com.webos.settingsservice/setSystemSettings",
    JSONObject()
        .put("category", "picture")
        .put("settings", JSONObject()
            .put("energySaving", "off")
            .put("backlight", level.toString()))
)

internal fun WebOsClient.setVolumeImpl(level: Int) = execute(
    "ssap://audio/setVolume",
    JSONObject().put("volume", level)
)

// Some sets ignore setVolume (external speakers over ARC/optical, or a burst of
// requests during a drag) while the volume keys still work, so read the level back
// and step the rest of the way.
internal fun WebOsClient.settleVolumeImpl(target: Int) {
    val actual = getVolume()?.volume ?: return
    val delta = target - actual
    if (delta == 0 || abs(delta) > 40) return
    repeat(abs(delta)) {
        if (delta > 0) volumeUp() else volumeDown()
        Thread.sleep(60)
    }
}

internal fun WebOsClient.getBrightnessImpl(): Int? {
    if (buildWsRequest() == null) return null
    val reply = commandSession().send(
        "ssap://settings/getSystemSettings",
        JSONObject().put("category", "picture").put("keys", JSONArray().put("backlight"))
    )
    return (reply as? WebOsClient.CmdReply.Ok)?.payload
        ?.optJSONObject("settings")?.optString("backlight")?.toIntOrNull()
}

internal fun WebOsClient.adjustBrightnessImpl(delta: Int): CommandResult {
    if (buildWsRequest() == null) return CommandResult.Error("No TV IP configured")
    val session = commandSession()
    val current = run {
        val r = session.send(
            "ssap://settings/getSystemSettings",
            JSONObject().put("category", "picture").put("keys", JSONArray().put("backlight"))
        )
        (r as? WebOsClient.CmdReply.Ok)?.payload
            ?.optJSONObject("settings")?.optString("backlight")?.toIntOrNull()
    } ?: return CommandResult.Error("Could not read backlight")
    return setBrightness((current + delta).coerceIn(0, 100))
}

/** Fetch brightness and volume in parallel over the shared session.
 *  Returns null if the TV answered neither. */
internal fun WebOsClient.getTvStateImpl(): WebOsClient.TvState? {
    if (buildWsRequest() == null) return null
    val session = commandSession()
    val brightnessRef = AtomicReference<Int?>(null)
    val volumeRef = AtomicReference<Int?>(null)
    val mutedRef = java.util.concurrent.atomic.AtomicBoolean(false)

    val latch = CountDownLatch(2)
    AppExecutors.io {
        try {
            val r = session.send("ssap://settings/getSystemSettings",
                JSONObject().put("category", "picture").put("keys", JSONArray().put("backlight")))
            brightnessRef.set(
                (r as? WebOsClient.CmdReply.Ok)?.payload
                    ?.optJSONObject("settings")?.optString("backlight")?.toIntOrNull()
            )
        } finally {
            latch.countDown()
        }
    }
    AppExecutors.io {
        try {
            val r = session.send("ssap://audio/getVolume", JSONObject())
            if (r is WebOsClient.CmdReply.Ok) {
                val p = r.payload
                val nested = p?.optJSONObject("volumeStatus")
                noteSoundOutput(nested)
                val src = nested ?: p
                volumeRef.set(src?.optInt("volume", -1)?.takeIf { it >= 0 })
                mutedRef.set(
                    if (nested != null) nested.optBoolean("muteStatus", false)
                    else p?.optBoolean("muted", false) ?: false
                )
            }
        } finally {
            latch.countDown()
        }
    }
    latch.await(5000, TimeUnit.MILLISECONDS)

    val brightness = brightnessRef.get()
    val volume = volumeRef.get()
    return if (brightness == null && volume == null) null else WebOsClient.TvState(brightness, volume, mutedRef.get())
}

internal fun WebOsClient.getExternalInputListImpl(): Pair<List<DeviceInputSource>, String?> {
    if (buildWsRequest() == null) return Pair(emptyList(), "No TV IP configured")
    return when (val reply = commandSession().send("ssap://tv/getExternalInputList", JSONObject(), 8)) {
        is WebOsClient.CmdReply.NeedsPairing -> Pair(emptyList(), "Pairing required")
        is WebOsClient.CmdReply.Err          -> Pair(emptyList(), reply.msg)
        is WebOsClient.CmdReply.Ok -> {
            val devices = reply.payload?.optJSONArray("devices")
                ?: return Pair(emptyList(), "No inputs found")
            val list = mutableListOf<DeviceInputSource>()
            for (i in 0 until devices.length()) {
                val d = devices.getJSONObject(i)
                val id = d.optString("id").takeIf { it.isNotEmpty() } ?: continue
                list.add(DeviceInputSource(id, d.optString("label").ifEmpty { id }))
            }
            if (list.isNotEmpty()) prefs.edit().putString(inputsCacheKey(), JSONArray().also { arr ->
                list.forEach { arr.put(JSONObject().put("id", it.id).put("label", it.label)) }
            }.toString()).apply()
            Pair(list, if (list.isEmpty()) "No inputs found" else null)
        }
    }
}

private fun WebOsClient.inputsCacheKey() = TvStore.activeId(prefs)?.let { "inputs_cache_$it" } ?: "inputs_cache"

// Last list the TV gave us, so the wake picker still offers inputs while the TV is off
internal fun WebOsClient.cachedInputsImpl(): List<DeviceInputSource> = cachedInputsForTv(TvStore.activeId(prefs))

internal fun WebOsClient.cachedInputsForTvImpl(tvId: String?): List<DeviceInputSource> {
    val key = tvId?.let { "inputs_cache_$it" } ?: "inputs_cache"
    val json = prefs.getString(key, null) ?: return emptyList()
    return runCatching {
        val arr = JSONArray(json)
        (0 until arr.length()).map { arr.getJSONObject(it).let { o -> DeviceInputSource(o.getString("id"), o.getString("label")) } }
    }.getOrDefault(emptyList())
}

internal fun WebOsClient.setPictureModeImpl(mode: String) = lunaRequest(
    "com.webos.settingsservice/setSystemSettings",
    JSONObject()
        .put("category", "picture")
        .put("settings", JSONObject().put("pictureMode", mode))
)

internal fun WebOsClient.getCurrentPictureModeImpl(): String? {
    if (buildWsRequest() == null) return null
    val reply = commandSession().send(
        "ssap://settings/getSystemSettings",
        JSONObject().put("category", "picture").put("keys", JSONArray().put("pictureMode"))
    )
    return (reply as? WebOsClient.CmdReply.Ok)?.payload
        ?.optJSONObject("settings")?.optString("pictureMode")?.takeIf { it.isNotBlank() }
}

internal fun WebOsClient.getPictureContextImpl(): WebOsClient.PictureContext {
    if (buildWsRequest() == null) return WebOsClient.PictureContext(null, null, null)
    val session = commandSession()
    val modeRef = AtomicReference<String?>(null)
    val rangeRef = AtomicReference<LgPictureModes.SignalRange?>(null)
    val fgRef = AtomicReference<String?>(null)
    val latch = CountDownLatch(2)

    AppExecutors.io {
        try {
            val reply = session.send(
                "ssap://settings/getSystemSettings",
                JSONObject().put("category", "picture").put("keys", JSONArray().put("pictureMode"))
            )
            if (reply is WebOsClient.CmdReply.Ok) {
                val payload = reply.payload
                val mode = payload?.optJSONObject("settings")?.optString("pictureMode")
                    ?.takeIf { it.isNotBlank() }
                modeRef.set(mode)
                val dimRange = payload?.optJSONObject("dimension")?.optString("dynamicRange")
                    ?.let { LgPictureModes.detectSignalRangeFromDimension(it) }
                rangeRef.set(mode?.let { LgPictureModes.detectSignalRange(it) } ?: dimRange)
            } else {
                // Newer webOS firmware blocks reading pictureMode over SSAP, but backlight still
                // succeeds and may carry dimension.dynamicRange on some builds.
                val blReply = session.send(
                    "ssap://settings/getSystemSettings",
                    JSONObject().put("category", "picture").put("keys", JSONArray().put("backlight"))
                )
                val dim = (blReply as? WebOsClient.CmdReply.Ok)?.payload?.optJSONObject("dimension")
                if (dim != null) {
                    rangeRef.set(LgPictureModes.detectSignalRangeFromDimension(dim.optString("dynamicRange")))
                }
            }
        } finally {
            latch.countDown()
        }
    }

    AppExecutors.io {
        try {
            val reply = session.send("ssap://com.webos.applicationManager/getForegroundAppInfo", JSONObject())
            val appId = (reply as? WebOsClient.CmdReply.Ok)?.payload?.optString("appId")
                ?.takeIf { it.isNotBlank() }
            fgRef.set(appId)
        } finally {
            latch.countDown()
        }
    }

    latch.await(4_000, TimeUnit.MILLISECONDS)
    return WebOsClient.PictureContext(
        currentMode = modeRef.get(),
        detectedRange = rangeRef.get(),
        foregroundAppId = fgRef.get(),
    )
}

internal fun WebOsClient.setSoundModeImpl(mode: String) = lunaRequest(
    "com.webos.settingsservice/setSystemSettings",
    JSONObject()
        .put("category", "sound")
        .put("settings", JSONObject().put("soundMode", mode))
)

internal fun WebOsClient.lunaRequestImpl(uri: String, params: JSONObject): CommandResult {
    if (buildWsRequest() == null) return CommandResult.Error("No TV IP configured")
    WebOsClient.resumeGate.await(WebOsClient.RESUME_GATE_MAX_MS)
    val lunaUri = "luna://$uri"
    val session = commandSession()

    val alertReply = session.send(
        "ssap://system.notifications/createAlert",
        JSONObject().apply {
            put("message", " ")
            put("buttons", JSONArray().put(JSONObject()
                .put("label", "").put("onClick", lunaUri).put("params", params)))
            put("onclose", JSONObject().put("uri", lunaUri).put("params", params))
            put("onfail",  JSONObject().put("uri", lunaUri).put("params", params))
        }
    )
    val alertId = (alertReply as? WebOsClient.CmdReply.Ok)?.payload?.optString("alertId")
    if (alertId.isNullOrEmpty()) return when (alertReply) {
        is WebOsClient.CmdReply.NeedsPairing -> CommandResult.NeedsPairing
        is WebOsClient.CmdReply.Err          -> CommandResult.Error(alertReply.msg)
        else -> CommandResult.Error("No alertId returned")
    }

    return when (val r = session.send(
        "ssap://system.notifications/closeAlert",
        JSONObject().put("alertId", alertId)
    )) {
        is WebOsClient.CmdReply.Ok           -> CommandResult.Success
        is WebOsClient.CmdReply.NeedsPairing -> CommandResult.NeedsPairing
        is WebOsClient.CmdReply.Err          -> CommandResult.Error(r.msg)
    }
}

internal fun WebOsClient.getSoundModeImpl(): String? {
    if (buildWsRequest() == null) return null
    val reply = commandSession().send(
        "ssap://settings/getSystemSettings",
        JSONObject().put("category", "sound").put("keys", JSONArray().put("soundMode"))
    )
    return (reply as? WebOsClient.CmdReply.Ok)?.payload
        ?.optJSONObject("settings")?.optString("soundMode")?.takeIf { it.isNotBlank() }
}

internal fun WebOsClient.getSoundOutputImpl(): String? {
    if (buildWsRequest() == null) return null
    val session = commandSession()
    val apiReply = session.send("ssap://com.webos.service.apiadapter/audio/getSoundOutput", JSONObject())
    val direct = (apiReply as? WebOsClient.CmdReply.Ok)?.payload?.optString("soundOutput")
        ?.takeIf { it.isNotBlank() }
    if (direct != null) return direct

    val volReply = session.send("ssap://audio/getVolume", JSONObject())
    val payload = (volReply as? WebOsClient.CmdReply.Ok)?.payload ?: return null
    val nested = payload.optJSONObject("volumeStatus")
    noteSoundOutput(nested)
    return nested?.optString("soundOutput")?.takeIf { it.isNotBlank() }
        ?: payload.optString("soundOutput").takeIf { it.isNotBlank() }
}

internal fun WebOsClient.setSoundOutputImpl(output: String): CommandResult {
    if (buildWsRequest() == null) return CommandResult.Error("No TV IP configured")
    // Primary route: standard webOS SSAP changeSoundOutput (no alert flash, reports real errors).
    val primary = execute(
        "ssap://com.webos.service.apiadapter/audio/changeSoundOutput",
        JSONObject().put("output", output)
    )
    if (primary is CommandResult.Success || primary is CommandResult.NeedsPairing) {
        if (primary is CommandResult.Success) {
            noteSoundOutput(JSONObject().put("soundOutput", output))
        }
        return primary
    }

    // Some firmware builds reject legacy/modern alias names (e.g. external_optical vs optical).
    for (alt in LgSoundOutputs.fallbackIdsFor(output)) {
        val retry = execute(
            "ssap://com.webos.service.apiadapter/audio/changeSoundOutput",
            JSONObject().put("output", alt)
        )
        if (retry is CommandResult.Success || retry is CommandResult.NeedsPairing) {
            if (retry is CommandResult.Success) {
                noteSoundOutput(JSONObject().put("soundOutput", alt))
            }
            return retry
        }
    }

    // Fallback: settingsservice via Luna alert route (works on webOS 22–26 when apiadapter is restricted).
    val luna = lunaRequest(
        "com.webos.settingsservice/setSystemSettings",
        JSONObject()
            .put("category", "sound")
            .put("settings", JSONObject().put("soundOutput", output))
    )
    if (luna is CommandResult.Success) {
        noteSoundOutput(JSONObject().put("soundOutput", output))
    }
    return luna
}

internal fun WebOsClient.getSoundContextImpl(): WebOsClient.SoundContext {
    if (buildWsRequest() == null) return WebOsClient.SoundContext(null, null)
    val modeRef = AtomicReference<String?>(null)
    val outputRef = AtomicReference<String?>(null)
    val latch = CountDownLatch(2)
    AppExecutors.io {
        try {
            modeRef.set(getSoundModeImpl())
        } finally {
            latch.countDown()
        }
    }
    AppExecutors.io {
        try {
            outputRef.set(getSoundOutputImpl())
        } finally {
            latch.countDown()
        }
    }
    latch.await(4_000, TimeUnit.MILLISECONDS)
    return WebOsClient.SoundContext(soundMode = modeRef.get(), soundOutput = outputRef.get())
}

/** Types into the TV's focused field. A permission refusal is retried through the notification route when its effect can be seen. */
internal fun WebOsClient.typeTextImpl(text: String): WebOsClient.TypeResult {
    return when (val r = sendText(text)) {
        is CommandResult.Success -> WebOsClient.TypeResult.Typed
        is CommandResult.NeedsPairing -> WebOsClient.TypeResult.NeedsPairing
        is CommandResult.Error ->
            if (!isPermissionError(r.message)) WebOsClient.TypeResult.Failed(r.message)
            else if (typeThroughNotification(text)) WebOsClient.TypeResult.Typed
            else WebOsClient.TypeResult.Refused
    }
}

// The notification service runs the call as itself, which is how settings writes get past the same
// 401 on webOS 26. Whether the IME honours it is unknown, so it only counts when the keyboard
// subscription shows the text length grow; without that the answer is "no" rather than a guess.
private fun WebOsClient.typeThroughNotification(text: String): Boolean {
    val before = kbdTextLength
    if (kbdFocus != KeyboardFocus.FIELD || before < 0) return false
    if (lunaRequest("com.webos.service.ime/insertText",
            JSONObject().put("text", text).put("replace", false)) !is CommandResult.Success) return false
    val until = System.currentTimeMillis() + 2_000
    while (System.currentTimeMillis() < until) {
        if (kbdTextLength > before) return true
        Thread.sleep(100)
    }
    return false
}

/** Opens typed text on the TV browser: a link as typed, anything else as a web search. */
internal fun WebOsClient.openInBrowserImpl(text: String) = execute(
    "ssap://system.launcher/open",
    JSONObject().put("target", TypingSupport.browserTarget(text))
)

/**
 * Reads the TV's software version once per connection and stores it for the active TV. Run when
 * the keyboard opens, so a connection that never types sends nothing extra. Blocks; call off the main thread.
 */
internal fun WebOsClient.refreshSoftwareVersionImpl() {
    if (buildWsRequest() == null) return
    // A keyboard opened right on resume must not pick up the session the resume check may still retire
    WebOsClient.resumeGate.await(WebOsClient.RESUME_GATE_MAX_MS)
    val session = commandSession()
    if (versionReadFor === session) return
    versionReadFor = session
    runCatching {
        session.awaitSettled()
        if (session.state != WebOsClient.CmdState.READY) return
        fun payloadOf(uri: String, payload: JSONObject) =
            (session.send(uri, payload, 4) as? WebOsClient.CmdReply.Ok)?.payload
        // webOS 26 refuses the first with a permission error, so the system property service gets a turn
        val version = TypingSupport.versionOf(payloadOf("ssap://com.webos.service.update/getCurrentSWInformation", JSONObject()))
            ?: TypingSupport.versionOf(payloadOf("ssap://com.webos.service.tv.systemproperty/getSystemInfo",
                JSONObject().put("keys", JSONArray().put("firmwareVersion").put("sdkVersion"))))
        if (version != null && session.ip == tvIp) TypingSupport.noteVersion(prefs, version)
    }
}

/**
 * Holds a registerRemoteKeyboard subscription on the shared command session and reports
 * whether the TV has a text field focused. Returns a stop function that unsubscribes.
 */
internal fun WebOsClient.watchKeyboardFocusImpl(listener: (KeyboardFocus) -> Unit): () -> Unit {
    val thread = Thread {
        var idle = false
        try {
            while (true) {
                // Rides the session the power watcher keeps up rather than dialling one: its retry
                // and pairing backoff must stay the only thing that reconnects, or a refused
                // pairing would put the TV's prompt back up every couple of seconds
                val session = WebOsClient.sharedCommandSession?.takeIf { it.state == WebOsClient.CmdState.READY && it.ip == tvIp }
                val id = session?.exchange("subscribe", WebOsClient.KEYBOARD_URI, JSONObject().put("subscribe", true)) { frame, _ ->
                    noteKeyboardFrame(frame)
                    listener(keyboardFocusOf(frame))
                }
                if (session == null || id == null) {
                    if (!idle) { idle = true; listener(KeyboardFocus.UNKNOWN) }
                    Thread.sleep(1_000)
                    continue
                }
                idle = false
                try { session.awaitDeath() } finally {
                    session.endExchange(id, true)
                    // Also on stop: a stale length from the last sheet would make the next typing check misread
                    kbdFocus = KeyboardFocus.UNKNOWN; kbdTextLength = -1
                }
                listener(KeyboardFocus.UNKNOWN)
            }
        } catch (_: InterruptedException) { }
    }
    thread.start()
    return { thread.interrupt() }
}

private fun WebOsClient.readySession(): Pair<WebOsClient.CommandSession?, String?> {
    if (buildWsRequest() == null) return null to "No TV IP configured"
    val session = commandSession()
    session.awaitSettled()
    return when (session.state) {
        WebOsClient.CmdState.READY -> session to null
        WebOsClient.CmdState.NEEDS_PAIRING -> null to "TV is waiting for pairing"
        else -> null to "Can't connect to TV"
    }
}

/** The notification route used for settings writes, aimed at insertText; both raw replies for the keyboard test. */
internal fun WebOsClient.rawNotificationInsertImpl(text: String): Pair<WebOsClient.RawCall, WebOsClient.RawCall?> {
    val lunaUri = "luna://com.webos.service.ime/insertText"
    val params = JSONObject().put("text", text).put("replace", false)
    val alert = rawRequest("ssap://system.notifications/createAlert", JSONObject().apply {
        put("message", " ")
        put("buttons", JSONArray().put(JSONObject().put("label", "").put("onClick", lunaUri).put("params", params)))
        put("onclose", JSONObject().put("uri", lunaUri).put("params", params))
        put("onfail", JSONObject().put("uri", lunaUri).put("params", params))
    })
    val alertId = alert.frame?.let { runCatching { JSONObject(it) }.getOrNull() }
        ?.optJSONObject("payload")?.optString("alertId")
    if (alertId.isNullOrEmpty()) return alert to null
    return alert to rawRequest("ssap://system.notifications/closeAlert", JSONObject().put("alertId", alertId))
}

/** Sends one request and returns the raw reply frame. Used by the keyboard test. */
internal fun WebOsClient.rawRequestImpl(uri: String, payload: JSONObject = JSONObject(), timeoutSecs: Long = 6): WebOsClient.RawCall {
    val (session, failure) = readySession()
    if (session == null) return WebOsClient.RawCall(null, failure)
    val got = AtomicReference<String?>()
    val latch = CountDownLatch(1)
    val id = session.exchange("request", uri, payload) { _, text -> got.set(text); latch.countDown() }
        ?: return WebOsClient.RawCall(null, "Not connected")
    val answered = latch.await(timeoutSecs, TimeUnit.SECONDS)
    session.endExchange(id, false)
    return if (answered) WebOsClient.RawCall(got.get(), null) else WebOsClient.RawCall(null, "No reply within ${timeoutSecs}s")
}

/** Subscribes and passes every raw frame to [listener]; returns a stop function, or null with the reason in [onFail]. */
internal fun WebOsClient.rawSubscribeImpl(uri: String, payload: JSONObject, onFail: (String) -> Unit, listener: (String) -> Unit): (() -> Unit)? {
    val (session, failure) = readySession()
    if (session == null) { onFail(failure ?: "Can't connect to TV"); return null }
    val id = session.exchange("subscribe", uri, payload) { _, text -> listener(text) }
    if (id == null) { onFail("Not connected"); return null }
    return { session.endExchange(id, true) }
}

internal fun WebOsClient.listAppsImpl(): Pair<List<DeviceApp>, String?> {
    if (buildWsRequest() == null) return Pair(emptyList(), "No TV IP configured")
    return when (val reply = commandSession().send(
        "ssap://com.webos.applicationManager/listLaunchPoints", JSONObject(), timeoutSecs = 10
    )) {
        is WebOsClient.CmdReply.NeedsPairing -> Pair(emptyList(), "Needs pairing")
        is WebOsClient.CmdReply.Err          -> Pair(emptyList(), reply.msg)
        is WebOsClient.CmdReply.Ok -> {
            val arr = reply.payload?.optJSONArray("launchPoints")
                ?: return Pair(emptyList(), "Unexpected response: ${reply.payload?.toString()?.take(200)}")
            val seen = mutableSetOf<String>()
            val list = mutableListOf<DeviceApp>()
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                if (!obj.optBoolean("visible", true)) continue
                val id = obj.optString("appId").takeIf { it.isNotEmpty() } ?: obj.optString("id")
                val title = obj.optString("title")
                val icon = obj.optString("largeIcon").takeIf { it.isNotEmpty() }
                    ?: obj.optString("icon").takeIf { it.isNotEmpty() }
                if (id.isNotEmpty() && title.isNotEmpty() && seen.add(id))
                    list.add(DeviceApp(id, title, icon))
            }
            Pair(list.sortedBy { it.title.lowercase() }, null)
        }
    }
}

/**
 * Standalone one-shot HDMI input switch for a linked LG webOS TV without disturbing
 * the currently active device prefs or command session. Checks the TV's foreground app
 * first so it skips switching (no flicker/banner) if the TV is already on [inputId].
 * Returns `(result, alreadyOnTarget)`.
 */
internal fun WebOsClient.switchInputForLinkedTvImpl(
    ip: String,
    clientKey: String,
    inputId: String,
): Pair<CommandResult, Boolean> {
    if (ip.isBlank() || inputId.isBlank() || !LanHostValidator.isPrivateLanHost(ip)) {
        return CommandResult.Error("Invalid linked TV address") to false
    }
    val urlHost = LanHostValidator.formatUrlHost(ip)
    val req = runCatching { Request.Builder().url("wss://$urlHost:${WebOsClient.TV_PORT}").build() }.getOrNull()
        ?: return CommandResult.Error("Invalid TV URL") to false
    val http = buildClient(pingIntervalSecs = 0, targetHost = ip)
    val latch = CountDownLatch(1)
    val resultRef = AtomicReference<Pair<CommandResult, Boolean>>(
        CommandResult.Error("Timed out reaching TV") to false
    )
    val expectedAppId = "com.webos.app.${inputId.lowercase(Locale.ROOT).replace("_", "")}"

    val ws = http.newWebSocket(req, object : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            webSocket.send(buildRegistration(clientKey.ifBlank { null }))
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            val msg = runCatching { JSONObject(text) }.getOrNull() ?: return
            val id = msg.optString("id")
            val type = msg.optString("type")
            when {
                type == "registered" -> {
                    val fg = JSONObject()
                        .put("id", "fg_1")
                        .put("type", "request")
                        .put("uri", "ssap://com.webos.applicationManager/getForegroundAppInfo")
                    webSocket.send(fg.toString())
                }
                id == "reg_0" && (type == "response" || type == "error") -> {
                    resultRef.set(CommandResult.NeedsPairing to false)
                    latch.countDown()
                }
                id == "fg_1" -> {
                    val currentApp = msg.optJSONObject("payload")?.optString("appId").orEmpty()
                    if (type != "error" && currentApp.equals(expectedAppId, ignoreCase = true)) {
                        resultRef.set(CommandResult.Success to true)
                        latch.countDown()
                    } else {
                        val sw = JSONObject()
                            .put("id", "sw_2")
                            .put("type", "request")
                            .put("uri", "ssap://tv/switchInput")
                            .put("payload", JSONObject().put("inputId", inputId))
                        webSocket.send(sw.toString())
                    }
                }
                id == "sw_2" -> {
                    val res = if (type == "error" || responseFailed(msg)) {
                        CommandResult.Error(frameErrorText(msg) ?: msg.optString("error", "Switch failed"))
                    } else {
                        CommandResult.Success
                    }
                    resultRef.set(res to false)
                    latch.countDown()
                }
            }
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            resultRef.set(CommandResult.Error(t.message ?: "Connection failed") to false)
            latch.countDown()
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            latch.countDown()
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            latch.countDown()
        }
    })

    val finished = runCatching { latch.await(6000L, TimeUnit.MILLISECONDS) }.getOrDefault(false)
    if (finished) runCatching { ws.close(1000, "done") } else runCatching { ws.cancel() }
    return resultRef.get()
}

/**
 * Watches for pairing completion in a background thread loop.
 * - Calls [onPromptShown] the first time the TV displays its pairing prompt.
 * - Calls [onPaired] once the user accepts and the client key is saved.
 * - Retries silently on connection failure.
 * Returns a stop function; call it from onDestroy to cancel.
 */
internal fun WebOsClient.watchForPairingImpl(
    ip: String,
    onPromptShown: () -> Unit,
    onPaired: () -> Unit,
): () -> Unit {
    if (ip.isBlank() || !com.nic.lgpower.core.network.LanHostValidator.isPrivateLanHost(ip)) {
        return {}
    }
    val running = java.util.concurrent.atomic.AtomicBoolean(true)
    val promptShown = java.util.concurrent.atomic.AtomicBoolean(false)
    val stopLock = Any()
    val current = AtomicReference<WebSocket?>()
    val currentLatch = AtomicReference<CountDownLatch?>()

    Thread({
        val formattedHost = com.nic.lgpower.core.network.LanHostValidator.formatUrlHost(ip)
        while (running.get()) {
            val req = runCatching { Request.Builder().url("wss://$formattedHost:${WebOsClient.TV_PORT}").build() }.getOrNull()
                ?: break
            val savedKey = prefs.getString(com.nic.lgpower.core.AppPrefs.KEY_CLIENT_KEY, null)
            val http = buildClient(targetHost = ip)
            val latch = CountDownLatch(1)
            currentLatch.set(latch)

            val ws = http.newWebSocket(req, object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    if (!running.get()) { webSocket.close(1000, null); latch.countDown(); return }
                    webSocket.send(buildRegistration(savedKey))
                }
                override fun onMessage(webSocket: WebSocket, text: String) {
                    if (!running.get()) { webSocket.close(1000, null); latch.countDown(); return }
                    val json = runCatching { JSONObject(text) }.getOrNull() ?: return
                    when {
                        json.optString("type") == "registered" -> {
                            val key = json.optJSONObject("payload")?.optString("client-key")
                            val stillWanted = synchronized(stopLock) {
                                running.get().also { wanted ->
                                    if (wanted) {
                                        if (!key.isNullOrEmpty()) prefs.edit().putString(com.nic.lgpower.core.AppPrefs.KEY_CLIENT_KEY, key).apply()
                                        running.set(false)
                                    }
                                }
                            }
                            webSocket.close(1000, null)
                            latch.countDown()
                            if (stillWanted) onPaired()
                        }
                        json.optString("type") == "response" && json.optString("id") == "reg_0" -> {
                            if (promptShown.compareAndSet(false, true)) onPromptShown()
                        }
                    }
                }
                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) { latch.countDown() }
                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) { latch.countDown() }
            })

            val stoppedEarly = synchronized(stopLock) {
                if (!running.get()) {
                    true
                } else {
                    current.getAndSet(ws)?.cancel()
                    false
                }
            }
            if (stoppedEarly) {
                ws.cancel()
                break
            }

            val waitSecs = if (promptShown.get()) 120L else 30L
            runCatching { latch.await(waitSecs, TimeUnit.SECONDS) }
            if (current.compareAndSet(ws, null)) {
                runCatching { ws.cancel() }
            }
            if (running.get()) {
                runCatching { Thread.sleep(2000) }
            }
        }
    }, "webos-pair").apply { isDaemon = true }.start()

    return {
        val toCancel = synchronized(stopLock) {
            running.set(false)
            current.getAndSet(null)
        }
        runCatching { toCancel?.cancel() }
        currentLatch.get()?.countDown()
    }
}
