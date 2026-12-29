package com.nic.lgpower.devices.appletv

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import com.nic.lgpower.core.AppExecutors
import com.nic.lgpower.core.TvStore
import com.nic.lgpower.core.network.LanHostValidator
import com.nic.lgpower.core.network.LanNetwork
import java.io.Closeable
import java.io.DataInputStream
import java.io.EOFException
import java.io.IOException
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.random.Random

/** Companion Link HID command codes (`pyatv/protocols/companion/api.py`). */
internal enum class AppleTvHidCommand(val code: Long) {
    UP(1),
    DOWN(2),
    LEFT(3),
    RIGHT(4),
    MENU(5),
    SELECT(6),
    HOME(7),
    VOLUME_UP(8),
    VOLUME_DOWN(9),
    SIRI(10),
    SCREENSAVER(11),
    SLEEP(12),
    WAKE(13),
    PLAY_PAUSE(14),
    CHANNEL_INCREMENT(15),
    CHANNEL_DECREMENT(16),
    GUIDE(17),
    PAGE_UP(18),
    PAGE_DOWN(19),
}

/** Companion Link media control commands (`_mcc`). */
internal enum class AppleTvMediaCommand(val code: Long) {
    PLAY(1),
    PAUSE(2),
    NEXT_TRACK(3),
    PREVIOUS_TRACK(4),
    GET_VOLUME(5),
    SET_VOLUME(6),
    SKIP_BY(7),
    FAST_FORWARD_BEGIN(8),
    FAST_FORWARD_END(9),
    REWIND_BEGIN(10),
    REWIND_END(11),
    GET_CAPTION_SETTINGS(12),
    SET_CAPTION_SETTINGS(13),
}

/** Companion Link system power states (`SystemStatus` / `TVSystemStatus`). */
internal enum class AppleTvSystemStatus(val code: Long) {
    UNKNOWN(0),
    ASLEEP(1),
    SCREENSAVER(2),
    AWAKE(3),
    IDLE(4);

    companion object {
        fun fromCode(code: Long): AppleTvSystemStatus =
            entries.firstOrNull { it.code == code } ?: UNKNOWN
    }
}

/** Companion Link touch phases (`_hidT._tPh`). */
internal enum class AppleTvTouchPhase(val code: Long) {
    PRESS(1),
    HOLD(3),
    RELEASE(4),
    CLICK(5),
}

internal object CompanionFrameType {
    const val NO_OP = 0x01
    const val PS_START = 0x03
    const val PS_NEXT = 0x04
    const val PV_START = 0x05
    const val PV_NEXT = 0x06
    const val U_OPACK = 0x07
    const val E_OPACK = 0x08
}

internal object CompanionMessageType {
    const val EVENT = 1L
    const val REQUEST = 2L
    const val RESPONSE = 3L
}

internal class CompanionCommandException(message: String) : IOException(message)

/**
 * Per-device HAP credential store (`appletv_creds_<deviceId>`).
 *
 * Excluded from `.tvpower` backups in [com.nic.lgpower.core.DevicePrefKeys] so Ed25519
 * private keys never leave the phone and cloned backups never collide on `clientId`.
 */
internal object AppleTvCredentialsStore {

    const val PREF_PREFIX = "appletv_creds_"

    fun keyFor(deviceId: String): String = "$PREF_PREFIX$deviceId"

    fun save(prefs: SharedPreferences, deviceId: String, credentials: HapCredentials) {
        if (deviceId.isBlank()) return
        prefs.edit().putString(keyFor(deviceId), credentials.serialize()).apply()
    }

    fun load(prefs: SharedPreferences, deviceId: String?): HapCredentials? {
        if (deviceId.isNullOrBlank()) return null
        return HapCredentials.parse(prefs.getString(keyFor(deviceId), null))
    }

    fun hasCredentials(prefs: SharedPreferences, deviceId: String?): Boolean =
        load(prefs, deviceId) != null

    fun clear(prefs: SharedPreferences, deviceId: String?) {
        if (deviceId.isNullOrBlank()) return
        prefs.edit().remove(keyFor(deviceId)).apply()
    }

    fun defaultControllerName(): String {
        val model = Build.MODEL?.trim().orEmpty()
        return if (model.isNotEmpty()) "TV Power ($model)" else "TV Power"
    }

    /** Parses `"host:port"` or `"[ipv6]:port"` stored in [TvStore.Tv.ip], returning `(host, port)`. */
    fun parseHostPort(rawIp: String): Pair<String, Int> {
        val cleaned = rawIp.trim()
            .removePrefix("http://")
            .removePrefix("https://")
            .substringBefore('/')
        if (cleaned.startsWith('[')) {
            val close = cleaned.indexOf(']')
            if (close > 1) {
                val host = cleaned.substring(1, close).trim()
                val rest = cleaned.substring(close + 1).trim()
                val port = if (rest.startsWith(':')) rest.substring(1).toIntOrNull() ?: 0 else 0
                return host to port
            }
        }
        val colon = cleaned.lastIndexOf(':')
        if (colon > 0 && cleaned.indexOf(':') == colon) {
            val host = cleaned.substring(0, colon).trim()
            val port = cleaned.substring(colon + 1).trim().toIntOrNull() ?: 0
            return host to port
        }
        return cleaned to 0
    }
}

/**
 * Interactive HAP Pair-Setup session for the Setup PIN screen (M1–M6 over a single TCP socket).
 *
 * Apple TV closes idle pairing connections after ~30–60 s, so callers should handle [PinResult.TimedOut]
 * by offering a one-tap retry to request a fresh PIN.
 */
