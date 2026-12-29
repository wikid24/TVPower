package com.nic.lgpower.devices.androidtv

import android.content.Context
import android.content.SharedPreferences
import com.nic.lgpower.core.AppPrefs
import com.nic.lgpower.core.CommandResult
import com.nic.lgpower.core.DeviceApp
import com.nic.lgpower.core.network.LanHostValidator
import com.nic.lgpower.core.network.LanNetwork
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.math.BigInteger
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyFactory
import java.security.PrivateKey
import java.security.Signature
import java.security.interfaces.RSAPublicKey
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Base64
import java.util.Locale

/**
 * Minimal pure-Kotlin ADB over TCP client (port 5555) used to query the actual launchable
 * apps installed on an NVIDIA Shield / Android TV and launch any package directly.
 */
internal class ShieldAdbClient(context: Context? = null) {

    private val appContext = context?.applicationContext
    private val prefs: SharedPreferences? = appContext?.let { AppPrefs.get(it) }

    sealed class AppsResult {
        data class Success(val apps: List<DeviceApp>) : AppsResult()
        data object PortClosed : AppsResult()
        data object AuthRejected : AppsResult()
        data class Error(val message: String) : AppsResult()
    }

    fun listInstalledApps(
        ip: String,
        onAwaitingApproval: (() -> Unit)? = null,
    ): AppsResult {
        val p = prefs ?: return AppsResult.Error("Missing app context")
        val id = ShieldCert.getOrCreate(p)
        val pub = id.certificate.publicKey as? RSAPublicKey
            ?: return AppsResult.Error("Invalid RSA key")
        return listInstalledAppsWithKey(ip, id.privateKey, pub, onAwaitingApproval)
    }

    internal fun listInstalledAppsWithKey(
        ip: String,
        privateKey: PrivateKey,
        publicKey: RSAPublicKey,
        onAwaitingApproval: (() -> Unit)? = null,
    ): AppsResult {
        val cmd =
            "cmd package query-activities -a android.intent.action.MAIN -c android.intent.category.LEANBACK_LAUNCHER 2>/dev/null; " +
            "echo '===LAUNCHER==='; " +
            "cmd package query-activities -a android.intent.action.MAIN -c android.intent.category.LAUNCHER 2>/dev/null; " +
            "echo '===PKGS3==='; " +
            "pm list packages -3 2>/dev/null"
        return runShell(ip, privateKey, publicKey, cmd, onAwaitingApproval) { output ->
            val apps = parseInstalledApps(output)
            prefs?.let { seedAppColors(it, apps) }
            AppsResult.Success(apps)
        }
    }

    sealed class ProbeResult {
        data class Connected(val rawProps: String) : ProbeResult()
        data object PortClosed : ProbeResult()
        data object AuthRejected : ProbeResult()
        data class Error(val message: String) : ProbeResult()
    }

    fun probeDevice(
        ip: String,
        onAwaitingApproval: (() -> Unit)? = null,
    ): ProbeResult {
        if (ip.isBlank() || !LanHostValidator.isPrivateLanHost(ip)) {
            return ProbeResult.Error("Invalid device IP")
        }
        val p = prefs ?: return ProbeResult.Error("Missing app context")
        val id = ShieldCert.getOrCreate(p)
        val pub = id.certificate.publicKey as? RSAPublicKey
            ?: return ProbeResult.Error("Invalid RSA key")
        val cmd = "getprop ro.product.model 2>/dev/null; echo '---'; getprop ro.product.manufacturer 2>/dev/null"
        var captured = ""
        return when (val res = runShell(ip, id.privateKey, pub, cmd, onAwaitingApproval) { out ->
            captured = out
            AppsResult.Success(emptyList())
        }) {
            is AppsResult.Success -> ProbeResult.Connected(captured)
            is AppsResult.PortClosed -> ProbeResult.PortClosed
            is AppsResult.AuthRejected -> ProbeResult.AuthRejected
            is AppsResult.Error -> ProbeResult.Error(res.message)
        }
    }

