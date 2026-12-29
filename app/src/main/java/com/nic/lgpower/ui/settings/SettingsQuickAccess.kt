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
import com.nic.lgpower.core.network.HomeNetworkDetector
import com.nic.lgpower.core.TvStore
import com.nic.lgpower.quickaccess.NotificationMiniRemote
import com.nic.lgpower.quickaccess.QuickAccessPrefs
import com.nic.lgpower.ui.theme.ColorUtil
import com.nic.lgpower.ui.theme.ThemeManager
import com.nic.lgpower.ui.views.UiKit
import com.nic.lgpower.ui.views.showPickerSheet
import com.nic.lgpower.ui.widgets.WidgetRenderer

/**
 * Optional Lock Screen Remote & Away-From-Home configuration UI extracted from [SettingsActivity].
 */
internal fun SettingsActivity.setupQuickAccessControls() {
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
            Toast.makeText(
                this,
                getString(R.string.settings_lock_screen_enabled_toast),
                Toast.LENGTH_LONG,
            ).show()
        } else {
            QuickAccessPrefs.setMiniRemoteEnabled(prefs, false)
            NotificationMiniRemote.sync(this, prefs)
        }
        refreshQuickAccessUi()
    }
    findViewById<View>(R.id.row_mini_remote_target).setOnClickListener {
        openControllableTargetPicker(
            title = getString(R.string.settings_lock_screen_device_title),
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

    val swAutoHideAway = findViewById<Switch>(R.id.switch_qa_auto_hide_away)
    swAutoHideAway.setOnCheckedChangeListener { _, checked ->
        if (QuickAccessPrefs.isAutoHideWhenAway(prefs) == checked) return@setOnCheckedChangeListener
        QuickAccessPrefs.setAutoHideWhenAway(prefs, checked)
        HomeNetworkDetector.syncNetworkMonitor(this, prefs)
        NotificationMiniRemote.sync(this, prefs)
        WidgetRenderer.refreshAllAsync(this)
    }

    val swKeepBtConnected = findViewById<Switch>(R.id.switch_bt_widget_keep_connected)
    swKeepBtConnected.setOnCheckedChangeListener { _, checked ->
        if (QuickAccessPrefs.isKeepBtWidgetConnected(prefs) == checked) return@setOnCheckedChangeListener
        QuickAccessPrefs.setKeepBtWidgetConnected(prefs, checked)
        if (!checked) {
            com.nic.lgpower.quickaccess.BluetoothWidgetService.stopIfRunning(this)
        }
    }

    makeRowToggle(swMiniEnabled)
    makeRowToggle(swMiniDpad)
    makeRowToggle(swAutoHideAway)
    makeRowToggle(swKeepBtConnected)

    refreshQuickAccessUi()
}

internal fun SettingsActivity.refreshQuickAccessUi() {
    val hasNotifPerm = NotificationMiniRemote.hasNotificationPermission(this)
    if (!hasNotifPerm && QuickAccessPrefs.isMiniRemoteEnabled(prefs)) {
        QuickAccessPrefs.setMiniRemoteEnabled(prefs, false)
    }
    val miniEnabled = QuickAccessPrefs.isMiniRemoteEnabled(prefs) && hasNotifPerm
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

    findViewById<TextView>(R.id.tv_mini_remote_target_value).text =
        QuickAccessPrefs.targetDisplayLabel(this, prefs, QuickAccessPrefs.getMiniRemoteTargetId(prefs))
    findViewById<TextView>(R.id.tv_mini_remote_buttons_value).text =
        QuickAccessPrefs.MiniAction.effectiveButtonsFor(QuickAccessPrefs.getMiniRemoteButtons(prefs), miniTarget)
            .joinToString(", ") { it.shortLabelFor(this, miniCaps) }

    val swMiniDpad = findViewById<Switch>(R.id.switch_mini_remote_dpad)
    val dpadVal = QuickAccessPrefs.isMiniRemoteShowDpad(prefs)
    if (swMiniDpad.isChecked != dpadVal) swMiniDpad.isChecked = dpadVal

    syncCardDividers(findViewById(R.id.group_mini_remote))

    val swAutoHide = findViewById<Switch>(R.id.switch_qa_auto_hide_away)
    val autoHideVal = QuickAccessPrefs.isAutoHideWhenAway(prefs)
    if (swAutoHide.isChecked != autoHideVal) swAutoHide.isChecked = autoHideVal

    val hasBtPc = TvStore.list(prefs).any { TvStore.isBtPc(it) }
    val btVis = if (hasBtPc) View.VISIBLE else View.GONE
    findViewById<View>(R.id.tv_section_bt_widgets)?.visibility = btVis
    findViewById<View>(R.id.group_bt_widgets)?.visibility = btVis
    findViewById<View>(R.id.row_bt_widget_keep_connected)?.visibility = btVis
    if (hasBtPc) {
        val swKeepBt = findViewById<Switch>(R.id.switch_bt_widget_keep_connected)
        val keepBtVal = QuickAccessPrefs.isKeepBtWidgetConnected(prefs)
        if (swKeepBt.isChecked != keepBtVal) swKeepBt.isChecked = keepBtVal
    }
    syncCardDividers(findViewById(R.id.group_quick_access_home))
}

private fun SettingsActivity.openControllableTargetPicker(
    title: String,
    currentId: String,
    onPicked: (String) -> Unit,
) {
    val controllable = QuickAccessPrefs.controllableDevices(prefs)
    val items = buildList {
        add(Triple("", getString(R.string.settings_follow_active_device), currentId.isBlank()))
        controllable.forEach { dev ->
            add(Triple(dev.id, "${dev.name} (${TvStore.deviceTypeLabel(dev.type)})", dev.id == currentId))
        }
    }
    showPickerSheet(title, items) { id -> onPicked(id) }
}

private fun SettingsActivity.openMiniRemoteButtonsSheet() {
    val theme = ThemeManager.getActiveTheme(this)
    val d = resources.displayMetrics.density
    val accent = ThemeManager.getActiveAccentColor(this) ?: theme.btnAccentBg
    val sheet = Dialog(this)
    val root = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = UiKit.sheetSurfaceBg(theme.surfaceBg, 22f * d)
        setPadding((20 * d).toInt(), (12 * d).toInt(), (20 * d).toInt(), (24 * d).toInt())
        addView(UiKit.sheetHandle(this@openMiniRemoteButtonsSheet, ColorUtil.withAlpha(theme.secondaryText, 0x55)))
        addView(TextView(this@openMiniRemoteButtonsSheet).apply {
            text = getString(R.string.settings_lock_screen_buttons_title)
            textSize = 18f
            setTypeface(null, Typeface.BOLD)
            setTextColor(theme.primaryText)
            setPadding(0, 0, 0, (10 * d).toInt())
        })
    }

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
        QuickAccessPrefs.padModeFullLabel(this, QuickAccessPrefs.getInAppPreferredPadMode(prefs, it), miniCaps)
    }

    val scrollMaxPx = (resources.displayMetrics.heightPixels * 0.58f).toInt()
    val scrollView = UiKit.maxHeightScrollView(this, scrollMaxPx)
    val listContainer = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        )
    }
    scrollView.addView(listContainer)
    root.addView(scrollView)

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
            text = action.labelFor(this@openMiniRemoteButtonsSheet, miniCaps)
            textSize = 15f
            setTextColor(theme.primaryText)
        })
        if (action == QuickAccessPrefs.MiniAction.OPEN_PAD && miniInAppPadLabel != null) {
            labelCol.addView(TextView(this).apply {
                text = getString(R.string.settings_lock_screen_pad_default_fmt, miniInAppPadLabel)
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
                            getString(R.string.settings_lock_screen_max_buttons_fmt, QuickAccessPrefs.MiniAction.MAX_BUTTONS),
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
                            getString(R.string.settings_lock_screen_min_buttons),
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
        listContainer.addView(row)
    }

    root.addView(TextView(this).apply {
        text = getString(R.string.common_save)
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
        setOnClickListener {
            val ordered = QuickAccessPrefs.MiniAction.entries.filter { it in selected }
            QuickAccessPrefs.setMiniRemoteButtons(prefs, ordered)
            QuickAccessPrefs.notifyActiveDeviceChanged(this@openMiniRemoteButtonsSheet, prefs)
            refreshQuickAccessUi()
            sheet.dismiss()
        }
    })
    UiKit.showBottomSheetDialog(sheet, root)
}
