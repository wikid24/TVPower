package com.nic.lgpower

import android.app.Activity
import android.app.Dialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import java.net.InetSocketAddress
import java.net.Socket
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

@Suppress("DEPRECATION")
private fun wifiSnapshot(activity: Activity): WifiSnapshot? {
    val ctx = activity.applicationContext
    val cm = ctx.getSystemService(ConnectivityManager::class.java)
    var hasWifiTransport = false
    var info: WifiInfo? = null

    if (cm != null) {
        val activeNet = cm.activeNetwork
        val caps = activeNet?.let { cm.getNetworkCapabilities(it) }
        if (caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
            hasWifiTransport = true
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                info = caps.transportInfo as? WifiInfo
            }
        }
    }
    if (info == null) {
        info = runCatching { ctx.getSystemService(WifiManager::class.java)?.connectionInfo }.getOrNull()
    }
    if (info != null && info.frequency > 0 && info.rssi > -127) {
        return WifiSnapshot(info.frequency, info.rssi, info.linkSpeed)
    }
    if (hasWifiTransport) {
        return WifiSnapshot(0, 0, 0, connectedWithoutDetails = true)
    }
    return null
}

private fun tcpProbeMs(activity: Activity, ip: String, port: Int, timeoutMs: Int = 2500): Double? {
    if (ip.isBlank()) return null
    val net = if (LanNetwork.isTethered(activity.applicationContext, ip)) null else LanNetwork.get(activity.applicationContext)
    val t0 = System.nanoTime()
    return runCatching {
        val sock = net?.socketFactory?.createSocket() ?: Socket()
        sock.use { s ->
            s.connect(InetSocketAddress(ip, port), timeoutMs)
        }
        (System.nanoTime() - t0) / 1_000_000.0
    }.getOrNull()
}

private fun formatMs(ms: Double): String =
    String.format(Locale.US, if (ms >= 10) "%.0f" else "%.1f", ms)

private fun summarizeSavedDevices(devices: List<TvStore.Tv>): String {
    if (devices.isEmpty()) return "none"
    val counts = LinkedHashMap<String, Int>()
    devices.forEach { dev ->
        val label = when (dev.type) {
            TvStore.TYPE_SAMSUNG -> "Samsung TV"
            TvStore.TYPE_SHIELD -> "NVIDIA Shield"
            TvStore.TYPE_ANDROID_TV -> "Android TV"
            TvStore.TYPE_WIFI_PC -> "Wi-Fi PC"
            TvStore.TYPE_BT_PC -> "Bluetooth PC"
            TvStore.TYPE_SMART_HOME -> "Smart Lights"
            else -> "LG TV"
        }
        counts[label] = (counts[label] ?: 0) + 1
    }
    val breakdown = counts.entries.joinToString(", ") { (k, n) -> "$n $k" }
    return "${devices.size} ($breakdown)"
}

private val running = AtomicBoolean(false)

