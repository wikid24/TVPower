package com.nic.lgpower.devices.pc

import android.content.Context
import android.os.Build
import android.os.Process
import com.nic.lgpower.core.AppExecutors
import com.nic.lgpower.core.AppPrefs
import com.nic.lgpower.core.DeviceApp
import com.nic.lgpower.core.cache.IconFileCache
import com.nic.lgpower.core.network.LanNetwork
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.locks.LockSupport

/**
 * Ultra-low-latency Wi-Fi PC Mouse & Keyboard client implementing [PcInputSink].
 *
 * - Pointer motion & two-finger scroll deltas are coalesced lock-free via Atomics and sent
 *   on a dedicated [Process.THREAD_PRIORITY_URGENT_DISPLAY] thread over UDP 47892 as 20-byte
 *   pre-allocated datagrams (zero allocation per touch move, zero Nagle delay).
 * - Clicks, drag-holds, modifiers, keyboard shortcuts, and Unicode text travel over TCP 47891
 *   (`TCP_NODELAY = true`), flushing any pending pointer movement first so clicks land accurately.
 * - Authenticates via a persistent 64-char hex token issued during 6-digit PIN pairing.
 */
class WifiPcClient private constructor(context: Context) : PcInputSink {

    sealed class State {
        data object Disconnected : State()
        data object Connecting : State()
        data object NeedsPairing : State()
        data class Connected(val ip: String, val name: String) : State()
    }

    /** Short-lived TCP session used during 6-digit PIN pairing in Setup or re-pairing. */
    class PairingSession internal constructor(
        private val socket: Socket,
        private val input: BufferedInputStream,
        private val output: BufferedOutputStream,
    ) {
        /** Sends the 6-digit PIN shown on the PC taskbar and returns the persistent auth token. */
        fun submitPin(pin: String): Result<String> = runCatching {
            WifiPcProto.writeFrame(output, WifiPcProto.OP_PAIR_VERIFY, WifiPcProto.pairVerifyPayload(pin))
            val reply = WifiPcProto.readFrame(input) ?: error("Connection closed by PC")
            when (reply.op) {
                WifiPcProto.OP_PAIR_OK -> {
                    if (reply.payload.size < 72) error("Invalid pairing response")
                    String(reply.payload, 0, 64, StandardCharsets.US_ASCII)
                }
                WifiPcProto.OP_AUTH_ERR -> {
                    val msg = String(reply.payload, StandardCharsets.UTF_8).ifBlank { "Invalid PIN" }
                    error(msg)
                }
                else -> error("Unexpected server reply (${reply.op})")
            }
        }

        fun close() {
            runCatching { socket.close() }
        }
    }

    companion object {
        // 4 ms (250 Hz) motion coalescing cap keeps Wi-Fi airtime crisp with 0 ms first-packet delay.
        private const val MOTION_INTERVAL_NS = 4_000_000L
        private const val TCP_CONNECT_TIMEOUT_MS = 3500
        private const val PING_INTERVAL_MS = 2_500L
        private const val IDLE_PING_INTERVAL_MS = 10_000L
        private const val ACTIVE_WINDOW_NS = 10_000_000_000L
        private const val ACTIVE_PING_PROBE_NS = 2_000_000_000L
        private const val MAX_MISSED_PINGS = 1
        private val SAFE_ICON_ID_RE = Regex("[^A-Za-z0-9._-]")

        @Volatile private var instance: WifiPcClient? = null

        fun peekInstance(): WifiPcClient? = instance

        fun getInstance(context: Context): WifiPcClient =
            instance ?: synchronized(this) {
                instance ?: WifiPcClient(context.applicationContext).also { instance = it }
            }
    }

    private sealed class Action {
        data class MouseButton(val buttonBit: Int, val down: Boolean) : Action()
        data class Click(val buttonBit: Int) : Action()
        data class ModifierState(val modBit: Int, val down: Boolean) : Action()
        data class KeyState(val keyCode: Int, val down: Boolean) : Action()
        data class KeyTap(val keyCode: Int, val modifiers: Int) : Action()
        data class KeyRepeat(val keyCode: Int, val count: Int, val modifiers: Int) : Action()
        data class KeyCombo(val modifiers: Int, val keyCodes: IntArray) : Action()
        data class Text(val text: String) : Action()
        data class ConsumerTap(val usage: Int) : Action()
        data class SystemAction(val actionId: Int) : Action()
        data class LaunchApp(val appId: String) : Action()
        data object GetAudio : Action()
        data class SetAudioDevice(val deviceId: String) : Action()
        data class SetAudioVolume(val volumePct: Int, val muteMode: Int) : Action()
        data object GetNowPlaying : Action()
        data class GamepadEnable(val enabled: Boolean) : Action()
        data class GamepadReportAction(
            val buttons: Int,
            val lt: Int,
            val rt: Int,
            val lx: Int,
            val ly: Int,
            val rx: Int,
            val ry: Int,
        ) : Action()
        data object ReleaseAll : Action()
        data class Fence(val latch: java.util.concurrent.CountDownLatch) : Action()
    }

    enum class SharingAvailability {
        UNSUPPORTED,
        DISABLED,
        ENABLED,
    }

    private val appContext = context.applicationContext
    private val connLock = Any()

    @Volatile private var wantConnected = false
    @Volatile private var targetIp = ""
    @Volatile private var targetToken = ""
    @Volatile private var targetName = "PC"
    @Volatile private var connectionGen = 0
    @Volatile private var serverCaps = 0

    @Volatile private var currentState: State = State.Disconnected
    @Volatile private var tcpSocket: Socket? = null
    @Volatile private var tcpOut: BufferedOutputStream? = null
    @Volatile private var sessionCipher: WifiPcCrypto.SessionCipher? = null
    @Volatile private var udpSocket: DatagramSocket? = null
    @Volatile private var udpTargetAddr: InetAddress? = null
    @Volatile private var udpKey: ByteArray? = null
    @Volatile private var lastServerRxNs: Long = 0L
    @Volatile private var lastPingTxNs: Long = 0L
    @Volatile private var lastActivityTxNs: Long = 0L
    private val udpSeq = AtomicInteger(1)
    private val udpGamepadSeq = AtomicInteger(1)

    // Lock-free hot path for 120Hz+ touchpad deltas
    private val pendingDx = AtomicInteger(0)
    private val pendingDy = AtomicInteger(0)
    private val pendingWheel = AtomicInteger(0)
    private val pendingPan = AtomicInteger(0)
    private val actions = ConcurrentLinkedQueue<Action>()

    // Pre-allocated UDP buffers + packets used exclusively on senderThread
    private val udpLock = Any()
    private val rxCipherLock = Any()
    private val udpBuf = ByteArray(WifiPcProto.UDP_AUTH_PACKET_LEN)
    private val udpPacket = DatagramPacket(udpBuf, WifiPcProto.UDP_AUTH_PACKET_LEN)
    private val udpGamepadBuf = ByteArray(WifiPcProto.UDP_AUTH_GAMEPAD_PACKET_LEN)
    private val udpGamepadPacket = DatagramPacket(udpGamepadBuf, WifiPcProto.UDP_AUTH_GAMEPAD_PACKET_LEN)

    private val stateListeners = java.util.concurrent.CopyOnWriteArraySet<(State) -> Unit>()
    private val audioListeners = java.util.concurrent.CopyOnWriteArraySet<(WifiPcProto.PcAudioState?) -> Unit>()
    private val nowPlayingListeners = java.util.concurrent.CopyOnWriteArraySet<(WifiPcProto.PcNowPlaying?) -> Unit>()
    private val gamepadStatusListeners = java.util.concurrent.CopyOnWriteArraySet<(Int) -> Unit>()
    private val sharingListeners = java.util.concurrent.CopyOnWriteArraySet<(SharingAvailability) -> Unit>()
    @Volatile var onLedStateChanged: ((Int) -> Unit)? = null
    @Volatile var onLaunchResult: ((Boolean, String) -> Unit)? = null
    @Volatile private var ledMask: Int = 0
    @Volatile private var audioState: WifiPcProto.PcAudioState? = null
    @Volatile private var nowPlayingState: WifiPcProto.PcNowPlaying? = null
    @Volatile private var gamepadStatus: Int = WifiPcProto.GAMEPAD_STATUS_INACTIVE
    @Volatile private var sharingEnabledOnServer: Boolean = true
    @Volatile private var lastPublishedSharingAvail: SharingAvailability? = null

