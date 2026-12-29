package com.nic.lgpower.devices.androidtv

import android.content.Context
import android.os.Build
import com.nic.lgpower.core.AppExecutors
import com.nic.lgpower.core.AppPrefs
import com.nic.lgpower.core.CommandResult
import com.nic.lgpower.core.DevDiagnostics
import com.nic.lgpower.core.DeviceApp
import com.nic.lgpower.core.TvStore
import com.nic.lgpower.core.network.LanHostValidator
import com.nic.lgpower.core.network.LanNetwork
import com.nic.lgpower.core.network.WakeOnLan
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.security.cert.X509Certificate
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.SSLSocket
import org.json.JSONArray
import org.json.JSONObject

/**
 * Client for NVIDIA Shield / Android TV Remote Protocol v2:
 * - Pairing over mutual TLS on TCP port 6467 (6-hex-character PIN displayed on TV)
 * - Remote control over mutual TLS on TCP port 6466 (protobuf key injection, IME text, app links)
 */
class ShieldClient(
    context: Context,
    private val pinnedTarget: TvStore.Tv? = null,
) {

    companion object {
        const val PAIRING_PORT = 6467
        const val REMOTE_PORT = 6466
        const val VOICE_SAMPLE_RATE = 8000
        const val VOICE_CHUNK_BYTES = 1600 // 100 ms of 8 kHz 16-bit mono PCM
        const val VOICE_CHUNK_MAX_SIZE = 20 * 1024

        // Process-wide shared Remote Protocol v2 session state (matches WebOsClient / SamsungTvClient)
        // so MainActivity, widgets, QuickPad, and HeadlessIdleReaper share one warm TLS socket.
        private val sessionLock = Any()
        private val writeLock = Any()
        @Volatile private var remoteSocket: SSLSocket? = null
        @Volatile private var connectingSocket: SSLSocket? = null
        @Volatile private var remoteOut: OutputStream? = null
        @Volatile private var connectedIp: String = ""
        @Volatile private var handshakeReady = false
        @Volatile private var handshakeReadyAtMs = 0L
        @Volatile private var watching = false
        @Volatile private var sessionActive = false
        @Volatile private var currentStarted = false
        @Volatile private var hasReceivedStart = false
        @Volatile private var negotiatedFeatures = ShieldProto.FEATURES_ALL
        @Volatile private var imeFieldCounter = 0
        @Volatile private var imeValue = ""
        @Volatile private var imeStart = 0
        @Volatile private var imeEnd = 0
        @Volatile private var hasServerImeValue = false
        @Volatile private var imeCounter = 0
        @Volatile private var hasImeCounter = false
        @Volatile private var hasImeFieldCounter = false
        @Volatile private var imeFieldActive = false
        @Volatile private var imeOpenSeq = 0
        @Volatile private var currentApp = ""
        @Volatile private var lastTextSendAtMs = 0L
        @Volatile private var lastBatchEditSentAtMs = 0L
        @Volatile private var lastBatchEditSeq = 0
        private val imeStateLock = java.util.concurrent.locks.ReentrantLock()
        private val imeStateChanged = imeStateLock.newCondition()
        @Volatile private var imeStateSeq = 0
        @Volatile private var readyLatch = CountDownLatch(1)
        @Volatile private var voiceLatch: CountDownLatch? = null
        @Volatile private var voiceSessionId: Int? = null
        private val heldKeys = java.util.Collections.synchronizedSet(LinkedHashSet<Int>())
        private val heldKeyTransport = java.util.concurrent.ConcurrentHashMap<Int, Int>()
        private val heldWireKeyCodes = java.util.concurrent.ConcurrentHashMap<Int, Int>()
        @Volatile private var held6466CenterDownAtMs = 0L
        @Volatile private var lastEndLongAtMs = 0L
        private var readerGeneration = 0
        @Volatile private var sessionThread: Thread? = null
        @Volatile private var inBackoffSleep = false

        @Volatile private var sharedStatusChanged: ((Status) -> Unit)? = null
        @Volatile private var sharedVolumeChanged: ((VolumeInfo) -> Unit)? = null
        @Volatile private var sharedImeFocusChanged: ((hasField: Boolean) -> Unit)? = null
        @Volatile private var sharedImeShowRequested: ((imeKey: String, value: String) -> Unit)? = null
        @Volatile private var sharedVoiceBeginRemotely: ((sessionId: Int, packageName: String) -> Unit)? = null
        @Volatile private var sharedVoiceEndedRemotely: ((sessionId: Int) -> Unit)? = null

        fun isConnectedTo(ip: String): Boolean =
            ip.isNotBlank() &&
                handshakeReady &&
                remoteOut != null &&
                connectedIp == ip &&
                remoteSocket?.isClosed == false

        /**
         * Immediately tears down the shared port-6466 Android TV / Shield session without needing
         * a [ShieldClient] instance (so non-Shield remotes never leave Shield's IME session active).
         */
        fun disconnectShared() {
            sharedStatusChanged = null
            sharedVolumeChanged = null
            sharedImeFocusChanged = null
            sharedImeShowRequested = null
            sharedVoiceBeginRemotely = null
            sharedVoiceEndedRemotely = null
            val toClose: SSLSocket?
            val toCloseConnecting: SSLSocket?
            val toCloseOut: OutputStream?
            val wasReady: Boolean
            val hadIme: Boolean
            synchronized(sessionLock) {
                watching = false
                sessionActive = false
                readerGeneration++
                sessionThread?.interrupt()
                toClose = remoteSocket
                toCloseConnecting = connectingSocket
                toCloseOut = remoteOut
                wasReady = handshakeReady
                hadIme = (negotiatedFeatures and ShieldProto.FEATURE_IME) != 0
                remoteSocket = null
                connectingSocket = null
                remoteOut = null
                connectedIp = ""
                handshakeReady = false
                currentStarted = false
                hasReceivedStart = false
                readyLatch.countDown()
                readyLatch = CountDownLatch(1)
                negotiatedFeatures = ShieldProto.FEATURES_ALL
                imeCounter = 0
                imeFieldCounter = 0
                hasImeCounter = false
                hasImeFieldCounter = false
                imeFieldActive = false
                imeValue = ""
                imeStart = 0
                imeEnd = 0
                hasServerImeValue = false
                lastBatchEditSentAtMs = 0L
                currentApp = ""
                voiceSessionId = null
                voiceLatch?.countDown()
                voiceLatch = null
                heldKeys.clear()
                heldKeyTransport.entries.removeIf { it.value == 6466 }
                held6466CenterDownAtMs = 0L
                lastEndLongAtMs = 0L
            }
            if (toClose != null || toCloseConnecting != null) {
                DevDiagnostics.log(
                    "Shield6466",
                    "disconnectShared wasReady=$wasReady hadIme=$hadIme sock=${toClose != null} connSock=${toCloseConnecting != null}",
                )
                AppExecutors.io {
                    // Explicitly relinquish active IME/remote control before closing the socket
                    // so Android TV releases Virtual Remote Keyboard immediately instead of
                    // waiting for keepalive timeout.
                    if (toClose != null && wasReady && hadIme && toCloseOut != null && !toClose.isClosed) {
                        runCatching {
                            synchronized(writeLock) {
                                ShieldProto.writeFrame(toCloseOut, ShieldProto.remoteSetActive(0))
                            }
                            DevDiagnostics.log("Shield6466", "sent RemoteSetActive(0) before close")
                        }
                        runCatching { Thread.sleep(60L) }
                    }
                    if (toClose != null) runCatching { toClose.close() }
                    if (toCloseConnecting != null && toCloseConnecting !== toClose) {
                        runCatching { toCloseConnecting.close() }
                    }
                }
            }
        }

        /** Human-readable live snapshot for the Developer Test Lab. */
        fun diagnosticStatus(): String {
            val state = when {
                handshakeReady && remoteSocket?.isClosed == false -> "READY"
                sessionActive || connectingSocket != null -> "CONNECTING"
                else -> "CLOSED"
            }
            val hasIme = (negotiatedFeatures and ShieldProto.FEATURE_IME) != 0
            return "6466=$state ip=${connectedIp.ifBlank { "-" }} " +
                "feat=0x${negotiatedFeatures.toString(16)}(IME=${if (hasIme) "ON" else "OFF"}) " +
                "imeActive=$imeFieldActive c=$imeCounter/$imeFieldCounter"
        }

        /** Developer Test Lab helper: sends an explicit RemoteSetActive([active]) on the live socket. */
        fun sendRawSetActive(active: Int): Boolean {
            val out = remoteOut ?: return false
            return runCatching {
                synchronized(writeLock) {
                    ShieldProto.writeFrame(out, ShieldProto.remoteSetActive(active))
                }
                DevDiagnostics.log("Shield6466", "manual RemoteSetActive(0x${active.toString(16)}) sent")
                true
            }.getOrElse {
                DevDiagnostics.log("Shield6466", "manual RemoteSetActive failed: ${it.message}")
                false
            }
        }

        fun pickDefaultShortcuts(installed: List<DeviceApp>): List<DeviceApp> {
            val preferred = listOf(
                "com.google.android.youtube.tv",
                "com.teamsmart.videomanager.tv",
                "com.netflix.ninja",
                "com.plexapp.android",
                "com.disney.disneyplus",
                "com.amazon.amazonvideo.livingroom",
                "com.spotify.tv.android",
                "org.xbmc.kodi",
            )
            val byId = installed.associateBy { it.id }
            val chosen = preferred.mapNotNull { byId[it] }.toMutableList()
            for (app in installed) {
                if (chosen.size >= 4) break
                if (chosen.none { it.id == app.id }) chosen.add(app)
            }
            return chosen.take(4)
        }
    }

    private val appContext = context.applicationContext
    private val prefs = AppPrefs.get(appContext)
    private val shieldService by lazy { ShieldMouseClient.getInstance(appContext) }

    val deviceIp: String get() = pinnedTarget?.ip ?: (prefs.getString(AppPrefs.KEY_TV_IP, "") ?: "")

    val isGenericAndroidTv: Boolean
        get() = pinnedTarget?.let { TvStore.isAndroidTv(it) } ?: TvStore.activeIsAndroidTv(prefs)

    private val deviceLabel: String get() = if (isGenericAndroidTv) "Android TV" else "Shield"

    private val useShieldCompanion: Boolean
        get() = (pinnedTarget?.let { TvStore.isShield(it) } ?: TvStore.activeIsShield(prefs)) &&
            deviceIp.isNotBlank() &&
            shieldService.isPaired(deviceIp)

    fun isServicePaired(): Boolean = useShieldCompanion

    sealed class Status {
        data object Connecting : Status()
        data object Connected : Status()
        data object Sleeping : Status()
        data object Disconnected : Status()
    }

    sealed class PinResult {
        data object Success : PinResult()
        data object InvalidPin : PinResult()
        data class Error(val message: String) : PinResult()
    }

    data class VolumeInfo(val levelPercent: Int?, val muted: Boolean)

    // ── Pairing (port 6467) ───────────────────────────────────────────────────

    class PairingSession internal constructor(
        private val socket: SSLSocket,
        private val input: InputStream,
        private val output: OutputStream,
        private val clientMod: ByteArray,
        private val clientExp: ByteArray,
        private val serverMod: ByteArray,
        private val serverExp: ByteArray,
        private val serverFingerprint: String,
    ) {
        private val closed = AtomicBoolean(false)

        fun submitPin(pinHex: String): PinResult {
            if (closed.get()) return PinResult.Error("Pairing connection closed")
            val secret = ShieldProto.computePairingSecret(
                clientMod, clientExp, serverMod, serverExp, pinHex
            ) ?: return PinResult.InvalidPin

            return try {
                ShieldProto.writeFrame(output, ShieldProto.pairingSecret(secret))
                val ackPayload = ShieldProto.readFrame(input)
                val ack = ShieldProto.parsePairing(ackPayload)
                if (ack.isSecretAck && ack.status == ShieldProto.STATUS_OK) {
                    close()
                    PinResult.Success
                } else {
                    PinResult.InvalidPin
                }
            } catch (e: Exception) {
                close()
                PinResult.Error(e.message ?: "Pairing failed")
            }
        }

        fun fingerprint(): String = serverFingerprint

        fun close() {
            if (closed.compareAndSet(false, true)) {
                runCatching { socket.close() }
            }
        }
    }

    fun startPairing(
        ip: String,
        onPinPrompt: (PairingSession) -> Unit,
        onError: (String) -> Unit,
    ): () -> Unit {
        val cancelled = AtomicBoolean(false)
        val activeSocket = AtomicReference<SSLSocket?>(null)

        Thread({
            var sock: SSLSocket? = null
            try {
                val identity = ShieldCert.ensureUniqueForPairing(prefs)
                val serverCertRef = AtomicReference<X509Certificate?>(null)
                val ctx = ShieldCert.sslContext(identity) { serverCertRef.set(it) }
                val raw = openBoundSocket(ip, PAIRING_PORT, timeoutMs = 8_000)
                val ssl = try {
                    ctx.socketFactory.createSocket(raw, ip, PAIRING_PORT, true) as SSLSocket
                } catch (e: Exception) {
                    runCatching { raw.close() }
                    throw e
                }
                sock = ssl
                activeSocket.set(sock)
                if (cancelled.get()) { sock.close(); return@Thread }
                ssl.soTimeout = 15_000
                ssl.useClientMode = true
                ssl.startHandshake()
                if (cancelled.get()) { sock.close(); return@Thread }

                val serverCert = (serverCertRef.get()
                    ?: sock.session.peerCertificates.firstOrNull() as? X509Certificate)
                    ?: throw IllegalStateException("Shield did not present a certificate")
                val (cMod, cExp) = ShieldCert.rsaParts(identity.certificate)
                    ?: throw IllegalStateException("Invalid client key")
                val (sMod, sExp) = ShieldCert.rsaParts(serverCert)
                    ?: throw IllegalStateException("Invalid Shield key")

                val out = sock.outputStream
                val inp = sock.inputStream

                val serviceName = ShieldCert.clientCommonName(prefs)
                val clientName = ShieldCert.clientDisplayName(prefs, Build.MODEL)
                ShieldProto.writeFrame(out, ShieldProto.pairingRequest(serviceName, clientName))
                val reqAck = ShieldProto.parsePairing(ShieldProto.readFrame(inp))
                if (!reqAck.isRequestAck || reqAck.status != ShieldProto.STATUS_OK) {
                    throw IllegalStateException("Pairing request rejected (${reqAck.status})")
                }

                ShieldProto.writeFrame(out, ShieldProto.pairingOption())
                val opt = ShieldProto.parsePairing(ShieldProto.readFrame(inp))
                if (!opt.isOption || opt.status != ShieldProto.STATUS_OK) {
                    throw IllegalStateException("Pairing options rejected (${opt.status})")
                }

                ShieldProto.writeFrame(out, ShieldProto.pairingConfiguration())
                val cfgAck = ShieldProto.parsePairing(ShieldProto.readFrame(inp))
                if (!cfgAck.isConfigAck || cfgAck.status != ShieldProto.STATUS_OK) {
                    throw IllegalStateException("Pairing configuration rejected (${cfgAck.status})")
                }

                if (cancelled.get()) { sock.close(); return@Thread }
                val session = PairingSession(
                    sock, inp, out,
                    cMod, cExp, sMod, sExp,
                    ShieldCert.certFingerprint(serverCert),
                )
                onPinPrompt(session)
            } catch (e: Exception) {
                runCatching { sock?.close() }
                if (!cancelled.get()) onError(e.message ?: "Could not connect to Shield")
            }
        }, "shield-pair").apply { isDaemon = true }.start()

        return {
            cancelled.set(true)
            runCatching { activeSocket.get()?.close() }
        }
    }

    fun savePairedDevice(ip: String, fingerprint: String, deviceType: String = TvStore.TYPE_SHIELD) {
        prefs.edit()
            .putString(AppPrefs.KEY_TV_IP, ip)
            .putString(AppPrefs.KEY_CLIENT_KEY, fingerprint)
            .putString(AppPrefs.KEY_DEVICE_TYPE, deviceType)
            .apply()
    }

    // ── Remote control session (port 6466) ────────────────────────────────────

    var onStatusChanged: ((Status) -> Unit)?
        get() = sharedStatusChanged
        set(value) { sharedStatusChanged = value }
    var onVolumeChanged: ((VolumeInfo) -> Unit)?
        get() = sharedVolumeChanged
        set(value) { sharedVolumeChanged = value }
    var onImeFocusChanged: ((hasField: Boolean) -> Unit)?
        get() = sharedImeFocusChanged
        set(value) { sharedImeFocusChanged = value }
    var onImeShowRequested: ((imeKey: String, value: String) -> Unit)?
        get() = sharedImeShowRequested
        set(value) { sharedImeShowRequested = value }
    var onVoiceBeginRemotely: ((sessionId: Int, packageName: String) -> Unit)?
        get() = sharedVoiceBeginRemotely
        set(value) { sharedVoiceBeginRemotely = value }
    var onVoiceEndedRemotely: ((sessionId: Int) -> Unit)?
        get() = sharedVoiceEndedRemotely
        set(value) { sharedVoiceEndedRemotely = value }

    fun hasActiveImeField(): Boolean = imeFieldActive

    /**
     * True when Shield/Android TV is actively echoing `RemoteTextFieldStatus` on port 6466 so
     * [applyTextEdit] can apply atomic `[start, end) -> value` `RemoteImeBatchEdit` updates
     * directly against the TV's real text buffer with zero debounce or `KEYCODE_DEL` loops.
     */
    fun hasAuthoritativeImeState(): Boolean = hasServerImeValue && imeFieldActive

    /** Stable token identifying the active IME text field instance on Shield/Android TV. */
    fun currentImeSessionKey(): String = "$imeOpenSeq:$imeCounter"

    /** Returns the current text reported by the focused Shield/Android TV IME field, or empty. */
    fun currentImeText(): String = if (imeFieldActive) imeValue else ""

    fun watchConnection(keepSocketOnStop: Boolean = false, onStatus: (Status) -> Unit): () -> Unit {
        val targetIp = deviceIp
        onStatusChanged = onStatus
        if (DevDiagnostics.isShield6466Blocked(prefs)) {
            DevDiagnostics.log("Shield6466", "watchConnection blocked by dev override (ip=$targetIp)")
            onStatus(Status.Disconnected)
            return { if (onStatusChanged === onStatus) onStatusChanged = null }
        }
        synchronized(sessionLock) {
            val reuseLive = watching &&
                sessionActive &&
                targetIp.isNotBlank() &&
                connectedIp == targetIp &&
                (remoteSocket == null || remoteSocket?.isClosed == false)
            if (reuseLive) {
                if (inBackoffSleep) {
                    sessionThread?.interrupt()
                }
                val gen = readerGeneration
                val status = when {
                    !handshakeReady -> Status.Connecting
                    !hasReceivedStart || currentStarted -> Status.Connected
                    else -> Status.Sleeping
                }
                onStatus(status)
                return {
                    if (onStatusChanged === onStatus) onStatusChanged = null
                    if (!keepSocketOnStop) {
                        synchronized(sessionLock) {
                            if (readerGeneration == gen) {
                                watching = false
                                sessionActive = false
                                readerGeneration++
                                sessionThread?.interrupt()
                                closeSocketLocked()
                            }
                        }
                    }
                }
            }
            closeSocketLocked()
            watching = true
            sessionActive = true
            connectedIp = targetIp
            val gen = ++readerGeneration
            onStatus(Status.Connecting)
            val t = Thread({ runSessionLoop(gen, targetIp) }, "shield-session-$gen").apply {
                isDaemon = true
            }
            sessionThread = t
            t.start()
            return {
                if (onStatusChanged === onStatus) onStatusChanged = null
                if (!keepSocketOnStop) {
                    synchronized(sessionLock) {
                        if (readerGeneration == gen) {
                            watching = false
                            sessionActive = false
                            readerGeneration++
                            sessionThread?.interrupt()
                            closeSocketLocked()
                        }
                    }
                }
            }
        }
    }

    fun disconnect() {
        disconnectShared()
    }

    fun resumeConnection(forceStart: Boolean = false) {
        val targetIp = deviceIp
        if (targetIp.isBlank()) return
        if (DevDiagnostics.isShield6466Blocked(prefs)) {
            DevDiagnostics.log("Shield6466", "resumeConnection blocked by dev override (ip=$targetIp)")
            return
        }
        synchronized(sessionLock) {
            if (!watching) {
                if (!forceStart) return
                watching = true
            }
            // Do not kill an already-running connection/handshake attempt for the same target IP,
            // but immediately wake the session thread if it is sleeping in reconnect backoff.
            val alreadyLiveOrConnecting = sessionActive &&
                connectedIp == targetIp &&
                (!handshakeReady || (remoteSocket != null && remoteSocket?.isClosed == false))
            if (alreadyLiveOrConnecting) {
                if (inBackoffSleep) {
                    sessionThread?.interrupt()
                }
                return
            }
            closeSocketLocked()
            sessionActive = true
            connectedIp = targetIp
            val gen = ++readerGeneration
            val t = Thread({ runSessionLoop(gen, targetIp) }, "shield-session-$gen").apply {
                isDaemon = true
            }
            sessionThread = t
            t.start()
        }
    }

    private fun runSessionLoop(gen: Int, targetIp: String) {
        var backoffMs = 1000L
        try {
            while (true) {
                synchronized(sessionLock) {
                    if (!watching || readerGeneration != gen) return
                }
                if (targetIp.isBlank()) {
                    onStatusChanged?.invoke(Status.Disconnected)
                    return
                }

                var sock: SSLSocket? = null
                try {
                    val identity = ShieldCert.getOrCreate(prefs)
                    val expectedFp = expectedFingerprintFor(targetIp)
                    val serverCertRef = AtomicReference<X509Certificate?>(null)
                    val ctx = ShieldCert.sslContext(identity) { serverCertRef.set(it) }
                    val raw = openBoundSocket(targetIp, REMOTE_PORT, timeoutMs = 4_000)
                    val ssl = try {
                        ctx.socketFactory.createSocket(raw, targetIp, REMOTE_PORT, true) as SSLSocket
                    } catch (e: Exception) {
                        runCatching { raw.close() }
                        throw e
                    }
                    sock = ssl
                    synchronized(sessionLock) {
                        if (!watching || readerGeneration != gen) {
                            AppExecutors.io { runCatching { ssl.close() } }
                            return
                        }
                        connectingSocket = ssl
                    }
                    ssl.tcpNoDelay = true
                    ssl.keepAlive = true
                    ssl.soTimeout = 10_000
                    ssl.useClientMode = true
                    ssl.startHandshake()
                    verifyPeerCertificate(ssl, serverCertRef.get(), expectedFp)
                    // Android TV sends keepalive pings every ~5–10 s; 45 s timeout detects half-open drops
                    ssl.soTimeout = 45_000
                    synchronized(sessionLock) {
                        if (connectingSocket === ssl) connectingSocket = null
                        if (!watching || readerGeneration != gen) {
                            AppExecutors.io { runCatching { sock.close() } }
                            return
                        }
                        remoteSocket = sock
                        remoteOut = sock.outputStream
                        connectedIp = targetIp
                        handshakeReady = false
                        // Preserve any existing un-signaled latch so callers awaiting ensureReady()
                        // wake up immediately when SetActive arrives instead of timing out!
                        if (readyLatch.count == 0L) {
                            readyLatch = CountDownLatch(1)
                        }
                    }

                    backoffMs = 1000L
                    val inp = sock.inputStream
                    while (true) {
                        val frame = ShieldProto.readFrame(inp)
                        handleIncoming(frame, targetIp)
                    }
                } catch (_: Exception) {
                    val toCloseSock = sock
                    if (toCloseSock != null && remoteSocket !== toCloseSock) {
                        AppExecutors.io { runCatching { toCloseSock.close() } }
                    }
                    synchronized(sessionLock) {
                        if (connectingSocket === sock) connectingSocket = null
                        if (remoteSocket === sock) closeSocketLocked()
                        if (!watching || readerGeneration != gen) {
                            readyLatch.countDown()
                            return
                        }
                        // If no UI listener is attached (headless widget or user switched away),
                        // stop reconnecting in the background to protect battery life.
                        if (onStatusChanged == null) {
                            watching = false
                            readyLatch.countDown()
                            return
                        }
                    }
                    onStatusChanged?.invoke(Status.Disconnected)
                    inBackoffSleep = true
                    val wokenForImmediateReconnect = try {
                        Thread.sleep(backoffMs)
                        false
                    } catch (_: InterruptedException) {
                        // Clear interrupt flag and check whether we were woken for an immediate
                        // reconnect vs stopped/superseded.
                        val keepGoing = synchronized(sessionLock) { watching && readerGeneration == gen }
                        if (!keepGoing) return
                        true
                    } finally {
                        inBackoffSleep = false
                    }
                    backoffMs = if (wokenForImmediateReconnect) 1000L else (backoffMs * 2).coerceAtMost(30_000L)
                }
            }
        } finally {
            synchronized(sessionLock) {
                if (readerGeneration == gen) {
                    sessionActive = false
                    sessionThread = null
                    inBackoffSleep = false
                }
            }
        }
    }

    /**
     * Features requested on Android TV Remote Protocol v2 (port 6466) for live sessions.
     * Always includes `FEATURE_IME`: unlike Shield's port-8987 `BeyonderIME` (which permanently
     * overwrites `default_input_method` until reboot), port-6466 `AtvRemote` (`ImeBridgeService`)
     * preserves Gboard (`LatinIME`) and restores it cleanly on disconnect.
     */
    internal fun requestedFeaturesForTarget(): Int =
        if (DevDiagnostics.isShield6466ImeDisabled(prefs)) {
            ShieldProto.FEATURES_NO_IME
        } else {
            ShieldProto.FEATURES_ALL
        }

    private fun handleIncoming(frame: ByteArray, targetIp: String) {
        when (val msg = ShieldProto.parseRemote(frame)) {
            is ShieldProto.IncomingRemote.Configure -> {
                val requested = requestedFeaturesForTarget()
                negotiatedFeatures = if (msg.features != 0) {
                    msg.features and requested
                } else {
                    requested
                }
                val hasIme = (negotiatedFeatures and ShieldProto.FEATURE_IME) != 0
                android.util.Log.d(
                    "TVPowerIme",
                    "6466 Configure server=${msg.features} requested=$requested negotiated=$negotiatedFeatures",
                )
                DevDiagnostics.log(
                    "Shield6466",
                    "Configure ip=$targetIp srv=0x${msg.features.toString(16)} req=0x${requested.toString(16)} " +
                        "neg=0x${negotiatedFeatures.toString(16)} IME=${if (hasIme) "ON" else "OFF"} " +
                        "atv=$isGenericAndroidTv paired8987=${shieldService.isPaired(targetIp)}",
                )
                val appVersion = runCatching {
                    appContext.packageManager.getPackageInfo(appContext.packageName, 0).versionName ?: "1.0"
                }.getOrDefault("1.0")
                writeFrameRaw(
                    ShieldProto.remoteConfigure(
                        model = Build.MODEL ?: "Android",
                        vendor = Build.MANUFACTURER ?: "Android",
                        packageName = appContext.packageName,
                        appVersion = appVersion,
                        features = negotiatedFeatures,
                    )
                )
            }
            is ShieldProto.IncomingRemote.SetActive -> {
                writeFrameRaw(ShieldProto.remoteSetActive(negotiatedFeatures))
                handshakeReady = true
                handshakeReadyAtMs = System.currentTimeMillis()
                readyLatch.countDown()
                DevDiagnostics.log("Shield6466", "SetActive ready ip=$targetIp neg=0x${negotiatedFeatures.toString(16)}")
                onStatusChanged?.invoke(
                    if (!hasReceivedStart || currentStarted) Status.Connected else Status.Sleeping
                )
            }
            is ShieldProto.IncomingRemote.PingRequest -> {
                writeFrameRaw(ShieldProto.remotePingResponse(msg.val1))
            }
            is ShieldProto.IncomingRemote.Start -> {
                hasReceivedStart = true
                currentStarted = msg.started
                if (handshakeReady) {
                    onStatusChanged?.invoke(if (msg.started) Status.Connected else Status.Sleeping)
                }
            }
            is ShieldProto.IncomingRemote.VolumeLevel -> {
                val pct = if (msg.max > 0) {
                    ((msg.level.toFloat() / msg.max.toFloat()) * 100f).toInt().coerceIn(0, 100)
                } else {
                    null
                }
                onVolumeChanged?.invoke(VolumeInfo(pct, msg.muted))
            }
            is ShieldProto.IncomingRemote.ImeKeyInject -> {
                val appChanged = msg.currentApp.isNotEmpty() && msg.currentApp != currentApp
                if (msg.currentApp.isNotEmpty()) currentApp = msg.currentApp
                msg.imeCounter?.let { c ->
                    imeCounter = c
                    hasImeCounter = c != 0
                }
                val wasActive = imeFieldActive
                val prevField = imeFieldCounter
                if (msg.hasStatus) {
                    val fc = msg.fieldCounter ?: 0
                    imeFieldCounter = fc
                    hasImeFieldCounter = true
                    imeFieldActive = true
                    imeValue = msg.value
                    imeStart = msg.start
                    imeEnd = msg.end
                    hasServerImeValue = true
                    val isOwnEditEcho = System.currentTimeMillis() - lastTextSendAtMs <= 800L
                    val freshField = !wasActive || (!isOwnEditEcho && imeFieldCounter != prevField)
                    if (freshField) imeOpenSeq++
                    signalImeStateChanged()
                    android.util.Log.d(
                        "TVPowerIme",
                        "6466 ImeKeyInject(status) c=$imeCounter fc=$imeFieldCounter len=${msg.value.length} fresh=$freshField",
                    )
                    onImeFocusChanged?.invoke(true)
                    if (freshField && !isOwnEditEcho) {
                        onImeShowRequested?.invoke(currentImeSessionKey(), imeValue)
                    }
                } else if (appChanged) {
                    // Android TV sends bare ImeKeyInject(app_info) pings on keypresses in the same
                    // app; only reset field focus when switching to a different app.
                    imeFieldCounter = 0
                    hasImeFieldCounter = false
                    imeFieldActive = false
                    imeValue = ""
                    imeStart = 0
                    imeEnd = 0
                    hasServerImeValue = false
                    signalImeStateChanged()
                    onImeFocusChanged?.invoke(hasActiveImeField())
                }
            }
            is ShieldProto.IncomingRemote.ImeBatchEdit -> {
                // Match androidtvremote2 PR #51: never overwrite known counters from incoming
                // ImeBatchEdit frames (which caused Shield/Android TV to reject subsequent edits).
                if (!hasImeCounter && msg.imeCounter != null) {
                    imeCounter = msg.imeCounter
                    hasImeCounter = msg.imeCounter != 0
                }
                if (!hasImeFieldCounter && msg.fieldCounter != null) {
                    imeFieldCounter = msg.fieldCounter
                    hasImeFieldCounter = msg.fieldCounter != 0
                }
            }
            is ShieldProto.IncomingRemote.ImeState -> {
                val wasActive = imeFieldActive
                val prevField = imeFieldCounter
                msg.imeCounter?.let { c ->
                    imeCounter = c
                    if (c != 0) hasImeCounter = true
                }
                imeFieldCounter = msg.fieldCounter
                hasImeFieldCounter = true
                imeFieldActive = true
                imeValue = msg.value
                imeStart = msg.start
                imeEnd = msg.end
                hasServerImeValue = true
                val isOwnEditEcho = System.currentTimeMillis() - lastTextSendAtMs <= 800L
                val freshRequest = !wasActive || (!isOwnEditEcho && imeFieldCounter != prevField)
                if (freshRequest) imeOpenSeq++
                signalImeStateChanged()
                android.util.Log.d(
                    "TVPowerIme",
                    "6466 ImeShowRequest c=$imeCounter fc=$imeFieldCounter len=${msg.value.length} s=$imeStart e=$imeEnd fresh=$freshRequest",
                )
                DevDiagnostics.log(
                    "Shield6466",
                    "ImeShowRequest c=$imeCounter fc=$imeFieldCounter len=${msg.value.length} fresh=$freshRequest",
                )
                onImeFocusChanged?.invoke(true)
                if (freshRequest && !isOwnEditEcho) {
                    onImeShowRequested?.invoke(currentImeSessionKey(), imeValue)
                }
            }
            is ShieldProto.IncomingRemote.VoiceBegin -> {
                android.util.Log.d(
                    "TVPowerVoice",
                    "6466 IN VoiceBegin sid=${msg.sessionId} pkg='${msg.packageName}'",
                )
                voiceSessionId = msg.sessionId
                val waitingLatch = voiceLatch
                if (waitingLatch != null) {
                    waitingLatch.countDown()
                } else {
                    onVoiceBeginRemotely?.invoke(msg.sessionId, msg.packageName)
                }
            }
            is ShieldProto.IncomingRemote.VoiceEnd -> {
                android.util.Log.d("TVPowerVoice", "6466 IN VoiceEnd sid=${msg.sessionId}")
                if (voiceSessionId == msg.sessionId) voiceSessionId = null
                onVoiceEndedRemotely?.invoke(msg.sessionId)
            }
            is ShieldProto.IncomingRemote.Error -> {
                android.util.Log.d("TVPowerIme", "6466 RemoteError value=${msg.value}")
            }
            is ShieldProto.IncomingRemote.Other -> {
                val fields = ShieldProto.parseFields(frame).joinToString(",") { "${it.number}:${it.wireType}" }
                if (fields.isNotEmpty()) {
                    android.util.Log.d("TVPowerIme", "6466 Other fields=[$fields]")
                }
            }
        }
    }

    private fun signalImeStateChanged() {
        imeStateLock.lock()
        try {
            imeStateSeq++
            imeStateChanged.signalAll()
        } finally {
            imeStateLock.unlock()
        }
    }

    private fun writeFrameRaw(payload: ByteArray) {
        val out = remoteOut ?: throw IllegalStateException("Not connected")
        synchronized(writeLock) {
            ShieldProto.writeFrame(out, payload)
        }
    }

    private fun closeSocketLocked() {
        val toClose = remoteSocket
        val toCloseConnecting = connectingSocket
        remoteSocket = null
        connectingSocket = null
        remoteOut = null
        connectedIp = ""
        handshakeReady = false
        currentStarted = false
        hasReceivedStart = false
        readyLatch.countDown()
        readyLatch = CountDownLatch(1)
        negotiatedFeatures = ShieldProto.FEATURES_ALL
        imeCounter = 0
        imeFieldCounter = 0
        hasImeCounter = false
        hasImeFieldCounter = false
        imeFieldActive = false
        imeValue = ""
        imeStart = 0
        imeEnd = 0
        hasServerImeValue = false
        lastBatchEditSentAtMs = 0L
        currentApp = ""
        voiceSessionId = null
        voiceLatch?.countDown()
        voiceLatch = null
        heldKeys.clear()
        heldKeyTransport.entries.removeIf { it.value == 6466 }
        heldWireKeyCodes.clear()
        held6466CenterDownAtMs = 0L
        lastEndLongAtMs = 0L
        if (toClose != null || toCloseConnecting != null) {
            AppExecutors.io {
                if (toClose != null) runCatching { toClose.close() }
                if (toCloseConnecting != null && toCloseConnecting !== toClose) {
                    runCatching { toCloseConnecting.close() }
                }
            }
        }
    }

    /**
     * Standalone key send to a specific Android TV / NVIDIA Shield IP without disturbing active
     * device prefs. Uses port 6466 (with `FEATURES_NO_IME` on one-shot connections) so widgets
     * never touch Shield's port-8987 `beyonder-remote` input bridge or hijack Gboard.
     */
    fun sendKeyToTarget(
        targetIp: String,
        keyCode: Int,
        timeoutMs: Int = 4_500,
        mac: String = "",
        isPower: Boolean = false,
    ): Boolean {
        if (targetIp.isBlank() || !LanHostValidator.isPrivateLanHost(targetIp)) return false
        val wireKey = if (connectedIp == targetIp && handshakeReady) {
            ShieldProto.translateKeyCodeForForegroundApp(keyCode, currentApp, imeFieldActive)
        } else {
            keyCode
        }
        return sendPayloadToTarget(
            targetIp = targetIp,
            payload = ShieldProto.remoteKeyInject(wireKey, ShieldProto.DIR_SHORT),
            timeoutMs = if (isPower) timeoutMs.coerceAtLeast(6_000) else timeoutMs,
            mac = mac,
            isPower = isPower,
        )
    }

    /**
     * Opens Settings on a specific Shield / Android TV target. NVIDIA Shield ignores raw
     * `KEYCODE_SETTINGS` over port 6466, so launch the Settings package over port 8987 first.
     */
    fun openSettingsOnTarget(target: TvStore.Tv): Boolean {
        if (target.ip.isBlank() || !LanHostValidator.isPrivateLanHost(target.ip)) return false
        if (TvStore.isShield(target) && shieldService.isPaired(target.ip)) {
            if (shieldService.launchApp(target.ip, "com.android.tv.settings") == true) return true
            if (shieldService.launchApp(target.ip, "com.android.settings") == true) return true
        }
        return sendKeyToTarget(target.ip, ShieldProto.KEYCODE_SETTINGS, mac = target.mac)
    }

    private fun sendPayloadToTarget(
        targetIp: String,
        payload: ByteArray,
        timeoutMs: Int = 4_500,
        mac: String = "",
        isPower: Boolean = false,
    ): Boolean {
        if (targetIp.isBlank() || !LanHostValidator.isPrivateLanHost(targetIp)) return false
        if (DevDiagnostics.isShield6466Blocked(prefs)) {
            DevDiagnostics.log("Shield6466", "sendPayloadToTarget blocked by dev override (ip=$targetIp)")
            return false
        }

        // Fast path: reuse warm shared session if it is already connected to this exact Shield IP
        val warmSock = remoteSocket
        if (connectedIp == targetIp && handshakeReady && remoteOut != null && warmSock != null && !warmSock.isClosed) {
            val sentWarm = runCatching {
                writeFrameRaw(payload)
                true
            }.getOrElse {
                synchronized(sessionLock) {
                    if (remoteSocket === warmSock) closeSocketLocked()
                }
                false
            }
            if (sentWarm) return true
        }

        val overallDeadline = System.currentTimeMillis() + timeoutMs
        var wolSent = false
        if (isPower && mac.isNotBlank()) {
            runCatching { WakeOnLan.send(appContext, targetIp, mac) }
            wolSent = true
        }

        val identity = runCatching { ShieldCert.getOrCreate(prefs) }.getOrNull() ?: return false
        val expectedFp = expectedFingerprintFor(targetIp)
        val serverCertRef = AtomicReference<X509Certificate?>(null)
        val ctx = runCatching { ShieldCert.sslContext(identity) { serverCertRef.set(it) } }.getOrNull() ?: return false
        val appVersion = runCatching {
            appContext.packageManager.getPackageInfo(appContext.packageName, 0).versionName ?: "1.0"
        }.getOrDefault("1.0")

        repeat(2) { attempt ->
            val remaining = (overallDeadline - System.currentTimeMillis()).toInt()
            if (remaining < 600) return false
            val attemptDeadline = System.currentTimeMillis() + remaining.coerceAtMost(3_200)
            var sock: SSLSocket? = null
            try {
                serverCertRef.set(null)
                val connectTimeout = (attemptDeadline - System.currentTimeMillis()).toInt().coerceIn(500, 2_200)
                val raw = openBoundSocket(targetIp, REMOTE_PORT, timeoutMs = connectTimeout)
                val hsTimeout = (attemptDeadline - System.currentTimeMillis()).toInt().coerceIn(500, 2_500)
                val ssl = try {
                    ctx.socketFactory.createSocket(raw, targetIp, REMOTE_PORT, true) as SSLSocket
                } catch (e: Exception) {
                    runCatching { raw.close() }
                    throw e
                }
                sock = ssl
                ssl.tcpNoDelay = true
                ssl.soTimeout = hsTimeout
                ssl.useClientMode = true
                ssl.startHandshake()
                verifyPeerCertificate(ssl, serverCertRef.get(), expectedFp)
                val inp = sock.inputStream
                val out = sock.outputStream
                var features = ShieldProto.FEATURES_NO_IME
                while (System.currentTimeMillis() < attemptDeadline) {
                    val readRem = (attemptDeadline - System.currentTimeMillis()).toInt()
                    if (readRem < 250) break
                    sock.soTimeout = readRem.coerceAtMost(2_000)
                    val frame = ShieldProto.readFrame(inp)
                    when (val msg = ShieldProto.parseRemote(frame)) {
                        is ShieldProto.IncomingRemote.Configure -> {
                            // One-shot key/power/app-link calls never send IME text; never
                            // request FEATURE_IME here so widgets never hijack the TV keyboard.
                            features = if (msg.features != 0) msg.features and ShieldProto.FEATURES_NO_IME else ShieldProto.FEATURES_NO_IME
                            ShieldProto.writeFrame(
                                out,
                                ShieldProto.remoteConfigure(
                                    model = Build.MODEL ?: "Android",
                                    vendor = Build.MANUFACTURER ?: "Android",
                                    packageName = appContext.packageName,
                                    appVersion = appVersion,
                                    features = features,
                                )
                            )
                        }
                        is ShieldProto.IncomingRemote.SetActive -> {
                            ShieldProto.writeFrame(out, ShieldProto.remoteSetActive(features))
                            ShieldProto.writeFrame(out, payload)
                            out.flush()
                            // Give a just-woken Shield service a brief moment to read the frame
                            // before sending TCP FIN so the wake/key/launch is never dropped.
                            runCatching { Thread.sleep(150L) }
                            return true
                        }
                        is ShieldProto.IncomingRemote.PingRequest -> {
                            ShieldProto.writeFrame(out, ShieldProto.remotePingResponse(msg.val1))
                        }
                        else -> {}
                    }
                }
            } catch (_: Exception) {
                // Retry once below if time remains (sleeping Shield often wakes on attempt 1)
            } finally {
                runCatching { sock?.close() }
            }

            if (attempt == 0) {
                if (!wolSent && mac.isNotBlank()) {
                    runCatching { WakeOnLan.send(appContext, targetIp, mac) }
                    wolSent = true
                }
                if (overallDeadline - System.currentTimeMillis() > 800L) {
                    runCatching { Thread.sleep(250L) }
                }
            }
        }
        return false
    }

    internal fun ensureReady(timeoutMs: Long = 3_000L): Boolean {
        if (handshakeReady && remoteOut != null && connectedIp == deviceIp && remoteSocket?.isClosed == false) {
            return true
        }
        resumeConnection(forceStart = true)
        val latch = readyLatch
        latch.await(timeoutMs, TimeUnit.MILLISECONDS)
        return handshakeReady && remoteOut != null && connectedIp == deviceIp
    }

    private fun sendPayload(payload: ByteArray): CommandResult {
        if (deviceIp.isBlank()) return CommandResult.Error("No $deviceLabel configured")
        repeat(2) { attempt ->
            try {
                if (!ensureReady()) {
                    return CommandResult.Error("$deviceLabel unreachable — make sure it is on the same network")
                }
                writeFrameRaw(payload)
                return CommandResult.Success
            } catch (e: Exception) {
                synchronized(sessionLock) { closeSocketLocked() }
                if (attempt == 1) return CommandResult.Error(e.message ?: "Command failed")
            }
        }
        return CommandResult.Error("Command failed")
    }

    fun sendKey(keyCode: Int, direction: Int = ShieldProto.DIR_SHORT): CommandResult {
        // Route remote keys over port 6466 (AtvRemote virtual-remote) rather than port 8987
        // (beyonder-remote): injecting keys via beyonder-remote causes Shield's
        // InputMethodManagerService to switch default_input_method to BeyonderIME ("Use the
        // keyboard on your mobile device") and never restore Gboard on disconnect.
        // When Kodi is in the foreground, translate DPAD_CENTER -> ENTER and BACK -> DEL so
        // Kodi's built-in `virtual-remote_23b.xml` gamepad map does not hijack OK/Back into
        // Pause/Stop.
        if (direction != ShieldProto.DIR_END_LONG && !handshakeReady) {
            ensureReady()
        }
        var wireKeyCode = ShieldProto.translateKeyCodeForForegroundApp(keyCode, currentApp, imeFieldActive)
        when (direction) {
            ShieldProto.DIR_START_LONG -> {
                heldKeyTransport[keyCode] = 6466
                heldWireKeyCodes[keyCode] = wireKeyCode
                heldKeys.add(wireKeyCode)
                if (keyCode == ShieldProto.KEYCODE_DPAD_CENTER) {
                    held6466CenterDownAtMs = System.currentTimeMillis()
                }
            }
            ShieldProto.DIR_END_LONG -> {
                heldKeyTransport.remove(keyCode)
                wireKeyCode = heldWireKeyCodes.remove(keyCode) ?: wireKeyCode
                heldKeys.remove(wireKeyCode)
                val wasSustainedCenterHold = keyCode == ShieldProto.KEYCODE_DPAD_CENTER &&
                    held6466CenterDownAtMs > 0L &&
                    (System.currentTimeMillis() - held6466CenterDownAtMs) >= 300L
                if (keyCode == ShieldProto.KEYCODE_DPAD_CENTER) {
                    held6466CenterDownAtMs = 0L
                }
                // If the session already dropped while held, Android TV has already released pressed
                // keys on socket teardown; avoid blocking/reconnecting or toasting on finger lift.
                if (!handshakeReady || remoteOut == null) {
                    return CommandResult.Success
                }
                val result = sendPayload(ShieldProto.remoteKeyInject(wireKeyCode, direction))
                if (result is CommandResult.Success) {
                    lastEndLongAtMs = System.currentTimeMillis()
                }
                if (wasSustainedCenterHold) {
                    // Android TV's remote service (port 6466) can leave Kodi's context menu
                    // unresponsive to KEYCODE_BACK after a long DPAD_CENTER hold; recycling the
                    // session flushes server-side key state cleanly before subsequent Back presses.
                    synchronized(sessionLock) {
                        closeSocketLocked()
                    }
                    resumeConnection()
                }
                return result
            }
            ShieldProto.DIR_SHORT -> {
                val hasOtherHeld = synchronized(heldKeys) { heldKeys.any { it != wireKeyCode } } ||
                    heldKeyTransport.keys.any { it != keyCode }
                if (hasOtherHeld) {
                    releaseAllHeldKeys()
                }
            }
        }
        val elapsedSinceEnd = System.currentTimeMillis() - lastEndLongAtMs
        if (lastEndLongAtMs > 0L && elapsedSinceEnd in 0 until 35L) {
            runCatching { Thread.sleep(35L - elapsedSinceEnd) }
        }
        return sendPayload(ShieldProto.remoteKeyInject(wireKeyCode, direction))
    }

    fun releaseAllHeldKeys() {
        val had8987 = heldKeyTransport.entries.any { it.value == 8987 }
        heldKeyTransport.clear()
        heldWireKeyCodes.clear()
        if (had8987) {
            shieldService.releaseAllHeldKeys()
            lastEndLongAtMs = System.currentTimeMillis()
        }
        val pending = synchronized(heldKeys) {
            heldKeys.toList().also { heldKeys.clear() }
        }
        if (pending.isEmpty() || !handshakeReady || remoteOut == null) return
        pending.forEach { code ->
            runCatching { writeFrameRaw(ShieldProto.remoteKeyInject(code, ShieldProto.DIR_END_LONG)) }
        }
        lastEndLongAtMs = System.currentTimeMillis()
    }

    fun pressUp() = sendKey(ShieldProto.KEYCODE_DPAD_UP)
    fun pressDown() = sendKey(ShieldProto.KEYCODE_DPAD_DOWN)
    fun pressLeft() = sendKey(ShieldProto.KEYCODE_DPAD_LEFT)
    fun pressRight() = sendKey(ShieldProto.KEYCODE_DPAD_RIGHT)
    fun pressOk() = sendKey(ShieldProto.KEYCODE_DPAD_CENTER)
    fun pressHome() = sendKey(ShieldProto.KEYCODE_HOME)
    fun pressBack() = sendKey(ShieldProto.KEYCODE_BACK)
    fun pressInput() = sendKey(ShieldProto.KEYCODE_TV_INPUT)
    fun pressSettings(): CommandResult {
        val ip = deviceIp
        if (useShieldCompanion) {
            if (shieldService.launchApp(ip, "com.android.tv.settings") == true) {
                return CommandResult.Success
            }
            if (shieldService.launchApp(ip, "com.android.settings") == true) {
                return CommandResult.Success
            }
        }
        return sendKey(ShieldProto.KEYCODE_SETTINGS)
    }

    fun pressMenu(): CommandResult = sendKey(ShieldProto.KEYCODE_MENU)

    fun pressPower() = sendKey(ShieldProto.KEYCODE_POWER)
    fun volumeUp() = sendKey(ShieldProto.KEYCODE_VOLUME_UP)
    fun volumeDown() = sendKey(ShieldProto.KEYCODE_VOLUME_DOWN)
    fun muteToggle() = sendKey(ShieldProto.KEYCODE_VOLUME_MUTE)
    fun channelUp() = sendKey(ShieldProto.KEYCODE_CHANNEL_UP)
    fun channelDown() = sendKey(ShieldProto.KEYCODE_CHANNEL_DOWN)

    /**
     * Queries only the applications actually installed on the NVIDIA Shield via the paired
     * companion service (port 8987), including native local LAN icon URLs served directly by the
     * Shield (zero external Play Store or internet calls).
     */
    fun listApps(): List<DeviceApp> {
        if (isGenericAndroidTv) return listAndroidTvApps()
        val ip = deviceIp
        if (ip.isBlank()) return emptyList()
        val installed = shieldService.fetchInstalledApps(ip) ?: return emptyList()
        ShieldAdbClient.seedAppColors(prefs, installed)
        return installed.sortedBy { it.title.lowercase() }
    }

    /**
     * Returns curated popular Android TV / Google TV apps launchable natively over
     * Android TV Remote Protocol v2 (`RemoteAppLinkLaunchRequest`).
     */
    fun listAndroidTvApps(): List<DeviceApp> {
        val base = ShieldAdbClient.ANDROID_TV_APPLINK_APPS
        ShieldAdbClient.seedAppColors(prefs, base)
        return base
    }

    fun launchApp(appId: String): CommandResult {
        if (appId.contains("://")) {
            return sendPayload(ShieldProto.remoteAppLinkLaunch(appId))
        }
        val ip = deviceIp
        if (ip.isBlank()) return CommandResult.Error("No $deviceLabel configured")
        if (isGenericAndroidTv) {
            val schemeLink = ShieldAdbClient.PACKAGE_TO_APPLINK[appId]
                ?: return CommandResult.Error("App link not supported — add a URL/scheme in Settings")
            return sendPayload(ShieldProto.remoteAppLinkLaunch(schemeLink))
        }
        if (!shieldService.isPaired(ip)) {
            return CommandResult.NeedsPairing
        }
        return when (shieldService.launchApp(ip, appId)) {
            true -> CommandResult.Success
            false -> {
                val schemeLink = ShieldAdbClient.PACKAGE_TO_APPLINK[appId]
                if (schemeLink != null) sendPayload(ShieldProto.remoteAppLinkLaunch(schemeLink))
                else CommandResult.Error("App could not be opened on Shield")
            }
            null -> {
                val schemeLink = ShieldAdbClient.PACKAGE_TO_APPLINK[appId]
                if (schemeLink != null) sendPayload(ShieldProto.remoteAppLinkLaunch(schemeLink))
                else CommandResult.Error("Shield unreachable — check network connection")
            }
        }
    }

    /** Launches an app on a specific pinned Android TV / NVIDIA Shield without disturbing active prefs. */
    fun launchAppOnTarget(target: TvStore.Tv, appId: String): CommandResult {
        val ip = target.ip
        if (ip.isBlank()) return CommandResult.Error("No ${target.name} IP configured")
        if (appId.contains("://")) {
            val ok = sendPayloadToTarget(ip, ShieldProto.remoteAppLinkLaunch(appId), mac = target.mac)
            return if (ok) CommandResult.Success else CommandResult.Error("Could not reach ${target.name}")
        }
        if (TvStore.isAndroidTv(target)) {
            val schemeLink = ShieldAdbClient.PACKAGE_TO_APPLINK[appId]
                ?: return CommandResult.Error("App link not supported — add a URL/scheme in Settings")
            val ok = sendPayloadToTarget(ip, ShieldProto.remoteAppLinkLaunch(schemeLink), mac = target.mac)
            return if (ok) CommandResult.Success else CommandResult.Error("Could not reach ${target.name}")
        }
        if (shieldService.isPaired(ip)) {
            if (shieldService.launchApp(ip, appId) == true) return CommandResult.Success
        }
        val schemeLink = ShieldAdbClient.PACKAGE_TO_APPLINK[appId]
        if (schemeLink != null) {
            val ok = sendPayloadToTarget(ip, ShieldProto.remoteAppLinkLaunch(schemeLink), mac = target.mac)
            return if (ok) CommandResult.Success else CommandResult.Error("Could not reach ${target.name}")
        }
        return if (!shieldService.isPaired(ip)) CommandResult.NeedsPairing
        else CommandResult.Error("Could not reach ${target.name}")
    }

    /**
     * Triggers Search on the Shield and waits for [ShieldProto.IncomingRemote.VoiceBegin] with a
     * voice session ID. If the Shield opens voice input, acknowledges the session so 8 kHz 16-bit
     * mono PCM audio can be streamed via [sendVoiceChunk]; returns null if the current screen
     * handled the key without opening voice streaming.
     */
    fun startVoiceSession(
        timeoutMs: Long = 2_500L,
        keyCode: Int = ShieldProto.KEYCODE_SEARCH,
    ): Int? {
        if (deviceIp.isBlank() || !ensureReady()) return null
        if ((negotiatedFeatures and ShieldProto.FEATURE_VOICE) == 0) {
            sendKey(keyCode)
            return null
        }
        // On a brand-new connection, Shield's InputReader takes ~50–120 ms after SetActive to
        // register the `virtual-remote` input device before KEYCODE_SEARCH routes to Katniss.
        val sinceReady = System.currentTimeMillis() - handshakeReadyAtMs
        if (sinceReady in 0L until 180L) {
            runCatching { Thread.sleep(180L - sinceReady) }
        }
        val latch = CountDownLatch(1)
        voiceSessionId = null
        voiceLatch = latch
        return try {
            writeFrameRaw(ShieldProto.remoteKeyInject(keyCode))
            if (!latch.await(timeoutMs, TimeUnit.MILLISECONDS)) return null
            val sid = voiceSessionId ?: return null
            writeFrameRaw(ShieldProto.remoteVoiceBegin(sid))
            sid
        } catch (_: Exception) {
            null
        } finally {
            if (voiceLatch === latch) voiceLatch = null
        }
    }

    /** Acknowledges an unsolicited [ShieldProto.IncomingRemote.VoiceBegin] initiated on the TV. */
    fun acknowledgeVoiceSession(sessionId: Int): Boolean {
        if (!handshakeReady || remoteOut == null) return false
        return runCatching {
            writeFrameRaw(ShieldProto.remoteVoiceBegin(sessionId))
            true
        }.getOrDefault(false)
    }

    fun sendVoiceChunk(sessionId: Int, pcm: ByteArray, length: Int = pcm.size): Boolean {
        if (length <= 0) return true
        return try {
            var off = 0
            while (off < length) {
                val chunkLen = minOf(VOICE_CHUNK_MAX_SIZE, length - off)
                val samples = ByteArray(chunkLen)
                System.arraycopy(pcm, off, samples, 0, chunkLen)
                writeFrameRaw(ShieldProto.remoteVoicePayload(sessionId, samples))
                off += chunkLen
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    fun endVoiceSession(sessionId: Int) {
        runCatching { writeFrameRaw(ShieldProto.remoteVoiceEnd(sessionId)) }
        if (voiceSessionId == sessionId) voiceSessionId = null
    }

    fun sendTextDelta(text: String): CommandResult {
        if (text.isEmpty()) return CommandResult.Success
        val ip = deviceIp
        if (ip.isBlank()) return CommandResult.Error("No $deviceLabel configured")
        lastTextSendAtMs = System.currentTimeMillis()
        // Use Android TV Remote Protocol v2 (port 6466) IME so Shield never switches
        // default_input_method to sticky BeyonderIME (port 8987).
        repeat(2) { attempt ->
            if (!ensureReady()) {
                return CommandResult.Error("$deviceLabel unreachable")
            }
            val useRemoteIme = imeFieldActive ||
                hasImeFieldCounter ||
                hasImeCounter ||
                (negotiatedFeatures and ShieldProto.FEATURE_IME) != 0
            if (useRemoteIme) {
                awaitPendingBatchEditEcho()
                val startPos = if (hasServerImeValue) imeValue.length else text.length
                val range = if (hasServerImeValue) {
                    ShieldKeyboardLogic.computeRangeEdit(
                        serverText = imeValue,
                        targetText = imeValue + text,
                        serverCursorStart = imeStart,
                        serverCursorEnd = imeEnd,
                    )
                } else null
                val start = range?.start ?: startPos
                val end = range?.end ?: startPos
                val value = range?.value ?: text
                val res = writeBatchEditAndAwait(start = start, end = end, value = value, awaitEcho = hasServerImeValue)
                if (res is CommandResult.Success) {
                    if (!hasServerImeValue) {
                        imeValue += text
                        imeStart = imeValue.length
                        imeEnd = imeValue.length
                    }
                    return res
                }
                if (attempt == 1) return res
            } else {
                return typeViaKeycodes(text)
            }
        }
        return CommandResult.Error("Failed to send text")
    }

    /**
     * Applies any text edit (append, trailing backspace, mid-sentence insert, mid-sentence delete,
     * autocorrect replacement, or clear) to Shield/Android TV over port 6466.
     *
     * When Shield reports authoritative `RemoteTextFieldStatus` ([hasServerImeValue]), computes a
     * single atomic `[start, end) -> value` `RemoteImeBatchEdit` against Shield's real echoed text
     * buffer (zero `KEYCODE_DEL` loops, ~35–50 ms RTT), awaits Shield's confirmation echo, and
     * automatically self-heals with one corrective retry if a concurrent TV update shifted state.
     *
     * Falls back to `KEYCODE_DEL` + `sendTextDelta` only for custom non-echoing TV apps.
     */
    fun applyTextEdit(
        deletes: Int,
        inserts: String,
        fullText: String? = null,
        @Suppress("UNUSED_PARAMETER") cursorPos: Int? = null,
    ): CommandResult {
        if (deletes <= 0 && inserts.isEmpty() && fullText == null) return CommandResult.Success
        val ip = deviceIp
        if (ip.isBlank()) return CommandResult.Error("No $deviceLabel configured")
        lastTextSendAtMs = System.currentTimeMillis()

        val usesPort6466Ime =
            imeFieldActive || hasImeFieldCounter || hasImeCounter || (negotiatedFeatures and ShieldProto.FEATURE_IME) != 0

        if (usesPort6466Ime && hasServerImeValue && fullText != null) {
            if (!ensureReady()) return CommandResult.Error("$deviceLabel unreachable")
            awaitPendingBatchEditEcho()
            // Up to 2 passes: pass 1 applies the atomic RangeEdit and awaits Shield's ~35 ms echo;
            // pass 2 runs only if Shield's confirmed buffer still differs from fullText.
            repeat(2) { pass ->
                val range = ShieldKeyboardLogic.computeRangeEdit(
                    serverText = imeValue,
                    targetText = fullText,
                    serverCursorStart = imeStart,
                    serverCursorEnd = imeEnd,
                ) ?: return CommandResult.Success
                val res = writeBatchEditAndAwait(
                    start = range.start,
                    end = range.end,
                    value = range.value,
                    awaitEcho = true,
                )
                if (res !is CommandResult.Success) return res
                if (imeValue == fullText || pass == 1) return CommandResult.Success
            }
            return CommandResult.Success
        }

        if (deletes <= 0 && inserts.isEmpty()) return CommandResult.Success
        if (deletes <= 0) return sendTextDelta(inserts)
        if (inserts.isEmpty()) return sendBackspace(deletes)

        // Fallback for non-echoing TV apps (e.g. YouTube TV Cobalt): pace KEYCODE_DEL then insert.
        val delRes = sendBackspace(deletes)
        if (delRes !is CommandResult.Success) return delRes
        if (usesPort6466Ime) {
            runCatching { Thread.sleep((80L + deletes * 20L).coerceAtMost(360L)) }
        }
        return sendTextDelta(inserts)
    }

    private fun writeBatchEditAndAwait(
        start: Int,
        end: Int,
        value: String,
        awaitEcho: Boolean,
    ): CommandResult {
        repeat(2) { attempt ->
            if (!ensureReady()) return CommandResult.Error("$deviceLabel unreachable")
            try {
                val seqBefore = imeStateSeq
                val prevVal = imeValue
                val prevStart = imeStart
                val prevEnd = imeEnd
                val payload = ShieldProto.remoteImeBatchEdit(
                    imeCounter = imeCounter,
                    fieldCounter = imeFieldCounter,
                    start = start,
                    end = end,
                    value = value,
                )
                android.util.Log.d(
                    "TVPowerIme",
                    "6466 OUT batchEdit c=$imeCounter fc=$imeFieldCounter [$start,$end)->'$value' cur='$prevVal'($prevStart,$prevEnd)",
                )
                writeFrameRaw(payload)
                lastBatchEditSeq = seqBefore
                lastBatchEditSentAtMs = System.currentTimeMillis()
                if (awaitEcho) {
                    val expectedCursor = start + value.length
                    // Android's InputMethodService.onUpdateSelection does not fire an echo when
                    // the resulting cursor equals the previous selection (e.g. clearing from (0,0)
                    // or replacing [start, end) with same-length text while cursor is at end).
                    val selectionUnchanged = expectedCursor == prevStart && expectedCursor == prevEnd
                    awaitImeEchoSince(seqBefore, maxWaitMs = if (selectionUnchanged) 55L else 130L)
                    if (selectionUnchanged && imeStateSeq == seqBefore && hasServerImeValue) {
                        val s = start.coerceIn(0, prevVal.length)
                        val e = end.coerceIn(s, prevVal.length)
                        imeValue = prevVal.substring(0, s) + value + prevVal.substring(e)
                        imeStart = expectedCursor
                        imeEnd = expectedCursor
                        lastBatchEditSentAtMs = 0L
                    }
                }
                return CommandResult.Success
            } catch (e: Exception) {
                synchronized(sessionLock) { closeSocketLocked() }
                if (attempt == 1) return CommandResult.Error(e.message ?: "Failed to send text")
            }
        }
        return CommandResult.Error("Failed to send text")
    }

    private fun awaitImeEchoSince(seqBefore: Int, maxWaitMs: Long) {
        if (!hasServerImeValue || imeStateSeq != seqBefore) return
        val deadline = System.currentTimeMillis() + maxWaitMs
        imeStateLock.lock()
        try {
            while (imeStateSeq == seqBefore) {
                val rem = deadline - System.currentTimeMillis()
                if (rem <= 0L) break
                try {
                    imeStateChanged.await(rem, TimeUnit.MILLISECONDS)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    break
                }
            }
        } finally {
            imeStateLock.unlock()
        }
    }

    private fun awaitPendingBatchEditEcho() {
        if (!hasServerImeValue) return
        val sentAt = lastBatchEditSentAtMs
        if (sentAt <= 0L) return
        val elapsed = System.currentTimeMillis() - sentAt
        if (elapsed >= 130L || imeStateSeq != lastBatchEditSeq) return
        awaitImeEchoSince(lastBatchEditSeq, maxWaitMs = (130L - elapsed).coerceIn(15L, 130L))
    }

    fun sendBackspace(count: Int = 1): CommandResult {
        if (count <= 0) return CommandResult.Success
        lastTextSendAtMs = System.currentTimeMillis()
        if (hasServerImeValue && imeFieldActive && imeValue.isNotEmpty()) {
            awaitPendingBatchEditEcho()
            val curLen = imeValue.length
            val delEnd = imeEnd.coerceIn(0, curLen)
            val delStart = (delEnd - count).coerceAtLeast(0)
            if (delStart < delEnd) {
                return writeBatchEditAndAwait(start = delStart, end = delEnd, value = "", awaitEcho = true)
            }
        }
        var last: CommandResult = CommandResult.Success
        repeat(count) { idx ->
            last = sendKey(ShieldProto.KEYCODE_DEL)
            if (last !is CommandResult.Success) return last
            if (!hasServerImeValue && imeValue.isNotEmpty()) {
                imeValue = imeValue.dropLast(1)
            }
            if (count > 1 && idx < count - 1) {
                runCatching { Thread.sleep(12L) }
            }
        }
        return last
    }

    fun sendEnter(): CommandResult {
        awaitPendingBatchEditEcho()
        return sendKey(ShieldProto.KEYCODE_ENTER)
    }

    fun typeViaKeycodes(text: String): CommandResult {
        if (deviceIp.isBlank()) return CommandResult.Error("No $deviceLabel configured")
        if (!ensureReady()) return CommandResult.Error("$deviceLabel unreachable")
        var sentAny = false
        for (c in text) {
            val code = ShieldProto.keyCodeForChar(c) ?: continue
            val res = sendKey(code)
            if (res !is CommandResult.Success) return res
            sentAny = true
        }
        return if (sentAny) CommandResult.Success else CommandResult.Error("Select a text field on your $deviceLabel first")
    }

    fun sendText(text: String): CommandResult = sendTextDelta(text)

    // ── Shortcuts storage (shared format with WebOsClient) ────────────────────

    fun saveShortcuts(apps: List<DeviceApp>) {
        ShieldAdbClient.seedAppColors(prefs, apps)
        com.nic.lgpower.devices.common.DeviceShortcutStore.saveActive(prefs, apps)
    }

    fun loadShortcuts(): List<DeviceApp> =
        com.nic.lgpower.devices.common.DeviceShortcutStore.loadActive(prefs)

    private fun expectedFingerprintFor(targetIp: String): String? {
        pinnedTarget?.let { target ->
            if (target.ip.equals(targetIp, ignoreCase = true) && target.clientKey.isNotBlank()) {
                return target.clientKey
            }
        }
        val fromStore = TvStore.list(prefs).firstOrNull {
            (TvStore.isShield(it) || TvStore.isAndroidTv(it)) &&
                it.ip.equals(targetIp, ignoreCase = true) &&
                it.clientKey.isNotBlank()
        }?.clientKey
        if (!fromStore.isNullOrBlank()) return fromStore
        if (targetIp.equals(prefs.getString(AppPrefs.KEY_TV_IP, "").orEmpty(), ignoreCase = true)) {
            return prefs.getString(AppPrefs.KEY_CLIENT_KEY, null)?.takeIf { it.isNotBlank() }
        }
        return null
    }

    private fun verifyPeerCertificate(
        ssl: SSLSocket,
        captured: X509Certificate?,
        expectedFp: String?,
    ) {
        if (expectedFp.isNullOrBlank()) return
        val serverCert = (captured
            ?: ssl.session.peerCertificates.firstOrNull() as? X509Certificate)
            ?: throw IllegalStateException("Android TV did not present a certificate")
        val fp = ShieldCert.certFingerprint(serverCert)
        if (!java.security.MessageDigest.isEqual(
                expectedFp.toByteArray(Charsets.US_ASCII),
                fp.toByteArray(Charsets.US_ASCII),
            )
        ) {
            throw IllegalStateException("Android TV certificate changed — re-pair device")
        }
    }

    private fun openBoundSocket(ip: String, port: Int, timeoutMs: Int): java.net.Socket {
        if (!com.nic.lgpower.core.network.LanHostValidator.isPrivateLanHost(ip)) {
            throw java.io.IOException("Refused non-LAN host: $ip")
        }
        val network = LanNetwork.networkForTarget(appContext, ip)
        val socket = network?.socketFactory?.createSocket() ?: java.net.Socket()
        try {
            socket.connect(InetSocketAddress(ip, port), timeoutMs)
            return socket
        } catch (t: Throwable) {
            runCatching { socket.close() }
            throw t
        }
    }
}
