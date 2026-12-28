package com.nic.lgpower.devices.webos

import android.content.Context
import com.nic.lgpower.TestLog
import com.nic.lgpower.core.AppExecutors
import com.nic.lgpower.core.AppPrefs
import com.nic.lgpower.core.DeviceApp
import com.nic.lgpower.core.DeviceInputSource
import com.nic.lgpower.core.TvStore
import com.nic.lgpower.core.network.AppHttp
import com.nic.lgpower.core.network.LanHostValidator
import com.nic.lgpower.core.network.LanNetwork
import java.security.cert.X509Certificate
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.ReentrantLock
import javax.net.SocketFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager
import kotlin.concurrent.withLock
import kotlin.math.abs
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import com.nic.lgpower.core.network.macList
import com.nic.lgpower.core.network.scrubAddresses
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

class WebOsClient(
    appContext: Context,
    internal val pinnedTarget: TvStore.Tv? = null,
) {

    // Sessions outlive the Activity that opened them, so nothing here may hold an Activity
    internal val context: Context = appContext.applicationContext

    internal val prefs = AppPrefs.get(context)

    val tvIp: String get() = pinnedTarget?.ip ?: (prefs.getString("tv_ip", DEFAULT_TV_IP) ?: DEFAULT_TV_IP)
    val tvMac: String get() = pinnedTarget?.mac ?: (prefs.getString("tv_mac", "") ?: "")
    internal fun savedClientKey(): String? =
        if (pinnedTarget != null) pinnedTarget.clientKey.ifBlank { null }
        else prefs.getString("client_key", null)

    fun saveTvIp(ip: String) {
        if (pinnedTarget == null) prefs.edit().putString("tv_ip", ip).apply()
    }
    fun saveTvMac(mac: String) {
        if (pinnedTarget == null) prefs.edit().putString("tv_mac", mac).apply()
    }

    fun getMacFromDevice(): String? {
        if (buildWsRequest() == null) return null
        val reply = commandSession().send(
            "ssap://com.webos.service.connectionmanager/getinfo",
            JSONObject(), timeoutSecs = 8
        )
        return macsFrom((reply as? CmdReply.Ok)?.payload).joinToString(", ").ifEmpty { null }
    }

    // getinfo reports the Wi-Fi and the wired MAC whichever interface is plugged in,
    // and only the live one wakes the TV, so both are kept and both get a packet.
    internal fun macsFrom(payload: JSONObject?): List<String> =
        listOf("wifiInfo", "wiredInfo").mapNotNull {
            payload?.optJSONObject(it)?.optString("macAddress")?.takeIf { m -> m.isNotEmpty() }
        }

    /** Adds what the TV reports to the saved MACs without dropping one typed in by hand. */
    internal fun mergeMacs(found: List<String>) {
        if (pinnedTarget != null) return
        val saved = macList(tvMac)
        val merged = (saved + found).distinctBy { it.uppercase(Locale.ROOT) }
        if (merged != saved) {
            prefs.edit().putString("tv_mac", merged.joinToString(", ")).apply()
            TvStore.syncFromLive(prefs)
        }
    }

    fun sendWakeOnLan() = sendWakeOnLanTo(tvIp, tvMac)

    fun sendWakeOnLanTo(ip: String, macStr: String) {
        com.nic.lgpower.core.network.WakeOnLan.send(context, ip, macStr)
    }

    sealed class Result {
        object Success : Result()
        object NeedsPairing : Result()
        data class Error(val message: String) : Result()
    }

    internal fun buildClient(pingIntervalSecs: Long = 0, targetHost: String = tvIp): OkHttpClient =
        AppHttp.lanClientFor(
            context = context,
            targetIp = targetHost,
            trustAll = true,
            connectTimeoutMs = 3_000L,
            readTimeoutMs = 3_000L,
            pingIntervalSecs = pingIntervalSecs,
        )

    // webOS 25/26 firmware silently drops registrations carrying the legacy
    // com.lge.test signed manifest (no prompt, no reply). A flat merged
    // permissions list without signatures pairs on both old and new firmware —
    // mirrors aiowebostv's webOS 26 handshake fix (home-assistant-libs #719).
    internal fun buildRegistration(clientKey: String?) = JSONObject().apply {
        put("id", "reg_0")
        put("type", "register")
        put("payload", JSONObject().apply {
            put("forcePairing", false)
            put("pairingType", "PROMPT")
            if (clientKey != null) put("client-key", clientKey)
            put("manifest", JSONObject().apply {
                put("manifestVersion", 1)
                put("appVersion", "1.1")
                put("permissions", JSONArray().apply {
                    put("APP_TO_APP"); put("CLOSE")
                    put("CONTROL_AUDIO"); put("CONTROL_DISPLAY")
                    put("CONTROL_INPUT_JOYSTICK"); put("CONTROL_INPUT_MEDIA_PLAYBACK")
                    put("CONTROL_INPUT_MEDIA_RECORDING"); put("CONTROL_INPUT_TEXT")
                    put("CONTROL_INPUT_TV"); put("CONTROL_MOUSE_AND_KEYBOARD")
                    put("CONTROL_POWER"); put("CONTROL_TV_SCREEN")
                    put("LAUNCH"); put("LAUNCH_WEBAPP")
                    put("READ_APP_STATUS"); put("READ_COUNTRY_INFO")
                    put("READ_CURRENT_CHANNEL"); put("READ_INPUT_DEVICE_LIST")
                    put("READ_INSTALLED_APPS"); put("READ_LGE_SDX")
                    put("READ_LGE_TV_INPUT_EVENTS"); put("READ_NETWORK_STATE")
                    put("READ_NOTIFICATIONS"); put("READ_POWER_STATE")
                    put("READ_RUNNING_APPS"); put("READ_SETTINGS")
                    put("READ_TV_CHANNEL_LIST"); put("READ_TV_CURRENT_TIME")
                    put("READ_UPDATE_INFO"); put("SEARCH")
                    put("TEST_OPEN"); put("TEST_PROTECTED"); put("TEST_SECURE")
                    put("UPDATE_FROM_REMOTE_APP")
                    put("WRITE_NOTIFICATION_ALERT"); put("WRITE_NOTIFICATION_TOAST")
                    put("WRITE_SETTINGS")
                })
            })
        })
    }.toString()

    // A hand-edited address that is not a valid private LAN host is refused before opening TLS
    internal fun buildWsRequest(): Request? {
        val host = tvIp.trim()
        if (host.isEmpty() || !com.nic.lgpower.core.network.LanHostValidator.isPrivateLanHost(host)) return null
        val urlHost = com.nic.lgpower.core.network.LanHostValidator.formatUrlHost(host)
        return runCatching { Request.Builder().url("wss://$urlHost:$TV_PORT").build() }.getOrNull()
    }

    // ── Persistent command session ────────────────────────────────────────────
    // One shared WebSocket connection for all SSAP commands. Requests are multiplexed
    // by unique ID — multiple threads can send concurrently without per-command TLS overhead.

    internal sealed class CmdReply {
        data class Ok(val payload: JSONObject?) : CmdReply()
        object NeedsPairing : CmdReply()
        data class Err(val msg: String) : CmdReply()
    }

    internal enum class CmdState { CONNECTING, READY, NEEDS_PAIRING, DEAD }

    internal inner class CommandSession {

        @Volatile private var http: OkHttpClient? = null
        val ip = tvIp
        @Volatile private var ws: WebSocket? = null
        @Volatile private var socket: WebSocket? = null
        @Volatile var state = CmdState.CONNECTING
            private set
        @Volatile var diedAt = 0L
            private set
        @Volatile private var deadReason: String? = null
        val createdAt = System.currentTimeMillis()
        @Volatile private var lastActiveAt = createdAt
        // lastActiveAt also counts our own sends, which would hide a TV that went quiet
        @Volatile private var lastRxAt = 0L
        private val deathLogged = AtomicBoolean(false)
        // What the TV said when it closed its side; onClosed alone only knows our echo of it
        @Volatile private var peerClose: String? = null
        // The TV answered the registration with an error after showing its prompt (denied or timed out)
        @Volatile var pairingRejected = false
            private set
        // The socket completed its upgrade. A session that died without ever getting this far
        // stalled in connect/TLS, which says nothing about the TV being in standby
        @Volatile var opened = false
            private set
        private val readyLatch = CountDownLatch(1)
        private val deathLatch = CountDownLatch(1)
        private val pending = ConcurrentHashMap<String, Pair<AtomicReference<CmdReply>, CountDownLatch>>()
        private val subscriptions = ConcurrentHashMap<String, (JSONObject?) -> Unit>()
        // Callers that want whole frames, errors included, instead of the parsed payload
        private val rawListeners = ConcurrentHashMap<String, (JSONObject, String) -> Unit>()
        // The TV's answer to our registration, kept for the keyboard test's report
        @Volatile var registeredFrame: String? = null
            private set
        private val seq = AtomicInteger(0)
        val sid = "cmd${cmdSids.incrementAndGet()}"

        // Builds the client and opens the socket on the creating thread, outside the
        // shared-state lock, so a main-thread resetConnection() never waits on it
        fun connect() {
            try { open() } catch (e: Exception) {
                deadReason = e.message
                die(CmdReply.Err(e.message ?: "Connection failed"), "open threw ${e.javaClass.simpleName}: ${scrubAddresses(e.message)}")
            }
        }

        private fun open() {
            if (state == CmdState.DEAD) return
            val req = buildWsRequest()
            if (req == null) {
                state = CmdState.DEAD
                readyLatch.countDown()
                deathLatch.countDown()
            } else {
                val savedKey = savedClientKey()
                // Pings surface a dead TV (unplugged, Wi-Fi dropped) within a couple of intervals
                // instead of leaving a silent socket that only fails once a command times out
                val client = buildClient(pingIntervalSecs = 15)
                http = client
                if (state == CmdState.DEAD) return
                TestLog.sock("cmd", sid, "connect")
                socket = client.newWebSocket(req, object : WebSocketListener() {
                    override fun onOpen(webSocket: WebSocket, response: Response) {
                        opened = true
                        TestLog.sock("cmd", sid, "open")
                        val accepted = synchronized(this@CommandSession) {
                            if (state == CmdState.DEAD) {
                                false
                            } else {
                                this@CommandSession.ws = webSocket
                                true
                            }
                        }
                        if (!accepted) {
                            webSocket.close(1000, null)
                            return
                        }
                        webSocket.send(buildRegistration(savedKey))
                    }
                    override fun onMessage(webSocket: WebSocket, text: String) {
                        lastActiveAt = System.currentTimeMillis()
                        lastRxAt = lastActiveAt
                        val json = runCatching { JSONObject(text) }.getOrNull() ?: return
                        val type = json.optString("type")
                        val id   = json.optString("id")
                        rawListeners[id]?.let { it(json, text); return }
                        when {
                            type == "registered" -> {
                                registeredFrame = text
                                // A reply that outlives a TV switch belongs to the old TV and must
                                // not overwrite the new one's key or MACs
                                val current = ip == tvIp
                                val key = json.optJSONObject("payload")?.optString("client-key")
                                if (pinnedTarget == null && current && !key.isNullOrEmpty()) {
                                    prefs.edit().putString("client_key", key).apply()
                                    TvStore.syncFromLive(prefs)
                                }
                                // The TV can hand back the key the pointer already failed with
                                if (current) sharedPointerSession?.pairingDone()
                                // Fewer than two means a pairing from before both MACs were kept
                                if (current && macList(tvMac).size < 2) {
                                    webSocket.send(JSONObject().apply {
                                        put("id", "s_mac"); put("type", "request")
                                        put("uri", "ssap://com.webos.service.connectionmanager/getinfo")
                                    }.toString())
                                }
                                TestLog.sock("cmd", sid, "registered")
                                state = CmdState.READY
                                readyLatch.countDown()
                            }
                            type == "response" && id == "reg_0" -> {
                                // TV challenged registration — user must accept pairing prompt
                                TestLog.sock("cmd", sid, "prompt")
                                state = CmdState.NEEDS_PAIRING
                                readyLatch.countDown()
                                failAll(CmdReply.NeedsPairing)
                            }
                            type == "error" && id == "reg_0" -> {
                                // The prompt was denied or timed out; the socket is no use any more
                                pairingRejected = state == CmdState.NEEDS_PAIRING
                                deadReason = json.optString("error").ifEmpty { null }
                                die(CmdReply.Err(deadReason ?: "Pairing failed"), "registration error: ${scrubAddresses(deadReason)}")
                                webSocket.close(1000, null)
                            }
                            type == "response" && id == "s_mac" -> {
                                if (ip == tvIp) mergeMacs(macsFrom(json.optJSONObject("payload")))
                            }
                            type == "response" && subscriptions.containsKey(id) ->
                                subscriptions[id]?.invoke(json.optJSONObject("payload"))
                            type == "error" && subscriptions.containsKey(id) ->
                                subscriptions[id]?.invoke(null)
                            type == "response" -> {
                                val (ref, latch) = pending.remove(id) ?: return
                                val payload = json.optJSONObject("payload")
                                val reply = if (responseFailed(json))
                                    CmdReply.Err(frameErrorText(json) ?: "Command rejected by TV")
                                else
                                    CmdReply.Ok(payload)
                                TestLog.res(sid, id, reply is CmdReply.Ok, (reply as? CmdReply.Err)?.msg)
                                ref.set(reply); latch.countDown()
                            }
                            type == "error" -> {
                                val (ref, latch) = pending.remove(id) ?: return
                                TestLog.res(sid, id, false, frameErrorText(json))
                                ref.set(CmdReply.Err(frameErrorText(json) ?: "Unknown error"))
                                latch.countDown()
                            }
                        }
                    }
                    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                        TestLog.sock("cmd", sid, "fail", reason = t.message)
                        deadReason = t.message
                        die(CmdReply.Err(t.message ?: "Connection failed"), "failure ${t.javaClass.simpleName}: ${scrubAddresses(t.message)}")
                    }
                    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                        TestLog.sock("cmd", sid, "closing", code, reason.ifEmpty { null })
                        // A TV in standby accepts the upgrade and then closes with
                        // "Try Again Later (EWS)"; finish the handshake so onClosed fires promptly
                        deadReason = reason.ifEmpty { null }
                        peerClose = "peer closed code=$code reason=${reason.ifEmpty { "none" }}"
                        webSocket.close(1000, null)
                    }
                    override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                        TestLog.sock("cmd", sid, "close", code, reason.ifEmpty { null })
                        die(CmdReply.Err("Connection closed"), peerClose ?: "closed code=$code reason=${reason.ifEmpty { "none" }}")
                    }
                })
                if (state == CmdState.DEAD) socket?.cancel()
            }
        }

        private fun die(reply: CmdReply, cause: String) {
            if (state != CmdState.DEAD) diedAt = System.currentTimeMillis()
            state = CmdState.DEAD; ws = null
            readyLatch.countDown(); deathLatch.countDown()
            failAll(reply)
            // The pointer socket has no ping of its own, so it can sit half-open after the
            // TV drops; the pinging command socket is the one that notices
            // A pointer still inside its connect deadline is left to finish: the power watcher
            // loses sessions every few seconds while the TV wakes.
            // A pointer that carried input moments ago is kept too: it is evidently still
            // delivering, and replacing it mid-drag stalls the cursor until a new command session
            // registers, then lands everything moved meanwhile as one jump
            val pointer = if (sharedCommandSession === this) {
                when {
                    sharedPointerSession == null -> "none"
                    dropPointerSession { !it.isDead && !it.isConnecting && !it.inUse() } -> "dropped"
                    else -> "kept"
                }
            } else "unshared"
            // close() runs die() again when the socket's own close callback arrives; only the first cause is the real one
            if (deathLogged.compareAndSet(false, true)) {
                val now = System.currentTimeMillis()
                val line = sessionDeathLine(cause, now - createdAt, if (lastRxAt == 0L) null else now - lastRxAt, pointer)
                android.util.Log.i(CONN_TAG, line)
            }
        }

        private fun failAll(reply: CmdReply) {
            val snapshot = HashMap(pending); pending.clear()
            snapshot.values.forEach { (ref, latch) -> ref.set(reply); latch.countDown() }
        }

        fun send(uri: String, payload: JSONObject = JSONObject(), timeoutSecs: Long = 6): CmdReply {
            // Nobody reuses a session past its connect grace, so waiting longer only delays the caller's fallback
            readyLatch.await(minOf(8_000L, createdAt + CONNECT_GRACE_MS - System.currentTimeMillis()).coerceAtLeast(0), TimeUnit.MILLISECONDS)
            if (state != CmdState.READY) return when (state) {
                CmdState.NEEDS_PAIRING -> CmdReply.NeedsPairing
                CmdState.DEAD -> CmdReply.Err("Can't connect to TV" + (deadReason?.let { " ($it)" } ?: ""))
                else -> CmdReply.Err("Timeout. Is the TV on and reachable?")
            }
            lastActiveAt = System.currentTimeMillis()
            val id = "c${seq.incrementAndGet()}"
            val resultRef = AtomicReference<CmdReply>(CmdReply.Err("Timeout. Is the TV on and reachable?"))
            val latch = CountDownLatch(1)
            pending[id] = Pair(resultRef, latch)
            val currentWs = ws
            val msg = JSONObject().apply {
                put("id", id); put("type", "request"); put("uri", uri); put("payload", payload)
            }.toString()
            if (currentWs == null || state != CmdState.READY) {
                pending.remove(id)
                return CmdReply.Err("Not connected")
            }
            // Logged before the send so the reply, which arrives on another thread, can never be logged first.
            TestLog.req(sid, id, uri)
            if (!currentWs.send(msg)) {
                pending.remove(id)
                TestLog.res(sid, id, false, "send failed")
                return CmdReply.Err("Not connected")
            }
            if (!latch.await(timeoutSecs, TimeUnit.SECONDS)) pending.remove(id)
            return resultRef.get()
        }

        fun awaitDeath() { deathLatch.await() }

        /** Closed by a resume check that found it silent, so the power watcher reconnects without its standby pause. */
        @Volatile var replacedAsStale = false

        /** True when the TV answers a request on this socket within [maxMs]. Any reply counts, an error included. */
        fun answersWithin(maxMs: Long): Boolean {
            val answered = CountDownLatch(1)
            val id = exchange("request", POWER_STATE_URI, JSONObject()) { _, _ -> answered.countDown() } ?: return false
            try {
                return awaitReply(answered, { state == CmdState.READY }, maxMs)
            } finally {
                endExchange(id, unsubscribe = false)
            }
        }

        fun subscribe(uri: String, listener: (JSONObject?) -> Unit): String? {
            val id = "s${seq.incrementAndGet()}"
            subscriptions[id] = listener
            val msg = JSONObject().apply {
                put("id", id); put("type", "subscribe"); put("uri", uri); put("payload", JSONObject())
            }.toString()
            if (state != CmdState.READY || ws?.send(msg) != true) { subscriptions.remove(id); return null }
            return id
        }

        fun unsubscribe(id: String) {
            if (subscriptions.remove(id) == null) return
            ws?.send(JSONObject().put("id", id).put("type", "unsubscribe").toString())
        }

        /** Sends a frame and passes every frame the TV tags with its id to [listener] untouched. */
        fun exchange(type: String, uri: String, payload: JSONObject, listener: (JSONObject, String) -> Unit): String? {
            val id = "k${seq.incrementAndGet()}"
            rawListeners[id] = listener
            val msg = JSONObject().apply {
                put("id", id); put("type", type); put("uri", uri); put("payload", payload)
            }.toString()
            if (state != CmdState.READY || ws?.send(msg) != true) { rawListeners.remove(id); return null }
            lastActiveAt = System.currentTimeMillis()
            return id
        }

        fun endExchange(id: String, unsubscribe: Boolean) {
            if (rawListeners.remove(id) == null || !unsubscribe) return
            ws?.send(JSONObject().put("id", id).put("type", "unsubscribe").toString())
        }

        // A session mid-handshake is shared rather than replaced: concurrent callers
        // (slider send loops, the power watcher, value refreshes) used to each open a new
        // socket and kill the previous one, so under load nothing ever finished connecting.
        // Always compare against the caller's target IP rather than this session creator's live
        // prefs so pinned widgets & QuickPad reuse live sessions seamlessly after switching devices.
        fun isUsableFor(wantIp: String): Boolean = when (state) {
            CmdState.READY, CmdState.NEEDS_PAIRING -> ws != null
            CmdState.CONNECTING -> System.currentTimeMillis() - createdAt < CONNECT_GRACE_MS
            CmdState.DEAD -> false
        } && ip == wantIp

        /** The TV is showing its pairing prompt for this session. */
        fun pairingPromptShowingFor(wantIp: String) = state == CmdState.NEEDS_PAIRING && ip == wantIp

        /** Connecting or registered: the TV is at least answering. */
        fun maybeUpFor(wantIp: String) =
            (state == CmdState.READY || (state == CmdState.CONNECTING && isUsableFor(wantIp))) && ip == wantIp

        /** Recent traffic or a request in flight: replacing it now would abort live work. */
        fun inUse() = state != CmdState.DEAD &&
            (pending.isNotEmpty() || System.currentTimeMillis() - lastActiveAt < RESET_KEEP_MS)

        /** Waits for the handshake to settle, for as long as the session may still count as connecting. */
        fun awaitSettled(maxMs: Long = CONNECT_GRACE_MS) {
            val left = minOf(maxMs, createdAt + CONNECT_GRACE_MS - System.currentTimeMillis())
            if (left > 0) readyLatch.await(left, TimeUnit.MILLISECONDS)
        }

        fun close(why: String = "own close") {
            val open = ws
            die(CmdReply.Err("Session closed"), why)
            if (open != null) open.close(1000, null) else socket?.cancel()
        }
    }

    // The sessions are process-wide: every WebOsClient (remote, settings, widgets,
    // trampolines) shares one command and one pointer connection instead of opening its own
    internal fun commandSession(): CommandSession {
        val fresh: CommandSession
        val old: CommandSession?
        val wantIp = tvIp
        synchronized(stateLock) {
            val ex = sharedCommandSession
            if (ex != null && ex.isUsableFor(wantIp)) return ex
            old = ex
            fresh = CommandSession()
            sharedCommandSession = fresh
        }
        if (old != null) { old.close("replaced"); dropPointerSession { it.ip != wantIp || it.shouldRetire } }
        fresh.connect()
        return fresh
    }

    // A dead session stays put on purpose: it carries the retry pause and the pairing backoff
    private fun dropPointerSession(where: (PointerSession) -> Boolean): Boolean {
        val pointer = synchronized(stateLock) {
            sharedPointerSession?.takeIf(where)?.also { sharedPointerSession = null }
        }
        pointer?.close()
        return pointer != null
    }

    internal fun execute(uri: String, payload: JSONObject = JSONObject(), timeoutSecs: Long = 6): Result {
        resumeGate.await(RESUME_GATE_MAX_MS)
        return when (val r = commandSession().send(uri, payload, timeoutSecs)) {
            is CmdReply.Ok         -> Result.Success
            is CmdReply.NeedsPairing -> Result.NeedsPairing
            is CmdReply.Err        -> Result.Error(r.msg)
        }
    }

    // ── Pointer socket session ────────────────────────────────────────────────
    // Separate persistent connection for d-pad keys and touchpad input — uses a different
    // WebSocket URL obtained at runtime, not the SSAP command socket. One instance is shared
    // by everything; it is created cheaply and connects on a background thread, so it is safe
    // to ask for it from the UI thread.

    private enum class PtrState { CONNECTING, READY, DEAD }

    inner class PointerSession {
        @Volatile private var httpClient: OkHttpClient? = null
        @Volatile private var regSocket: WebSocket? = null
        @Volatile private var regOpen = false
        private val attempts = HandshakeAttempts()
        @Volatile private var ptrSocket: WebSocket? = null
        @Volatile private var pointerWs: WebSocket? = null
        @Volatile var failedAt = 0L
            private set
        @Volatile private var state = PtrState.CONNECTING
        @Volatile private var handedOff = false
        val ip = tvIp
        private val createdAt = System.currentTimeMillis()
        @Volatile private var lastActiveAt = createdAt
        // The pointer's own handshake gets POINTER_CONNECT_MS from the moment it may register,
        // not from creation: it waits for the command session first, and two slow
        // registrations in a row would otherwise eat the whole budget. Nothing outlives
        // CONNECT_GRACE_MS from creation, which is also as long as a caller waits for it.
        @Volatile private var connectDeadline = createdAt + POINTER_CONNECT_MS
        private val waiters = AtomicInteger(0)
        val sid = "ptr${ptrSids.incrementAndGet()}"
        private val frameSeq = AtomicInteger(0)
        private val readyLatch = CountDownLatch(1)

        /** Closed on purpose (replaced or reset) rather than failed, so it carries no retry pause. */
        @Volatile var retired = false
            private set

        // Registering without a valid key makes the TV show a pairing prompt, so this session
        // never retries that: it stays dead until the command session has stored a new key
        @Volatile private var needsPairing = false
        @Volatile private var pairingAt = 0L
        @Volatile private var keyUsed: String? = null

        // Input sent before the socket is open waits here and goes out on open
        private val lock = Any()
        private val queue = PointerQueue(System::currentTimeMillis, MAX_QUEUED_FRAMES, STALE_FRAME_MS)

        // Same sharing rule as the command session: a session that is still connecting
        // is kept, not replaced, so a held key can't keep killing every attempt.
        fun isUsableFor(wantIp: String): Boolean = when (state) {
            PtrState.READY -> pointerWs != null
            PtrState.CONNECTING -> System.currentTimeMillis() < connectDeadline
            PtrState.DEAD -> false
        } && ip == wantIp

        val isUsable get() = isUsableFor(tvIp)

        val isDead get() = state == PtrState.DEAD
        val isConnecting get() = state == PtrState.CONNECTING &&
            System.currentTimeMillis() < connectDeadline
        val shouldRetire get() = ip != tvIp || (state != PtrState.DEAD && !isUsable)

        val idleMs get() = System.currentTimeMillis() - lastActiveAt

        /** Recent traffic or a key waiting on it: replacing it now would abort live work. */
        fun inUse() = state != PtrState.DEAD &&
            (waiters.get() > 0 || System.currentTimeMillis() - lastActiveAt < RESET_KEEP_MS)

        fun pairingDone() { needsPairing = false }

        private fun markPairingMissing() { needsPairing = true; pairingAt = System.currentTimeMillis() }

        /** True while a retry would only ask the TV for pairing again. The block lapses so a lost reply can't pin it. */
        fun pairingStillMissing() = needsPairing &&
            System.currentTimeMillis() - pairingAt < PAIRING_BLOCK_MS &&
            savedClientKey().orEmpty() == keyUsed.orEmpty()

        fun connect() {
            TestLog.sock("ptr", sid, "connect")
            try { open(attempts.number()) } catch (e: Exception) { fail() }
        }

        // The TV sometimes answers the command socket and leaves this registration socket
        // without any TLS or upgrade reply. The read timeout would end it after 3 s and fail the
        // press with most of its deadline unused, while a fresh socket opens in about 100 ms.
        private fun retryUnopenedRegistration(attempt: Int) {
            val stale: WebSocket?
            val next: Int
            synchronized(lock) {
                if (state != PtrState.CONNECTING || retired) return
                if (connectDeadline - System.currentTimeMillis() < MIN_RETRY_LEFT_MS) return
                next = attempts.retry(attempt) ?: return
                stale = regSocket
            }
            stale?.cancel()
            try { open(next) } catch (e: Exception) { fail() }
        }

        private fun open(attempt: Int) {
            if (state == PtrState.DEAD) return
            val req = buildWsRequest()
            if (req == null) { fail(); return }
            val savedKey = savedClientKey()
            keyUsed = savedKey
            if (savedKey.isNullOrEmpty()) { markPairingMissing(); fail(); return }
            val client = buildClient()
            httpClient = client
            if (state == PtrState.DEAD) return
            if (attempts.mayRetry(attempt)) {
                watchdog.schedule({ retryUnopenedRegistration(attempt) }, REGISTRATION_OPEN_MS, TimeUnit.MILLISECONDS)
            }
            TestLog.sock("reg", sid, "connect")
            regSocket = client.newWebSocket(req,
                object : WebSocketListener() {
                    override fun onOpen(webSocket: WebSocket, response: Response) {
                        if (state == PtrState.DEAD || !attempts.markOpened(attempt)) { webSocket.close(1000, null); return }
                        regOpen = true
                        TestLog.sock("reg", sid, "open")
                        // Waits on its own thread: blocking this one would hold back the close a
                        // TV in standby sends straight after the upgrade
                        gateExecutor.execute { registerWhenCommandHas(webSocket) }
                    }
                    override fun onMessage(webSocket: WebSocket, text: String) {
                        if (!attempts.isCurrent(attempt)) return
                        val json = runCatching { JSONObject(text) }.getOrNull() ?: return
                        when (json.optString("type")) {
                            "registered" -> {
                                TestLog.sock("reg", sid, "registered")
                                val key = json.optJSONObject("payload")?.optString("client-key")
                                if (pinnedTarget == null && ip == tvIp && !key.isNullOrEmpty()) {
                                    prefs.edit().putString("client_key", key).apply()
                                    TvStore.syncFromLive(prefs)
                                }
                                webSocket.send(JSONObject().apply {
                                    put("id", "ptr_req")
                                    put("type", "request")
                                    put("uri", "ssap://com.webos.service.networkinput/getPointerInputSocket")
                                    put("payload", JSONObject())
                                }.toString())
                            }
                            "response" -> when (json.optString("id")) {
                                "ptr_req" -> {
                                    val socketPath = json.optJSONObject("payload")?.optString("socketPath")
                                    handedOff = true
                                    webSocket.close(1000, null)
                                    if (!socketPath.isNullOrEmpty()) openPointerSocket(client, socketPath, attempt)
                                    else fail()
                                }
                                // The TV is asking the user to accept a pairing prompt
                                "reg_0" -> {
                                    TestLog.sock("reg", sid, "prompt")
                                    markPairingMissing()
                                    webSocket.close(1000, null)
                                    fail()
                                }
                            }
                            // Any other error is an ordinary failure: only the prompt itself blocks retries
                            "error" -> {
                                webSocket.close(1000, null)
                                fail()
                            }
                        }
                    }
                    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                        TestLog.sock("reg", sid, "closing", code, reason.ifEmpty { null })
                        webSocket.close(1000, null)
                        if (!handedOff && attempts.isCurrent(attempt)) fail()
                    }
                    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                        TestLog.sock("reg", sid, "fail", reason = t.message)
                        if (handedOff || !attempts.isCurrent(attempt)) return
                        // No reply at all (refused, reset, TLS, timeout) is left to the pending
                        // retry instead of failing the press; an answer from the TV is final
                        if (!regOpen && response == null && attempts.mayRetry(attempt)) return
                        fail()
                    }
                }
            )
            if (state == PtrState.DEAD) regSocket?.cancel()
        }

        private fun registerWhenCommandHas(ws: WebSocket) {
            connectDeadline = createdAt + CONNECT_GRACE_MS
            val verdict = awaitCommandRegistered(this, connectDeadline)
            if (verdict == CmdState.READY) {
                connectDeadline = minOf(System.currentTimeMillis() + POINTER_CONNECT_MS, createdAt + CONNECT_GRACE_MS)
            }
            // Closed, past its deadline, or for a TV the user has since switched away from
            if (!isConnecting) { ws.close(1000, null); fail(); return }
            when (verdict) {
                CmdState.READY -> {
                    val key = savedClientKey()
                    // Registering without a key is a pairing request
                    if (key.isNullOrEmpty()) { ws.close(1000, null); fail(); return }
                    keyUsed = key
                    ws.send(buildRegistration(key))
                }
                CmdState.NEEDS_PAIRING -> { markPairingMissing(); ws.close(1000, null); fail() }
                else -> { ws.close(1000, null); fail() }
            }
        }

        private fun isTrustedPointerSocketPath(socketPath: String): Boolean {
            val uri = runCatching { java.net.URI(socketPath.trim()) }.getOrNull() ?: return false
            val scheme = uri.scheme?.lowercase(java.util.Locale.US) ?: return false
            if (scheme != "ws" && scheme != "wss") return false
            val host = uri.host?.trim() ?: return false
            return host.equals(ip, ignoreCase = true) &&
                com.nic.lgpower.core.network.LanHostValidator.isPrivateLanHost(host)
        }

        private fun openPointerSocket(client: OkHttpClient, socketPath: String, attempt: Int) {
            if (!isTrustedPointerSocketPath(socketPath)) {
                TestLog.sock("ptr", sid, "blocked_untrusted_path")
                fail()
                return
            }
            TestLog.sock("ptr", sid, "connect")
            val created = client.newWebSocket(
                Request.Builder().url(socketPath).build(),
                object : WebSocketListener() {
                    override fun onOpen(webSocket: WebSocket, response: Response) {
                        synchronized(lock) {
                            if (state == PtrState.DEAD || !attempts.isCurrent(attempt)) { webSocket.close(1000, null); return }
                            pointerWs = webSocket
                            state = PtrState.READY
                            lastActiveAt = System.currentTimeMillis()
                            val queued = queue.size
                            val out = queue.drain()
                            out.forEach { webSocket.send(it) }
                            TestLog.sock("ptr", sid, "open")
                            if (queued > 0) TestLog.flush(sid, queued, out.size)
                        }
                        readyLatch.countDown()
                    }
                    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                        TestLog.sock("ptr", sid, "closing", code, reason.ifEmpty { null })
                        webSocket.close(1000, null)
                        fail()
                    }
                    override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                        TestLog.sock("ptr", sid, "close", code, reason.ifEmpty { null })
                        fail()
                    }
                    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                        TestLog.sock("ptr", sid, "fail", reason = t.message)
                        fail()
                    }
                }
            )
            synchronized(lock) {
                ptrSocket = created
                if (state == PtrState.DEAD || !attempts.isCurrent(attempt)) {
                    created.cancel()
                }
            }
        }

        private fun fail(deliberate: Boolean = false) {
            synchronized(lock) {
                if (state != PtrState.DEAD) TestLog.sock("ptr", sid, "dead", deliberate = deliberate)
                if (!deliberate && state != PtrState.DEAD) failedAt = System.currentTimeMillis()
                if (deliberate) retired = true
                state = PtrState.DEAD
                pointerWs = null
                queue.clear()
            }
            readyLatch.countDown()
        }

        // Waits out the connect deadline in isUsable, so a caller that gave up with a
        // timeout can not have its key sent by a handshake that finishes later
        fun waitUntilReady(): Boolean {
            waiters.incrementAndGet()
            try {
                while (true) {
                    val left = connectDeadline - System.currentTimeMillis()
                    if (left <= 0) {
                        // Nothing else stops a handshake at its deadline once the registration
                        // went out, and a socket that opened later would send this key anyway
                        synchronized(lock) { if (state == PtrState.CONNECTING) fail() }
                        return state == PtrState.READY
                    }
                    if (readyLatch.await(left, TimeUnit.MILLISECONDS)) return state == PtrState.READY
                }
            } finally {
                waiters.decrementAndGet()
            }
        }

        // A socket that refuses a frame is gone, and with no ping of its own nothing else would say so
        private fun deliver(ok: Boolean): Boolean {
            if (ok) lastActiveAt = System.currentTimeMillis() else fail()
            return ok
        }

        /** True when a live socket took the frame or it is queued for the one still opening. */
        private fun post(frame: String, kind: PointerQueue.Kind, name: String? = null, dx: Int = 0, dy: Int = 0): Boolean = synchronized(lock) {
            val ws = pointerWs
            when {
                ws != null -> deliver(ws.send(frame)).also { logFrame(kind, if (it) "sent" else "dropped", name, dx, dy) }
                state == PtrState.DEAD -> false.also { logFrame(kind, "dropped", name, dx, dy) }
                else -> { queue.add(kind, frame); logFrame(kind, "queued", name, dx, dy); true }
            }
        }

        private fun logFrame(kind: PointerQueue.Kind, st: String, name: String?, dx: Int, dy: Int) {
            val n = frameSeq.incrementAndGet()
            when (kind) {
                PointerQueue.Kind.KEY -> TestLog.key(sid, n, st, name ?: "")
                PointerQueue.Kind.MOVE -> TestLog.move("move", sid, n, st, dx, dy)
                PointerQueue.Kind.SCROLL -> TestLog.move("scroll", sid, n, st, dx, dy)
                PointerQueue.Kind.CLICK -> TestLog.click(sid, n, st)
            }
        }

        fun sendKey(keyCode: String) = post("type:button\nname:$keyCode\n\n", PointerQueue.Kind.KEY, name = keyCode)
        fun scroll(dx: Int, dy: Int) = post("type:scroll\ndx:$dx\ndy:$dy\n\n", PointerQueue.Kind.SCROLL, dx = dx, dy = dy)
        fun click() = post("type:click\n\n", PointerQueue.Kind.CLICK)

        fun move(dx: Int, dy: Int) {
            if (dx == 0 && dy == 0) return
            synchronized(lock) {
                val ws = pointerWs
                when {
                    ws != null -> deliver(ws.send(PointerQueue.moveFrame(dx, dy))).also { logFrame(PointerQueue.Kind.MOVE, if (it) "sent" else "dropped", null, dx, dy) }
                    state == PtrState.DEAD -> logFrame(PointerQueue.Kind.MOVE, "dropped", null, dx, dy)
                    else -> { queue.addMove(dx, dy); logFrame(PointerQueue.Kind.MOVE, "queued", null, dx, dy) }
                }
            }
        }

        fun close() {
            val open = pointerWs
            fail(deliberate = true)
            if (open != null) open.close(1000, null) else ptrSocket?.cancel()
            if (!handedOff) { if (regOpen) regSocket?.close(1000, null) else regSocket?.cancel() }
        }
    }

    // Null while the TV is showing a pairing prompt for the command session: registering a
    // second time with the same stale key could replace that prompt
    private fun pointerSession(forceRecoverDead: Boolean = false): PointerSession? {
        val fresh: PointerSession
        val old: PointerSession?
        val wantIp = tvIp
        synchronized(stateLock) {
            val ex = sharedPointerSession
            if (ex != null && ex.isUsableFor(wantIp)) return ex
            if (sharedCommandSession?.pairingPromptShowingFor(wantIp) == true) return null
            // A TV in standby closes every socket it accepts; without this pause each
            // touchpad frame would open another connection
            if (ex != null && ex.ip == wantIp) {
                if (ex.pairingStillMissing()) return ex
                if (!forceRecoverDead && System.currentTimeMillis() - ex.failedAt < POINTER_RETRY_MS) return ex
            }
            old = ex
            fresh = PointerSession()
            sharedPointerSession = fresh
        }
        old?.close()
        connectExecutor.execute { fresh.connect() }
        return fresh
    }

    // The pointer registers with the same key as the command session. A key the TV doesn't know
    // turns every registration into a pairing prompt, and two at once can show two prompts or have
    // one replace the other, so the pointer only registers once the command session has and never
    // asks on its own. Its TLS handshake still runs alongside the command session's.
    private fun awaitCommandRegistered(pointer: PointerSession, deadline: Long): CmdState {
        var connected = false
        while (pointer.isConnecting) {
            val shared = sharedCommandSession
            val mine = shared != null && shared.ip == pointer.ip
            val recentlyClosedByStandby = shared != null &&
                shared.opened &&
                (System.currentTimeMillis() - shared.diedAt) < POINTER_RETRY_MS
            val session = when {
                shared != null && mine && shared.state == CmdState.NEEDS_PAIRING -> return CmdState.NEEDS_PAIRING
                // A session that opened and just died (a TV in standby accepts the upgrade and closes)
                // is the power watcher's to retry at its own pace; an older idle close from minutes
                // ago falls through so opening Touchpad from a widget reconnects immediately.
                shared != null && mine && shared.state == CmdState.DEAD &&
                    (shared.pairingRejected || recentlyClosedByStandby) -> return CmdState.DEAD
                shared != null && mine && shared.isUsableFor(pointer.ip) -> shared
                // None yet, or one stuck past its connect grace / stale idle close
                !connected -> { connected = true; commandSession() }
                else -> return CmdState.DEAD
            }
            when (session.state) {
                CmdState.READY, CmdState.NEEDS_PAIRING -> return session.state
                CmdState.DEAD -> return CmdState.DEAD
                CmdState.CONNECTING -> {
                    val now = System.currentTimeMillis()
                    val left = minOf(deadline, session.createdAt + CONNECT_GRACE_MS) - now
                    if (left <= 0) return CmdState.DEAD
                    // Settles on any outcome, including the session being replaced; the next round
                    // looks at whichever one is shared by then
                    session.awaitSettled(left)
                }
            }
        }
        return CmdState.DEAD
    }

    /** Opens the shared pointer connection if there isn't a usable one. Never blocks. */
    fun warmPointerSession() {
        // Without a key the first registration is the pairing itself, and that belongs to the
        // command session
        if (tvIp.isNotBlank() && !savedClientKey().isNullOrEmpty()) pointerSession()
    }

    /**
     * Warms BOTH the command session and pointer socket in parallel without killing an already
     * usable session, clearing any stale dead-pointer retry backoff so LG Touchpad overlays
     * respond immediately upon opening.
     */
    fun warmCommandAndPointer() {
        if (tvIp.isBlank() || savedClientKey().isNullOrEmpty()) return
        commandSession()
        pointerSession(forceRecoverDead = true)
    }

    // A key press, unlike touchpad frames, is worth waiting out the retry pause for: the pause
    // only exists to stop a stream of frames from opening a connection each
    private fun keySession(): PointerSession? {
        var session = pointerSession() ?: return null
        if (session.isDead && !session.retired && session.ip == tvIp && !session.pairingStillMissing()) {
            val wait = POINTER_RETRY_MS - (System.currentTimeMillis() - session.failedAt)
            if (wait > 0) Thread.sleep(wait)
            session = pointerSession() ?: return null
        }
        return session
    }

    fun pressKey(keyCode: String): Result {
        if (buildWsRequest() == null) return Result.Error("No TV IP configured")
        resumeGate.await(RESUME_GATE_MAX_MS)
        var session = keySession() ?: return Result.NeedsPairing
        var replaced = false
        var resent = false
        while (true) {
            when {
                session.waitUntilReady() -> {
                    if (session.sendKey(keyCode)) return Result.Success
                    // A press meant for a TV the user has since switched away from must not reach the new one
                    if (resent || session.ip != tvIp) return Result.Error("Lost the connection to the TV. Try again")
                    resent = true
                    session = keySession() ?: return Result.NeedsPairing
                }
                session.pairingStillMissing() -> return Result.NeedsPairing
                // Another caller replaced the session at its deadline; the new one gets its own wait
                session.retired && !replaced && session.ip == tvIp -> {
                    replaced = true
                    session = keySession() ?: return Result.NeedsPairing
                }
                else -> return Result.Error("Timeout. Is the TV on and reachable?")
            }
        }
    }

    // Touchpad input: never blocks, safe from the UI thread
    fun pointerMove(dx: Int, dy: Int) { if (tvIp.isNotBlank()) pointerSession()?.move(dx, dy) }
    fun pointerScroll(dx: Int, dy: Int) { if (tvIp.isNotBlank()) pointerSession()?.scroll(dx, dy) }
    fun pointerClick() = afterResumeCheck { pointerSession()?.click() }
    fun pointerKey(keyCode: String) = afterResumeCheck { pointerSession()?.sendKey(keyCode) }

    // A tap on a half-open pointer is lost without any error, so it waits for the resume verdict
    // like a key does. Moves are streams of frames and stay unheld.
    private fun afterResumeCheck(send: () -> Unit) {
        if (tvIp.isBlank()) return
        resumeGate.runAfter(RESUME_GATE_MAX_MS, tapExecutor, send)
    }

    /**
     * Drops both connections so the next use opens fresh ones; recovers sockets gone stale while
     * the phone slept. A connection that carried traffic moments ago, or has work in flight, is
     * kept: a second widget tap or an app resume must not abort the first one's command.
     */
    fun resetConnection() {
        val pointer: PointerSession?
        val command: CommandSession?
        synchronized(stateLock) {
            pointer = sharedPointerSession?.takeUnless { it.inUse() }
            if (pointer != null) sharedPointerSession = null
            command = sharedCommandSession?.takeUnless { it.inUse() }
            if (command != null) sharedCommandSession = null
        }
        if (pointer != null || command != null) {
            AppExecutors.io {
                pointer?.close()
                command?.close("reset")
            }
        }
    }

    /**
     * Unconditionally tears down both shared sessions (even if recently active), used to recover
     * immediately when a background widget or mini-remote command hits a freshly dropped socket.
     */
    fun forceResetConnection() {
        val pointer: PointerSession?
        val command: CommandSession?
        synchronized(stateLock) {
            pointer = sharedPointerSession
            sharedPointerSession = null
            command = sharedCommandSession
            sharedCommandSession = null
        }
        if (pointer != null || command != null) {
            AppExecutors.io {
                pointer?.close()
                command?.close("force-reset")
            }
        }
    }

    /**
     * Run when the remote comes back to the front, in place of [resetConnection]. Sockets the TV
     * still answers on are kept, so the first key costs one round trip instead of a new
     * handshake; ones it doesn't answer on are replaced. The pointer has no ping, so the check
     * runs on the command socket beside it.
     */
    fun resumeConnection() {
        val command = sharedCommandSession
        val step = resumeStep(commandReady = command != null && command.state == CmdState.READY && command.ip == tvIp)
        if (step == ResumeStep.RESET) { resetConnection(); return }
        val session = command!!
        val oldPointer = sharedPointerSession
        // Before anything can pick the old pointer up
        val check = resumeGate.begin()
        // The TV never writes on the pointer, so a close it sent while the phone dozed is never heard
        if (oldPointer != null && shouldReplaceIdlePointer(oldPointer.isDead, oldPointer.idleMs, RESUME_POINTER_IDLE_MS) &&
            dropPointerSession { sameSession(it, oldPointer) && !it.inUse() }) warmPointerSession()
        AppExecutors.io {
            try {
                // A TV that resets the socket kills it before the verdict, and the power watcher
                // must not read that as standby
                if (probeCommand({ session.replacedAsStale = it }) { session.answersWithin(RESUME_PROBE_MS) }) {
                    TestLog.sock("cmd", session.sid, "resume-keep")
                } else {
                    TestLog.sock("cmd", session.sid, "resume-stale")
                    replaceStale(session, oldPointer)
                }
            } finally {
                resumeGate.end(check)
            }
        }
    }

    // Unlike resetConnection this ignores recent traffic: anything sent since the resume went
    // into a socket that has just failed to answer
    private fun replaceStale(command: CommandSession, pointer: PointerSession?) {
        synchronized(stateLock) {
            if (sharedCommandSession === command) sharedCommandSession = null
        }
        command.replacedAsStale = true
        // A pointer opened since the resume is fresh and is left to finish its handshake
        dropPointerSession { sameSession(it, pointer) }
        command.close("silent on resume")
        warmPointerSession()
    }

    // ── Power state ───────────────────────────────────────────────────────────

    /** What the TV last told us, fed by [watchPower]. */
    sealed class Presence {
        object Unknown : Presence() { override fun toString() = "Unknown" }
        object Unreachable : Presence() { override fun toString() = "Unreachable" }
        object NeedsPairing : Presence() { override fun toString() = "NeedsPairing" }
        data class Reported(val state: String, val processing: String?) : Presence() {
            // "Screen Off" still counts as on: webOS runs and takes commands, only the panel is dark
            val isOn get() = state !in OFF_STATES && OFF_TRANSITIONS.none { processing?.contains(it) == true }
            val screenOff get() = state == "Screen Off"
        }
    }

    @Volatile var presence: Presence = Presence.Unknown
        private set
    /** The last Unreachable came from a socket that never opened, which a TV in standby does not do. */
    @Volatile var unreachableNeverOpened = false
        private set
    private val presenceLock = ReentrantLock()
    private val presenceChanged = presenceLock.newCondition()

    private fun publish(p: Presence, listener: (Presence) -> Unit) {
        presenceLock.withLock { presence = p; presenceChanged.signalAll() }
        android.util.Log.d(TAG, "presence: $p")
        listener(p)
    }

    /**
     * Blocks until the watcher has reported something, or [timeoutMs] elapses. While the shared
     * command session is still mid-handshake, or registered with its power report still due, the
     * wait runs on to [whileConnectingMs], since on a slow Wi-Fi an answer is still on its way.
     */
    fun awaitPresence(timeoutMs: Long, whileConnectingMs: Long = timeoutMs): Presence {
        val start = System.currentTimeMillis()
        presenceLock.withLock {
            while (presence is Presence.Unknown) {
                // A session that registers late must still get time for its power report: cutting
                // the wait there would leave Unknown, which the power button reads as "on"
                val limit = if (commandMaybeUp()) whileConnectingMs else timeoutMs
                val left = start + limit - System.currentTimeMillis()
                if (left <= 0) break
                // The session leaving the connecting state does not signal the condition
                presenceChanged.await(minOf(left, 250L), TimeUnit.MILLISECONDS)
            }
        }
        return presence
    }

    /** The TV is registered or still registering on the shared command session. */
    fun commandMaybeUp() = sharedCommandSession?.maybeUpFor(tvIp) == true

    /**
     * Keeps the shared command session open and subscribed to the TV's power state,
     * reporting every change to [listener]. Reachability is judged by whether a session
     * registers, never by a TCP probe: a TV in standby keeps port 3001 open but closes
     * every new session with "Try Again Later (EWS)". A socket that drops after a while is
     * retried at once so a Wi-Fi blip doesn't blink the indicator; a refused or short-lived
     * one every [WATCH_RETRY_MS]. Returns a stop function.
     */
    fun watchPower(listener: (Presence) -> Unit): () -> Unit {
        presenceLock.withLock { presence = Presence.Unknown }
        val thread = Thread {
            var delayMs = 0L
            try {
                while (true) {
                    if (delayMs > 0) Thread.sleep(delayMs)
                    val session = commandSession()
                    // A slow Wi-Fi can take longer than a few seconds to register; only a
                    // session that outlives its grace period counts as unreachable
                    session.awaitSettled()
                    when (session.state) {
                        CmdState.READY -> {
                            val watchIp = session.ip
                            val noPowerService = java.util.concurrent.atomic.AtomicBoolean(false)
                            val sub = session.exchange("subscribe", POWER_STATE_URI, JSONObject()) { json, _ ->
                                val frameType = json.optString("type")
                                if (frameType == "error") {
                                    val err = json.optString("error").ifEmpty { frameErrorText(json).orEmpty() }
                                    if (isNoPowerServiceError(err) && watchIp !in everReportedPowerStateIps) {
                                        noPowerService.set(true)
                                        val offAt = assumedOffByIp[watchIp]
                                        if (offAt != null && System.currentTimeMillis() - offAt < ASSUMED_OFF_GRACE_MS) {
                                            publish(Presence.Reported("Power Off", null), listener)
                                        } else {
                                            assumedOffByIp.remove(watchIp)
                                            publish(Presence.Reported("Active", null), listener)
                                        }
                                    } else {
                                        publish(Presence.Unknown, listener)
                                    }
                                    return@exchange
                                }
                                val p = json.optJSONObject("payload")
                                val state = p?.optString("state").orEmpty()
                                when {
                                    p == null -> publish(Presence.Unknown, listener)
                                    // A payload without a state says nothing about the TV, so it must not read as "on"
                                    state.isEmpty() -> {}
                                    else -> {
                                        everReportedPowerStateIps.add(watchIp)
                                        assumedOffByIp.remove(watchIp)
                                        noPowerService.set(false)
                                        publish(Presence.Reported(state, p.optString("processing").ifEmpty { null }), listener)
                                    }
                                }
                            }
                            val since = System.currentTimeMillis()
                            try {
                                while (session.state == CmdState.READY) {
                                    if (noPowerService.get()) {
                                        Thread.sleep(WATCH_RETRY_MS)
                                        if (session.state != CmdState.READY) break
                                        if (!session.answersWithin(2_500L)) {
                                            publish(Presence.Unreachable, listener)
                                            session.close()
                                            break
                                        }
                                        val offAt = assumedOffByIp[watchIp]
                                        if (offAt != null && System.currentTimeMillis() - offAt >= ASSUMED_OFF_GRACE_MS) {
                                            assumedOffByIp.remove(watchIp)
                                            publish(Presence.Reported("Active", null), listener)
                                        }
                                    } else {
                                        Thread.sleep(500L)
                                    }
                                }
                            } finally {
                                sub?.let { session.endExchange(it, unsubscribe = true) }
                            }
                            delayMs = if (System.currentTimeMillis() - since < 2_000 && !session.replacedAsStale) WATCH_RETRY_MS else 0
                        }
                        CmdState.NEEDS_PAIRING -> {
                            publish(Presence.NeedsPairing, listener)
                            // The TV answers on this same socket once the prompt is accepted
                            while (session.state == CmdState.NEEDS_PAIRING) Thread.sleep(250)
                            // A refused or timed-out prompt would come straight back if retried at once
                            delayMs = when {
                                session.state == CmdState.READY -> 0
                                session.pairingRejected -> PAIRING_RETRY_MS
                                else -> WATCH_RETRY_MS
                            }
                        }
                        else -> {
                            unreachableNeverOpened = !session.opened
                            publish(Presence.Unreachable, listener)
                            delayMs = WATCH_RETRY_MS
                        }
                    }
                }
            } catch (_: InterruptedException) { }
        }
        thread.start()
        return { thread.interrupt() }
    }

    // ── SSAP commands ─────────────────────────────────────────────────────────

    fun turnOffScreen() = execute("ssap://com.webos.service.tvpower/power/turnOffScreen")
    fun turnOnScreen()  = execute("ssap://com.webos.service.tvpower/power/turnOnScreen")
    fun turnOff(): Result {
        val ip = tvIp
        val res = execute("ssap://system/turnOff")
        if (res is Result.Success && ip.isNotBlank() && ip !in everReportedPowerStateIps) {
            assumedOffByIp[ip] = System.currentTimeMillis()
            presenceLock.withLock {
                presence = Presence.Reported("Power Off", null)
                presenceChanged.signalAll()
            }
        }
        return res
    }

    fun pressEnter() = pressKey("ENTER")
    fun pressUp()    = pressKey("UP")
    fun pressDown()  = pressKey("DOWN")
    fun pressLeft()  = pressKey("LEFT")
    fun pressRight() = pressKey("RIGHT")

    fun volumeUp()      = pressKey("VOLUMEUP")
    fun volumeDown()    = pressKey("VOLUMEDOWN")
    fun muteToggle()    = pressKey("MUTE")
    fun channelUp()     = pressKey("CHANNELUP")
    fun channelDown()   = pressKey("CHANNELDOWN")

    data class VolumeState(val volume: Int, val muted: Boolean)

    // An AV receiver or soundbar on ARC/optical often ignores setVolume (the TV only
    // relays volume keys to it over CEC), so callers step with the keys instead.
    @Volatile private var volumeNeedsKeysFlag = false
    @Volatile private var volumeNeedsKeysIp = ""
    val volumeNeedsKeys: Boolean
        get() = volumeNeedsKeysFlag && volumeNeedsKeysIp == tvIp

    internal fun noteSoundOutput(status: JSONObject?) {
        status ?: return
        val output = status.optString("soundOutput")
        volumeNeedsKeysIp = tvIp
        volumeNeedsKeysFlag = !status.optBoolean("adjustVolume", true) ||
            (output.isNotEmpty() && output !in TV_OWN_OUTPUTS)
    }


    fun getVolume(): VolumeState? = getVolumeImpl()
    fun brightnessUp(): Result = brightnessUpImpl()
    fun brightnessDown(): Result = brightnessDownImpl()
    fun setBrightness(level: Int): Result = setBrightnessImpl(level)
    fun setVolume(level: Int): Result = setVolumeImpl(level)
    fun settleVolume(target: Int) = settleVolumeImpl(target)
    fun getBrightness(): Int? = getBrightnessImpl()
    fun adjustBrightness(delta: Int): Result = adjustBrightnessImpl(delta)

    data class TvState(val brightness: Int?, val volume: Int?, val muted: Boolean)
    fun getTvState(): TvState? = getTvStateImpl()

    fun getExternalInputList(): Pair<List<DeviceInputSource>, String?> = getExternalInputListImpl()
    fun cachedInputs(): List<DeviceInputSource> = cachedInputsImpl()
    fun cachedInputsForTv(tvId: String?): List<DeviceInputSource> = cachedInputsForTvImpl(tvId)
    fun switchInput(inputId: String) = execute("ssap://tv/switchInput", JSONObject().put("inputId", inputId))
    fun switchInputForLinkedTv(ip: String, clientKey: String, inputId: String): Pair<Result, Boolean> =
        switchInputForLinkedTvImpl(ip, clientKey, inputId)

    internal data class PictureContext(
        val currentMode: String?,
        val detectedRange: LgPictureModes.SignalRange?,
        val foregroundAppId: String?,
    )

    fun setPictureMode(mode: String): Result = setPictureModeImpl(mode)
    fun getCurrentPictureMode(): String? = getCurrentPictureModeImpl()
    internal fun getPictureContext(): PictureContext = getPictureContextImpl()
    internal data class SoundContext(
        val soundMode: String?,
        val soundOutput: String?,
    )

    fun setSoundMode(mode: String): Result = setSoundModeImpl(mode)
    fun lunaRequest(lunaUri: String, params: JSONObject = JSONObject()): Result = lunaRequestImpl(lunaUri, params)
    fun getSoundMode(): String? = getSoundModeImpl()
    fun getSoundOutput(): String? = getSoundOutputImpl()
    fun setSoundOutput(output: String): Result = setSoundOutputImpl(output)
    internal fun getSoundContext(): SoundContext = getSoundContextImpl()

    fun launchApp(appId: String) = execute(
        "ssap://system.launcher/launch",
        JSONObject().put("id", appId)
    )

    /**
     * Opens LG's More Actions (`...`) overlay on the TV via the `SCREEN_REMOTE` (`0x03E2`)
     * pointer-input-socket button command (the exact keycode mapped to the Magic Remote `...`
     * button in webOS `network-input-service`).
     */
    fun openMoreActions(): Result = pressKey("SCREEN_REMOTE")
    /**
     * The factory menus are the launcher's `com.webos.app.factorywin` app with an `irKey`, the same
     * call ColorControl and bscpylgtv make. inStop (factory reset) and tilt (locks the remote until a
     * reboot) have no entry here on purpose.
     */
    enum class ServiceMenu(val irKey: String) { IN_START("inStart"), EZ_ADJUST("ezAdjust") }

    fun launchServiceMenu(menu: ServiceMenu) = execute(
        "ssap://system.launcher/launch",
        JSONObject().put("id", FACTORY_APP_ID).put(
            "params", JSONObject().put("id", "executeFactory").put("irKey", menu.irKey)
        )
    )

    fun closeServiceMenu() = execute(
        "ssap://system.launcher/close",
        JSONObject().put("id", FACTORY_APP_ID)
    )

    fun goHome() = execute("ssap://system.launcher/launch", JSONObject().put("id", "com.webos.app.home"), timeoutSecs = 3)

    // Answers as soon as webOS is up without changing what is on screen, so a TV that
    // was woken over the network stays on whatever it boots into.
    fun probe() = execute("ssap://system/getSystemInfo", timeoutSecs = 3)

    fun afterWake(): Result {
        val a = WakeAction.get(prefs)
        return when (a.kind) {
            WakeAction.STAY  -> probe()
            WakeAction.INPUT -> execute("ssap://tv/switchInput", JSONObject().put("inputId", a.id), timeoutSecs = 3)
            WakeAction.APP   -> execute("ssap://system.launcher/launch", JSONObject().put("id", a.id), timeoutSecs = 3)
            else             -> goHome()
        }
    }
    fun launchYouTube() = launchApp("youtube.leanback.v4")
    fun launchStremio() = launchApp("io.strem.tv")

    // replace is a boolean in the IME service's schema; 0 is accepted by older firmware only by luck
    fun sendText(text: String) = execute(
        "ssap://com.webos.service.ime/insertText",
        JSONObject().put("text", text).put("replace", false)
    )

    sealed class TypeResult {
        object Typed : TypeResult()
        object NeedsPairing : TypeResult()
        /** The TV answered the typing call with a permission error and no fallback got text in. */
        object Refused : TypeResult()
        data class Failed(val message: String) : TypeResult()
    }


    fun typeText(text: String): TypeResult = typeTextImpl(text)
    fun openInBrowser(url: String): Result = openInBrowserImpl(url)

    @Volatile internal var kbdFocus = KeyboardFocus.UNKNOWN
    @Volatile internal var kbdTextLength = -1

    internal fun noteKeyboardFrame(frame: JSONObject) {
        val focus = keyboardFocusOf(frame)
        if (focus != KeyboardFocus.UNKNOWN) kbdFocus = focus
        if (focus == KeyboardFocus.NO_FIELD) kbdTextLength = -1
        keyboardTextLengthOf(frame)?.let { kbdTextLength = it }
    }

    @Volatile internal var versionReadFor: CommandSession? = null


    fun refreshSoftwareVersion() = refreshSoftwareVersionImpl()
    fun watchKeyboardFocus(onChange: (KeyboardFocus) -> Unit): () -> Unit = watchKeyboardFocusImpl(onChange)

    data class RawCall(val frame: String?, val failure: String?)
    fun rawNotificationInsert(text: String): Pair<RawCall, RawCall?> = rawNotificationInsertImpl(text)
    fun rawRequest(uri: String, payload: JSONObject = JSONObject(), timeoutSecs: Long = 6): RawCall =
        rawRequestImpl(uri, payload, timeoutSecs)
    fun rawSubscribe(
        uri: String,
        payload: JSONObject = JSONObject(),
        onFrame: (String) -> Unit,
        onError: (String) -> Unit = {},
    ): (() -> Unit)? = rawSubscribeImpl(uri = uri, payload = payload, onFail = onError, listener = onFrame)

    fun listApps(): Pair<List<DeviceApp>, String?> = listAppsImpl()
    fun watchForPairing(ip: String, onPromptShown: () -> Unit, onPaired: () -> Unit): () -> Unit =
        watchForPairingImpl(ip, onPromptShown, onPaired)

    fun saveShortcuts(apps: List<DeviceApp>) = saveShortcutsImpl(apps)
    fun loadShortcuts(): List<DeviceApp> = loadShortcutsImpl()
    fun fetchIcon(url: String, authHeader: String? = null): android.graphics.Bitmap? = fetchIconImpl(url, authHeader)
    fun cacheIcon(appId: String, url: String, authHeader: String? = null): android.graphics.Bitmap? = cacheIconImpl(appId, url, authHeader)
    fun loadCachedIconMemoryOnly(appId: String): android.graphics.Bitmap? = loadCachedIconMemoryOnlyImpl(appId)
    fun loadCachedIcon(appId: String): android.graphics.Bitmap? = loadCachedIconImpl(appId)
    fun loadCachedColor(appId: String): Int? = loadCachedColorImpl(appId)
    fun pickDefaultShortcuts(apps: List<DeviceApp>, count: Int = 4): List<DeviceApp> =
        WebOsIconCache.pickDefaultShortcuts(apps, count)

    companion object {
        const val DEFAULT_TV_IP = ""
        const val TV_PORT = 3001
        private const val MAX_ICON_BYTES = 2 * 1024 * 1024
        internal const val TAG = "WebOsClient"
        private val cmdSids = AtomicInteger()
        private val ptrSids = AtomicInteger()

        /** Returns true only for private RFC1918, loopback, link-local, or mDNS `.local` hosts. */
        fun isPrivateLanHost(rawHost: String): Boolean = LanHostValidator.isPrivateLanHost(rawHost)

        internal fun readBounded(stream: java.io.InputStream, maxBytes: Int): ByteArray? = WebOsIconCache.readBounded(stream, maxBytes)
        internal const val CONN_TAG = "LgpConn"
        internal const val KEYBOARD_URI = "ssap://com.webos.service.ime/registerRemoteKeyboard"
        private const val POWER_STATE_URI = "ssap://com.webos.service.tvpower/power/getPowerState"
        internal const val WATCH_RETRY_MS = 5_000L
        private const val CONNECT_GRACE_MS = 10_000L
        private const val RESET_KEEP_MS = 5_000L
        // Several round trips even on a jittery Wi-Fi. A false alarm only costs the handshake
        // every resume used to cost; a socket that really died costs this much on top of it
        private const val RESUME_PROBE_MS = 1_000L
        private const val RESUME_GATE_SLACK_MS = 500L
        internal const val RESUME_GATE_MAX_MS = RESUME_PROBE_MS + RESUME_GATE_SLACK_MS
        private const val RESUME_POINTER_IDLE_MS = 30_000L
        private const val PAIRING_BLOCK_MS = 30_000L
        private const val PAIRING_RETRY_MS = 30_000L
        private const val MAX_QUEUED_FRAMES = 64
        private const val POINTER_CONNECT_MS = 6_000L
        private const val POINTER_RETRY_MS = 1_000L
        // A registration socket normally opens in 70-220 ms on the C4
        private const val REGISTRATION_OPEN_MS = 1_000L
        private const val MIN_RETRY_LEFT_MS = 1_500L
        private const val STALE_FRAME_MS = 1_500L

        // Guards only the swap of the two shared sessions, never any network work
        private val stateLock = Any()
        @Volatile internal var sharedCommandSession: WebOsClient.CommandSession? = null
        @Volatile private var sharedPointerSession: WebOsClient.PointerSession? = null

        fun isLiveConnectedTo(ip: String): Boolean {
            if (ip.isBlank()) return false
            return sharedCommandSession?.let { it.ip == ip && it.state == CmdState.READY } == true
        }
        internal val resumeGate = ResumeGate()
        const val FACTORY_APP_ID = "com.webos.app.factorywin"

        // Builds the OkHttp client and opens the pointer socket off the caller's thread
        private val connectExecutor = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
            Thread(r, "pointer-connect").apply { isDaemon = true }
        }
        private val watchdog = java.util.concurrent.ScheduledThreadPoolExecutor(1) { r ->
            Thread(r, "pointer-watchdog").apply { isDaemon = true }
        }.apply { removeOnCancelPolicy = true }
        // Holds a pointer's registration until the command session has registered
        private val gateExecutor = java.util.concurrent.Executors.newCachedThreadPool { r ->
            Thread(r, "pointer-gate").apply { isDaemon = true }
        }
        // One thread so taps held on the resume gate leave in the order they were made; on the
        // cached pool a BACK and a click queued together could swap
        private val tapExecutor = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
            Thread(r, "pointer-tap").apply { isDaemon = true }
        }
        // Observed on a C4: turnOff pushes state "Active" with processing "Request Power Off"
        // within 50 ms, then "Request/Prepare Active Standby", and lands on "Active Standby" ~3 s later
        private val OFF_STATES = setOf("Active Standby", "Suspend", "Power Off")
        private val OFF_TRANSITIONS = listOf("Power Off", "Standby", "Suspend")
        private val TV_OWN_OUTPUTS = setOf("tv_speaker", "tv_external_speaker", "headphone", "tv_speaker_headphone")
        private const val ASSUMED_OFF_GRACE_MS = 10_000L
        private val everReportedPowerStateIps = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
        private val assumedOffByIp = java.util.concurrent.ConcurrentHashMap<String, Long>()

        /** True when a TV answers 404 / no such service or method (typical on 2014 webOS 1.x TVs). */
        internal fun isNoPowerServiceError(errorText: String?): Boolean {
            if (errorText.isNullOrBlank()) return false
            val lower = errorText.lowercase()
            return lower.contains("404") ||
                lower.contains("no such service") ||
                lower.contains("no such method")
        }

        fun brandColor(appId: String): Int? = com.nic.lgpower.core.AppIconCache.brandColor(appId)
    }
}

fun WebOsClient.Result.toCommandResult(): com.nic.lgpower.core.CommandResult = when (this) {
    WebOsClient.Result.Success -> com.nic.lgpower.core.CommandResult.Success
    WebOsClient.Result.NeedsPairing -> com.nic.lgpower.core.CommandResult.NeedsPairing
    is WebOsClient.Result.Error -> com.nic.lgpower.core.CommandResult.Error(message)
}

fun com.nic.lgpower.core.CommandResult.toWebOsResult(): WebOsClient.Result = when (this) {
    com.nic.lgpower.core.CommandResult.Success -> WebOsClient.Result.Success
    com.nic.lgpower.core.CommandResult.NeedsPairing -> WebOsClient.Result.NeedsPairing
    is com.nic.lgpower.core.CommandResult.Error -> WebOsClient.Result.Error(message)
}
