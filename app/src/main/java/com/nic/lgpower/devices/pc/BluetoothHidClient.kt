package com.nic.lgpower.devices.pc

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
import android.provider.Settings
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.locks.LockSupport
import java.util.Locale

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
        data class NotPaired(val address: String) : State()
        data object Disconnected : State()
        data object Connecting : State()
        data class Connected(val address: String, val name: String) : State()
    }

    data class BondedHost(val address: String, val name: String)

    /** Discovered nearby Bluetooth host candidate used to deduplicate multi-MAC PC advertisements. */
    data class NearbyHost(
        val address: String,
        val name: String,
        val deviceType: Int,
        val majorClass: Int,
    )

    companion object {
        // 6 ms coalescing window (stamped before sendReport IPC) lets every 120 Hz touch frame
        // (8.33 ms) dispatch immediately with zero beat-frequency stall while coalescing 240 Hz bursts.
        private const val MOTION_INTERVAL_NS = 6_000_000L
        // Keep-warm 0-delta heartbeat while the PC touchpad is active in foreground so Windows
        // Bluetooth stays in low-latency Active mode instead of sleeping in 300-500ms Sniff mode.
        private const val KEEP_ACTIVE_INTERVAL_NS = 150_000_000L
        private const val PROXY_REQUEST_TIMEOUT_MS = 5_000L
        private const val REGISTER_TIMEOUT_MS = 5_000L
        private const val STALE_CONNECTING_TIMEOUT_MS = 4_000L

        internal fun normalizeAddress(address: String): String = address.trim().uppercase(Locale.ROOT)

        @Volatile private var instance: BluetoothHidClient? = null
        @Volatile private var onInstanceCreated: ((BluetoothHidClient) -> Unit)? = null

        fun peekInstance(): BluetoothHidClient? = instance

        /** Registers a callback invoked whenever the singleton is initialized (without creating it eagerly). */
        fun setOnInstanceCreated(listener: (BluetoothHidClient) -> Unit) {
            onInstanceCreated = listener
            instance?.let(listener)
        }

        fun getInstance(context: Context): BluetoothHidClient {
            instance?.let { return it }
            var created: BluetoothHidClient? = null
            val resolved = synchronized(this) {
                instance ?: BluetoothHidClient(context.applicationContext).also {
                    instance = it
                    created = it
                }
            }
            created?.let { inst -> onInstanceCreated?.invoke(inst) }
            return resolved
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

        fun hasScanPermission(context: Context): Boolean =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_SCAN) ==
                    PackageManager.PERMISSION_GRANTED
            } else {
                ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
                    PackageManager.PERMISSION_GRANTED
            }

        /**
         * Returns the phone OS's preferred device name (Bluetooth adapter name, falling back to
         * Android's Device Name setting or hardware model) without modifying or overriding the
         * system Bluetooth name.
         */
        @SuppressLint("MissingPermission")
        fun localDeviceName(context: Context): String {
            val btName = if (hasConnectPermission(context)) {
                runCatching {
                    (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)
                        ?.adapter?.name
                }.getOrNull()
            } else null
            val globalName = runCatching {
                Settings.Global.getString(context.contentResolver, Settings.Global.DEVICE_NAME)
            }.getOrNull()
            return resolveOsDeviceName(
                adapterName = btName,
                deviceName = globalName,
                manufacturer = Build.MANUFACTURER,
                model = Build.MODEL,
            )
        }

        internal fun resolveOsDeviceName(
            adapterName: String?,
            deviceName: String? = null,
            manufacturer: String? = null,
            model: String? = null,
        ): String {
            adapterName?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
            deviceName?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
            val cleanModel = model?.trim()?.replace(Regex("\\s+"), " ").orEmpty()
            val cleanMfr = manufacturer?.trim()?.replace(Regex("\\s+"), " ").orEmpty()
            if (cleanModel.isEmpty()) return cleanMfr.ifEmpty { "Android Device" }
            if (cleanMfr.isEmpty() || cleanModel.startsWith(cleanMfr, ignoreCase = true)) {
                return cleanModel
            }
            val prettyMfr = cleanMfr.replaceFirstChar {
                if (it.isLowerCase()) it.titlecase(java.util.Locale.US) else it.toString()
            }
            return "$prettyMfr $cleanModel"
        }

        /**
         * Deduplicates discovered Bluetooth devices that share the same name across multiple MAC
         * addresses (e.g. a Windows PC broadcasting both its Classic MAC and rotating BLE RPAs),
         * keeping the single highest-priority Classic/Computer candidate per device name.
         */
        internal fun deduplicateNearbyHosts(
            candidates: Collection<NearbyHost>,
            bondedAddressesUpper: Set<String> = emptySet(),
        ): List<NearbyHost> {
            val bestByName = LinkedHashMap<String, NearbyHost>()
            val bestScore = HashMap<String, Int>()
            for (host in candidates) {
                if (host.deviceType == BluetoothDevice.DEVICE_TYPE_LE) continue
                val key = host.name.trim().lowercase(java.util.Locale.US)
                if (key.isEmpty()) continue
                var score = 0
                if (host.address.uppercase(java.util.Locale.US) in bondedAddressesUpper) score += 4
                if (host.majorClass == android.bluetooth.BluetoothClass.Device.Major.COMPUTER) score += 3
                score += when (host.deviceType) {
                    BluetoothDevice.DEVICE_TYPE_CLASSIC -> 2
                    BluetoothDevice.DEVICE_TYPE_DUAL -> 1
                    else -> 0
                }
                val prev = bestScore[key]
                if (prev == null || score > prev) {
                    bestScore[key] = score
                    bestByName[key] = host
                }
            }
            return bestByName.values.toList()
        }
    }

    private sealed class Action {
        data class Click(val buttonBit: Int) : Action()
        class KeyCombo(val modifiers: Int, val keyCodes: IntArray) : Action()
        data class KeyTap(val modifiers: Int, val keyCode: Int) : Action()
        data class KeyRepeat(val modifiers: Int, val keyCode: Int, val count: Int) : Action()
        data class ModifierState(val modBit: Int, val down: Boolean) : Action()
        data class Text(val text: String) : Action()
        data class ConsumerTap(val usage: Int) : Action()
        data object ReleaseAll : Action()
        data object ResetSendStatus : Action()
        data class Fence(
            val latch: java.util.concurrent.CountDownLatch,
            val failed: AtomicBoolean,
        ) : Action()
    }

    private val appContext = context.applicationContext
    private val callbackExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "bt-hid-cb").apply { isDaemon = true }
    }

    private val lock = Any()
    @Volatile private var hidProxy: BluetoothHidDevice? = null
    @Volatile private var appRegistered = false
    @Volatile private var appRegistering = false
    @Volatile private var proxyRequested = false
    @Volatile private var proxyRequestedAtMs = 0L
    @Volatile private var registerStartedAtMs = 0L
    @Volatile private var connectStartedAtMs = 0L
    @Volatile private var connectedSinceLastConnect = false
    @Volatile private var useNullQosFallback = false
    @Volatile private var qosAutoRetryAttempted = false
    private val regGeneration = AtomicInteger(0)
    @Volatile private var targetAddress: String = ""
    @Volatile private var connectedDevice: BluetoothDevice? = null
    @Volatile private var connectedAtMs: Long = 0L
    @Volatile private var currentState: State = State.Disconnected
    @Volatile private var lastRegisterResult: Boolean? = null
    @Volatile private var lastConnectResult: Boolean? = null
    @Volatile private var lastUnplugSeen: Boolean = false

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
    // Accessed exclusively on senderThread to detect dropped sendReport() IPC calls across a batch
    private var sendFailureSinceReset = false

    // Pre-allocated report buffers used exclusively on senderThread
    private val mouseBuf = ByteArray(5)
    private val keyBuf = ByteArray(8)
    private val consumerBuf = ByteArray(2)
    private val zeroKeyBuf = ByteArray(8)
    private val zeroMouseBuf = ByteArray(5)
    private val zeroConsumerBuf = ByteArray(2)

    private val stateListeners = java.util.concurrent.CopyOnWriteArraySet<(State) -> Unit>()
    @Volatile var onAnyHostConnected: ((address: String, name: String) -> Unit)? = null
    @Volatile var onLedStateChanged: ((Int) -> Unit)? = null
    @Volatile private var ledMask: Int = 0

    fun addStateListener(listener: (State) -> Unit) {
        stateListeners.add(listener)
    }

    fun removeStateListener(listener: (State) -> Unit) {
        stateListeners.remove(listener)
    }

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
    fun isDiscoverable(): Boolean =
        hasConnectPermission(appContext) &&
            runCatching {
                adapter()?.scanMode == BluetoothAdapter.SCAN_MODE_CONNECTABLE_DISCOVERABLE
            }.getOrDefault(false)

    @SuppressLint("MissingPermission")
    fun getLocalDeviceName(): String? {
        if (!hasConnectPermission(appContext)) return null
        return runCatching { adapter()?.name?.takeIf { it.isNotBlank() } }.getOrNull()
    }

    /** Runs [callback] immediately if the HID profile is registered, or as soon as registration finishes. */
    fun whenRegistered(callback: () -> Unit) {
        val readyNow = synchronized(lock) {
            if (isAppRegistered()) {
                true
            } else {
                pendingRegisteredCallbacks.add(callback)
                false
            }
        }
        if (readyNow) {
            callback()
            return
        }
        start()
        if (isAppRegistered() && pendingRegisteredCallbacks.remove(callback)) {
            callback()
        }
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
        val norm = normalizeAddress(address)
        if (norm.isBlank() || !isSupported() || !hasConnectPermission(appContext)) return false
        val bt = adapter() ?: return false
        if (!bt.isEnabled) return false
        stopDiscoveryScan()
        val dev = runCatching { bt.getRemoteDevice(norm) }.getOrNull() ?: return false
        if (dev.bondState == BluetoothDevice.BOND_BONDED) {
            connectAddress(norm)
            return true
        }
        // Prefer Bluetooth Classic BR/EDR transport on dual-mode Windows PCs so Android doesn't
        // bond over BLE-only (which cannot carry Classic BluetoothHidDevice).
        val bredrOk = runCatching {
            val m = BluetoothDevice::class.java.getMethod("createBond", Int::class.javaPrimitiveType)
            (m.invoke(dev, BluetoothDevice.TRANSPORT_BREDR) as? Boolean) == true
        }.getOrDefault(false)
        if (bredrOk) return true
        return runCatching { dev.createBond() }.getOrDefault(false)
    }

    /** Compact diagnostic summary for Bluetooth pairing troubleshooting. */
    @SuppressLint("MissingPermission")
    fun diagnosticSummary(address: String = ""): String {
        val bt = adapter()
        val norm = normalizeAddress(address)
        val dev = if (norm.isNotBlank() && hasConnectPermission(appContext)) {
            runCatching { bt?.getRemoteDevice(norm) }.getOrNull()
        } else null
        val bondStr = when (runCatching { dev?.bondState }.getOrNull()) {
            BluetoothDevice.BOND_BONDED -> "BONDED"
            BluetoothDevice.BOND_BONDING -> "BONDING"
            BluetoothDevice.BOND_NONE -> "NONE"
            else -> "?"
        }
        val typeStr = when (runCatching { dev?.type }.getOrNull()) {
            BluetoothDevice.DEVICE_TYPE_CLASSIC -> "CLASSIC"
            BluetoothDevice.DEVICE_TYPE_DUAL -> "DUAL"
            BluetoothDevice.DEVICE_TYPE_LE -> "LE"
            else -> "UNK"
        }
        val proxyState = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && dev != null && hasConnectPermission(appContext)) {
            when (runCatching { hidProxy?.getConnectionState(dev) }.getOrNull()) {
                BluetoothProfile.STATE_CONNECTED -> "CONNECTED"
                BluetoothProfile.STATE_CONNECTING -> "CONNECTING"
                BluetoothProfile.STATE_DISCONNECTED -> "DISCONNECTED"
                else -> "?"
            }
        } else "?"
        val localName = getLocalDeviceName() ?: "?"
        val hidStr = if (isAppRegistered()) "ready" else if (appRegistering) "registering" else "off(reg=$lastRegisterResult)"
        return "HID=$hidStr · bond=$bondStr($typeStr) · connect=$lastConnectResult · link=$proxyState · unplug=$lastUnplugSeen · name=\"$localName\""
    }

    fun state(): State = currentState

    override fun isConnected(): Boolean = connectedDevice != null && hidProxy != null && appRegistered

    /**
     * Verifies against Android's live [BluetoothHidDevice] proxy that the cached connection is
     * still genuinely in `STATE_CONNECTED` (catching silent OS drops while backgrounded).
     */
    @SuppressLint("MissingPermission")
    fun isLiveConnectedTo(address: String): Boolean {
        val proxy = hidProxy ?: return false
        if (!appRegistered || Build.VERSION.SDK_INT < Build.VERSION_CODES.P || !hasConnectPermission(appContext)) {
            return false
        }
        val norm = normalizeAddress(address)
        if (norm.isBlank()) return false
        val cached = connectedDevice
        if (cached != null) {
            if (cached.address.equals(norm, ignoreCase = true)) {
                val live = runCatching { proxy.getConnectionState(cached) }
                    .getOrDefault(BluetoothProfile.STATE_DISCONNECTED) == BluetoothProfile.STATE_CONNECTED
                if (live) return true
                connectedDevice = null
                heldModifiers = 0
                buttonMask.set(0)
            }
        }
        // Fallback to live proxy.connectedDevices in case connectedDevice wasn't cached yet
        // or the user switched between apps / launcher pages right after HID registration.
        val liveMatch = runCatching { proxy.connectedDevices }.getOrDefault(emptyList()).firstOrNull { dev ->
            dev.address.equals(norm, ignoreCase = true)
        }
        if (liveMatch != null) {
            connectedDevice = liveMatch
            if (connectedAtMs == 0L) connectedAtMs = System.currentTimeMillis()
            return true
        }
        return false
    }

    @SuppressLint("MissingPermission")
    fun isHostBonded(address: String): Boolean {
        val norm = normalizeAddress(address)
        if (norm.isBlank() || !isSupported() || !hasConnectPermission(appContext)) return false
        val bt = adapter() ?: return false
        if (!bt.isEnabled) return false
        return runCatching {
            val dev = bt.getRemoteDevice(norm)
            dev.bondState == BluetoothDevice.BOND_BONDED && dev.type != BluetoothDevice.DEVICE_TYPE_LE
        }.getOrDefault(false)
    }

    /**
     * Lists currently bonded Bluetooth Classic / Dual-mode hosts compatible with HID Device.
     * Excludes BLE-only (`DEVICE_TYPE_LE`) bonds (such as hidden Windows Phone Link / Swift Pair
     * entries) which Android Bluetooth Settings may hide and which cannot use Classic HID.
     */
    @SuppressLint("MissingPermission")
    fun bondedDevices(): List<BondedHost> {
        if (!isSupported() || !hasConnectPermission(appContext)) return emptyList()
        val bt = adapter() ?: return emptyList()
        if (!bt.isEnabled) return emptyList()
        return runCatching {
            bt.bondedDevices
                .orEmpty()
                .filter { dev ->
                    runCatching {
                        dev.bondState == BluetoothDevice.BOND_BONDED &&
                            dev.type != BluetoothDevice.DEVICE_TYPE_LE
                    }.getOrDefault(false)
                }
                .map { BondedHost(it.address, it.name?.takeIf { n -> n.isNotBlank() } ?: it.address) }
                .sortedBy { it.name.lowercase() }
        }.getOrDefault(emptyList())
    }

    /**
     * Attempts to remove a stale Android OS Bluetooth bond via `BluetoothDevice.removeBond()`.
     * Returns true if the OS accepted the unpair request, false if blocked (caller can open
     * Android Bluetooth settings as a fallback).
     */
    @SuppressLint("MissingPermission")
    fun unpairDevice(address: String): Boolean {
        val norm = normalizeAddress(address)
        if (norm.isBlank() || !isSupported() || !hasConnectPermission(appContext)) return false
        val bt = adapter() ?: return false
        if (!bt.isEnabled) return false
        cancelPendingConnection(norm)
        if (connectedDevice?.address.equals(norm, ignoreCase = true)) {
            disconnectHost()
        }
        return runCatching {
            val dev = bt.getRemoteDevice(norm)
            val method = BluetoothDevice::class.java.getMethod("removeBond")
            (method.invoke(dev) as? Boolean) == true
        }.getOrDefault(false)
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

        targetAddress = normalizeAddress(address)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            startApi28(bt)
        }
    }

    /**
     * Actively recovers a wedged Android HID Device profile registration or stuck `STATE_CONNECTING`
     * link by cycling `disconnect` -> `unregisterApp` -> `registerApp` (with default OS L2CAP QoS)
     * and reconnecting to [address], so the user never has to toggle system Bluetooth off and on.
     */
    @SuppressLint("MissingPermission")
    fun forceReconnect(address: String) {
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
        val norm = normalizeAddress(address)
        if (norm.isBlank()) {
            start("")
            return
        }
        if (!isHostBonded(norm)) {
            publishState(State.NotPaired(norm))
            return
        }
        targetAddress = norm
        lastUnplugSeen = false
        qosAutoRetryAttempted = false
        useNullQosFallback = true
        publishState(State.Connecting)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return
        val needsStart = synchronized(lock) {
            val proxy = hidProxy
            if (proxy != null) {
                appRegistered = false
                appRegistering = false
                connectedDevice = null
                connectStartedAtMs = 0L
                registerHidAppLocked(proxy, forceUnregister = true)
                false
            } else {
                proxyRequested = false
                proxyRequestedAtMs = 0L
                true
            }
        }
        if (needsStart) {
            startApi28(bt)
        }
    }

    /**
     * Registers the HID profile for interactive pairing without auto-connecting to any
     * previously saved or OS-remembered host.
     */
    fun prepareForPairing() {
        targetAddress = ""
        lastUnplugSeen = false
        start(address = "")
    }

    /**
     * Checks Android's HID service for an already-connected host (e.g. if Windows opened the HID
     * channel while the OS pairing prompt had focus) and emits Connected + onAnyHostConnected.
     */
    @SuppressLint("MissingPermission")
    fun syncConnectedHost(): BondedHost? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P || !hasConnectPermission(appContext)) return null
        val proxy = hidProxy ?: return null
        val existing = connectedDevice ?: runCatching { proxy.connectedDevices }.getOrDefault(emptyList()).firstOrNull()
        return existing?.let { markHostConnected(it) }
    }

    /**
     * Cancels any in-flight or pending connection attempt (e.g. when the user backs out of
     * pairing or a pairing attempt times out) so the OS stops retrying in the background.
     */
    @SuppressLint("MissingPermission")
    fun cancelPendingConnection(address: String = "") {
        val addrToCancel = normalizeAddress(address).ifBlank { targetAddress }
        targetAddress = ""
        connectStartedAtMs = 0L
        stopDiscoveryScan()
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return
        val proxy = hidProxy ?: return
        if (!hasConnectPermission(appContext)) return
        val bt = adapter()
        callbackExecutor.execute {
            runCatching {
                val active = proxy.getDevicesMatchingConnectionStates(
                    intArrayOf(BluetoothProfile.STATE_CONNECTING)
                )
                for (dev in active) {
                    if (addrToCancel.isBlank() || dev.address.equals(addrToCancel, ignoreCase = true)) {
                        proxy.disconnect(dev)
                    }
                }
                if (addrToCancel.isNotBlank() && bt != null) {
                    val target = runCatching { bt.getRemoteDevice(addrToCancel) }.getOrNull()
                    if (target != null && connectedDevice?.address?.equals(addrToCancel, ignoreCase = true) != true) {
                        proxy.disconnect(target)
                    }
                }
            }
        }
        if (connectedDevice == null) publishState(State.Disconnected)
    }

    /**
     * Fully tears down the active/pending HID connection and unregisters the HID Device profile
     * (used when removing a Bluetooth PC from the app or restoring a backup) so Android's
     * Bluetooth stack does not keep reconnecting or triggering pairing prompts.
     */
    @SuppressLint("MissingPermission")
    fun stopAndUnregister(address: String = "") {
        val addrToDrop = normalizeAddress(address).ifBlank { targetAddress }
        targetAddress = ""
        keepActive = false
        pendingRegisteredCallbacks.clear()
        releaseAll()
        stopDiscoveryScan()
        regGeneration.incrementAndGet()
        appRegistered = false
        appRegistering = false
        registerStartedAtMs = 0L
        connectStartedAtMs = 0L
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return
        val proxy = hidProxy
        val prevConnected = connectedDevice
        connectedDevice = null
        heldModifiers = 0
        buttonMask.set(0)
        if (proxy != null && hasConnectPermission(appContext)) {
            val bt = adapter()
            callbackExecutor.execute {
                runCatching {
                    val live = proxy.getDevicesMatchingConnectionStates(
                        intArrayOf(BluetoothProfile.STATE_CONNECTED, BluetoothProfile.STATE_CONNECTING)
                    )
                    for (dev in live) {
                        proxy.disconnect(dev)
                    }
                    if (prevConnected != null) proxy.disconnect(prevConnected)
                    if (addrToDrop.isNotBlank() && bt != null) {
                        runCatching { bt.getRemoteDevice(addrToDrop) }.getOrNull()?.let { proxy.disconnect(it) }
                    }
                }
                runCatching { proxy.unregisterApp() }
                // Give com.android.bluetooth time to finish async SDP teardown before any queued registerApp()
                sleepQuiet(250L)
                onRegistrationChanged?.invoke(false)
            }
        }
        publishState(State.Disconnected)
    }

    @RequiresApi(Build.VERSION_CODES.P)
    @SuppressLint("MissingPermission")
    private fun startApi28(bt: BluetoothAdapter) {
        val proxyNow = hidProxy
        val currentConnected = connectedDevice
        if (appRegistered && proxyNow != null) {
            val stillConnected = currentConnected != null &&
                runCatching { proxyNow.getConnectionState(currentConnected) }.getOrDefault(BluetoothProfile.STATE_DISCONNECTED) ==
                BluetoothProfile.STATE_CONNECTED
            if (currentConnected != null && !stillConnected) {
                connectedDevice = null
                heldModifiers = 0
                buttonMask.set(0)
            }
            val liveConnected = if (stillConnected) currentConnected else null
            if (targetAddress.isNotBlank()) {
                if (liveConnected?.address.equals(targetAddress, ignoreCase = true)) {
                    publishState(State.Connected(liveConnected!!.address, safeName(liveConnected)))
                } else {
                    connectAddress(targetAddress)
                }
            } else if (liveConnected != null) {
                publishState(State.Connected(liveConnected.address, safeName(liveConnected)))
            } else {
                publishState(State.Disconnected)
            }
            return
        }

        val now = System.currentTimeMillis()
        var needsProxyBind = false
        synchronized(lock) {
            val proxy = hidProxy
            if (proxy != null) {
                val stalledReg = appRegistering &&
                    registerStartedAtMs > 0L &&
                    (now - registerStartedAtMs) >= REGISTER_TIMEOUT_MS
                if (stalledReg) {
                    appRegistering = false
                }
                registerHidAppLocked(proxy, forceUnregister = stalledReg)
            } else if (!proxyRequested || (now - proxyRequestedAtMs) >= PROXY_REQUEST_TIMEOUT_MS) {
                proxyRequested = true
                proxyRequestedAtMs = now
                needsProxyBind = true
            }
        }
        if (targetAddress.isNotBlank()) {
            if (!isHostBonded(targetAddress)) {
                publishState(State.NotPaired(targetAddress))
            } else {
                publishState(State.Connecting)
            }
        }
        if (needsProxyBind) {
            val ok = runCatching {
                bt.getProfileProxy(appContext, profileListener, BluetoothProfile.HID_DEVICE)
            }.getOrDefault(false)
            if (!ok) {
                synchronized(lock) {
                    proxyRequested = false
                    proxyRequestedAtMs = 0L
                }
                publishState(State.Disconnected)
            }
        }
    }

    @SuppressLint("MissingPermission")
    fun connectAddress(address: String, forceReset: Boolean = false) {
        val norm = normalizeAddress(address)
        if (norm.isBlank() || !isSupported() || !hasConnectPermission(appContext)) return
        targetAddress = norm
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return
        val bt = adapter()
        if (bt == null || !bt.isEnabled) {
            publishState(State.BluetoothOff)
            return
        }
        val proxy = hidProxy
        if (proxy == null || !appRegistered) {
            start(norm)
            return
        }
        val current = connectedDevice
        if (current != null && current.address.equals(norm, ignoreCase = true) &&
            runCatching { proxy.getConnectionState(current) }.getOrDefault(BluetoothProfile.STATE_DISCONNECTED) ==
            BluetoothProfile.STATE_CONNECTED
        ) {
            markHostConnected(current)
            return
        }
        val target = runCatching { bt.getRemoteDevice(norm) }.getOrNull() ?: run {
            publishState(State.NotPaired(norm))
            return
        }
        if (runCatching { target.bondState }.getOrDefault(BluetoothDevice.BOND_NONE) != BluetoothDevice.BOND_BONDED) {
            publishState(State.NotPaired(norm))
            return
        }
        publishState(State.Connecting)
        callbackExecutor.execute {
            runCatching {
                when (proxy.getConnectionState(target)) {
                    BluetoothProfile.STATE_CONNECTED -> {
                        markHostConnected(target, wakeSender = true)
                        return@execute
                    }
                    BluetoothProfile.STATE_CONNECTING -> {
                        val elapsed = System.currentTimeMillis() - connectStartedAtMs
                        if (!forceReset && connectStartedAtMs > 0L && elapsed < STALE_CONNECTING_TIMEOUT_MS) {
                            // Active handshake still in progress; avoid interrupting it.
                            return@execute
                        }
                        // Stuck STATE_CONNECTING wedge in HidDeviceService — break it cleanly first.
                        runCatching { proxy.disconnect(target) }
                        sleepQuiet(250L)
                    }
                    else -> {}
                }
                val switchingHost = current != null && !current.address.equals(norm, ignoreCase = true)
                if (switchingHost) {
                    connectedDevice = null
                    heldModifiers = 0
                    buttonMask.set(0)
                    runCatching { proxy.disconnect(current) }
                    sleepQuiet(250L)
                }
                connectStartedAtMs = System.currentTimeMillis()
                connectedSinceLastConnect = false
                var ok = proxy.connect(target)
                if (!ok && (forceReset || switchingHost)) {
                    runCatching { proxy.disconnect(target) }
                    sleepQuiet(250L)
                    ok = proxy.connect(target)
                }
                lastConnectResult = ok
                if (!ok && connectedDevice == null) {
                    when (proxy.getConnectionState(target)) {
                        BluetoothProfile.STATE_CONNECTED -> markHostConnected(target, wakeSender = true)
                        BluetoothProfile.STATE_CONNECTING -> {} // Connection in progress; wait for callback
                        else -> {
                            connectStartedAtMs = 0L
                            publishDisconnectedOrNotPaired(norm)
                        }
                    }
                }
            }.onFailure {
                if (connectedDevice == null) {
                    connectStartedAtMs = 0L
                    publishDisconnectedOrNotPaired(norm)
                }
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
        if (System.nanoTime() - lastReportNs > 60_000_000L) {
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

    /**
     * Marks the start of a discrete headless command batch so [flushPendingActions] can verify
     * whether every HID report in the batch was accepted by Android's BluetoothHidDevice stack.
     */
    fun beginSendBatch() = enqueue(Action.ResetSendStatus)

    /**
     * Blocks until [senderThread] has finished transmitting every previously enqueued HID report
     * (including key-down + hold + key-up). Returns `true` only if the fence completed within
     * [timeoutMs] AND every `sendReport()` call since [beginSendBatch] succeeded.
     */
    fun flushPendingActions(timeoutMs: Long = 700L): Boolean {
        val latch = java.util.concurrent.CountDownLatch(1)
        val failed = AtomicBoolean(false)
        enqueue(Action.Fence(latch, failed))
        val completed = runCatching {
            latch.await(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS)
        }.getOrDefault(false)
        return completed && !failed.get()
    }

    /**
     * Brief settle wait only when a headless widget just established a brand-new L2CAP HID link:
     * Windows `hidbth.sys` + `hidserv` silently drop consumer/media reports sent right after
     * `STATE_CONNECTED` while HID collections finish binding. Zero delay once connected > [settleMs].
     */
    fun awaitHostSettleIfJustConnected(settleMs: Long = 320L) {
        val since = System.currentTimeMillis() - connectedAtMs
        if (connectedAtMs > 0L && since in 0 until settleMs) {
            sleepQuiet(settleMs - since)
        }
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
                    // Stamp before synchronous Binder sendReport() so IPC duration doesn't drift the cadence
                    lastMotionNs = now
                    flushMouseDeltas()
                } else {
                    // Coalesce sub-6ms touch bursts without adding delay to the initial movement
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
            Action.ResetSendStatus -> {
                sendFailureSinceReset = false
            }
            is Action.Fence -> {
                action.failed.set(sendFailureSinceReset)
                sendFailureSinceReset = false
                action.latch.countDown()
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun sendReport(reportId: Int, data: ByteArray): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            sendFailureSinceReset = true
            return false
        }
        val proxy = hidProxy
        val host = connectedDevice
        if (proxy == null || host == null || !appRegistered) {
            sendFailureSinceReset = true
            return false
        }
        val sent = runCatching { proxy.sendReport(host, reportId, data) }.getOrDefault(false)
        if (sent) {
            lastReportNs = System.nanoTime()
            return true
        }
        sendFailureSinceReset = true
        val st = runCatching { proxy.getConnectionState(host) }.getOrDefault(BluetoothProfile.STATE_DISCONNECTED)
        if (st != BluetoothProfile.STATE_CONNECTED) {
            connectedDevice = null
            heldModifiers = 0
            buttonMask.set(0)
            publishState(State.Disconnected)
        }
        return false
    }

    private fun sleepQuiet(ms: Long) {
        runCatching { Thread.sleep(ms) }
    }

    private fun publishState(state: State) {
        currentState = state
        if (state !is State.Connected) {
            publishLedMask(0)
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
                proxyRequestedAtMs = 0L
                registerHidAppLocked(hid)
            }
        }

        override fun onServiceDisconnected(profile: Int) {
            if (profile != BluetoothProfile.HID_DEVICE) return
            synchronized(lock) {
                hidProxy = null
                appRegistered = false
                appRegistering = false
                proxyRequested = false
                proxyRequestedAtMs = 0L
                registerStartedAtMs = 0L
                connectStartedAtMs = 0L
                qosAutoRetryAttempted = false
                connectedDevice = null
            }
            publishState(State.Disconnected)
        }
    }

    private fun markHostConnected(device: BluetoothDevice, wakeSender: Boolean = true): BondedHost {
        val newlyConnected = connectedDevice?.address?.equals(device.address, ignoreCase = true) != true
        connectedDevice = device
        if (newlyConnected) connectedAtMs = System.currentTimeMillis()
        connectedSinceLastConnect = true
        connectStartedAtMs = 0L
        qosAutoRetryAttempted = false
        val name = safeName(device)
        publishState(State.Connected(device.address, name))
        onAnyHostConnected?.invoke(device.address, name)
        if (wakeSender && keepActive) LockSupport.unpark(senderThread)
        return BondedHost(device.address, name)
    }

    private fun publishDisconnectedOrNotPaired(address: String) {
        if (address.isNotBlank() && !isHostBonded(address)) {
            publishState(State.NotPaired(address))
        } else {
            publishState(State.Disconnected)
        }
    }

    @RequiresApi(Build.VERSION_CODES.P)
    @SuppressLint("MissingPermission")
    private fun tryRegisterApp(
        hid: BluetoothHidDevice,
        sdp: BluetoothHidDeviceAppSdpSettings,
        qosCandidates: List<BluetoothHidDeviceAppQosSettings?>,
        cb: BluetoothHidDevice.Callback,
    ): Boolean {
        for (qos in qosCandidates) {
            if (runCatching { hid.registerApp(sdp, null, qos, callbackExecutor, cb) }.getOrDefault(false)) {
                return true
            }
        }
        return false
    }

    @RequiresApi(Build.VERSION_CODES.P)
    @SuppressLint("MissingPermission")
    private fun registerHidAppLocked(hid: BluetoothHidDevice, forceUnregister: Boolean = false) {
        if ((!forceUnregister && (appRegistered || appRegistering)) || !hasConnectPermission(appContext)) return
        appRegistering = true
        registerStartedAtMs = System.currentTimeMillis()
        val gen = regGeneration.incrementAndGet()
        val sdpName = localDeviceName(appContext)
        val sdp = BluetoothHidDeviceAppSdpSettings(
            sdpName,
            "Bluetooth Mouse & Keyboard",
            "TV Power",
            BluetoothHidDevice.SUBCLASS1_COMBO,
            HidProtocol.DESCRIPTOR,
        )
        // Never use SERVICE_GUARANTEED: registerApp() accepts it on IPC, then L2CAP/HCI QoS_Setup
        // rejection by Windows/controllers can wedge Android's HidDeviceService until BT is toggled.
        // Use spec-safe SERVICE_BEST_EFFORT (11.25 ms) by default, and null (pure OS default L2CAP)
        // after any handshake rejection or forced reconnect.
        val qosCandidates: List<BluetoothHidDeviceAppQosSettings?> = if (useNullQosFallback) {
            listOf(null)
        } else {
            listOf(
                BluetoothHidDeviceAppQosSettings(
                    BluetoothHidDeviceAppQosSettings.SERVICE_BEST_EFFORT,
                    800,
                    9,
                    0,
                    11250,
                    BluetoothHidDeviceAppQosSettings.MAX,
                ),
                null,
            )
        }
        val cb = hidCallbackApi28(gen)
        // Run on callbackExecutor so any preceding stopAndUnregister() finishes unregisterApp() first.
        callbackExecutor.execute {
            if (gen != regGeneration.get()) return@execute
            if (forceUnregister) {
                runCatching {
                    val live = hid.getDevicesMatchingConnectionStates(
                        intArrayOf(BluetoothProfile.STATE_CONNECTED, BluetoothProfile.STATE_CONNECTING)
                    )
                    for (dev in live) {
                        hid.disconnect(dev)
                    }
                }
                runCatching { hid.unregisterApp() }
                sleepQuiet(250L)
                if (gen != regGeneration.get()) return@execute
            }
            val started = tryRegisterApp(hid, sdp, qosCandidates, cb)
            lastRegisterResult = started
            if (!started) {
                // A previous registration from an earlier session can block registerApp; reset once.
                runCatching { hid.unregisterApp() }
                sleepQuiet(300L)
                if (gen != regGeneration.get()) return@execute
                val retryOk = tryRegisterApp(hid, sdp, qosCandidates, cb)
                lastRegisterResult = retryOk
                if (!retryOk) {
                    appRegistering = false
                    registerStartedAtMs = 0L
                    onRegistrationChanged?.invoke(false)
                    publishState(State.Disconnected)
                }
            }
        }
    }

    @RequiresApi(Build.VERSION_CODES.P)
    private fun hidCallbackApi28(generation: Int): BluetoothHidDevice.Callback = object : BluetoothHidDevice.Callback() {
        @SuppressLint("MissingPermission")
        override fun onAppStatusChanged(pluggedDevice: BluetoothDevice?, registered: Boolean) {
            if (generation != regGeneration.get()) return
            appRegistering = false
            registerStartedAtMs = 0L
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
                    markHostConnected(existing)
                    return
                }
            }
            val addr = targetAddress
            if (addr.isNotBlank()) {
                connectAddress(addr)
            }
            // Never auto-connect to OS-remembered `pluggedDevice` when no target is selected:
            // if a PC removed or doesn't recognize this phone, auto-connecting triggers unwanted
            // pairing prompts on both devices.
        }

        @SuppressLint("MissingPermission")
        override fun onConnectionStateChanged(device: BluetoothDevice?, state: Int) {
            if (generation != regGeneration.get()) return
            when (state) {
                BluetoothProfile.STATE_CONNECTED -> {
                    if (device != null) markHostConnected(device, wakeSender = true)
                }
                BluetoothProfile.STATE_CONNECTING -> {
                    if (connectStartedAtMs == 0L) connectStartedAtMs = System.currentTimeMillis()
                    publishState(State.Connecting)
                }
                BluetoothProfile.STATE_DISCONNECTED -> {
                    if (device == null || connectedDevice?.address == device.address ||
                        device.address.equals(targetAddress, ignoreCase = true)
                    ) {
                        val failedDuringHandshake = !connectedSinceLastConnect &&
                            !lastUnplugSeen &&
                            !useNullQosFallback &&
                            !qosAutoRetryAttempted &&
                            connectStartedAtMs > 0L &&
                            (System.currentTimeMillis() - connectStartedAtMs) < 4_000L
                        val retryAddr = targetAddress
                        connectedDevice = null
                        heldModifiers = 0
                        buttonMask.set(0)
                        connectStartedAtMs = 0L
                        if (failedDuringHandshake && retryAddr.isNotBlank() && isHostBonded(retryAddr)) {
                            val triggered = synchronized(lock) {
                                val proxy = hidProxy
                                if (proxy != null) {
                                    // Host may have rejected custom L2CAP QoS — fall back once to OS-default QoS (null).
                                    qosAutoRetryAttempted = true
                                    useNullQosFallback = true
                                    appRegistered = false
                                    appRegistering = false
                                    registerHidAppLocked(proxy, forceUnregister = true)
                                    true
                                } else false
                            }
                            if (triggered) {
                                publishState(State.Connecting)
                                return
                            }
                        }
                        publishDisconnectedOrNotPaired(device?.address ?: retryAddr)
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
            if (generation != regGeneration.get()) return
            lastUnplugSeen = true
            if (device == null || connectedDevice?.address == device.address ||
                device.address.equals(targetAddress, ignoreCase = true)
            ) {
                connectedDevice = null
                heldModifiers = 0
                buttonMask.set(0)
                // Virtual Cable Unplug means the PC removed/rejected this phone's HID pairing
                publishState(State.NotPaired(device?.address ?: targetAddress))
            }
        }
    }
}
