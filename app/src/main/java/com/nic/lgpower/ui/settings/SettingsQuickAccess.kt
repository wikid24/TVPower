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
    onPicked: (String) -> Unit,
) {
    val controllable = QuickAccessPrefs.controllableDevices(prefs)
    val items = buildList {
        add(Triple("", "Follow active device", currentId.isBlank()))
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
            text = "Lock Screen Remote Buttons (up to 5)"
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

    root.addView(TextView(this).apply {
        text = "Save"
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
            NotificationMiniRemote.sync(this@openMiniRemoteButtonsSheet, prefs)
            refreshQuickAccessUi()
            sheet.dismiss()
        }
    })
    UiKit.showBottomSheetDialog(sheet, root)
}
