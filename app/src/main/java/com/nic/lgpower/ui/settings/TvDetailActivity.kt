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
import com.nic.lgpower.devices.pc.BluetoothHidClient
import com.nic.lgpower.devices.webos.macList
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
        SystemBars.applyTo(this, findViewById(R.id.tv_detail_root), ThemeManager.getActiveTheme(this).windowBg)
        applyTheme()

        val isActive = TvStore.activeId(prefs) == tvId
        val isSamsung = TvStore.isSamsung(tv)
        val isRoku = TvStore.isRoku(tv)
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
                findViewById<Button>(R.id.btn_use_tv).text = "Open Lights"
                findViewById<Button>(R.id.btn_remove_tv).text = "Remove Lights profile"
            }
            isBtPc -> {
                findViewById<TextView>(R.id.label_tv_ip).text = "Bluetooth Address"
                findViewById<EditText>(R.id.edit_tv_ip).isEnabled = false
                findViewById<View>(R.id.row_tv_mac).visibility = View.GONE
                findViewById<View>(R.id.divider_tv_mac).visibility = View.GONE
                findViewById<TextView>(R.id.tv_mac_hint).text =
                    "Connects directly over Bluetooth HID as a wireless mouse & keyboard. No companion software is needed on your PC."
                findViewById<Button>(R.id.btn_use_tv).text = "Use this PC"
                findViewById<Button>(R.id.btn_remove_tv).text = "Remove this PC"
            }
            isWifiPc -> {
                findViewById<TextView>(R.id.label_tv_ip).text = "PC IP Address"
                findViewById<TextView>(R.id.tv_mac_hint).text =
                    "Connects over Wi-Fi to TV Power PC Server (TCP 47891 / UDP 47892). The MAC address is used by the Wake-on-LAN shortcut to wake your PC from sleep or power-off."
                findViewById<Button>(R.id.btn_use_tv).text = "Use this PC"
                findViewById<Button>(R.id.btn_remove_tv).text = "Remove this PC"
            }
            isShield -> {
                findViewById<TextView>(R.id.tv_mac_hint).text =
                    "NVIDIA Shield connects over Wi-Fi or Ethernet on TCP port 6466. Assign a static IP in your router if the address changes. HDMI-CEC can wake the Shield when your TV turns on."
                findViewById<Button>(R.id.btn_use_tv).text = "Use this Shield"
                findViewById<Button>(R.id.btn_remove_tv).text = "Remove this Shield"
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
                findViewById<Button>(R.id.btn_use_tv).text = "Use this Roku"
                findViewById<Button>(R.id.btn_remove_tv).text = "Remove this Roku"
            }
        }
        findViewById<Button>(R.id.btn_use_tv).visibility = if (isActive) View.GONE else View.VISIBLE
        findViewById<Button>(R.id.btn_repair_bt).apply {
            val repairExtra = when {
                isBtPc -> SetupActivity.EXTRA_REPAIR_BT_ID to "Pair / Re-pair with this phone"
                isShield -> SetupActivity.EXTRA_REPAIR_SHIELD_ID to "Re-pair NVIDIA Shield"
                isAndroidTv -> SetupActivity.EXTRA_REPAIR_SHIELD_ID to "Re-pair Android TV"
                else -> null
            }
            if (repairExtra != null) {
                visibility = View.VISIBLE
                text = repairExtra.second
                setOnClickListener {
                    save(isBtPc = isBtPc, isSmartHome = isSmartHome)
                    startActivity(
                        android.content.Intent(this@TvDetailActivity, SetupActivity::class.java)
                            .putExtra(repairExtra.first, tvId)
                    )
                    finish()
                }
            } else {
                visibility = View.GONE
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
                    isSmartHome -> "REMOVE LIGHTS"
                    isPc -> "REMOVE PC"
                    isShield -> "REMOVE SHIELD"
                    isRoku -> "REMOVE ROKU"
                    else -> "REMOVE TV"
                },
                title = "Remove ${tv.name}?",
                body = when {
                    isSmartHome -> "This Lights profile and its saved smart lights and groups are removed from TV Power. Your bulbs themselves are unaffected."
                    isBtPc -> "This PC and its custom shortcuts are removed from TV Power. Your phone's system Bluetooth pairing is unchanged."
                    isWifiPc -> "This Wi-Fi PC and its custom shortcuts are removed from TV Power. Pairing again will ask for a 6-digit PIN from the PC taskbar."
                    isShield -> "The pairing with this NVIDIA Shield is forgotten. Adding it again asks for a new pairing code on the screen."
                    isRoku -> "This Roku and its saved channel shortcuts are removed from TV Power. You can re-add it anytime with one tap."
                    else -> "The pairing with this TV is forgotten. Adding it again asks the TV to pair once more."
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
        val current = TvStore.list(prefs).firstOrNull { it.id == tvId }
        val enteredIp = if (isSmartHome) "lan" else findViewById<EditText>(R.id.edit_tv_ip).text.toString().trim()
        val safeIp = when {
            isSmartHome -> "lan"
            isBtPc -> enteredIp.ifBlank { current?.ip.orEmpty() }
            enteredIp.isEmpty() -> ""
            com.nic.lgpower.core.network.LanHostValidator.isPrivateLanHost(enteredIp) -> enteredIp
            else -> current?.ip.orEmpty()
        }
        val rawMacInput = findViewById<EditText>(R.id.edit_tv_mac).text.toString().trim()
        val parsedMac = macList(rawMacInput).joinToString(", ")
        val safeMac = when {
            isSmartHome -> ""
            isBtPc -> safeIp
            rawMacInput.isEmpty() -> ""
            parsedMac.isNotEmpty() -> parsedMac
            else -> current?.mac.orEmpty()
        }
        TvStore.update(
            prefs, tvId,
            name = findViewById<EditText>(R.id.edit_name).text.toString(),
            ip = safeIp,
            mac = safeMac,
        )
    }

    private fun applyTheme() {
        val theme = ThemeManager.getActiveTheme(this)
        ThemeManager.applyToRoot(findViewById(R.id.tv_detail_root), theme)
        SystemBars.styleWindow(this, theme)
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