    fun launchPackage(ip: String, packageName: String): CommandResult {
        val safePkg = packageName.replace(Regex("[^a-zA-Z0-9._]"), "")
        if (safePkg.isEmpty()) return CommandResult.Error("Invalid package name")
        val cmd = "monkey -p $safePkg -c android.intent.category.LEANBACK_LAUNCHER 1 >/dev/null 2>&1 || " +
            "monkey -p $safePkg -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1"
        return runQuickCommand(ip, cmd)
    }

    fun sendKeyEvent(ip: String, keyCode: Int): CommandResult {
        if (keyCode <= 0) return CommandResult.Error("Invalid keycode")
        return runQuickCommand(ip, "input keyevent $keyCode", reuseSession = true)
    }

    fun sendText(ip: String, escapedAdbText: String): CommandResult {
        if (escapedAdbText.isEmpty()) return CommandResult.Success
        if (!isSafeEscapedAdbText(escapedAdbText)) {
            return CommandResult.Error("Unsafe characters in ADB input text")
        }
        return runQuickCommand(ip, "input text $escapedAdbText", reuseSession = true)
    }

    /**
     * Defense-in-depth validator ensuring [s] contains no control characters, unescaped whitespace,
     * or unescaped POSIX shell metacharacters even if a caller forgets to pre-escape.
     */
    private fun isSafeEscapedAdbText(s: String): Boolean {
        var escaped = false
        for (ch in s) {
            if (ch.code !in 0x21..0x7E) return false
            if (escaped) {
                escaped = false
                continue
            }
            if (ch == '\\') {
                escaped = true
                continue
            }
            if (ch in UNESCAPED_SHELL_FORBIDDEN) return false
        }
        return !escaped
    }

    private val UNESCAPED_SHELL_FORBIDDEN = setOf(
        '"', '\'', '`', '$', '&', '|', ';', '(', ')', '<', '>', '*', '?', '[', ']', '~', '#', '!', '{', '}',
    )

    fun openSettings(ip: String): CommandResult {
        val cmd = "am start -a android.settings.SETTINGS >/dev/null 2>&1 || " +
            "am start -n com.android.tv.settings/.MainSettings >/dev/null 2>&1"
        return runQuickCommand(ip, cmd, reuseSession = true)
    }

    private fun runQuickCommand(ip: String, cmd: String, reuseSession: Boolean = false): CommandResult {
        if (ip.isBlank() || !LanHostValidator.isPrivateLanHost(ip)) {
            return CommandResult.Error("No device IP configured")
        }
        val p = prefs ?: return CommandResult.Error("Missing app context")
        val id = ShieldCert.getOrCreate(p)
        val pub = id.certificate.publicKey as? RSAPublicKey
            ?: return CommandResult.Error("Invalid RSA key")
        if (reuseSession) {
            return runPooledShell(ip, id.privateKey, pub, cmd)
        }
        return when (val res = runShell(ip, id.privateKey, pub, cmd, null) { AppsResult.Success(emptyList()) }) {
            is AppsResult.Success -> CommandResult.Success
            is AppsResult.PortClosed -> CommandResult.Error("ADB port closed")
            is AppsResult.AuthRejected -> CommandResult.Error("Accept debugging prompt on TV")
            is AppsResult.Error -> CommandResult.Error(res.message)
        }
    }

    /**
     * Reuses a single authenticated ADB TCP socket per target IP so rapid D-pad / volume presses
     * execute in ~15–25 ms without repeating the RSA-2048 handshake on every tap.
     */
    private fun runPooledShell(
        ip: String,
        privateKey: PrivateKey,
        publicKey: RSAPublicKey,
        shellCommand: String,
    ): CommandResult = synchronized(sessionLock) {
        repeat(2) { attempt ->
            val current = pooledSession
            val session = if (current != null && current.ip == ip && !current.socket.isClosed) {
                current
            } else {
                closeSessionLocked()
                when (val opened = openAuthenticatedSession(ip, privateKey, publicKey, null)) {
                    is SessionOpenResult.Ready -> {
                        pooledSession = opened.session
                        opened.session
                    }
                    is SessionOpenResult.PortClosed ->
                        return@synchronized CommandResult.Error("Enable ADB Debugging on TV (port 5555 closed)")
                    is SessionOpenResult.AuthRejected ->
                        return@synchronized CommandResult.NeedsPairing
                    is SessionOpenResult.Error ->
                        return@synchronized CommandResult.Error(opened.message)
                }
            }
            try {
                executeShellOnSession(session, shellCommand, readTimeoutMs = 4_000)
                return@synchronized CommandResult.Success
            } catch (e: Exception) {
                closeSessionLocked()
                if (attempt == 1) {
                    return@synchronized CommandResult.Error(e.message ?: "ADB command failed")
                }
            }
        }
        CommandResult.Error("ADB command failed")
    }

