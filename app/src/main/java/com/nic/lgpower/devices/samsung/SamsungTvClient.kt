package com.nic.lgpower.devices.samsung

import android.content.Context
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.net.URL
import java.security.cert.X509Certificate
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager
import com.nic.lgpower.core.AppExecutors
import com.nic.lgpower.core.AppHttp
import com.nic.lgpower.core.LanNetwork
import com.nic.lgpower.core.NoDelaySocketFactory
import com.nic.lgpower.core.TvStore
import com.nic.lgpower.devices.webos.WebOsClient
import com.nic.lgpower.devices.webos.macList

/**
 * Persistent WebSocket + REST client for Samsung Smart TVs (Tizen 2016–2026).
 *
 * - Connects via `wss://<ip>:8002` with token auth on modern Tizen models, automatically falling
 *   back to `ws://<ip>:8001` on legacy 2016–2017 Tizen TVs without `TokenAuthSupport`.
 * - Persists the returned auth token in `client_key` and syncs to [TvStore] automatically.
 * - Supports native `Click`, `Press`, and `Release` remote key commands for smooth D-pad/volume
 *   holds, Base64 `SendInputString` typing, hybrid installed-app discovery, and Wake-on-LAN.
 */
class SamsungTvClient(context: Context) {

    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences("webos", Context.MODE_PRIVATE)

    val tvIp: String get() = prefs.getString("tv_ip", "") ?: ""
    val tvMac: String get() = prefs.getString("tv_mac", "") ?: ""
    var token: String
        get() = prefs.getString("client_key", "") ?: ""
        set(value) {
            prefs.edit().putString("client_key", value).apply()
            TvStore.syncFromLive(prefs)
        }

    var isFrameTv: Boolean
        get() = prefs.getBoolean("samsung_frame_${TvStore.activeId(prefs).orEmpty()}", false)
        set(value) {
            prefs.edit().putBoolean("samsung_frame_${TvStore.activeId(prefs).orEmpty()}", value).apply()
        }

    sealed class Result {
        data object Success : Result()
        data class Error(val message: String) : Result()
    }

    sealed class PairResult {
        data class Paired(val token: String, val info: SamsungProto.DeviceInfo?) : PairResult()
        data class Denied(val message: String) : PairResult()
        data class Error(val message: String) : PairResult()
    }

