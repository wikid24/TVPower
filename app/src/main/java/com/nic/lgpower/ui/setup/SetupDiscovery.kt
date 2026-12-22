package com.nic.lgpower.ui.setup

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import com.nic.lgpower.R
import com.nic.lgpower.core.AppExecutors
import com.nic.lgpower.core.AppPrefs
import com.nic.lgpower.core.TvStore
import com.nic.lgpower.devices.androidtv.ShieldClient
import com.nic.lgpower.devices.androidtv.ShieldDiscovery
import com.nic.lgpower.devices.pc.BluetoothHidClient
import com.nic.lgpower.devices.pc.PcShortcutStore
import com.nic.lgpower.devices.pc.WifiPcClient
import com.nic.lgpower.devices.pc.WifiPcDiscovery
import com.nic.lgpower.devices.pc.WifiPcProto
import com.nic.lgpower.devices.roku.RokuClient
import com.nic.lgpower.devices.roku.RokuDiscovery
import com.nic.lgpower.devices.samsung.SamsungDiscovery
import com.nic.lgpower.devices.samsung.SamsungProto
import com.nic.lgpower.devices.samsung.SamsungTvClient
import com.nic.lgpower.devices.smarthome.SmartDiscoveredDevice
import com.nic.lgpower.devices.smarthome.SmartDriverRegistry
import com.nic.lgpower.devices.smarthome.SmartHomeStore
import com.nic.lgpower.devices.smarthome.YeelightDriver
import com.nic.lgpower.devices.smarthome.YeelightProto
import com.nic.lgpower.devices.webos.WebOsClient
import com.nic.lgpower.devices.webos.WebOsDiscovery
import com.nic.lgpower.ui.main.MainActivity
import com.nic.lgpower.ui.settings.SettingsBackupUi
import com.nic.lgpower.ui.theme.ColorUtil
import com.nic.lgpower.ui.theme.SystemBars
import com.nic.lgpower.ui.theme.ThemeConfig
import com.nic.lgpower.ui.theme.ThemeManager
import com.nic.lgpower.ui.views.showWarningSheet
import com.nic.lgpower.ui.setup.SetupActivity.DiscoveredDevice
import com.nic.lgpower.ui.setup.SetupActivity.Screen


/** Network device discovery (SSDP/mDNS/UDP), results list, manual IP entry, and Smart Lights entry. */

/** Formats media-app names like `"Jellyfin (HomeServer)"` / `"Plex (Shield)"` (matching Kodi). */
internal fun formatMediaAppName(brand: String, rawName: String?): String {
    val clean = rawName?.trim().orEmpty()
    if (clean.isEmpty() || clean.equals(brand, ignoreCase = true)) return brand
    if (clean.startsWith(brand, ignoreCase = true)) return clean
    return "$brand ($clean)"
}

// ── Discovery ─────────────────────────────────────────────────────────────

