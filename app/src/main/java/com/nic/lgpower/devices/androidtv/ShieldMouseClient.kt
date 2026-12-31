package com.nic.lgpower.devices.androidtv

import android.content.Context
import android.util.Base64
import com.nic.lgpower.core.AppExecutors
import com.nic.lgpower.core.AppPrefs
import com.nic.lgpower.core.DevDiagnostics
import com.nic.lgpower.core.DeviceApp
import com.nic.lgpower.core.network.LanNetwork
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.PKCS8EncodedKeySpec
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.SSLSocket

/**
 * Native NVIDIA Shield TV companion protocol client (`_nv_shield_remote._tcp`, default TLS
 * port 8987). Handles virtual trackpad/mouse events, installed-app queries, direct package
 * launches, and key injection without Network Debugging (ADB).
 */
class ShieldMouseClient(context: Context) {

    companion object {
        @Volatile private var instance: ShieldMouseClient? = null

        fun peekInstance(): ShieldMouseClient? = instance

        fun getInstance(context: Context): ShieldMouseClient {
            return instance ?: synchronized(this) {
                instance ?: ShieldMouseClient(context.applicationContext).also { instance = it }
            }
        }
    }

    private class ResponseWaiter<T> {
        private val latch = CountDownLatch(1)
        @Volatile var value: T? = null
        fun complete(v: T) {
            value = v
            latch.countDown()
        }
        fun cancel() = latch.countDown()
        fun await(timeoutMs: Long): T? {
            latch.await(timeoutMs, TimeUnit.MILLISECONDS)
            return value
        }
    }

    private val appContext = context.applicationContext
    private val prefs = AppPrefs.get(appContext)

