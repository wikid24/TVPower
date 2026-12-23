package com.nic.lgpower.ui.widgets

import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.nic.lgpower.R
import com.nic.lgpower.core.DeviceApp
import com.nic.lgpower.core.DeviceCapabilities
import com.nic.lgpower.core.TvStore
import com.nic.lgpower.devices.pc.PcShortcutStore
import com.nic.lgpower.devices.smarthome.SmartHomeStore
import com.nic.lgpower.quickaccess.QuickAccessPrefs
import com.nic.lgpower.ui.theme.ThemeConfig
import com.nic.lgpower.ui.views.UiKit
import com.nic.lgpower.ui.views.showPickerSheet

internal fun WidgetConfigActivity.openDpadSlotPicker(slotIndex: Int, theme: ThemeConfig) {
    val target = resolveEffectiveTarget()
    val caps = target?.let { DeviceCapabilities.forDevice(it) }
    val inAppPadLabel = target?.let {
        QuickAccessPrefs.padModeFullLabel(this, QuickAccessPrefs.getInAppPreferredPadMode(prefs, it), caps)
    }
    val current = dpadSlots.getOrNull(slotIndex)
    val options = WidgetCommand.dpadSlotOptionsFor(target, QuickAccessPrefs.controllableDevices(prefs))
    val slotNames = listOf(
        getString(R.string.widget_slot_top_left),
        getString(R.string.widget_slot_top_center),
        getString(R.string.widget_slot_top_right),
        getString(R.string.widget_slot_middle_left),
        getString(R.string.widget_slot_center),
        getString(R.string.widget_slot_middle_right),
        getString(R.string.widget_slot_bottom_left),
        getString(R.string.widget_slot_bottom_center),
        getString(R.string.widget_slot_bottom_right),
    )
    val items = options.map { cmd ->
        val lbl = if (cmd == WidgetCommand.OPEN_PAD && inAppPadLabel != null) {
            getString(R.string.widget_pad_default_suffix_fmt, cmd.labelFor(this, caps), inAppPadLabel)
        } else {
            cmd.labelFor(this, caps)
        }
        Triple(cmd.id, lbl, cmd == current)
    }
    showPickerSheet(
        getString(R.string.widget_slot_title_fmt, slotNames.getOrElse(slotIndex) { getString(R.string.widget_slot_button_fallback) }),
        items,
    ) { id ->
        val picked = WidgetCommand.fromId(id) ?: return@showPickerSheet
        if (slotIndex in dpadSlots.indices) {
            dpadSlots[slotIndex] = picked
            dpadCustomized = true
            renderLivePreview(theme)
        }
    }
}

internal fun WidgetConfigActivity.openBarSlotEditor(
    slotIndex: Int,
    buttons: MutableList<WidgetCommand>,
    minButtons: Int,
    caps: DeviceCapabilities?,
    target: TvStore.Tv?,
    options: List<WidgetCommand>,
    onMutated: () -> Unit,
) {
    val current = buttons.getOrNull(slotIndex) ?: return
    val inAppPadLabel = target?.let {
        QuickAccessPrefs.padModeFullLabel(this, QuickAccessPrefs.getInAppPreferredPadMode(prefs, it), caps)
    }
    val items = buildList {
        if (buttons.size > minButtons) {
            add(Triple("__remove__", getString(R.string.widget_remove_button_fmt, current.shortLabelFor(this@openBarSlotEditor, caps)), false))
        }
        options.forEach { cmd ->
            // Allow keeping current slot or picking any command not already in another slot
            if (cmd == current || cmd !in buttons) {
                val lbl = if (cmd == WidgetCommand.OPEN_PAD && inAppPadLabel != null) {
                    getString(R.string.widget_pad_default_suffix_fmt, cmd.labelFor(this@openBarSlotEditor, caps), inAppPadLabel)
                } else {
                    cmd.labelFor(this@openBarSlotEditor, caps)
                }
                add(Triple(cmd.id, lbl, cmd == current))
            }
        }
    }
    showPickerSheet(getString(R.string.widget_edit_button_title), items) { id ->
        if (id == "__remove__") {
            if (slotIndex in buttons.indices && buttons.size > minButtons) {
                buttons.removeAt(slotIndex)
                onMutated()
            }
            return@showPickerSheet
        }
        val picked = WidgetCommand.fromId(id) ?: return@showPickerSheet
        if (slotIndex in buttons.indices) {
            buttons[slotIndex] = picked
            onMutated()
        }
    }
}