internal fun SetupActivity.startDiscovery() {
    val scanGen = discoveryGen.incrementAndGet()
    showScreen(Screen.SEARCHING)
    AppExecutors.io {
        val tvList = java.util.concurrent.atomic.AtomicReference<List<WebOsDiscovery.Found>>(emptyList())
        val samsungList = java.util.concurrent.atomic.AtomicReference<List<SamsungDiscovery.FoundSamsung>>(emptyList())
        val rokuList = java.util.concurrent.atomic.AtomicReference<List<RokuDiscovery.FoundRoku>>(emptyList())
        val shieldList = java.util.concurrent.atomic.AtomicReference<List<ShieldDiscovery.FoundShield>>(emptyList())
        val fireTvList = java.util.concurrent.atomic.AtomicReference<List<com.nic.lgpower.devices.firetv.FireTvDiscovery.FoundFireTv>>(emptyList())
        val vizioList = java.util.concurrent.atomic.AtomicReference<List<com.nic.lgpower.devices.vizio.VizioDiscovery.FoundVizio>>(emptyList())
        val sonyList = java.util.concurrent.atomic.AtomicReference<List<com.nic.lgpower.devices.sony.SonyDiscovery.FoundSony>>(emptyList())
        val kodiList = java.util.concurrent.atomic.AtomicReference<List<com.nic.lgpower.devices.kodi.KodiDiscovery.FoundKodi>>(emptyList())
        val plexList = java.util.concurrent.atomic.AtomicReference<List<com.nic.lgpower.devices.plex.PlexDiscovery.FoundPlex>>(emptyList())
        val jellyfinList = java.util.concurrent.atomic.AtomicReference<List<com.nic.lgpower.devices.jellyfin.JellyfinDiscovery.FoundJellyfin>>(emptyList())
        val pcList = java.util.concurrent.atomic.AtomicReference<List<WifiPcProto.DiscoveredPc>>(emptyList())
        val lightsList = java.util.concurrent.atomic.AtomicReference<List<SmartDiscoveredDevice>>(emptyList())
        val latch = java.util.concurrent.CountDownLatch(12)
        AppExecutors.io { tvList.set(WebOsDiscovery.discoverDetailed(this)); latch.countDown() }
        AppExecutors.io { samsungList.set(SamsungDiscovery.discover(this)); latch.countDown() }
        AppExecutors.io { rokuList.set(RokuDiscovery.discover(this)); latch.countDown() }
        AppExecutors.io { shieldList.set(ShieldDiscovery.discover(this)); latch.countDown() }
        AppExecutors.io { fireTvList.set(com.nic.lgpower.devices.firetv.FireTvDiscovery.discover(this)); latch.countDown() }
        AppExecutors.io { vizioList.set(com.nic.lgpower.devices.vizio.VizioDiscovery.discover(this)); latch.countDown() }
        AppExecutors.io { sonyList.set(com.nic.lgpower.devices.sony.SonyDiscovery.discover(this)); latch.countDown() }
        AppExecutors.io { kodiList.set(com.nic.lgpower.devices.kodi.KodiDiscovery.discover(this)); latch.countDown() }
        AppExecutors.io { plexList.set(com.nic.lgpower.devices.plex.PlexDiscovery.discover(this)); latch.countDown() }
        AppExecutors.io { jellyfinList.set(com.nic.lgpower.devices.jellyfin.JellyfinDiscovery.discover(this)); latch.countDown() }
        AppExecutors.io { pcList.set(WifiPcDiscovery.discover(this)); latch.countDown() }
        AppExecutors.io { lightsList.set(SmartDriverRegistry.discoverAll(this, timeoutMs = 2200L)); latch.countDown() }
        latch.await()
        if (discoveryGen.get() != scanGen) return@io

        val devices = ArrayList<DiscoveredDevice>()
        tvList.get().forEach { f ->
            f.udn?.let { udns[f.ip] = it }
            devices.add(DiscoveredDevice(f.ip, "LG TV", f.udn, TvStore.TYPE_WEBOS))
        }
        samsungList.get().forEach { s ->
            samsungInfos[s.ip] = s.info
            val udn = s.info.udn.ifBlank { null }
            udn?.let { udns[s.ip] = it }
            devices.add(DiscoveredDevice(s.ip, s.info.name.ifBlank { "Samsung TV" }, udn, TvStore.TYPE_SAMSUNG))
        }
        rokuList.get().forEach { r ->
            rokuInfos[r.ip] = r
            val udn = r.udn.ifBlank { null }
            udn?.let { udns[r.ip] = it }
            devices.add(DiscoveredDevice(r.ip, r.name.ifBlank { "Roku" }, udn, TvStore.TYPE_ROKU))
        }
        val shieldIps = HashSet<String>()
        shieldList.get().forEach { s ->
            shieldIps.add(s.ip)
            val type = if (s.isShield) TvStore.TYPE_SHIELD else TvStore.TYPE_ANDROID_TV
            val fallbackName = if (s.isShield) "NVIDIA Shield" else "Android TV"
            devices.add(DiscoveredDevice(s.ip, s.name ?: fallbackName, s.serviceName, type))
        }
        fireTvList.get().forEach { f ->
            // Skip IPs already identified as NVIDIA Shield / Android TV so ADB-enabled Shields aren't duplicated
            if (f.ip !in shieldIps) {
                devices.add(DiscoveredDevice(f.ip, f.name.ifBlank { "Fire TV" }, null, TvStore.TYPE_FIRE_TV))
            }
        }
        vizioList.get().forEach { v ->
            devices.add(DiscoveredDevice(v.ip, v.name.ifBlank { "Vizio TV" }, null, TvStore.TYPE_VIZIO))
        }
        sonyList.get().forEach { s ->
            devices.add(DiscoveredDevice(s.ip, s.name.ifBlank { "Sony Bravia" }, null, TvStore.TYPE_SONY))
        }
        val kodiFound = LinkedHashMap<String, com.nic.lgpower.devices.kodi.KodiDiscovery.FoundKodi>()
        kodiList.get().forEach { kodiFound[it.ip] = it }
        // Also probe any newly discovered Shield / Android TV / Fire TV / PC hosts for a running Kodi app
        val extraKodiHosts = LinkedHashSet<String>()
        shieldList.get().forEach { extraKodiHosts.add(it.ip) }
        fireTvList.get().forEach { extraKodiHosts.add(it.ip) }
        pcList.get().forEach { extraKodiHosts.add(it.ip) }
        val uncheckedKodiHosts = extraKodiHosts.filter { host ->
            kodiFound.keys.none { it == host || it.startsWith("$host:") }
        }
        if (uncheckedKodiHosts.isNotEmpty()) {
            val extraLatch = java.util.concurrent.CountDownLatch(uncheckedKodiHosts.size)
            for (host in uncheckedKodiHosts) {
                AppExecutors.io {
                    try {
                        for (port in intArrayOf(8080, 8081, 80)) {
                            val hit = com.nic.lgpower.devices.kodi.KodiDiscovery.probe(
                                this,
                                com.nic.lgpower.devices.kodi.KodiProto.formatAddress(host, port),
                            )
                            if (hit != null) {
                                synchronized(kodiFound) { kodiFound.putIfAbsent(hit.ip, hit) }
                                break
                            }
                        }
                    } finally {
                        extraLatch.countDown()
                    }
                }
            }
            extraLatch.await(1_400L, java.util.concurrent.TimeUnit.MILLISECONDS)
        }
        kodiFound.values.forEach { k ->
            devices.add(DiscoveredDevice(k.ip, k.name.ifBlank { "Kodi" }, null, TvStore.TYPE_KODI))
        }
        val plexFound = LinkedHashMap<String, com.nic.lgpower.devices.plex.PlexDiscovery.FoundPlex>()
        plexList.get().forEach { plexFound[it.address] = it }
        // Also probe discovered Shield / Fire TV / PC hosts on port 32500 for an active Plex player
        val uncheckedPlexHosts = extraKodiHosts.filter { host ->
            plexFound.keys.none { it == host || it.startsWith("$host:") }
        }
        if (uncheckedPlexHosts.isNotEmpty()) {
            val plexLatch = java.util.concurrent.CountDownLatch(uncheckedPlexHosts.size)
            for (host in uncheckedPlexHosts) {
                AppExecutors.io {
                    try {
                        com.nic.lgpower.devices.plex.PlexDiscovery.probeHost(this, host)?.let { hit ->
                            synchronized(plexFound) { plexFound.putIfAbsent(hit.address, hit) }
                        }
                    } finally {
                        plexLatch.countDown()
                    }
                }
            }
            plexLatch.await(1_200L, java.util.concurrent.TimeUnit.MILLISECONDS)
        }
        plexFound.values.forEach { p ->
            if (p.resourceId.isNotBlank()) plexResourceIds[p.address] = p.resourceId
            devices.add(
                DiscoveredDevice(
                    p.address,
                    formatMediaAppName("Plex", p.name),
                    p.resourceId.ifBlank { null },
                    TvStore.TYPE_PLEX,
                ),
            )
        }
        jellyfinList.get().forEach { j ->
            devices.add(
                DiscoveredDevice(
                    j.address,
                    formatMediaAppName("Jellyfin", j.name),
                    j.serverId.ifBlank { null },
                    TvStore.TYPE_JELLYFIN,
                ),
            )
        }
        pcList.get().forEach { p ->
            val label = p.hostname.ifBlank { "PC" }
            if (p.mac.isNotBlank()) pcMacs[p.ip] = p.mac
            devices.add(DiscoveredDevice(p.ip, label, null, TvStore.TYPE_WIFI_PC))
        }
        val foundLights = lightsList.get()
        discoveredSmartLights = foundLights
        if (foundLights.isNotEmpty()) {
            val countLabel = if (foundLights.size == 1) "1 light found" else "${foundLights.size} lights found"
            devices.add(DiscoveredDevice("lan", "Smart Lights ($countLabel)", null, TvStore.TYPE_SMART_HOME))
        }
        runOnUiThread {
            if (currentScreen == Screen.SEARCHING) showTvList(devices)
        }
    }
}

