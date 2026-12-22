package com.nic.lgpower.ui.settings

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.nic.lgpower.R
import com.nic.lgpower.core.AppPrefs
import com.nic.lgpower.core.TvStore
import com.nic.lgpower.core.network.macList
import com.nic.lgpower.devices.pc.BluetoothHidClient
import com.nic.lgpower.quickaccess.QuickAccessPrefs
import com.nic.lgpower.ui.setup.SetupActivity
import com.nic.lgpower.ui.theme.SystemBars
import com.nic.lgpower.ui.theme.ThemeManager
import com.nic.lgpower.ui.views.showWarningSheet
import com.nic.lgpower.ui.widgets.WidgetRenderer

/** One saved device: device type, name, address, MAC, and the switch / remove actions. */
class TvDetailActivity : AppCompatActivity() {

    private val prefs by lazy { AppPrefs.get(this) }
    private lateinit var tvId: String
    private var removed = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        tvId = intent.getStringExtra(EXTRA_TV_ID) ?: run { finish(); return }
        val tv = TvStore.list(prefs).firstOrNull { it.id == tvId } ?: run { finish(); return }
        setContentView(R.layout.activity_tv_detail)
        SystemBars.applyTo(
            this,
            findViewById(R.id.tv_detail_root),
            ThemeManager.getActiveTheme(this).windowBg,
            includeIme = true,
        )
        applyTheme()