internal class AppleTvPairingSession private constructor(
    private val socket: Socket,
    private val input: DataInputStream,
    private val output: OutputStream,
    private val setup: HapPairSetup,
    private val m2Response: Map<Any?, Any?>,
) : Closeable {

    sealed class PinResult {
        data class Success(val credentials: HapCredentials) : PinResult()
        data class InvalidPin(val message: String) : PinResult()
        data object TimedOut : PinResult()
        data class Error(val message: String) : PinResult()
    }

    private val closed = AtomicBoolean(false)

    fun submitPin(pin: String): PinResult {
        if (closed.get()) return PinResult.TimedOut
        val normalized = pin.trim()
        if (normalized.length != 4 || !normalized.all { it.isDigit() }) {
            return PinResult.InvalidPin("Enter the 4-digit code shown on your Apple TV")
        }
        return try {
            socket.soTimeout = 10_000
            val m3 = setup.buildM3(m2Response, normalized)
            val m4 = exchangePlainAuth(output, input, CompanionFrameType.PS_NEXT, m3)
            val m5 = setup.buildM5(m4)
            val m6 = exchangePlainAuth(output, input, CompanionFrameType.PS_NEXT, m5)
            val creds = setup.finishM6(m6)
            close()
            PinResult.Success(creds)
        } catch (e: PairingException) {
            // tvOS aborts the HAP Pair-Setup state machine on any error (including wrong PIN),
            // so always close this TCP socket; callers request a fresh session to retry.
            close()
            if (e.errorCode == TlvErrorCode.AUTHENTICATION) {
                PinResult.InvalidPin(e.message ?: "Incorrect PIN")
            } else {
                PinResult.Error(e.message ?: "Pairing rejected by Apple TV")
            }
        } catch (_: EOFException) {
            close()
            PinResult.TimedOut
        } catch (_: SocketTimeoutException) {
            close()
            PinResult.TimedOut
        } catch (e: IOException) {
            close()
            val msg = e.message.orEmpty()
            if (msg.contains("reset", ignoreCase = true) || msg.contains("closed", ignoreCase = true)) {
                PinResult.TimedOut
            } else {
                PinResult.Error(msg.ifBlank { "Connection lost while pairing" })
            }
        } catch (e: Exception) {
            close()
            PinResult.Error(e.message ?: "Pairing failed")
        }
    }

    override fun close() {
        if (closed.compareAndSet(false, true)) {
            runCatching { socket.close() }
        }
    }

    companion object {
        fun start(
            host: String,
            port: Int,
            displayName: String = AppleTvCredentialsStore.defaultControllerName(),
            socketFactory: () -> Socket = { Socket() },
            connectTimeoutMs: Int = 5_000,
        ): AppleTvPairingSession {
            if (port !in 1..65535) throw IOException("Invalid Apple TV port: $port")
            if (!LanHostValidator.isPrivateLanHost(host)) {
                throw IOException("Refused non-LAN Apple TV host: $host")
            }
            val socket = socketFactory()
            try {
                socket.connect(InetSocketAddress(host, port), connectTimeoutMs)
                socket.soTimeout = 10_000
                socket.tcpNoDelay = true
                val input = DataInputStream(socket.getInputStream())
                val output = socket.getOutputStream()
                val setup = HapPairSetup(displayName)
                val m2 = exchangePlainAuth(output, input, CompanionFrameType.PS_START, setup.buildM1())
                readPairingData(m2, expectedState = 0x02)
                return AppleTvPairingSession(socket, input, output, setup, m2)
            } catch (e: Exception) {
                runCatching { socket.close() }
                throw e
            }
        }
    }
}

/**
 * Persistent Companion Link encrypted TCP client for one Apple TV.
 *
 * Uses a blocking background reader thread and synchronized writer (matching TV Power's
 * zero-coroutines threading model). Supports full remote navigation, coalesced touchpad gestures
 * via [TouchPump], app listing/launching, wake/sleep, media control, and live RTI keyboard input
 * driven by pushed `_tiStarted`/`_tiStopped` events.
 */