internal fun SetupActivity.showTvList(devices: List<DiscoveredDevice>) {
    showScreen(Screen.TV_LIST)
    val theme = ThemeManager.getActiveTheme(this)
    val d = resources.displayMetrics.density

    val label = findViewById<TextView>(R.id.tv_list_label)
    label.setTextColor(theme.sectionLabel)

    val container = findViewById<LinearLayout>(R.id.tv_items_container)
    val noTvs = findViewById<View>(R.id.no_tvs_layout)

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

    label.text = getString(if (devices.size == 1) R.string.setup_device_found_one else R.string.setup_devices_found_many)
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
        val already = if (dev.type == TvStore.TYPE_SMART_HOME) null else TvStore.match(prefs, dev.ip, dev.udn, dev.type)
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
                    when (dev.type) {
                        TvStore.TYPE_SMART_HOME -> openSmartLightsSetup(discoveredSmartLights)
                        TvStore.TYPE_SAMSUNG -> selectSamsung(dev.ip, dev.name)
                        TvStore.TYPE_ROKU -> selectRoku(dev.ip, dev.name)
                        TvStore.TYPE_FIRE_TV -> selectFireTv(dev.ip, dev.name)
                        TvStore.TYPE_VIZIO -> selectVizio(dev.ip, dev.name)
                        TvStore.TYPE_SONY -> selectSony(dev.ip, dev.name)
                        TvStore.TYPE_KODI -> selectKodi(dev.ip, dev.name)
                        TvStore.TYPE_PLEX -> selectPlex(dev.ip, dev.name)
                        TvStore.TYPE_JELLYFIN -> selectJellyfin(dev.ip, dev.name)
                        TvStore.TYPE_SHIELD -> selectShield(dev.ip, dev.name, TvStore.TYPE_SHIELD)
                        TvStore.TYPE_ANDROID_TV -> selectShield(dev.ip, dev.name, TvStore.TYPE_ANDROID_TV)
                        TvStore.TYPE_WIFI_PC -> selectWifiPc(dev.ip, dev.name)
                        else -> selectTv(dev.ip)
                    }
                }
            }
        }
        val typeTag = when (dev.type) {
            TvStore.TYPE_SMART_HOME -> "Yeelight LAN"
            TvStore.TYPE_SAMSUNG -> "Samsung TV"
            TvStore.TYPE_ROKU -> if (rokuInfos[dev.ip]?.isTv == true) "Roku TV" else "Roku"
            TvStore.TYPE_FIRE_TV -> "Amazon Fire TV"
            TvStore.TYPE_VIZIO -> "Vizio SmartCast TV"
            TvStore.TYPE_SONY -> "Sony Bravia TV"
            TvStore.TYPE_KODI -> "Kodi Media Center"
            TvStore.TYPE_PLEX -> "Plex Player"
            TvStore.TYPE_JELLYFIN -> "Jellyfin Server"
            TvStore.TYPE_SHIELD -> "NVIDIA Shield"
            TvStore.TYPE_ANDROID_TV -> "Android TV / Google TV"
            TvStore.TYPE_WIFI_PC -> "Wi-Fi PC"
            else -> "LG TV"
        }
        row.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            addView(TextView(this@showTvList).apply {
                text = already?.name ?: dev.name
                textSize = 16f
                setTextColor(theme.primaryText)
            })
            addView(TextView(this@showTvList).apply {
                text = when {
                    dev.type == TvStore.TYPE_SMART_HOME -> "$typeTag · Tap to add & control"
                    already == null -> "$typeTag · ${dev.ip}"
                    else -> "$typeTag · ${dev.ip} · already added"
                }
                textSize = 13f
                setTextColor(theme.secondaryText)
            })
        })
        card.addView(row)
    }

    container.removeAllViews()
    container.addView(card)
}