    private fun publishSharingAvailability() {
        val avail = sharingAvailability()
        if (lastPublishedSharingAvail == avail) return
        lastPublishedSharingAvail = avail
        sharingListeners.forEach { it(avail) }
    }

    fun addStateListener(listener: (State) -> Unit) {
        stateListeners.add(listener)
    }

    fun removeStateListener(listener: (State) -> Unit) {
        stateListeners.remove(listener)
    }

    fun addAudioListener(listener: (WifiPcProto.PcAudioState?) -> Unit) {
        audioListeners.add(listener)
    }

    fun removeAudioListener(listener: (WifiPcProto.PcAudioState?) -> Unit) {
        audioListeners.remove(listener)
    }

    fun addNowPlayingListener(listener: (WifiPcProto.PcNowPlaying?) -> Unit) {
        nowPlayingListeners.add(listener)
    }

    fun removeNowPlayingListener(listener: (WifiPcProto.PcNowPlaying?) -> Unit) {
        nowPlayingListeners.remove(listener)
    }

    fun addGamepadStatusListener(listener: (Int) -> Unit) {
        gamepadStatusListeners.add(listener)
    }

    fun removeGamepadStatusListener(listener: (Int) -> Unit) {
        gamepadStatusListeners.remove(listener)
    }

    fun addSharingListener(listener: (SharingAvailability) -> Unit) {
        sharingListeners.add(listener)
    }

    fun removeSharingListener(listener: (SharingAvailability) -> Unit) {
        sharingListeners.remove(listener)
    }

    fun currentAudioState(): WifiPcProto.PcAudioState? = audioState
    fun currentNowPlaying(): WifiPcProto.PcNowPlaying? = nowPlayingState
    fun currentGamepadStatus(): Int = gamepadStatus

    fun sharingAvailability(): SharingAvailability = when {
        (serverCaps and WifiPcProto.CAP_SHARING) == 0 -> SharingAvailability.UNSUPPORTED
        !sharingEnabledOnServer -> SharingAvailability.DISABLED
        else -> SharingAvailability.ENABLED
    }

    fun supportsAudioControl(): Boolean = (serverCaps and WifiPcProto.CAP_AUDIO_CONTROL) != 0
    fun supportsNowPlaying(): Boolean = (serverCaps and WifiPcProto.CAP_NOW_PLAYING) != 0
    fun supportsNativeGamepad(): Boolean = (serverCaps and WifiPcProto.CAP_GAMEPAD_XINPUT) != 0
    fun supportsKeyHold(): Boolean = (serverCaps and WifiPcProto.CAP_KEY_HOLD) != 0
    fun supportsSharing(): Boolean = (serverCaps and WifiPcProto.CAP_SHARING) != 0

    private val clipboardRequestLock = Any()
    private val clipboardLock = Any()
    @Volatile private var clipboardLatch: java.util.concurrent.CountDownLatch? = null
    @Volatile private var clipboardResult: WifiPcProto.ClipboardResponse? = null

    private val sharingResultRequestLock = Any()
    private val sharingResultLock = Any()
    @Volatile private var sharingResultLatch: java.util.concurrent.CountDownLatch? = null
    @Volatile private var sharingResultValue: WifiPcProto.SharingResult? = null

    private val appListLock = Any()
    private var appListBuffer = java.io.ByteArrayOutputStream()
    @Volatile private var appListLatch: java.util.concurrent.CountDownLatch? = null
    @Volatile private var appListResult: List<DeviceApp>? = null

    private val iconRequestLock = Any()
    private val iconLock = Any()
    private var iconBuffer = java.io.ByteArrayOutputStream()
    @Volatile private var iconLatch: java.util.concurrent.CountDownLatch? = null
    @Volatile private var iconResult: ByteArray? = null
    private val appListRequestLock = Any()

    override fun currentLedMask(): Int = ledMask

    fun supportsAppLauncher(): Boolean = (serverCaps and WifiPcProto.CAP_APP_LAUNCHER) != 0

    /** Queries installed PC apps & Steam games from `pc-server` (blocking; call on worker thread). */
    fun fetchApps(timeoutMs: Long = 6000L): Result<List<DeviceApp>> {
        if (!isConnected() && targetIp.isNotBlank() && targetToken.isNotBlank()) {
            val latch = java.util.concurrent.CountDownLatch(1)
            val listener: (State) -> Unit = { st ->
                if (st is State.Connected || st is State.NeedsPairing) latch.countDown()
            }
            addStateListener(listener)
            try {
                if (currentState !is State.Connecting && currentState !is State.Connected) {
                    reconnectNow()
                }
                if (!isConnected() && currentState !is State.NeedsPairing) {
                    runCatching { latch.await(3_000L, java.util.concurrent.TimeUnit.MILLISECONDS) }
                }
            } finally {
                removeStateListener(listener)
            }
        }
        if (!isConnected()) {
            val msg = if (currentState is State.NeedsPairing) {
                "PC pairing was cleared — re-pair this Wi-Fi PC first"
            } else {
                "PC not connected over Wi-Fi"
            }
            return Result.failure(IllegalStateException(msg))
        }
        if (!supportsAppLauncher()) {
            return Result.failure(
                IllegalStateException(
                    "PC Server v2.2+ required. If Windows Service is installed, click 'Update Windows Service' in the PC tray icon (or restart tvpower-server.exe), then tap Retry."
                )
            )
        }
        return synchronized(appListRequestLock) {
            val latch = java.util.concurrent.CountDownLatch(1)
            synchronized(appListLock) {
                appListBuffer = java.io.ByteArrayOutputStream()
                appListResult = null
                appListLatch = latch
            }
            val sent = sendTcpSafe(WifiPcProto.OP_LIST_APPS, WifiPcProto.EMPTY)
            if (!sent) {
                synchronized(appListLock) { appListLatch = null }
                return@synchronized Result.failure(IllegalStateException("Failed to request PC app list"))
            }
            val done = runCatching { latch.await(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS) }
                .getOrDefault(false)
            val apps = synchronized(appListLock) {
                appListLatch = null
                appListResult
            }
            if (done && apps != null) {
                Result.success(apps)
            } else {
                Result.failure(IllegalStateException("Timed out waiting for PC app list"))
            }
        }
    }

    /** Launches an allowlisted PC app or Steam game ID on the connected PC. */
    fun launchApp(appId: String) {
        if (appId.isNotBlank()) enqueue(Action.LaunchApp(appId))
    }

    private fun iconCacheFile(appId: String, ensureDir: Boolean = true): java.io.File {
        val dir = java.io.File(appContext.cacheDir, "pc_icons")
        if (ensureDir && !dir.exists()) dir.mkdirs()
        val safe = appId.replace(SAFE_ICON_ID_RE, "_")
        return java.io.File(dir, "$safe.img")
    }

    /** Pure in-memory lookup with zero filesystem syscalls (safe on the UI thread hot path). */
    fun loadCachedAppIconMemoryOnly(appId: String): android.graphics.Bitmap? =
        IconFileCache.loadMemoryOnly(iconCacheFile(appId, ensureDir = false))

    /** Synchronously loads a previously cached native PC icon bitmap, if present. */
    fun loadCachedAppIcon(appId: String): android.graphics.Bitmap? =
        IconFileCache.load(iconCacheFile(appId))

    /**
     * Fetches the native PC/Steam icon for [appId] from `pc-server` over Wi-Fi (blocking; call
     * on a worker thread), caches it locally on disk, and returns the decoded [Bitmap] or null.
     */
    fun fetchAppIcon(appId: String, timeoutMs: Long = 2500L): android.graphics.Bitmap? {
        if (appId.isBlank()) return null
        loadCachedAppIcon(appId)?.let { return it }
        if (!isConnected() || !supportsAppLauncher()) return null

        val bytes = synchronized(iconRequestLock) {
            val latch = java.util.concurrent.CountDownLatch(1)
            synchronized(iconLock) {
                iconBuffer = java.io.ByteArrayOutputStream()
                iconResult = null
                iconLatch = latch
            }
            val sent = sendTcpSafe(WifiPcProto.OP_GET_APP_ICON, appId.toByteArray(StandardCharsets.UTF_8))
            if (!sent) {
                synchronized(iconLock) { iconLatch = null }
                return@synchronized null
            }
            val done = latch.await(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS)
            synchronized(iconLock) {
                iconLatch = null
                if (done) iconResult else null
            }
        } ?: return null

        if (bytes.isEmpty()) return null
        val bmp = runCatching { com.nic.lgpower.core.cache.AppIconCache.decodeBoundedBitmap(bytes) }.getOrNull()
            ?: return null
        val file = iconCacheFile(appId)
        runCatching {
            file.writeBytes(bytes)
            IconFileCache.put(file, bmp)
        }
        return bmp
    }