    companion object {
        // LAN-only OkHttpClient accepting Samsung Tizen's local self-signed port-8002 certificate
        private val wsClient: OkHttpClient by lazy {
            AppHttp.newLanTrustAllBuilder()
                .socketFactory(NoDelaySocketFactory(javax.net.SocketFactory.getDefault()))
                .connectTimeout(5, TimeUnit.SECONDS)
                .readTimeout(0, TimeUnit.MILLISECONDS)
                .pingInterval(15, TimeUnit.SECONDS)
                .build()
        }

        private val lock = Any()
        private val connectLock = Any()
        private val tokenAuthSupportByIp = java.util.concurrent.ConcurrentHashMap<String, Boolean>()
        @Volatile private var activeWs: WebSocket? = null
        @Volatile private var pendingWs: WebSocket? = null
        @Volatile private var activeIp: String = ""
        @Volatile private var activeReady: Boolean = false
        @Volatile private var pendingAppsLatch: CountDownLatch? = null
        @Volatile private var pendingAppsRef = AtomicReference<List<SamsungProto.InstalledApp>?>(null)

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

    private fun lanClientFor(ip: String): OkHttpClient {
        val net = if (LanNetwork.isTethered(appContext, ip)) null else LanNetwork.get(appContext)
        return if (net != null) {
            wsClient.newBuilder().socketFactory(NoDelaySocketFactory(net.socketFactory)).build()
        } else {
            wsClient
        }
    }

    /** Standalone key send to a specific Samsung TV IP without disturbing active device prefs. */
    fun sendKeyToTarget(ip: String, savedToken: String, key: String): Boolean =
        sendJsonToTarget(ip, savedToken, SamsungProto.sendKeyJson(SamsungProto.mapKey(key)))

    /**
     * Fast power toggle for a pinned Samsung TV: probes HTTP 8001 (1 s) first so a sleeping/off
     * TV wakes immediately via Wake-on-LAN instead of waiting through WebSocket timeouts.
     */
    fun togglePowerOnTarget(ip: String, savedToken: String, macStr: String): Result {
        if (ip.isBlank() || !WebOsClient.isPrivateLanHost(ip)) return Result.Error("Invalid TV IP")
        val info = SamsungDiscovery.probe(appContext, ip, timeoutMs = 1_000)?.info
        if (info == null || info.isStandby) {
            if (macList(macStr).isNotEmpty()) {
                com.nic.lgpower.core.WakeOnLan.send(appContext, ip, macStr, repeats = 3, repeatDelayMs = 50L)
                return Result.Success
            }
            if (info == null) return Result.Error("TV is off and no MAC address is saved for Wake-on-LAN")
        }
        if (sendKeyToTarget(ip, savedToken, SamsungProto.KEY_POWER)) return Result.Success
        if (macList(macStr).isNotEmpty()) {
            com.nic.lgpower.core.WakeOnLan.send(appContext, ip, macStr, repeats = 3, repeatDelayMs = 50L)
            return Result.Success
        }
        return Result.Error("Could not reach TV")
    }

    private fun sendJsonToTarget(ip: String, savedToken: String, json: String): Boolean {
        if (ip.isBlank() || !WebOsClient.isPrivateLanHost(ip)) return false

        // Fast path: reuse warm shared WebSocket if already connected to this exact Samsung TV
        val warmWs = synchronized(lock) { if (activeReady && activeIp == ip) activeWs else null }
        if (warmWs != null && warmWs.send(json)) return true

        val overallDeadline = System.currentTimeMillis() + 5_500L
        fun tryOnce(secure: Boolean): Boolean {
            val rem = (overallDeadline - System.currentTimeMillis()).coerceAtMost(2_800L)
            if (rem < 500L) return false
            val latch = CountDownLatch(1)
            val okRef = java.util.concurrent.atomic.AtomicBoolean(false)
            val url = SamsungProto.remoteUrl(ip, token = savedToken, secure = secure)
            val req = Request.Builder().url(url).build()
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
        resetConnection()
        val info = SamsungDiscovery.probe(appContext, ip, timeoutMs = 1500)?.info
        val useSecure = info?.tokenAuthSupport ?: true
        if (info != null) {
            tokenAuthSupportByIp[ip] = info.tokenAuthSupport
        }

        val first = openAndWaitForConnect(
            ip,
            existingToken = "",
            secure = useSecure,
            timeoutMs = timeoutMs,
            persistToken = false,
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
            ).let { res ->
                if (res is PairResult.Paired) PairResult.Paired(res.token, info) else res
            }
        }
        return if (first is PairResult.Paired) PairResult.Paired(first.token, info) else first
    }

    private fun openAndWaitForConnect(
        ip: String,
        existingToken: String,
        secure: Boolean,
        timeoutMs: Long,
        persistToken: Boolean = true,
    ): PairResult {
        val latch = CountDownLatch(1)
        val resultRef = AtomicReference<PairResult?>(null)
        val url = SamsungProto.remoteUrl(ip, token = existingToken, secure = secure)
        val req = Request.Builder().url(url).build()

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
                        resultRef.compareAndSet(null, PairResult.Denied("Pairing denied on TV"))
                        latch.countDown()
                    }
                    SamsungProto.IncomingEvent.Timeout -> {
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
            pendingWs = ws
            prev
        }
        if (prevPending != null && prevPending !== ws) {
            AppExecutors.io { runCatching { prevPending.cancel() } }
        }

        val done = latch.await(timeoutMs, TimeUnit.MILLISECONDS)
        if (!done) {
            synchronized(lock) { if (pendingWs === ws) pendingWs = null }
            runCatching { ws.cancel() }
            return PairResult.Error("Timed out waiting for TV to accept pairing")
        }
        return resultRef.get() ?: PairResult.Error("Connection closed")
    }

    /** Ensures the persistent WebSocket is connected for the active Samsung TV. */
    private fun ensureConnected(): Result {
        val ip = tvIp
        if (ip.isBlank()) return Result.Error("No TV IP configured")
        synchronized(lock) {
            if (activeWs != null && activeReady && activeIp == ip) return Result.Success
        }
        return synchronized(connectLock) {
            synchronized(lock) {
                if (activeWs != null && activeReady && activeIp == ip) return Result.Success
            }
            val secure = tokenAuthSupportByIp[ip] ?: true
            val res = openAndWaitForConnect(ip, existingToken = token, secure = secure, timeoutMs = 5_000L)
            when (res) {
                is PairResult.Paired -> Result.Success
                is PairResult.Denied -> Result.Error(res.message)
                is PairResult.Error -> {
                    if (secure && token.isBlank()) {
                        val fallback = openAndWaitForConnect(ip, existingToken = "", secure = false, timeoutMs = 4_000L)
                        if (fallback is PairResult.Paired) {
                            tokenAuthSupportByIp[ip] = false
                            return@synchronized Result.Success
                        }
                    } else if (!secure) {
                        val fallback = openAndWaitForConnect(ip, existingToken = token, secure = true, timeoutMs = 4_000L)
                        if (fallback is PairResult.Paired) {
                            tokenAuthSupportByIp[ip] = true
                            return@synchronized Result.Success
                        }
                    }
                    Result.Error(res.message)
                }
            }
        }
    }