    private class AdbSession(
        val ip: String,
        val socket: Socket,
        val inp: InputStream,
        val out: OutputStream,
        var nextLocalId: Int = 1,
    )

    private sealed class SessionOpenResult {
        data class Ready(val session: AdbSession) : SessionOpenResult()
        data object PortClosed : SessionOpenResult()
        data object AuthRejected : SessionOpenResult()
        data class Error(val message: String) : SessionOpenResult()
    }

    private fun openAuthenticatedSession(
        ip: String,
        privateKey: PrivateKey,
        publicKey: RSAPublicKey,
        onAwaitingApproval: (() -> Unit)?,
    ): SessionOpenResult {
        var socket: Socket? = null
        return try {
            socket = openSocket(ip)
            val inp = socket.getInputStream()
            val out = socket.getOutputStream()

            writePacket(out, CMD_CNXN, VERSION, MAX_DATA, "host::features=shell_v2,cmd\u0000".toByteArray(Charsets.UTF_8))

            var sentSig = false
            var sentPubKey = false
            var connected = false

            while (!connected) {
                val pkt = readPacket(inp)
                when (pkt.command) {
                    CMD_CNXN -> connected = true
                    CMD_AUTH -> {
                        if (pkt.arg0 != AUTH_TOKEN) {
                            runCatching { socket.close() }
                            return SessionOpenResult.Error("Unexpected ADB auth type ${pkt.arg0}")
                        }
                        if (!sentSig) {
                            sentSig = true
                            val sig = signToken(privateKey, pkt.data)
                            writePacket(out, CMD_AUTH, AUTH_SIGNATURE, 0, sig)
                        } else if (!sentPubKey) {
                            sentPubKey = true
                            onAwaitingApproval?.invoke()
                            socket.soTimeout = 25_000
                            val pubStr = "${Base64.getEncoder().encodeToString(encodeAdbPublicKey(publicKey))} tvpower@android\u0000"
                            writePacket(out, CMD_AUTH, AUTH_RSAPUBLICKEY, 0, pubStr.toByteArray(Charsets.UTF_8))
                        } else {
                            runCatching { socket.close() }
                            return SessionOpenResult.AuthRejected
                        }
                    }
                    else -> {
                        runCatching { socket.close() }
                        return SessionOpenResult.Error("Unexpected ADB response")
                    }
                }
            }
            SessionOpenResult.Ready(AdbSession(ip, socket, inp, out))
        } catch (e: java.net.ConnectException) {
            runCatching { socket?.close() }
            SessionOpenResult.PortClosed
        } catch (e: java.net.SocketTimeoutException) {
            runCatching { socket?.close() }
            SessionOpenResult.Error("Timed out waiting for debugging approval on TV")
        } catch (e: EOFException) {
            runCatching { socket?.close() }
            SessionOpenResult.AuthRejected
        } catch (e: Exception) {
            runCatching { socket?.close() }
            SessionOpenResult.Error(e.message ?: "ADB connection failed")
        }
    }

