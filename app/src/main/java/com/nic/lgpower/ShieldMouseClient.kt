package com.nic.lgpower

import android.content.Context
import android.util.Base64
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
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.SSLSocket

/**
 * Native NVIDIA Shield TV virtual mouse/trackpad client (`_nv_shield_remote._tcp`, default TLS
 * port 8987). Drives the Shield's hardware cursor directly with relative motion, left/right mouse
 * buttons, and scroll-wheel events.
 */
class ShieldMouseClient(context: Context) {

    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences("webos", Context.MODE_PRIVATE)

    private val sessionLock = Any()
    private val sendLock = Any()
    private val flushExecutor: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "shield-mouse-send").apply { isDaemon = true }
    }

    @Volatile private var activeIp = ""
    @Volatile private var socket: SSLSocket? = null
    @Volatile private var outStream: OutputStream? = null
    @Volatile private var ready = false
    @Volatile private var pendingDx = 0
    @Volatile private var pendingDy = 0
    @Volatile private var flushScheduled = false
    @Volatile private var sessionGeneration = 0

    // Active PIN pairing state
    @Volatile private var pinSocket: SSLSocket? = null
    @Volatile private var pinOut: OutputStream? = null
    @Volatile private var pinInp: InputStream? = null
    @Volatile private var pinIp = ""
    @Volatile private var pinServerFp = ""

    @Volatile var onReady: (() -> Unit)? = null
    @Volatile var onPairingNeeded: (() -> Unit)? = null
    @Volatile var onError: ((String) -> Unit)? = null

    fun isReady(): Boolean = ready && outStream != null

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

    fun connectIfPaired(ip: String) {
        if (ip.isBlank()) return
        activeIp = ip
        if (isReady() && activeIp == ip) {
            onReady?.invoke()
            return
        }
        if (!isPaired(ip)) {
            onPairingNeeded?.invoke()
            return
        }
        val gen: Int
        synchronized(sessionLock) {
            if (ready && socket != null && socket?.isClosed == false && activeIp == ip) return
            closeSessionLocked()
            gen = ++sessionGeneration
        }
        Thread({ runLiveSession(ip, gen) }, "shield-mouse-$gen").start()
    }

    fun disconnect() {
        synchronized(sessionLock) {
            sessionGeneration++
            closeSessionLocked()
        }
        runCatching { pinSocket?.close() }
        pinSocket = null
        pinOut = null
        pinInp = null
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
                val bootstrap = ShieldCert.generateSelfSigned("TV Power")
                val serverCertRef = AtomicReference<X509Certificate?>(null)
                val ctx = ShieldCert.sslContext(bootstrap) { serverCertRef.set(it) }
                val port = prefs.getInt(portKey(ip), ShieldMouseProto.DEFAULT_PORT)
                val raw = openBoundSocket(ip, port, timeoutMs = 6_000)
                sock = (ctx.socketFactory.createSocket(raw, ip, port, true) as SSLSocket).apply {
                    soTimeout = 15_000
                    useClientMode = true
                    startHandshake()
                }
                val serverCert = (serverCertRef.get()
                    ?: sock.session.peerCertificates.firstOrNull() as? X509Certificate)
                    ?: throw IllegalStateException("Shield did not present a certificate")
                val serverFp = ShieldCert.certFingerprint(serverCert)

                val out = sock.outputStream
                val inp = sock.inputStream
                ShieldMouseProto.writePacket(out, ShieldMouseProto.helloPacket())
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
        }, "shield-mouse-pair").start()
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
        }, "shield-mouse-pin").start()
    }

    fun move(dx: Int, dy: Int) {
        if (!isReady() || (dx == 0 && dy == 0)) return
        synchronized(sendLock) {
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
            sendRaw(ShieldMouseProto.mousePacket(ShieldMouseProto.INPUT_BUTTON, buttonCode, state = state))
        }
    }

    fun click(buttonCode: Int) {
        if (!isReady()) return
        flushMotionImmediate()
        flushExecutor.execute {
            sendRaw(ShieldMouseProto.mousePacket(ShieldMouseProto.INPUT_BUTTON, buttonCode, state = ShieldMouseProto.STATE_DOWN))
            sendRaw(ShieldMouseProto.mousePacket(ShieldMouseProto.INPUT_BUTTON, buttonCode, state = ShieldMouseProto.STATE_UP))
        }
    }

    fun scroll(wheelY: Int) {
        if (!isReady() || wheelY == 0) return
        flushMotionImmediate()
        flushExecutor.execute {
            sendRaw(ShieldMouseProto.mousePacket(ShieldMouseProto.INPUT_WHEEL, 0, wheelY.coerceIn(-127, 127)))
        }
    }

    private fun flushMotionImmediate() {
        flushExecutor.execute { flushMotion() }
    }

    private fun flushMotion() {
        var totalDx: Int
        var totalDy: Int
        synchronized(sendLock) {
            flushScheduled = false
            totalDx = pendingDx
            totalDy = pendingDy
            pendingDx = 0
            pendingDy = 0
        }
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
        val out = outStream ?: return false
        return try {
            synchronized(sendLock) {
                ShieldMouseProto.writePacket(out, packet)
            }
            true
        } catch (_: Exception) {
            synchronized(sessionLock) { closeSessionLocked() }
            false
        }
    }

    private fun runLiveSession(ip: String, gen: Int) {
        var sock: SSLSocket? = null
        try {
            val identity = loadIdentity(ip) ?: run {
                onPairingNeeded?.invoke()
                return
            }
            val expectedFp = prefs.getString(fpKey(ip), null)
            val serverCertRef = AtomicReference<X509Certificate?>(null)
            val ctx = ShieldCert.sslContext(identity) { serverCertRef.set(it) }
            val port = prefs.getInt(portKey(ip), ShieldMouseProto.DEFAULT_PORT)
            val raw = openBoundSocket(ip, port, timeoutMs = 4_000)
            sock = (ctx.socketFactory.createSocket(raw, ip, port, true) as SSLSocket).apply {
                tcpNoDelay = true
                soTimeout = 10_000
                useClientMode = true
                startHandshake()
                soTimeout = 0
            }
            val serverCert = (serverCertRef.get()
                ?: sock.session.peerCertificates.firstOrNull() as? X509Certificate)
                ?: throw IllegalStateException("Shield did not present a certificate")
            val fp = ShieldCert.certFingerprint(serverCert)
            if (!expectedFp.isNullOrBlank() && !MessageDigest.isEqual(
                    expectedFp.toByteArray(Charsets.US_ASCII),
                    fp.toByteArray(Charsets.US_ASCII),
                )
            ) {
                throw IllegalStateException("Shield trackpad certificate changed — re-pair trackpad")
            }

            val out = sock.outputStream
            val inp = sock.inputStream
            ShieldMouseProto.writePacket(out, ShieldMouseProto.helloPacket())
            val accessDetail = waitForAuth(inp, ShieldMouseProto.AUTH_ACCESS)
            val level = ShieldMouseProto.parseAccessLevel(accessDetail)
            if (level != ShieldMouseProto.ACCESS_GRANTED) {
                runCatching { sock.close() }
                onPairingNeeded?.invoke()
                return
            }

            ShieldMouseProto.writePacket(
                out,
                ShieldMouseProto.mousePacket(
                    ShieldMouseProto.INPUT_RELATIVE,
                    -127,
                    127,
                    request = ShieldMouseProto.MOUSE_SET_RANGE,
                )
            )

            synchronized(sessionLock) {
                if (sessionGeneration != gen) {
                    runCatching { sock.close() }
                    return
                }
                socket = sock
                outStream = out
                ready = true
            }
            onReady?.invoke()

            while (true) {
                val (service, body) = ShieldMouseProto.readPacket(inp)
                if (service == ShieldMouseProto.SERVICE_AUTH) {
                    val auth = ShieldMouseProto.parseAuth(body)
                    if (auth.command == ShieldMouseProto.AUTH_ACCESS &&
                        ShieldMouseProto.parseAccessLevel(auth.detail) != ShieldMouseProto.ACCESS_GRANTED
                    ) {
                        onPairingNeeded?.invoke()
                        break
                    }
                }
            }
        } catch (e: Exception) {
            synchronized(sessionLock) {
                if (socket === sock) closeSessionLocked()
            }
            if (sessionGeneration == gen) {
                onError?.invoke(e.message ?: "Shield trackpad disconnected")
            }
        } finally {
            synchronized(sessionLock) {
                if (socket === sock) closeSessionLocked()
            }
        }
    }

    private fun closeSessionLocked() {
        ready = false
        outStream = null
        runCatching { socket?.close() }
        socket = null
        synchronized(sendLock) {
            pendingDx = 0
            pendingDy = 0
            flushScheduled = false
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
            val (service, body) = ShieldMouseProto.readPacket(inp)
            if (service == ShieldMouseProto.SERVICE_AUTH) {
                val auth = ShieldMouseProto.parseAuth(body)
                if (auth.command == expectedCommand) return auth.detail
            }
        }
        throw IllegalStateException("Timed out waiting for Shield auth response")
    }

    private fun openBoundSocket(ip: String, port: Int, timeoutMs: Int): Socket {
        val network = if (LanNetwork.isTethered(appContext, ip)) null else LanNetwork.get(appContext)
        val s = network?.socketFactory?.createSocket() ?: Socket()
        s.connect(InetSocketAddress(ip, port), timeoutMs)
        return s
    }

    private fun certKey(ip: String) = "shield_mouse_cert_$ip"
    private fun privKey(ip: String) = "shield_mouse_key_$ip"
    private fun fpKey(ip: String) = "shield_mouse_fp_$ip"
    private fun portKey(ip: String) = "shield_mouse_port_$ip"
}
