package com.nic.lgpower.devices.samsung

import android.content.Context
import com.nic.lgpower.core.AppExecutors
import com.nic.lgpower.core.AppPrefs
import com.nic.lgpower.core.CommandResult
import com.nic.lgpower.core.DeviceApp
import com.nic.lgpower.core.TvStore
import com.nic.lgpower.core.network.AppHttp
import com.nic.lgpower.core.network.LanHostValidator
import com.nic.lgpower.core.network.LanNetwork
import com.nic.lgpower.core.network.WakeOnLan
import com.nic.lgpower.core.network.macList
import com.nic.lgpower.devices.common.DeviceShortcutStore
import java.net.HttpURLConnection
import java.net.URL
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener

/**
 * Persistent WebSocket + REST client for Samsung Smart TVs (Tizen 2016–2026).
 *
 * - Connects via `wss://<ip>:8002` with token auth on modern Tizen models, automatically falling
 *   back to `ws://<ip>:8001` on legacy 2016–2017 Tizen TVs without `TokenAuthSupport`.
 * - Persists the returned auth token in `client_key` and syncs to [TvStore] automatically.
 * - Supports native `Click`, `Press`, and `Release` remote key commands for smooth D-pad/volume
 *   holds, Base64 `SendInputString` typing, hybrid installed-app discovery, and Wake-on-LAN.
 */