    fun loadShortcuts(): List<DeviceApp> =
        com.nic.lgpower.devices.common.DeviceShortcutStore.loadActive(AppPrefs.get(appContext))

    fun saveShortcuts(apps: List<DeviceApp>) =
        com.nic.lgpower.devices.common.DeviceShortcutStore.saveActive(AppPrefs.get(appContext), apps)

    private val senderThread: Thread = Thread({ runSenderLoop() }, "wifi-pc-sender").apply {
        isDaemon = true
        start()
    }

    fun state(): State = currentState

    override fun isConnected(): Boolean = currentState is State.Connected && tcpOut != null

    fun isConnectedTo(ip: String): Boolean {
        if (ip.isBlank()) return false
        val st = currentState as? State.Connected ?: return false
        return tcpOut != null && st.ip.equals(ip, ignoreCase = true)
    }

    /** Opens a pairing session with [ip] so the PC shows its 6-digit PIN notification. */
    fun startPairing(ip: String): Result<PairingSession> = runCatching {
        val sock = openBoundTcpSocket(ip, WifiPcProto.TCP_PORT, TCP_CONNECT_TIMEOUT_MS)
        try {
            sock.soTimeout = 15_000
            val input = BufferedInputStream(sock.getInputStream())
            val output = BufferedOutputStream(sock.getOutputStream())
            val phoneName = Build.MODEL?.takeIf { it.isNotBlank() } ?: "Android"
            WifiPcProto.writeFrame(output, WifiPcProto.OP_PAIR_REQ, WifiPcProto.pairReqPayload(phoneName))
            val reply = WifiPcProto.readFrame(input)
                ?: error("PC closed connection before sending pairing challenge")
            if (reply.op == WifiPcProto.OP_AUTH_ERR) {
                val msg = String(reply.payload, StandardCharsets.UTF_8).ifBlank { "Pairing rejected by PC" }
                error(msg)
            }
            if (reply.op != WifiPcProto.OP_PAIR_CHALLENGE) {
                error("Unexpected pairing response from PC")
            }
            sock.soTimeout = 120_000
            PairingSession(sock, input, output)
        } catch (t: Throwable) {
            runCatching { sock.close() }
            throw t
        }
    }

    fun connect(ip: String, token: String, name: String) {
        if (ip.isBlank()) {
            disconnect()
            return
        }
        val alreadySame = synchronized(connLock) {
            wantConnected &&
                targetIp == ip &&
                targetToken == token &&
                ((currentState is State.Connected && tcpOut != null) || currentState is State.Connecting)
        }
        if (alreadySame) {
            publishState(currentState)
            return
        }
        val gen: Int
        synchronized(connLock) {
            wantConnected = true
            targetIp = ip
            targetToken = token
            targetName = name.ifBlank { "PC" }
            connectionGen++
            gen = connectionGen
            closeSocketsLocked()
        }
        if (token.isBlank()) {
            publishState(State.NeedsPairing)
            return
        }
        publishState(State.Connecting)
        Thread({ runConnectionLoop(gen, ip, token, targetName) }, "wifi-pc-conn-$gen").apply {
            isDaemon = true
            start()
        }
    }

    /** Forces a fresh TCP connection to [ip] with [token], tearing down any stale or stuck socket. */
    fun reconnectTo(ip: String, token: String, name: String) {
        if (ip.isBlank()) {
            disconnect()
            return
        }
        synchronized(connLock) {
            // Clear wantConnected before calling connect() so a prior Connected/Connecting state
            // never short-circuits on `alreadySame` after sockets were just closed.
            wantConnected = false
            connectionGen++
            closeSocketsLocked()
        }
        connect(ip, token, name)
    }

    fun reconnectNow() {
        val ip = targetIp
        val token = targetToken
        val name = targetName
        if (ip.isBlank()) return
        reconnectTo(ip, token, name)
    }

    fun disconnect() {
        releaseAll()
        synchronized(connLock) {
            wantConnected = false
            connectionGen++
            closeSocketsLocked()
        }
        publishState(State.Disconnected)
    }

    // ── PcInputSink implementation ────────────────────────────────────────────

    override fun move(dx: Int, dy: Int) {
        if (dx == 0 && dy == 0) return
        pendingDx.addAndGet(dx)
        pendingDy.addAndGet(dy)
        LockSupport.unpark(senderThread)
    }

    override fun scroll(wheel: Int, pan: Int) {
        if (wheel == 0 && pan == 0) return
        if (wheel != 0) pendingWheel.addAndGet(wheel)
        if (pan != 0) pendingPan.addAndGet(pan)
        LockSupport.unpark(senderThread)
    }

    private fun enqueue(action: Action) {
        actions.add(action)
        LockSupport.unpark(senderThread)
    }

    override fun setMouseButton(buttonBit: Int, down: Boolean) = enqueue(Action.MouseButton(buttonBit, down))

    override fun click(buttonBit: Int) = enqueue(Action.Click(buttonBit))

    override fun setModifier(modBit: Int, down: Boolean) = enqueue(Action.ModifierState(modBit, down))

    override fun sendKeyState(keyCode: Int, down: Boolean) = enqueue(Action.KeyState(keyCode, down))

    override fun sendKeyTap(keyCode: Int, modifiers: Int) = enqueue(Action.KeyTap(keyCode, modifiers))

    override fun sendKeyRepeat(keyCode: Int, count: Int, modifiers: Int) {
        if (count > 0) enqueue(Action.KeyRepeat(keyCode, count, modifiers))
    }

    override fun sendShortcut(parsed: HidProtocol.ParsedShortcut) {
        enqueue(
            when (parsed) {
                is HidProtocol.ParsedShortcut.KeyCombo -> Action.KeyCombo(parsed.modifiers, parsed.keyCodes)
                is HidProtocol.ParsedShortcut.ConsumerKey -> Action.ConsumerTap(parsed.usage)
            }
        )
    }

    override fun sendText(text: String) {
        if (text.isNotEmpty()) enqueue(Action.Text(text))
    }

    override fun sendSystemAction(actionId: Int): Boolean {
        enqueue(Action.SystemAction(actionId))
        return true
    }

    fun requestAudioState() = enqueue(Action.GetAudio)

    fun setAudioOutput(deviceId: String) {
        if (deviceId.isNotBlank()) enqueue(Action.SetAudioDevice(deviceId))
    }

    fun setAudioVolume(volumePct: Int, muteMode: Int = WifiPcProto.AUDIO_MUTE_KEEP) {
        enqueue(Action.SetAudioVolume(volumePct, muteMode))
    }

    fun requestNowPlaying() = enqueue(Action.GetNowPlaying)

    fun setGamepadEnabled(enabled: Boolean) = enqueue(Action.GamepadEnable(enabled))

    fun sendGamepadReport(
        buttons: Int,
        lt: Int,
        rt: Int,
        lx: Int,
        ly: Int,
        rx: Int,
        ry: Int,
    ) = enqueue(Action.GamepadReportAction(buttons, lt, rt, lx, ly, rx, ry))

    override fun releaseAll() {
        pendingDx.set(0)
        pendingDy.set(0)
        pendingWheel.set(0)
        pendingPan.set(0)
        enqueue(Action.ReleaseAll)
    }

    /**
     * Blocks until [senderThread] has flushed all previously enqueued TCP actions onto the socket
     * so headless widget taps finish transmitting before Android freezes the background process.
     */
    fun flushPendingActions(timeoutMs: Long = 600L): Boolean {
        val latch = java.util.concurrent.CountDownLatch(1)
        enqueue(Action.Fence(latch))
        return runCatching {
            latch.await(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS)
        }.getOrDefault(false)
    }