        val isActive = TvStore.activeId(prefs) == tvId
        val isSamsung = TvStore.isSamsung(tv)
        val isRoku = TvStore.isRoku(tv)
        val isFireTv = TvStore.isFireTv(tv)
        val isVizio = TvStore.isVizio(tv)
        val isSony = TvStore.isSony(tv)
        val isKodi = TvStore.isKodi(tv)
        val isPlex = TvStore.isPlex(tv)
        val isJellyfin = TvStore.isJellyfin(tv)
        val isShield = TvStore.isShield(tv)
        val isAndroidTv = TvStore.isAndroidTv(tv)
        val isBtPc = TvStore.isBtPc(tv)
        val isWifiPc = TvStore.isWifiPc(tv)
        val isSmartHome = TvStore.isSmartHome(tv)
        val isPc = isBtPc || isWifiPc
        val typeLabel = TvStore.deviceTypeLabel(tv.type)
        findViewById<TextView>(R.id.tv_detail_title).text = tv.name
        findViewById<TextView>(R.id.tv_detail_type_subtitle).text = typeLabel
        findViewById<TextView>(R.id.tv_detail_type_value).text = typeLabel
        findViewById<EditText>(R.id.edit_name).setText(tv.name)
        findViewById<EditText>(R.id.edit_tv_ip).setText(tv.ip)
        findViewById<EditText>(R.id.edit_tv_mac).setText(tv.mac)
        val pillSwitch = findViewById<android.widget.Switch>(R.id.switch_show_in_pills)
        pillSwitch.isChecked = !tv.hiddenFromPills
        pillSwitch.isClickable = false
        pillSwitch.isFocusable = false
        findViewById<View>(R.id.row_show_in_pills).setOnClickListener {
            pillSwitch.toggle()
        }
        pillSwitch.setOnCheckedChangeListener { _, isChecked ->
            TvStore.setHiddenFromPills(prefs, tvId, !isChecked)
        }
        when {
            isSmartHome -> {
                findViewById<View>(R.id.row_tv_ip).visibility = View.GONE
                findViewById<View>(R.id.row_tv_mac).visibility = View.GONE
                findViewById<View>(R.id.divider_tv_mac).visibility = View.GONE
                findViewById<TextView>(R.id.tv_mac_hint).text =
                    "Controls Wi-Fi smart lights (Yeelight LAN Control and future smart home drivers) directly over your local network. Individual bulbs and groups are managed on the Lights screen."
                findViewById<Button>(R.id.btn_use_tv).text = getString(R.string.detail_open_lights)
                findViewById<Button>(R.id.btn_remove_tv).text = getString(R.string.detail_remove_lights)
            }
            isBtPc -> {
                findViewById<TextView>(R.id.label_tv_ip).text = getString(R.string.detail_bt_address)
                findViewById<EditText>(R.id.edit_tv_ip).isEnabled = false
                findViewById<View>(R.id.row_tv_mac).visibility = View.GONE
                findViewById<View>(R.id.divider_tv_mac).visibility = View.GONE
                findViewById<TextView>(R.id.tv_mac_hint).text =
                    "Connects directly over Bluetooth HID as a wireless mouse & keyboard. No companion software is needed on your PC."
                findViewById<Button>(R.id.btn_use_tv).text = getString(R.string.detail_use_pc)
                findViewById<Button>(R.id.btn_remove_tv).text = getString(R.string.detail_remove_pc)
            }
            isWifiPc -> {
                findViewById<TextView>(R.id.label_tv_ip).text = getString(R.string.detail_pc_ip_address)
                findViewById<TextView>(R.id.tv_mac_hint).text =
                    "Connects over Wi-Fi to TV Power PC Server (TCP 47891 / UDP 47892). The MAC address is used by the Wake-on-LAN shortcut to wake your PC from sleep or power-off."
                findViewById<Button>(R.id.btn_use_tv).text = getString(R.string.detail_use_pc)
                findViewById<Button>(R.id.btn_remove_tv).text = getString(R.string.detail_remove_pc)
            }
            isShield -> {
                findViewById<TextView>(R.id.tv_mac_hint).text =
                    "NVIDIA Shield connects over Wi-Fi or Ethernet on TCP port 6466. Assign a static IP in your router if the address changes. HDMI-CEC can wake the Shield when your TV turns on."
                findViewById<Button>(R.id.btn_use_tv).text = getString(R.string.detail_use_shield)
                findViewById<Button>(R.id.btn_remove_tv).text = getString(R.string.detail_remove_shield)
            }
            isAndroidTv -> {
                findViewById<TextView>(R.id.tv_mac_hint).text =
                    "Android TV / Google TV connects over Wi-Fi or Ethernet on TCP port 6466 using Android TV Remote Protocol v2 (Google TV Streamer, Sony Bravia, Walmart Onn, etc.)."
            }
            isSamsung -> {
                findViewById<TextView>(R.id.tv_mac_hint).text =
                    "Samsung Smart TV connects over Wi-Fi or Ethernet on ports 8001 / 8002. The MAC address is used for Wake-on-LAN to wake the TV from standby."
            }
            isRoku -> {
                findViewById<TextView>(R.id.tv_mac_hint).text =
                    "Roku connects directly over Wi-Fi or Ethernet on ECP port 8060 with no PIN required. On Roku TVs, enable Settings › System › Power › Fast TV Start (or add the MAC address for Wake-on-LAN)."
                findViewById<Button>(R.id.btn_use_tv).text = getString(R.string.detail_use_roku)
                findViewById<Button>(R.id.btn_remove_tv).text = getString(R.string.detail_remove_roku)
            }
            isFireTv -> {
                findViewById<View>(R.id.row_tv_mac).visibility = View.GONE
                findViewById<View>(R.id.divider_tv_mac).visibility = View.GONE
                findViewById<TextView>(R.id.tv_mac_hint).text =
                    "Controls Amazon Fire TV directly over local LAN ADB (port 5555). Keep ADB Debugging enabled under My Fire TV › Developer Options."
                findViewById<Button>(R.id.btn_use_tv).text = getString(R.string.detail_use_fire_tv)
                findViewById<Button>(R.id.btn_remove_tv).text = getString(R.string.detail_remove_fire_tv)
            }
            isVizio -> {
                findViewById<TextView>(R.id.tv_mac_hint).text =
                    "Controls your Vizio SmartCast TV over local HTTPS (port 7345) using your paired PIN token. MAC address enables Wake-on-LAN."
                findViewById<Button>(R.id.btn_use_tv).text = getString(R.string.detail_use_vizio)
                findViewById<Button>(R.id.btn_remove_tv).text = getString(R.string.detail_remove_tv)
            }
            isSony -> {
                findViewById<TextView>(R.id.tv_mac_hint).text =
                    "Controls your Sony Bravia TV over local IP Control (JSON-RPC + IRCC on port 80) with your Pre-Shared Key. MAC address enables Wake-on-LAN."
                findViewById<Button>(R.id.btn_use_tv).text = getString(R.string.detail_use_sony)
                findViewById<Button>(R.id.btn_remove_tv).text = getString(R.string.detail_remove_tv)
            }
            isKodi -> {
                findViewById<TextView>(R.id.label_tv_ip).text = getString(R.string.detail_kodi_address)
                findViewById<EditText>(R.id.edit_tv_ip).hint = "192.168.1.x or 192.168.1.x:8080"
                findViewById<View>(R.id.row_tv_mac).visibility = View.GONE
                findViewById<View>(R.id.divider_tv_mac).visibility = View.GONE
                findViewById<TextView>(R.id.tv_mac_hint).text =
                    "Controls Kodi Media Center over local JSON-RPC 2.0 HTTP (default port 8080)."
                findViewById<Button>(R.id.btn_use_tv).text = getString(R.string.detail_use_kodi)
                findViewById<Button>(R.id.btn_remove_tv).text = getString(R.string.detail_remove_kodi)
            }
            isPlex -> {
                findViewById<TextView>(R.id.label_tv_ip).text = getString(R.string.detail_plex_address)
                findViewById<EditText>(R.id.edit_tv_ip).hint = "192.168.1.x or 192.168.1.x:32500"
                findViewById<View>(R.id.row_tv_mac).visibility = View.GONE
                findViewById<View>(R.id.divider_tv_mac).visibility = View.GONE
                findViewById<TextView>(R.id.tv_mac_hint).text =
                    "Controls your Plex player over the local Plex Companion HTTP API (default port 32500). Ensure \"Advertise as player\" is enabled on the Plex app."
                findViewById<Button>(R.id.btn_use_tv).text = getString(R.string.detail_use_plex)
                findViewById<Button>(R.id.btn_remove_tv).text = getString(R.string.detail_remove_plex)
            }
            isJellyfin -> {
                findViewById<TextView>(R.id.label_tv_ip).text = getString(R.string.detail_jellyfin_address)
                findViewById<EditText>(R.id.edit_tv_ip).hint = "192.168.1.x or 192.168.1.x:8096"
                findViewById<View>(R.id.row_tv_mac).visibility = View.GONE
                findViewById<View>(R.id.divider_tv_mac).visibility = View.GONE
                findViewById<TextView>(R.id.tv_mac_hint).text =
                    "Controls active Jellyfin players via your local Jellyfin server (default port 8096). Tap Player on the remote to switch which TV/PC player is controlled."
                findViewById<Button>(R.id.btn_use_tv).text = getString(R.string.detail_use_jellyfin)
                findViewById<Button>(R.id.btn_remove_tv).text = getString(R.string.detail_remove_jellyfin)
            }
        }
        findViewById<Button>(R.id.btn_use_tv).visibility = if (isActive) View.GONE else View.VISIBLE
        findViewById<Button>(R.id.btn_repair_bt).apply {
            when {
                isBtPc || isShield || isAndroidTv || isVizio -> {
                    val (extraKey, btnLabel) = when {
                        isBtPc -> SetupActivity.EXTRA_REPAIR_BT_ID to "Pair / Re-pair with this phone"
                        isShield -> SetupActivity.EXTRA_REPAIR_SHIELD_ID to "Re-pair NVIDIA Shield"
                        isAndroidTv -> SetupActivity.EXTRA_REPAIR_SHIELD_ID to "Re-pair Android TV"
                        else -> SetupActivity.EXTRA_REPAIR_VIZIO_ID to "Re-pair Vizio PIN"
                    }
                    visibility = View.VISIBLE
                    text = btnLabel
                    setOnClickListener {
                        save(isBtPc = isBtPc, isSmartHome = isSmartHome)
                        startActivity(
                            android.content.Intent(this@TvDetailActivity, SetupActivity::class.java)
                                .putExtra(extraKey, tvId)
                        )
                        finish()
                    }
                }
                isKodi -> {
                    visibility = View.VISIBLE
                    text = getString(R.string.detail_update_kodi_login)
                    setOnClickListener {
                        save(isBtPc = false, isSmartHome = false)
                        showEditKodiCredentialsDialog()
                    }
                }
                isJellyfin -> {
                    visibility = View.VISIBLE
                    text = getString(R.string.detail_update_jellyfin_key)
                    setOnClickListener {
                        save(isBtPc = false, isSmartHome = false)
                        showEditJellyfinTokenDialog()
                    }
                }
                isSony -> {
                    visibility = View.VISIBLE
                    text = getString(R.string.detail_update_sony_psk)
                    setOnClickListener {
                        save(isBtPc = false, isSmartHome = false)
                        showEditSonyPskDialog()
                    }
                }
                else -> visibility = View.GONE
            }
        }