internal class CompanionClient(
    val host: String,
    val port: Int,
    private val credentials: HapCredentials,
    private val displayName: String = AppleTvCredentialsStore.defaultControllerName(),
    private val socketFactory: () -> Socket = { Socket() },
) : Closeable {

    data class TouchSample(val x: Long, val y: Long, val phase: AppleTvTouchPhase)

    var onDisconnected: ((Throwable?) -> Unit)? = null
    var onSystemStatusChanged: ((AppleTvSystemStatus) -> Unit)? = null
    var onKeyboardFocusChanged: ((Boolean) -> Unit)? = null
    var onMediaCapabilitiesChanged: ((Long) -> Unit)? = null

    @Volatile private var socket: Socket? = null
    @Volatile private var input: DataInputStream? = null
    @Volatile private var output: OutputStream? = null
    private val writeLock = Any()

    @Volatile private var sessionKeys: CompanionSessionKeys? = null
    private var outCounter: Long = 0L
    private var inCounter: Long = 0L
    private val nextXid = AtomicInteger(Random.nextInt(1, 0xFFFF))

    private val pendingResponses = ConcurrentHashMap<Long, CompletableFuture<Map<Any?, Any?>>>()
    private val closed = AtomicBoolean(false)
    private val connected = AtomicBoolean(false)
    private val touchBaseNanos = AtomicLong(System.nanoTime())

    @Volatile var sessionId: Long = 0L
        private set
    @Volatile var systemStatus: AppleTvSystemStatus = AppleTvSystemStatus.UNKNOWN
        private set
    @Volatile var mediaCapabilitiesMask: Long = 0L
        private set
    @Volatile private var latestTiData: ByteArray? = null
    @Volatile var isKeyboardFocused: Boolean = false
        private set

    private var readerThread: Thread? = null
    private var touchPump: TouchPump? = null

    val isConnected: Boolean
        get() = connected.get() && !closed.get() && socket?.isClosed == false

    /** Connects, runs HAP Pair-Verify, starts reader loop, and initializes Companion sub-sessions. */
    fun connect(connectTimeoutMs: Int = 5_000, requestTimeoutMs: Long = 6_000L) {
        if (closed.get()) throw IOException("Companion client closed")
        if (port !in 1..65535) throw IOException("Invalid Apple TV port: $port")
        if (!LanHostValidator.isPrivateLanHost(host)) {
            throw IOException("Refused non-LAN Apple TV host: $host")
        }
        val sock = socketFactory()
        socket = sock
        try {
            sock.connect(InetSocketAddress(host, port), connectTimeoutMs)
            sock.soTimeout = 10_000
            sock.tcpNoDelay = true
            sock.keepAlive = true
            val inStream = DataInputStream(sock.getInputStream())
            val outStream = sock.getOutputStream()

            // HAP Pair-Verify M1–M4 before enabling session AEAD encryption
            val verify = HapPairVerify(credentials)
            val m2 = exchangePlainAuth(outStream, inStream, CompanionFrameType.PV_START, verify.buildM1())
            val m3 = verify.buildM3(m2)
            val m4 = exchangePlainAuth(outStream, inStream, CompanionFrameType.PV_NEXT, m3)
            val keys = verify.finishM4(m4)

            if (closed.get()) throw IOException("Companion client closed during Pair-Verify")
            input = inStream
            synchronized(writeLock) {
                if (closed.get()) throw IOException("Companion client closed")
                output = outStream
                sessionKeys = keys
                outCounter = 0L
            }
            inCounter = 0L
            // Enable TCP keepalive and a 30 s read timeout paired with NO_OP keepalive probes so
            // silent router/Wi-Fi drops are detected promptly instead of hanging for 15+ minutes.
            runCatching { sock.keepAlive = true }
            sock.soTimeout = 30_000
            connected.set(true)

            startReaderThread(inStream)

            // Companion connect handshake (order verified against pyatv & real tvOS hardware)
            sendSystemInfo(requestTimeoutMs)
            touchStart(requestTimeoutMs)
            sessionStart(requestTimeoutMs)
            tvRcSessionStart(requestTimeoutMs)
            textInputStart(requestTimeoutMs)
            subscribeEvent("_iMC")

            if (closed.get()) throw IOException("Companion client closed during handshake")
            val pump = TouchPump { sample ->
                sendTouchEventImmediate(sample.x, sample.y, sample.phase)
            }
            touchPump = pump
            if (closed.get()) {
                pump.close()
                touchPump = null
                throw IOException("Companion client closed")
            }
        } catch (e: Exception) {
            runCatching { sock.close() }
            close()
            throw e
        }
    }

    private fun startReaderThread(inStream: DataInputStream) {
        val thread = Thread({
            var failure: Throwable? = null
            try {
                while (!closed.get()) {
                    val (frameType, payload) = try {
                        readFrame(inStream)
                    } catch (_: SocketTimeoutException) {
                        if (closed.get()) break
                        // Send a Companion NO_OP keepalive frame; write failure surfaces dead links quickly
                        writeFrame(CompanionFrameType.NO_OP, ByteArray(0))
                        continue
                    }
                    if (frameType == CompanionFrameType.NO_OP || payload.isEmpty()) continue
                    if (frameType == CompanionFrameType.E_OPACK || frameType == CompanionFrameType.U_OPACK) {
                        val decoded = runCatching { Opack.unpack(payload).first }.getOrNull() as? Map<*, *>
                            ?: continue
                        handleOpackMessage(decoded)
                    }
                }
            } catch (t: Throwable) {
                if (!closed.get()) failure = t
            } finally {
                connected.set(false)
                failAllPending(failure ?: IOException("Companion connection closed"))
                if (!closed.get()) {
                    close()
                    onDisconnected?.invoke(failure)
                }
            }
        }, "TVPower-AppleTV-$host")
        thread.isDaemon = true
        readerThread = thread
        thread.start()
    }

    @Suppress("UNCHECKED_CAST")
    private fun handleOpackMessage(msg: Map<*, *>) {
        val type = (msg["_t"] as? Number)?.toLong() ?: return
        when (type) {
            CompanionMessageType.RESPONSE -> {
                val xid = (msg["_x"] as? Number)?.toLong() ?: return
                pendingResponses.remove(xid)?.complete(msg as Map<Any?, Any?>)
            }
            CompanionMessageType.EVENT -> {
                val eventName = msg["_i"] as? String ?: return
                val content = (msg["_c"] as? Map<Any?, Any?>) ?: emptyMap()
                handleEvent(eventName, content)
            }
        }
    }

    private fun handleEvent(name: String, content: Map<Any?, Any?>) {
        when (name) {
            "_tiStarted" -> {
                val tiData = content["_tiD"] as? ByteArray
                if (tiData != null) {
                    latestTiData = tiData
                    setKeyboardFocus(true)
                }
            }
            "_tiStopped" -> {
                latestTiData = null
                setKeyboardFocus(false)
            }
            "SystemStatus", "TVSystemStatus" -> {
                val stateCode = (content["state"] as? Number)?.toLong()
                    ?: (content["_st"] as? Number)?.toLong()
                if (stateCode != null) {
                    val parsed = AppleTvSystemStatus.fromCode(stateCode)
                    systemStatus = parsed
                    onSystemStatusChanged?.invoke(parsed)
                }
            }
            "_iMC" -> {
                val flags = (content["_mcF"] as? Number)?.toLong() ?: return
                mediaCapabilitiesMask = flags
                onMediaCapabilitiesChanged?.invoke(flags)
            }
        }
    }

    private fun setKeyboardFocus(focused: Boolean) {
        if (isKeyboardFocused != focused) {
            isKeyboardFocused = focused
            onKeyboardFocusChanged?.invoke(focused)
        }
    }

    // ── Handshake Steps ──────────────────────────────────────────────────

    private fun sendSystemInfo(timeoutMs: Long) {
        val stableId = AppleTvCrypto.sha512(credentials.clientId).toHex()
        val macLike = (0 until 6).joinToString(":") {
            stableId.substring(it * 2, it * 2 + 2).uppercase()
        }
        sendRequest(
            "_systemInfo",
            linkedMapOf(
                "_bf" to 0L,
                "_cf" to 512L,
                "_clFl" to 128L,
                "_i" to stableId.substring(0, 12),
                "_idsID" to credentials.clientId,
                "_pubID" to macLike,
                "_sf" to 256L,
                "_sv" to "170.18",
                "model" to (Build.MODEL ?: "").ifBlank { "Android" },
                "name" to displayName,
            ),
            timeoutMs,
        )
    }

    private fun touchStart(timeoutMs: Long) {
        touchBaseNanos.set(System.nanoTime())
        sendRequest(
            "_touchStart",
            linkedMapOf("_width" to 1000.0, "_height" to 1000.0, "_tFl" to 0L),
            timeoutMs,
        )
    }

    private fun sessionStart(timeoutMs: Long) {
        val localSid = Random.nextLong(1L, 0xFFFF_FFFFL)
        val resp = sendRequest(
            "_sessionStart",
            linkedMapOf("_srvT" to SERVICE_TYPE, "_sid" to localSid),
            timeoutMs,
        )
        val content = contentOf(resp)
        val remoteSid = (content["_sid"] as? Number)?.toLong()
            ?: throw CompanionCommandException("Missing _sid in _sessionStart response")
        sessionId = (remoteSid shl 32) or localSid
    }

    private fun tvRcSessionStart(timeoutMs: Long) {
        // Older tvOS versions return an error for TVRCSessionStart — safe to ignore.
        runCatching {
            sendRequest("TVRCSessionStart", mapOf("ProtocolVersionKey" to "1.2"), timeoutMs)
        }
    }

    private fun textInputStart(timeoutMs: Long) {
        val resp = runCatching { sendRequest("_tiStart", emptyMap(), timeoutMs) }.getOrNull() ?: return
        val content = contentOf(resp)
        (content["_tiD"] as? ByteArray)?.let {
            latestTiData = it
            setKeyboardFocus(true)
        }
    }

    private fun subscribeEvent(eventName: String) {
        sendEvent("_interest", mapOf("_regEvents" to listOf(eventName)))
    }

    // ── Remote Controls ──────────────────────────────────────────────────

    /**
     * Single-tap Select/OK.
     *
     * On tvOS Home screen, a bare `_hidC` Select press registers as a long-press (app jiggle).
     * Following `pyatv` / hardware-verified behavior, we send Select down → 20 ms → Select up →
     * `_hidT` Click (`_tPh = 5`) at `(1000, 1000)`.
     */
    fun tapSelect() {
        hidCommand(down = true, command = AppleTvHidCommand.SELECT)
        Thread.sleep(20)
        hidCommand(down = false, command = AppleTvHidCommand.SELECT)
        sendTouchEventImmediate(1000L, 1000L, AppleTvTouchPhase.CLICK)
    }

    fun pressButton(command: AppleTvHidCommand) {
        hidCommand(down = true, command = command)
        Thread.sleep(20)
        hidCommand(down = false, command = command)
    }

    fun holdButton(command: AppleTvHidCommand, holdMs: Long = 700L) {
        sendHidNoWait(down = true, command = command)
        Thread.sleep(holdMs.coerceIn(100L, 2_000L))
        hidCommand(down = false, command = command)
    }

    /** Wake is sent as a single up event (`_hBtS = 2`), matching `pyatv`. */
    fun wake() = hidCommand(down = false, command = AppleTvHidCommand.WAKE)

    /** Sleep is sent as a single up event (`_hBtS = 2`), matching `pyatv`. */
    fun sleep() = hidCommand(down = false, command = AppleTvHidCommand.SLEEP)

    fun hidCommand(down: Boolean, command: AppleTvHidCommand) {
        sendRequest(
            "_hidC",
            linkedMapOf("_hBtS" to if (down) 1L else 2L, "_hidC" to command.code),
        )
    }

    private fun sendHidNoWait(down: Boolean, command: AppleTvHidCommand) {
        sendOpackFrame(
            CompanionFrameType.E_OPACK,
            linkedMapOf(
                "_i" to "_hidC",
                "_t" to CompanionMessageType.REQUEST,
                "_c" to linkedMapOf("_hBtS" to if (down) 1L else 2L, "_hidC" to command.code),
            ),
            includeXid = true,
        )
    }

    fun mediaControl(command: AppleTvMediaCommand, args: Map<String, Any?> = emptyMap()): Map<Any?, Any?> {
        val payload = LinkedHashMap<String, Any?>()
        payload["_mcc"] = command.code
        payload.putAll(args)
        val resp = sendRequest("_mcc", payload)
        return contentOf(resp)
    }

    fun skipBy(seconds: Double) {
        mediaControl(AppleTvMediaCommand.SKIP_BY, mapOf("_skpS" to seconds))
    }

    // ── Touchpad / Swipe ─────────────────────────────────────────────────

    /** Enqueues a touch sample through the coalescing [TouchPump] (safe to call from UI/gesture code). */
    fun submitTouch(x: Long, y: Long, phase: AppleTvTouchPhase) {
        touchPump?.submit(TouchSample(x.coerceIn(0L, 1000L), y.coerceIn(0L, 1000L), phase))
    }

    fun swipe(startX: Long, startY: Long, endX: Long, endY: Long, durationMs: Long = 160L) {
        val steps = (durationMs / 16L).coerceIn(3L, 20L).toInt()
        sendTouchEventImmediate(startX, startY, AppleTvTouchPhase.PRESS)
        for (i in 1 until steps) {
            Thread.sleep(16L)
            val frac = i.toDouble() / steps.toDouble()
            val x = (startX + (endX - startX) * frac).toLong()
            val y = (startY + (endY - startY) * frac).toLong()
            sendTouchEventImmediate(x, y, AppleTvTouchPhase.HOLD)
        }
        Thread.sleep(16L)
        sendTouchEventImmediate(endX, endY, AppleTvTouchPhase.RELEASE)
    }

    private fun sendTouchEventImmediate(x: Long, y: Long, phase: AppleTvTouchPhase) {
        val cx = x.coerceIn(0L, 1000L)
        val cy = y.coerceIn(0L, 1000L)
        val elapsedNs = (System.nanoTime() - touchBaseNanos.get()).coerceAtLeast(0L)
        sendEvent(
            "_hidT",
            linkedMapOf(
                "_ns" to elapsedNs,
                "_tFg" to 1L,
                "_cx" to cx,
                "_tPh" to phase.code,
                "_cy" to cy,
            ),
        )
    }

    // ── Apps & Attention State ───────────────────────────────────────────

    fun appList(): Map<String, String> {
        val resp = sendRequest("FetchLaunchableApplicationsEvent", emptyMap(), timeoutMs = 6_000L)
        val content = contentOf(resp)
        val result = LinkedHashMap<String, String>()
        for ((k, v) in content) {
            val bundleId = k as? String ?: continue
            val appName = v as? String ?: continue
            if (bundleId.isNotBlank() && appName.isNotBlank()) {
                result[bundleId] = appName
            }
        }
        return result
    }

    fun launchApp(bundleIdOrUrl: String) {
        val isUrl = bundleIdOrUrl.contains("://")
        val key = if (isUrl) "_urlS" else "_bundleID"
        sendRequest("_launchApp", mapOf(key to bundleIdOrUrl), timeoutMs = 6_000L)
    }

    fun fetchAttentionState(): AppleTvSystemStatus? = try {
        val resp = sendRequest("FetchAttentionState", emptyMap(), timeoutMs = 3_000L)
        val code = (contentOf(resp)["state"] as? Number)?.toLong()
        code?.let { AppleTvSystemStatus.fromCode(it) }?.also { systemStatus = it }
    } catch (_: Exception) {
        null
    }

    // ── RTI Text Input ───────────────────────────────────────────────────

    /** Returns the current text in the focused tvOS field from the cached `_tiD` archive, if any. */
    fun currentText(): String? {
        val tiData = latestTiData ?: return null
        val props = KeyedArchiver.readArchiveProperties(
            tiData,
            listOf("documentState", "docSt", "contextBeforeInput"),
        )
        return props[0] as? String
    }

    /** Returns a stable hex identifier for the active RTI text-input session (`sessionUUID`). */
    fun currentRtiSessionKey(): String? {
        val tiData = latestTiData ?: return null
        val props = KeyedArchiver.readArchiveProperties(tiData, listOf("sessionUUID"))
        return (props[0] as? ByteArray)?.takeIf { it.isNotEmpty() }?.toHex()
    }

    /**
     * Inserts [text] into the currently focused tvOS text field via RTI (`_tiC`).
     *
     * Uses the `_tiD` archive cached from pushed `_tiStarted` events (or a fallback `_tiStart`
     * query if none was cached yet). Returns `false` if no text field is focused on the Apple TV.
     */
    fun sendText(text: String, clearPrevious: Boolean = false): Boolean {
        var tiData = latestTiData
        if (tiData == null) {
            textInputStart(2_000L)
            val deadline = System.currentTimeMillis() + 600L
            while (latestTiData == null && System.currentTimeMillis() < deadline) {
                Thread.sleep(30L)
            }
            tiData = latestTiData ?: return false
        }
        val props = KeyedArchiver.readArchiveProperties(tiData, listOf("sessionUUID"))
        val sessionUuid = props[0] as? ByteArray ?: return false
        if (clearPrevious) {
            sendEvent(
                "_tiC",
                linkedMapOf("_tiV" to 1L, "_tiD" to RtiPayloads.clearTextPayload(sessionUuid)),
            )
        }
        if (text.isNotEmpty()) {
            sendEvent(
                "_tiC",
                linkedMapOf("_tiV" to 1L, "_tiD" to RtiPayloads.inputTextPayload(sessionUuid, text)),
            )
        }
        return true
    }

    // ── Low-level OPACK Request / Event Framing ──────────────────────────

    internal fun sendRequest(
        identifier: String,
        content: Map<String, Any?>,
        timeoutMs: Long = 5_000L,
    ): Map<Any?, Any?> {
        if (!isConnected) throw IOException("Not connected to Apple TV")
        val xid = nextXid.getAndIncrement().toLong() and 0xFFFF_FFFFL
        val future = CompletableFuture<Map<Any?, Any?>>()
        pendingResponses[xid] = future
        if (!isConnected) {
            pendingResponses.remove(xid)
            throw IOException("Not connected to Apple TV")
        }
        try {
            sendOpackFrame(
                CompanionFrameType.E_OPACK,
                linkedMapOf(
                    "_i" to identifier,
                    "_t" to CompanionMessageType.REQUEST,
                    "_x" to xid,
                    "_c" to content,
                ),
                includeXid = false,
            )
            val resp = future.get(timeoutMs, TimeUnit.MILLISECONDS)
            val errorMsg = resp["_em"] as? String
            if (!errorMsg.isNullOrBlank()) {
                throw CompanionCommandException("$identifier failed: $errorMsg")
            }
            return resp
        } catch (e: CompanionCommandException) {
            throw e
        } catch (e: Exception) {
            pendingResponses.remove(xid)
            throw IOException("$identifier timed out or failed: ${e.message}", e)
        }
    }

    internal fun sendEvent(identifier: String, content: Map<String, Any?>) {
        if (!isConnected) throw IOException("Not connected to Apple TV")
        sendOpackFrame(
            CompanionFrameType.E_OPACK,
            linkedMapOf(
                "_i" to identifier,
                "_t" to CompanionMessageType.EVENT,
                "_c" to content,
            ),
            includeXid = true,
        )
    }

    private fun sendOpackFrame(
        frameType: Int,
        payloadMap: Map<String, Any?>,
        includeXid: Boolean,
    ) {
        val finalMap = if (includeXid) {
            LinkedHashMap<String, Any?>(payloadMap).apply {
                put("_x", nextXid.getAndIncrement().toLong() and 0xFFFF_FFFFL)
            }
        } else {
            payloadMap
        }
        val packed = Opack.pack(finalMap)
        writeFrame(frameType, packed)
    }

    private fun writeFrame(frameType: Int, plaintext: ByteArray) {
        synchronized(writeLock) {
            val out = output ?: throw IOException("Companion socket closed")
            val keys = sessionKeys
            if (keys == null || plaintext.isEmpty()) {
                val header = encodeHeader(frameType, plaintext.size)
                out.write(header)
                if (plaintext.isNotEmpty()) out.write(plaintext)
                out.flush()
                return
            }
            val encryptedLen = plaintext.size + 16
            val header = encodeHeader(frameType, encryptedLen)
            val nonce = AppleTvCrypto.counterNonce(outCounter++)
            val sealed = AppleTvCrypto.chaChaEncrypt(keys.outputKey, nonce, plaintext, aad = header)
            out.write(header)
            out.write(sealed)
            out.flush()
        }
    }

    private val rxLock = Any()

    private fun readFrame(inStream: DataInputStream): Pair<Int, ByteArray> {
        // Only a timeout BEFORE byte 0 of the next frame is a clean idle keepalive trigger.
        // Any SocketTimeoutException after byte 0 means the TCP stream is mid-frame and must
        // fail closed so we never desynchronize frame framing.
        val first = inStream.read()
        if (first < 0) throw EOFException("Companion stream closed")
        val header = ByteArray(4)
        header[0] = first.toByte()
        try {
            inStream.readFully(header, 1, 3)
        } catch (e: SocketTimeoutException) {
            throw IOException("Companion stream timed out mid-header", e)
        }
        val frameType = header[0].toInt() and 0xFF
        val length = ((header[1].toInt() and 0xFF) shl 16) or
            ((header[2].toInt() and 0xFF) shl 8) or
            (header[3].toInt() and 0xFF)
        if (length > MAX_FRAME_BYTES) throw IOException("Companion frame too large: $length")
        if (length == 0) return frameType to ByteArray(0)

        val body = ByteArray(length)
        try {
            inStream.readFully(body)
        } catch (e: SocketTimeoutException) {
            throw IOException("Companion stream timed out mid-body ($length bytes)", e)
        }
        val decrypted = synchronized(rxLock) {
            val keys = sessionKeys ?: return frameType to body
            val nonce = AppleTvCrypto.counterNonce(inCounter++)
            try {
                AppleTvCrypto.chaChaDecrypt(keys.inputKey, nonce, body, aad = header)
            } catch (e: Exception) {
                throw IOException("Failed to decrypt Companion frame (type=0x${frameType.toString(16)})", e)
            }
        }
        return frameType to decrypted
    }

    @Suppress("UNCHECKED_CAST")
    private fun contentOf(response: Map<Any?, Any?>): Map<Any?, Any?> =
        (response["_c"] as? Map<Any?, Any?>) ?: emptyMap()

    private fun failAllPending(cause: Throwable) {
        val iter = pendingResponses.entries.iterator()
        while (iter.hasNext()) {
            val entry = iter.next()
            entry.value.completeExceptionally(cause)
            iter.remove()
        }
    }

    /** Gracefully stops Companion sub-sessions and closes the socket. */
    fun disconnectGracefully() {
        touchPump?.close()
        touchPump = null
        if (isConnected) {
            if (sessionId != 0L) {
                runCatching {
                    sendRequest("_sessionStop", mapOf("_srvT" to SERVICE_TYPE, "_sid" to OpackUInt64(sessionId)), 1_000L)
                }
            }
            runCatching { sendRequest("_touchStop", mapOf("_i" to 1L), 1_000L) }
            runCatching { sendRequest("_tiStop", emptyMap(), 1_000L) }
        }
        close()
    }

    override fun close() {
        if (closed.compareAndSet(false, true)) {
            connected.set(false)
            touchPump?.close()
            touchPump = null
            failAllPending(IOException("Companion client closed"))
            val sockToClose = socket
            socket = null
            input = null
            // Close the socket before zeroing keys so the reader thread unblocks cleanly
            // without racing against an in-place zeroized inputKey.
            runCatching { sockToClose?.close() }
            val keysToZero = synchronized(writeLock) {
                output = null
                sessionKeys?.also { it.outputKey.fill(0) }
            }
            synchronized(rxLock) {
                sessionKeys = null
                keysToZero?.inputKey?.fill(0)
            }
        }
    }

    /**
     * Coalescing touch sample queue: when Wi-Fi lags behind finger motion, consecutive `HOLD`
     * samples collapse into the newest coordinate while `PRESS`, `RELEASE`, and `CLICK` always send.
     */
    private class TouchPump(private val send: (TouchSample) -> Unit) : Closeable {
        private val queue = LinkedBlockingQueue<TouchSample>()
        private val closed = AtomicBoolean(false)
        private val worker = Executors.newSingleThreadExecutor { r ->
            Thread(r, "TVPower-AppleTV-Touch").apply { isDaemon = true }
        }

        init {
            worker.execute {
                while (!closed.get()) {
                    val first = try {
                        queue.take()
                    } catch (_: InterruptedException) {
                        break
                    }
                    var current = first
                    while (true) {
                        val next = queue.poll() ?: break
                        if (current.phase == AppleTvTouchPhase.HOLD && next.phase == AppleTvTouchPhase.HOLD) {
                            current = next
                        } else {
                            runCatching { send(current) }
                            current = next
                        }
                    }
                    runCatching { send(current) }
                }
            }
        }

        fun submit(sample: TouchSample) {
            if (!closed.get()) queue.offer(sample)
        }

        override fun close() {
            if (closed.compareAndSet(false, true)) {
                queue.clear()
                worker.shutdownNow()
            }
        }
    }

    companion object {
        private const val SERVICE_TYPE = "com.apple.tvremoteservices"
        private const val MAX_FRAME_BYTES = 4 * 1024 * 1024
    }
}