private fun collectReport(activity: Activity, client: WebOsClient, progress: (String) -> Unit): String {
    val prefs = activity.applicationContext.getSharedPreferences("webos", Context.MODE_PRIVATE)
    val allDevices = TvStore.list(prefs)
    val active = TvStore.active(prefs)
    val savedSummary = summarizeSavedDevices(allDevices)
    val activeTypeLabel = active?.let { TvStore.deviceTypeLabel(it.type) } ?: "None configured"

    // Take the low-latency Wi-Fi lock during the probe so radio behavior matches the live remote
    val held = LowLatencyWifi.acquire(activity, "report")
    var tvProbe = TvProbe()
    val diagnostics = ArrayList<String>()

    try {
        when {
            active == null -> {
                diagnostics.add("Device test: no device configured")
            }
            TvStore.isLgTv(active) -> {
                tvProbe = try {
                    client.probeConnection(progress)
                } catch (e: Exception) {
                    TvProbe(failure = "${e.javaClass.simpleName}: ${e.message ?: "no detail"}")
                }
            }
            TvStore.isSamsung(active) -> {
                progress("Probing Samsung TV…")
                val samsung = SamsungTvClient(activity)
                val t0 = System.nanoTime()
                val info = samsung.probeInfo(timeoutMs = 3000)
                val rttMs = (System.nanoTime() - t0) / 1_000_000.0
                val hasToken = active.clientKey.isNotBlank()
                diagnostics.add("Pairing token: ${if (hasToken) "saved" else "not paired"}")
                diagnostics.add("Wake-on-LAN MAC: ${if (active.mac.isNotBlank()) "saved" else "not saved"}")
                if (info != null) {
                    diagnostics.add("TV model: ${info.modelName.ifBlank { "unavailable" }}")
                    diagnostics.add("Power state: ${info.powerState.ifBlank { "unknown" }}")
                    diagnostics.add("Frame TV: ${if (info.frameTvSupport) "yes" else "no"}")
                    diagnostics.add("REST probe (port 8001): reachable in ${formatMs(rttMs)} ms")
                } else {
                    diagnostics.add("REST probe (port 8001): unreachable (TV may be off or on a different network)")
                }
            }
            TvStore.isAndroidTvFamily(active) -> {
                val isShield = TvStore.isShield(active)
                progress(if (isShield) "Probing NVIDIA Shield…" else "Probing Android TV…")
                val paired = active.clientKey.isNotBlank()
                diagnostics.add("Remote Protocol v2: ${if (paired) "paired" else "not paired"}")
                val tcpMs = tcpProbeMs(activity, active.ip, ShieldClient.REMOTE_PORT)
                diagnostics.add(
                    if (tcpMs != null) "Control port (6466): reachable in ${formatMs(tcpMs)} ms"
                    else "Control port (6466): unreachable"
                )
                if (isShield) {
                    val mouse = ShieldMouseClient.getInstance(activity)
                    val compPaired = mouse.isPaired(active.ip)
                    val compReady = mouse.isReady()
                    diagnostics.add("Shield Companion Mouse: ${if (compPaired) (if (compReady) "paired & connected" else "paired (idle)") else "not paired"}")
                }
            }
            TvStore.isWifiPc(active) -> {
                progress("Probing Wi-Fi PC Server…")
                val wifiPc = WifiPcClient.getInstance(activity)
                val stateLabel = when (wifiPc.state()) {
                    is WifiPcClient.State.Connected -> "connected"
                    WifiPcClient.State.Connecting -> "connecting"
                    WifiPcClient.State.NeedsPairing -> "needs pairing"
                    WifiPcClient.State.Disconnected -> "disconnected"
                }
                diagnostics.add("Wi-Fi PC state: $stateLabel")
                diagnostics.add("Pairing token: ${if (active.clientKey.isNotBlank()) "saved" else "missing"}")
                diagnostics.add("Wake-on-LAN MAC: ${if (active.mac.isNotBlank()) "saved" else "not saved"}")
                val tcpMs = tcpProbeMs(activity, active.ip, WifiPcProto.TCP_PORT)
                diagnostics.add(
                    if (tcpMs != null) "PC Server port (${WifiPcProto.TCP_PORT}): reachable in ${formatMs(tcpMs)} ms"
                    else "PC Server port (${WifiPcProto.TCP_PORT}): unreachable"
                )
            }
            TvStore.isBtPc(active) -> {
                progress("Checking Bluetooth HID status…")
                val bt = BluetoothHidClient.getInstance(activity)
                val stateLabel = when (bt.state()) {
                    is BluetoothHidClient.State.Connected -> "connected"
                    BluetoothHidClient.State.Connecting -> "connecting"
                    is BluetoothHidClient.State.NotPaired -> "not paired with this phone"
                    BluetoothHidClient.State.BluetoothOff -> "Bluetooth is off"
                    BluetoothHidClient.State.NeedsPermission -> "Bluetooth permission required"
                    BluetoothHidClient.State.Unsupported -> "Bluetooth HID unsupported on this phone"
                    BluetoothHidClient.State.Disconnected -> "disconnected"
                }
                diagnostics.add("Bluetooth adapter: ${if (bt.isBluetoothEnabled()) "on" else "off"}")
                diagnostics.add("Bluetooth permissions: ${if (BluetoothHidClient.hasConnectPermission(activity)) "granted" else "missing"}")
                diagnostics.add("HID profile registered: ${if (bt.isAppRegistered()) "yes" else "no"}")
                diagnostics.add("Host bonded on phone: ${if (bt.isHostBonded(active.ip)) "yes" else "no"}")
                diagnostics.add("Bluetooth PC state: $stateLabel")
            }
            TvStore.isSmartHome(active) -> {
                progress("Probing Smart Lights…")
                val lights = SmartHomeStore.loadDevices(prefs, active.id)
                val groups = SmartHomeStore.loadGroups(prefs, active.id)
                val presets = SmartHomeStore.loadScenes(prefs, active.id)
                diagnostics.add("Configured: ${lights.size} light(s), ${groups.size} group(s), ${presets.size} preset(s)")
                diagnostics.add("Drivers: ${SmartDriverRegistry.all().joinToString(", ") { it.displayName }}")
                if (lights.isNotEmpty()) {
                    val rtts = ArrayList<Double>()
                    var online = 0
                    lights.forEach { light ->
                        val ms = tcpProbeMs(activity, light.host, light.port, timeoutMs = 1500)
                        if (ms != null) {
                            online++
                            rtts.add(ms)
                        }
                    }
                    diagnostics.add("Reachable lights: $online / ${lights.size}")
                    if (rtts.isNotEmpty()) {
                        diagnostics.add("Light TCP latency: ${ConnReport.spread(rtts)}")
                    }
                }
            }
        }
    } finally {
        LowLatencyWifi.release("report")
    }

    return ConnReport.finish(ReportInputs(
        appName = "TV Power",
        versionName = BuildConfig.VERSION_NAME,
        versionCode = BuildConfig.VERSION_CODE,
        phone = "${Build.MANUFACTURER} ${Build.MODEL}",
        os = "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})",
        wifi = wifiSnapshot(activity),
        lockLine = if (held) "${LowLatencyWifi.modeName}, held during the test"
        else "${LowLatencyWifi.modeName} requested, not granted",
        tv = tvProbe,
        deaths = DeathLog.shared.recent(),
        nowMs = System.currentTimeMillis(),
        activeDeviceType = activeTypeLabel,
        savedDevicesSummary = savedSummary,
        deviceDiagnostics = diagnostics,
    ))
}

