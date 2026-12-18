package com.nic.lgpower

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHidDevice
import android.bluetooth.BluetoothHidDeviceAppQosSettings
import android.bluetooth.BluetoothHidDeviceAppSdpSettings
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Process
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.locks.LockSupport

/**
 * Low-latency Bluetooth HID Device Profile client (API 28+) that turns the phone into a
 * native Bluetooth Mouse + Keyboard combo for Windows, macOS, Linux, or any HID host.
 *
 * Motion and scroll deltas are coalesced lock-free via Atomics and drained on a dedicated
 * high-priority sender thread with pre-allocated report buffers (zero allocations per move).
 */
class BluetoothHidClient private constructor(context: Context) : PcInputSink {

    sealed class State {
        data object Unsupported : State()
        data object NeedsPermission : State()
        data object BluetoothOff : State()
        data object Disconnected : State()
        data object Connecting : State()
        data class Connected(val address: String, val name: String) : State()
    }

    data class BondedHost(val address: String, val name: String)

    companion object {
        // 5 ms (200 Hz) motion coalescing ceiling keeps HCI TX queue clear with 0 ms first-packet lag.
        private const val MOTION_INTERVAL_NS = 5_000_000L
        // Keep-warm 0-delta heartbeat while the PC touchpad is active in foreground so Windows
        // Bluetooth stays in low-latency Active mode instead of sleeping in 300-500ms Sniff mode.
        private const val KEEP_ACTIVE_INTERVAL_NS = 150_000_000L

        @Volatile private var instance: BluetoothHidClient? = null

        fun getInstance(context: Context): BluetoothHidClient =
            instance ?: synchronized(this) {
                instance ?: BluetoothHidClient(context.applicationContext).also { instance = it }
            }

        fun isSupported(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P

        fun requiredPermissions(): Array<String> =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                arrayOf(
                    Manifest.permission.BLUETOOTH_CONNECT,
                    Manifest.permission.BLUETOOTH_ADVERTISE,
                    Manifest.permission.BLUETOOTH_SCAN,
                )
            } else {
                arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
            }

        fun hasConnectPermission(context: Context): Boolean =
            Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
                ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) ==
                PackageManager.PERMISSION_GRANTED