internal fun encodeHeader(frameType: Int, length: Int): ByteArray = byteArrayOf(
    (frameType and 0xFF).toByte(),
    ((length ushr 16) and 0xFF).toByte(),
    ((length ushr 8) and 0xFF).toByte(),
    (length and 0xFF).toByte(),
)

@Suppress("UNCHECKED_CAST")
internal fun exchangePlainAuth(
    output: OutputStream,
    input: DataInputStream,
    frameType: Int,
    payload: Map<String, Any?>,
): Map<Any?, Any?> {
    val encoded = Opack.pack(payload)
    output.write(encodeHeader(frameType, encoded.size))
    output.write(encoded)
    output.flush()

    val header = ByteArray(4)
    input.readFully(header)
    val len = ((header[1].toInt() and 0xFF) shl 16) or
        ((header[2].toInt() and 0xFF) shl 8) or
        (header[3].toInt() and 0xFF)
    if (len <= 0 || len > 1024 * 1024) throw IOException("Invalid auth response frame length: $len")
    val body = ByteArray(len)
    input.readFully(body)
    return Opack.unpack(body).first as? Map<Any?, Any?>
        ?: throw IOException("Unexpected non-dict auth response")
}

/**
 * Shared warm Companion session manager for the active Apple TV.
 *
 * Keeps a single persistent connection alive while controlling an Apple TV (so OK/D-Pad/SwipePad
 * are instant and `_tiStarted` keyboard focus events arrive live), automatically re-resolves
 * ephemeral Companion ports via Bonjour after Apple TV reboots, and tears down cleanly when
 * switching to another device.
 */