    /** Fetches current plain UTF-8 text from the connected PC's clipboard (blocking; call on IO thread). */
    fun fetchClipboard(timeoutMs: Long = 4000L): WifiPcProto.ClipboardResponse {
        return synchronized(clipboardRequestLock) {
            if (!isConnected()) {
                return@synchronized WifiPcProto.ClipboardResponse(WifiPcProto.CLIPBOARD_STATUS_ERROR, "Not connected to PC")
            }
            if (!supportsSharing()) {
                return@synchronized WifiPcProto.ClipboardResponse(WifiPcProto.CLIPBOARD_STATUS_ERROR, "Update TV Power PC Server for clipboard sharing")
            }
            val latch = java.util.concurrent.CountDownLatch(1)
            synchronized(clipboardLock) {
                clipboardResult = null
                clipboardLatch = latch
            }
            val sent = sendTcpSafe(WifiPcProto.OP_GET_CLIPBOARD, WifiPcProto.EMPTY)
            if (!sent) {
                synchronized(clipboardLock) { clipboardLatch = null }
                return@synchronized WifiPcProto.ClipboardResponse(WifiPcProto.CLIPBOARD_STATUS_ERROR, "Not connected to PC")
            }
            val ok = runCatching { latch.await(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS) }.getOrDefault(false)
            synchronized(clipboardLock) {
                clipboardLatch = null
                if (ok) clipboardResult ?: WifiPcProto.ClipboardResponse(WifiPcProto.CLIPBOARD_STATUS_ERROR, "Not connected to PC")
                else WifiPcProto.ClipboardResponse(WifiPcProto.CLIPBOARD_STATUS_ERROR, "Timed out reading PC clipboard")
            }
        }
    }

    /** Sends UTF-8 text to the PC clipboard, optionally pasting immediately (`Ctrl+V` / `Cmd+V`). */
    fun sendClipboard(text: String, pasteNow: Boolean, timeoutMs: Long = 4000L): WifiPcProto.SharingResult {
        val bytes = text.toByteArray(StandardCharsets.UTF_8)
        if (bytes.size > WifiPcProto.MAX_CLIPBOARD_BYTES) {
            return WifiPcProto.SharingResult(WifiPcProto.SHARING_ERR_INVALID, "Clipboard text too large (max 60 KB)")
        }
        return synchronized(sharingResultRequestLock) {
            if (!isConnected()) {
                return@synchronized WifiPcProto.SharingResult(WifiPcProto.SHARING_ERR_IO, "Not connected to PC")
            }
            if (!supportsSharing()) {
                return@synchronized WifiPcProto.SharingResult(WifiPcProto.SHARING_ERR_DISABLED, "Update TV Power PC Server for clipboard sharing")
            }
            val payload = ByteArray(1 + bytes.size)
            payload[0] = if (pasteNow) WifiPcProto.CLIPBOARD_FLAG_PASTE_NOW.toByte() else 0
            System.arraycopy(bytes, 0, payload, 1, bytes.size)
            val latch = java.util.concurrent.CountDownLatch(1)
            synchronized(sharingResultLock) {
                sharingResultValue = null
                sharingResultLatch = latch
            }
            val sent = sendTcpSafe(WifiPcProto.OP_SET_CLIPBOARD, payload)
            if (!sent) {
                synchronized(sharingResultLock) { sharingResultLatch = null }
                return@synchronized WifiPcProto.SharingResult(WifiPcProto.SHARING_ERR_IO, "Not connected to PC")
            }
            val ok = runCatching { latch.await(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS) }.getOrDefault(false)
            synchronized(sharingResultLock) {
                sharingResultLatch = null
                if (ok) sharingResultValue ?: WifiPcProto.SharingResult(WifiPcProto.SHARING_ERR_IO, "Not connected to PC")
                else WifiPcProto.SharingResult(WifiPcProto.SHARING_ERR_IO, "Timed out sending clipboard")
            }
        }
    }

    /** Opens a validated `http://` or `https://` URL in the PC's default browser. */
    fun openUrlOnPc(url: String, timeoutMs: Long = 4000L): WifiPcProto.SharingResult {
        val clean = WifiPcProto.extractHttpUrl(url)
            ?: return WifiPcProto.SharingResult(WifiPcProto.SHARING_ERR_INVALID, "Only http:// and https:// URLs are supported")
        return synchronized(sharingResultRequestLock) {
            if (!isConnected()) {
                return@synchronized WifiPcProto.SharingResult(WifiPcProto.SHARING_ERR_IO, "Not connected to PC")
            }
            if (!supportsSharing()) {
                return@synchronized WifiPcProto.SharingResult(WifiPcProto.SHARING_ERR_DISABLED, "Update TV Power PC Server to open links")
            }
            val latch = java.util.concurrent.CountDownLatch(1)
            synchronized(sharingResultLock) {
                sharingResultValue = null
                sharingResultLatch = latch
            }
            val sent = sendTcpSafe(WifiPcProto.OP_OPEN_URL, clean.toByteArray(StandardCharsets.UTF_8))
            if (!sent) {
                synchronized(sharingResultLock) { sharingResultLatch = null }
                return@synchronized WifiPcProto.SharingResult(WifiPcProto.SHARING_ERR_IO, "Not connected to PC")
            }
            val ok = runCatching { latch.await(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS) }.getOrDefault(false)
            synchronized(sharingResultLock) {
                sharingResultLatch = null
                if (ok) sharingResultValue ?: WifiPcProto.SharingResult(WifiPcProto.SHARING_ERR_IO, "Not connected to PC")
                else WifiPcProto.SharingResult(WifiPcProto.SHARING_ERR_IO, "Timed out opening URL")
            }
        }
    }

    /**
     * Opens a dedicated ChaCha20-Poly1305 encrypted TCP stream in `AUTH_MODE_TRANSFER` so file
     * uploads never contend with mouse/keyboard frames on the control socket. Resolves the latest
     * endpoint from [com.nic.lgpower.core.TvStore] and automatically heals a changed DHCP IP by MAC.
     */
    internal fun openTransferSession(
        deviceId: String,
        initialIp: String,
        mac: String,
        token: String,
        onSocketCreated: ((Socket) -> Unit)? = null,
    ): Triple<Socket, WifiPcCrypto.SessionCipher, Boolean> {
        val prefs = AppPrefs.get(appContext)
        val freshDev = if (deviceId.isNotBlank()) {
            com.nic.lgpower.core.TvStore.list(prefs).firstOrNull { it.id == deviceId }
        } else null
        val resolvedIp = freshDev?.ip?.takeIf { it.isNotBlank() } ?: initialIp
        val resolvedMac = freshDev?.mac?.takeIf { it.isNotBlank() } ?: mac
        val resolvedToken = freshDev?.clientKey?.takeIf { it.isNotBlank() } ?: token

        fun tryConnect(ip: String): Triple<Socket, WifiPcCrypto.SessionCipher, Boolean> {
            val sock = openBoundTcpSocket(ip, WifiPcProto.TCP_PORT, TCP_CONNECT_TIMEOUT_MS)
            onSocketCreated?.invoke(sock)
            var cipher: WifiPcCrypto.SessionCipher? = null
            try {
                sock.soTimeout = 10_000
                val input = BufferedInputStream(sock.getInputStream())
                val output = BufferedOutputStream(sock.getOutputStream())
                val clientNonce = WifiPcCrypto.randomNonce16()
                val initPayload = ByteArray(17)
                System.arraycopy(clientNonce, 0, initPayload, 0, 16)
                initPayload[16] = WifiPcProto.AUTH_MODE_TRANSFER.toByte()
                WifiPcProto.writeFrame(output, WifiPcProto.OP_AUTH_INIT, initPayload)
                val ch = WifiPcProto.readFrame(input)
                    ?: throw java.io.IOException("PC Server does not support file transfers yet — please update TV Power PC Server")
                if (ch.op == WifiPcProto.OP_AUTH_ERR) {
                    val rawMsg = String(ch.payload, StandardCharsets.UTF_8)
                    val friendly = if (rawMsg.contains("Invalid auth challenge", ignoreCase = true) ||
                        rawMsg.contains("Not authenticated", ignoreCase = true)
                    ) {
                        "PC Server does not support file transfers yet — please update TV Power PC Server"
                    } else {
                        rawMsg.ifBlank { "Authentication rejected" }
                    }
                    throw java.io.IOException(friendly)
                }
                if (ch.op != WifiPcProto.OP_AUTH_CHALLENGE || ch.payload.size != 16) {
                    throw java.io.IOException("Unexpected auth challenge on transfer stream")
                }
                val serverNonce = ch.payload
                val proof = WifiPcCrypto.computeAuthProof(resolvedToken, clientNonce, serverNonce)
                val c = WifiPcCrypto.SessionCipher.forClient(resolvedToken, clientNonce, serverNonce)
                cipher = c
                WifiPcProto.writeFrame(output, WifiPcProto.OP_AUTH_PROOF, proof)
                val rawOk = WifiPcProto.readFrame(input) ?: throw java.io.IOException("EOF during transfer auth")
                if (rawOk.op == WifiPcProto.OP_AUTH_ERR) {
                    throw java.io.IOException(String(rawOk.payload, StandardCharsets.UTF_8).ifBlank { "Re-pairing required" })
                }
                if (rawOk.op != WifiPcProto.OP_ENC_FRAME) {
                    throw java.io.IOException("Expected encrypted auth confirmation")
                }
                val authOk = c.decryptFrame(rawOk.payload)
                    ?: throw java.io.IOException("AEAD verification failed on transfer stream")
                if (authOk.op != WifiPcProto.OP_AUTH_OK) {
                    throw java.io.IOException("Unexpected transfer auth reply")
                }
                // Server immediately follows OP_AUTH_OK with OP_SHARING_STATE
                val rawState = WifiPcProto.readFrame(input) ?: throw java.io.IOException("EOF reading sharing state")
                val stateFrame = if (rawState.op == WifiPcProto.OP_ENC_FRAME) {
                    c.decryptFrame(rawState.payload)
                } else null
                val enabled = stateFrame != null &&
                    stateFrame.op == WifiPcProto.OP_SHARING_STATE &&
                    stateFrame.payload.isNotEmpty() &&
                    (stateFrame.payload[0].toInt() and 0xFF) != 0
                return Triple(sock, c, enabled)
            } catch (e: Throwable) {
                cipher?.zeroize()
                runCatching { sock.close() }
                throw e
            }
        }

        return try {
            tryConnect(resolvedIp)
        } catch (firstErr: Exception) {
            if (resolvedMac.isBlank()) throw firstErr
            val healed = findHealedIpCandidateByMac(resolvedIp, resolvedToken, resolvedMac) ?: throw firstErr
            val result = tryConnect(healed.second)
            runCatching {
                com.nic.lgpower.core.TvStore.updateEndpoint(prefs, healed.first.id, healed.second)
            }
            result
        }
    }