        fun hasAdvertisePermission(context: Context): Boolean =
            Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
                ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_ADVERTISE) ==
                PackageManager.PERMISSION_GRANTED

        fun hasScanPermission(context: Context): Boolean =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_SCAN) ==
                    PackageManager.PERMISSION_GRANTED
            } else {
                ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
                    PackageManager.PERMISSION_GRANTED
            }
    }

    private sealed class Action {
        data class Click(val buttonBit: Int) : Action()
        data class KeyCombo(val modifiers: Int, val keyCodes: IntArray) : Action()
        data class KeyTap(val modifiers: Int, val keyCode: Int) : Action()
        data class KeyRepeat(val modifiers: Int, val keyCode: Int, val count: Int) : Action()
        data class ModifierState(val modBit: Int, val down: Boolean) : Action()
        data class Text(val text: String) : Action()
        data class ConsumerTap(val usage: Int) : Action()
        data object ReleaseAll : Action()
    }

    private val appContext = context.applicationContext
    private val callbackExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "bt-hid-cb").apply { isDaemon = true }
    }

    private val lock = Any()
    @Volatile private var hidProxy: BluetoothHidDevice? = null
    @Volatile private var appRegistered = false
    @Volatile private var proxyRequested = false
    @Volatile private var targetAddress: String = ""
    @Volatile private var connectedDevice: BluetoothDevice? = null
    @Volatile private var currentState: State = State.Disconnected

    // Lock-free hot path for 120Hz+ touchpad deltas
    private val pendingDx = AtomicInteger(0)
    private val pendingDy = AtomicInteger(0)
    private val pendingWheel = AtomicInteger(0)
    private val pendingPan = AtomicInteger(0)
    private val buttonMask = AtomicInteger(0)
    private val buttonDirty = AtomicBoolean(false)
    private val actions = ConcurrentLinkedQueue<Action>()
    @Volatile private var heldModifiers = 0
    @Volatile private var lastReportNs = 0L
    @Volatile private var keepActive = false

    // Pre-allocated report buffers used exclusively on senderThread
    private val mouseBuf = ByteArray(5)
    private val keyBuf = ByteArray(8)
    private val consumerBuf = ByteArray(2)
    private val zeroKeyBuf = ByteArray(8)
    private val zeroMouseBuf = ByteArray(5)
    private val zeroConsumerBuf = ByteArray(2)

    @Volatile var onStateChanged: ((State) -> Unit)? = null
    @Volatile var onAnyHostConnected: ((address: String, name: String) -> Unit)? = null
    @Volatile var onLedStateChanged: ((Int) -> Unit)? = null
    @Volatile private var ledMask: Int = 0

    override fun currentLedMask(): Int = ledMask
    @Volatile var onRegistrationChanged: ((Boolean) -> Unit)? = null
    private val pendingRegisteredCallbacks = ConcurrentLinkedQueue<() -> Unit>()

    private val senderThread: Thread = Thread({ runSenderLoop() }, "bt-hid-sender").apply {
        isDaemon = true
        start()
    }

    private fun adapter(): BluetoothAdapter? =
        (appContext.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter

    fun isBluetoothEnabled(): Boolean = adapter()?.isEnabled == true

    fun isAppRegistered(): Boolean = appRegistered && hidProxy != null

    @SuppressLint("MissingPermission")
    fun isDiscoverable(): Boolean {
        if (!hasConnectPermission(appContext)) return false
        return runCatching {
            adapter()?.scanMode == BluetoothAdapter.SCAN_MODE_CONNECTABLE_DISCOVERABLE
        }.getOrDefault(false)
    }

    @SuppressLint("MissingPermission")
    fun getLocalDeviceName(): String? {
        if (!hasConnectPermission(appContext)) return null
        return runCatching { adapter()?.name?.takeIf { it.isNotBlank() } }.getOrNull()
    }

    @SuppressLint("MissingPermission")
    fun setLocalDeviceName(name: String): Boolean {
        val clean = name.trim()
        if (clean.isEmpty() || !hasConnectPermission(appContext)) return false
        val bt = adapter() ?: return false
        if (!bt.isEnabled) return false
        return runCatching { bt.setName(clean) }.getOrDefault(false)
    }

    /** Runs [callback] immediately if the HID profile is registered, or as soon as registration finishes. */
    fun whenRegistered(callback: () -> Unit) {
        if (isAppRegistered()) {
            callback()
            return
        }
        pendingRegisteredCallbacks.add(callback)
        start()
    }

    @SuppressLint("MissingPermission")
    fun startDiscoveryScan(): Boolean {
        if (!isSupported() || !hasScanPermission(appContext)) return false
        val bt = adapter() ?: return false
        if (!bt.isEnabled) return false
        return runCatching {
            if (bt.isDiscovering) bt.cancelDiscovery()
            bt.startDiscovery()
        }.getOrDefault(false)
    }

    @SuppressLint("MissingPermission")
    fun stopDiscoveryScan() {
        if (!hasScanPermission(appContext)) return
        val bt = adapter() ?: return
        runCatching { if (bt.isDiscovering) bt.cancelDiscovery() }
    }

    @SuppressLint("MissingPermission")
    fun bondDevice(address: String): Boolean {
        if (!isSupported() || !hasConnectPermission(appContext)) return false
        val bt = adapter() ?: return false
        if (!bt.isEnabled) return false
        stopDiscoveryScan()
        val dev = runCatching { bt.getRemoteDevice(address) }.getOrNull() ?: return false
        if (dev.bondState == BluetoothDevice.BOND_BONDED) {
            connectAddress(address)
            return true
        }
        return runCatching { dev.createBond() }.getOrDefault(false)
    }

    fun state(): State = currentState

    override fun isConnected(): Boolean = connectedDevice != null && hidProxy != null && appRegistered

    fun connectedAddress(): String? = connectedDevice?.address

    @SuppressLint("MissingPermission")
    fun bondedDevices(): List<BondedHost> {
        if (!isSupported() || !hasConnectPermission(appContext)) return emptyList()
        val bt = adapter() ?: return emptyList()
        if (!bt.isEnabled) return emptyList()
        return runCatching {
            bt.bondedDevices
                .orEmpty()
                .map { BondedHost(it.address, it.name?.takeIf { n -> n.isNotBlank() } ?: it.address) }
                .sortedBy { it.name.lowercase() }
        }.getOrDefault(emptyList())
    }

    /**
     * Ensures the Bluetooth HID Device profile proxy is bound and our combo SDP descriptor is
     * registered. Optionally initiates a connection to [address] once ready.
     */
    @SuppressLint("MissingPermission")
    fun start(address: String = "") {
        if (!isSupported()) {
            publishState(State.Unsupported)
            return
        }
        if (!hasConnectPermission(appContext)) {
            publishState(State.NeedsPermission)
            return
        }
        val bt = adapter()
        if (bt == null || !bt.isEnabled) {
            publishState(State.BluetoothOff)
            return
        }

        if (address.isNotBlank()) {
            targetAddress = address
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            startApi28(bt)
        }
    }

    @RequiresApi(Build.VERSION_CODES.P)
    @SuppressLint("MissingPermission")
    private fun startApi28(bt: BluetoothAdapter) {
        val currentConnected = connectedDevice
        if (appRegistered && hidProxy != null) {
            if (targetAddress.isNotBlank()) {
                if (currentConnected?.address.equals(targetAddress, ignoreCase = true)) {
                    publishState(State.Connected(currentConnected!!.address, safeName(currentConnected)))
                } else {
                    connectAddress(targetAddress)
                }
            } else if (currentConnected != null) {
                publishState(State.Connected(currentConnected.address, safeName(currentConnected)))
            } else {
                publishState(State.Disconnected)
            }
            return
        }

        synchronized(lock) {
            val proxy = hidProxy
            if (proxy != null) {
                registerHidAppLocked(proxy)
                return
            }
            if (proxyRequested) return
            proxyRequested = true
        }
        if (targetAddress.isNotBlank()) publishState(State.Connecting)
        bt.getProfileProxy(appContext, profileListener, BluetoothProfile.HID_DEVICE)
    }

    @SuppressLint("MissingPermission")
    fun connectAddress(address: String) {
        if (address.isBlank() || !isSupported() || !hasConnectPermission(appContext)) return
        targetAddress = address
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return
        val bt = adapter()
        if (bt == null || !bt.isEnabled) {
            publishState(State.BluetoothOff)
            return
        }
        val proxy = hidProxy
        if (proxy == null || !appRegistered) {
            start(address)
            return
        }
        val current = connectedDevice
        if (current != null && current.address.equals(address, ignoreCase = true)) {
            publishState(State.Connected(current.address, safeName(current)))
            return
        }
        val target = runCatching { bt.getRemoteDevice(address) }.getOrNull() ?: run {
            publishState(State.Disconnected)
            return
        }
        publishState(State.Connecting)
        callbackExecutor.execute {
            runCatching {
                if (current != null && !current.address.equals(address, ignoreCase = true)) {
                    proxy.disconnect(current)
                }
                val ok = proxy.connect(target)
                if (!ok && connectedDevice == null) {
                    publishState(State.Disconnected)
                }
            }.onFailure {
                if (connectedDevice == null) publishState(State.Disconnected)
            }
        }
    }

    /** Disconnects any active HID host while keeping the profile ready for quick re-entry. */
    @SuppressLint("MissingPermission")
    fun disconnectHost() {
        releaseAll()
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return
        val proxy = hidProxy ?: return
        val dev = connectedDevice ?: return
        if (!hasConnectPermission(appContext)) return
        callbackExecutor.execute {
            runCatching { proxy.disconnect(dev) }
        }
    }

    // ── Low-latency Input API ─────────────────────────────────────────────────

    /**
     * Keeps the Bluetooth Classic ACL link out of Sniff mode while the PC touchpad is actively
     * open on screen, eliminating the 200-500ms wakeup lag on initial touch after pausing.
     * Automatically pauses when set to false (e.g. on Activity onPause).
     */
    fun setKeepActive(active: Boolean) {
        keepActive = active
        if (active) LockSupport.unpark(senderThread)
    }

    override fun wakeLink() {
        if (!isConnected()) return
        if (System.nanoTime() - lastReportNs > 120_000_000L) {
            buttonDirty.set(true)
            LockSupport.unpark(senderThread)
        }
    }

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

    override fun setMouseButton(buttonBit: Int, down: Boolean) {
        while (true) {
            val prev = buttonMask.get()
            val next = if (down) (prev or buttonBit) else (prev and buttonBit.inv())
            if (prev == next) return
            if (buttonMask.compareAndSet(prev, next)) break
        }
        buttonDirty.set(true)
        LockSupport.unpark(senderThread)
    }

    private fun enqueue(action: Action) {
        actions.add(action)
        LockSupport.unpark(senderThread)
    }

    override fun click(buttonBit: Int) = enqueue(Action.Click(buttonBit))

    override fun setModifier(modBit: Int, down: Boolean) = enqueue(Action.ModifierState(modBit, down))

    override fun sendKeyTap(keyCode: Int, modifiers: Int) = enqueue(Action.KeyTap(modifiers, keyCode))

    override fun sendKeyRepeat(keyCode: Int, count: Int, modifiers: Int) {
        if (count > 0) enqueue(Action.KeyRepeat(modifiers, keyCode, count))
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

    override fun releaseAll() {
        buttonMask.set(0)
        pendingDx.set(0)
        pendingDy.set(0)
        pendingWheel.set(0)
        pendingPan.set(0)
        enqueue(Action.ReleaseAll)
    }

    // ── Dedicated urgent sender loop ──────────────────────────────────────────

    private fun runSenderLoop() {
        runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_DISPLAY) }
        var lastMotionNs = 0L
        while (true) {
            val action = actions.poll()
            if (action != null) {
                // Flush any queued pointer movement immediately before executing a click or keystroke
                flushMouseDeltas()
                lastMotionNs = System.nanoTime()
                handleAction(action)
                continue
            }

            if (buttonDirty.get()) {
                val hadMotion = hasPendingMotion()
                flushMouseDeltas()
                if (hadMotion) lastMotionNs = System.nanoTime()
                continue
            }

            if (hasPendingMotion()) {
                val now = System.nanoTime()
                val elapsed = now - lastMotionNs
                if (elapsed >= MOTION_INTERVAL_NS) {
                    flushMouseDeltas()
                    lastMotionNs = System.nanoTime()
                } else {
                    // Coalesce sub-5ms touch bursts without adding delay to the initial movement
                    LockSupport.parkNanos(MOTION_INTERVAL_NS - elapsed)
                }
                continue
            }

            if (keepActive && isConnected()) {
                val now = System.nanoTime()
                val idleNs = now - lastReportNs
                if (idleNs >= KEEP_ACTIVE_INTERVAL_NS) {
                    // Silent 0-delta report keeps Bluetooth radio in Active mode (0 px cursor change)
                    HidProtocol.fillMouseReport(mouseBuf, buttonMask.get(), 0, 0, 0, 0)
                    sendReport(HidProtocol.REPORT_ID_MOUSE, mouseBuf)
                    lastReportNs = System.nanoTime()
                } else {
                    LockSupport.parkNanos(KEEP_ACTIVE_INTERVAL_NS - idleNs)
                }
                continue
            }

            LockSupport.park()
        }
    }

    private fun hasPendingMotion(): Boolean =
        pendingDx.get() != 0 || pendingDy.get() != 0 || pendingWheel.get() != 0 || pendingPan.get() != 0

    @SuppressLint("MissingPermission")
    private fun flushMouseDeltas(): Boolean {
        val rawDx = pendingDx.getAndSet(0)
        val rawDy = pendingDy.getAndSet(0)
        val rawWheel = pendingWheel.getAndSet(0)
        val rawPan = pendingPan.getAndSet(0)
        val dirtyBtn = buttonDirty.getAndSet(false)
        if (rawDx == 0 && rawDy == 0 && rawWheel == 0 && rawPan == 0 && !dirtyBtn) return false

        val dx = rawDx.coerceIn(-127, 127)
        val dy = rawDy.coerceIn(-127, 127)
        val wheel = rawWheel.coerceIn(-127, 127)
        val pan = rawPan.coerceIn(-127, 127)
        if (rawDx != dx) pendingDx.addAndGet(rawDx - dx)
        if (rawDy != dy) pendingDy.addAndGet(rawDy - dy)
        if (rawWheel != wheel) pendingWheel.addAndGet(rawWheel - wheel)
        if (rawPan != pan) pendingPan.addAndGet(rawPan - pan)

        HidProtocol.fillMouseReport(mouseBuf, buttonMask.get(), dx, dy, wheel, pan)
        sendReport(HidProtocol.REPORT_ID_MOUSE, mouseBuf)
        lastReportNs = System.nanoTime()
        return true
    }

    private fun handleAction(action: Action) {
        when (action) {
            is Action.Click -> {
                val base = buttonMask.get()
                HidProtocol.fillMouseReport(mouseBuf, base or action.buttonBit, 0, 0, 0, 0)
                sendReport(HidProtocol.REPORT_ID_MOUSE, mouseBuf)
                sleepQuiet(6L)
                HidProtocol.fillMouseReport(mouseBuf, base and action.buttonBit.inv(), 0, 0, 0, 0)
                sendReport(HidProtocol.REPORT_ID_MOUSE, mouseBuf)
            }
            is Action.ModifierState -> {
                val next = if (action.down) heldModifiers or action.modBit else heldModifiers and action.modBit.inv()
                if (next != heldModifiers) {
                    heldModifiers = next
                    HidProtocol.fillKeyboardReport(keyBuf, heldModifiers)
                    sendReport(HidProtocol.REPORT_ID_KEYBOARD, keyBuf)
                }
            }
            is Action.KeyTap -> {
                HidProtocol.fillKeyboardReport(keyBuf, heldModifiers or action.modifiers, intArrayOf(action.keyCode))
                sendReport(HidProtocol.REPORT_ID_KEYBOARD, keyBuf)
                sleepQuiet(8L)
                HidProtocol.fillKeyboardReport(keyBuf, heldModifiers)
                sendReport(HidProtocol.REPORT_ID_KEYBOARD, keyBuf)
            }
            is Action.KeyRepeat -> {
                val mods = heldModifiers or action.modifiers
                repeat(action.count) {
                    HidProtocol.fillKeyboardReport(keyBuf, mods, intArrayOf(action.keyCode))
                    sendReport(HidProtocol.REPORT_ID_KEYBOARD, keyBuf)
                    sleepQuiet(4L)
                    HidProtocol.fillKeyboardReport(keyBuf, heldModifiers)
                    sendReport(HidProtocol.REPORT_ID_KEYBOARD, keyBuf)
                    sleepQuiet(2L)
                }
            }
            is Action.KeyCombo -> {
                HidProtocol.fillKeyboardReport(keyBuf, heldModifiers or action.modifiers, action.keyCodes)
                sendReport(HidProtocol.REPORT_ID_KEYBOARD, keyBuf)
                sleepQuiet(14L)
                HidProtocol.fillKeyboardReport(keyBuf, heldModifiers)
                sendReport(HidProtocol.REPORT_ID_KEYBOARD, keyBuf)
            }
            is Action.Text -> {
                for (ch in action.text) {
                    val mapped = HidProtocol.charToHid(ch) ?: continue
                    val (mod, code) = mapped
                    HidProtocol.fillKeyboardReport(keyBuf, heldModifiers or mod, intArrayOf(code))
                    sendReport(HidProtocol.REPORT_ID_KEYBOARD, keyBuf)
                    sleepQuiet(6L)
                    HidProtocol.fillKeyboardReport(keyBuf, heldModifiers)
                    sendReport(HidProtocol.REPORT_ID_KEYBOARD, keyBuf)
                    sleepQuiet(4L)
                }
            }
            is Action.ConsumerTap -> {
                HidProtocol.fillConsumerReport(consumerBuf, action.usage)
                sendReport(HidProtocol.REPORT_ID_CONSUMER, consumerBuf)
                sleepQuiet(25L)
                sendReport(HidProtocol.REPORT_ID_CONSUMER, zeroConsumerBuf)
            }
            Action.ReleaseAll -> {
                heldModifiers = 0
                buttonMask.set(0)
                sendReport(HidProtocol.REPORT_ID_MOUSE, zeroMouseBuf)
                sendReport(HidProtocol.REPORT_ID_KEYBOARD, zeroKeyBuf)
                sendReport(HidProtocol.REPORT_ID_CONSUMER, zeroConsumerBuf)
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun sendReport(reportId: Int, data: ByteArray) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return
        val proxy = hidProxy ?: return
        val host = connectedDevice ?: return
        if (!appRegistered) return
        val sent = runCatching { proxy.sendReport(host, reportId, data) }.getOrDefault(false)
        if (!sent) {
            val st = runCatching { proxy.getConnectionState(host) }.getOrDefault(BluetoothProfile.STATE_DISCONNECTED)
            if (st != BluetoothProfile.STATE_CONNECTED) {
                connectedDevice = null
                heldModifiers = 0
                buttonMask.set(0)
                publishState(State.Disconnected)
            }
        }
    }

    private fun sleepQuiet(ms: Long) {
        runCatching { Thread.sleep(ms) }
    }

    private fun publishState(state: State) {
        currentState = state
        if (state !is State.Connected) {
            publishLedMask(0)
        }
        onStateChanged?.invoke(state)
    }

    private fun publishLedMask(mask: Int) {
        val masked = mask and 0x1F
        if (ledMask != masked) {
            ledMask = masked
            onLedStateChanged?.invoke(masked)
        }
    }

    @SuppressLint("MissingPermission")
    private fun safeName(device: BluetoothDevice): String =
        runCatching { device.name?.takeIf { it.isNotBlank() } }.getOrNull() ?: device.address

    // ── BluetoothProfile / BluetoothHidDevice callbacks (API 28+) ─────────────

    private val profileListener = object : BluetoothProfile.ServiceListener {
        override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
            if (profile != BluetoothProfile.HID_DEVICE || Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return
            val hid = proxy as? BluetoothHidDevice ?: return
            synchronized(lock) {
                hidProxy = hid
                proxyRequested = false
                registerHidAppLocked(hid)
            }
        }

        override fun onServiceDisconnected(profile: Int) {
            if (profile != BluetoothProfile.HID_DEVICE) return
            synchronized(lock) {
                hidProxy = null
                appRegistered = false
                proxyRequested = false
                connectedDevice = null
            }
            publishState(State.Disconnected)
        }
    }

    @RequiresApi(Build.VERSION_CODES.P)
    @SuppressLint("MissingPermission")
    private fun registerHidAppLocked(hid: BluetoothHidDevice) {
        if (appRegistered || !hasConnectPermission(appContext)) return
        val sdp = BluetoothHidDeviceAppSdpSettings(
            "TV Power Remote",
            "Bluetooth Mouse & Keyboard",
            "TV Power",
            BluetoothHidDevice.SUBCLASS1_COMBO,
            HidProtocol.DESCRIPTOR,
        )
        val outQos = BluetoothHidDeviceAppQosSettings(
            BluetoothHidDeviceAppQosSettings.SERVICE_BEST_EFFORT,
            800,
            9,
            0,
            11250,
            BluetoothHidDeviceAppQosSettings.MAX,
        )
        val cb = hidCallbackApi28()
        val started = runCatching {
            hid.registerApp(sdp, null, outQos, callbackExecutor, cb)
        }.getOrDefault(false) || runCatching {
            hid.registerApp(sdp, null, null, callbackExecutor, cb)
        }.getOrDefault(false)
        if (!started) {
            // A previous registration from an earlier session can block registerApp; reset once.
            callbackExecutor.execute {
                runCatching { hid.unregisterApp() }
                sleepQuiet(150L)
                val retryOk = runCatching {
                    hid.registerApp(sdp, null, outQos, callbackExecutor, cb)
                }.getOrDefault(false) || runCatching {
                    hid.registerApp(sdp, null, null, callbackExecutor, cb)
                }.getOrDefault(false)
                if (!retryOk) {
                    onRegistrationChanged?.invoke(false)
                    publishState(State.Disconnected)
                }
            }
        }
    }

    @RequiresApi(Build.VERSION_CODES.P)
    private fun hidCallbackApi28(): BluetoothHidDevice.Callback = object : BluetoothHidDevice.Callback() {
        @SuppressLint("MissingPermission")
        override fun onAppStatusChanged(pluggedDevice: BluetoothDevice?, registered: Boolean) {
            appRegistered = registered
            onRegistrationChanged?.invoke(registered)
            if (!registered) {
                connectedDevice = null
                publishState(State.Disconnected)
                return
            }
            while (true) {
                val cb = pendingRegisteredCallbacks.poll() ?: break
                runCatching { cb() }
            }
            val proxy = hidProxy
            if (proxy != null && hasConnectPermission(appContext)) {
                val alreadyConnected = runCatching { proxy.connectedDevices }.getOrDefault(emptyList())
                val existing = alreadyConnected.firstOrNull {
                    targetAddress.isBlank() || it.address.equals(targetAddress, ignoreCase = true)
                }
                if (existing != null) {
                    connectedDevice = existing
                    val name = safeName(existing)
                    publishState(State.Connected(existing.address, name))
                    onAnyHostConnected?.invoke(existing.address, name)
                    return
                }
            }
            val addr = targetAddress
            if (addr.isNotBlank()) {
                connectAddress(addr)
            } else if (pluggedDevice != null) {
                if (proxy != null && hasConnectPermission(appContext)) {
                    runCatching { proxy.connect(pluggedDevice) }
                }
            }
        }

        @SuppressLint("MissingPermission")
        override fun onConnectionStateChanged(device: BluetoothDevice?, state: Int) {
            when (state) {
                BluetoothProfile.STATE_CONNECTED -> {
                    if (device != null) {
                        connectedDevice = device
                        val name = safeName(device)
                        publishState(State.Connected(device.address, name))
                        onAnyHostConnected?.invoke(device.address, name)
                        if (keepActive) LockSupport.unpark(senderThread)
                    }
                }
                BluetoothProfile.STATE_CONNECTING -> {
                    publishState(State.Connecting)
                }
                BluetoothProfile.STATE_DISCONNECTED -> {
                    if (device == null || connectedDevice?.address == device.address) {
                        connectedDevice = null
                        heldModifiers = 0
                        buttonMask.set(0)
                        publishState(State.Disconnected)
                    }
                }
            }
        }

        @SuppressLint("MissingPermission")
        override fun onGetReport(device: BluetoothDevice?, type: Byte, id: Byte, bufferSize: Int) {
            val proxy = hidProxy ?: return
            val host = device ?: return
            if (!hasConnectPermission(appContext)) return
            val empty = when (id.toInt()) {
                HidProtocol.REPORT_ID_KEYBOARD -> zeroKeyBuf
                HidProtocol.REPORT_ID_MOUSE -> zeroMouseBuf
                HidProtocol.REPORT_ID_CONSUMER -> zeroConsumerBuf
                else -> zeroKeyBuf
            }
            runCatching { proxy.replyReport(host, type, id, empty) }
        }

        @SuppressLint("MissingPermission")
        override fun onSetReport(device: BluetoothDevice?, type: Byte, id: Byte, data: ByteArray?) {
            val proxy = hidProxy ?: return
            val host = device ?: return
            if (!hasConnectPermission(appContext)) return
            // Windows / macOS / Linux send OUTPUT reports with 1-byte LED bitmask
            // (bit 0 = NumLock, bit 1 = CapsLock, bit 2 = ScrollLock) on connect & every lock toggle.
            if (type == BluetoothHidDevice.REPORT_TYPE_OUTPUT && data != null && data.isNotEmpty()) {
                val mask = if (data.size >= 2 && data[0] == HidProtocol.REPORT_ID_KEYBOARD.toByte()) {
                    data[1].toInt() and 0xFF
                } else {
                    data[0].toInt() and 0xFF
                }
                publishLedMask(mask)
            }
            // Acknowledge with ERROR_RSP_SUCCESS so hidbth.sys completes HID initialization cleanly.
            runCatching { proxy.reportError(host, BluetoothHidDevice.ERROR_RSP_SUCCESS) }
        }

        override fun onInterruptData(device: BluetoothDevice?, reportId: Byte, data: ByteArray?) {
            // Some Bluetooth stacks (e.g. Linux BlueZ / macOS) deliver keyboard LED output reports
            // over the HID Interrupt channel rather than Control SET_REPORT.
            if (reportId == HidProtocol.REPORT_ID_KEYBOARD.toByte() && data != null && data.isNotEmpty()) {
                publishLedMask(data[0].toInt() and 0xFF)
            }
        }

        @SuppressLint("MissingPermission")
        override fun onVirtualCableUnplug(device: BluetoothDevice?) {
            if (device == null || connectedDevice?.address == device.address) {
                connectedDevice = null
                heldModifiers = 0
                buttonMask.set(0)
                publishState(State.Disconnected)
            }
        }
    }
}
