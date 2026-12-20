package com.nic.lgpower.ui.settings

import android.Manifest
import android.app.Dialog
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.os.Build
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import com.nic.lgpower.R
import com.nic.lgpower.core.DeviceCapabilities
import com.nic.lgpower.core.HomeNetworkDetector
import com.nic.lgpower.core.TvStore
import com.nic.lgpower.devices.smarthome.SmartHomeStore
import com.nic.lgpower.quickaccess.LightsToggleTileService
import com.nic.lgpower.quickaccess.NotificationMiniRemote
import com.nic.lgpower.quickaccess.QuickAccessPrefs
import com.nic.lgpower.quickaccess.QuickSettingsTileHelper
import com.nic.lgpower.quickaccess.RemotePadTileService
import com.nic.lgpower.quickaccess.TvMuteTileService
import com.nic.lgpower.quickaccess.TvPowerTileService
import com.nic.lgpower.ui.theme.ColorUtil
import com.nic.lgpower.ui.theme.ThemeConfig
import com.nic.lgpower.ui.theme.ThemeManager
import com.nic.lgpower.ui.views.UiKit
import com.nic.lgpower.ui.views.showPickerSheet
import com.nic.lgpower.ui.widgets.WidgetRenderer

/**
 * Quick Settings Tiles & Optional Notification Mini-Remote configuration UI extracted from
 * [SettingsActivity].
 */
