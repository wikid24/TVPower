package com.nic.lgpower.devices.androidtv

import android.content.Context
import android.content.SharedPreferences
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
import com.nic.lgpower.core.LanNetwork
import com.nic.lgpower.devices.webos.WebOsClient

/**
 * Minimal pure-Kotlin ADB over TCP client (port 5555) used to query the actual launchable
 * apps installed on an NVIDIA Shield / Android TV and launch any package directly.
 */
internal class ShieldAdbClient(context: Context? = null) {

    private val appContext = context?.applicationContext
    private val prefs: SharedPreferences? = appContext?.getSharedPreferences("webos", Context.MODE_PRIVATE)

    sealed class AppsResult {
        data class Success(val apps: List<WebOsClient.TvApp>) : AppsResult()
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

    fun launchPackage(ip: String, packageName: String): WebOsClient.Result {
        val safePkg = packageName.replace(Regex("[^a-zA-Z0-9._]"), "")
        if (safePkg.isEmpty()) return WebOsClient.Result.Error("Invalid package name")
        val cmd = "monkey -p $safePkg -c android.intent.category.LEANBACK_LAUNCHER 1 >/dev/null 2>&1 || " +
            "monkey -p $safePkg -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1"
        return runQuickCommand(ip, cmd)
    }

    fun openSettings(ip: String): WebOsClient.Result {
        val cmd = "am start -a android.settings.SETTINGS >/dev/null 2>&1 || " +
            "am start -n com.android.tv.settings/.MainSettings >/dev/null 2>&1"
        return runQuickCommand(ip, cmd)
    }

    private fun runQuickCommand(ip: String, cmd: String): WebOsClient.Result {
        val p = prefs ?: return WebOsClient.Result.Error("Missing app context")
        val id = ShieldCert.getOrCreate(p)
        val pub = id.certificate.publicKey as? RSAPublicKey
            ?: return WebOsClient.Result.Error("Invalid RSA key")
        return when (val res = runShell(ip, id.privateKey, pub, cmd, null) { AppsResult.Success(emptyList()) }) {
            is AppsResult.Success -> WebOsClient.Result.Success
            is AppsResult.PortClosed -> WebOsClient.Result.Error("ADB port closed")
            is AppsResult.AuthRejected -> WebOsClient.Result.Error("Accept debugging prompt on Shield")
            is AppsResult.Error -> WebOsClient.Result.Error(res.message)
        }
    }