internal fun WidgetConfigActivity.openBarAddButtonPicker(
    buttons: MutableList<WidgetCommand>,
    caps: DeviceCapabilities?,
    target: TvStore.Tv?,
    options: List<WidgetCommand>,
    onMutated: () -> Unit,
) {
    val available = options.filter { it !in buttons }
    if (available.isEmpty()) {
        Toast.makeText(this, getString(R.string.widget_all_buttons_added), Toast.LENGTH_SHORT).show()
        return
    }
    val inAppPadLabel = target?.let {
        QuickAccessPrefs.padModeFullLabel(this, QuickAccessPrefs.getInAppPreferredPadMode(prefs, it), caps)
    }
    val items = available.map { cmd ->
        val lbl = if (cmd == WidgetCommand.OPEN_PAD && inAppPadLabel != null) {
            getString(R.string.widget_pad_default_suffix_fmt, cmd.labelFor(this, caps), inAppPadLabel)
        } else {
            cmd.labelFor(this, caps)
        }
        Triple(cmd.id, lbl, false)
    }
    showPickerSheet(getString(R.string.widget_add_button_title), items) { id ->
        val picked = WidgetCommand.fromId(id) ?: return@showPickerSheet
        if (buttons.size < WidgetCommand.MAX_MINI_BUTTONS && picked !in buttons) {
            buttons.add(picked)
            onMutated()
        }
    }
}


// ── Pickers ─────────────────────────────────────────────────────────────

internal fun WidgetConfigActivity.openDevicePicker(
    theme: ThemeConfig,
    clearAppOnChange: Boolean = false,
    allowFollowActive: Boolean = true,
    includeSmartHome: Boolean = false,
    filter: (TvStore.Tv) -> Boolean = { true },
) {
    val pool = if (includeSmartHome) TvStore.list(prefs) else QuickAccessPrefs.controllableDevices(prefs)
    val candidates = pool.filter(filter)
    val items = buildList {
        if (allowFollowActive) {
            add(Triple("", getString(R.string.settings_follow_active_device), targetDeviceId.isBlank()))
        }
        candidates.forEach { dev ->
            add(Triple(dev.id, "${dev.name} (${TvStore.deviceTypeLabel(dev.type)})", dev.id == targetDeviceId))
        }
    }
    showPickerSheet(getString(R.string.widget_select_device_title), items) { id ->
        val changed = targetDeviceId != id
        targetDeviceId = id
        if (changed) {
            if (clearAppOnChange) {
                qaAppId = ""
                qaAppTitle = ""
                qaShortcutSpec = ""
                qaShortcutLabel = ""
            }
            syncButtonsForTargetChange()
        }
        renderAll(theme)
    }
}

internal fun WidgetConfigActivity.openCommandPicker(
    theme: ThemeConfig,
    allowed: List<WidgetCommand>,
    targetCaps: DeviceCapabilities?,
) {
    val effectiveTarget = QuickAccessPrefs.resolveControllableDevice(prefs, targetDeviceId)
    val inAppPad = effectiveTarget?.let {
        QuickAccessPrefs.padModeFullLabel(this, QuickAccessPrefs.getInAppPreferredPadMode(prefs, it), targetCaps)
    }
    val items = allowed.map { cmd ->
        val label = if (cmd == WidgetCommand.OPEN_PAD && inAppPad != null) {
            getString(R.string.widget_pad_default_suffix_fmt, cmd.labelFor(this, targetCaps), inAppPad)
        } else {
            cmd.labelFor(this, targetCaps)
        }
        Triple(cmd.id, label, cmd == qaCommand)
    }
    showPickerSheet(getString(R.string.widget_select_command_title), items) { id ->
        WidgetCommand.fromId(id)?.let { qaCommand = it }
        renderAll(theme)
    }
}