internal fun SettingsActivity.setupQuickAccessControls() {
    val swQsMaster = findViewById<Switch>(R.id.switch_qs_tiles_enabled)
    swQsMaster.setOnCheckedChangeListener { _, checked ->
        if (QuickAccessPrefs.isQsTilesEnabled(prefs) == checked) return@setOnCheckedChangeListener
        QuickAccessPrefs.setQsTilesEnabled(prefs, checked)
        QuickAccessPrefs.syncTileComponents(this, prefs)
        refreshQuickAccessUi()
        if (!checked) {
            Toast.makeText(
                this,
                "Notification drawer controls disabled. Remove any already-pinned controls via the drawer edit (✎) button if Android keeps them.",
                Toast.LENGTH_LONG,
            ).show()
        }
    }
    findViewById<View>(R.id.row_qs_tiles_enabled).setOnClickListener { swQsMaster.toggle() }
    findViewById<View>(R.id.row_qs_active_tiles).setOnClickListener { openQsEnabledTilesSheet() }
    findViewById<View>(R.id.row_qs_power_target).setOnClickListener {
        openControllableTargetPicker(
            title = "Power Control Device",
            currentId = QuickAccessPrefs.getQsPowerTargetId(prefs),
            filter = { DeviceCapabilities.forDevice(it).supportsPower },
        ) { id ->
            QuickAccessPrefs.setQsPowerTargetId(prefs, id)
            QuickAccessPrefs.requestTileUpdates(this, prefs)
            refreshQuickAccessUi()
        }
    }
    findViewById<View>(R.id.row_qs_mute_target).setOnClickListener {
        openControllableTargetPicker(
            title = "Mute Control Device",
            currentId = QuickAccessPrefs.getQsMuteTargetId(prefs),
        ) { id ->
            QuickAccessPrefs.setQsMuteTargetId(prefs, id)
            QuickAccessPrefs.requestTileUpdates(this, prefs)
            refreshQuickAccessUi()
        }
    }
    findViewById<View>(R.id.row_qs_pad_target).setOnClickListener {
        openControllableTargetPicker(
            title = "Remote Pad Device",
            currentId = QuickAccessPrefs.getQsPadTargetId(prefs),
        ) { id ->
            QuickAccessPrefs.setQsPadTargetId(prefs, id)
            QuickAccessPrefs.requestTileUpdates(this, prefs)
            refreshQuickAccessUi()
        }
    }
    findViewById<View>(R.id.row_qs_pad_mode).setOnClickListener {
        val padTarget = QuickAccessPrefs.resolveControllableDevice(prefs, QuickAccessPrefs.getQsPadTargetId(prefs))
        val padCaps = padTarget?.let { DeviceCapabilities.forDevice(it) }
        val inAppLabel = padTarget?.let {
            QuickAccessPrefs.padModeFullLabel(QuickAccessPrefs.getInAppPreferredPadMode(prefs, it), padCaps)
        }
        val options = QuickAccessPrefs.PadStartMode.optionsFor(padTarget, QuickAccessPrefs.controllableDevices(prefs))
        val current = QuickAccessPrefs.getQsPadMode(prefs)
        val items = options.map { mode ->
            val label = if (mode == QuickAccessPrefs.PadStartMode.AUTO && inAppLabel != null) {
                "Match in-app ($inAppLabel)"
            } else {
                mode.labelFor(padCaps)
            }
            Triple(mode.id, label, mode == current)
        }
        showPickerSheet("Remote Pad Default Mode", items) { id ->
            QuickAccessPrefs.setQsPadMode(prefs, QuickAccessPrefs.PadStartMode.fromId(id))
            QuickAccessPrefs.requestTileUpdates(this, prefs)
            refreshQuickAccessUi()
        }
    }
    findViewById<View>(R.id.row_qs_lights_target).setOnClickListener { openQsLightsTargetPicker() }
    findViewById<View>(R.id.row_qs_add_to_shade).setOnClickListener { openAddTileToShadePicker() }

    val swMiniEnabled = findViewById<Switch>(R.id.switch_mini_remote_enabled)
    swMiniEnabled.setOnCheckedChangeListener { _, checked ->
        if (QuickAccessPrefs.isMiniRemoteEnabled(prefs) == checked) return@setOnCheckedChangeListener
        if (checked) {
            if (!NotificationMiniRemote.hasNotificationPermission(this) &&
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
            ) {
                swMiniEnabled.isChecked = false
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                return@setOnCheckedChangeListener
            }
            QuickAccessPrefs.setMiniRemoteEnabled(prefs, true)
            NotificationMiniRemote.sync(this, prefs)
        } else {
            QuickAccessPrefs.setMiniRemoteEnabled(prefs, false)
            NotificationMiniRemote.cancel(this)
        }
        refreshQuickAccessUi()
    }
    findViewById<View>(R.id.row_mini_remote_target).setOnClickListener {
        openControllableTargetPicker(
            title = "Lock Screen Remote Device",
            currentId = QuickAccessPrefs.getMiniRemoteTargetId(prefs),
        ) { id ->
            QuickAccessPrefs.setMiniRemoteTargetId(prefs, id)
            NotificationMiniRemote.sync(this, prefs)
            refreshQuickAccessUi()
        }
    }
    findViewById<View>(R.id.row_mini_remote_buttons).setOnClickListener { openMiniRemoteButtonsSheet() }

    val swMiniDpad = findViewById<Switch>(R.id.switch_mini_remote_dpad)
    swMiniDpad.setOnCheckedChangeListener { _, checked ->
        if (QuickAccessPrefs.isMiniRemoteShowDpad(prefs) == checked) return@setOnCheckedChangeListener
        QuickAccessPrefs.setMiniRemoteShowDpad(prefs, checked)
        NotificationMiniRemote.sync(this, prefs)
    }

    val swLockScreen = findViewById<Switch>(R.id.switch_mini_remote_lockscreen)
    swLockScreen.setOnCheckedChangeListener { _, checked ->
        if (QuickAccessPrefs.isMiniRemoteLockScreen(prefs) == checked) return@setOnCheckedChangeListener
        QuickAccessPrefs.setMiniRemoteLockScreen(prefs, checked)
        NotificationMiniRemote.sync(this, prefs)
    }

    val swPersistent = findViewById<Switch>(R.id.switch_mini_remote_persistent)
    swPersistent.setOnCheckedChangeListener { _, checked ->
        if (QuickAccessPrefs.isMiniRemotePersistent(prefs) == checked) return@setOnCheckedChangeListener
        QuickAccessPrefs.setMiniRemotePersistent(prefs, checked)
        NotificationMiniRemote.sync(this, prefs)
    }

    val swAutoHideAway = findViewById<Switch>(R.id.switch_qa_auto_hide_away)
    swAutoHideAway.setOnCheckedChangeListener { _, checked ->
        if (QuickAccessPrefs.isAutoHideWhenAway(prefs) == checked) return@setOnCheckedChangeListener
        QuickAccessPrefs.setAutoHideWhenAway(prefs, checked)
        HomeNetworkDetector.syncNetworkMonitor(this, prefs)
        NotificationMiniRemote.sync(this, prefs)
        QuickAccessPrefs.requestTileUpdates(this, prefs)
        WidgetRenderer.refreshAll(this)
    }

    findViewById<View>(R.id.row_mini_remote_enabled).setOnClickListener { swMiniEnabled.toggle() }
    findViewById<View>(R.id.row_mini_remote_dpad).setOnClickListener { swMiniDpad.toggle() }
    findViewById<View>(R.id.row_mini_remote_lockscreen).setOnClickListener { swLockScreen.toggle() }
    findViewById<View>(R.id.row_mini_remote_persistent).setOnClickListener { swPersistent.toggle() }
    findViewById<View>(R.id.row_qa_auto_hide_away).setOnClickListener { swAutoHideAway.toggle() }

    refreshQuickAccessUi()
}