    private fun sendRaw(json: String): Result {
        val conn = ensureConnected()
        if (conn is Result.Error) return conn
        val ws = synchronized(lock) { activeWs } ?: return Result.Error("Disconnected")
        return if (ws.send(json)) Result.Success else {
            resetConnection()
            val retry = ensureConnected()
            if (retry is Result.Error) return retry
            val ws2 = synchronized(lock) { activeWs } ?: return Result.Error("Disconnected")
            if (ws2.send(json)) Result.Success else Result.Error("Failed to send command")
        }
    }

    /** Sends a single click of a logical or Samsung `KEY_*` code. */
    fun sendKey(key: String): Result = sendRaw(SamsungProto.sendKeyJson(SamsungProto.mapKey(key), "Click"))

    /** Native Tizen key hold start (`Cmd: "Press"`). Pair with [sendKeyUp]. */
    fun sendKeyDown(key: String): Result = sendRaw(SamsungProto.sendKeyJson(SamsungProto.mapKey(key), "Press"))

    /** Native Tizen key hold release (`Cmd: "Release"`). */
    fun sendKeyUp(key: String): Result = sendRaw(SamsungProto.sendKeyJson(SamsungProto.mapKey(key), "Release"))

    /** Sends text to an active Tizen IME text field using Base64 `SendInputString`. */
    fun sendText(text: String, finishInput: Boolean = true): Result {
        val r = sendRaw(SamsungProto.sendInputStringJson(text))
        if (r is Result.Error) return r
        if (finishInput) sendRaw(SamsungProto.sendInputEndJson())
        return Result.Success
    }

    /** Queries live TV power state via `GET http://<ip>:8001/api/v2/`. */
    fun probeInfo(timeoutMs: Int = 1200): SamsungProto.DeviceInfo? {
        val ip = tvIp
        if (ip.isBlank()) return null
        return SamsungDiscovery.probe(appContext, ip, timeoutMs)?.info?.also { info ->
            tokenAuthSupportByIp[ip] = info.tokenAuthSupport
            if (info.frameTvSupport) isFrameTv = true
            if (info.wifiMac.isNotBlank() && tvMac.isBlank()) {
                prefs.edit().putString("tv_mac", info.wifiMac).apply()
                TvStore.syncFromLive(prefs)
            }
        }
    }

    /**
     * Smart power toggle:
     * - If the TV is unreachable or reports `PowerState == "standby"`, wakes it via Wake-on-LAN.
     * - If the TV is `"on"`, sends `KEY_POWER` (or 3s hold on Frame TV when [fullPowerOff] is true).
     */
    fun togglePower(fullPowerOff: Boolean = false): Result {
        val info = probeInfo(timeoutMs = 1000)
        if (info == null || info.isStandby) {
            return if (macList(tvMac).isNotEmpty()) {
                sendWakeOnLan()
                Result.Success
            } else if (info != null) {
                sendKey(SamsungProto.KEY_POWER)
            } else {
                Result.Error("TV is off and no MAC address is saved for Wake-on-LAN")
            }
        }
        return if (fullPowerOff && info.frameTvSupport) {
            val down = sendKeyDown(SamsungProto.KEY_POWER)
            if (down is Result.Error) return down
            runCatching { Thread.sleep(3000) }
            sendKeyUp(SamsungProto.KEY_POWER)
        } else {
            sendKey(SamsungProto.KEY_POWER)
        }
    }

    /** Sends Wake-on-LAN magic packets to every saved MAC address for this Samsung TV. */
    fun sendWakeOnLan() {
        com.nic.lgpower.core.WakeOnLan.send(appContext, tvIp, tvMac, repeats = 3, repeatDelayMs = 50L)
    }

    /**
     * Fetches installed apps using a hybrid strategy for full 2016–2026 Tizen compatibility:
     * 1. Queries `ed.installedApp.get` over the open WebSocket (works on 2016–2021 TVs).
     * 2. On 2020–2026 TVs where `ed.installedApp.get` is restricted/empty, probes
     *    `GET http://<ip>:8001/api/v2/applications/<appId>` across [SamsungProto.POPULAR_TIZEN_APPS].
     * 3. Falls back to the curated catalog if REST probing is also blocked.
     */
    fun fetchInstalledApps(): List<WebOsClient.TvApp> {
        val fromWs = queryAppsViaWebSocket()
        if (fromWs.isNotEmpty()) {
            return fromWs.map { WebOsClient.TvApp(it.id, it.title) }.sortedBy { it.title.lowercase() }
        }
        val fromRest = probePopularAppsViaRest()
        val chosen = if (fromRest.isNotEmpty()) fromRest else SamsungProto.POPULAR_TIZEN_APPS
        return chosen.map { WebOsClient.TvApp(it.id, it.title) }
    }