internal fun WidgetConfigActivity.openPcShortcutPicker(
    theme: ThemeConfig,
    shortcuts: List<PcShortcutStore.Shortcut>,
) {
    if (shortcuts.isEmpty()) {
        Toast.makeText(this, getString(R.string.widget_no_pc_shortcuts), Toast.LENGTH_SHORT).show()
        return
    }
    val items = shortcuts.map { s ->
        Triple("${s.spec}||${s.label}", "${s.label} (${s.spec})", s.spec == qaShortcutSpec && s.label == qaShortcutLabel)
    }
    showPickerSheet(getString(R.string.widget_select_pc_shortcut_title), items) { combined ->
        val parts = combined.split("||", limit = 2)
        qaShortcutSpec = parts.getOrElse(0) { "" }
        qaShortcutLabel = parts.getOrElse(1) { qaShortcutSpec }
        renderAll(theme)
    }
}

internal fun WidgetConfigActivity.loadShortcutsForTarget(): List<DeviceApp> =
    QuickAccessPrefs.loadSavedAppShortcuts(
        this,
        prefs,
        QuickAccessPrefs.resolveControllableDevice(prefs, targetDeviceId),
    )

internal fun WidgetConfigActivity.openAppPicker(theme: ThemeConfig, apps: List<DeviceApp>) {
    if (apps.isEmpty()) {
        Toast.makeText(this, getString(R.string.widget_open_app_shortcuts_first), Toast.LENGTH_LONG).show()
        return
    }
    val items = apps.map { app -> Triple(app.id, app.title, app.id == qaAppId) }
    showPickerSheet(getString(R.string.widget_select_app_title), items) { id ->
        val chosen = apps.firstOrNull { it.id == id } ?: return@showPickerSheet
        qaAppId = chosen.id
        qaAppTitle = chosen.title
        renderAll(theme)
    }
}

internal fun WidgetConfigActivity.lightsTargetLabel(): String {
    val profiles = TvStore.list(prefs).filter { TvStore.isSmartHome(it) }
    val profile = profiles.firstOrNull { it.id == qaLightsProfileId } ?: profiles.firstOrNull()
        ?: return getString(R.string.widget_no_smart_lights)
    if (qaLightsGroupId.isBlank()) return getString(R.string.widget_all_lights_fmt, profile.name)
    val grp = SmartHomeStore.loadGroups(prefs, profile.id).firstOrNull { it.id == qaLightsGroupId }
    return if (grp != null) "${grp.name} (${profile.name})" else getString(R.string.widget_all_lights_fmt, profile.name)
}

internal fun WidgetConfigActivity.openLightsTargetPicker(theme: ThemeConfig) {
    val profiles = TvStore.list(prefs).filter { TvStore.isSmartHome(it) }
    if (profiles.isEmpty()) return
    val items = buildList {
        for (p in profiles) {
            add(Triple("${p.id}|", getString(R.string.widget_all_lights_fmt, p.name), p.id == qaLightsProfileId && qaLightsGroupId.isBlank()))
            SmartHomeStore.loadGroups(prefs, p.id).forEach { g ->
                add(Triple("${p.id}|${g.id}", "${g.name} (${p.name})", p.id == qaLightsProfileId && g.id == qaLightsGroupId))
            }
        }
    }
    showPickerSheet(getString(R.string.widget_select_lights_group_title), items) { key ->
        val parts = key.split('|', limit = 2)
        val newProfileId = parts.getOrElse(0) { "" }
        if (newProfileId != qaLightsProfileId) {
            qaLightsSceneId = ""
            qaLightsSceneName = ""
        }
        qaLightsProfileId = newProfileId
        qaLightsGroupId = parts.getOrElse(1) { "" }
        renderAll(theme)
    }
}

internal fun WidgetConfigActivity.openLightsActionPicker(theme: ThemeConfig) {
    val scenes = if (qaLightsProfileId.isNotBlank()) SmartHomeStore.loadScenes(prefs, qaLightsProfileId) else emptyList()
    val items = buildList {
        LightsPowerMode.entries.forEach { m ->
            add(Triple("pwr:${m.id}", getString(m.labelRes), qaLightsSceneId.isBlank() && qaLightsMode == m))
        }
        scenes.forEach { s ->
            add(Triple("scn:${s.id}|${s.name}", getString(R.string.widget_preset_fmt, s.name), qaLightsSceneId == s.id))
        }
    }
    showPickerSheet(getString(R.string.widget_select_lights_action_title), items) { key ->
        if (key.startsWith("scn:")) {
            val rest = key.removePrefix("scn:").split('|', limit = 2)
            qaLightsSceneId = rest.getOrElse(0) { "" }
            qaLightsSceneName = rest.getOrElse(1) { getString(R.string.widget_preset_label) }
        } else {
            qaLightsSceneId = ""
            qaLightsSceneName = ""
            qaLightsMode = LightsPowerMode.fromId(key.removePrefix("pwr:"))
        }
        renderAll(theme)
    }
}

