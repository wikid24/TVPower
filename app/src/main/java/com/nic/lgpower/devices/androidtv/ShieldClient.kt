package com.nic.lgpower.devices.androidtv

import android.content.Context
import android.os.Build
import com.nic.lgpower.core.AppExecutors
import com.nic.lgpower.core.AppPrefs
import com.nic.lgpower.core.CommandResult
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
        const val VOICE_CHUNK_MIN_SIZE = 8 * 1024
        const val VOICE_CHUNK_MAX_SIZE = 20 * 1024

        // Process-wide shared Remote Protocol v2 session state (matches WebOsClient / SamsungTvClient)
        // so MainActivity, widgets, QuickPad, and HeadlessIdleReaper share one warm TLS socket.
        private val sessionLock = Any()
        private val writeLock = Any()
        @Volatile private var remoteSocket: SSLSocket? = null
        @Volatile private var remoteOut: OutputStream? = null
        @Volatile private var connectedIp: String = ""
        @Volatile private var handshakeReady = false
        @Volatile private var watching = false
        @Volatile private var sessionActive = false
        @Volatile private var currentStarted = false
        @Volatile private var hasReceivedStart = false
        @Volatile private var negotiatedFeatures = ShieldProto.FEATURES_ALL
        @Volatile private var imeFieldCounter = 0
        @Volatile private var imeValue = ""
        @Volatile private var imeCounter = 0
        @Volatile private var hasImeFieldCounter = false
        @Volatile private var hasImeCounter = false
        @Volatile private var readyLatch = CountDownLatch(1)
        @Volatile private var voiceLatch: CountDownLatch? = null
        @Volatile private var voiceSessionId: Int? = null
        private val heldKeys = java.util.Collections.synchronizedSet(LinkedHashSet<Int>())
        private val heldKeyTransport = java.util.concurrent.ConcurrentHashMap<Int, Int>()
        @Volatile private var held6466CenterDownAtMs = 0L
        @Volatile private var lastEndLongAtMs = 0L
        private var readerGeneration = 0

        @Volatile private var sharedStatusChanged: ((Status) -> Unit)? = null
        @Volatile private var sharedVolumeChanged: ((VolumeInfo) -> Unit)? = null
        @Volatile private var sharedImeFocusChanged: ((hasField: Boolean) -> Unit)? = null
        @Volatile private var sharedVoiceEndedRemotely: ((sessionId: Int) -> Unit)? = null

        fun isConnectedTo(ip: String): Boolean =
            ip.isNotBlank() &&
                handshakeReady &&
                remoteOut != null &&
                connectedIp == ip &&
                remoteSocket?.isClosed == false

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

    val deviceIp: String get() = pinnedTarget?.ip ?: (prefs.getString("tv_ip", "") ?: "")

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
                val identity = ShieldCert.getOrCreate(prefs)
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

                val clientName = Build.MODEL?.takeIf { it.isNotBlank() } ?: "TV Power"
                ShieldProto.writeFrame(out, ShieldProto.pairingRequest("tvpower", clientName))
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
        }, "shield-pair").start()

        return {
            cancelled.set(true)
            runCatching { activeSocket.get()?.close() }
        }
    }

    fun savePairedDevice(ip: String, fingerprint: String, deviceType: String = TvStore.TYPE_SHIELD) {
        prefs.edit()
            .putString("tv_ip", ip)
            .putString("client_key", fingerprint)
            .putString("device_type", deviceType)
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
    var onVoiceEndedRemotely: ((sessionId: Int) -> Unit)?
        get() = sharedVoiceEndedRemotely
        set(value) { sharedVoiceEndedRemotely = value }

    fun hasActiveImeField(): Boolean = hasImeFieldCounter

    fun watchConnection(keepSocketOnStop: Boolean = false, onStatus: (Status) -> Unit): () -> Unit {
        val targetIp = deviceIp
        onStatusChanged = onStatus
        synchronized(sessionLock) {
            val reuseLive = watching &&
                sessionActive &&
                targetIp.isNotBlank() &&
                connectedIp == targetIp &&
                (remoteSocket == null || remoteSocket?.isClosed == false)
            if (reuseLive) {
                val gen = readerGeneration
                val status = when {
                    !handshakeReady -> Status.Connecting
                    !hasReceivedStart || currentStarted -> Status.Connected
                    else -> Status.Sleeping
                }
                onStatus(status)
                return {
                    if (keepSocketOnStop) {
                        if (onStatusChanged === onStatus) onStatusChanged = null
                    } else {
                        synchronized(sessionLock) {
                            if (readerGeneration == gen) {
                                watching = false
                                sessionActive = false
                                readerGeneration++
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
            Thread({ runSessionLoop(gen, targetIp) }, "shield-session-$gen").start()
            return {
                if (keepSocketOnStop) {
                    if (onStatusChanged === onStatus) onStatusChanged = null
                } else {
                    synchronized(sessionLock) {
                        if (readerGeneration == gen) {
                            watching = false
                            sessionActive = false
                            readerGeneration++
                            closeSocketLocked()
                        }
                    }
                }
            }
        }
    }

    fun disconnect() {
        onStatusChanged = null
        onVolumeChanged = null
        synchronized(sessionLock) {
            watching = false
            sessionActive = false
            readerGeneration++
            closeSocketLocked()
        }
    }

    fun resumeConnection(forceStart: Boolean = false) {
        val targetIp = deviceIp
        if (targetIp.isBlank()) return
        synchronized(sessionLock) {
            if (!watching) {
                if (!forceStart) return
                watching = true
            }
            // Do not kill an already-running connection/handshake attempt for the same target IP!
            val alreadyLiveOrConnecting = sessionActive &&
                connectedIp == targetIp &&
                (!handshakeReady || (remoteSocket != null && remoteSocket?.isClosed == false))
            if (!alreadyLiveOrConnecting) {
                closeSocketLocked()
                sessionActive = true
                connectedIp = targetIp
                val gen = ++readerGeneration
                Thread({ runSessionLoop(gen, targetIp) }, "shield-session-$gen").start()
            }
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
                    ssl.tcpNoDelay = true
                    ssl.keepAlive = true
                    ssl.soTimeout = 10_000
                    ssl.useClientMode = true
                    ssl.startHandshake()
                    verifyPeerCertificate(ssl, serverCertRef.get(), expectedFp)
                    // Android TV sends keepalive pings every ~5–10 s; 45 s timeout detects half-open drops
                    ssl.soTimeout = 45_000
                    synchronized(sessionLock) {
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
                        handleIncoming(frame)
                    }
                } catch (_: Exception) {
                    val toCloseSock = sock
                    if (toCloseSock != null && remoteSocket !== toCloseSock) {
                        AppExecutors.io { runCatching { toCloseSock.close() } }
                    }
                    synchronized(sessionLock) {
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
                    try { Thread.sleep(backoffMs) } catch (_: InterruptedException) { return }
                    backoffMs = (backoffMs * 2).coerceAtMost(5_000L)
                }
            }
        } finally {
            synchronized(sessionLock) {
                if (readerGeneration == gen) {
                    sessionActive = false
                }
            }
        }
    }

    private fun handleIncoming(frame: ByteArray) {
        when (val msg = ShieldProto.parseRemote(frame)) {
            is ShieldProto.IncomingRemote.Configure -> {
                negotiatedFeatures = if (msg.features != 0) {
                    msg.features and ShieldProto.FEATURES_ALL
                } else {
                    ShieldProto.FEATURES_ALL
                }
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
                readyLatch.countDown()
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
                msg.imeCounter?.let { c ->
                    imeCounter = c
                    hasImeCounter = c != 0
                }
                msg.fieldCounter?.let { fc ->
                    imeFieldCounter = fc
                    hasImeFieldCounter = fc != 0
                }
                imeValue = msg.value
                onImeFocusChanged?.invoke(hasImeFieldCounter)
            }
            is ShieldProto.IncomingRemote.ImeBatchEdit -> {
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
                imeFieldCounter = msg.fieldCounter
                hasImeFieldCounter = true
                imeValue = msg.value
                onImeFocusChanged?.invoke(true)
            }
            is ShieldProto.IncomingRemote.VoiceBegin -> {
                voiceSessionId = msg.sessionId
                voiceLatch?.countDown()
            }
            is ShieldProto.IncomingRemote.VoiceEnd -> {
                if (voiceSessionId == msg.sessionId) voiceSessionId = null
                onVoiceEndedRemotely?.invoke(msg.sessionId)
            }
            is ShieldProto.IncomingRemote.Error,
            is ShieldProto.IncomingRemote.Other -> Unit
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
        remoteSocket = null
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
        imeValue = ""
        voiceSessionId = null
        voiceLatch?.countDown()
        voiceLatch = null
        heldKeys.clear()
        heldKeyTransport.entries.removeIf { it.value == 6466 }
        held6466CenterDownAtMs = 0L
        lastEndLongAtMs = 0L
        if (toClose != null) {
            AppExecutors.io { runCatching { toClose.close() } }
        }
    }

    /**
     * Standalone key send to a specific Android TV / NVIDIA Shield IP without disturbing active
     * device prefs. Uses paired Shield Companion (port 8987) first for supported navigation/media
     * keys (instant, ~35 ms), then reuses the warm shared port-6466 session if already connected
     * to [targetIp], and finally falls back to a strictly deadline-bounded mutual-TLS attempt.
     */
    fun sendKeyToTarget(
        targetIp: String,
        keyCode: Int,
        timeoutMs: Int = 4_500,
        mac: String = "",
        isPower: Boolean = false,
    ): Boolean {
        if (targetIp.isBlank() || !LanHostValidator.isPrivateLanHost(targetIp)) return false
        val evdev = ShieldMouseProto.evdevForAndroidKeyCode(keyCode)
        if (evdev != null && shieldService.isPaired(targetIp) && shieldService.sendKeyTap(targetIp, evdev)) {
            return true
        }
        return sendPayloadToTarget(
            targetIp = targetIp,
            payload = ShieldProto.remoteKeyInject(keyCode, ShieldProto.DIR_SHORT),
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
                var features = ShieldProto.FEATURES_ALL
                while (System.currentTimeMillis() < attemptDeadline) {
                    val readRem = (attemptDeadline - System.currentTimeMillis()).toInt()
                    if (readRem < 250) break
                    sock.soTimeout = readRem.coerceAtMost(2_000)
                    val frame = ShieldProto.readFrame(inp)
                    when (val msg = ShieldProto.parseRemote(frame)) {
                        is ShieldProto.IncomingRemote.Configure -> {
                            features = if (msg.features != 0) msg.features and ShieldProto.FEATURES_ALL else ShieldProto.FEATURES_ALL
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
        val ip = deviceIp
        val evdev = if (useShieldCompanion) ShieldMouseProto.evdevForAndroidKeyCode(keyCode) else null

        when (direction) {
            ShieldProto.DIR_START_LONG -> {
                if (evdev != null && shieldService.sendKeyState(ip, evdev, down = true)) {
                    heldKeyTransport[keyCode] = 8987
                    return CommandResult.Success
                }
                heldKeyTransport[keyCode] = 6466
                heldKeys.add(keyCode)
                if (keyCode == ShieldProto.KEYCODE_DPAD_CENTER) {
                    held6466CenterDownAtMs = System.currentTimeMillis()
                }
            }
            ShieldProto.DIR_END_LONG -> {
                val transport = heldKeyTransport.remove(keyCode)
                if (transport == 8987 || (transport == null && evdev != null && shieldService.isReadyFor(ip))) {
                    if (evdev != null) {
                        shieldService.sendKeyState(ip, evdev, down = false)
                        lastEndLongAtMs = System.currentTimeMillis()
                    }
                    return CommandResult.Success
                }
                heldKeys.remove(keyCode)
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
                val result = sendPayload(ShieldProto.remoteKeyInject(keyCode, direction))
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
                val hasOtherHeld = synchronized(heldKeys) { heldKeys.any { it != keyCode } } ||
                    heldKeyTransport.keys.any { it != keyCode }
                if (hasOtherHeld) {
                    releaseAllHeldKeys()
                }
                val elapsedSinceEnd = System.currentTimeMillis() - lastEndLongAtMs
                if (lastEndLongAtMs > 0L && elapsedSinceEnd in 0 until 35L) {
                    runCatching { Thread.sleep(35L - elapsedSinceEnd) }
                }
                if (evdev != null && shieldService.sendKeyTap(ip, evdev)) {
                    return CommandResult.Success
                }
            }
        }
        val elapsedSinceEnd = System.currentTimeMillis() - lastEndLongAtMs
        if (lastEndLongAtMs > 0L && elapsedSinceEnd in 0 until 35L) {
            runCatching { Thread.sleep(35L - elapsedSinceEnd) }
        }
        return sendPayload(ShieldProto.remoteKeyInject(keyCode, direction))
    }

    fun releaseAllHeldKeys() {
        val had8987 = heldKeyTransport.entries.any { it.value == 8987 }
        heldKeyTransport.clear()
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

    fun pressMenu(): CommandResult {
        val ip = deviceIp
        if (useShieldCompanion && shieldService.sendMenuKey(ip)) {
            return CommandResult.Success
        }
        return sendKey(ShieldProto.KEYCODE_MENU)
    }

    fun pressPower() = sendKey(ShieldProto.KEYCODE_POWER)
    fun volumeUp() = sendKey(ShieldProto.KEYCODE_VOLUME_UP)
    fun volumeDown() = sendKey(ShieldProto.KEYCODE_VOLUME_DOWN)
    fun muteToggle() = sendKey(ShieldProto.KEYCODE_VOLUME_MUTE)
    fun channelUp() = sendKey(ShieldProto.KEYCODE_CHANNEL_UP)
    fun channelDown() = sendKey(ShieldProto.KEYCODE_CHANNEL_DOWN)

    /**
     * Queries only the applications actually installed on the NVIDIA Shield via the paired
     * companion service (port 8987), without requesting Network Debugging (ADB) and without
     * falling back to an unverified catalog list. Enriches packages with Play Store icons.
     */
    fun listApps(): List<DeviceApp> {
        if (isGenericAndroidTv) return listAndroidTvApps()
        val ip = deviceIp
        if (ip.isBlank()) return emptyList()
        val installed = shieldService.fetchInstalledApps(ip) ?: return emptyList()
        val enriched = enrichWithPlayStore(installed, preserveExistingTitles = true)
        ShieldAdbClient.seedAppColors(prefs, enriched)
        return enriched.sortedBy { it.title.lowercase() }
    }

    /**
     * Returns curated popular Android TV / Google TV apps launchable natively over
     * Android TV Remote Protocol v2 (`RemoteAppLinkLaunchRequest`), enriched with Play Store icons.
     */
    fun listAndroidTvApps(): List<DeviceApp> {
        val base = ShieldAdbClient.ANDROID_TV_APPLINK_APPS
        val enriched = enrichWithPlayStore(base, preserveExistingTitles = true)
        ShieldAdbClient.seedAppColors(prefs, enriched)
        return enriched
    }

    fun enrichWithPlayStore(
        apps: List<DeviceApp>,
        preserveExistingTitles: Boolean = false,
    ): List<DeviceApp> {
        if (apps.isEmpty()) return emptyList()
        val out = java.util.concurrent.ConcurrentHashMap<String, DeviceApp>()
        AppExecutors.runParallel(apps, timeoutMs = 6_000L) { app ->
            val meta = PlayStoreMetadata.fetch(app.id)
            val title = if (preserveExistingTitles && app.title.isNotBlank()) {
                app.title
            } else {
                meta?.title ?: ShieldAdbClient.KNOWN_APPS[app.id]?.first ?: app.title
            }
            val iconUrl = meta?.iconUrl ?: app.iconUrl
            out[app.id] = DeviceApp(app.id, title, iconUrl)
        }
        return apps.map { out[it.id] ?: it }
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
     * Triggers Search / Assist on the Shield and waits for [ShieldProto.IncomingRemote.VoiceBegin]
     * with a voice session ID. If the Shield opens voice input, acknowledges the session so PCM
     * audio can be streamed via [sendVoiceChunk]; returns null if the current screen handled the
     * key without opening voice streaming.
     */
    fun startVoiceSession(
        timeoutMs: Long = 2_000L,
        keyCode: Int = ShieldProto.KEYCODE_SEARCH,
    ): Int? {
        if (deviceIp.isBlank() || !ensureReady()) return null
        if ((negotiatedFeatures and ShieldProto.FEATURE_VOICE) == 0) {
            sendKey(keyCode)
            return null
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

    fun sendVoiceChunk(sessionId: Int, pcm: ByteArray, length: Int = pcm.size): Boolean {
        if (length <= 0) return true
        return try {
            var off = 0
            while (off < length) {
                val chunkLen = minOf(VOICE_CHUNK_MAX_SIZE, length - off)
                val outLen = maxOf(chunkLen, VOICE_CHUNK_MIN_SIZE)
                val samples = ByteArray(outLen)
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
        if (deviceIp.isBlank()) return CommandResult.Error("No $deviceLabel configured")
        if (!ensureReady()) return CommandResult.Error("$deviceLabel unreachable")
        if (hasImeFieldCounter || hasImeCounter) {
            return try {
                val payload = ShieldProto.remoteImeBatchEdit(
                    imeCounter = imeCounter,
                    fieldCounter = imeFieldCounter,
                    start = text.length,
                    end = text.length,
                    value = text,
                )
                writeFrameRaw(payload)
                imeValue += text
                CommandResult.Success
            } catch (e: Exception) {
                CommandResult.Error(e.message ?: "Failed to send text")
            }
        }
        return typeViaKeycodes(text)
    }

    fun sendBackspace(count: Int = 1): CommandResult {
        if (count <= 0) return CommandResult.Success
        var last: CommandResult = CommandResult.Success
        repeat(count) {
            last = sendKey(ShieldProto.KEYCODE_DEL)
            if (last !is CommandResult.Success) return last
        }
        return last
    }

    fun sendEnter(): CommandResult = sendKey(ShieldProto.KEYCODE_ENTER)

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
        val arr = JSONArray()
        apps.forEach { app ->
            arr.put(JSONObject().apply {
                put("id", app.id)
                put("title", app.title)
                if (app.iconUrl != null) put("iconUrl", app.iconUrl)
            })
        }
        prefs.edit().putString(TvStore.shortcutsKey(prefs), arr.toString()).apply()
    }

    fun loadShortcuts(): List<DeviceApp> {
        val raw = prefs.getString(TvStore.shortcutsKey(prefs), null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { i ->
                val obj = arr.getJSONObject(i)
                DeviceApp(
                    id = obj.getString("id"),
                    title = obj.getString("title"),
                    iconUrl = obj.optString("iconUrl").takeIf { it.isNotEmpty() },
                )
            }
        }.getOrElse { emptyList() }
    }

    private fun expectedFingerprintFor(targetIp: String): String? {
        val fromStore = TvStore.list(prefs).firstOrNull {
            it.ip.equals(targetIp, ignoreCase = true) && it.clientKey.isNotBlank()
        }?.clientKey
        if (!fromStore.isNullOrBlank()) return fromStore
        if (targetIp.equals(prefs.getString("tv_ip", "").orEmpty(), ignoreCase = true)) {
            return prefs.getString("client_key", null)?.takeIf { it.isNotBlank() }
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
        val network = if (LanNetwork.isTethered(appContext, ip)) null else LanNetwork.get(appContext)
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