internal object AppleTvSessionManager {

    enum class Status {
        DISCONNECTED,
        CONNECTING,
        CONNECTED,
        NEEDS_PAIRING,
    }

    private val lock = Any()
    private val sessionGen = AtomicLong(0L)
    @Volatile private var activeDeviceId: String? = null
    @Volatile private var activeClient: CompanionClient? = null
    @Volatile private var activeStatus: Status = Status.DISCONNECTED
    private var inFlightConnect: Pair<String, CompletableFuture<Pair<CompanionClient?, Status>>>? = null

    private val statusListeners = CopyOnWriteArrayList<(Status) -> Unit>()
    private val keyboardListeners = CopyOnWriteArrayList<(Boolean) -> Unit>()

    fun status(): Status = activeStatus

    fun statusFor(deviceId: String?): Status = synchronized(lock) {
        if (!deviceId.isNullOrBlank() && activeDeviceId == deviceId) activeStatus else Status.DISCONNECTED
    }

    fun addStatusListener(listener: (Status) -> Unit) {
        statusListeners.addIfAbsent(listener)
    }

    fun removeStatusListener(listener: (Status) -> Unit) {
        statusListeners.remove(listener)
    }

    fun addKeyboardFocusListener(listener: (Boolean) -> Unit) {
        keyboardListeners.addIfAbsent(listener)
    }