/** Settings > About > Copy connection report: runs diagnostics for the active device, then lets the user copy. */
fun Activity.showConnReportSheet(client: WebOsClient) {
    if (!running.compareAndSet(false, true)) {
        Toast.makeText(this, "Connection report is already running…", Toast.LENGTH_SHORT).show()
        return
    }
    val theme = ThemeManager.getActiveTheme(this)
    val d = resources.displayMetrics.density
    fun dp(v: Int) = (v * d).toInt()

    val dialog = Dialog(this)
    val content = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(20), dp(10), dp(20), dp(20))
        background = GradientDrawable().apply {
            setColor(theme.surfaceBg)
            val r = 20 * d
            cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
        }
    }
    content.addView(View(this).apply {
        background = GradientDrawable().apply { cornerRadius = 2 * d; setColor(theme.divider) }
        layoutParams = LinearLayout.LayoutParams(dp(36), dp(4)).apply {
            gravity = Gravity.CENTER_HORIZONTAL; bottomMargin = dp(14)
        }
    })
    content.addView(TextView(this).apply {
        text = "Connection report"
        textSize = 18f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(theme.primaryText)
    })

    val status = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, dp(14), 0, dp(6))
    }
    status.addView(ProgressBar(this).apply {
        isIndeterminate = true
        indeterminateTintList = android.content.res.ColorStateList.valueOf(theme.btnAccentBg)
        layoutParams = LinearLayout.LayoutParams(dp(20), dp(20)).apply { marginEnd = dp(12) }
    })
    val progressText = TextView(this).apply {
        text = "Running diagnostics…"
        textSize = 13f
        setTextColor(theme.secondaryText)
    }
    status.addView(progressText)
    content.addView(status)

    val reportText = TextView(this).apply {
        textSize = 11.5f
        typeface = Typeface.MONOSPACE
        setTextColor(theme.primaryText)
        setTextIsSelectable(true)
        setPadding(dp(12), dp(10), dp(12), dp(10))
    }
    val reportScroll = ScrollView(this).apply {
        visibility = View.GONE
        background = GradientDrawable().apply { cornerRadius = 10 * d; setColor(theme.windowBg) }
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f).apply { topMargin = dp(10) }
        addView(reportText)
    }
    content.addView(reportScroll)

    val copy = TextView(this).apply {
        text = "Copy to clipboard"
        textSize = 14f
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        setTextColor(theme.btnAccentText)
        background = GradientDrawable().apply { cornerRadius = 11 * d; setColor(theme.btnAccentBg) }
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(46)).apply { topMargin = dp(14) }
        isClickable = true; isFocusable = true
        visibility = View.GONE
    }
    content.addView(copy)

    dialog.setContentView(content)
    dialog.window?.apply {
        setBackgroundDrawableResource(android.R.color.transparent)
        setLayout(WindowManager.LayoutParams.MATCH_PARENT, (resources.displayMetrics.heightPixels * 0.82f).toInt())
        setGravity(Gravity.BOTTOM)
        addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        setDimAmount(0.55f)
        attributes = attributes.also { it.windowAnimations = android.R.style.Animation_InputMethod }
    }
    dialog.show()

    // A dialog outliving its activity (rotation) leaks the window
    (this as? LifecycleOwner)?.lifecycle?.addObserver(object : DefaultLifecycleObserver {
        override fun onDestroy(owner: LifecycleOwner) { if (dialog.isShowing) dialog.dismiss() }
    })

    AppExecutors.io {
        val text = try {
            collectReport(this, client) { line ->
                runOnUiThread { if (dialog.isShowing) progressText.text = line }
            }
        } catch (e: Exception) {
            "TV Power connection report\nFailed to collect diagnostics: ${e.message ?: e.javaClass.simpleName}"
        } finally {
            running.set(false)
        }
        runOnUiThread {
            if (!dialog.isShowing) return@runOnUiThread
            status.visibility = View.GONE
            reportText.text = text
            reportScroll.visibility = View.VISIBLE
            copy.visibility = View.VISIBLE
            copy.setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                val ok = runCatching {
                    val cm = getSystemService(ClipboardManager::class.java)
                        ?: (getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager)
                    cm?.setPrimaryClip(ClipData.newPlainText("TV Power connection report", text))
                    cm != null
                }.getOrDefault(false)
                if (ok) {
                    copy.text = "Copied ✓"
                    Toast.makeText(this, "Connection report copied", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(this, "Could not access clipboard — long-press report text to copy", Toast.LENGTH_LONG).show()
                }
            }
        }
    }
}