    // ── Connection & reader loop ──────────────────────────────────────────────

    private fun v2PinPrefKey(token: String): String =
        "wifi_pc_v2_pin_${WifiPcCrypto.tokenPinId(token)}"

    private fun runConnectionLoop(gen: Int, initialIp: String, token: String, name: String) {
        var ip = initialIp
        var backoffMs = 800L
        var consecutiveFailures = 0
        var ipHealAttempted = false
        var pendingHealedDevice: Pair<com.nic.lgpower.core.TvStore.Tv, String>? = null
        val prefs = AppPrefs.get(appContext)
        val v2PinKey = v2PinPrefKey(token)
        var v2Pinned = prefs.getBoolean(v2PinKey, false)
        var preferLegacyPlainAuth = false
        var authInitEofs = 0
        while (wantConnected && connectionGen == gen) {
            publishState(State.Connecting)
            var sock: Socket? = null
            var uSock: DatagramSocket? = null
            try {
                sock = openBoundTcpSocket(ip, WifiPcProto.TCP_PORT, TCP_CONNECT_TIMEOUT_MS)
                sock.soTimeout = 6000
                val input = BufferedInputStream(sock.getInputStream())
                val output = BufferedOutputStream(sock.getOutputStream())

                var activeCipher: WifiPcCrypto.SessionCipher? = null
                val reply: WifiPcProto.Frame = if (!preferLegacyPlainAuth) {
                    val clientNonce = WifiPcCrypto.randomNonce16()
                    WifiPcProto.writeFrame(output, WifiPcProto.OP_AUTH_INIT, clientNonce)
                    val ch = WifiPcProto.readFrame(input)
                    if (ch == null || ch.op == WifiPcProto.OP_AUTH_ERR) {
                        if (v2Pinned) {
                            // Refuse plaintext downgrade for a PC already verified on V2 encryption!
                            error("V2-pinned PC server rejected OP_AUTH_INIT; refusing plaintext downgrade")
                        }
                        if (ch == null) {
                            authInitEofs++
                            if (authInitEofs < 2) {
                                // Single transient EOF shouldn't immediately downgrade to plaintext OP_AUTH
                                error("Transient EOF during OP_AUTH_INIT; retrying V2 first")
                            }
                        }
                        // Older PC Server (<= v2.4.1) rejects OP_AUTH_INIT with "Not authenticated" or repeated EOF;
                        // transparently retry once with legacy OP_AUTH for zero-friction compatibility.
                        preferLegacyPlainAuth = true
                        runCatching { sock.close() }
                        continue
                    }
                    if (ch.op != WifiPcProto.OP_AUTH_CHALLENGE || ch.payload.size != 16) {
                        error("Unexpected auth challenge: op=${ch.op} len=${ch.payload.size}")
                    }
                    val serverNonce = ch.payload
                    val proof = WifiPcCrypto.computeAuthProof(token, clientNonce, serverNonce)
                    val candidateCipher = WifiPcCrypto.SessionCipher.forClient(token, clientNonce, serverNonce)
                    WifiPcProto.writeFrame(output, WifiPcProto.OP_AUTH_PROOF, proof)
                    val rawReply = WifiPcProto.readFrame(input) ?: error("EOF during encrypted auth")
                    if (rawReply.op == WifiPcProto.OP_AUTH_ERR) {
                        candidateCipher.zeroize()
                        rawReply
                    } else if (rawReply.op == WifiPcProto.OP_ENC_FRAME) {
                        val decrypted = candidateCipher.decryptFrame(rawReply.payload)
                            ?: run {
                                candidateCipher.zeroize()
                                error("AEAD verification failed on OP_AUTH_OK")
                            }
                        activeCipher = candidateCipher
                        decrypted
                    } else {
                        candidateCipher.zeroize()
                        error("Unexpected encrypted auth reply: ${rawReply.op}")
                    }
                } else {
                    if (v2Pinned) {
                        error("Refusing legacy plaintext OP_AUTH for V2-pinned PC")
                    }
                    WifiPcProto.writeFrame(output, WifiPcProto.OP_AUTH, WifiPcProto.authPayload(token))
                    WifiPcProto.readFrame(input) ?: error("EOF during auth")
                }

                if (reply.op == WifiPcProto.OP_AUTH_ERR) {
                    activeCipher?.zeroize()
                    runCatching { sock.close() }
                    if (pendingHealedDevice != null) {
                        // Candidate healed IP failed authentication — revert to original IP and never persist it!
                        pendingHealedDevice = null
                        ip = initialIp
                        synchronized(connLock) {
                            if (connectionGen == gen) targetIp = initialIp
                        }
                        error("Healed IP candidate failed auth; reverted to original IP")
                    }
                    if (connectionGen == gen) {
                        publishState(State.NeedsPairing)
                    }
                    return
                }
                if (reply.op != WifiPcProto.OP_AUTH_OK || reply.payload.size < 8) {
                    activeCipher?.zeroize()
                    error("Unexpected auth reply: ${reply.op}")
                }
                // Pin V2 encryption once verified so future sessions refuse plaintext downgrade.
                if (activeCipher != null && !v2Pinned) {
                    v2Pinned = true
                    prefs.edit().putBoolean(v2PinKey, true).apply()
                }
                // Commit a healed IP only AFTER cryptographic/token authentication succeeded.
                pendingHealedDevice?.let { (savedDev, healedIp) ->
                    com.nic.lgpower.core.TvStore.update(prefs, savedDev.id, savedDev.name, healedIp, savedDev.mac)
                    pendingHealedDevice = null
                }
                val sessionUdpKey = reply.payload.copyOfRange(0, 8)
                val caps = if (reply.payload.size >= 9) reply.payload[8].toInt() and 0xFF else 0
                val targetAddr = InetAddress.getByName(ip)
                uSock = DatagramSocket()
                LanNetwork.networkForTarget(appContext, ip)?.let { net -> runCatching { net.bindSocket(uSock) } }

                synchronized(connLock) {
                    if (!wantConnected || connectionGen != gen) {
                        activeCipher?.zeroize()
                        sessionUdpKey.fill(0)
                        runCatching { sock.close() }
                        runCatching { uSock.close() }
                        return
                    }
                    synchronized(tcpWriteLock) {
                        tcpSocket = sock
                        tcpOut = output
                        sessionCipher = activeCipher
                    }
                    udpSocket = uSock
                    udpTargetAddr = targetAddr
                    udpKey = sessionUdpKey
                    serverCaps = caps
                    udpSeq.set(1)
                    udpGamepadSeq.set(1)
                }

                backoffMs = 800L
                consecutiveFailures = 0
                val connectedNs = System.nanoTime()
                lastServerRxNs = connectedNs
                lastPingTxNs = connectedNs
                lastActivityTxNs = connectedNs
                publishState(State.Connected(ip, name))
                publishSharingAvailability()
                LockSupport.unpark(senderThread)

                // Adaptive keepalive: fast 2.5 s timeout during active typing/input (<=5 s recovery),
                // relaxing to 8 s when idle on screen to cut Wi-Fi radio wakeups ~3x.
                var currentSoTimeout = PING_INTERVAL_MS.toInt()
                sock.soTimeout = currentSoTimeout
                var missedPings = 0
                while (wantConnected && connectionGen == gen) {
                    val desiredTimeout = if ((System.nanoTime() - lastActivityTxNs) < ACTIVE_WINDOW_NS) {
                        PING_INTERVAL_MS.toInt()
                    } else {
                        IDLE_PING_INTERVAL_MS.toInt()
                    }
                    if (desiredTimeout != currentSoTimeout) {
                        currentSoTimeout = desiredTimeout
                        runCatching { sock.soTimeout = currentSoTimeout }
                    }
                    val rawFrame = try {
                        WifiPcProto.readFrame(input)
                    } catch (_: java.net.SocketTimeoutException) {
                        val now = System.nanoTime()
                        val pingAlreadyUnanswered = lastPingTxNs > lastServerRxNs &&
                            (now - lastPingTxNs) >= (PING_INTERVAL_MS * 500_000L)
                        if (missedPings >= MAX_MISSED_PINGS || pingAlreadyUnanswered) {
                            android.util.Log.w("WifiPcClient", "Keepalive timed out for $ip — reconnecting")
                            break
                        }
                        missedPings++
                        val ok = sendTcpSafe(WifiPcProto.OP_PING, WifiPcProto.EMPTY)
                        if (!ok) break
                        continue
                    }
                    if (rawFrame == null) break
                    val frame = if (activeCipher != null) {
                        if (rawFrame.op != WifiPcProto.OP_ENC_FRAME) {
                            android.util.Log.w("WifiPcClient", "Rejected unencrypted frame 0x${rawFrame.op.toString(16)} on encrypted session")
                            break
                        }
                        synchronized(rxCipherLock) {
                            activeCipher.decryptFrame(rawFrame.payload)
                        } ?: run {
                            android.util.Log.w("WifiPcClient", "AEAD verification failed on server frame — reconnecting")
                            break
                        }
                    } else {
                        rawFrame
                    }
                    lastServerRxNs = System.nanoTime()
                    missedPings = 0
                    when (frame.op) {
                        WifiPcProto.OP_AUTH_ERR -> {
                            if (connectionGen == gen) {
                                publishState(State.NeedsPairing)
                            }
                            return
                        }
                        WifiPcProto.OP_LED_STATE -> if (frame.payload.isNotEmpty()) {
                            publishLedMask(frame.payload[0].toInt() and 0xFF)
                        }
                        WifiPcProto.OP_APP_LIST_CHUNK -> if (frame.payload.isNotEmpty()) {
                            val flags = frame.payload[0].toInt() and 0xFF
                            val dataLen = frame.payload.size - 1
                            var finishedLatch: java.util.concurrent.CountDownLatch? = null
                            synchronized(appListLock) {
                                if (dataLen > 0 && appListBuffer.size() < 512 * 1024) {
                                    appListBuffer.write(frame.payload, 1, dataLen)
                                }
                                if ((flags and 0x01) != 0) {
                                    val rawJson = String(appListBuffer.toByteArray(), StandardCharsets.UTF_8)
                                    appListResult = WifiPcProto.parseAppListJson(rawJson)
                                    appListBuffer = java.io.ByteArrayOutputStream()
                                    finishedLatch = appListLatch
                                }
                            }
                            finishedLatch?.countDown()
                        }
                        WifiPcProto.OP_LAUNCH_RESULT -> if (frame.payload.isNotEmpty()) {
                            val ok = (frame.payload[0].toInt() and 0xFF) == 0
                            val msg = if (frame.payload.size > 1) {
                                String(frame.payload, 1, frame.payload.size - 1, StandardCharsets.UTF_8)
                            } else ""
                            onLaunchResult?.invoke(ok, msg)
                        }
                        WifiPcProto.OP_APP_ICON_CHUNK -> if (frame.payload.isNotEmpty()) {
                            val flags = frame.payload[0].toInt() and 0xFF
                            val dataLen = frame.payload.size - 1
                            var finishedLatch: java.util.concurrent.CountDownLatch? = null
                            synchronized(iconLock) {
                                if (dataLen > 0 && iconBuffer.size() < 64 * 1024) {
                                    iconBuffer.write(frame.payload, 1, dataLen)
                                }
                                if ((flags and 0x01) != 0) {
                                    iconResult = iconBuffer.toByteArray()
                                    iconBuffer = java.io.ByteArrayOutputStream()
                                    finishedLatch = iconLatch
                                }
                            }
                            finishedLatch?.countDown()
                        }
                        WifiPcProto.OP_AUDIO_STATE -> {
                            val raw = String(frame.payload, StandardCharsets.UTF_8)
                            val parsed = WifiPcProto.parseAudioStateJson(raw)
                            if (parsed != null) {
                                audioState = parsed
                                audioListeners.forEach { it(parsed) }
                            }
                        }
                        WifiPcProto.OP_NOW_PLAYING_STATE -> {
                            val raw = String(frame.payload, StandardCharsets.UTF_8)
                            val parsed = WifiPcProto.parseNowPlayingJson(raw)
                            if (parsed != null) {
                                nowPlayingState = parsed
                                nowPlayingListeners.forEach { it(parsed) }
                            }
                        }
                        WifiPcProto.OP_GAMEPAD_STATUS -> if (frame.payload.isNotEmpty()) {
                            val st = frame.payload[0].toInt() and 0xFF
                            gamepadStatus = st
                            gamepadStatusListeners.forEach { it(st) }
                        }
                        WifiPcProto.OP_SHARING_STATE -> if (frame.payload.isNotEmpty()) {
                            sharingEnabledOnServer = (frame.payload[0].toInt() and 0xFF) != 0
                            publishSharingAvailability()
                        }
                        WifiPcProto.OP_CLIPBOARD_STATE -> {
                            val parsed = WifiPcProto.parseClipboardState(frame.payload)
                            val latch = synchronized(clipboardLock) {
                                clipboardResult = parsed
                                clipboardLatch
                            }
                            latch?.countDown()
                        }
                        WifiPcProto.OP_SHARING_RESULT -> {
                            val parsed = WifiPcProto.parseSharingResult(frame.payload)
                            val latch = synchronized(sharingResultLock) {
                                sharingResultValue = parsed
                                sharingResultLatch
                            }
                            latch?.countDown()
                        }
                    }
                }
            } catch (e: Exception) {
                android.util.Log.w("WifiPcClient", "Connection to $ip failed: ${e.javaClass.simpleName}: ${e.message}")
                // Retry with backoff
            } finally {
                synchronized(connLock) {
                    if (tcpSocket === sock) {
                        closeSocketsLocked()
                    } else {
                        runCatching { sock?.close() }
                        runCatching { uSock?.close() }
                    }
                }
            }

            if (!wantConnected || connectionGen != gen) break
            if (stateListeners.isEmpty() && consecutiveFailures >= 2) {
                // Stop endless background reconnect loops when no UI/widget is observing this PC
                wantConnected = false
                publishState(State.Disconnected)
                break
            }
            consecutiveFailures++
            // If a candidate healed IP failed to connect/auth, revert to the original IP.
            if (pendingHealedDevice != null) {
                pendingHealedDevice = null
                ip = initialIp
                synchronized(connLock) {
                    if (connectionGen == gen) targetIp = initialIp
                }
            }
            // If the PC's router DHCP lease changed, probe LAN discovery once by saved MAC and
            // seamlessly heal the saved IP only after the candidate IP passes authentication.
            if (consecutiveFailures == 2 && !ipHealAttempted && wantConnected && connectionGen == gen) {
                ipHealAttempted = true
                val candidate = findHealedIpCandidateByMac(ip, token)
                if (candidate != null && candidate.second != ip && wantConnected && connectionGen == gen) {
                    pendingHealedDevice = candidate
                    ip = candidate.second
                    synchronized(connLock) {
                        if (connectionGen == gen) targetIp = candidate.second
                    }
                    consecutiveFailures = 0
                    backoffMs = 800L
                    continue
                }
            }
            // On the first transient blip (e.g. Wi-Fi waking from Doze right as the app regains
            // focus), retry quickly once while staying in Connecting so we never flash an error banner.
            val sleepMs = if (consecutiveFailures == 1) {
                250L
            } else {
                publishState(State.Disconnected)
                backoffMs
            }
            try {
                Thread.sleep(sleepMs)
            } catch (_: InterruptedException) {
                break
            }
            if (consecutiveFailures > 1) {
                backoffMs = (backoffMs * 2).coerceAtMost(30_000L)
            }
        }
    }