    private fun runShell(
        ip: String,
        privateKey: PrivateKey,
        publicKey: RSAPublicKey,
        shellCommand: String,
        onAwaitingApproval: (() -> Unit)?,
        onSuccess: (String) -> AppsResult,
    ): AppsResult {
        var socket: Socket? = null
        return try {
            socket = openSocket(ip)
            val inp = socket.getInputStream()
            val out = socket.getOutputStream()

            // Initial handshake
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
                            return AppsResult.Error("Unexpected ADB auth type ${pkt.arg0}")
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
                            return AppsResult.AuthRejected
                        }
                    }
                    else -> return AppsResult.Error("Unexpected ADB response")
                }
            }

            socket.soTimeout = 8_000
            val localId = 1
            writePacket(out, CMD_OPEN, localId, 0, "shell:$shellCommand\u0000".toByteArray(Charsets.UTF_8))

            val output = ByteArrayOutputStream()
            var remoteId = 0
            while (true) {
                val pkt = readPacket(inp)
                when (pkt.command) {
                    CMD_OKAY -> if (remoteId == 0) remoteId = pkt.arg0
                    CMD_WRTE -> {
                        if (pkt.data.isNotEmpty()) output.write(pkt.data)
                        val target = if (remoteId != 0) remoteId else pkt.arg0
                        writePacket(out, CMD_OKAY, localId, target, ByteArray(0))
                    }
                    CMD_CLSE -> {
                        val target = if (remoteId != 0) remoteId else pkt.arg0
                        runCatching { writePacket(out, CMD_CLSE, localId, target, ByteArray(0)) }
                        break
                    }
                }
            }
            onSuccess(output.toString(Charsets.UTF_8.name()))
        } catch (e: java.net.ConnectException) {
            AppsResult.PortClosed
        } catch (e: java.net.SocketTimeoutException) {
            AppsResult.Error("Timed out waiting for Shield debugging approval")
        } catch (e: EOFException) {
            AppsResult.AuthRejected
        } catch (e: Exception) {
            AppsResult.Error(e.message ?: "ADB connection failed")
        } finally {
            runCatching { socket?.close() }
        }
    }

    private fun openSocket(ip: String): Socket {
        val network = appContext?.let {
            if (LanNetwork.isTethered(it, ip)) null else LanNetwork.get(it)
        }
        val socket = network?.socketFactory?.createSocket() ?: Socket()
        socket.tcpNoDelay = true
        socket.soTimeout = 3_000
        socket.connect(InetSocketAddress(ip, ADB_PORT), 2_500)
        return socket
    }

    companion object {
        const val ADB_PORT = 5555

        private const val CMD_CNXN = 0x4E584E43
        private const val CMD_AUTH = 0x48545541
        private const val CMD_OPEN = 0x4E45504F
        private const val CMD_OKAY = 0x59414B4F
        private const val CMD_CLSE = 0x45534C43
        private const val CMD_WRTE = 0x45545257

        private const val VERSION = 0x01000000
        private const val MAX_DATA = 256 * 1024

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
            if (len < 0 || len > 16 * 1024 * 1024) throw IllegalStateException("Invalid ADB payload size: $len")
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
        internal val ANDROID_TV_APPLINK_APPS: List<WebOsClient.TvApp> = listOf(
            WebOsClient.TvApp("com.google.android.youtube.tv", "YouTube"),
            WebOsClient.TvApp("com.netflix.ninja", "Netflix"),
            WebOsClient.TvApp("com.amazon.amazonvideo.livingroom", "Prime Video"),
            WebOsClient.TvApp("com.disney.disneyplus", "Disney+"),
            WebOsClient.TvApp("com.wbd.stream", "Max"),
            WebOsClient.TvApp("com.apple.atve.androidtv.appletv", "Apple TV"),
            WebOsClient.TvApp("com.hulu.livingroomplus", "Hulu"),
            WebOsClient.TvApp("com.peacocktv.peacockandroid", "Peacock"),
            WebOsClient.TvApp("com.cbs.ott", "Paramount+"),
            WebOsClient.TvApp("com.plexapp.android", "Plex"),
            WebOsClient.TvApp("com.spotify.tv.android", "Spotify"),
            WebOsClient.TvApp("com.google.android.youtube.tvunplugged", "YouTube TV"),
            WebOsClient.TvApp("com.google.android.youtube.tvmusic", "YouTube Music"),
            WebOsClient.TvApp("tv.twitch.android.app", "Twitch"),
            WebOsClient.TvApp("com.tubitv", "Tubi"),
            WebOsClient.TvApp("tv.pluto.android", "Pluto TV"),
            WebOsClient.TvApp("com.crunchyroll.crunchyroid", "Crunchyroll"),
            WebOsClient.TvApp("org.videolan.vlc", "VLC"),
            WebOsClient.TvApp("com.android.vending", "Google Play Store"),
        )

        internal fun isExcluded(pkg: String): Boolean =
            pkg in EXCLUDED_PACKAGES || EXCLUDED_PREFIXES.any { pkg.startsWith(it) }

        /** Parses `cmd package query-activities` + `pm list packages -3` output into installed apps. */
        internal fun parseInstalledApps(raw: String): List<WebOsClient.TvApp> {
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
                .map { (pkg, title) -> WebOsClient.TvApp(id = pkg, title = title) }
                .sortedBy { it.title.lowercase() }
        }

        internal fun fallbackTitle(pkg: String): String {
            val generic = setOf("com", "org", "net", "io", "tv", "app", "apps", "android", "mobile", "livingroom", "one", "client", "player")
            val parts = pkg.split('.').filter { it.isNotBlank() }
            val chosen = parts.lastOrNull { it.lowercase() !in generic } ?: parts.lastOrNull() ?: pkg
            return chosen.replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() }
        }

        internal fun seedAppColors(prefs: SharedPreferences, apps: List<WebOsClient.TvApp>) {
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