    private fun executeShellOnSession(session: AdbSession, shellCommand: String, readTimeoutMs: Int): String {
        session.socket.soTimeout = readTimeoutMs
        val localId = session.nextLocalId++
        writePacket(session.out, CMD_OPEN, localId, 0, "shell:$shellCommand\u0000".toByteArray(Charsets.UTF_8))

        val output = ByteArrayOutputStream()
        var remoteId = 0
        val deadline = System.currentTimeMillis() + (readTimeoutMs.toLong() * 3L).coerceAtLeast(15_000L)
        while (true) {
            if (System.currentTimeMillis() > deadline) {
                throw java.net.SocketTimeoutException("ADB shell command exceeded deadline")
            }
            val pkt = readPacket(session.inp)
            when (pkt.command) {
                CMD_OKAY -> if (pkt.arg1 == localId && remoteId == 0) remoteId = pkt.arg0
                CMD_WRTE -> {
                    if (pkt.arg1 == localId) {
                        if (pkt.data.isNotEmpty()) {
                            if (output.size() + pkt.data.size > MAX_SHELL_OUTPUT_BYTES) {
                                throw java.io.IOException("ADB shell output exceeded maximum size")
                            }
                            output.write(pkt.data)
                        }
                        val target = if (remoteId != 0) remoteId else pkt.arg0
                        writePacket(session.out, CMD_OKAY, localId, target, ByteArray(0))
                    }
                }
                CMD_CLSE -> {
                    if (pkt.arg1 == localId) {
                        val target = if (remoteId != 0) remoteId else pkt.arg0
                        runCatching { writePacket(session.out, CMD_CLSE, localId, target, ByteArray(0)) }
                        break
                    }
                }
            }
        }
        return output.toString(Charsets.UTF_8.name())
    }

    private fun runShell(
        ip: String,
        privateKey: PrivateKey,
        publicKey: RSAPublicKey,
        shellCommand: String,
        onAwaitingApproval: (() -> Unit)?,
        onSuccess: (String) -> AppsResult,
    ): AppsResult {
        val opened = openAuthenticatedSession(ip, privateKey, publicKey, onAwaitingApproval)
        val session = when (opened) {
            is SessionOpenResult.Ready -> opened.session
            is SessionOpenResult.PortClosed -> return AppsResult.PortClosed
            is SessionOpenResult.AuthRejected -> return AppsResult.AuthRejected
            is SessionOpenResult.Error -> return AppsResult.Error(opened.message)
        }
        return try {
            val out = executeShellOnSession(session, shellCommand, readTimeoutMs = 8_000)
            onSuccess(out)
        } catch (e: java.net.SocketTimeoutException) {
            AppsResult.Error("Timed out reading ADB response")
        } catch (e: EOFException) {
            AppsResult.AuthRejected
        } catch (e: Exception) {
            AppsResult.Error(e.message ?: "ADB connection failed")
        } finally {
            runCatching { session.socket.close() }
        }
    }

    private fun openSocket(ip: String): Socket {
        if (!LanHostValidator.isPrivateLanHost(ip)) {
            throw IllegalArgumentException("Refusing non-LAN ADB target")
        }
        val network = appContext?.let {
            LanNetwork.networkForTarget(it, ip)
        }
        val socket = network?.socketFactory?.createSocket() ?: Socket()
        try {
            socket.tcpNoDelay = true
            socket.soTimeout = 3_000
            socket.connect(InetSocketAddress(ip, ADB_PORT), 2_500)
            return socket
        } catch (t: Throwable) {
            runCatching { socket.close() }
            throw t
        }
    }