    /**
     * Runs a single 1.2 s LAN UDP discovery probe to locate a saved Wi-Fi PC whose router DHCP IP
     * changed, matching strictly on its saved hardware MAC address. Does NOT persist the new IP
     * until authentication against the candidate IP succeeds.
     */
    private fun findHealedIpCandidateByMac(
        failedIp: String,
        token: String,
        explicitMac: String = "",
    ): Pair<com.nic.lgpower.core.TvStore.Tv, String>? {
        val prefs = AppPrefs.get(appContext)
        val saved = com.nic.lgpower.core.TvStore.list(prefs).firstOrNull {
            com.nic.lgpower.core.TvStore.isWifiPc(it) &&
                it.clientKey == token &&
                (it.mac.isNotBlank() || explicitMac.isNotBlank()) &&
                (it.ip.equals(failedIp, ignoreCase = true) ||
                    (explicitMac.isNotBlank() && it.mac.equals(explicitMac, ignoreCase = true)))
        } ?: return null
        val savedMac = saved.mac.trim().ifBlank { explicitMac.trim() }
        if (savedMac.isBlank()) return null
        val found = WifiPcDiscovery.discover(appContext, timeoutMs = 1200).firstOrNull { pc ->
            pc.mac.isNotBlank() &&
                pc.mac.equals(savedMac, ignoreCase = true) &&
                !pc.ip.equals(failedIp, ignoreCase = true) &&
                com.nic.lgpower.core.network.LanHostValidator.isPrivateLanHost(pc.ip)
        } ?: return null
        if (found.os.isNotBlank()) {
            PcModePrefs.setHostOsFromWire(prefs, saved.id, found.os)
        }
        return saved to found.ip
    }