    fun removeKeyboardFocusListener(listener: (Boolean) -> Unit) {
        keyboardListeners.remove(listener)
    }

    private fun notifyStatus(status: Status) {
        statusListeners.forEach { runCatching { it(status) } }
    }

    private fun setStatusIfCurrent(deviceId: String, gen: Long, status: Status) {
        val shouldNotify = synchronized(lock) {
            if (sessionGen.get() == gen && activeDeviceId == deviceId) {
                activeStatus = status
                true
            } else {
                false
            }
        }
        if (shouldNotify) notifyStatus(status)
    }

    fun currentClientFor(deviceId: String): CompanionClient? = synchronized(lock) {
        if (activeDeviceId == deviceId && activeClient?.isConnected == true) activeClient else null
    }

    fun isKeyboardFocused(deviceId: String?): Boolean =
        if (deviceId.isNullOrBlank()) false else currentClientFor(deviceId)?.isKeyboardFocused == true

    fun currentKeyboardText(deviceId: String?): String =
        if (deviceId.isNullOrBlank()) "" else currentClientFor(deviceId)?.currentText().orEmpty()

    fun currentRtiSessionKey(deviceId: String?): String? =
        if (deviceId.isNullOrBlank()) null else currentClientFor(deviceId)?.currentRtiSessionKey()