internal fun SettingsActivity.refreshQuickAccessUi() {
    val qsMaster = QuickAccessPrefs.isQsTilesEnabled(prefs)
    val swQsMaster = findViewById<Switch>(R.id.switch_qs_tiles_enabled)
    if (swQsMaster.isChecked != qsMaster) swQsMaster.isChecked = qsMaster

    val powerChecked = QuickAccessPrefs.isQsPowerTileChecked(prefs)
    val muteChecked = QuickAccessPrefs.isQsMuteTileChecked(prefs)
    val padChecked = QuickAccessPrefs.isQsPadTileChecked(prefs)
    val lightsChecked = QuickAccessPrefs.isQsLightsTileChecked(prefs)
    val hasSmartHome = TvStore.list(prefs).any { TvStore.isSmartHome(it) }

    findViewById<View>(R.id.row_qs_active_tiles).visibility = if (qsMaster) View.VISIBLE else View.GONE
    findViewById<View>(R.id.row_qs_power_target).visibility = if (qsMaster && powerChecked) View.VISIBLE else View.GONE
    findViewById<View>(R.id.row_qs_mute_target).visibility = if (qsMaster && muteChecked) View.VISIBLE else View.GONE
    findViewById<View>(R.id.row_qs_pad_target).visibility = if (qsMaster && padChecked) View.VISIBLE else View.GONE
    val padTarget = QuickAccessPrefs.resolveControllableDevice(prefs, QuickAccessPrefs.getQsPadTargetId(prefs))
    val padCaps = padTarget?.let { DeviceCapabilities.forDevice(it) }
    val padModeOptions = QuickAccessPrefs.PadStartMode.optionsFor(padTarget, QuickAccessPrefs.controllableDevices(prefs))
    findViewById<View>(R.id.row_qs_pad_mode).visibility =
        if (qsMaster && padChecked && padModeOptions.size > 1) View.VISIBLE else View.GONE
    findViewById<View>(R.id.row_qs_lights_target).visibility =
        if (qsMaster && lightsChecked && hasSmartHome) View.VISIBLE else View.GONE
    findViewById<View>(R.id.row_qs_add_to_shade).visibility =
        if (qsMaster && (powerChecked || muteChecked || padChecked || lightsChecked)) View.VISIBLE else View.GONE

    findViewById<TextView>(R.id.tv_qs_active_tiles_value).text = QuickAccessPrefs.activeTilesSummary(prefs)
    findViewById<TextView>(R.id.tv_qs_power_target_value).text =
        QuickAccessPrefs.targetDisplayLabel(prefs, QuickAccessPrefs.getQsPowerTargetId(prefs))
    findViewById<TextView>(R.id.tv_qs_mute_target_value).text =
        QuickAccessPrefs.targetDisplayLabel(prefs, QuickAccessPrefs.getQsMuteTargetId(prefs))
    findViewById<TextView>(R.id.tv_qs_pad_target_value).text =
        QuickAccessPrefs.targetDisplayLabel(prefs, QuickAccessPrefs.getQsPadTargetId(prefs))
    val inAppPadLabel = padTarget?.let {
        QuickAccessPrefs.padModeFullLabel(QuickAccessPrefs.getInAppPreferredPadMode(prefs, it), padCaps)
    }
    findViewById<TextView>(R.id.tv_qs_pad_mode_value).text =
        QuickAccessPrefs.getQsPadMode(prefs).let { mode ->
            val effective = if (mode in padModeOptions) mode else QuickAccessPrefs.PadStartMode.AUTO
            if (effective == QuickAccessPrefs.PadStartMode.AUTO && inAppPadLabel != null) {
                "Match in-app ($inAppPadLabel)"
            } else {
                effective.labelFor(padCaps)
            }
        }
    findViewById<TextView>(R.id.tv_qs_lights_target_value).text =
        QuickAccessPrefs.lightsTargetDisplayLabel(prefs)
    syncCardDividers(findViewById(R.id.group_quick_tiles))

    val miniEnabled = QuickAccessPrefs.isMiniRemoteEnabled(prefs) &&
        NotificationMiniRemote.hasNotificationPermission(this)
    val swMini = findViewById<Switch>(R.id.switch_mini_remote_enabled)
    if (swMini.isChecked != miniEnabled) swMini.isChecked = miniEnabled

    val miniTarget = QuickAccessPrefs.resolveControllableDevice(prefs, QuickAccessPrefs.getMiniRemoteTargetId(prefs))
    val miniCaps = miniTarget?.let { DeviceCapabilities.forDevice(it) }
    val miniSupportsDpad = miniCaps?.supportsTvNav != false

    val miniVis = if (miniEnabled) View.VISIBLE else View.GONE
    findViewById<View>(R.id.row_mini_remote_target).visibility = miniVis
    findViewById<View>(R.id.row_mini_remote_buttons).visibility = miniVis
    findViewById<View>(R.id.row_mini_remote_dpad).visibility =
        if (miniEnabled && miniSupportsDpad) View.VISIBLE else View.GONE
    findViewById<View>(R.id.row_mini_remote_lockscreen).visibility = miniVis
    findViewById<View>(R.id.row_mini_remote_persistent).visibility = miniVis

    findViewById<TextView>(R.id.tv_mini_remote_target_value).text =
        QuickAccessPrefs.targetDisplayLabel(prefs, QuickAccessPrefs.getMiniRemoteTargetId(prefs))
    findViewById<TextView>(R.id.tv_mini_remote_buttons_value).text =
        QuickAccessPrefs.MiniAction.effectiveButtonsFor(QuickAccessPrefs.getMiniRemoteButtons(prefs), miniTarget)
            .joinToString(", ") { it.shortLabelFor(miniCaps) }

    val swMiniDpad = findViewById<Switch>(R.id.switch_mini_remote_dpad)
    val dpadVal = QuickAccessPrefs.isMiniRemoteShowDpad(prefs)
    if (swMiniDpad.isChecked != dpadVal) swMiniDpad.isChecked = dpadVal

    val swLock = findViewById<Switch>(R.id.switch_mini_remote_lockscreen)
    val lockVal = QuickAccessPrefs.isMiniRemoteLockScreen(prefs)
    if (swLock.isChecked != lockVal) swLock.isChecked = lockVal

    val swPersist = findViewById<Switch>(R.id.switch_mini_remote_persistent)
    val persistVal = QuickAccessPrefs.isMiniRemotePersistent(prefs)
    if (swPersist.isChecked != persistVal) swPersist.isChecked = persistVal

    syncCardDividers(findViewById(R.id.group_mini_remote))

    val swAutoHide = findViewById<Switch>(R.id.switch_qa_auto_hide_away)
    val autoHideVal = QuickAccessPrefs.isAutoHideWhenAway(prefs)
    if (swAutoHide.isChecked != autoHideVal) swAutoHide.isChecked = autoHideVal
}

