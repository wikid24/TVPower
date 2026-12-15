package com.nic.lgpower

import android.content.Context
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.security.cert.X509Certificate
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.SSLSocket

/**
 * Client for NVIDIA Shield / Android TV Remote Protocol v2:
 * - Pairing over mutual TLS on TCP port 6467 (6-hex-character PIN displayed on TV)
 * - Remote control over mutual TLS on TCP port 6466 (protobuf key injection, IME text, app links)
 */
class ShieldClient(context: Context) {

    companion object {
        const val PAIRING_PORT = 6467
        const val REMOTE_PORT = 6466
        const val VOICE_SAMPLE_RATE = 8000
        const val VOICE_CHUNK_MIN_SIZE = 8 * 1024
        const val VOICE_CHUNK_MAX_SIZE = 20 * 1024

        private val DIAL_APPS: List<Pair<String, String>> = listOf(
            "YouTube" to "com.google.android.youtube.tv",
            "Netflix" to "com.netflix.ninja",
            "Plex" to "com.plexapp.android",
            "AmazonInstantVideo" to "com.amazon.amazonvideo.livingroom",
            "PrimeVideo" to "com.amazon.amazonvideo.livingroom",
            "DisneyPlus" to "com.disney.disneyplus",
            "Spotify" to "com.spotify.tv.android",
            "Hulu" to "com.hulu.livingroomplus",
            "HBOMax" to "com.wbd.stream",
            "AppleTV" to "com.apple.atve.androidtv.appletv",
            "Twitch" to "tv.twitch.android.app",
            "Peacock" to "com.peacocktv.peacockandroid",
            "ParamountPlus" to "com.cbs.ott",
            "Tubi" to "com.tubitv",
            "PlutoTV" to "tv.pluto.android",
            "Crunchyroll" to "com.crunchyroll.crunchyroid",
            "Kodi" to "org.xbmc.kodi",
            "VLC" to "org.videolan.vlc",
        )

        private val CURATED_PACKAGES: List<String> = listOf(
            "com.google.android.youtube.tv",
            "com.netflix.ninja",
            "com.plexapp.android",
            "com.disney.disneyplus",
            "com.amazon.amazonvideo.livingroom",
            "com.spotify.tv.android",
            "com.wbd.stream",
            "com.apple.atve.androidtv.appletv",
            "tv.twitch.android.app",
            "com.hulu.livingroomplus",
            "com.peacocktv.peacockandroid",
            "com.cbs.ott",
            "com.tubitv",
            "tv.pluto.android",
            "com.crunchyroll.crunchyroid",
            "org.xbmc.kodi",
            "com.teamsmart.videomanager.tv",
            "org.jellyfin.androidtv",
            "tv.emby.embyatv",
            "org.videolan.vlc",
            "com.stremio.one",
            "com.valvesoftware.steamlink",
            "com.nvidia.geforcenow",
            "com.nvidia.tegrazone3",
            "com.google.android.videos",
            "com.android.vending",
        )

        fun pickDefaultShortcuts(installed: List<WebOsClient.TvApp>): List<WebOsClient.TvApp> {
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
    private val prefs = appContext.getSharedPreferences("webos", Context.MODE_PRIVATE)
    private val adbClient by lazy { ShieldAdbClient(appContext) }

    val deviceIp: String get() = prefs.getString("tv_ip", "") ?: ""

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

    data class VolumeInfo(val levelPercent: Int, val muted: Boolean)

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
                sock = (ctx.socketFactory.createSocket(raw, ip, PAIRING_PORT, true) as SSLSocket).apply {
                    soTimeout = 15_000
                    useClientMode = true
                    startHandshake()
                }
                activeSocket.set(sock)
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

    fun savePairedDevice(ip: String, fingerprint: String) {
        prefs.edit()
            .putString("tv_ip", ip)
            .putString("client_key", fingerprint)
            .putString("device_type", TvStore.TYPE_SHIELD)
            .apply()
    }

    // ── Remote control session (port 6466) ────────────────────────────────────

    private val sessionLock = Any()
    private val writeLock = Any()
    @Volatile private var remoteSocket: SSLSocket? = null
    @Volatile private var remoteOut: OutputStream? = null
    @Volatile private var handshakeReady = false
    @Volatile private var watching = false
    @Volatile private var currentStarted = false
    @Volatile private var negotiatedFeatures = ShieldProto.FEATURES_ALL
    @Volatile private var imeFieldCounter = 0
    @Volatile private var imeValue = ""
    @Volatile private var imeCounter = 0
    @Volatile private var hasImeFieldCounter = false
    @Volatile private var hasImeCounter = false
    @Volatile private var readyLatch = CountDownLatch(1)
    @Volatile private var voiceLatch: CountDownLatch? = null
    @Volatile private var voiceSessionId: Int? = null
    private var readerGeneration = 0

    @Volatile var onStatusChanged: ((Status) -> Unit)? = null
    @Volatile var onVolumeChanged: ((VolumeInfo) -> Unit)? = null
    @Volatile var onImeFocusChanged: ((hasField: Boolean) -> Unit)? = null
    @Volatile var onVoiceEndedRemotely: ((sessionId: Int) -> Unit)? = null

    fun hasActiveImeField(): Boolean = hasImeFieldCounter

    fun watchConnection(onStatus: (Status) -> Unit): () -> Unit {
        onStatusChanged = onStatus
        synchronized(sessionLock) {
            watching = true
            val gen = ++readerGeneration
            onStatus(Status.Connecting)
            Thread({ runSessionLoop(gen) }, "shield-session-$gen").start()
            return {
                synchronized(sessionLock) {
                    if (readerGeneration == gen) {
                        watching = false
                        readerGeneration++
                        closeSocketLocked()
                    }
                }
            }
        }
    }

    fun resumeConnection() {
        if (deviceIp.isBlank()) return
        synchronized(sessionLock) {
            if (!watching) return
            if (remoteSocket == null || remoteSocket?.isClosed == true) {
                val gen = ++readerGeneration
                Thread({ runSessionLoop(gen) }, "shield-session-$gen").start()
            }
        }
    }

    private fun runSessionLoop(gen: Int) {
        var backoffMs = 1000L
        while (true) {
            synchronized(sessionLock) {
                if (!watching || readerGeneration != gen) return
            }
            val targetIp = deviceIp
            if (targetIp.isBlank()) {
                onStatusChanged?.invoke(Status.Disconnected)
                return
            }

            var sock: SSLSocket? = null
            try {
                val identity = ShieldCert.getOrCreate(prefs)
                val ctx = ShieldCert.sslContext(identity)
                val raw = openBoundSocket(targetIp, REMOTE_PORT, timeoutMs = 4_000)
                sock = (ctx.socketFactory.createSocket(raw, targetIp, REMOTE_PORT, true) as SSLSocket).apply {
                    tcpNoDelay = true
                    soTimeout = 10_000
                    useClientMode = true
                    startHandshake()
                    soTimeout = 0
                }
                synchronized(sessionLock) {
                    if (!watching || readerGeneration != gen) {
                        runCatching { sock.close() }
                        return
                    }
                    remoteSocket = sock
                    remoteOut = sock.outputStream
                    handshakeReady = false
                    readyLatch = CountDownLatch(1)
                }

                backoffMs = 1000L
                val inp = sock.inputStream
                while (true) {
                    val frame = ShieldProto.readFrame(inp)
                    handleIncoming(frame)
                }
            } catch (_: Exception) {
                synchronized(sessionLock) {
                    if (remoteSocket === sock) closeSocketLocked()
                    if (!watching || readerGeneration != gen) return
                }
                onStatusChanged?.invoke(Status.Disconnected)
                try { Thread.sleep(backoffMs) } catch (_: InterruptedException) { return }
                backoffMs = (backoffMs * 2).coerceAtMost(5_000L)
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
                onStatusChanged?.invoke(if (currentStarted) Status.Connected else Status.Sleeping)
            }
            is ShieldProto.IncomingRemote.PingRequest -> {
                writeFrameRaw(ShieldProto.remotePingResponse(msg.val1))
            }
            is ShieldProto.IncomingRemote.Start -> {
                currentStarted = msg.started
                if (handshakeReady) {
                    onStatusChanged?.invoke(if (msg.started) Status.Connected else Status.Sleeping)
                }
            }
            is ShieldProto.IncomingRemote.VolumeLevel -> {
                if (msg.max > 0) {
                    val pct = ((msg.level.toFloat() / msg.max.toFloat()) * 100f).toInt().coerceIn(0, 100)
                    onVolumeChanged?.invoke(VolumeInfo(pct, msg.muted))
                }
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
        runCatching { remoteSocket?.close() }
        remoteSocket = null
        remoteOut = null
        handshakeReady = false
        currentStarted = false
        negotiatedFeatures = ShieldProto.FEATURES_ALL
        imeCounter = 0
        imeFieldCounter = 0
        hasImeCounter = false
        hasImeFieldCounter = false
        imeValue = ""
        voiceSessionId = null
        voiceLatch?.countDown()
        voiceLatch = null
    }

    private fun ensureReady(): Boolean {
        if (handshakeReady && remoteOut != null) return true
        resumeConnection()
        val latch = readyLatch
        latch.await(2500L, TimeUnit.MILLISECONDS)
        return handshakeReady && remoteOut != null
    }

    private fun sendPayload(payload: ByteArray): WebOsClient.Result {
        if (deviceIp.isBlank()) return WebOsClient.Result.Error("No Shield configured")
        return try {
            if (!ensureReady()) {
                return WebOsClient.Result.Error("Shield unreachable — make sure it is on the same network")
            }
            writeFrameRaw(payload)
            WebOsClient.Result.Success
        } catch (e: Exception) {
            synchronized(sessionLock) { closeSocketLocked() }
            WebOsClient.Result.Error(e.message ?: "Command failed")
        }
    }

    fun sendKey(keyCode: Int, direction: Int = ShieldProto.DIR_SHORT): WebOsClient.Result =
        sendPayload(ShieldProto.remoteKeyInject(keyCode, direction))

    fun pressUp() = sendKey(ShieldProto.KEYCODE_DPAD_UP)
    fun pressDown() = sendKey(ShieldProto.KEYCODE_DPAD_DOWN)
    fun pressLeft() = sendKey(ShieldProto.KEYCODE_DPAD_LEFT)
    fun pressRight() = sendKey(ShieldProto.KEYCODE_DPAD_RIGHT)
    fun pressOk() = sendKey(ShieldProto.KEYCODE_DPAD_CENTER)
    fun pressHome() = sendKey(ShieldProto.KEYCODE_HOME)
    fun pressBack() = sendKey(ShieldProto.KEYCODE_BACK)
    fun pressSettings() = sendKey(ShieldProto.KEYCODE_SETTINGS)
    fun pressMenu() = sendKey(ShieldProto.KEYCODE_MENU)
    fun pressPower() = sendKey(ShieldProto.KEYCODE_POWER)
    fun volumeUp() = sendKey(ShieldProto.KEYCODE_VOLUME_UP)
    fun volumeDown() = sendKey(ShieldProto.KEYCODE_VOLUME_DOWN)
    fun muteToggle() = sendKey(ShieldProto.KEYCODE_VOLUME_MUTE)
    fun channelUp() = sendKey(ShieldProto.KEYCODE_CHANNEL_UP)
    fun channelDown() = sendKey(ShieldProto.KEYCODE_CHANNEL_DOWN)

    /**
     * Discovers NVIDIA Shield apps without requiring Network Debugging:
     * 1. Probes DIAL (port 8008) for installed streaming apps if reachable.
     * 2. Optionally queries ADB (port 5555) ONLY if already open on the Shield.
     * 3. Falls back to/augments with the curated Shield app catalog if ADB is off.
     * 4. Enriches every package with its real Google Play Store name and HD icon URL.
     */
    fun listApps(includeCatalogFallback: Boolean = true): List<WebOsClient.TvApp> {
        val ip = deviceIp
        val byPkg = LinkedHashMap<String, WebOsClient.TvApp>()

        if (ip.isNotBlank() && isPortOpen(ip, 5555, 350)) {
            val adbRes = adbClient.listInstalledApps(ip, onAwaitingApproval = null)
            if (adbRes is ShieldAdbClient.AppsResult.Success) {
                adbRes.apps.forEach { byPkg[it.id] = it }
            }
        }

        if (byPkg.isEmpty() && ip.isNotBlank()) {
            discoverDialPackages(ip).forEach { pkg ->
                val knownName = ShieldAdbClient.KNOWN_APPS[pkg]?.first ?: ShieldAdbClient.fallbackTitle(pkg)
                byPkg[pkg] = WebOsClient.TvApp(pkg, knownName)
            }
        }

        if (includeCatalogFallback && byPkg.size < 8) {
            CURATED_PACKAGES.forEach { pkg ->
                if (!byPkg.containsKey(pkg)) {
                    val knownName = ShieldAdbClient.KNOWN_APPS[pkg]?.first ?: ShieldAdbClient.fallbackTitle(pkg)
                    byPkg[pkg] = WebOsClient.TvApp(pkg, knownName)
                }
            }
        }

        val enriched = enrichWithPlayStore(byPkg.values.toList())
        ShieldAdbClient.seedAppColors(prefs, enriched)
        return enriched.sortedBy { it.title.lowercase() }
    }

    fun enrichWithPlayStore(apps: List<WebOsClient.TvApp>): List<WebOsClient.TvApp> {
        if (apps.isEmpty()) return emptyList()
        val pool = java.util.concurrent.Executors.newFixedThreadPool(8)
        val out = java.util.concurrent.ConcurrentHashMap<String, WebOsClient.TvApp>()
        apps.forEach { app ->
            pool.submit {
                val meta = PlayStoreMetadata.fetch(app.id)
                val title = meta?.title ?: ShieldAdbClient.KNOWN_APPS[app.id]?.first ?: app.title
                val iconUrl = meta?.iconUrl ?: app.iconUrl
                out[app.id] = WebOsClient.TvApp(app.id, title, iconUrl)
            }
        }
        pool.shutdown()
        pool.awaitTermination(6, java.util.concurrent.TimeUnit.SECONDS)
        return apps.map { out[it.id] ?: it }
    }

    private fun discoverDialPackages(ip: String): List<String> {
        val http = okhttp3.OkHttpClient.Builder()
            .connectTimeout(500, java.util.concurrent.TimeUnit.MILLISECONDS)
            .readTimeout(500, java.util.concurrent.TimeUnit.MILLISECONDS)
            .build()
        val found = java.util.Collections.synchronizedList(ArrayList<String>())
        val pool = java.util.concurrent.Executors.newFixedThreadPool(8)
        DIAL_APPS.forEach { (dialName, pkg) ->
            pool.submit {
                runCatching {
                    val req = okhttp3.Request.Builder().url("http://$ip:8008/apps/$dialName").get().build()
                    http.newCall(req).execute().use { resp ->
                        if (resp.isSuccessful) found.add(pkg)
                    }
                }
            }
        }
        pool.shutdown()
        pool.awaitTermination(1500, java.util.concurrent.TimeUnit.MILLISECONDS)
        return found.distinct()
    }

    private fun isPortOpen(ip: String, port: Int, timeoutMs: Int): Boolean = try {
        openBoundSocket(ip, port, timeoutMs).close()
        true
    } catch (_: Exception) {
        false
    }

    fun launchApp(appId: String): WebOsClient.Result {
        if (appId.contains("://")) {
            return sendPayload(ShieldProto.remoteAppLinkLaunch(appId))
        }
        if (deviceIp.isNotBlank() && isPortOpen(deviceIp, 5555, 250)) {
            val adbRes = adbClient.launchPackage(deviceIp, appId)
            if (adbRes is WebOsClient.Result.Success) return adbRes
        }
        val link = ShieldAdbClient.PACKAGE_TO_APPLINK[appId] ?: "market://launch?id=$appId"
        return sendPayload(ShieldProto.remoteAppLinkLaunch(link))
    }

    /**
     * Triggers Search on the Shield and waits for [ShieldProto.IncomingRemote.VoiceBegin] with a
     * voice session ID. If the Shield opens voice input, acknowledges the session so PCM audio can
     * be streamed via [sendVoiceChunk]; returns null if the current screen handled search without voice.
     */
    fun startVoiceSession(timeoutMs: Long = 2_500L): Int? {
        if (deviceIp.isBlank() || !ensureReady()) return null
        if ((negotiatedFeatures and ShieldProto.FEATURE_VOICE) == 0) {
            sendKey(ShieldProto.KEYCODE_SEARCH)
            return null
        }
        val latch = CountDownLatch(1)
        voiceSessionId = null
        voiceLatch = latch
        return try {
            writeFrameRaw(ShieldProto.remoteKeyInject(ShieldProto.KEYCODE_SEARCH))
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

    fun sendTextDelta(text: String): WebOsClient.Result {
        if (text.isEmpty()) return WebOsClient.Result.Success
        if (deviceIp.isBlank()) return WebOsClient.Result.Error("No Shield configured")
        if (!ensureReady()) return WebOsClient.Result.Error("Shield unreachable")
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
                WebOsClient.Result.Success
            } catch (e: Exception) {
                WebOsClient.Result.Error(e.message ?: "Failed to send text")
            }
        }
        return typeViaKeycodes(text)
    }

    fun sendBackspace(count: Int = 1): WebOsClient.Result {
        if (count <= 0) return WebOsClient.Result.Success
        var last: WebOsClient.Result = WebOsClient.Result.Success
        repeat(count) {
            last = sendKey(ShieldProto.KEYCODE_DEL)
            if (last !is WebOsClient.Result.Success) return last
        }
        return last
    }

    fun sendEnter(): WebOsClient.Result = sendKey(ShieldProto.KEYCODE_ENTER)

    fun typeViaKeycodes(text: String): WebOsClient.Result {
        if (deviceIp.isBlank()) return WebOsClient.Result.Error("No Shield configured")
        if (!ensureReady()) return WebOsClient.Result.Error("Shield unreachable")
        var sentAny = false
        for (c in text) {
            val code = ShieldProto.keyCodeForChar(c) ?: continue
            val res = sendKey(code)
            if (res !is WebOsClient.Result.Success) return res
            sentAny = true
        }
        return if (sentAny) WebOsClient.Result.Success else WebOsClient.Result.Error("Select a text field on your Shield first")
    }

    fun sendText(text: String): WebOsClient.TypeResult {
        if (text.isEmpty()) return WebOsClient.TypeResult.Typed
        return when (val r = sendTextDelta(text)) {
            is WebOsClient.Result.Success -> WebOsClient.TypeResult.Typed
            is WebOsClient.Result.NeedsPairing -> WebOsClient.TypeResult.NeedsPairing
            is WebOsClient.Result.Error -> WebOsClient.TypeResult.Failed(r.message)
        }
    }

    // ── Shortcuts storage (shared format with WebOsClient) ────────────────────

    fun saveShortcuts(apps: List<WebOsClient.TvApp>) {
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

    fun loadShortcuts(): List<WebOsClient.TvApp> {
        val raw = prefs.getString(TvStore.shortcutsKey(prefs), null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { i ->
                val obj = arr.getJSONObject(i)
                WebOsClient.TvApp(
                    id = obj.getString("id"),
                    title = obj.getString("title"),
                    iconUrl = obj.optString("iconUrl").takeIf { it.isNotEmpty() },
                )
            }
        }.getOrElse { emptyList() }
    }

    private fun openBoundSocket(ip: String, port: Int, timeoutMs: Int): java.net.Socket {
        val network = if (LanNetwork.isTethered(appContext, ip)) null else LanNetwork.get(appContext)
        val socket = network?.socketFactory?.createSocket() ?: java.net.Socket()
        socket.connect(InetSocketAddress(ip, port), timeoutMs)
        return socket
    }
}