internal fun WidgetConfigActivity.currentQuickAction(): WidgetAction = when (qaCategory) {
    WidgetConfigActivity.ActionCategory.COMMAND -> WidgetAction.DeviceCmd(qaCommand)
    WidgetConfigActivity.ActionCategory.SHORTCUT -> WidgetAction.PcKeyShortcut(qaShortcutSpec, qaShortcutLabel)
    WidgetConfigActivity.ActionCategory.APP -> WidgetAction.LaunchApp(qaAppId, qaAppTitle)
    WidgetConfigActivity.ActionCategory.LIGHTS -> if (qaLightsSceneId.isNotBlank()) {
        WidgetAction.LightsScene(qaLightsProfileId, qaLightsGroupId, qaLightsSceneId, qaLightsSceneName)
    } else {
        WidgetAction.LightsPower(qaLightsProfileId, qaLightsGroupId, qaLightsMode)
    }
    WidgetConfigActivity.ActionCategory.OPEN -> WidgetAction.OpenRemote
}


// ── Shared Styling Helpers ──────────────────────────────────────────────

internal fun WidgetConfigActivity.sectionHeader(text: String, theme: ThemeConfig, topMarginDp: Int = 6): TextView {
    val d = resources.displayMetrics.density
    return TextView(this).apply {
        this.text = text
        isAllCaps = true
        textSize = 11.5f
        letterSpacing = 0.06f
        setTextColor(theme.secondaryText)
        setPadding((4 * d).toInt(), (topMarginDp * d).toInt(), (4 * d).toInt(), (8 * d).toInt())
    }
}

internal fun WidgetConfigActivity.makeCard(theme: ThemeConfig): LinearLayout {
    val d = resources.displayMetrics.density
    return LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = UiKit.roundedBg(theme.surfaceBg, 16f * d)
    }
}

internal fun WidgetConfigActivity.divider(theme: ThemeConfig): View {
    val d = resources.displayMetrics.density
    return View(this).apply {
        setBackgroundColor(theme.divider)
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 1).apply {
            marginStart = (16 * d).toInt()
        }
    }
}

internal fun WidgetConfigActivity.pickerRow(title: String, value: String, theme: ThemeConfig, onClick: () -> Unit): LinearLayout {
    val d = resources.displayMetrics.density
    val row = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding((16 * d).toInt(), (12 * d).toInt(), (14 * d).toInt(), (12 * d).toInt())
        isClickable = true
        isFocusable = true
        setOnClickListener { onClick() }
    }
    val col = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
    }
    col.addView(TextView(this).apply {
        text = title
        textSize = 15f
        setTextColor(theme.primaryText)
    })
    col.addView(TextView(this).apply {
        text = value
        textSize = 12.5f
        setTextColor(theme.secondaryText)
        setPadding(0, (2 * d).toInt(), 0, 0)
    })
    row.addView(col)
    row.addView(TextView(this).apply {
        text = "›"
        textSize = 20f
        setTextColor(theme.secondaryText)
    })
    return row
}

internal fun WidgetConfigActivity.infoRow(title: String, value: String, theme: ThemeConfig): LinearLayout {
    val d = resources.displayMetrics.density
    return LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding((16 * d).toInt(), (11 * d).toInt(), (16 * d).toInt(), (11 * d).toInt())
        addView(TextView(this@infoRow).apply {
            text = title
            textSize = 14f
            setTextColor(theme.primaryText)
        })
        addView(TextView(this@infoRow).apply {
            text = value
            textSize = 12.5f
            setTextColor(theme.secondaryText)
            setPadding(0, (2 * d).toInt(), 0, 0)
        })
    }
}
