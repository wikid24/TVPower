package com.nic.lgpower.ui.main

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import com.nic.lgpower.BuildConfig
import com.nic.lgpower.R
import com.nic.lgpower.core.AppExecutors
import com.nic.lgpower.core.CommandResult
import com.nic.lgpower.core.DemoMode
import com.nic.lgpower.core.DevDiagnostics
import com.nic.lgpower.core.SettingsBackup
import com.nic.lgpower.core.TvStore
import com.nic.lgpower.core.network.LanNetwork
import com.nic.lgpower.devices.RemoteKey
import com.nic.lgpower.devices.androidtv.ShieldClient
import com.nic.lgpower.devices.androidtv.ShieldMouseClient
import com.nic.lgpower.devices.androidtv.ShieldMouseProto
import com.nic.lgpower.devices.appletv.AppleTvSessionManager
import com.nic.lgpower.devices.firetv.FireTvClient
import com.nic.lgpower.devices.pc.BluetoothHidClient
import com.nic.lgpower.devices.pc.WifiPcClient
import com.nic.lgpower.devices.samsung.SamsungClient
import com.nic.lgpower.devices.smarthome.SmartDriverRegistry
import com.nic.lgpower.ui.quickpad.QuickPadActivity
import com.nic.lgpower.ui.theme.ColorUtil
import com.nic.lgpower.ui.theme.ThemeConfig
import com.nic.lgpower.ui.theme.ThemeManager
import com.nic.lgpower.ui.views.WrapLayout
import com.nic.lgpower.ui.views.createDraggableBottomSheet
import com.nic.lgpower.ui.widgets.WidgetRenderer
import java.net.InetSocketAddress
import java.net.Socket

/**
 * Updates visibility and theme styling of the top-left `DEV` pill on [MainActivity].
 * Only visible when Developer Preview Mode ([DemoMode.isEnabled]) is turned on.
 */
internal fun MainActivity.refreshDevToolsButton(theme: ThemeConfig = ThemeManager.getActiveTheme(this)) {
    val btn = findViewById<TextView>(R.id.btn_dev_tools) ?: return
    val visible = DemoMode.isEnabled(appPrefs)
    btn.visibility = if (visible) View.VISIBLE else View.GONE
    if (!visible) return

    val d = resources.displayMetrics.density
    val accent = ThemeManager.getActiveAccentColor(this) ?: theme.btnAccentBg
    val hasOverride = DevDiagnostics.activeOverridesSummary(appPrefs) != "none"
    val borderColor = if (hasOverride) 0xFFFFAB40.toInt() else accent
    btn.setTextColor(borderColor)
    btn.background = GradientDrawable().apply {
        cornerRadius = 14f * d
        setColor(ColorUtil.withAlpha(borderColor, 0x22))
        setStroke((1f * d).toInt().coerceAtLeast(1), ColorUtil.withAlpha(borderColor, 0x88))
    }
}

/**
 * Draggable Developer Test Lab bottom sheet for live connection inspection, NVIDIA Shield
 * port 6466 / 8987 isolation debugging, and cross-app functional sanity tests.
 */