private fun SettingsActivity.openControllableTargetPicker(
    title: String,
    currentId: String,
    filter: (TvStore.Tv) -> Boolean = { true },
    onPicked: (String) -> Unit,
) {
    val controllable = QuickAccessPrefs.controllableDevices(prefs).filter(filter)
    val items = buildList {
        add(Triple("", "Follow active device", currentId.isBlank()))
        controllable.forEach { dev ->
            add(Triple(dev.id, "${dev.name} (${TvStore.deviceTypeLabel(dev.type)})", dev.id == currentId))
        }
    }
    showPickerSheet(title, items) { id -> onPicked(id) }
}

private fun SettingsActivity.openQsLightsTargetPicker() {
    val profiles = TvStore.list(prefs).filter { TvStore.isSmartHome(it) }
    if (profiles.isEmpty()) {
        Toast.makeText(this, "Add Smart Lights first to use the Lights tile", Toast.LENGTH_SHORT).show()
        return
    }
    val curProfile = QuickAccessPrefs.getQsLightsProfileId(prefs)
    val curGroup = QuickAccessPrefs.getQsLightsGroupId(prefs)
    val effectiveProfile = profiles.firstOrNull { it.id == curProfile }?.id ?: profiles.first().id

    val items = buildList {
        for (profile in profiles) {
            val allKey = "${profile.id}|"
            add(Triple(allKey, "All lights (${profile.name})", profile.id == effectiveProfile && curGroup.isBlank()))
            val groups = SmartHomeStore.loadGroups(prefs, profile.id)
            for (g in groups) {
                val key = "${profile.id}|${g.id}"
                add(Triple(key, "${g.name} (${profile.name})", profile.id == effectiveProfile && g.id == curGroup))
            }
        }
    }
    showPickerSheet("Lights Tile Target", items) { key ->
        val parts = key.split('|', limit = 2)
        QuickAccessPrefs.setQsLightsTarget(prefs, parts.getOrElse(0) { "" }, parts.getOrElse(1) { "" })
        QuickAccessPrefs.requestTileUpdates(this, prefs)
        refreshQuickAccessUi()
    }
}