    private val sessionLock = Any()
    private val motionLock = Any()
    private val writeLock = Any()
    private val flushExecutor: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "shield-mouse-send").apply { isDaemon = true }
    }

    @Volatile private var activeIp = ""
    @Volatile private var socket: SSLSocket? = null
    @Volatile private var connectingSocket: SSLSocket? = null
    @Volatile private var outStream: OutputStream? = null
    @Volatile private var connecting = false
    @Volatile private var ready = false
    @Volatile private var pendingDx = 0
    @Volatile private var pendingDy = 0
    @Volatile private var flushScheduled = false
    @Volatile private var sessionGeneration = 0
    @Volatile private var disconnectGeneration = 0
    @Volatile private var keepAliveFuture: ScheduledFuture<*>? = null
    @Volatile private var retryFuture: ScheduledFuture<*>? = null
    @Volatile private var retryCount = 0
    @Volatile private var lastError: String? = null
    @Volatile private var mouseRangeSent = false
    @Volatile private var imeFieldActive = false
    @Volatile private var imeText = ""
    @Volatile private var imeOpenSeq = 0
    @Volatile private var lastImeSendAtMs = 0L

    private val requestLock = Any()
    private val readyWaiters = java.util.Collections.synchronizedList(ArrayList<CountDownLatch>())
    private val heldEvdevKeys = java.util.Collections.synchronizedSet(LinkedHashSet<Int>())
    private val appListWaiter = AtomicReference<ResponseWaiter<List<DeviceApp>>?>(null)
    private val appStartWaiter = AtomicReference<ResponseWaiter<Boolean>?>(null)
    private val cachedAppsByIp = ConcurrentHashMap<String, List<DeviceApp>>()

    // Active PIN pairing state
    @Volatile private var pinSocket: SSLSocket? = null
    @Volatile private var pinOut: OutputStream? = null
    @Volatile private var pinInp: InputStream? = null
    @Volatile private var pinIp = ""
    @Volatile private var pinServerFp = ""

    @Volatile var onReady: (() -> Unit)? = null
    @Volatile var onPairingNeeded: (() -> Unit)? = null
    @Volatile var onError: ((String) -> Unit)? = null
    private val connectionListeners = java.util.concurrent.CopyOnWriteArraySet<(Boolean) -> Unit>()
    private val pairingNeededListeners = java.util.concurrent.CopyOnWriteArraySet<(String, String?) -> Unit>()
    private val imeFocusListeners = java.util.concurrent.CopyOnWriteArraySet<(Boolean) -> Unit>()
    private val imeShowListeners = java.util.concurrent.CopyOnWriteArraySet<(String, String) -> Unit>()

    fun addConnectionListener(listener: (Boolean) -> Unit) {
        connectionListeners.add(listener)
    }

    fun removeConnectionListener(listener: (Boolean) -> Unit) {
        connectionListeners.remove(listener)
    }

    /**
     * Listener invoked when port 8987 requires pairing or re-pairing (missing/corrupt credentials,
     * Shield rejected stored cert, or Shield TLS certificate fingerprint changed).
     * `reason` is non-null when a specific human-readable cause (e.g. certificate change) applies.
     */
    fun addPairingNeededListener(listener: (ip: String, reason: String?) -> Unit) {
        pairingNeededListeners.add(listener)
    }

    fun removePairingNeededListener(listener: (ip: String, reason: String?) -> Unit) {
        pairingNeededListeners.remove(listener)
    }

    fun addImeFocusListener(listener: (Boolean) -> Unit) {
        imeFocusListeners.add(listener)
    }

    fun removeImeFocusListener(listener: (Boolean) -> Unit) {
        imeFocusListeners.remove(listener)
    }

    fun addImeShowListener(listener: (imeKey: String, value: String) -> Unit) {
        imeShowListeners.add(listener)
    }

    fun removeImeShowListener(listener: (imeKey: String, value: String) -> Unit) {
        imeShowListeners.remove(listener)
    }

    fun hasActiveImeField(ip: String = activeIp): Boolean =
        imeFieldActive && isReadyFor(ip)

    fun currentImeText(ip: String = activeIp): String =
        if (hasActiveImeField(ip)) imeText else ""

    fun currentImeSessionKey(): String = "nv:$imeOpenSeq"

    private fun notifyConnectionChanged(connected: Boolean) {
        connectionListeners.forEach { it(connected) }
    }

    private fun notifyPairingNeeded(ip: String, reason: String? = null) {
        onPairingNeeded?.invoke()
        pairingNeededListeners.forEach { it(ip, reason) }
    }

    fun isReady(): Boolean = ready && outStream != null

    fun isReadyFor(ip: String): Boolean = ready && outStream != null && ip.isNotBlank() && activeIp == ip

    fun isPaired(ip: String): Boolean =
        ip.isNotBlank() &&
            !prefs.getString(certKey(ip), null).isNullOrBlank() &&
            !prefs.getString(privKey(ip), null).isNullOrBlank()

    fun forgetPairing(ip: String) {
        if (ip.isBlank()) return
        prefs.edit()
            .remove(certKey(ip))
            .remove(privKey(ip))
            .remove(fpKey(ip))
            .apply()
        if (ip == activeIp) disconnect()
    }

    fun diagnosticStatus(targetIp: String = activeIp): String {
        val state = when {
            ready && outStream != null && socket?.isClosed == false -> "READY"
            connecting || connectingSocket != null -> "CONNECTING"
            else -> "CLOSED"
        }
        val ipShow = targetIp.ifBlank { activeIp }.ifBlank { "-" }
        val paired = targetIp.isNotBlank() && isPaired(targetIp)
        val errPart = lastError?.takeIf { state != "READY" }?.let { " err=$it" }.orEmpty()
        return "8987=$state ip=$ipShow paired=$paired imeActive=$imeFieldActive$errPart"
    }

    fun connectIfPaired(ip: String) {
        connectIfPaired(ip, waiter = null, resetRetries = true, expectedGen = null)
    }

    private fun connectIfPaired(
        ip: String,
        waiter: CountDownLatch?,
        resetRetries: Boolean = true,
        expectedGen: Int? = null,
    ) {
        if (ip.isBlank()) {
            waiter?.countDown()
            return
        }
        if (DevDiagnostics.isShield8987Blocked(prefs)) {
            DevDiagnostics.log("Shield8987", "connectIfPaired blocked by dev override (ip=$ip)")
            waiter?.countDown()
            return
        }
        if (!isPaired(ip)) {
            if (expectedGen == null) {
                activeIp = ip
                notifyPairingNeeded(ip, null)
            }
            waiter?.countDown()
            return
        }
        val gen: Int
        synchronized(sessionLock) {
            if (expectedGen != null &&
                (sessionGeneration != expectedGen || activeIp != ip || connecting || ready || connectionListeners.isEmpty())
            ) {
                waiter?.countDown()
                return
            }
            if (activeIp == ip && (connecting || (socket != null && socket?.isClosed == false))) {
                if (ready) {
                    waiter?.countDown()
                    onReady?.invoke()
                    notifyConnectionChanged(true)
                } else if (waiter != null) {
                    synchronized(readyWaiters) { readyWaiters.add(waiter) }
                }
                return
            }
            // Close any previous session FIRST so the new waiter is never prematurely woken.
            closeSessionLocked()
            if (resetRetries) retryCount = 0
            activeIp = ip
            connecting = true
            gen = ++sessionGeneration
            if (waiter != null) {
                synchronized(readyWaiters) { readyWaiters.add(waiter) }
            }
        }
        Thread({ runLiveSession(ip, gen) }, "shield-mouse-$gen").apply { isDaemon = true }.start()
    }

    fun ensureConnectedBlocking(ip: String, timeoutMs: Long = 5_000L): Boolean {
        if (ip.isBlank() || !isPaired(ip)) return false
        if (isReady() && activeIp == ip) return true
        val latch = CountDownLatch(1)
        connectIfPaired(ip, waiter = latch)
        return try {
            if (isReady() && activeIp == ip) return true
            latch.await(timeoutMs, TimeUnit.MILLISECONDS)
            isReady() && activeIp == ip
        } finally {
            synchronized(readyWaiters) { readyWaiters.remove(latch) }
        }
    }

    /**
     * Queries only the applications actually installed on the Shield at [ip].
     * Returns null if not paired or unreachable.
     */
    fun fetchInstalledApps(ip: String, timeoutMs: Long = 6_000L): List<DeviceApp>? {
        if (ip.isBlank() || !isPaired(ip)) return null
        val startDisconnectGen = disconnectGeneration
        synchronized(requestLock) {
            repeat(2) { attempt ->
                if (disconnectGeneration != startDisconnectGen) return null
                if (!ensureConnectedBlocking(ip)) return null
                if (disconnectGeneration != startDisconnectGen) return null
                val waiter = ResponseWaiter<List<DeviceApp>>()
                appListWaiter.set(waiter)
                if (!sendRaw(ShieldMouseProto.listAppsPacket())) {
                    appListWaiter.compareAndSet(waiter, null)
                    if (disconnectGeneration != startDisconnectGen || attempt == 1) return cachedAppsByIp[ip]
                    return@repeat
                }
                val result = waiter.await(timeoutMs)
                appListWaiter.compareAndSet(waiter, null)
                if (result != null) {
                    cachedAppsByIp[ip] = result
                    return result
                }
                if (disconnectGeneration != startDisconnectGen) return cachedAppsByIp[ip]
                if (attempt == 0) {
                    // Socket may have been half-open; force reconnect for the retry attempt.
                    synchronized(sessionLock) { closeSessionLocked() }
                } else {
                    return cachedAppsByIp[ip]
                }
            }
            return cachedAppsByIp[ip]
        }
    }

    /**
     * Launches [packageName] directly on the Shield via port 8987 SERVICE_APP.
     * Returns true if started, false if the Shield rejected the launch, or null if not paired/reachable.
     */
    fun launchApp(ip: String, packageName: String, timeoutMs: Long = 3_500L): Boolean? {
        if (ip.isBlank() || packageName.isBlank() || !isPaired(ip)) return null
        val startDisconnectGen = disconnectGeneration
        synchronized(requestLock) {
            repeat(2) { attempt ->
                if (disconnectGeneration != startDisconnectGen) return null
                if (!ensureConnectedBlocking(ip)) return null
                if (disconnectGeneration != startDisconnectGen) return null
                val waiter = ResponseWaiter<Boolean>()
                appStartWaiter.set(waiter)
                if (!sendRaw(ShieldMouseProto.startAppPacket(packageName))) {
                    appStartWaiter.compareAndSet(waiter, null)
                    if (disconnectGeneration != startDisconnectGen || attempt == 1) return null
                    return@repeat
                }
                val started = waiter.await(timeoutMs)
                appStartWaiter.compareAndSet(waiter, null)
                if (started != null) return started
                if (disconnectGeneration != startDisconnectGen) return null
                if (attempt == 0) {
                    synchronized(sessionLock) { closeSessionLocked() }
                } else {
                    return null
                }
            }
            return null
        }
    }

    fun sendKeyState(ip: String, evdevCode: Int, down: Boolean): Boolean {
        if (ip.isBlank() || !isPaired(ip)) return false
        if (!down) {
            val wasHeld = heldEvdevKeys.remove(evdevCode)
            if (!isReady() || activeIp != ip) {
                // Reconnect once if a held key's release arrived after an idle drop so uinput
                // does not keep a latched press across socket teardown or subsequent taps.
                return !wasHeld ||
                    !ensureConnectedBlocking(ip, timeoutMs = 1_500L) ||
                    sendRaw(ShieldMouseProto.keyPacket(evdevCode, ShieldMouseProto.STATE_UP))
            }
            return sendRaw(ShieldMouseProto.keyPacket(evdevCode, ShieldMouseProto.STATE_UP))
        }
        repeat(2) { attempt ->
            if (!ensureConnectedBlocking(ip, timeoutMs = 2_000L)) return false
            if (sendRaw(ShieldMouseProto.keyPacket(evdevCode, ShieldMouseProto.STATE_DOWN))) {
                heldEvdevKeys.add(evdevCode)
                return true
            }
            if (attempt == 1) return false
        }
        return false
    }

    fun sendKeyTap(ip: String, evdevCode: Int): Boolean {
        if (ip.isBlank() || !isPaired(ip)) return false
        repeat(2) { attempt ->
            if (!ensureConnectedBlocking(ip, timeoutMs = 2_000L)) return false
            val downOk = sendRaw(ShieldMouseProto.keyPacket(evdevCode, ShieldMouseProto.STATE_DOWN))
            if (!downOk) {
                if (attempt == 1) return false
                return@repeat
            }
            runCatching { Thread.sleep(35L) }
            val upOk = sendRaw(ShieldMouseProto.keyPacket(evdevCode, ShieldMouseProto.STATE_UP))
            if (upOk) return true
            if (attempt == 1) return false
        }
        return false
    }

    fun releaseAllHeldKeys() {
        val pending = synchronized(heldEvdevKeys) {
            heldEvdevKeys.toList().also { heldEvdevKeys.clear() }
        }
        if (pending.isEmpty() || !isReady()) return
        pending.forEach { code ->
            sendRaw(ShieldMouseProto.keyPacket(code, ShieldMouseProto.STATE_UP))
        }
    }

    fun sendMenuKey(ip: String = activeIp): Boolean =
        sendKeyTap(ip, ShieldMouseProto.KEY_EVDEV_MENU)

    /** Commits [text] into the active Shield text field via native SERVICE_IME (1004). */
    fun sendImeCommitText(ip: String, text: String): Boolean {
        if (ip.isBlank() || text.isEmpty() || !isPaired(ip)) return false
        lastImeSendAtMs = System.currentTimeMillis()
        repeat(2) { attempt ->
            if (!ensureConnectedBlocking(ip, timeoutMs = 2_000L)) return false
            if (sendRaw(ShieldMouseProto.imeCommitTextPacket(text))) {
                imeText += text
                return true
            }
            if (attempt == 1) return false
        }
        return false
    }

    /** Replaces the active Shield text buffer and cursor via native SERVICE_IME (1004). */
    fun sendImeSetText(
        ip: String,
        text: String,
        selStart: Int = text.length,
        selEnd: Int = text.length,
    ): Boolean {
        if (ip.isBlank() || !isPaired(ip)) return false
        lastImeSendAtMs = System.currentTimeMillis()
        repeat(2) { attempt ->
            if (!ensureConnectedBlocking(ip, timeoutMs = 2_000L)) return false
            if (sendRaw(ShieldMouseProto.imeSetTextPacket(text, selStart, selEnd))) {
                imeText = text
                return true
            }
            if (attempt == 1) return false
        }
        return false
    }

    fun sendImeBackspace(ip: String): Boolean =
        sendKeyTap(ip, ShieldMouseProto.KEY_EVDEV_BACKSPACE)

    fun sendImeSubmit(ip: String): Boolean {
        if (ip.isBlank() || !isPaired(ip)) return false
        repeat(2) { attempt ->
            if (!ensureConnectedBlocking(ip, timeoutMs = 2_000L)) return false
            if (sendRaw(ShieldMouseProto.submitKeyPacket())) return true
            if (attempt == 1) return false
        }
        return false
    }

    fun disconnect() {
        val hadSock = socket != null || connectingSocket != null
        synchronized(sessionLock) {
            disconnectGeneration++
            sessionGeneration++
            retryCount = 0
            closeSessionLocked()
        }
        if (hadSock) {
            DevDiagnostics.log("Shield8987", "disconnect gen=$disconnectGeneration ip=${activeIp.ifBlank { "-" }}")
        }
        val oldPin = pinSocket
        pinSocket = null
        pinOut = null
        pinInp = null
        if (oldPin != null) {
            AppExecutors.io { runCatching { oldPin.close() } }
        }
    }

    fun startPairing(
        ip: String,
        onPinShown: () -> Unit,
        onPaired: () -> Unit,
        onFailed: (String) -> Unit,
    ) {
        if (ip.isBlank()) {
            onFailed("No Shield IP configured")
            return
        }
        activeIp = ip
        disconnect()
        Thread({
            var sock: SSLSocket? = null
            try {
                val bootstrap = ShieldCert.generateSelfSigned(ShieldCert.clientCommonName(prefs))
                val serverCertRef = AtomicReference<X509Certificate?>(null)
                val ctx = ShieldCert.sslContext(bootstrap) { serverCertRef.set(it) }
                val port = prefs.getInt(portKey(ip), ShieldMouseProto.DEFAULT_PORT)
                val raw = openBoundSocket(ip, port, timeoutMs = 6_000)
                val ssl = try {
                    ctx.socketFactory.createSocket(raw, ip, port, true) as SSLSocket
                } catch (e: Exception) {
                    runCatching { raw.close() }
                    throw e
                }
                sock = ssl
                ssl.soTimeout = 15_000
                ssl.useClientMode = true
                ssl.startHandshake()
                val serverCert = (serverCertRef.get()
                    ?: sock.session.peerCertificates.firstOrNull() as? X509Certificate)
                    ?: throw IllegalStateException("Shield did not present a certificate")
                val serverFp = ShieldCert.certFingerprint(serverCert)

                val out = sock.outputStream
                val inp = sock.inputStream
                ShieldMouseProto.writePacket(out, ShieldMouseProto.helloPacket(name = ShieldCert.clientDisplayName(prefs)))
                waitForAuth(inp, ShieldMouseProto.AUTH_ACCESS)

                ShieldMouseProto.writePacket(out, ShieldMouseProto.requestPinPacket())
                waitForAuth(inp, ShieldMouseProto.AUTH_PIN_CHALLENGE)

                pinSocket = sock
                pinOut = out
                pinInp = inp
                pinIp = ip
                pinServerFp = serverFp
                onPinShown()
            } catch (e: Exception) {
                runCatching { sock?.close() }
                onFailed(e.message ?: "Could not connect to Shield mouse service (port ${ShieldMouseProto.DEFAULT_PORT})")
            }
        }, "shield-mouse-pair").apply { isDaemon = true }.start()
    }

    fun submitPin(
        pinCode: String,
        onSuccess: () -> Unit,
        onFailed: (String) -> Unit,
    ) {
        val clean = pinCode.trim()
        if (clean.isEmpty() || clean.length > 16 || !clean.all { it.isLetterOrDigit() }) {
            onFailed("Enter the PIN shown on your Shield")
            return
        }
        val sock = pinSocket
        val out = pinOut
        val inp = pinInp
        val ip = pinIp
        val serverFp = pinServerFp
        if (sock == null || out == null || inp == null || ip.isBlank()) {
            onFailed("Pairing session expired — try again")
            return
        }
        Thread({
            try {
                val deviceHex = ByteArray(8).also { SecureRandom().nextBytes(it) }
                    .joinToString("") { "%02x".format(it) }
                ShieldMouseProto.writePacket(out, ShieldMouseProto.submitPinPacket(clean, deviceHex))
                val detail = waitForAuth(inp, ShieldMouseProto.AUTH_PAIR_RESULT)
                val res = ShieldMouseProto.parsePairResult(detail)
                if (res.result != ShieldMouseProto.PAIR_OK || res.keyDer.isEmpty() || res.certDer.isEmpty()) {
                    throw IllegalStateException("Shield rejected the PIN — try again")
                }
                prefs.edit()
                    .putString(certKey(ip), Base64.encodeToString(res.certDer, Base64.NO_WRAP))
                    .putString(privKey(ip), Base64.encodeToString(res.keyDer, Base64.NO_WRAP))
                    .putString(fpKey(ip), serverFp)
                    .apply()
                runCatching { sock.close() }
                pinSocket = null
                pinOut = null
                pinInp = null
                connectIfPaired(ip)
                onSuccess()
            } catch (e: Exception) {
                runCatching { sock.close() }
                pinSocket = null
                pinOut = null
                pinInp = null
                onFailed(e.message ?: "Pairing failed")
            }
        }, "shield-mouse-pin").apply { isDaemon = true }.start()
    }

    fun move(dx: Int, dy: Int) {
        if (!isReady() || (dx == 0 && dy == 0)) return
        synchronized(motionLock) {
            pendingDx = (pendingDx + dx).coerceIn(-32767, 32767)
            pendingDy = (pendingDy + dy).coerceIn(-32767, 32767)
            if (!flushScheduled) {
                flushScheduled = true
                flushExecutor.schedule({ flushMotion() }, 8, TimeUnit.MILLISECONDS)
            }
        }
    }

    fun button(buttonCode: Int, down: Boolean) {
        if (!isReady()) return
        flushMotionImmediate()
        val state = if (down) ShieldMouseProto.STATE_DOWN else ShieldMouseProto.STATE_UP
        flushExecutor.execute {
            ensureMouseRange()
            sendRaw(ShieldMouseProto.mousePacket(ShieldMouseProto.INPUT_BUTTON, buttonCode, state = state))
        }
    }

    fun click(buttonCode: Int) {
        if (!isReady()) return
        flushMotionImmediate()
        flushExecutor.execute {
            ensureMouseRange()
            sendRaw(ShieldMouseProto.mousePacket(ShieldMouseProto.INPUT_BUTTON, buttonCode, state = ShieldMouseProto.STATE_DOWN))
            sendRaw(ShieldMouseProto.mousePacket(ShieldMouseProto.INPUT_BUTTON, buttonCode, state = ShieldMouseProto.STATE_UP))
        }
    }

    fun scroll(wheelY: Int) {
        if (!isReady() || wheelY == 0) return
        flushMotionImmediate()
        flushExecutor.execute {
            ensureMouseRange()
            sendRaw(ShieldMouseProto.mousePacket(ShieldMouseProto.INPUT_WHEEL, 0, wheelY.coerceIn(-127, 127)))
        }
    }

    private fun ensureMouseRange() {
        if (mouseRangeSent || !isReady()) return
        if (sendRaw(
                ShieldMouseProto.mousePacket(
                    ShieldMouseProto.INPUT_RELATIVE,
                    -127,
                    127,
                    request = ShieldMouseProto.MOUSE_SET_RANGE,
                )
            )
        ) {
            mouseRangeSent = true
        }
    }

    private fun flushMotionImmediate() {
        flushExecutor.execute { flushMotion() }
    }

    private fun flushMotion() {
        var totalDx: Int
        var totalDy: Int
        synchronized(motionLock) {
            flushScheduled = false
            totalDx = pendingDx
            totalDy = pendingDy
            pendingDx = 0
            pendingDy = 0
        }
        if (totalDx == 0 && totalDy == 0) return
        ensureMouseRange()
        while (totalDx != 0 || totalDy != 0) {
            val stepX = totalDx.coerceIn(-127, 127)
            val stepY = totalDy.coerceIn(-127, 127)
            totalDx -= stepX
            totalDy -= stepY
            if (!sendRaw(ShieldMouseProto.mousePacket(ShieldMouseProto.INPUT_RELATIVE, stepX, stepY))) {
                break
            }
        }
    }

    private fun sendRaw(packet: ByteArray): Boolean {
        val sock = socket
        val out = outStream ?: return false
        return try {
            synchronized(writeLock) {
                ShieldMouseProto.writePacket(out, packet)
            }
            true
        } catch (e: Exception) {
            val closedActive: Boolean
            val ipToRetry: String
            synchronized(sessionLock) {
                if (socket === sock) {
                    lastError = e.message ?: e::class.java.simpleName
                    ipToRetry = activeIp
                    closeSessionLocked()
                    closedActive = true
                } else {
                    ipToRetry = ""
                    closedActive = false
                }
            }
            if (closedActive) {
                val msg = e.message ?: e::class.java.simpleName
                android.util.Log.w("ShieldMouse", "8987 write failed ($ipToRetry): $msg")
                DevDiagnostics.log("Shield8987", "write failed ip=$ipToRetry err=$msg")
            }
            false
        }
    }

    private fun scheduleAutoRetryIfWatched(ip: String, failedGen: Int) {
        if (ip.isBlank() || connectionListeners.isEmpty()) return
        if (DevDiagnostics.isShield8987Blocked(prefs) || !isPaired(ip)) return
        val delayMs: Long
        val attempt: Int
        synchronized(sessionLock) {
            if (sessionGeneration != failedGen || activeIp != ip || connecting || ready) return
            if (retryFuture?.let { !it.isDone && !it.isCancelled } == true) return
            if (retryCount >= 3) return
            delayMs = (1_500L shl retryCount).coerceAtMost(6_000L)
            attempt = ++retryCount
            retryFuture?.cancel(false)
            retryFuture = flushExecutor.schedule(
                {
                    connectIfPaired(ip, waiter = null, resetRetries = false, expectedGen = failedGen)
                },
                delayMs,
                TimeUnit.MILLISECONDS,
            )
        }
        DevDiagnostics.log("Shield8987", "retry #$attempt in ${delayMs}ms ip=$ip")
    }

    private fun runLiveSession(ip: String, gen: Int) {
        var sock: SSLSocket? = null
        var shouldRetry = false
        try {
            val identity = loadIdentity(ip) ?: run {
                val err = "Stored Shield trackpad credentials invalid — re-pair trackpad"
                lastError = err
                android.util.Log.w("ShieldMouse", "8987 $err (ip=$ip)")
                DevDiagnostics.log("Shield8987", "identity invalid ip=$ip; clearing prefs")
                prefs.edit()
                    .remove(certKey(ip))
                    .remove(privKey(ip))
                    .remove(fpKey(ip))
                    .apply()
                notifyPairingNeeded(ip, err)
                return
            }
            val expectedFp = prefs.getString(fpKey(ip), null)
            val serverCertRef = AtomicReference<X509Certificate?>(null)
            val ctx = ShieldCert.sslContext(identity) { serverCertRef.set(it) }
            val port = prefs.getInt(portKey(ip), ShieldMouseProto.DEFAULT_PORT)
            val raw = openBoundSocket(ip, port, timeoutMs = 4_000)
            val ssl = try {
                ctx.socketFactory.createSocket(raw, ip, port, true) as SSLSocket
            } catch (e: Exception) {
                runCatching { raw.close() }
                throw e
            }
            sock = ssl
            synchronized(sessionLock) {
                if (sessionGeneration != gen) {
                    runCatching { ssl.close() }
                    return
                }
                connectingSocket = ssl
            }
            ssl.tcpNoDelay = true
            ssl.keepAlive = true
            ssl.soTimeout = 4_000
            ssl.useClientMode = true
            ssl.startHandshake()
            val serverCert = (serverCertRef.get()
                ?: sock.session.peerCertificates.firstOrNull() as? X509Certificate)
                ?: throw IllegalStateException("Shield did not present a certificate")
            val fp = ShieldCert.certFingerprint(serverCert)
            if (!expectedFp.isNullOrBlank() && !MessageDigest.isEqual(
                    expectedFp.toByteArray(Charsets.US_ASCII),
                    fp.toByteArray(Charsets.US_ASCII),
                )
            ) {
                val err = "Shield trackpad certificate changed — re-pair trackpad"
                lastError = err
                android.util.Log.w("ShieldMouse", "8987 cert fingerprint mismatch ip=$ip")
                DevDiagnostics.log("Shield8987", "cert mismatch ip=$ip; re-pair required")
                runCatching { sock.close() }
                onError?.invoke(err)
                notifyPairingNeeded(ip, err)
                return
            }

            val out = sock.outputStream
            val inp = sock.inputStream
            ShieldMouseProto.writePacket(out, ShieldMouseProto.helloPacket(name = ShieldCert.clientDisplayName(prefs)))
            val accessDetail = waitForAuth(inp, ShieldMouseProto.AUTH_ACCESS)
            sock.soTimeout = 0
            val level = ShieldMouseProto.parseAccessLevel(accessDetail)
            if (level != ShieldMouseProto.ACCESS_GRANTED) {
                val err = "Shield trackpad access denied (level=$level) — re-pair trackpad"
                lastError = err
                android.util.Log.w("ShieldMouse", "8987 $err (ip=$ip)")
                DevDiagnostics.log("Shield8987", "auth denied level=$level ip=$ip; clearing prefs")
                prefs.edit()
                    .remove(certKey(ip))
                    .remove(privKey(ip))
                    .remove(fpKey(ip))
                    .apply()
                runCatching { sock.close() }
                notifyPairingNeeded(ip, err)
                return
            }

            synchronized(sessionLock) {
                if (connectingSocket === sock) connectingSocket = null
                if (sessionGeneration != gen) {
                    runCatching { sock.close() }
                    return
                }
                socket = sock
                outStream = out
                mouseRangeSent = false
                connecting = false
                ready = true
                retryCount = 0
                lastError = null
                retryFuture?.cancel(false)
                retryFuture = null
                keepAliveFuture?.cancel(false)
                keepAliveFuture = flushExecutor.scheduleWithFixedDelay(
                    {
                        if (sessionGeneration == gen && isReady()) {
                            sendRaw(ShieldMouseProto.keepAlivePacket())
                        }
                    },
                    20L,
                    20L,
                    TimeUnit.SECONDS,
                )
            }
            synchronized(readyWaiters) {
                readyWaiters.forEach { it.countDown() }
            }
            onReady?.invoke()
            notifyConnectionChanged(true)
            // Do NOT send imeQueryStatePacket() (08ec0712020806) on connect: NVIDIA's BeyonderServer
            // immediately switches Shield's system default_input_method to BeyonderIME ("Use the
            // keyboard on your mobile device") and never restores Gboard on disconnect. The stock
            // NVIDIA SHIELD TV app never sends 08ec07 on connect either.
            DevDiagnostics.log("Shield8987", "connected ip=$ip")

            while (true) {
                val (service, body) = ShieldMouseProto.readPacket(inp)
                when (service) {
                    ShieldMouseProto.SERVICE_AUTH -> {
                        val auth = ShieldMouseProto.parseAuth(body)
                        if (auth.command == ShieldMouseProto.AUTH_ACCESS &&
                            ShieldMouseProto.parseAccessLevel(auth.detail) != ShieldMouseProto.ACCESS_GRANTED
                        ) {
                            val err = "Shield revoked trackpad session — re-pair trackpad"
                            lastError = err
                            android.util.Log.w("ShieldMouse", "8987 $err (ip=$ip)")
                            DevDiagnostics.log("Shield8987", "auth revoked mid-session ip=$ip; clearing prefs")
                            prefs.edit()
                                .remove(certKey(ip))
                                .remove(privKey(ip))
                                .remove(fpKey(ip))
                                .apply()
                            notifyPairingNeeded(ip, err)
                            break
                        }
                    }
                    ShieldMouseProto.SERVICE_IME -> {
                        val ev = ShieldMouseProto.parseImeMessage(body)
                        val evName = when (ev) {
                            is ShieldMouseProto.ImeEvent.Show -> "Show"
                            is ShieldMouseProto.ImeEvent.TextUpdate -> "TextUpdate"
                            is ShieldMouseProto.ImeEvent.Inactive -> "Inactive"
                            is ShieldMouseProto.ImeEvent.Ack -> "Ack"
                            is ShieldMouseProto.ImeEvent.Other -> "Other"
                        }
                        val fieldSummary = ShieldProto.parseFields(body)
                            .joinToString(",") { "${it.number}:${it.wireType}" }
                        android.util.Log.d(
                            "TVPowerIme",
                            "8987 SERVICE_IME fields=[$fieldSummary] ev=$evName active=$imeFieldActive",
                        )
                        DevDiagnostics.log(
                            "Shield8987",
                            "SERVICE_IME ev=$evName fields=[$fieldSummary] active=$imeFieldActive",
                        )
                        when (ev) {
                            is ShieldMouseProto.ImeEvent.Show -> {
                                val wasActive = imeFieldActive
                                imeFieldActive = true
                                imeText = ev.text
                                val fresh = !wasActive ||
                                    (System.currentTimeMillis() - lastImeSendAtMs > 600L)
                                if (fresh) imeOpenSeq++
                                imeFocusListeners.forEach { it(true) }
                                if (fresh) {
                                    val key = currentImeSessionKey()
                                    imeShowListeners.forEach { it(key, imeText) }
                                }
                            }
                            is ShieldMouseProto.ImeEvent.TextUpdate -> {
                                val wasActive = imeFieldActive
                                imeFieldActive = true
                                imeText = ev.text
                                val fresh = !wasActive &&
                                    (System.currentTimeMillis() - lastImeSendAtMs > 600L)
                                if (fresh) imeOpenSeq++
                                imeFocusListeners.forEach { it(true) }
                                if (fresh) {
                                    val key = currentImeSessionKey()
                                    imeShowListeners.forEach { it(key, imeText) }
                                }
                            }
                            is ShieldMouseProto.ImeEvent.Inactive -> {
                                if (imeFieldActive) {
                                    imeFieldActive = false
                                    imeText = ""
                                    imeFocusListeners.forEach { it(false) }
                                }
                            }
                            is ShieldMouseProto.ImeEvent.Ack,
                            is ShieldMouseProto.ImeEvent.Other -> Unit
                        }
                    }
                    ShieldMouseProto.SERVICE_APP -> {
                        when (val resp = ShieldMouseProto.parseAppResponse(body)) {
                            is ShieldMouseProto.AppResponse.AppList -> appListWaiter.getAndSet(null)?.complete(resp.apps)
                            is ShieldMouseProto.AppResponse.StartResult -> appStartWaiter.getAndSet(null)?.complete(resp.success)
                            is ShieldMouseProto.AppResponse.Other -> Unit
                        }
                    }
                    else -> {
                        val fieldSummary = ShieldProto.parseFields(body)
                            .joinToString(",") { "${it.number}:${it.wireType}" }
                        android.util.Log.d(
                            "TVPowerIme",
                            "8987 svc=$service len=${body.size} fields=[$fieldSummary]",
                        )
                        DevDiagnostics.log(
                            "Shield8987",
                            "rx svc=$service len=${body.size} fields=[$fieldSummary]",
                        )
                    }
                }
            }
        } catch (e: Exception) {
            if (sessionGeneration == gen) {
                val msg = e.message ?: e::class.java.simpleName
                lastError = msg
                android.util.Log.w("ShieldMouse", "8987 session error ip=$ip: $msg")
                DevDiagnostics.log("Shield8987", "error ip=$ip: $msg")
                onError?.invoke(msg)
                shouldRetry = true
            }
        } finally {
            synchronized(sessionLock) {
                if (connectingSocket === sock) connectingSocket = null
                if (sessionGeneration == gen) {
                    closeSessionLocked()
                }
            }
            if (sock !== socket) runCatching { sock?.close() }
            if (shouldRetry) {
                scheduleAutoRetryIfWatched(ip, gen)
            }
        }
    }

    private fun closeSessionLocked() {
        keepAliveFuture?.cancel(false)
        keepAliveFuture = null
        retryFuture?.cancel(false)
        retryFuture = null
        val wasReady = ready
        val wasImeActive = imeFieldActive
        mouseRangeSent = false
        imeFieldActive = false
        imeText = ""
        connecting = false
        ready = false
        outStream = null
        val oldSocket = socket
        val oldConnecting = connectingSocket
        socket = null
        connectingSocket = null
        synchronized(readyWaiters) {
            readyWaiters.forEach { it.countDown() }
        }
        appListWaiter.getAndSet(null)?.cancel()
        appStartWaiter.getAndSet(null)?.cancel()
        heldEvdevKeys.clear()
        synchronized(motionLock) {
            pendingDx = 0
            pendingDy = 0
            flushScheduled = false
        }
        if (wasImeActive) {
            imeFocusListeners.forEach { it(false) }
        }
        if (wasReady) {
            notifyConnectionChanged(false)
        }
        if (oldSocket != null || oldConnecting != null) {
            AppExecutors.io {
                if (oldSocket != null) runCatching { oldSocket.close() }
                if (oldConnecting != null && oldConnecting !== oldSocket) {
                    runCatching { oldConnecting.close() }
                }
            }
        }
    }

    private fun loadIdentity(ip: String): ShieldCert.Identity? {
        val certB64 = prefs.getString(certKey(ip), null) ?: return null
        val keyB64 = prefs.getString(privKey(ip), null) ?: return null
        return runCatching {
            val certDer = Base64.decode(certB64, Base64.NO_WRAP)
            val keyDer = Base64.decode(keyB64, Base64.NO_WRAP)
            val cert = CertificateFactory.getInstance("X.509")
                .generateCertificate(ByteArrayInputStream(certDer)) as X509Certificate
            val priv = KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(keyDer))
            ShieldCert.Identity(priv, cert)
        }.getOrNull()
    }

    private fun waitForAuth(inp: InputStream, expectedCommand: Int): ByteArray {
        val deadline = System.currentTimeMillis() + 90_000L
        while (System.currentTimeMillis() < deadline) {
            val (service, body) = ShieldMouseProto.readPacket(inp, deadlineMs = deadline)
            if (service == ShieldMouseProto.SERVICE_AUTH) {
                val auth = ShieldMouseProto.parseAuth(body)
                if (auth.command == expectedCommand) return auth.detail
            }
        }
        throw IllegalStateException("Timed out waiting for Shield auth response")
    }

    private fun openBoundSocket(ip: String, port: Int, timeoutMs: Int): Socket {
        if (!com.nic.lgpower.core.network.LanHostValidator.isPrivateLanHost(ip)) {
            throw java.io.IOException("Refused non-LAN host: $ip")
        }
        val network = LanNetwork.networkForTarget(appContext, ip)
        val s = network?.socketFactory?.createSocket() ?: Socket()
        try {
            s.connect(InetSocketAddress(ip, port), timeoutMs)
            return s
        } catch (t: Throwable) {
            runCatching { s.close() }
            throw t
        }
    }

    private fun certKey(ip: String) = "shield_mouse_cert_$ip"
    private fun privKey(ip: String) = "shield_mouse_key_$ip"
    private fun fpKey(ip: String) = "shield_mouse_fp_$ip"
    private fun portKey(ip: String) = "shield_mouse_port_$ip"
}