internal fun MainActivity.showDevToolsSheet() {
    val theme = ThemeManager.getActiveTheme(this)
    val accent = ThemeManager.getActiveAccentColor(this) ?: theme.btnAccentBg
    val d = resources.displayMetrics.density
    fun dp(v: Int) = (v * d).toInt()

    val sheet = createDraggableBottomSheet(
        theme = theme,
        horizontalPaddingDp = 16,
        bottomPaddingDp = 18,
        defaultHeightFraction = 0.82f,
    )
    val root = sheet.sheetRoot

    // Header row: title + Refresh + Copy Report
    val headerRow = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply { bottomMargin = dp(10) }
    }
    val titleTv = TextView(this).apply {
        text = getString(R.string.dev_lab_title)
        setTextColor(theme.primaryText)
        textSize = 17f
        setTypeface(null, Typeface.BOLD)
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
    }
    headerRow.addView(titleTv)

    fun makeActionChip(label: String, tint: Int = accent, onClick: () -> Unit): TextView =
        TextView(this).apply {
            text = label
            setTextColor(theme.primaryText)
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(dp(11), dp(7), dp(11), dp(7))
            background = GradientDrawable().apply {
                cornerRadius = 10f * d
                setColor(ColorUtil.withAlpha(tint, 0x26))
                setStroke((1f * d).toInt().coerceAtLeast(1), ColorUtil.withAlpha(tint, 0x66))
            }
            setRipple(this, rippleColor(theme), 10f)
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                onClick()
            }
        }

    lateinit var statusTv: TextView
    lateinit var logTv: TextView
    lateinit var logScroll: ScrollView

    fun activeShieldIp(): String {
        val active = TvStore.active(appPrefs)
        if (active != null && (TvStore.isShield(active) || TvStore.isAndroidTv(active))) {
            return active.ip
        }
        return TvStore.list(appPrefs)
            .firstOrNull { !DemoMode.isDemoDevice(it) && (TvStore.isShield(it) || TvStore.isAndroidTv(it)) }
            ?.ip
            .orEmpty()
    }

    fun buildStatusText(): String {
        val active = TvStore.active(appPrefs)
        val shieldIp = activeShieldIp()
        val s6466 = ShieldClient.diagnosticStatus()
        val s8987 = ShieldMouseClient.getInstance(this).diagnosticStatus(shieldIp)
        val pcState = wifiPcStateName(WifiPcClient.peekInstance()?.state())
        val btState = btHidStateName(btHid.state())
        val lgState = if (lgMode) (if (tvConnected) "CONNECTED" else "IDLE") else "INACTIVE"
        val overrides = DevDiagnostics.activeOverridesSummary(appPrefs)
        return buildString {
            appendLine("App: v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})  DemoMode=${DemoMode.isEnabled(appPrefs)}")
            appendLine("Active: ${active?.name ?: "None"} [${active?.type ?: "-"}] ip=${active?.ip.orEmpty().ifBlank { "-" }} demo=${DemoMode.isDemoDevice(active)}")
            appendLine(s6466)
            appendLine(s8987)
            appendLine("Other: LG=$lgState  WifiPC=$pcState  BT=$btState")
            append("Overrides: $overrides")
        }
    }

    fun refreshUi() {
        if (isFinishing || isDestroyed) return
        statusTv.text = buildStatusText()
        val lines = DevDiagnostics.entries()
        logTv.text = if (lines.isEmpty()) "(no diagnostic events yet)" else lines.joinToString("\n")
        logScroll.post { logScroll.fullScroll(View.FOCUS_DOWN) }
        refreshDevToolsButton(theme)
    }

    fun buildFullReport(): String {
        val allDevices = TvStore.list(appPrefs)
        val realDevices = allDevices.filter { !DemoMode.isDemoDevice(it) }
        val demoCount = allDevices.size - realDevices.size
        return buildString {
            appendLine("=== TVPower Dev Diagnostics ===")
            appendLine(buildStatusText())
            appendLine("--- Real Devices (${realDevices.size}, demo hidden: $demoCount) ---")
            realDevices.forEach { dev ->
                appendLine("* ${dev.name} [${dev.type}] ip=${dev.ip}")
            }
            val logs = DevDiagnostics.entries()
            appendLine("--- Event Log (${logs.size}) ---")
            logs.forEach { appendLine(it) }
        }
    }

    fun copyFullReport() {
        val report = buildFullReport()
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("TVPower Diagnostics", report))
        Toast.makeText(this, "Copied compact report (${report.length} chars)", Toast.LENGTH_SHORT).show()
    }

    fun shareFullReport() {
        val report = buildFullReport()
        val sendIntent = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(android.content.Intent.EXTRA_SUBJECT, "TVPower Developer Diagnostics")
            putExtra(android.content.Intent.EXTRA_TEXT, report)
        }
        runCatching {
            startActivity(android.content.Intent.createChooser(sendIntent, "Share diagnostics"))
        }.onFailure {
            Toast.makeText(this, "No share target available", Toast.LENGTH_SHORT).show()
        }
    }

    headerRow.addView(makeActionChip("Refresh", theme.secondaryText) { refreshUi() }.apply {
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply { marginEnd = dp(6) }
    })
    headerRow.addView(makeActionChip("Share", theme.secondaryText) { shareFullReport() }.apply {
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply { marginEnd = dp(6) }
    })
    headerRow.addView(makeActionChip("Copy", accent) { copyFullReport() })
    root.addView(headerRow)

    val scroll = ScrollView(this).apply {
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            0,
            1f,
        )
    }
    val body = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        layoutParams = ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        )
    }
    scroll.addView(body)
    root.addView(scroll)

    fun addSectionHeader(label: String) {
        body.addView(TextView(this).apply {
            text = label.uppercase()
            setTextColor(theme.secondaryText)
            textSize = 11f
            setTypeface(null, Typeface.BOLD)
            letterSpacing = 0.08f
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                topMargin = dp(12)
                bottomMargin = dp(6)
            }
        })
    }

    fun addChipGroup(builder: WrapLayout.() -> Unit) {
        val wrap = WrapLayout(this).apply {
            hGapPx = dp(6)
            vGapPx = dp(6)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
            builder()
        }
        body.addView(wrap)
    }

    fun addToggleRow(title: String, subtitle: String, checked: Boolean, onChanged: (Boolean) -> Unit) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(7), dp(10), dp(7))
            background = GradientDrawable().apply {
                cornerRadius = 10f * d
                setColor(ColorUtil.withAlpha(theme.circleBtnBg, 0xCC))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp(6) }
        }
        val textCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(8)
            }
        }
        textCol.addView(TextView(this).apply {
            text = title
            setTextColor(theme.primaryText)
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
        })
        textCol.addView(TextView(this).apply {
            text = subtitle
            setTextColor(theme.secondaryText)
            textSize = 11f
        })
        val sw = Switch(this).apply {
            isChecked = checked
            thumbTintList = ColorStateList.valueOf(theme.primaryText)
            trackTintList = ColorStateList.valueOf(ColorUtil.withAlpha(accent, 0x88))
            setOnCheckedChangeListener { _, isOn ->
                onChanged(isOn)
                refreshUi()
            }
        }
        row.setOnClickListener { sw.toggle() }
        row.addView(textCol)
        row.addView(sw)
        body.addView(row)
    }

    fun runAsyncTest(label: String, block: () -> String) {
        DevDiagnostics.log("Test", "START $label")
        AppExecutors.io {
            val t0 = System.currentTimeMillis()
            val out = runCatching { block() }.getOrElse { "EXCEPTION: ${it.javaClass.simpleName}: ${it.message}" }
            val dt = System.currentTimeMillis() - t0
            DevDiagnostics.log("Test", "DONE $label (${dt}ms) -> $out")
            runOnUiThread {
                if (!isFinishing && !isDestroyed) {
                    refreshUi()
                }
            }
        }
    }

    // ── 1. Live Status Card ──────────────────────────────────────────────────
    statusTv = TextView(this).apply {
        setTextColor(theme.primaryText)
        textSize = 11.5f
        typeface = Typeface.MONOSPACE
        setPadding(dp(10), dp(9), dp(10), dp(9))
        background = GradientDrawable().apply {
            cornerRadius = 10f * d
            setColor(ColorUtil.withAlpha(theme.circleBtnBg, 0xE6))
            setStroke((1f * d).toInt().coerceAtLeast(1), ColorUtil.withAlpha(theme.secondaryText, 0x44))
        }
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        )
    }
    body.addView(statusTv)

    // ── 2. Shield Port Isolation Switches ────────────────────────────────────
    addSectionHeader("Shield Protocol Isolation (A/B Debugging)")
    addToggleRow(
        title = "Block Port 6466 (Android TV Remote v2)",
        subtitle = "Test Shield using ONLY port 8987 companion service",
        checked = DevDiagnostics.isShield6466Blocked(appPrefs),
    ) { on ->
        DevDiagnostics.setShield6466Blocked(appPrefs, on)
        if (on) ShieldClient.disconnectShared()
    }
    addToggleRow(
        title = "Block Port 8987 (Shield Companion)",
        subtitle = "Test Shield using ONLY port 6466 remote service",
        checked = DevDiagnostics.isShield8987Blocked(appPrefs),
    ) { on ->
        DevDiagnostics.setShield8987Blocked(appPrefs, on)
        if (on) ShieldMouseClient.peekInstance()?.disconnect()
    }
    addToggleRow(
        title = "Disable Port 6466 FEATURE_IME",
        subtitle = "Negotiate port 6466 without keyboard/IME support (reconnects)",
        checked = DevDiagnostics.isShield6466ImeDisabled(appPrefs),
    ) { on ->
        DevDiagnostics.setShield6466ImeDisabled(appPrefs, on)
        ShieldClient.disconnectShared()
    }

    // ── 3. Shield Connection & Keyboard Actions ──────────────────────────────
    addSectionHeader("Shield Connection & IME Actions")
    addChipGroup {
        addView(makeActionChip("Disconnect 6466", Color.parseColor("#EF5350")) {
            ShieldClient.disconnectShared()
            refreshUi()
        })
        addView(makeActionChip("Disconnect 8987", Color.parseColor("#EF5350")) {
            ShieldMouseClient.peekInstance()?.disconnect()
            refreshUi()
        })
        addView(makeActionChip("Disconnect ALL Shield", Color.parseColor("#EF5350")) {
            ShieldClient.disconnectShared()
            ShieldMouseClient.peekInstance()?.disconnect()
            refreshUi()
        })
        addView(makeActionChip("Reconnect Shield") {
            val ip = activeShieldIp()
            if (ip.isBlank()) {
                DevDiagnostics.log("Test", "No Shield IP configured")
            } else {
                DevDiagnostics.log("Test", "Reconnect Shield ip=$ip")
                ShieldClient.disconnectShared()
                ShieldMouseClient.peekInstance()?.disconnect()
                if (shieldMode) {
                    startWatching()
                } else {
                    ShieldClient(this@showDevToolsSheet).resumeConnection(forceStart = true)
                    ShieldMouseClient.getInstance(this@showDevToolsSheet).connectIfPaired(ip)
                }
            }
            refreshUi()
        })
        addView(makeActionChip("6466 SetActive(0)") {
            runAsyncTest("6466 SetActive(0)") {
                "ok=${ShieldClient.sendRawSetActive(0)}"
            }
        })
        addView(makeActionChip("Probe 6466 & 8987") {
            val ip = activeShieldIp()
            runAsyncTest("Probe Shield $ip") {
                if (ip.isBlank()) return@runAsyncTest "no Shield IP"
                val r6466 = probeTcpPort(this@showDevToolsSheet, ip, ShieldClient.REMOTE_PORT)
                val r8987 = probeTcpPort(this@showDevToolsSheet, ip, ShieldMouseProto.DEFAULT_PORT)
                "6466=$r6466 8987=$r8987"
            }
        })
        addView(makeActionChip("Fetch Apps (8987)") {
            val ip = activeShieldIp()
            runAsyncTest("Shield Fetch Apps") {
                if (ip.isBlank()) "no Shield IP"
                else "apps=${ShieldMouseClient.getInstance(this@showDevToolsSheet).fetchInstalledApps(ip)?.size ?: "null"}"
            }
        })
        addView(makeActionChip("Type \"abc\"") {
            runAsyncTest("Shield Type abc") {
                formatCmdResult(shieldClient.sendTextDelta("abc"))
            }
        })
        addView(makeActionChip("Backspace") {
            runAsyncTest("Shield Backspace") {
                formatCmdResult(shieldClient.sendBackspace(1))
            }
        })
        addView(makeActionChip("Submit") {
            runAsyncTest("Shield Submit") {
                formatCmdResult(shieldClient.sendEnter())
            }
        })
    }

    // ── 4. Cross-App Functional Tests ────────────────────────────────────────
    addSectionHeader("App-Wide Functional Tests")
    addChipGroup {
        addView(makeActionChip("Probe Active Device") {
            val active = TvStore.active(appPrefs)
            runAsyncTest("Probe ${active?.name ?: "none"}") {
                if (active == null) return@runAsyncTest "no active device"
                if (DemoMode.isDemoDevice(active)) return@runAsyncTest "demo device (offline)"
                when {
                    TvStore.isShield(active) || TvStore.isAndroidTv(active) -> {
                        val p6466 = probeTcpPort(this@showDevToolsSheet, active.ip, ShieldClient.REMOTE_PORT)
                        val p8987 = probeTcpPort(this@showDevToolsSheet, active.ip, ShieldMouseProto.DEFAULT_PORT)
                        "6466=$p6466 8987=$p8987"
                    }
                    TvStore.isWifiPc(active) -> "wifiPc=${wifiPcStateName(wifiPc.state())} ip=${active.ip}"
                    TvStore.isBtPc(active) -> "btHid=${btHidStateName(btHid.state())}"
                    TvStore.isSmartHome(active) -> "smartHomeMode=$smartHomeMode"
                    active.ip.isNotBlank() -> {
                        val host = active.ip.substringBefore(':')
                        val port = active.ip.substringAfter(':', "").toIntOrNull() ?: when {
                            TvStore.isLgTv(active) -> 3000
                            TvStore.isSamsung(active) -> 8002
                            TvStore.isRoku(active) -> 8060
                            else -> 80
                        }
                        "tcp($host:$port)=${probeTcpPort(this@showDevToolsSheet, host, port)}"
                    }
                    else -> "no IP"
                }
            }
        })
        addView(makeActionChip("Key: OK") {
            runAsyncTest("Key OK") { formatCmdResult(dispatchActiveRemoteKey(RemoteKey.OK)) }
        })
        addView(makeActionChip("Key: Back") {
            runAsyncTest("Key Back") { formatCmdResult(dispatchActiveRemoteKey(RemoteKey.BACK)) }
        })
        addView(makeActionChip("Key: Vol+") {
            runAsyncTest("Key Vol+") { formatCmdResult(dispatchActiveRemoteKey(RemoteKey.VOL_UP)) }
        })
        addView(makeActionChip("Key: Vol-") {
            runAsyncTest("Key Vol-") { formatCmdResult(dispatchActiveRemoteKey(RemoteKey.VOL_DOWN)) }
        })
        addView(makeActionChip("Keyboard Dialog") {
            sheet.dialog.dismiss()
            showTextInputDialog()
        })
        addView(makeActionChip("Launch QuickPad") {
            val activeId = TvStore.activeId(appPrefs).orEmpty()
            DevDiagnostics.log("Test", "Launching QuickPad for target=$activeId")
            sheet.dialog.dismiss()
            startActivity(QuickPadActivity.createIntent(this@showDevToolsSheet, targetDeviceId = activeId))
        })
        addView(makeActionChip("Refresh Widgets") {
            DevDiagnostics.log("Test", "WidgetRenderer.refreshAllAsync")
            WidgetRenderer.refreshAllAsync(this@showDevToolsSheet)
            Toast.makeText(this@showDevToolsSheet, "Refreshed all widgets", Toast.LENGTH_SHORT).show()
            refreshUi()
        })
        addView(makeActionChip("Dry-Run Backup") {
            runAsyncTest("Backup Round-Trip") {
                val bytes = SettingsBackup.createBackupBytes(this@showDevToolsSheet, appPrefs, passphrase = null)
                when (val inspected = SettingsBackup.inspect(bytes)) {
                    is SettingsBackup.InspectResult.Ready -> {
                        val parsed = inspected.backup
                        val leakedDevKeys = parsed.prefs.keys.count { it.startsWith("dev_demo_") }
                        "ok size=${bytes.size}B devices=${parsed.summary.deviceCount} prefs=${parsed.prefs.size} leakedDevKeys=$leakedDevKeys"
                    }
                    is SettingsBackup.InspectResult.Invalid -> "INVALID(${inspected.message})"
                    is SettingsBackup.InspectResult.UnsupportedVersion -> "UNSUPPORTED(v${inspected.format})"
                    is SettingsBackup.InspectResult.NeedsPassphrase -> "NEEDS_PASSPHRASE"
                }
            }
        })
        addView(makeActionChip("Disconnect All Clients", Color.parseColor("#EF5350")) {
            DevDiagnostics.log("Test", "Disconnecting all active clients")
            ShieldClient.disconnectShared()
            ShieldMouseClient.peekInstance()?.disconnect()
            WifiPcClient.peekInstance()?.disconnect()
            SamsungClient.resetConnection()
            FireTvClient.resetConnection()
            AppleTvSessionManager.disconnectShared()
            SmartDriverRegistry.closeAll()
            refreshUi()
        })
    }

    // ── 5. Live Diagnostic Log ───────────────────────────────────────────────
    val logHeader = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply {
            topMargin = dp(12)
            bottomMargin = dp(6)
        }
    }
    logHeader.addView(TextView(this).apply {
        text = "LIVE DIAGNOSTIC LOG"
        setTextColor(theme.secondaryText)
        textSize = 11f
        setTypeface(null, Typeface.BOLD)
        letterSpacing = 0.08f
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
    })
    logHeader.addView(makeActionChip("Clear Log", theme.secondaryText) {
        DevDiagnostics.clear()
        refreshUi()
    })
    body.addView(logHeader)

    logTv = TextView(this).apply {
        setTextColor(theme.primaryText)
        textSize = 10.5f
        typeface = Typeface.MONOSPACE
        setTextIsSelectable(true)
        setPadding(dp(8), dp(8), dp(8), dp(8))
    }
    logScroll = ScrollView(this).apply {
        isNestedScrollingEnabled = true
        background = GradientDrawable().apply {
            cornerRadius = 10f * d
            setColor(ColorUtil.withAlpha(theme.circleBtnBg, 0xD8))
            setStroke((1f * d).toInt().coerceAtLeast(1), ColorUtil.withAlpha(theme.secondaryText, 0x33))
        }
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            dp(190),
        )
        addView(logTv)
    }
    body.addView(logScroll)

    val listener: () -> Unit = {
        runOnUiThread {
            if (sheet.dialog.isShowing && !isFinishing && !isDestroyed) {
                refreshUi()
            }
        }
    }
    DevDiagnostics.addListener(listener)
    sheet.dialog.setOnDismissListener {
        DevDiagnostics.removeListener(listener)
    }

    refreshUi()
    sheet.show()
}