    /**
     * Returns an open [CompanionClient] for [target], reusing the warm session when already
     * connected or connecting + healing the ephemeral port via Bonjour if needed.
     *
     * Deduplicates concurrent callers for the same device and aborts cleanly if the user switches
     * away or calls [disconnectShared] while connecting.
     */
    fun getOrConnect(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
        forceReconnect: Boolean = false,
    ): Pair<CompanionClient?, Status> {
        val existingInFlight: CompletableFuture<Pair<CompanionClient?, Status>>?
        val myFuture: CompletableFuture<Pair<CompanionClient?, Status>>?
        val myGen: Long
        var oldClientToClose: CompanionClient? = null
        var notifyConnecting = false

        synchronized(lock) {
            if (!forceReconnect && activeDeviceId == target.id && activeClient?.isConnected == true) {
                return activeClient to Status.CONNECTED
            }
            val currentFlight = inFlightConnect
            if (!forceReconnect && currentFlight != null && currentFlight.first == target.id && !currentFlight.second.isDone) {
                existingInFlight = currentFlight.second
                myFuture = null
                myGen = sessionGen.get()
            } else {
                existingInFlight = null
                myGen = sessionGen.incrementAndGet()
                if (activeDeviceId != target.id || forceReconnect) {
                    oldClientToClose = activeClient
                    activeClient = null
                    activeDeviceId = target.id
                }
                val f = CompletableFuture<Pair<CompanionClient?, Status>>()
                inFlightConnect = target.id to f
                myFuture = f
                activeStatus = Status.CONNECTING
                notifyConnecting = true
            }
        }

        oldClientToClose?.let { prev -> AppExecutors.io { prev.disconnectGracefully() } }
        if (notifyConnecting) notifyStatus(Status.CONNECTING)

        if (existingInFlight != null) {
            return runCatching { existingInFlight.get(12L, TimeUnit.SECONDS) }
                .getOrElse { null to Status.DISCONNECTED }
        }

        val future = myFuture!!
        val result: Pair<CompanionClient?, Status> = try {
            connectInternal(context, prefs, target, myGen)
        } catch (_: Exception) {
            setStatusIfCurrent(target.id, myGen, Status.DISCONNECTED)
            null to Status.DISCONNECTED
        } finally {
            synchronized(lock) {
                if (inFlightConnect?.second === future) {
                    inFlightConnect = null
                }
            }
        }
        future.complete(result)
        return result
    }