        findViewById<Button>(R.id.btn_use_tv).setOnClickListener {
            save(isBtPc, isSmartHome)
            TvStore.switchTo(prefs, tvId)
            syncQuickAccessAndWidgets()
            finish()
        }
        findViewById<Button>(R.id.btn_remove_tv).setOnClickListener {
            showWarningSheet(
                chipText = when {
                    isSmartHome -> getString(R.string.detail_remove_badge_lights)
                    isPc -> getString(R.string.detail_remove_badge_pc)
                    isShield -> getString(R.string.detail_remove_badge_shield)
                    isRoku -> getString(R.string.detail_remove_badge_roku)
                    isFireTv -> getString(R.string.detail_remove_badge_fire_tv)
                    isKodi -> getString(R.string.detail_remove_badge_kodi)
                    isPlex -> getString(R.string.detail_remove_badge_plex)
                    isJellyfin -> getString(R.string.detail_remove_badge_jellyfin)
                    else -> getString(R.string.detail_remove_badge_tv)
                },
                title = getString(R.string.dialog_remove_device_title_fmt, tv.name),
                body = when {
                    isSmartHome -> getString(R.string.detail_remove_msg_lights)
                    isBtPc -> getString(R.string.detail_remove_msg_bt_pc)
                    isWifiPc -> getString(R.string.detail_remove_msg_wifi_pc)
                    isShield -> getString(R.string.detail_remove_msg_shield)
                    isRoku -> getString(R.string.detail_remove_msg_roku)
                    isFireTv -> getString(R.string.detail_remove_msg_fire_tv)
                    isSony -> getString(R.string.detail_remove_msg_sony)
                    isKodi -> getString(R.string.detail_remove_msg_kodi)
                    isPlex -> getString(R.string.detail_remove_msg_plex)
                    isJellyfin -> getString(R.string.detail_remove_msg_jellyfin)
                    else -> getString(R.string.detail_remove_msg_tv)
                },
                buttonText = "Remove",
                cancelClosesScreen = false,
                onAccept = {
                    removed = true
                    if (isBtPc) {
                        BluetoothHidClient.getInstance(this).stopAndUnregister(tv.ip)
                    } else if (isWifiPc) {
                        val wifi = com.nic.lgpower.devices.pc.WifiPcClient.getInstance(this)
                        if (wifi.isConnectedTo(tv.ip)) wifi.disconnect()
                    }
                    TvStore.remove(prefs, tvId)
                    syncQuickAccessAndWidgets()
                    finish()
                }
            )
        }
    }

    override fun onPause() {
        super.onPause()
        if (!removed) {
            val current = TvStore.list(prefs).firstOrNull { it.id == tvId }
            save(TvStore.isBtPc(current), TvStore.isSmartHome(current))
            syncQuickAccessAndWidgets()
        }
    }

    private fun syncQuickAccessAndWidgets() {
        QuickAccessPrefs.notifyActiveDeviceChanged(this, prefs)
    }

    private fun save(isBtPc: Boolean = false, isSmartHome: Boolean = false) {
        val current = TvStore.list(prefs).firstOrNull { it.id == tvId } ?: return
        val enteredIp = if (isSmartHome) "lan" else findViewById<EditText>(R.id.edit_tv_ip).text.toString().trim()
        val ipValid = when {
            isSmartHome || isBtPc -> true
            enteredIp.isEmpty() -> false
            TvStore.isKodi(current) -> com.nic.lgpower.devices.kodi.KodiProto.parseEndpoint(enteredIp) != null
            TvStore.isPlex(current) -> com.nic.lgpower.devices.plex.PlexProto.parseEndpoint(enteredIp) != null
            TvStore.isJellyfin(current) -> com.nic.lgpower.devices.jellyfin.JellyfinProto.parseEndpoint(enteredIp) != null
            else -> com.nic.lgpower.core.network.LanHostValidator.isPrivateLanHost(enteredIp)
        }
        val safeIp = when {
            isSmartHome -> "lan"
            isBtPc -> enteredIp.ifBlank { current.ip }
            ipValid -> enteredIp
            else -> {
                if (enteredIp != current.ip) {
                    val msg = if (TvStore.isKodi(current) || TvStore.isPlex(current) || TvStore.isJellyfin(current)) {
                        "Invalid LAN IP or IP:port — kept previous address"
                    } else {
                        "Invalid LAN IP address — kept previous address"
                    }
                    android.widget.Toast.makeText(this, msg, android.widget.Toast.LENGTH_SHORT).show()
                }
                current.ip
            }
        }
        val rawMacInput = findViewById<EditText>(R.id.edit_tv_mac).text.toString().trim()
        val parsedMac = macList(rawMacInput).joinToString(", ")
        val safeMac = when {
            isSmartHome -> ""
            isBtPc -> safeIp
            rawMacInput.isEmpty() -> ""
            parsedMac.isNotEmpty() -> parsedMac
            else -> {
                if (rawMacInput != current.mac) {
                    android.widget.Toast.makeText(this, getString(R.string.detail_invalid_mac_kept), android.widget.Toast.LENGTH_SHORT).show()
                }
                current.mac
            }
        }
        TvStore.update(
            prefs, tvId,
            name = findViewById<EditText>(R.id.edit_name).text.toString(),
            ip = safeIp,
            mac = safeMac,
        )
    }

    private fun showEditKodiCredentialsDialog() {
        val current = TvStore.list(prefs).firstOrNull { it.id == tvId } ?: return
        val theme = ThemeManager.getActiveTheme(this)
        val d = resources.displayMetrics.density
        val existing = current.clientKey
        val existingUser = if (':' in existing) existing.substringBefore(':') else existing.ifBlank { "kodi" }
        val existingPass = if (':' in existing) existing.substringAfter(':') else ""

        fun styledField(hintText: String, value: String, inputType: Int): EditText = EditText(this).apply {
            hint = hintText
            setText(value)
            setSingleLine()
            this.inputType = inputType
            setTextColor(theme.primaryText)
            setHintTextColor(Color.argb(120, Color.red(theme.secondaryText), Color.green(theme.secondaryText), Color.blue(theme.secondaryText)))
            background = GradientDrawable().apply {
                setColor(theme.windowBg); cornerRadius = 10 * d
                setStroke((1f * d).toInt(), theme.btnGhostBorder)
            }
            setPadding((12 * d).toInt(), (10 * d).toInt(), (12 * d).toInt(), (10 * d).toInt())
        }
        val userField = styledField("Username (e.g. kodi)", existingUser, android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS)
        val passField = styledField("Password (blank if none)", existingPass, android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD)
        val col = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding((20 * d).toInt(), (12 * d).toInt(), (20 * d).toInt(), (4 * d).toInt())
            addView(TextView(context).apply {
                text = getString(R.string.setup_label_username); textSize = 11f; setTextColor(theme.sectionLabel)
                setPadding(0, 0, 0, (4 * d).toInt())
            })
            addView(userField)
            addView(TextView(context).apply {
                text = getString(R.string.setup_label_password); textSize = 11f; setTextColor(theme.sectionLabel)
                setPadding(0, (12 * d).toInt(), 0, (4 * d).toInt())
            })
            addView(passField)
        }
        val dialog = androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle(R.string.detail_kodi_login_title)
            .setView(col)
            .setPositiveButton(R.string.common_save) { _, _ ->
                val u = userField.text.toString().trim()
                val p = passField.text.toString()
                val creds = if (u.isEmpty() && p.isEmpty()) "" else "$u:$p"
                TvStore.updateClientKey(prefs, tvId, creds)
                android.widget.Toast.makeText(this, getString(R.string.detail_kodi_login_updated), android.widget.Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton(R.string.common_cancel, null)
            .create()
        dialog.window?.setBackgroundDrawable(GradientDrawable().apply { setColor(theme.surfaceBg); cornerRadius = 16 * d })
        dialog.show()
        dialog.findViewById<TextView>(androidx.appcompat.R.id.alertTitle)?.setTextColor(theme.primaryText)
        dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE)?.setTextColor(theme.btnAccentBg)
        dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_NEGATIVE)?.setTextColor(theme.secondaryText)
    }

    private fun showEditJellyfinTokenDialog() {
        val current = TvStore.list(prefs).firstOrNull { it.id == tvId } ?: return
        val existing = com.nic.lgpower.devices.jellyfin.JellyfinProto.decodeAuth(current.clientKey)
        val theme = ThemeManager.getActiveTheme(this)
        val d = resources.displayMetrics.density
        val field = EditText(this).apply {
            hint = getString(R.string.detail_jellyfin_token_hint)
            setText(existing.token)
            selectAll()
            setSingleLine()
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            setTextColor(theme.primaryText)
            setHintTextColor(Color.argb(120, Color.red(theme.secondaryText), Color.green(theme.secondaryText), Color.blue(theme.secondaryText)))
            background = GradientDrawable().apply {
                setColor(theme.windowBg); cornerRadius = 10 * d
                setStroke((1f * d).toInt(), theme.btnGhostBorder)
            }
            setPadding((12 * d).toInt(), (10 * d).toInt(), (12 * d).toInt(), (10 * d).toInt())
        }
        val wrap = android.widget.FrameLayout(this).apply {
            setPadding((20 * d).toInt(), (12 * d).toInt(), (20 * d).toInt(), (4 * d).toInt())
            addView(field)
        }
        val dialog = androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle(R.string.detail_jellyfin_token_title)
            .setView(wrap)
            .setPositiveButton(R.string.common_save) { _, _ ->
                val updated = com.nic.lgpower.devices.jellyfin.JellyfinProto.encodeAuth(
                    existing.copy(token = field.text.toString().trim()),
                )
                TvStore.updateClientKey(prefs, tvId, updated)
                com.nic.lgpower.devices.jellyfin.JellyfinClient.clearSessionCache(current.ip)
                android.widget.Toast.makeText(this, getString(R.string.detail_jellyfin_updated), android.widget.Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton(R.string.common_cancel, null)
            .create()
        dialog.window?.setBackgroundDrawable(GradientDrawable().apply { setColor(theme.surfaceBg); cornerRadius = 16 * d })
        dialog.show()
        dialog.findViewById<TextView>(androidx.appcompat.R.id.alertTitle)?.setTextColor(theme.primaryText)
        dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE)?.setTextColor(theme.btnAccentBg)
        dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_NEGATIVE)?.setTextColor(theme.secondaryText)
    }

    private fun showEditSonyPskDialog() {
        val current = TvStore.list(prefs).firstOrNull { it.id == tvId } ?: return
        val theme = ThemeManager.getActiveTheme(this)
        val d = resources.displayMetrics.density
        val field = EditText(this).apply {
            hint = getString(R.string.detail_sony_psk_hint)
            setText(current.clientKey)
            selectAll()
            setSingleLine()
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            setTextColor(theme.primaryText)
            setHintTextColor(Color.argb(120, Color.red(theme.secondaryText), Color.green(theme.secondaryText), Color.blue(theme.secondaryText)))
            background = GradientDrawable().apply {
                setColor(theme.windowBg); cornerRadius = 10 * d
                setStroke((1f * d).toInt(), theme.btnGhostBorder)
            }
            setPadding((12 * d).toInt(), (10 * d).toInt(), (12 * d).toInt(), (10 * d).toInt())
        }
        val wrap = android.widget.FrameLayout(this).apply {
            setPadding((20 * d).toInt(), (12 * d).toInt(), (20 * d).toInt(), (4 * d).toInt())
            addView(field)
        }
        val dialog = androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle(R.string.detail_sony_psk_title)
            .setView(wrap)
            .setPositiveButton(R.string.common_save) { _, _ ->
                val psk = field.text.toString().trim()
                TvStore.updateClientKey(prefs, tvId, psk)
                android.widget.Toast.makeText(this, getString(R.string.detail_sony_psk_updated), android.widget.Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton(R.string.common_cancel, null)
            .create()
        dialog.window?.setBackgroundDrawable(GradientDrawable().apply { setColor(theme.surfaceBg); cornerRadius = 16 * d })
        dialog.show()
        dialog.findViewById<TextView>(androidx.appcompat.R.id.alertTitle)?.setTextColor(theme.primaryText)
        dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE)?.setTextColor(theme.btnAccentBg)
        dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_NEGATIVE)?.setTextColor(theme.secondaryText)
    }

    private fun applyTheme() {
        val theme = ThemeManager.getActiveTheme(this)
        ThemeManager.applyToRoot(findViewById(R.id.tv_detail_root), theme)
        SystemBars.styleWindow(this, theme)
        findViewById<android.widget.Switch>(R.id.switch_show_in_pills)?.let { sw ->
            val checked = intArrayOf(android.R.attr.state_checked)
            val unchecked = intArrayOf(-android.R.attr.state_checked)
            sw.thumbTintList = android.content.res.ColorStateList(
                arrayOf(checked, unchecked),
                intArrayOf(theme.btnAccentBg, theme.secondaryText),
            )
            sw.trackTintList = android.content.res.ColorStateList(
                arrayOf(checked, unchecked),
                intArrayOf(com.nic.lgpower.ui.theme.ColorUtil.withAlpha(theme.btnAccentBg, 0x66), theme.btnGhostBorder),
            )
        }
        val dp = resources.displayMetrics.density
        fun ghost() = GradientDrawable().apply {
            cornerRadius = 10f * dp; setColor(0)
            setStroke((1f * dp).toInt(), theme.btnGhostBorder)
        }
        findViewById<Button>(R.id.btn_use_tv).apply {
            background = GradientDrawable().apply { cornerRadius = 10f * dp; setColor(theme.btnAccentBg) }
            setTextColor(theme.btnAccentText)
        }
        findViewById<Button>(R.id.btn_repair_bt).apply {
            background = ghost()
            setTextColor(theme.primaryText)
        }
        findViewById<Button>(R.id.btn_remove_tv).apply {
            background = ghost()
            setTextColor(0xFFE05555.toInt())
        }
        listOf(R.id.edit_name, R.id.edit_tv_ip, R.id.edit_tv_mac).forEach { id ->
            val et = findViewById<EditText>(id)
            et.setTextColor(theme.secondaryText)
            et.setHintTextColor(Color.argb(120, Color.red(theme.secondaryText), Color.green(theme.secondaryText), Color.blue(theme.secondaryText)))
        }
    }

    companion object {
        const val EXTRA_TV_ID = "tv_id"
    }
}