private fun SettingsActivity.openAddTileToShadePicker() {
    val items = buildList {
        if (QuickAccessPrefs.isQsPowerTileChecked(prefs)) add(Triple("power", "TV Power", false))
        if (QuickAccessPrefs.isQsMuteTileChecked(prefs)) add(Triple("mute", "TV Mute", false))
        if (QuickAccessPrefs.isQsPadTileChecked(prefs)) add(Triple("pad", "Remote Pad (D-Pad / Swipe Pad / Trackpad)", false))
        if (QuickAccessPrefs.isQsLightsTileChecked(prefs)) add(Triple("lights", "Smart Lights", false))
    }
    if (items.isEmpty()) {
        Toast.makeText(this, "Enable at least one tile first", Toast.LENGTH_SHORT).show()
        return
    }
    showPickerSheet("Add Control to Notification Drawer", items) { choice ->
        val (cls, label, icon) = when (choice) {
            "power" -> Triple(TvPowerTileService::class.java, "TV Power", R.drawable.ic_power)
            "mute" -> Triple(TvMuteTileService::class.java, "TV Mute", R.drawable.ic_android_mute)
            "pad" -> Triple(RemotePadTileService::class.java, "Remote Pad", R.drawable.ic_touchpad)
            else -> Triple(LightsToggleTileService::class.java, "Smart Lights", R.drawable.ic_lightbulb)
        }
        QuickAccessPrefs.syncTileComponents(this, prefs)
        QuickSettingsTileHelper.requestAddTile(this, cls, label, icon) { msg ->
            Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
        }
    }
}