    private fun connectInternal(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
        myGen: Long,
    ): Pair<CompanionClient?, Status> {
        val creds = AppleTvCredentialsStore.load(prefs, target.id)
        if (creds == null) {
            setStatusIfCurrent(target.id, myGen, Status.NEEDS_PAIRING)
            return null to Status.NEEDS_PAIRING
        }

        val (savedHost, savedPort) = AppleTvCredentialsStore.parseHostPort(target.ip)
        if (savedHost.isNotEmpty() && !LanHostValidator.isPrivateLanHost(savedHost)) {
            setStatusIfCurrent(target.id, myGen, Status.DISCONNECTED)
            return null to Status.DISCONNECTED
        }

        fun tryConnect(host: String, port: Int): CompanionClient? {
            if (sessionGen.get() != myGen) return null
            if (host.isBlank() || port !in 1..65535) return null
            if (!LanHostValidator.isPrivateLanHost(host)) return null
            val client = CompanionClient(
                host = host,
                port = port,
                credentials = creds,
                socketFactory = {
                    LanNetwork.networkForTarget(context, host)?.socketFactory?.createSocket() ?: Socket()
                },
            )
            client.onDisconnected = {
                val notify = synchronized(lock) {
                    if (activeClient === client) {
                        activeClient = null
                        activeStatus = Status.DISCONNECTED
                        true
                    } else {
                        false
                    }
                }
                if (notify) notifyStatus(Status.DISCONNECTED)
            }
            client.onKeyboardFocusChanged = { focused ->
                if (activeClient === client) {
                    keyboardListeners.forEach { runCatching { it(focused) } }
                }
            }
            return try {
                client.connect()
                if (sessionGen.get() != myGen) {
                    client.disconnectGracefully()
                    return null
                }
                client
            } catch (e: PairingException) {
                client.close()
                if (e.errorCode == TlvErrorCode.AUTHENTICATION) {
                    setStatusIfCurrent(target.id, myGen, Status.NEEDS_PAIRING)
                    throw e
                }
                null
            } catch (_: Exception) {
                client.close()
                null
            }
        }

        return try {
            var client = tryConnect(savedHost, savedPort)
            if (client == null && sessionGen.get() == myGen) {
                // Companion port is ephemeral across reboots — re-resolve via Bonjour
                val resolved = AppleTvDiscovery.resolveEndpoint(
                    context = context,
                    serviceName = target.udn.ifBlank { target.name },
                    hostHint = savedHost,
                    timeoutMs = 3_000L,
                )
                if (resolved != null && sessionGen.get() == myGen) {
                    client = tryConnect(resolved.ip, resolved.port)
                    if (client != null && resolved.hostPort != target.ip) {
                        TvStore.updateEndpoint(prefs, target.id, resolved.hostPort)
                    }
                }
            }
            if (client != null) {
                val committed = synchronized(lock) {
                    if (sessionGen.get() == myGen && activeDeviceId == target.id) {
                        val prev = activeClient
                        activeClient = client
                        activeStatus = Status.CONNECTED
                        prev?.let { p -> AppExecutors.io { p.disconnectGracefully() } }
                        true
                    } else {
                        false
                    }
                }
                if (committed) {
                    notifyStatus(Status.CONNECTED)
                    client to Status.CONNECTED
                } else {
                    AppExecutors.io { client.disconnectGracefully() }
                    null to Status.DISCONNECTED
                }
            } else {
                setStatusIfCurrent(target.id, myGen, Status.DISCONNECTED)
                null to Status.DISCONNECTED
            }
        } catch (_: PairingException) {
            setStatusIfCurrent(target.id, myGen, Status.NEEDS_PAIRING)
            null to Status.NEEDS_PAIRING
        }
    }

    /** Disconnects any warm Apple TV session (call when switching remotes, pausing, or entering Demo Mode). */
    fun disconnectShared() {
        val toClose: CompanionClient?
        synchronized(lock) {
            sessionGen.incrementAndGet()
            toClose = activeClient
            activeClient = null
            activeDeviceId = null
            activeStatus = Status.DISCONNECTED
            inFlightConnect = null
        }
        if (toClose != null) {
            AppExecutors.io { toClose.disconnectGracefully() }
        }
    }
}
