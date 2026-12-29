package com.nic.lgpower.ui.settings

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import android.app.AlertDialog
import androidx.activity.ComponentActivity
import com.nic.lgpower.ui.views.UiKit
import com.nic.lgpower.R
import com.nic.lgpower.core.AppPrefs
import com.nic.lgpower.core.TvStore
import com.nic.lgpower.core.network.macList
import com.nic.lgpower.devices.pc.BluetoothHidClient
import com.nic.lgpower.quickaccess.QuickAccessPrefs
import com.nic.lgpower.ui.pc.showWifiPcPairDialog
import com.nic.lgpower.ui.setup.SetupActivity
import com.nic.lgpower.ui.theme.ColorUtil
import com.nic.lgpower.ui.theme.SystemBars
import com.nic.lgpower.ui.theme.ThemeManager
import com.nic.lgpower.ui.views.isAlive
import com.nic.lgpower.ui.views.showWarningSheet
import com.nic.lgpower.ui.widgets.WidgetRenderer

/** One saved device: device type, name, address, MAC, and the switch / remove actions. */
class DeviceDetailActivity : ComponentActivity() {

    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(com.nic.lgpower.core.AppLocaleManager.wrapContext(newBase))
    }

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
        val isAppleTv = TvStore.isAppleTv(tv)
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
        val typeLabel = TvStore.deviceTypeLabel(tv.type)
        findViewById<TextView>(R.id.tv_detail_title).text = tv.name
        findViewById<TextView>(R.id.tv_detail_type_subtitle).text = typeLabel
        findViewById<TextView>(R.id.tv_detail_type_value).text = typeLabel
        findViewById<EditText>(R.id.edit_name).setText(tv.name)
        findViewById<EditText>(R.id.edit_tv_ip).setText(tv.ip)
        findViewById<EditText>(R.id.edit_tv_mac).setText(tv.mac)
        findViewById<View>(R.id.btn_detail_back).setOnClickListener {
            it.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY)
            finish()
        }
        val pillSwitch = findViewById<android.widget.Switch>(R.id.switch_show_in_pills)
        pillSwitch.isChecked = !tv.hiddenFromPills
        makeRowToggle(pillSwitch)
        pillSwitch.setOnCheckedChangeListener { _, isChecked ->
            TvStore.setHiddenFromPills(prefs, tvId, !isChecked)
        }
        when {
            isSmartHome -> {
                findViewById<View>(R.id.row_tv_ip).visibility = View.GONE
                findViewById<View>(R.id.row_tv_mac).visibility = View.GONE
                findViewById<View>(R.id.divider_tv_mac).visibility = View.GONE
                findViewById<TextView>(R.id.tv_mac_hint).text = getString(R.string.detail_hint_smart_home)
                findViewById<Button>(R.id.btn_use_tv).text = getString(R.string.detail_open_lights)
                findViewById<Button>(R.id.btn_remove_tv).text = getString(R.string.detail_remove_lights)
            }
            isBtPc -> {
                findViewById<TextView>(R.id.label_tv_ip).text = getString(R.string.detail_bt_address)
                findViewById<EditText>(R.id.edit_tv_ip).isEnabled = false
                findViewById<View>(R.id.row_tv_mac).visibility = View.GONE
                findViewById<View>(R.id.divider_tv_mac).visibility = View.GONE
                findViewById<TextView>(R.id.tv_mac_hint).text = getString(R.string.detail_hint_bt_pc)
            }
            isWifiPc -> {
                findViewById<TextView>(R.id.label_tv_ip).text = getString(R.string.detail_pc_ip_address)
                findViewById<TextView>(R.id.tv_mac_hint).text = getString(R.string.detail_hint_wifi_pc)
            }
            isShield -> {
                findViewById<TextView>(R.id.tv_mac_hint).text = getString(R.string.detail_hint_shield)
            }
            isAndroidTv -> {
                findViewById<TextView>(R.id.tv_mac_hint).text = getString(R.string.detail_hint_android_tv)
            }
            isSamsung -> {
                findViewById<TextView>(R.id.tv_mac_hint).text = getString(R.string.detail_hint_samsung)
            }
            isRoku -> {
                findViewById<TextView>(R.id.tv_mac_hint).text = getString(R.string.detail_hint_roku)
            }
            isFireTv -> {
                findViewById<View>(R.id.row_tv_mac).visibility = View.GONE
                findViewById<View>(R.id.divider_tv_mac).visibility = View.GONE
                findViewById<TextView>(R.id.tv_mac_hint).text = getString(R.string.detail_hint_fire_tv)
            }
            isAppleTv -> {
                findViewById<TextView>(R.id.label_tv_ip).text = getString(R.string.detail_apple_tv_address)
                findViewById<EditText>(R.id.edit_tv_ip).hint = getString(R.string.detail_ip_hint_port_fmt, 49152)
                findViewById<View>(R.id.row_tv_mac).visibility = View.GONE
                findViewById<View>(R.id.divider_tv_mac).visibility = View.GONE
                findViewById<TextView>(R.id.tv_mac_hint).text = getString(R.string.detail_hint_apple_tv)
            }
            isVizio -> {
                findViewById<TextView>(R.id.tv_mac_hint).text = getString(R.string.detail_hint_vizio)
            }
            isSony -> {
                findViewById<TextView>(R.id.tv_mac_hint).text = getString(R.string.detail_hint_sony)
            }
            isKodi -> {
                findViewById<TextView>(R.id.label_tv_ip).text = getString(R.string.detail_kodi_address)
                findViewById<EditText>(R.id.edit_tv_ip).hint = getString(R.string.detail_ip_hint_port_fmt, 8080)
                findViewById<View>(R.id.row_tv_mac).visibility = View.GONE
                findViewById<View>(R.id.divider_tv_mac).visibility = View.GONE
                findViewById<TextView>(R.id.tv_mac_hint).text = getString(R.string.detail_hint_kodi)
            }
            isPlex -> {
                findViewById<TextView>(R.id.label_tv_ip).text = getString(R.string.detail_plex_address)
                findViewById<EditText>(R.id.edit_tv_ip).hint = getString(R.string.detail_ip_hint_port_fmt, 32500)
                findViewById<View>(R.id.row_tv_mac).visibility = View.GONE
                findViewById<View>(R.id.divider_tv_mac).visibility = View.GONE
                findViewById<TextView>(R.id.tv_mac_hint).text = getString(R.string.detail_hint_plex)
            }
            isJellyfin -> {
                findViewById<TextView>(R.id.label_tv_ip).text = getString(R.string.detail_jellyfin_address)
                findViewById<EditText>(R.id.edit_tv_ip).hint = getString(R.string.detail_ip_hint_port_fmt, 8096)
                findViewById<View>(R.id.row_tv_mac).visibility = View.GONE
                findViewById<View>(R.id.divider_tv_mac).visibility = View.GONE
                findViewById<TextView>(R.id.tv_mac_hint).text = getString(R.string.detail_hint_jellyfin)
            }
        }
        syncCardDividers(findViewById(R.id.card_device_info))
        findViewById<Button>(R.id.btn_use_tv).visibility = if (isActive) View.GONE else View.VISIBLE
        findViewById<Button>(R.id.btn_repair_bt).apply {
            when {
                isBtPc || isShield || isAndroidTv || isVizio || isAppleTv -> {
                    val (extraKey, btnLabel) = when {
                        isBtPc -> SetupActivity.EXTRA_REPAIR_BT_ID to getString(R.string.detail_repair)
                        isShield || isAndroidTv -> SetupActivity.EXTRA_REPAIR_SHIELD_ID to getString(R.string.detail_repair_device)
                        isAppleTv -> SetupActivity.EXTRA_REPAIR_APPLE_TV_ID to getString(R.string.detail_repair_device)
                        else -> SetupActivity.EXTRA_REPAIR_VIZIO_ID to getString(R.string.detail_repair_device)
                    }
                    visibility = View.VISIBLE
                    text = btnLabel
                    setOnClickListener {
                        savedOnExit = true
                        save(isBtPc = isBtPc, isSmartHome = isSmartHome)
                        startActivity(
                            android.content.Intent(this@DeviceDetailActivity, SetupActivity::class.java)
                                .putExtra(extraKey, tvId)
                        )
                        finish()
                    }
                }
                isWifiPc -> {
                    visibility = View.VISIBLE
                    text = getString(R.string.detail_repair_device)
                    setOnClickListener {
                        save(isBtPc = false, isSmartHome = false)
                        val latest = TvStore.list(prefs).firstOrNull { it.id == tvId } ?: return@setOnClickListener
                        showWifiPcPairDialog(
                            prefs = prefs,
                            deviceId = tvId,
                            ip = latest.ip,
                            name = latest.name,
                        )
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
                isPlex -> {
                    visibility = View.VISIBLE
                    text = getString(R.string.detail_update_plex_server)
                    setOnClickListener {
                        save(isBtPc = false, isSmartHome = false)
                        showEditPlexServerDialog()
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
            savedOnExit = true
            save(isBtPc, isSmartHome)
            TvStore.switchTo(prefs, tvId)
            syncQuickAccessAndWidgets()
            finish()
        }
        findViewById<Button>(R.id.btn_remove_tv).setOnClickListener {
            showWarningSheet(
                chipText = getString(if (isSmartHome) R.string.device_remove_lights_chip else R.string.device_remove_chip),
                title = getString(R.string.dialog_remove_device_title_fmt, tv.name),
                body = getString(when {
                    isSmartHome -> R.string.detail_remove_msg_lights
                    isBtPc -> R.string.detail_remove_msg_bt_pc
                    isRoku || isFireTv || isSony || isKodi || isPlex || isJellyfin -> R.string.detail_remove_msg_device
                    else -> R.string.detail_remove_msg_paired
                }),
                buttonText = getString(R.string.common_remove),
                cancelClosesScreen = false,
                onAccept = {
                    removed = true
                    if (isBtPc) {
                        BluetoothHidClient.getInstance(this).stopAndUnregister(tv.ip)
                    } else if (isWifiPc) {
                        val wifi = com.nic.lgpower.devices.pc.WifiPcClient.getInstance(this)
                        if (wifi.isConnectedTo(tv.ip)) wifi.disconnect()
                    } else if (isAppleTv) {
                        com.nic.lgpower.devices.appletv.AppleTvSessionManager.disconnectShared()
                    }
                    TvStore.remove(prefs, tvId)
                    syncQuickAccessAndWidgets()
                    finish()
                }
            )
        }
    }

    private var savedOnExit = false

    override fun onPause() {
        super.onPause()
        if (!removed && !savedOnExit) {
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
            TvStore.isAppleTv(current) -> {
                val (h, p) = com.nic.lgpower.devices.appletv.AppleTvCredentialsStore.parseHostPort(enteredIp)
                com.nic.lgpower.core.network.LanHostValidator.isPrivateLanHost(h) && (p == 0 || p in 1..65535)
            }
            else -> com.nic.lgpower.core.network.LanHostValidator.isPrivateLanHost(enteredIp)
        }
        val safeIp = when {
            isSmartHome -> "lan"
            isBtPc -> enteredIp.ifBlank { current.ip }
            ipValid -> enteredIp
            else -> {
                if (enteredIp != current.ip) {
                    val msg = if (TvStore.isKodi(current) || TvStore.isPlex(current) || TvStore.isJellyfin(current) || TvStore.isAppleTv(current)) {
                        getString(R.string.detail_invalid_ip_port_kept)
                    } else {
                        getString(R.string.detail_invalid_ip_kept)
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
        val userField = styledField(getString(R.string.detail_kodi_user_hint), existingUser, android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS)
        val passField = styledField(getString(R.string.detail_kodi_pass_hint), existingPass, android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD)
        val col = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding((20 * d).toInt(), (12 * d).toInt(), (20 * d).toInt(), (4 * d).toInt())
            addView(TextView(context).apply {
                text = getString(R.string.setup_label_username); isAllCaps = true; textSize = 11f; setTextColor(theme.sectionLabel)
                setPadding(0, 0, 0, (4 * d).toInt())
            })
            addView(userField)
            addView(TextView(context).apply {
                text = getString(R.string.setup_label_password); isAllCaps = true; textSize = 11f; setTextColor(theme.sectionLabel)
                setPadding(0, (12 * d).toInt(), 0, (4 * d).toInt())
            })
            addView(passField)
        }
        val dialog = AlertDialog.Builder(this)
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
        if (isAlive()) {
            UiKit.bindDestroyAutoDismiss(dialog)
            dialog.show()
            UiKit.styleAlertDialog(dialog, theme)
        }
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
        val dialog = AlertDialog.Builder(this)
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
        if (isAlive()) {
            UiKit.bindDestroyAutoDismiss(dialog)
            dialog.show()
            UiKit.styleAlertDialog(dialog, theme)
        }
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
        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.detail_sony_psk_title)
            .setView(wrap)
            .setPositiveButton(R.string.common_save) { _, _ ->
                val psk = field.text.toString().trim()
                TvStore.updateClientKey(prefs, tvId, psk)
                android.widget.Toast.makeText(this, getString(R.string.detail_sony_psk_updated), android.widget.Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton(R.string.common_cancel, null)
            .create()
        if (isAlive()) {
            UiKit.bindDestroyAutoDismiss(dialog)
            dialog.show()
            UiKit.styleAlertDialog(dialog, theme)
        }
    }

    private fun showEditPlexServerDialog() {
        val theme = ThemeManager.getActiveTheme(this)
        val d = resources.displayMetrics.density
        val existingServer = com.nic.lgpower.devices.plex.PlexClient.getServerAddress(prefs, tvId)
        val existingToken = com.nic.lgpower.devices.plex.PlexClient.getServerToken(prefs, tvId)
        fun styledField(hintRes: Int, initial: String): EditText = EditText(this).apply {
            hint = getString(hintRes)
            setText(initial)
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
        val col = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding((20 * d).toInt(), (12 * d).toInt(), (20 * d).toInt(), (4 * d).toInt())
        }
        val serverField = styledField(R.string.media_lib_plex_server_hint, existingServer)
        val tokenField = styledField(R.string.media_lib_plex_token_hint, existingToken)
        col.addView(serverField)
        col.addView(
            tokenField,
            android.widget.LinearLayout.LayoutParams(
                android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                android.widget.LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = (10 * d).toInt() },
        )
        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.media_lib_plex_setup_title)
            .setView(col)
            .setPositiveButton(R.string.common_save, null)
            .setNegativeButton(R.string.common_cancel, null)
            .create()
        if (isAlive()) {
            UiKit.bindDestroyAutoDismiss(dialog)
            dialog.show()
            UiKit.styleAlertDialog(dialog, theme)
            dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.setOnClickListener {
                val rawAddr = serverField.text.toString().trim()
                val rawTok = tokenField.text.toString().trim()
                if (rawAddr.isEmpty()) {
                    com.nic.lgpower.devices.plex.PlexClient.setServerAddress(prefs, tvId, null)
                    com.nic.lgpower.devices.plex.PlexClient.setServerToken(prefs, tvId, rawTok.ifEmpty { null })
                    val msgRes = if (rawTok.isEmpty()) R.string.detail_plex_server_cleared else R.string.detail_plex_server_saved
                    android.widget.Toast.makeText(this, getString(msgRes), android.widget.Toast.LENGTH_SHORT).show()
                    dialog.dismiss()
                } else {
                    val ep = com.nic.lgpower.devices.plex.PlexProto.parseServerEndpoint(rawAddr)
                    if (ep == null) {
                        serverField.error = getString(R.string.media_lib_invalid_server)
                        serverField.requestFocus()
                    } else {
                        val stored = if (':' in ep.host) "[${ep.host}]:${ep.port}" else "${ep.host}:${ep.port}"
                        com.nic.lgpower.devices.plex.PlexClient.setServerAddress(prefs, tvId, stored)
                        com.nic.lgpower.devices.plex.PlexClient.setServerToken(prefs, tvId, rawTok.ifEmpty { null })
                        android.widget.Toast.makeText(this, getString(R.string.detail_plex_server_saved), android.widget.Toast.LENGTH_SHORT).show()
                        dialog.dismiss()
                    }
                }
            }
        }
    }

    private fun applyTheme() {
        val theme = ThemeManager.getActiveTheme(this)
        ThemeManager.applyToRoot(findViewById(R.id.tv_detail_root), theme)
        SystemBars.styleWindow(this, theme)
        findViewById<android.widget.ImageButton>(R.id.btn_detail_back)?.imageTintList =
            android.content.res.ColorStateList.valueOf(theme.primaryText)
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
            setTextColor(ColorUtil.dangerText(theme.windowBg))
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