private fun SettingsActivity.buildQuickAccessSheetContainer(title: String, theme: ThemeConfig): LinearLayout {
    val d = resources.displayMetrics.density
    return LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = UiKit.sheetSurfaceBg(theme.surfaceBg, 22f * d)
        setPadding((20 * d).toInt(), (12 * d).toInt(), (20 * d).toInt(), (24 * d).toInt())
        addView(UiKit.sheetHandle(this@buildQuickAccessSheetContainer, ColorUtil.withAlpha(theme.secondaryText, 0x55)))
        addView(TextView(this@buildQuickAccessSheetContainer).apply {
            text = title
            textSize = 18f
            setTypeface(null, Typeface.BOLD)
            setTextColor(theme.primaryText)
            setPadding(0, 0, 0, (10 * d).toInt())
        })
    }
}

private fun SettingsActivity.buildQuickAccessSaveButton(
    label: String,
    theme: ThemeConfig,
    onClick: () -> Unit,
): TextView {
    val d = resources.displayMetrics.density
    val accent = ThemeManager.getActiveAccentColor(this) ?: theme.btnAccentBg
    return TextView(this).apply {
        text = label
        textSize = 15f
        setTypeface(null, Typeface.BOLD)
        gravity = Gravity.CENTER
        setTextColor(ColorUtil.contrastText(accent))
        background = UiKit.roundedBg(accent, 14f * d)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            (48 * d).toInt(),
        ).apply {
            topMargin = (14 * d).toInt()
        }
        setOnClickListener { onClick() }
    }
}

private fun SettingsActivity.openQsEnabledTilesSheet() {
    val theme = ThemeManager.getActiveTheme(this)
    val d = resources.displayMetrics.density
    val sheet = Dialog(this)
    val root = buildQuickAccessSheetContainer("Enabled Notification Drawer Controls", theme)

    var powerOn = QuickAccessPrefs.isQsPowerTileChecked(prefs)
    var muteOn = QuickAccessPrefs.isQsMuteTileChecked(prefs)
    var padOn = QuickAccessPrefs.isQsPadTileChecked(prefs)
    var lightsOn = QuickAccessPrefs.isQsLightsTileChecked(prefs)

    fun addToggleRow(title: String, subtitle: String, initial: Boolean, onChange: (Boolean) -> Unit) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, (10 * d).toInt(), 0, (10 * d).toInt())
        }
        val textCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        textCol.addView(TextView(this).apply {
            text = title
            textSize = 15f
            setTextColor(theme.primaryText)
        })
        textCol.addView(TextView(this).apply {
            text = subtitle
            textSize = 12f
            setTextColor(theme.secondaryText)
        })
        val sw = Switch(this).apply {
            isChecked = initial
            trackTintList = ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                intArrayOf(theme.switchTrackOn, theme.switchTrackOff),
            )
            thumbTintList = ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                intArrayOf(theme.switchThumbOn, theme.switchThumbOff),
            )
            setOnCheckedChangeListener { _, checked -> onChange(checked) }
        }
        row.addView(textCol)
        row.addView(sw)
        row.setOnClickListener { sw.toggle() }
        root.addView(row)
    }

    addToggleRow("TV Power", "Toggle power on your TV or PC", powerOn) { powerOn = it }
    addToggleRow("TV Mute", "Mute or unmute audio", muteOn) { muteOn = it }
    addToggleRow("Remote Pad", "Open floating D-Pad, Swipe Pad, Touchpad, or PC Trackpad & Keyboard overlay", padOn) { padOn = it }
    addToggleRow("Smart Lights", "Toggle a light group or all lights", lightsOn) { lightsOn = it }

    root.addView(buildQuickAccessSaveButton("Save", theme) {
        QuickAccessPrefs.setQsPowerTileChecked(prefs, powerOn)
        QuickAccessPrefs.setQsMuteTileChecked(prefs, muteOn)
        QuickAccessPrefs.setQsPadTileChecked(prefs, padOn)
        QuickAccessPrefs.setQsLightsTileChecked(prefs, lightsOn)
        QuickAccessPrefs.syncTileComponents(this, prefs)
        refreshQuickAccessUi()
        sheet.dismiss()
    })
    UiKit.showBottomSheetDialog(sheet, root)
}