    private fun openBoundTcpSocket(ip: String, port: Int, timeoutMs: Int): Socket {
        if (!com.nic.lgpower.core.network.LanHostValidator.isPrivateLanHost(ip)) {
            throw java.io.IOException("Refused non-LAN host: $ip")
        }
        val net = LanNetwork.networkForTarget(appContext, ip)
        if (net != null) {
            val boundSock = runCatching { net.socketFactory.createSocket() }.getOrNull()
            if (boundSock != null) {
                try {
                    boundSock.tcpNoDelay = true
                    boundSock.keepAlive = true
                    boundSock.connect(InetSocketAddress(ip, port), timeoutMs)
                    return boundSock
                } catch (boundErr: Throwable) {
                    runCatching { boundSock.close() }
                    android.util.Log.w(
                        "WifiPcClient",
                        "Bound TCP connect to $ip:$port failed (${boundErr.javaClass.simpleName}: ${boundErr.message}); retrying unbound",
                    )
                }
            }
        }
        val sock = Socket()
        try {
            sock.tcpNoDelay = true
            sock.keepAlive = true
            sock.connect(InetSocketAddress(ip, port), timeoutMs)
            return sock
        } catch (t: Throwable) {
            runCatching { sock.close() }
            throw t
        }
    }

    private fun closeSocketsLocked() {
        val oldTcp = tcpSocket
        val oldUdp = udpSocket
        val oldCipher: WifiPcCrypto.SessionCipher?
        val oldUdpKey: ByteArray?
        synchronized(tcpWriteLock) {
            tcpSocket = null
            tcpOut = null
            oldCipher = sessionCipher
            sessionCipher = null
        }
        synchronized(udpLock) {
            udpSocket = null
            udpTargetAddr = null
            oldUdpKey = udpKey
            udpKey = null
            oldUdpKey?.fill(0)
        }
        serverCaps = 0
        sharingEnabledOnServer = true
        synchronized(appListLock) {
            appListLatch?.countDown()
            appListLatch = null
        }
        synchronized(iconLock) {
            iconLatch?.countDown()
            iconLatch = null
        }
        synchronized(clipboardLock) {
            clipboardLatch?.countDown()
            clipboardLatch = null
        }
        synchronized(sharingResultLock) {
            sharingResultLatch?.countDown()
            sharingResultLatch = null
        }
        publishSharingAvailability()
        if (oldTcp != null || oldUdp != null || oldCipher != null) {
            AppExecutors.io {
                runCatching { oldTcp?.close() }
                runCatching { oldUdp?.close() }
                if (oldCipher != null) {
                    synchronized(rxCipherLock) {
                        oldCipher.zeroize()
                    }
                }
            }
        }
    }

    // ── Dedicated urgent sender loop ──────────────────────────────────────────