internal fun SetupActivity.setupManualEntry(theme: ThemeConfig, d: Float) {
    val toggle = findViewById<android.widget.Button>(R.id.btn_manual_ip)
    val card = findViewById<LinearLayout>(R.id.manual_ip_card)
    val field = findViewById<android.widget.EditText>(R.id.edit_manual_ip)
    val connect = findViewById<android.widget.Button>(R.id.btn_manual_connect)
    val btnTv = findViewById<android.widget.Button>(R.id.btn_manual_type_tv)
    val btnSamsung = findViewById<android.widget.Button>(R.id.btn_manual_type_samsung)
    val btnRoku = findViewById<android.widget.Button>(R.id.btn_manual_type_roku)
    val btnAndroidTv = findViewById<android.widget.Button>(R.id.btn_manual_type_android_tv)
    val btnFireTv = findViewById<android.widget.Button>(R.id.btn_manual_type_fire_tv)
    val btnVizio = findViewById<android.widget.Button>(R.id.btn_manual_type_vizio)
    val btnSony = findViewById<android.widget.Button>(R.id.btn_manual_type_sony)
    val btnKodi = findViewById<android.widget.Button>(R.id.btn_manual_type_kodi)
    val btnPlex = findViewById<android.widget.Button>(R.id.btn_manual_type_plex)
    val btnJellyfin = findViewById<android.widget.Button>(R.id.btn_manual_type_jellyfin)
    val btnShield = findViewById<android.widget.Button>(R.id.btn_manual_type_shield)
    val btnWifiPc = findViewById<android.widget.Button>(R.id.btn_manual_type_wifi_pc)
    val btnLights = findViewById<android.widget.Button>(R.id.btn_manual_type_lights)
    val hint = findViewById<TextView>(R.id.manual_ip_hint)

    fun refreshManualType() {
        applyButton(btnTv, theme, accent = manualType == TvStore.TYPE_WEBOS)
        applyButton(btnSamsung, theme, accent = manualType == TvStore.TYPE_SAMSUNG)
        applyButton(btnRoku, theme, accent = manualType == TvStore.TYPE_ROKU)
        applyButton(btnAndroidTv, theme, accent = manualType == TvStore.TYPE_ANDROID_TV)
        applyButton(btnFireTv, theme, accent = manualType == TvStore.TYPE_FIRE_TV)
        applyButton(btnVizio, theme, accent = manualType == TvStore.TYPE_VIZIO)
        applyButton(btnSony, theme, accent = manualType == TvStore.TYPE_SONY)
        applyButton(btnKodi, theme, accent = manualType == TvStore.TYPE_KODI)
        applyButton(btnPlex, theme, accent = manualType == TvStore.TYPE_PLEX)
        applyButton(btnJellyfin, theme, accent = manualType == TvStore.TYPE_JELLYFIN)
        applyButton(btnShield, theme, accent = manualType == TvStore.TYPE_SHIELD)
        applyButton(btnWifiPc, theme, accent = manualType == TvStore.TYPE_WIFI_PC)
        applyButton(btnLights, theme, accent = manualType == TvStore.TYPE_SMART_HOME)
        when (manualType) {
            TvStore.TYPE_KODI -> {
                field.hint = "192.168.1.x or 192.168.1.x:8080"
                field.keyListener = android.text.method.DigitsKeyListener.getInstance("0123456789.:")
            }
            TvStore.TYPE_PLEX -> {
                field.hint = "192.168.1.x or 192.168.1.x:32500"
                field.keyListener = android.text.method.DigitsKeyListener.getInstance("0123456789.:")
            }
            TvStore.TYPE_JELLYFIN -> {
                field.hint = "192.168.1.x or 192.168.1.x:8096"
                field.keyListener = android.text.method.DigitsKeyListener.getInstance("0123456789.:")
            }
            else -> {
                field.hint = "192.168.1.x"
                field.keyListener = android.text.method.DigitsKeyListener.getInstance("0123456789.")
            }
        }
        field.error = null
        hint.text = when (manualType) {
            TvStore.TYPE_SMART_HOME ->
                "Enter a Yeelight bulb's IPv4 address (port 55443). Make sure LAN Control is enabled for that bulb in the Yeelight app."
            TvStore.TYPE_SAMSUNG ->
                "Find it under Settings › General › Network › Network Status on your Samsung TV (ports 8001 / 8002)."
            TvStore.TYPE_ROKU ->
                "Find it under Settings › Network › About on your Roku TV or streaming device (port 8060, no PIN required). Make sure Control by mobile apps is Enabled."
            TvStore.TYPE_ANDROID_TV ->
                "Find it under Settings › Network & Internet on your Android TV / Google TV (Google TV Streamer, Onn, etc.). Ports 6466 / 6467 must be reachable."
            TvStore.TYPE_FIRE_TV ->
                "Enable Settings › My Fire TV › Developer Options › ADB Debugging on your Fire TV, then enter its IP (port 5555)."
            TvStore.TYPE_VIZIO ->
                "Find it under Menu › System › System Information on your Vizio SmartCast TV (port 7345). A 4-digit PIN will appear on screen."
            TvStore.TYPE_SONY ->
                "Enable Settings › Network › Home Network › IP Control › Pre-Shared Key on your Sony Bravia TV, then enter its IP (port 80)."
            TvStore.TYPE_KODI ->
                "Enable Settings › Services › Control › Allow remote control via HTTP in Kodi. Enter IP or IP:port (default port 8080)."
            TvStore.TYPE_PLEX ->
                "Open Plex on your TV, Shield, or PC with \"Advertise as player\" enabled. Enter the player's IP or IP:port (default port 32500)."
            TvStore.TYPE_JELLYFIN ->
                "Enter your local Jellyfin server's IP or IP:port (default port 8096). You'll sign in on the next step to control any open Jellyfin player."
            TvStore.TYPE_SHIELD ->
                "Find it under Settings › Network & Internet on your NVIDIA Shield. Port 6466 / 6467 must be reachable."
            TvStore.TYPE_WIFI_PC ->
                "Run TV Power PC Server on your Windows or Linux PC and check its taskbar icon for the IP (TCP 47891 / UDP 47892)."
            else ->
                "Find it under Settings › General › Network on the TV. The phone must be able to reach the TV on port 3001."
        }
    }
    refreshManualType()
    btnTv.setOnClickListener { manualType = TvStore.TYPE_WEBOS; refreshManualType() }
    btnSamsung.setOnClickListener { manualType = TvStore.TYPE_SAMSUNG; refreshManualType() }
    btnRoku.setOnClickListener { manualType = TvStore.TYPE_ROKU; refreshManualType() }
    btnAndroidTv.setOnClickListener { manualType = TvStore.TYPE_ANDROID_TV; refreshManualType() }
    btnFireTv.setOnClickListener { manualType = TvStore.TYPE_FIRE_TV; refreshManualType() }
    btnVizio.setOnClickListener { manualType = TvStore.TYPE_VIZIO; refreshManualType() }
    btnSony.setOnClickListener { manualType = TvStore.TYPE_SONY; refreshManualType() }
    btnKodi.setOnClickListener { manualType = TvStore.TYPE_KODI; refreshManualType() }
    btnPlex.setOnClickListener { manualType = TvStore.TYPE_PLEX; refreshManualType() }
    btnJellyfin.setOnClickListener { manualType = TvStore.TYPE_JELLYFIN; refreshManualType() }
    btnShield.setOnClickListener { manualType = TvStore.TYPE_SHIELD; refreshManualType() }
    btnWifiPc.setOnClickListener { manualType = TvStore.TYPE_WIFI_PC; refreshManualType() }
    btnLights.setOnClickListener { manualType = TvStore.TYPE_SMART_HOME; refreshManualType() }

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
        (getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager)
            .showSoftInput(field, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
        scrollToReveal(connect)
    }
    val go = {
        val ip = field.text.toString().trim()
        val validHost = when (manualType) {
            TvStore.TYPE_KODI -> com.nic.lgpower.devices.kodi.KodiProto.parseEndpoint(ip) != null
            TvStore.TYPE_PLEX -> com.nic.lgpower.devices.plex.PlexProto.parseEndpoint(ip) != null
            TvStore.TYPE_JELLYFIN -> com.nic.lgpower.devices.jellyfin.JellyfinProto.parseEndpoint(ip) != null
            else -> com.nic.lgpower.core.network.LanHostValidator.isPrivateLanHost(ip)
        }
        if (validHost) {
            (getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager)
                .hideSoftInputFromWindow(field.windowToken, 0)
            when (manualType) {
                TvStore.TYPE_SMART_HOME -> addManualSmartLight(ip, field)
                TvStore.TYPE_SAMSUNG -> selectSamsung(ip, null)
                TvStore.TYPE_ROKU -> selectRoku(ip, null)
                TvStore.TYPE_FIRE_TV -> selectFireTv(ip, null)
                TvStore.TYPE_VIZIO -> selectVizio(ip, null)
                TvStore.TYPE_SONY -> selectSony(ip, null)
                TvStore.TYPE_KODI -> selectKodi(ip, null)
                TvStore.TYPE_PLEX -> selectPlex(ip, null)
                TvStore.TYPE_JELLYFIN -> selectJellyfin(ip, null)
                TvStore.TYPE_ANDROID_TV -> selectShield(ip, null, TvStore.TYPE_ANDROID_TV)
                TvStore.TYPE_SHIELD -> selectShield(ip, null, TvStore.TYPE_SHIELD)
                TvStore.TYPE_WIFI_PC -> selectWifiPc(ip, null)
                else -> selectTv(ip)
            }
        } else {
            val portAllowed = manualType == TvStore.TYPE_KODI || manualType == TvStore.TYPE_PLEX || manualType == TvStore.TYPE_JELLYFIN
            field.error = if (portAllowed) "Enter a valid LAN IP or IP:port" else "Enter a valid IPv4 address"
        }
    }
    connect.setOnClickListener { go() }
    field.setOnEditorActionListener { _, _, _ -> go(); true }
}