class SamsungClient(
    context: Context,
    private val pinnedTarget: TvStore.Tv? = null,
) {

    private val appContext = context.applicationContext
    private val prefs = AppPrefs.get(appContext)

    val tvIp: String get() = pinnedTarget?.ip ?: (prefs.getString(AppPrefs.KEY_TV_IP, "") ?: "")
    val tvMac: String get() = pinnedTarget?.mac ?: (prefs.getString(AppPrefs.KEY_TV_MAC, "") ?: "")
    var token: String
        get() = pinnedTarget?.clientKey ?: (prefs.getString(AppPrefs.KEY_CLIENT_KEY, "") ?: "")
        set(value) {
            if (pinnedTarget == null) {
                prefs.edit().putString(AppPrefs.KEY_CLIENT_KEY, value).apply()
                TvStore.syncFromLive(prefs)
            }
        }

    var isFrameTv: Boolean
        get() = prefs.getBoolean("samsung_frame_${pinnedTarget?.id ?: TvStore.activeId(prefs).orEmpty()}", false)
        set(value) {
            prefs.edit().putBoolean("samsung_frame_${pinnedTarget?.id ?: TvStore.activeId(prefs).orEmpty()}", value).apply()
        }

    sealed class PairResult {
        data class Paired(val token: String, val info: SamsungProto.DeviceInfo?) : PairResult()
        data class Denied(val message: String) : PairResult()
        data class Error(val message: String) : PairResult()
    }

    companion object {
        private val lock = Any()
        private val connectLock = Any()
        private val appsQueryLock = Any()
        private val tokenAuthSupportByIp = ConcurrentHashMap<String, Boolean>()
        @Volatile private var activeWs: WebSocket? = null
        @Volatile private var pendingWs: WebSocket? = null
        @Volatile private var activeIp: String = ""
        @Volatile private var activeReady: Boolean = false
        @Volatile private var pendingAppsLatch: CountDownLatch? = null
        @Volatile private var pendingAppsRef = AtomicReference<List<SamsungProto.InstalledApp>?>(null)

        fun isConnectedTo(ip: String): Boolean {
            if (ip.isBlank()) return false
            return synchronized(lock) { activeReady && activeIp == ip && activeWs != null }
        }

        fun resetConnection() {
            val ws: WebSocket?
            val pending: WebSocket?
            synchronized(lock) {
                ws = activeWs
                pending = pendingWs
                activeWs = null
                pendingWs = null
                activeIp = ""
                activeReady = false
            }
            if (ws != null || pending != null) {
                AppExecutors.io {
                    runCatching { ws?.close(1000, "reset") }
                    if (pending != null && pending !== ws) {
                        runCatching { pending.cancel() }
                    }
                }
            }
        }
    }

    private fun lanClientFor(ip: String): OkHttpClient =
        AppHttp.lanClientFor(
            context = appContext,
            targetIp = ip,
            trustAll = true,
            connectTimeoutMs = 5_000L,
            readTimeoutMs = 0L,
            pingIntervalSecs = 15L,
        )

    private fun restClientFor(ip: String): OkHttpClient =
        AppHttp.lanClientFor(
            context = appContext,
            targetIp = ip,
            trustAll = false,
            connectTimeoutMs = 3_000L,
            readTimeoutMs = 4_000L,
            pingIntervalSecs = 0L,
        )

    /** Standalone key send to a specific Samsung TV IP without disturbing active device prefs. */
    fun sendKeyToTarget(ip: String, savedToken: String, key: String): Boolean =
        sendJsonToTarget(ip, savedToken, SamsungProto.sendKeyJson(SamsungProto.mapKey(key)))

    /**
     * Fast power toggle for a pinned Samsung TV: probes HTTP 8001 (1 s) first so a sleeping/off
     * TV wakes immediately via Wake-on-LAN instead of waiting through WebSocket timeouts.
     */
    fun togglePowerOnTarget(ip: String, savedToken: String, macStr: String): CommandResult {
        if (ip.isBlank() || !LanHostValidator.isPrivateLanHost(ip)) return CommandResult.Error("Invalid TV IP")
        val info = SamsungDiscovery.probe(appContext, ip, timeoutMs = 1_000)?.info
        if (info == null || info.isStandby) {
            if (macList(macStr).isNotEmpty()) {
                WakeOnLan.send(appContext, ip, macStr, repeats = 3, repeatDelayMs = 50L)
                return CommandResult.Success
            }
            if (info == null) return CommandResult.Error("TV is off and no MAC address is saved for Wake-on-LAN")
        }
        if (sendKeyToTarget(ip, savedToken, SamsungProto.KEY_POWER)) return CommandResult.Success
        if (macList(macStr).isNotEmpty()) {
            WakeOnLan.send(appContext, ip, macStr, repeats = 3, repeatDelayMs = 50L)
            return CommandResult.Success
        }
        return CommandResult.Error("Could not reach TV")
    }

    private fun sendJsonToTarget(ip: String, savedToken: String, json: String): Boolean {
        if (ip.isBlank() || !LanHostValidator.isPrivateLanHost(ip)) return false

        // Fast path: reuse warm shared WebSocket if already connected to this exact Samsung TV
        val warmWs = synchronized(lock) { if (activeReady && activeIp == ip) activeWs else null }
        if (warmWs != null && warmWs.send(json)) return true

        val overallDeadline = System.currentTimeMillis() + 5_500L
        fun tryOnce(secure: Boolean): Boolean {
            val rem = (overallDeadline - System.currentTimeMillis()).coerceAtMost(2_800L)
            if (rem < 500L) return false
            val latch = CountDownLatch(1)
            val okRef = AtomicBoolean(false)
            val url = SamsungProto.remoteUrl(ip, clientName = clientNameFor(ip), token = savedToken, secure = secure)
            val req = runCatching { Request.Builder().url(url).build() }.getOrNull() ?: return false
            val ws = lanClientFor(ip).newWebSocket(req, object : WebSocketListener() {
                override fun onMessage(webSocket: WebSocket, text: String) {
                    if (SamsungProto.parseIncomingEvent(text) is SamsungProto.IncomingEvent.Connected) {
                        if (webSocket.send(json)) okRef.set(true)
                        latch.countDown()
                    }
                }
                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    latch.countDown()
                }
            })
            latch.await(rem, TimeUnit.MILLISECONDS)
            if (okRef.get()) {
                // Brief drain so the Samsung TV processes the WebSocket frame before TCP FIN
                runCatching { Thread.sleep(150L) }
            }
            runCatching { ws.close(1000, "done") }
            return okRef.get()
        }

        if (tryOnce(secure = true)) return true
        // Fallback to ws://8001 for 2016–2017 Tizen TVs without token auth, or single retry on wss://8002
        if (savedToken.isBlank() && tryOnce(secure = false)) return true
        if (overallDeadline - System.currentTimeMillis() > 800L) {
            runCatching { Thread.sleep(200L) }
            return tryOnce(secure = true)
        }
        return false
    }

    /**
     * Pairs with a Samsung Tizen TV at [ip] (blocking; call on a background thread).
     * Waits up to [timeoutMs] for the user to tap "Allow" on the TV screen, returning the token.
     * Does NOT overwrite live `client_key` in prefs so pairing a second TV never corrupts the
     * currently active device's saved key.
     */
    fun pair(ip: String, timeoutMs: Long = 35_000L): PairResult {
        if (ip.isBlank() || !LanHostValidator.isPrivateLanHost(ip)) {
            return PairResult.Error("Invalid TV IP")
        }
        resetConnection()
        val info = SamsungDiscovery.probe(appContext, ip, timeoutMs = 1500)?.info
        val useSecure = info?.tokenAuthSupport ?: true
        if (info != null) {
            tokenAuthSupportByIp[ip] = info.tokenAuthSupport
        }

        val pairName = uniqueInstallClientName()
        val first = openAndWaitForConnect(
            ip,
            existingToken = "",
            secure = useSecure,
            timeoutMs = timeoutMs,
            persistToken = false,
            clientNameOverride = pairName,
        )
        // Only fall back to ws://8001 for older 2016–2017 models when tokenAuthSupport wasn't confirmed
        // and the failure wasn't a user-prompt timeout on an already-connected wss://8002 TV.
        if (first is PairResult.Error && useSecure && info?.tokenAuthSupport != true &&
            !first.message.contains("Timed out", ignoreCase = true)
        ) {
            return openAndWaitForConnect(
                ip,
                existingToken = "",
                secure = false,
                timeoutMs = timeoutMs,
                persistToken = false,
                clientNameOverride = pairName,
            ).let { res ->
                if (res is PairResult.Paired) {
                    saveClientNameFor(ip, pairName)
                    PairResult.Paired(res.token, info)
                } else res
            }
        }
        return if (first is PairResult.Paired) {
            saveClientNameFor(ip, pairName)
            PairResult.Paired(first.token, info)
        } else first
    }

    private fun uniqueInstallClientName(): String {
        val existing = prefs.getString("samsung_client_install_id", null)?.trim()
        val id = if (!existing.isNullOrEmpty()) {
            existing
        } else {
            java.util.UUID.randomUUID().toString().replace("-", "").take(4).also {
                prefs.edit().putString("samsung_client_install_id", it).apply()
            }
        }
        return "${SamsungProto.DEFAULT_CLIENT_NAME} ($id)"
    }

    private fun clientNameFor(ip: String): String =
        prefs.getString("samsung_client_name_$ip", null)?.takeIf { it.isNotBlank() }
            ?: SamsungProto.DEFAULT_CLIENT_NAME

    private fun saveClientNameFor(ip: String, name: String) {
        if (ip.isNotBlank() && name.isNotBlank()) {
            prefs.edit().putString("samsung_client_name_$ip", name).apply()
        }
    }

    private fun openAndWaitForConnect(
        ip: String,
        existingToken: String,
        secure: Boolean,
        timeoutMs: Long,
        persistToken: Boolean = true,
        clientNameOverride: String? = null,
    ): PairResult {
        if (ip.isBlank() || !LanHostValidator.isPrivateLanHost(ip)) {
            return PairResult.Error("Invalid TV IP")
        }
        val latch = CountDownLatch(1)
        val resultRef = AtomicReference<PairResult?>(null)
        val name = clientNameOverride ?: clientNameFor(ip)
        val url = SamsungProto.remoteUrl(ip, clientName = name, token = existingToken, secure = secure)
        val req = runCatching { Request.Builder().url(url).build() }.getOrNull()
            ?: return PairResult.Error("Invalid Samsung TV URL")

        val ws = lanClientFor(ip).newWebSocket(req, object : WebSocketListener() {
            override fun onMessage(webSocket: WebSocket, text: String) {
                when (val ev = SamsungProto.parseIncomingEvent(text)) {
                    is SamsungProto.IncomingEvent.Connected -> {
                        val tok = ev.token ?: existingToken
                        val replaced: WebSocket?
                        synchronized(lock) {
                            if (pendingWs === webSocket) pendingWs = null
                            replaced = if (activeWs !== webSocket) activeWs else null
                            activeWs = webSocket
                            activeIp = ip
                            activeReady = true
                        }
                        if (replaced != null) {
                            AppExecutors.io { runCatching { replaced.close(1000, "replaced") } }
                        }
                        if (persistToken && tok.isNotEmpty() && tok != token && ip == tvIp) {
                            token = tok
                        }
                        resultRef.compareAndSet(null, PairResult.Paired(tok, null))
                        latch.countDown()
                    }
                    SamsungProto.IncomingEvent.Unauthorized -> {
                        synchronized(lock) { if (pendingWs === webSocket) pendingWs = null }
                        runCatching { webSocket.close(1000, "denied") }
                        resultRef.compareAndSet(null, PairResult.Denied("Pairing denied on TV"))
                        latch.countDown()
                    }
                    SamsungProto.IncomingEvent.Timeout -> {
                        synchronized(lock) { if (pendingWs === webSocket) pendingWs = null }
                        runCatching { webSocket.close(1000, "timeout") }
                        resultRef.compareAndSet(null, PairResult.Error("Pairing timed out on TV"))
                        latch.countDown()
                    }
                    is SamsungProto.IncomingEvent.AppsList -> {
                        pendingAppsRef.set(ev.apps)
                        pendingAppsLatch?.countDown()
                    }
                    SamsungProto.IncomingEvent.Other -> Unit
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                synchronized(lock) {
                    if (pendingWs === webSocket) pendingWs = null
                    if (activeWs === webSocket) {
                        activeWs = null
                        activeReady = false
                    }
                }
                resultRef.compareAndSet(null, PairResult.Error(t.message ?: "Connection failed"))
                latch.countDown()
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                synchronized(lock) {
                    if (pendingWs === webSocket) pendingWs = null
                    if (activeWs === webSocket) {
                        activeWs = null
                        activeReady = false
                    }
                }
                resultRef.compareAndSet(null, PairResult.Error("Connection closed"))
                latch.countDown()
            }
        })

        val prevPending = synchronized(lock) {
            val prev = pendingWs
            if (activeWs !== ws && resultRef.get() == null) {
                pendingWs = ws
            }
            prev
        }
        if (prevPending != null && prevPending !== ws) {
            AppExecutors.io { runCatching { prevPending.cancel() } }
        }

        val done = latch.await(timeoutMs, TimeUnit.MILLISECONDS)
        if (!done) {
            val shouldCancel = synchronized(lock) {
                if (pendingWs === ws) pendingWs = null
                activeWs !== ws && resultRef.get() == null
            }
            if (shouldCancel) {
                runCatching { ws.cancel() }
                return PairResult.Error("Timed out waiting for TV to accept pairing")
            }
        }
        return resultRef.get() ?: PairResult.Error("Connection closed")
    }

    /** Ensures the persistent WebSocket is connected for the active Samsung TV. */
    private fun ensureConnected(): CommandResult {
        val ip = tvIp
        if (ip.isBlank() || !LanHostValidator.isPrivateLanHost(ip)) return CommandResult.Error("No TV IP configured")
        synchronized(lock) {
            if (activeWs != null && activeReady && activeIp == ip) return CommandResult.Success
        }
        return synchronized(connectLock) {
            synchronized(lock) {
                if (activeWs != null && activeReady && activeIp == ip) return CommandResult.Success
            }
            // Never send a saved auth token over cleartext ws://8001 even if an unauthenticated
            // HTTP probeInfo() reply was spoofed to report TokenAuthSupport=false.
            val secure = if (token.isNotBlank()) true else (tokenAuthSupportByIp[ip] ?: true)
            val res = openAndWaitForConnect(ip, existingToken = token, secure = secure, timeoutMs = 5_000L)
            when (res) {
                is PairResult.Paired -> CommandResult.Success
                is PairResult.Denied -> CommandResult.NeedsPairing
                is PairResult.Error -> {
                    if (secure && token.isBlank()) {
                        val fallback = openAndWaitForConnect(ip, existingToken = "", secure = false, timeoutMs = 4_000L)
                        when (fallback) {
                            is PairResult.Paired -> {
                                tokenAuthSupportByIp[ip] = false
                                return@synchronized CommandResult.Success
                            }
                            is PairResult.Denied -> return@synchronized CommandResult.NeedsPairing
                            is PairResult.Error -> Unit
                        }
                    } else if (!secure) {
                        val fallback = openAndWaitForConnect(ip, existingToken = token, secure = true, timeoutMs = 4_000L)
                        when (fallback) {
                            is PairResult.Paired -> {
                                tokenAuthSupportByIp[ip] = true
                                return@synchronized CommandResult.Success
                            }
                            is PairResult.Denied -> return@synchronized CommandResult.NeedsPairing
                            is PairResult.Error -> Unit
                        }
                    }
                    CommandResult.Error(res.message)
                }
            }
        }
    }

    private fun sendRaw(json: String): CommandResult {
        val conn = ensureConnected()
        if (conn !is CommandResult.Success) return conn
        val ws = synchronized(lock) { activeWs } ?: return CommandResult.Error("Disconnected")
        return if (ws.send(json)) CommandResult.Success else {
            resetConnection()
            val retry = ensureConnected()
            if (retry !is CommandResult.Success) return retry
            val ws2 = synchronized(lock) { activeWs } ?: return CommandResult.Error("Disconnected")
            if (ws2.send(json)) CommandResult.Success else CommandResult.Error("Failed to send command")
        }
    }

    /** Sends a single click of a logical or Samsung `KEY_*` code. */
    fun sendKey(key: String): CommandResult = sendRaw(SamsungProto.sendKeyJson(SamsungProto.mapKey(key), "Click"))

    /** Native Tizen key hold start (`Cmd: "Press"`). Pair with [sendKeyUp]. */
    fun sendKeyDown(key: String): CommandResult = sendRaw(SamsungProto.sendKeyJson(SamsungProto.mapKey(key), "Press"))

    /** Native Tizen key hold release (`Cmd: "Release"`). */
    fun sendKeyUp(key: String): CommandResult = sendRaw(SamsungProto.sendKeyJson(SamsungProto.mapKey(key), "Release"))

    /** Sends text to an active Tizen IME text field using Base64 `SendInputString`. */
    fun sendText(text: String, finishInput: Boolean = true): CommandResult {
        val r = sendRaw(SamsungProto.sendInputStringJson(text))
        if (r !is CommandResult.Success) return r
        if (finishInput) sendRaw(SamsungProto.sendInputEndJson())
        return CommandResult.Success
    }

    /** Queries live TV power state via `GET http://<ip>:8001/api/v2/`. */
    fun probeInfo(timeoutMs: Int = 1200): SamsungProto.DeviceInfo? {
        val ip = tvIp
        if (ip.isBlank()) return null
        return SamsungDiscovery.probe(appContext, ip, timeoutMs)?.info?.also { info ->
            tokenAuthSupportByIp[ip] = info.tokenAuthSupport
            if (pinnedTarget == null) {
                if (info.frameTvSupport) isFrameTv = true
                if (info.wifiMac.isNotBlank() && tvMac.isBlank()) {
                    prefs.edit().putString(AppPrefs.KEY_TV_MAC, info.wifiMac).apply()
                    TvStore.syncFromLive(prefs)
                }
            }
        }
    }

    /**
     * Smart power toggle:
     * - If the TV is unreachable or reports `PowerState == "standby"`, wakes it via Wake-on-LAN.
     * - If the TV is `"on"`, sends `KEY_POWER` (or 3s hold on Frame TV when [fullPowerOff] is true).
     */
    fun togglePower(fullPowerOff: Boolean = false): CommandResult {
        val info = probeInfo(timeoutMs = 1000)
        if (info == null || info.isStandby) {
            return if (macList(tvMac).isNotEmpty()) {
                sendWakeOnLan()
                CommandResult.Success
            } else if (info != null) {
                sendKey(SamsungProto.KEY_POWER)
            } else {
                CommandResult.Error("TV is off and no MAC address is saved for Wake-on-LAN")
            }
        }
        return if (fullPowerOff && info.frameTvSupport) {
            val down = sendKeyDown(SamsungProto.KEY_POWER)
            if (down !is CommandResult.Success) return down
            runCatching { Thread.sleep(3000) }
            sendKeyUp(SamsungProto.KEY_POWER)
        } else {
            sendKey(SamsungProto.KEY_POWER)
        }
    }

    /** Sends Wake-on-LAN magic packets to every saved MAC address for this Samsung TV. */
    fun sendWakeOnLan() {
        WakeOnLan.send(appContext, tvIp, tvMac, repeats = 3, repeatDelayMs = 50L)
    }

    /**
     * Fetches installed apps using a hybrid strategy for full 2016–2026 Tizen compatibility:
     * 1. Queries `ed.installedApp.get` over the open WebSocket (works on 2016–2021 TVs).
     * 2. On 2020–2026 TVs where `ed.installedApp.get` is restricted/empty, probes
     *    `GET http://<ip>:8001/api/v2/applications/<appId>` across [SamsungProto.POPULAR_TIZEN_APPS].
     * 3. Falls back to the curated catalog if REST probing is also blocked.
     */
    fun fetchInstalledApps(): List<DeviceApp> {
        val fromWs = queryAppsViaWebSocket()
        if (fromWs.isNotEmpty()) {
            return fromWs.map { DeviceApp(it.id, it.title) }.sortedBy { it.title.lowercase() }
        }
        val fromRest = probePopularAppsViaRest()
        val chosen = if (fromRest.isNotEmpty()) fromRest else SamsungProto.POPULAR_TIZEN_APPS
        return chosen.map { DeviceApp(it.id, it.title) }
    }

    private fun queryAppsViaWebSocket(): List<SamsungProto.InstalledApp> = synchronized(appsQueryLock) {
        val latch = CountDownLatch(1)
        pendingAppsRef.set(null)
        pendingAppsLatch = latch
        if (sendRaw(SamsungProto.getInstalledAppsJson()) !is CommandResult.Success) {
            pendingAppsLatch = null
            return emptyList()
        }
        latch.await(2200, TimeUnit.MILLISECONDS)
        pendingAppsLatch = null
        pendingAppsRef.getAndSet(null).orEmpty()
    }

    private fun probePopularAppsViaRest(): List<SamsungProto.InstalledApp> {
        val ip = tvIp
        if (ip.isBlank() || !LanHostValidator.isPrivateLanHost(ip)) return emptyList()
        val installed = Collections.synchronizedList(mutableListOf<SamsungProto.InstalledApp>())
        val catalog = SamsungProto.POPULAR_TIZEN_APPS
        val lan = LanNetwork.networkForTarget(appContext, ip)
        val formattedHost = LanHostValidator.formatUrlHost(ip)
        AppExecutors.runParallel(catalog, timeoutMs = 2_500L) { app ->
            runCatching {
                val url = URL("http://$formattedHost:${SamsungProto.PORT_WS}/api/v2/applications/${app.id}")
                val conn = (lan?.openConnection(url) ?: url.openConnection()) as HttpURLConnection
                try {
                    conn.requestMethod = "GET"
                    conn.connectTimeout = 450
                    conn.readTimeout = 450
                    conn.instanceFollowRedirects = false
                    val code = conn.responseCode
                    if (code in 200..299) installed.add(app)
                } finally {
                    conn.disconnect()
                }
            }
        }
        return synchronized(installed) { installed.sortedBy { it.title.lowercase() } }
    }

    /** Launches an installed Samsung Tizen app via WebSocket `ed.apps.launch` with REST POST fallback. */
    fun launchApp(appId: String): CommandResult = launchAppOnTarget(tvIp, token, appId, useActiveSession = true)

    /** Launches an installed Samsung Tizen app on a specific pinned TV IP without disturbing active prefs. */
    fun launchAppOnTarget(
        ip: String,
        savedToken: String,
        appId: String,
        useActiveSession: Boolean = false,
    ): CommandResult {
        if (ip.isBlank() || !LanHostValidator.isPrivateLanHost(ip)) return CommandResult.Error("No Samsung TV IP configured")
        val known = SamsungProto.POPULAR_TIZEN_APPS.firstOrNull { it.id == appId }
        val actionType = known?.actionType
            ?: if (appId.startsWith("org.tizen.")) "NATIVE_LAUNCH" else "DEEP_LINK"
        val wsOk = if (useActiveSession) {
            sendRaw(SamsungProto.launchAppJson(appId, actionType)) is CommandResult.Success
        } else {
            sendJsonToTarget(ip, savedToken, SamsungProto.launchAppJson(appId, actionType))
        }
        if (wsOk) return CommandResult.Success
        // REST fallback: POST http://<ip>:8001/api/v2/applications/<appId>
        return runCatching {
            val url = HttpUrl.Builder()
                .scheme("http")
                .host(ip)
                .port(SamsungProto.PORT_WS)
                .addPathSegments("api/v2/applications")
                .addPathSegment(appId)
                .build()
            val req = Request.Builder()
                .url(url)
                .post("".toRequestBody("text/plain".toMediaType()))
                .build()
            restClientFor(ip).newCall(req).execute().use { resp ->
                if (resp.isSuccessful) CommandResult.Success else CommandResult.Error("HTTP ${resp.code}")
            }
        }.getOrElse { CommandResult.Error(it.message ?: "Failed to launch app") }
    }

    // ── Per-TV App Shortcuts persistence (reuses DeviceShortcutStore) ─────────

    fun loadShortcuts(): List<DeviceApp> {
        val key = pinnedTarget?.let { TvStore.shortcutsKeyFor(it.id) } ?: TvStore.shortcutsKey(prefs)
        if (!prefs.contains(key)) return defaultShortcuts()
        return DeviceShortcutStore.loadForKey(prefs, key)
    }

    fun saveShortcuts(apps: List<DeviceApp>) {
        val key = pinnedTarget?.let { TvStore.shortcutsKeyFor(it.id) } ?: TvStore.shortcutsKey(prefs)
        DeviceShortcutStore.saveForKey(prefs, key, apps)
    }

    internal fun defaultShortcuts(): List<DeviceApp> = listOf(
        DeviceApp("111299001912", "YouTube"),
        DeviceApp("3201907018807", "Netflix"),
        DeviceApp("3201910019365", "Prime Video"),
        DeviceApp("3201901017640", "Disney+"),
    )
}