private fun SettingsActivity.openMiniRemoteButtonsSheet() {
    val theme = ThemeManager.getActiveTheme(this)
    val d = resources.displayMetrics.density
    val sheet = Dialog(this)
    val root = buildQuickAccessSheetContainer("Lock Screen Remote Buttons (up to 5)", theme)

    val miniTarget = QuickAccessPrefs.resolveControllableDevice(prefs, QuickAccessPrefs.getMiniRemoteTargetId(prefs))
    val miniCaps = miniTarget?.let { DeviceCapabilities.forDevice(it) }
    val allowedOptions = QuickAccessPrefs.MiniAction.pickerOptionsFor(
        miniTarget,
        QuickAccessPrefs.controllableDevices(prefs),
    )
    val selected = LinkedHashSet(
        QuickAccessPrefs.MiniAction.effectiveButtonsFor(QuickAccessPrefs.getMiniRemoteButtons(prefs), miniTarget)
            .filter { it in allowedOptions },
    )
    if (selected.isEmpty() && allowedOptions.isNotEmpty()) selected.add(allowedOptions.first())

    val trackCsl = ColorStateList(
        arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
        intArrayOf(theme.switchTrackOn, theme.switchTrackOff),
    )
    val thumbCsl = ColorStateList(
        arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
        intArrayOf(theme.switchThumbOn, theme.switchThumbOff),
    )

    val miniInAppPadLabel = miniTarget?.let {
        QuickAccessPrefs.padModeFullLabel(QuickAccessPrefs.getInAppPreferredPadMode(prefs, it), miniCaps)
    }

    allowedOptions.forEach { action ->
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, (8 * d).toInt(), 0, (8 * d).toInt())
        }
        val labelCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        labelCol.addView(TextView(this).apply {
            text = action.labelFor(miniCaps)
            textSize = 15f
            setTextColor(theme.primaryText)
        })
        if (action == QuickAccessPrefs.MiniAction.OPEN_PAD && miniInAppPadLabel != null) {
            labelCol.addView(TextView(this).apply {
                text = "Opens $miniInAppPadLabel by default (matches in-app)"
                textSize = 12f
                setTextColor(theme.secondaryText)
                setPadding(0, (2 * d).toInt(), 0, 0)
            })
        }
        val sw = Switch(this).apply {
            isChecked = action in selected
            trackTintList = trackCsl
            thumbTintList = thumbCsl
            setOnCheckedChangeListener { _, checked ->
                if (checked) {
                    if (selected.size >= QuickAccessPrefs.MiniAction.MAX_BUTTONS) {
                        isChecked = false
                        Toast.makeText(
                            this@openMiniRemoteButtonsSheet,
                            "Select up to ${QuickAccessPrefs.MiniAction.MAX_BUTTONS} buttons",
                            Toast.LENGTH_SHORT,
                        ).show()
                    } else {
                        selected.add(action)
                    }
                } else {
                    if (selected.size <= 1) {
                        isChecked = true
                        Toast.makeText(
                            this@openMiniRemoteButtonsSheet,
                            "Keep at least 1 button",
                            Toast.LENGTH_SHORT,
                        ).show()
                    } else {
                        selected.remove(action)
                    }
                }
            }
        }
        row.addView(labelCol)
        row.addView(sw)
        row.setOnClickListener { sw.toggle() }
        root.addView(row)
    }

    root.addView(buildQuickAccessSaveButton("Save", theme) {
        val ordered = QuickAccessPrefs.MiniAction.entries.filter { it in selected }
        QuickAccessPrefs.setMiniRemoteButtons(prefs, ordered)
        NotificationMiniRemote.sync(this, prefs)
        refreshQuickAccessUi()
        sheet.dismiss()
    })
    UiKit.showBottomSheetDialog(sheet, root)
}