internal fun SetupActivity.openSmartLightsSetup(found: List<SmartDiscoveredDevice>) {
    if (addCancelled) return
    val profile = SmartHomeStore.ensureLightsProfile(prefs, "Lights")
    if (found.isNotEmpty()) {
        SmartHomeStore.upsertDevices(prefs, profile.id, found.map { it.device })
        Toast.makeText(
            this,
            "Added ${found.size} ${if (found.size == 1) "light" else "lights"}",
            Toast.LENGTH_SHORT,
        ).show()
    }
    added = true
    val intent = Intent(this, MainActivity::class.java)
        .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_NEW_TASK)
    startActivity(intent)
    finish()
}

internal fun SetupActivity.addManualSmartLight(ip: String, field: android.widget.EditText) {
    if (!YeelightProto.isPrivateIpv4(ip)) {
        field.error = "Enter a local network IPv4 address"
        return
    }
    Toast.makeText(this, getString(R.string.setup_connecting_yeelight_fmt, ip), Toast.LENGTH_SHORT).show()
    AppExecutors.io {
        YeelightDriver.bindContext(this)
        val probed = YeelightDriver.probeManual(ip)
        runOnUiThread {
            if (addCancelled || isFinishing || isDestroyed) return@runOnUiThread
            if (probed != null) {
                openSmartLightsSetup(listOf(probed))
            } else {
                field.error = "No Yeelight LAN response on $ip:55443"
            }
        }
    }
}