    private fun queryAppsViaWebSocket(): List<SamsungProto.InstalledApp> {
        val latch = CountDownLatch(1)
        pendingAppsRef.set(null)
        pendingAppsLatch = latch
        if (sendRaw(SamsungProto.getInstalledAppsJson()) is Result.Error) {
            pendingAppsLatch = null
            return emptyList()
        }
        latch.await(2200, TimeUnit.MILLISECONDS)
        pendingAppsLatch = null
        return pendingAppsRef.getAndSet(null).orEmpty()
    }

    private fun probePopularAppsViaRest(): List<SamsungProto.InstalledApp> {
        val ip = tvIp
        if (ip.isBlank()) return emptyList()
        val installed = Collections.synchronizedList(mutableListOf<SamsungProto.InstalledApp>())
        val catalog = SamsungProto.POPULAR_TIZEN_APPS
        val latch = CountDownLatch(catalog.size)
        val pool = Executors.newFixedThreadPool(10)
        val lan = if (LanNetwork.isTethered(appContext, ip)) null else LanNetwork.get(appContext)
        for (app in catalog) {
            pool.submit {
                try {
                    val url = URL("http://$ip:${SamsungProto.PORT_WS}/api/v2/applications/${app.id}")
                    val conn = (lan?.openConnection(url) ?: url.openConnection()) as java.net.HttpURLConnection
                    conn.requestMethod = "GET"
                    conn.connectTimeout = 450
                    conn.readTimeout = 450
                    val code = conn.responseCode
                    conn.disconnect()
                    if (code in 200..299) installed.add(app)
                } catch (_: Exception) {
                } finally {
                    latch.countDown()
                }
            }
        }
        latch.await(2500, TimeUnit.MILLISECONDS)
        pool.shutdownNow()
        return installed.sortedBy { it.title.lowercase() }
    }

    /** Launches an installed Samsung Tizen app via WebSocket `ed.apps.launch` with REST POST fallback. */
    fun launchApp(appId: String): Result = launchAppOnTarget(tvIp, token, appId, useActiveSession = true)

    /** Launches an installed Samsung Tizen app on a specific pinned TV IP without disturbing active prefs. */
    fun launchAppOnTarget(
        ip: String,
        savedToken: String,
        appId: String,
        useActiveSession: Boolean = false,
    ): Result {
        if (ip.isBlank() || !WebOsClient.isPrivateLanHost(ip)) return Result.Error("No Samsung TV IP configured")
        val known = SamsungProto.POPULAR_TIZEN_APPS.firstOrNull { it.id == appId }
        val actionType = known?.actionType
            ?: if (appId.startsWith("org.tizen.")) "NATIVE_LAUNCH" else "DEEP_LINK"
        val wsOk = if (useActiveSession) {
            sendRaw(SamsungProto.launchAppJson(appId, actionType)) is Result.Success
        } else {
            sendJsonToTarget(ip, savedToken, SamsungProto.launchAppJson(appId, actionType))
        }
        if (wsOk) return Result.Success
        // REST fallback: POST http://<ip>:8001/api/v2/applications/<appId>
        return runCatching {
            val req = Request.Builder()
                .url("http://$ip:${SamsungProto.PORT_WS}/api/v2/applications/$appId")
                .post("".toRequestBody("text/plain".toMediaType()))
                .build()
            lanClientFor(ip).newCall(req).execute().use { resp ->
                if (resp.isSuccessful) Result.Success else Result.Error("HTTP ${resp.code}")
            }
        }.getOrElse { Result.Error(it.message ?: "Failed to launch app") }
    }

    // ── Per-TV App Shortcuts persistence (reuses TvStore.shortcutsKey) ────────

    fun loadShortcuts(): List<WebOsClient.TvApp> {
        val json = prefs.getString(TvStore.shortcutsKey(prefs), null) ?: return defaultShortcuts()
        return runCatching {
            val arr = JSONArray(json)
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                WebOsClient.TvApp(o.getString("id"), o.getString("title"))
            }
        }.getOrElse { defaultShortcuts() }
    }

    fun saveShortcuts(apps: List<WebOsClient.TvApp>) {
        val arr = JSONArray()
        apps.forEach { arr.put(JSONObject().put("id", it.id).put("title", it.title)) }
        prefs.edit().putString(TvStore.shortcutsKey(prefs), arr.toString()).apply()
    }

    private fun defaultShortcuts(): List<WebOsClient.TvApp> = listOf(
        WebOsClient.TvApp("111299001912", "YouTube"),
        WebOsClient.TvApp("3201907018807", "Netflix"),
        WebOsClient.TvApp("3201910019365", "Prime Video"),
        WebOsClient.TvApp("3201901017640", "Disney+"),
    )
}