    companion object {
        const val ADB_PORT = 5555

        private val sessionLock = Any()
        @Volatile private var pooledSession: AdbSession? = null

        fun isConnectedTo(ip: String): Boolean {
            if (ip.isBlank()) return false
            val s = pooledSession ?: return false
            return s.ip == ip && !s.socket.isClosed
        }

        fun closeSession() {
            synchronized(sessionLock) { closeSessionLocked() }
        }

        private fun closeSessionLocked() {
            val s = pooledSession
            pooledSession = null
            runCatching { s?.socket?.close() }
        }

        private const val CMD_CNXN = 0x4E584E43
        private const val CMD_AUTH = 0x48545541
        private const val CMD_OPEN = 0x4E45504F
        private const val CMD_OKAY = 0x59414B4F
        private const val CMD_CLSE = 0x45534C43
        private const val CMD_WRTE = 0x45545257

        private const val VERSION = 0x01000000
        private const val MAX_DATA = 256 * 1024
        private const val MAX_PACKET_BYTES = 1024 * 1024
        private const val MAX_SHELL_OUTPUT_BYTES = 2 * 1024 * 1024

        private const val AUTH_TOKEN = 1
        private const val AUTH_SIGNATURE = 2
        private const val AUTH_RSAPUBLICKEY = 3

        private const val MODULUS_BYTES = 256

        // ASN.1 DigestInfo prefix for SHA-1 (required by adbd RSA_verify)
        private val SHA1_DIGEST_INFO_PREFIX = byteArrayOf(
            0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2B, 0x0E,
            0x03, 0x02, 0x1A, 0x05, 0x00, 0x04, 0x14,
        )

        data class Packet(val command: Int, val arg0: Int, val arg1: Int, val data: ByteArray)

        internal fun writePacket(out: OutputStream, command: Int, arg0: Int, arg1: Int, data: ByteArray) {
            var checksum = 0
            for (b in data) checksum += (b.toInt() and 0xFF)
            val hdr = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(command)
                .putInt(arg0)
                .putInt(arg1)
                .putInt(data.size)
                .putInt(checksum)
                .putInt(command.inv())
                .array()
            out.write(hdr)
            if (data.isNotEmpty()) out.write(data)
            out.flush()
        }

        internal fun readPacket(inp: InputStream): Packet {
            val hdr = readExact(inp, 24)
            val bb = ByteBuffer.wrap(hdr).order(ByteOrder.LITTLE_ENDIAN)
            val cmd = bb.int
            val arg0 = bb.int
            val arg1 = bb.int
            val len = bb.int
            bb.int // checksum
            val magic = bb.int
            if (magic != cmd.inv()) throw IllegalStateException("Corrupt ADB packet header")
            if (len < 0 || len > MAX_PACKET_BYTES) throw IllegalStateException("Invalid ADB payload size: $len")
            val data = if (len > 0) readExact(inp, len) else ByteArray(0)
            return Packet(cmd, arg0, arg1, data)
        }

        private fun readExact(inp: InputStream, n: Int): ByteArray {
            val buf = ByteArray(n)
            var off = 0
            while (off < n) {
                val read = inp.read(buf, off, n - off)
                if (read < 0) throw EOFException("ADB stream closed")
                off += read
            }
            return buf
        }

        internal fun signToken(privateKey: PrivateKey, token: ByteArray): ByteArray {
            val digestInfo = SHA1_DIGEST_INFO_PREFIX + token
            return Signature.getInstance("NONEwithRSA").apply {
                initSign(privateKey)
                update(digestInfo)
            }.sign()
        }

        /** Encodes a 2048-bit RSA public key in Android's 524-byte `RSAPublicKey` ADB struct. */
        internal fun encodeAdbPublicKey(publicKey: RSAPublicKey): ByteArray {
            require(publicKey.modulus.bitLength() == 2048) { "ADB requires a 2048-bit RSA key" }
            val n = publicKey.modulus
            val e = publicKey.publicExponent
            val n0 = n.and(BigInteger.valueOf(0xFFFFFFFFL)).toLong()
            var n0inv = 1L
            repeat(5) { n0inv = (n0inv * (2L - n0 * n0inv)) and 0xFFFFFFFFL }

            val r = BigInteger.ONE.shiftLeft(8 * MODULUS_BYTES)
            val rr = r.pow(2).mod(n)

            val out = ByteBuffer.allocate(524).order(ByteOrder.LITTLE_ENDIAN)
            out.putInt(MODULUS_BYTES / 4) // 64 words
            out.putInt(n0inv.toInt())
            out.put(bigIntToLittleEndian(n, MODULUS_BYTES))
            out.put(bigIntToLittleEndian(rr, MODULUS_BYTES))
            out.putInt(e.toInt())
            return out.array()
        }

        private fun bigIntToLittleEndian(bi: BigInteger, size: Int): ByteArray {
            val full = bi.toByteArray()
            val out = ByteArray(size)
            val srcStart = if (full.size > size && full[0] == 0.toByte()) 1 else 0
            val count = (full.size - srcStart).coerceAtMost(size)
            for (i in 0 until count) {
                out[i] = full[full.size - 1 - i]
            }
            return out
        }

        private val EXCLUDED_PACKAGES = setOf(
            "com.google.android.tvlauncher",
            "com.google.android.apps.tv.launcherx",
            "com.google.android.apps.mediashell",
            "com.google.android.tvrecommendations",
            "com.google.android.katniss",
            "com.google.android.katnisspx",
            "com.google.android.backdrop",
            "com.google.android.sss.authbridge",
            "com.google.android.tts",
            "com.google.android.feedback",
            "com.google.android.gms",
            "com.google.android.gsf",
            "com.google.android.tv.remote.service",
            "com.android.tv.settings",
            "com.android.tv.frameworkpackagestubs",
            "com.android.systemui",
            "com.android.settings",
            "com.nvidia.ota",
            "com.nvidia.shield.welcome",
            "com.nvidia.shieldtech.hooks",
            "com.nvidia.blakepairing",
            "com.nvidia.stats",
            "com.nvidia.diagtools",
            "com.nvidia.feedback",
            "com.nvidia.shield.remote.server",
        )

        private val EXCLUDED_PREFIXES = listOf(
            "com.android.providers.",
            "com.google.android.overlay.",
            "com.nvidia.shieldtech.",
        )

        internal val KNOWN_APPS: Map<String, Pair<String, Int>> = mapOf(
            "com.google.android.youtube.tv" to ("YouTube" to 0xFF8C1414.toInt()),
            "com.google.android.youtube.tvmusic" to ("YouTube Music" to 0xFF8C1414.toInt()),
            "com.teamsmart.videomanager.tv" to ("SmartTube" to 0xFF8C1D1D.toInt()),
            "com.liskovsoft.smarttubetv.beta" to ("SmartTube Beta" to 0xFF8C1D1D.toInt()),
            "com.netflix.ninja" to ("Netflix" to 0xFF8C080E.toInt()),
            "com.netflix.mediaclient" to ("Netflix" to 0xFF8C080E.toInt()),
            "com.plexapp.android" to ("Plex" to 0xFF8A6008.toInt()),
            "com.disney.disneyplus" to ("Disney+" to 0xFF0C2A88.toInt()),
            "com.amazon.amazonvideo.livingroom" to ("Prime Video" to 0xFF00648C.toInt()),
            "com.amazon.avod.thirdpartyclient" to ("Prime Video" to 0xFF00648C.toInt()),
            "com.spotify.tv.android" to ("Spotify" to 0xFF107334.toInt()),
            "com.wbd.stream" to ("Max" to 0xFF001C99.toInt()),
            "com.hbo.hbonow" to ("Max" to 0xFF001C99.toInt()),
            "com.apple.atve.androidtv.appletv" to ("Apple TV" to 0xFF2C2C2E.toInt()),
            "tv.twitch.android.app" to ("Twitch" to 0xFF56269E.toInt()),
            "org.xbmc.kodi" to ("Kodi" to 0xFF106B8C.toInt()),
            "org.jellyfin.androidtv" to ("Jellyfin" to 0xFF006385.toInt()),
            "tv.emby.embyatv" to ("Emby" to 0xFF1D6E33.toInt()),
            "com.emby.app" to ("Emby" to 0xFF1D6E33.toInt()),
            "org.videolan.vlc" to ("VLC" to 0xFF995200.toInt()),
            "com.stremio.one" to ("Stremio" to 0xFF523980.toInt()),
            "com.valvesoftware.steamlink" to ("Steam Link" to 0xFF1B2838.toInt()),
            "com.nvidia.geforcenow" to ("GeForce NOW" to 0xFF477000.toInt()),
            "com.nvidia.tegrazone3" to ("NVIDIA Games" to 0xFF477000.toInt()),
            "com.limelight" to ("Moonlight" to 0xFF2B3A4A.toInt()),
            "com.android.vending" to ("Google Play Store" to 0xFF01593E.toInt()),
            "com.google.android.videos" to ("Google TV" to 0xFF1A4F8B.toInt()),
            "com.hulu.livingroomplus" to ("Hulu" to 0xFF117545.toInt()),
            "com.peacocktv.peacockandroid" to ("Peacock" to 0xFF2E2E36.toInt()),
            "com.cbs.ott" to ("Paramount+" to 0xFF0045A6.toInt()),
            "com.tubitv" to ("Tubi" to 0xFF8C2D19.toInt()),
            "tv.pluto.android" to ("Pluto TV" to 0xFF6B5300.toInt()),
            "com.crunchyroll.crunchyroid" to ("Crunchyroll" to 0xFF9E470B.toInt()),
            "ar.tvplayer.tv" to ("TiviMate" to 0xFF1A4E7A.toInt()),
            "com.mxtech.videoplayer.ad" to ("MX Player" to 0xFF134F8C.toInt()),
            "com.mxtech.videoplayer.pro" to ("MX Player Pro" to 0xFF134F8C.toInt()),
            "com.lonelycatgames.Xplore" to ("X-plore" to 0xFF6B4E1B.toInt()),
            "com.esaba.downloader" to ("Downloader" to 0xFF8C3B00.toInt()),
            "com.google.android.music" to ("YouTube Music" to 0xFF8C4600.toInt()),
            "com.synology.DSvideo" to ("DS video" to 0xFF174F80.toInt()),
        )

        internal val PACKAGE_TO_APPLINK: Map<String, String> = mapOf(
            "com.google.android.youtube.tv" to "vnd.youtube://",
            "com.google.android.youtube.tvmusic" to "https://music.youtube.com",
            "com.netflix.ninja" to "netflix://",
            "com.netflix.mediaclient" to "netflix://",
            "com.plexapp.android" to "plex://",
            "com.disney.disneyplus" to "https://www.disneyplus.com",
            "com.amazon.amazonvideo.livingroom" to "https://app.primevideo.com",
            "com.amazon.avod.thirdpartyclient" to "https://app.primevideo.com",
            "com.spotify.tv.android" to "spotify://",
            "com.wbd.stream" to "https://play.max.com",
            "com.hbo.hbonow" to "https://play.max.com",
            "com.apple.atve.androidtv.appletv" to "https://tv.apple.com",
            "com.hulu.livingroomplus" to "https://www.hulu.com",
            "com.peacocktv.peacockandroid" to "https://www.peacocktv.com",
            "com.cbs.ott" to "https://www.paramountplus.com",
            "com.google.android.youtube.tvunplugged" to "https://tv.youtube.com",
            "com.tubitv" to "https://tubitv.com",
            "tv.pluto.android" to "https://pluto.tv",
            "com.crunchyroll.crunchyroid" to "https://www.crunchyroll.com",
            "tv.twitch.android.app" to "twitch://",
            "org.videolan.vlc" to "vlc://",
            "com.android.vending" to "market://",
        )

        /** Curated generic Android TV / Google TV apps launched natively via Android TV Remote v2 deep links. */
        internal val ANDROID_TV_APPLINK_APPS: List<DeviceApp> = listOf(
            DeviceApp("com.google.android.youtube.tv", "YouTube"),
            DeviceApp("com.netflix.ninja", "Netflix"),
            DeviceApp("com.amazon.amazonvideo.livingroom", "Prime Video"),
            DeviceApp("com.disney.disneyplus", "Disney+"),
            DeviceApp("com.wbd.stream", "Max"),
            DeviceApp("com.apple.atve.androidtv.appletv", "Apple TV"),
            DeviceApp("com.hulu.livingroomplus", "Hulu"),
            DeviceApp("com.peacocktv.peacockandroid", "Peacock"),
            DeviceApp("com.cbs.ott", "Paramount+"),
            DeviceApp("com.plexapp.android", "Plex"),
            DeviceApp("com.spotify.tv.android", "Spotify"),
            DeviceApp("com.google.android.youtube.tvunplugged", "YouTube TV"),
            DeviceApp("com.google.android.youtube.tvmusic", "YouTube Music"),
            DeviceApp("tv.twitch.android.app", "Twitch"),
            DeviceApp("com.tubitv", "Tubi"),
            DeviceApp("tv.pluto.android", "Pluto TV"),
            DeviceApp("com.crunchyroll.crunchyroid", "Crunchyroll"),
            DeviceApp("org.videolan.vlc", "VLC"),
            DeviceApp("com.android.vending", "Google Play Store"),
        )

        internal fun isExcluded(pkg: String): Boolean =
            pkg in EXCLUDED_PACKAGES || EXCLUDED_PREFIXES.any { pkg.startsWith(it) }

        /** Parses `cmd package query-activities` + `pm list packages -3` output into installed apps. */
        internal fun parseInstalledApps(raw: String): List<DeviceApp> {
            val sections = raw.split("===LAUNCHER===", "===PKGS3===")
            val leanbackRaw = sections.getOrElse(0) { "" }
            val launcherRaw = sections.getOrElse(1) { "" }
            val thirdPartyRaw = sections.getOrElse(2) { "" }

            val userPkgs = thirdPartyRaw.lineSequence()
                .map { it.trim() }
                .filter { it.startsWith("package:") }
                .map { it.removePrefix("package:").trim() }
                .filter { it.isNotEmpty() }
                .toSet()

            val labelsByPkg = LinkedHashMap<String, String>()

            fun parseQuerySection(section: String, onlyUserIfNotKnown: Boolean) {
                var currentLabel: String? = null
                for (rawLine in section.lineSequence()) {
                    val line = rawLine.trim()
                    if (line.startsWith("ResolveInfo{")) {
                        currentLabel = null
                    } else if (line.startsWith("nonLocalizedLabel=")) {
                        val v = line.substringAfter("nonLocalizedLabel=").trim()
                        if (v.isNotEmpty() && v != "null") currentLabel = v
                    } else if (line.startsWith("packageName=")) {
                        val pkg = line.substringAfter("packageName=").trim()
                        if (pkg.isEmpty() || isExcluded(pkg)) continue
                        if (onlyUserIfNotKnown && pkg !in userPkgs && pkg !in KNOWN_APPS) continue
                        if (!labelsByPkg.containsKey(pkg)) {
                            val title = KNOWN_APPS[pkg]?.first ?: currentLabel ?: fallbackTitle(pkg)
                            labelsByPkg[pkg] = title
                        }
                    }
                }
            }

            parseQuerySection(leanbackRaw, onlyUserIfNotKnown = false)
            parseQuerySection(launcherRaw, onlyUserIfNotKnown = true)

            userPkgs.forEach { pkg ->
                if (!isExcluded(pkg) && !labelsByPkg.containsKey(pkg)) {
                    labelsByPkg[pkg] = KNOWN_APPS[pkg]?.first ?: fallbackTitle(pkg)
                }
            }

            return labelsByPkg.entries
                .map { (pkg, title) -> DeviceApp(id = pkg, title = title) }
                .sortedBy { it.title.lowercase() }
        }

        internal fun fallbackTitle(pkg: String): String {
            val generic = setOf("com", "org", "net", "io", "tv", "app", "apps", "android", "mobile", "livingroom", "one", "client", "player")
            val parts = pkg.split('.').filter { it.isNotBlank() }
            val chosen = parts.lastOrNull { it.lowercase(Locale.ROOT) !in generic } ?: parts.lastOrNull() ?: pkg
            return chosen.replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() }
        }

        internal fun seedAppColors(prefs: SharedPreferences, apps: List<DeviceApp>) {
            val edit = prefs.edit()
            apps.forEach { app ->
                val known = KNOWN_APPS[app.id]?.second
                if (known != null) {
                    edit.putInt("color_${app.id}", known)
                } else if (!prefs.contains("color_${app.id}")) {
                    val h = (app.id.hashCode() and 0xFFFFFF)
                    val r = ((h shr 16) and 0xFF) / 3 + 36
                    val g = ((h shr 8) and 0xFF) / 3 + 36
                    val b = (h and 0xFF) / 3 + 48
                    edit.putInt("color_${app.id}", android.graphics.Color.rgb(r, g, b))
                }
            }
            edit.apply()
        }
    }
}