    private fun runSenderLoop() {
        runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_DISPLAY) }
        var lastMotionNs = 0L
        while (true) {
            val action = actions.poll()
            if (action != null) {
                flushMotionDeltas()
                lastMotionNs = System.nanoTime()
                handleAction(action)
                continue
            }

            if (hasPendingMotion()) {
                val now = System.nanoTime()
                val elapsed = now - lastMotionNs
                if (elapsed >= MOTION_INTERVAL_NS) {
                    flushMotionDeltas()
                    lastMotionNs = System.nanoTime()
                    continue
                } else {
                    LockSupport.parkNanos(MOTION_INTERVAL_NS - elapsed)
                    continue
                }
            }

            LockSupport.park()
        }
    }

    private fun hasPendingMotion(): Boolean =
        pendingDx.get() != 0 || pendingDy.get() != 0 ||
            pendingWheel.get() != 0 || pendingPan.get() != 0

    private fun flushMotionDeltas() {
        val dx = pendingDx.getAndSet(0)
        val dy = pendingDy.getAndSet(0)
        val wheel = pendingWheel.getAndSet(0)
        val pan = pendingPan.getAndSet(0)
        if (dx == 0 && dy == 0 && wheel == 0 && pan == 0) return

        val sent = synchronized(udpLock) {
            val uSock = udpSocket
            val addr = udpTargetAddr
            val key = udpKey
            if (uSock != null && addr != null && key != null) {
                val seq = udpSeq.getAndIncrement()
                WifiPcProto.encodeUdpMotion(key, seq, dx, dy, wheel, pan, udpBuf)
                val cipher = sessionCipher
                val pktLen = if (cipher != null) {
                    cipher.appendUdpTag(udpBuf, WifiPcProto.UDP_PACKET_LEN)
                    WifiPcProto.UDP_AUTH_PACKET_LEN
                } else {
                    WifiPcProto.UDP_PACKET_LEN
                }
                udpPacket.address = addr
                udpPacket.port = WifiPcProto.UDP_PORT
                udpPacket.length = pktLen
                runCatching { uSock.send(udpPacket); true }.getOrDefault(false)
            } else {
                false
            }
        }
        if (sent) {
            lastActivityTxNs = System.nanoTime()
            return
        }
        // Fallback to TCP if UDP socket isn't ready
        sendTcpSafe(WifiPcProto.OP_MOUSE_MOVE, WifiPcProto.mouseMovePayload(dx, dy, wheel, pan))
    }

    private fun handleAction(action: Action) {
        when (action) {
            is Action.MouseButton ->
                sendTcpSafe(WifiPcProto.OP_MOUSE_BTN, WifiPcProto.mouseBtnPayload(action.buttonBit, action.down))
            is Action.Click ->
                sendTcpSafe(WifiPcProto.OP_MOUSE_CLICK, WifiPcProto.mouseClickPayload(action.buttonBit))
            is Action.ModifierState ->
                sendTcpSafe(WifiPcProto.OP_KEY_MOD, WifiPcProto.keyModPayload(action.modBit, action.down))
            is Action.KeyState -> {
                if ((serverCaps and WifiPcProto.CAP_KEY_HOLD) != 0) {
                    sendTcpSafe(WifiPcProto.OP_KEY_STATE, WifiPcProto.keyStatePayload(action.keyCode, action.down))
                } else if (action.down) {
                    sendTcpSafe(WifiPcProto.OP_KEY_TAP, WifiPcProto.keyTapPayload(action.keyCode, 0))
                }
            }
            is Action.KeyTap ->
                sendTcpSafe(WifiPcProto.OP_KEY_TAP, WifiPcProto.keyTapPayload(action.keyCode, action.modifiers))
            is Action.KeyRepeat -> {
                if ((serverCaps and WifiPcProto.CAP_KEY_REPEAT) != 0) {
                    sendTcpSafe(
                        WifiPcProto.OP_KEY_REPEAT,
                        WifiPcProto.keyRepeatPayload(action.keyCode, action.count, action.modifiers),
                    )
                } else {
                    val payload = WifiPcProto.keyTapPayload(action.keyCode, action.modifiers)
                    repeat(action.count) {
                        if (!sendTcpSafe(WifiPcProto.OP_KEY_TAP, payload)) return
                    }
                }
            }
            is Action.KeyCombo ->
                sendTcpSafe(WifiPcProto.OP_KEY_COMBO, WifiPcProto.keyComboPayload(action.modifiers, action.keyCodes))
            is Action.Text -> {
                // Chunk large pastes so every UTF-8 frame stays well within MAX_FRAME_LEN (4095 B)
                val text = action.text
                var idx = 0
                while (idx < text.length) {
                    val end = (idx + 900).coerceAtMost(text.length)
                    val safeEnd = if (end < text.length && Character.isHighSurrogate(text[end - 1])) end - 1 else end
                    if (!sendTcpSafe(WifiPcProto.OP_TEXT_UTF8, WifiPcProto.textPayload(text.substring(idx, safeEnd)))) return
                    idx = safeEnd
                }
            }
            is Action.ConsumerTap ->
                sendTcpSafe(WifiPcProto.OP_CONSUMER_TAP, WifiPcProto.consumerTapPayload(action.usage))
            is Action.SystemAction ->
                sendTcpSafe(WifiPcProto.OP_SYS_ACTION, WifiPcProto.sysActionPayload(action.actionId))
            is Action.LaunchApp ->
                sendTcpSafe(WifiPcProto.OP_LAUNCH_APP, WifiPcProto.launchAppPayload(action.appId))
            Action.GetAudio ->
                sendTcpSafe(WifiPcProto.OP_GET_AUDIO, WifiPcProto.EMPTY)
            is Action.SetAudioDevice ->
                sendTcpSafe(WifiPcProto.OP_SET_AUDIO_DEVICE, WifiPcProto.audioDevicePayload(action.deviceId))
            is Action.SetAudioVolume ->
                sendTcpSafe(WifiPcProto.OP_SET_AUDIO_VOLUME, WifiPcProto.audioVolumePayload(action.volumePct, action.muteMode))
            Action.GetNowPlaying ->
                sendTcpSafe(WifiPcProto.OP_GET_NOW_PLAYING, WifiPcProto.EMPTY)
            is Action.GamepadEnable ->
                sendTcpSafe(WifiPcProto.OP_GAMEPAD_ENABLE, WifiPcProto.gamepadEnablePayload(action.enabled))
            is Action.GamepadReportAction -> {
                val sentUdp = synchronized(udpLock) {
                    val uSock = udpSocket
                    val addr = udpTargetAddr
                    val key = udpKey
                    if (uSock != null && addr != null && key != null) {
                        val seq = udpGamepadSeq.getAndIncrement()
                        WifiPcProto.encodeUdpGamepad(
                            key, seq, action.buttons, action.lt, action.rt,
                            action.lx, action.ly, action.rx, action.ry, udpGamepadBuf,
                        )
                        val cipher = sessionCipher
                        val pktLen = if (cipher != null) {
                            cipher.appendUdpTag(udpGamepadBuf, WifiPcProto.UDP_GAMEPAD_PACKET_LEN)
                            WifiPcProto.UDP_AUTH_GAMEPAD_PACKET_LEN
                        } else {
                            WifiPcProto.UDP_GAMEPAD_PACKET_LEN
                        }
                        udpGamepadPacket.address = addr
                        udpGamepadPacket.port = WifiPcProto.UDP_PORT
                        udpGamepadPacket.length = pktLen
                        runCatching { uSock.send(udpGamepadPacket); true }.getOrDefault(false)
                    } else {
                        false
                    }
                }
                if (!sentUdp) {
                    sendTcpSafe(
                        WifiPcProto.OP_GAMEPAD_STATE,
                        WifiPcProto.encodeGamepadReport(
                            action.buttons, action.lt, action.rt,
                            action.lx, action.ly, action.rx, action.ry,
                        ),
                    )
                }
            }
            Action.ReleaseAll ->
                sendTcpSafe(WifiPcProto.OP_RELEASE_ALL, WifiPcProto.EMPTY)
            is Action.Fence ->
                action.latch.countDown()
        }
    }

    private val tcpWriteLock = Any()

    private fun sendTcpSafe(op: Int, payload: ByteArray): Boolean {
        var failedSock: Socket? = null
        val ok = synchronized(tcpWriteLock) {
            val sock = tcpSocket
            val out = tcpOut ?: return false
            val cipher = sessionCipher
            try {
                if (cipher != null) {
                    val sealed = cipher.encryptFrame(op, payload)
                    WifiPcProto.writeFrame(out, WifiPcProto.OP_ENC_FRAME, sealed)
                } else {
                    WifiPcProto.writeFrame(out, op, payload)
                }
                val now = System.nanoTime()
                if (op == WifiPcProto.OP_PING) {
                    lastPingTxNs = now
                } else {
                    lastActivityTxNs = now
                    if (now - lastServerRxNs >= ACTIVE_PING_PROBE_NS &&
                        now - lastPingTxNs >= ACTIVE_PING_PROBE_NS
                    ) {
                        // Piggyback a small liveness probe during active typing/input so a silently
                        // half-open TCP socket is caught right away instead of waiting for idle timeout.
                        lastPingTxNs = now
                        if (cipher != null) {
                            val sealedPing = cipher.encryptFrame(WifiPcProto.OP_PING, WifiPcProto.EMPTY)
                            WifiPcProto.writeFrame(out, WifiPcProto.OP_ENC_FRAME, sealedPing)
                        } else {
                            WifiPcProto.writeFrame(out, WifiPcProto.OP_PING, WifiPcProto.EMPTY)
                        }
                    }
                }
                true
            } catch (e: Exception) {
                android.util.Log.w("WifiPcClient", "TCP write failed (op=0x${op.toString(16)}): ${e.message}")
                failedSock = sock
                false
            }
        }
        if (!ok && failedSock != null) {
            synchronized(connLock) {
                if (tcpSocket === failedSock) {
                    closeSocketsLocked()
                } else {
                    runCatching { failedSock.close() }
                }
            }
        }
        return ok
    }

    private fun publishState(state: State) {
        currentState = state
        if (state !is State.Connected) {
            publishLedMask(0)
            audioState = null
            nowPlayingState = null
            gamepadStatus = WifiPcProto.GAMEPAD_STATUS_INACTIVE
            audioListeners.forEach { it(null) }
            nowPlayingListeners.forEach { it(null) }
            gamepadStatusListeners.forEach { it(WifiPcProto.GAMEPAD_STATUS_INACTIVE) }
        }
        stateListeners.forEach { it(state) }
    }

    private fun publishLedMask(mask: Int) {
        val masked = mask and 0x1F
        if (ledMask != masked) {
            ledMask = masked
            onLedStateChanged?.invoke(masked)
        }
    }
}
