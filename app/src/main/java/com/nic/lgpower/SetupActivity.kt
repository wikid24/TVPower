package com.nic.lgpower

import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity

class SetupActivity : AppCompatActivity() {

    private val client by lazy { WebOsClient(this) }
    private val shieldClient by lazy { ShieldClient(this) }
    private val prefs by lazy { getSharedPreferences("webos", MODE_PRIVATE) }
    // Adding a second device from the remote, as opposed to first-run setup
    private val addMode by lazy { intent.getBooleanExtra(EXTRA_ADD_TV, false) }
    // Set once the new device is saved; until then backing out must restore the device that was active,
    // even after pairing has already overwritten the live connection prefs
    private var added = false
    private var addCancelled = false
    // Fingerprints from discovery, and the one for the TV being paired (fetched for manual entries)
    private val udns = HashMap<String, String>()
    @Volatile private var pairedUdn: String? = null
    private var stopPairing: (() -> Unit)? = null
    private val timeoutHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private var pairingTimeout: Runnable? = null
    private var manualType: String = TvStore.TYPE_WEBOS

    private data class DiscoveredDevice(
        val ip: String,
        val name: String,
        val udn: String?,
        val type: String,
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_setup)
        SystemBars.applyTo(this, findViewById(R.id.setup_root), ThemeManager.getActiveTheme(this).windowBg)
        applyTheme()
        // Settles the saved-TV list before pairing writes the live prefs, so a fresh
        // install is not mistaken for an upgrade with an unnamed TV
        TvStore.list(prefs)
        if (addMode) {
            // A recreated activity (rotation) must not run this again: by then the live prefs may
            // already hold the new TV, and beginAdd would copy them into the active entry
            if (savedInstanceState == null) TvStore.beginAdd(prefs)
            findViewById<TextView>(R.id.setup_subtitle).text = "Add a TV or NVIDIA Shield"
        }
        startDiscovery()
    }

    // The remote below resumes before this activity is destroyed and copies the live prefs into
    // the active TV, so leaving has to restore them from onPause
    override fun onPause() {
        super.onPause()
        cancelAddIfAbandoned()
    }

    override fun onDestroy() {
        super.onDestroy()
        stopPairing?.invoke()
        pairingTimeout?.let { timeoutHandler.removeCallbacks(it) }
        cancelAddIfAbandoned()
    }

    private fun cancelAddIfAbandoned() {
        if (!addMode || added || addCancelled || !isFinishing) return
        addCancelled = true
        // Stopped before the restore: a key stored after it would pair the active entry with the new TV
        stopPairing?.invoke()
        stopPairing = null
        TvStore.cancelAdd(prefs)
    }



    // ── Discovery ─────────────────────────────────────────────────────────────

    private fun startDiscovery() {
        showScreen(Screen.SEARCHING)
        Thread {
            val tvList = java.util.concurrent.atomic.AtomicReference<List<TvDiscovery.Found>>(emptyList())
            val shieldList = java.util.concurrent.atomic.AtomicReference<List<ShieldDiscovery.FoundShield>>(emptyList())
            val latch = java.util.concurrent.CountDownLatch(2)
            Thread { tvList.set(TvDiscovery.discoverDetailed(this)); latch.countDown() }.start()
            Thread { shieldList.set(ShieldDiscovery.discover(this)); latch.countDown() }.start()
            latch.await()

            val devices = ArrayList<DiscoveredDevice>()
            tvList.get().forEach { f ->
                f.udn?.let { udns[f.ip] = it }
                devices.add(DiscoveredDevice(f.ip, "LG TV", f.udn, TvStore.TYPE_WEBOS))
            }
            shieldList.get().forEach { s ->
                devices.add(DiscoveredDevice(s.ip, s.name ?: "NVIDIA Shield", s.serviceName, TvStore.TYPE_SHIELD))
            }
            runOnUiThread { showTvList(devices) }
        }.start()
    }

    private fun showTvList(devices: List<DiscoveredDevice>) {
        showScreen(Screen.TV_LIST)
        val theme = ThemeManager.getActiveTheme(this)
        val d = resources.displayMetrics.density

        val label = findViewById<TextView>(R.id.tv_list_label)
        label.setTextColor(theme.sectionLabel)

        val container = findViewById<LinearLayout>(R.id.tv_items_container)
        val noTvs = findViewById<View>(R.id.no_tvs_layout)

        setupManualEntry(theme, d)

        if (devices.isEmpty()) {
            label.text = ""
            noTvs.visibility = View.VISIBLE
            container.removeAllViews()
            applyButton(
                findViewById(R.id.btn_search_again), theme,
                accent = false
            )
            findViewById<View>(R.id.btn_search_again).setOnClickListener { startDiscovery() }
            return
        }

        label.text = if (devices.size == 1) "DEVICE FOUND" else "DEVICES FOUND"
        noTvs.visibility = View.GONE

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(theme.surfaceBg)
                cornerRadius = 14 * d
            }
            clipToOutline = true
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        devices.forEachIndexed { i, dev ->
            if (i > 0) {
                card.addView(View(this).apply {
                    setBackgroundColor(theme.divider)
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, 1
                    ).also { it.marginStart = (16 * d).toInt() }
                })
            }
            val already = TvStore.match(prefs, dev.ip, dev.udn, dev.type)
            val isShield = dev.type == TvStore.TYPE_SHIELD
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                isClickable = already == null; isFocusable = already == null
                alpha = if (already == null) 1f else 0.45f
                setPadding((16 * d).toInt(), 0, (16 * d).toInt(), 0)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, (60 * d).toInt()
                )
                if (already == null) {
                    setOnClickListener {
                        if (isShield) selectShield(dev.ip, dev.name)
                        else selectTv(dev.ip)
                    }
                }
            }
            val typeTag = if (isShield) "NVIDIA Shield" else "LG TV"
            row.addView(LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                addView(TextView(this@SetupActivity).apply {
                    text = already?.name ?: dev.name
                    textSize = 16f
                    setTextColor(theme.primaryText)
                })
                addView(TextView(this@SetupActivity).apply {
                    text = if (already == null) "$typeTag · ${dev.ip}" else "$typeTag · ${dev.ip} · already added"
                    textSize = 13f
                    setTextColor(theme.secondaryText)
                })
            })
            card.addView(row)
        }

        container.removeAllViews()
        container.addView(card)
    }

    private fun setupManualEntry(theme: ThemeConfig, d: Float) {
        val toggle = findViewById<android.widget.Button>(R.id.btn_manual_ip)
        val card = findViewById<LinearLayout>(R.id.manual_ip_card)
        val field = findViewById<android.widget.EditText>(R.id.edit_manual_ip)
        val connect = findViewById<android.widget.Button>(R.id.btn_manual_connect)
        val btnTv = findViewById<android.widget.Button>(R.id.btn_manual_type_tv)
        val btnShield = findViewById<android.widget.Button>(R.id.btn_manual_type_shield)
        val hint = findViewById<TextView>(R.id.manual_ip_hint)

        fun refreshManualType() {
            val shield = manualType == TvStore.TYPE_SHIELD
            applyButton(btnTv, theme, accent = !shield)
            applyButton(btnShield, theme, accent = shield)
            hint.text = if (shield) {
                "Find it under Settings › Network & Internet on your NVIDIA Shield. Port 6466 / 6467 must be reachable."
            } else {
                "Find it under Settings › General › Network on the TV. The phone must be able to reach the TV on port 3001."
            }
        }
        refreshManualType()
        btnTv.setOnClickListener { manualType = TvStore.TYPE_WEBOS; refreshManualType() }
        btnShield.setOnClickListener { manualType = TvStore.TYPE_SHIELD; refreshManualType() }

        applyButton(toggle, theme, accent = false)
        applyButton(connect, theme, accent = true)
        card.background = GradientDrawable().apply { setColor(theme.surfaceBg); cornerRadius = 14 * d }
        findViewById<TextView>(R.id.manual_ip_label).setTextColor(theme.sectionLabel)
        hint.setTextColor(theme.secondaryText)
        field.setTextColor(theme.primaryText)
        field.setHintTextColor(ColorUtil.withAlpha(theme.secondaryText, 0x78))
        field.background = GradientDrawable().apply {
            setColor(theme.windowBg); cornerRadius = 10 * d
            setStroke((1f * d).toInt(), theme.btnGhostBorder)
        }

        card.visibility = View.GONE
        toggle.visibility = View.VISIBLE
        toggle.setOnClickListener {
            toggle.visibility = View.GONE
            card.visibility = View.VISIBLE
            field.requestFocus()
            (getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager)
                .showSoftInput(field, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
        }
        val go = {
            val ip = field.text.toString().trim()
            if (IPV4.matches(ip)) {
                (getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager)
                    .hideSoftInputFromWindow(field.windowToken, 0)
                if (manualType == TvStore.TYPE_SHIELD) selectShield(ip, null) else selectTv(ip)
            } else {
                field.error = "Enter a valid IPv4 address"
            }
        }
        connect.setOnClickListener { go() }
        field.setOnEditorActionListener { _, _, _ -> go(); true }
    }

    // ── Pairing ───────────────────────────────────────────────────────────────

    private fun selectTv(ip: String) {
        showPairingScreen(ip, connecting = true)
        // If the TV never answers the registration (off, unreachable, or webOS
        // rejecting the handshake), fail visibly instead of spinning forever
        pairingTimeout?.let { timeoutHandler.removeCallbacks(it) }
        pairingTimeout = Runnable {
            stopPairing?.invoke()
            stopPairing = null
            showPairingFailed(ip, isShield = false, suggestedName = null)
        }.also { timeoutHandler.postDelayed(it, 30_000) }

        stopPairing = client.watchForPairing(
            ip = ip,
            onPromptShown = {
                // Prompt is on the TV screen — the user may take a while, stop the clock
                pairingTimeout?.let { timeoutHandler.removeCallbacks(it) }
                runOnUiThread { showPairingScreen(ip, connecting = false) }
            },
            onPaired = {
                pairingTimeout?.let { timeoutHandler.removeCallbacks(it) }
                // Backing out restores the active TV's prefs on the UI thread, so these writes go
                // there too and are skipped once that has happened
                runOnUiThread {
                    if (addCancelled) return@runOnUiThread
                    client.saveTvIp(ip)
                    prefs.edit().putString("device_type", TvStore.TYPE_WEBOS).apply()
                    pairedUdn = udns[ip]
                    // Grab MAC (and the fingerprint, if discovery did not have it) while the name step shows
                    Thread {
                        val mac = client.getMacFromDevice()
                        if (mac != null) runOnUiThread { if (!addCancelled) client.saveTvMac(mac) }
                        if (pairedUdn == null) pairedUdn = TvDiscovery.fingerprint(this, ip)
                    }.start()
                    showSuccess(ip, TvStore.TYPE_WEBOS, null)
                }
            }
        )
    }

    private fun selectShield(ip: String, suggestedName: String?) {
        showPairingScreen(ip, connecting = true, isShield = true)
        pairingTimeout?.let { timeoutHandler.removeCallbacks(it) }
        pairingTimeout = Runnable {
            stopPairing?.invoke()
            stopPairing = null
            showPairingFailed(ip, isShield = true, suggestedName = suggestedName)
        }.also { timeoutHandler.postDelayed(it, 15_000) }

        stopPairing = shieldClient.startPairing(
            ip = ip,
            onPinPrompt = { session ->
                pairingTimeout?.let { timeoutHandler.removeCallbacks(it) }
                runOnUiThread {
                    if (addCancelled || isFinishing) { session.close(); return@runOnUiThread }
                    showShieldPinPrompt(ip, session, suggestedName)
                }
            },
            onError = { _ ->
                pairingTimeout?.let { timeoutHandler.removeCallbacks(it) }
                runOnUiThread {
                    if (!addCancelled && !isFinishing) {
                        showPairingFailed(ip, isShield = true, suggestedName = suggestedName)
                    }
                }
            }
        )
    }

    private fun showShieldPinPrompt(
        ip: String,
        session: ShieldClient.PairingSession,
        suggestedName: String?,
    ) {
        val theme = ThemeManager.getActiveTheme(this)
        val d = resources.displayMetrics.density
        findViewById<ProgressBar>(R.id.pairing_spinner).visibility = View.GONE
        findViewById<TextView>(R.id.pairing_message).apply {
            text = "Enter the 6-character code\nshown on your TV"
            setTextColor(theme.secondaryText)
        }

        val pinGroup = findViewById<View>(R.id.pin_group)
        val pinField = findViewById<android.widget.EditText>(R.id.edit_shield_pin)
        val pinError = findViewById<TextView>(R.id.pin_error)
        val pinSubmit = findViewById<android.widget.Button>(R.id.btn_pin_submit)

        findViewById<TextView>(R.id.pin_label).setTextColor(theme.sectionLabel)
        pinField.setTextColor(theme.primaryText)
        pinField.setHintTextColor(ColorUtil.withAlpha(theme.secondaryText, 0x78))
        pinField.background = GradientDrawable().apply {
            setColor(theme.windowBg); cornerRadius = 10 * d
            setStroke((1f * d).toInt(), theme.btnGhostBorder)
        }
        pinField.setText("")
        pinError.visibility = View.GONE
        applyButton(pinSubmit, theme, accent = true)
        pinSubmit.isEnabled = true
        pinSubmit.text = "Pair"
        pinGroup.visibility = View.VISIBLE

        stopPairing = { session.close() }

        val submit = {
            val pin = pinField.text.toString().trim()
            if (pin.length != 6) {
                pinError.text = "Enter all 6 characters shown on your TV"
                pinError.visibility = View.VISIBLE
            } else {
                pinError.visibility = View.GONE
                pinSubmit.isEnabled = false
                pinSubmit.text = "Pairing…"
                Thread {
                    val res = session.submitPin(pin)
                    runOnUiThread {
                        if (addCancelled || isFinishing) return@runOnUiThread
                        when (res) {
                            is ShieldClient.PinResult.Success -> {
                                (getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager)
                                    .hideSoftInputFromWindow(pinField.windowToken, 0)
                                pinGroup.visibility = View.GONE
                                shieldClient.savePairedDevice(ip, session.fingerprint())
                                showSuccess(ip, TvStore.TYPE_SHIELD, suggestedName)
                            }
                            is ShieldClient.PinResult.InvalidPin -> {
                                pinSubmit.isEnabled = true
                                pinSubmit.text = "Pair"
                                pinError.text = "Code didn't match — check your TV and try again"
                                pinError.visibility = View.VISIBLE
                                pinField.selectAll()
                            }
                            is ShieldClient.PinResult.Error -> {
                                pinGroup.visibility = View.GONE
                                showPairingFailed(ip, isShield = true, suggestedName = suggestedName)
                            }
                        }
                    }
                }.start()
            }
        }
        pinSubmit.setOnClickListener { submit() }
        pinField.setOnEditorActionListener { _, _, _ -> submit(); true }
        pinField.requestFocus()
        (getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager)
            .showSoftInput(pinField, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
    }

    private fun showPairingFailed(ip: String, isShield: Boolean, suggestedName: String?) {
        val theme = ThemeManager.getActiveTheme(this)
        findViewById<View>(R.id.pin_group).visibility = View.GONE
        findViewById<TextView>(R.id.pairing_message).apply {
            text = if (isShield) {
                "Can't reach the NVIDIA Shield.\nMake sure it's awake and on the same network,\nthen try again."
            } else {
                "Can't reach the TV.\nMake sure it's on, restart it,\nthen try again."
            }
            setTextColor(theme.secondaryText)
        }
        findViewById<ProgressBar>(R.id.pairing_spinner).visibility = View.GONE
        val retry  = findViewById<android.widget.Button>(R.id.btn_pairing_retry)
        val search = findViewById<android.widget.Button>(R.id.btn_pairing_search)
        applyButton(retry, theme, accent = true)
        applyButton(search, theme, accent = false)
        retry.visibility = View.VISIBLE
        search.visibility = View.VISIBLE
        retry.setOnClickListener {
            if (isShield) selectShield(ip, suggestedName) else selectTv(ip)
        }
        search.setOnClickListener { startDiscovery() }
    }

    private fun showPairingScreen(ip: String, connecting: Boolean, isShield: Boolean = false) {
        showScreen(Screen.PAIRING)
        val theme = ThemeManager.getActiveTheme(this)
        val d = resources.displayMetrics.density

        val card = findViewById<LinearLayout>(R.id.pairing_card)
        card.background = GradientDrawable().apply {
            setColor(theme.surfaceBg)
            cornerRadius = 16 * d
        }

        findViewById<TextView>(R.id.pairing_ip).apply {
            text = ip
            setTextColor(theme.primaryText)
        }
        findViewById<TextView>(R.id.pairing_message).apply {
            text = when {
                isShield -> "Connecting to NVIDIA Shield…"
                connecting -> "Connecting…"
                else -> "Accept the pairing prompt\non your TV to continue"
            }
            setTextColor(theme.secondaryText)
        }
        findViewById<ProgressBar>(R.id.pairing_spinner).visibility = View.VISIBLE
        findViewById<View>(R.id.pin_group).visibility = View.GONE
        findViewById<View>(R.id.name_group).visibility = View.GONE
        findViewById<View>(R.id.btn_pairing_retry).visibility = View.GONE
        findViewById<View>(R.id.btn_pairing_search).visibility = View.GONE
    }

    private fun showSuccess(ip: String, type: String, suggestedName: String?) {
        stopPairing = null
        val theme = ThemeManager.getActiveTheme(this)
        val d = resources.displayMetrics.density

        findViewById<TextView>(R.id.pairing_message).apply {
            text = "Connected!"
            setTextColor(theme.btnAccentBg)
        }
        findViewById<ProgressBar>(R.id.pairing_spinner).visibility = View.GONE

        val group = findViewById<LinearLayout>(R.id.name_group)
        val field = findViewById<android.widget.EditText>(R.id.edit_tv_name)
        val done  = findViewById<android.widget.Button>(R.id.btn_name_done)
        findViewById<TextView>(R.id.name_label).apply {
            text = if (type == TvStore.TYPE_SHIELD) "NAME THIS SHIELD" else "NAME THIS TV"
            setTextColor(theme.sectionLabel)
        }
        field.setTextColor(theme.primaryText)
        field.setHintTextColor(ColorUtil.withAlpha(theme.secondaryText, 0x78))
        field.background = GradientDrawable().apply {
            setColor(theme.windowBg); cornerRadius = 10 * d
            setStroke((1f * d).toInt(), theme.btnGhostBorder)
        }
        field.setText(suggestedName?.takeIf { it.isNotBlank() } ?: TvStore.nextDefaultName(prefs, type))
        field.selectAll()
        applyButton(done, theme, accent = true)
        group.visibility = View.VISIBLE

        var finishing = false
        val finishSetup = {
            if (!finishing) {
                finishing = true
                (getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager)
                    .hideSoftInputFromWindow(field.windowToken, 0)
                TvStore.addFromLive(prefs, field.text.toString(), pairedUdn ?: "", type)
                added = true
                if (!addMode) prefs.edit().putBoolean(MainActivity.PREF_TOUR_PENDING, true).apply()
                done.isEnabled = false
                done.text = "Setting up…"
                Thread {
                    if (type == TvStore.TYPE_SHIELD) {
                        val apps = shieldClient.listApps()
                        val picked = ShieldClient.pickDefaultShortcuts(apps)
                        if (picked.isNotEmpty()) {
                            shieldClient.saveShortcuts(picked)
                            picked.forEach { app -> app.iconUrl?.let { client.cacheIcon(app.id, it) } }
                        }
                    } else {
                        val (apps, _) = client.listApps()
                        val picked = client.pickDefaultShortcuts(apps)
                        if (picked.isNotEmpty()) {
                            client.saveShortcuts(picked)
                            picked.forEach { app -> app.iconUrl?.let { client.cacheIcon(app.id, it) } }
                        }
                    }
                    runOnUiThread {
                        startActivity(Intent(this, MainActivity::class.java))
                        finish()
                    }
                }.start()
            }
        }
        done.setOnClickListener { finishSetup() }
        field.setOnEditorActionListener { _, _, _ -> finishSetup(); true }
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    private enum class Screen { SEARCHING, TV_LIST, PAIRING }

    companion object {
        const val EXTRA_ADD_TV = "add_tv"
        private val IPV4 = Regex("""^((25[0-5]|2[0-4]\d|1\d\d|[1-9]?\d)\.){3}(25[0-5]|2[0-4]\d|1\d\d|[1-9]?\d)$""")
    }

    private fun showScreen(s: Screen) {
        findViewById<View>(R.id.screen_searching).visibility = if (s == Screen.SEARCHING) View.VISIBLE else View.GONE
        findViewById<View>(R.id.screen_tv_list).visibility   = if (s == Screen.TV_LIST)   View.VISIBLE else View.GONE
        findViewById<View>(R.id.screen_pairing).visibility   = if (s == Screen.PAIRING)   View.VISIBLE else View.GONE
        findViewById<View>(R.id.btn_ir_only).visibility =
            if (s != Screen.PAIRING && !addMode && hasIr) View.VISIBLE else View.GONE
    }

    private val hasIr by lazy {
        (getSystemService(CONSUMER_IR_SERVICE) as? android.hardware.ConsumerIrManager)?.hasIrEmitter() == true
    }

    private fun applyButton(btn: View, theme: ThemeConfig, accent: Boolean) {
        val d = resources.displayMetrics.density
        (btn as? android.widget.Button)?.apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 10 * d
                setColor(if (accent) theme.btnAccentBg else 0)
                if (!accent) setStroke((1f * d).toInt(), theme.btnGhostBorder)
            }
            setTextColor(if (accent) theme.btnAccentText else theme.secondaryText)
        }
    }

    @Suppress("DEPRECATION")
    private fun applyTheme() {
        val theme = ThemeManager.getActiveTheme(this)
        ThemeManager.applyToRoot(findViewById(R.id.setup_root), theme)
        window.statusBarColor = theme.windowBg
        window.navigationBarColor = theme.windowBg

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val flags = window.decorView.systemUiVisibility
            window.decorView.systemUiVisibility = if (theme.statusBarLightIcons)
                flags or View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
            else
                flags and View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR.inv()
        }

        findViewById<TextView>(R.id.setup_title).setTextColor(theme.primaryText)
        findViewById<TextView>(R.id.setup_subtitle).setTextColor(theme.secondaryText)
        findViewById<TextView>(R.id.search_label).setTextColor(theme.secondaryText)
        findViewById<TextView>(R.id.no_tvs_label).setTextColor(theme.secondaryText)
        findViewById<TextView>(R.id.btn_ir_only).apply {
            setTextColor(theme.secondaryText)
            paintFlags = paintFlags or android.graphics.Paint.UNDERLINE_TEXT_FLAG
            setOnClickListener { startActivity(Intent(this@SetupActivity, ServiceRemoteActivity::class.java)) }
        }
    }
}