private fun probeTcpPort(context: Context, host: String, port: Int, timeoutMs: Int = 1_500): String {
    val t0 = System.currentTimeMillis()
    return try {
        val net = LanNetwork.networkForTarget(context, host)
        val s = net?.socketFactory?.createSocket() ?: Socket()
        s.use { sock ->
            sock.connect(InetSocketAddress(host, port), timeoutMs)
        }
        "OPEN(${System.currentTimeMillis() - t0}ms)"
    } catch (e: Exception) {
        "ERR(${e.javaClass.simpleName}:${e.message?.take(40) ?: ""})"
    }
}

private fun formatCmdResult(res: CommandResult): String = when (res) {
    is CommandResult.Success -> "Success"
    is CommandResult.NeedsPairing -> "NeedsPairing"
    is CommandResult.Error -> "Error(${res.message})"
}

private fun wifiPcStateName(state: WifiPcClient.State?): String = when (state) {
    null -> "idle"
    WifiPcClient.State.Disconnected -> "Disconnected"
    WifiPcClient.State.Connecting -> "Connecting"
    WifiPcClient.State.NeedsPairing -> "NeedsPairing"
    is WifiPcClient.State.Connected -> "Connected"
}

private fun btHidStateName(state: BluetoothHidClient.State?): String = when (state) {
    null -> "idle"
    BluetoothHidClient.State.Unsupported -> "Unsupported"
    BluetoothHidClient.State.NeedsPermission -> "NeedsPermission"
    BluetoothHidClient.State.BluetoothOff -> "BluetoothOff"
    is BluetoothHidClient.State.NotPaired -> "NotPaired"
    BluetoothHidClient.State.Disconnected -> "Disconnected"
    BluetoothHidClient.State.Connecting -> "Connecting"
    is BluetoothHidClient.State.Connected -> "Connected"
}
