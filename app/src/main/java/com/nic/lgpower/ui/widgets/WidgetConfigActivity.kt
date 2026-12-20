package com.nic.lgpower.ui.widgets

import android.appwidget.AppWidgetManager
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.nic.lgpower.core.DeviceCapabilities
import com.nic.lgpower.core.TvStore
import com.nic.lgpower.devices.pc.PcShortcutStore
import com.nic.lgpower.devices.smarthome.SmartHomeStore
import com.nic.lgpower.devices.webos.WebOsClient
import com.nic.lgpower.quickaccess.QuickAccessPrefs
import com.nic.lgpower.ui.theme.ColorUtil
import com.nic.lgpower.ui.theme.SystemBars
import com.nic.lgpower.ui.theme.ThemeConfig
import com.nic.lgpower.ui.theme.ThemeManager
import com.nic.lgpower.ui.views.UiKit
import com.nic.lgpower.ui.views.showPickerSheet
import org.json.JSONArray

/**
 * Unified, theme-aware configuration and reconfiguration screen for both
 * [QuickActionWidgetProvider] and [MiniRemoteWidgetProvider].
 */
class WidgetConfigActivity : AppCompatActivity() {

    private val prefs by lazy { getSharedPreferences("webos", MODE_PRIVATE) }
    private var widgetId = AppWidgetManager.INVALID_APPWIDGET_ID
    private var kind = WidgetKind.QUICK_ACTION

    // Shared mutable state edited on screen
    private var targetDeviceId = ""
    private var customLabelInput: EditText? = null

    // Quick Action state
    private enum class ActionCategory(val label: String) {
        COMMAND("Command"),
        SHORTCUT("Keys"),
        APP("App"),
        LIGHTS("Lights"),
        OPEN("Open"),
    }

    private var qaCategory = ActionCategory.COMMAND
    private var qaCommand = WidgetCommand.POWER
    private var qaShortcutSpec = ""
    private var qaShortcutLabel = ""
    private var qaAppId = ""
    private var qaAppTitle = ""
    private var qaLightsProfileId = ""
    private var qaLightsGroupId = ""
    private var qaLightsMode = LightsPowerMode.TOGGLE
    private var qaLightsSceneId = ""
    private var qaLightsSceneName = ""

    // Mini Remote state
    private val miniSelected = LinkedHashSet<WidgetCommand>()

    private lateinit var contentContainer: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setResult(RESULT_CANCELED)

        widgetId = intent?.extras?.getInt(
            AppWidgetManager.EXTRA_APPWIDGET_ID,
            AppWidgetManager.INVALID_APPWIDGET_ID,
        ) ?: AppWidgetManager.INVALID_APPWIDGET_ID

        if (widgetId == AppWidgetManager.INVALID_APPWIDGET_ID) {
            finish()
            return
        }

        val providerClass = runCatching {
            AppWidgetManager.getInstance(this).getAppWidgetInfo(widgetId)?.provider?.className
        }.getOrNull()
        kind = when (providerClass) {
            MiniRemoteWidgetProvider::class.java.name -> WidgetKind.MINI_REMOTE
            DpadRemoteWidgetProvider::class.java.name -> WidgetKind.DPAD_REMOTE
            else -> WidgetKind.QUICK_ACTION
        }

        val existing = WidgetConfigStore.load(prefs, widgetId, kind)
        targetDeviceId = existing.targetDeviceId
        miniSelected.clear()
        miniSelected.addAll(existing.buttons)

        when (val a = existing.action) {
            is WidgetAction.DeviceCmd -> {
                qaCategory = ActionCategory.COMMAND
                qaCommand = a.command
            }
            is WidgetAction.PcKeyShortcut -> {
                qaCategory = ActionCategory.SHORTCUT
                qaShortcutSpec = a.spec
                qaShortcutLabel = a.shortcutLabel
            }
            is WidgetAction.LaunchApp -> {
                qaCategory = ActionCategory.APP
                qaAppId = a.appId
                qaAppTitle = a.appTitle
            }
            is WidgetAction.LightsPower -> {
                qaCategory = ActionCategory.LIGHTS
                qaLightsProfileId = a.profileId
                qaLightsGroupId = a.groupId
                qaLightsMode = a.mode
                qaLightsSceneId = ""
                qaLightsSceneName = ""
            }
            is WidgetAction.LightsScene -> {
                qaCategory = ActionCategory.LIGHTS
                qaLightsProfileId = a.profileId
                qaLightsGroupId = a.groupId
                qaLightsSceneId = a.sceneId
                qaLightsSceneName = a.sceneName
            }
            WidgetAction.OpenRemote -> {
                qaCategory = ActionCategory.OPEN
            }
        }

        // Default lights profile if available
        if (qaLightsProfileId.isBlank()) {
            qaLightsProfileId = TvStore.list(prefs).firstOrNull { TvStore.isSmartHome(it) }?.id.orEmpty()
        }

        buildScreen(existing.customLabel)
    }

    private fun buildScreen(initialLabel: String) {
        val theme = ThemeManager.getActiveTheme(this)
        val d = resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(theme.windowBg)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.MATCH_PARENT,
            )
        }
        SystemBars.applyTo(this, root, theme.windowBg)
        SystemBars.styleWindow(this, theme)

        // Header
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(18), dp(20), dp(10))
        }
        header.addView(TextView(this).apply {
            text = when (kind) {
                WidgetKind.MINI_REMOTE -> "Configure Remote Bar"
                WidgetKind.DPAD_REMOTE -> "Configure D-Pad Remote"
                WidgetKind.QUICK_ACTION -> "Configure Shortcut Button"
            }
            textSize = 22f
            setTypeface(null, Typeface.BOLD)
            setTextColor(theme.primaryText)
        })
        header.addView(TextView(this).apply {
            text = when (kind) {
                WidgetKind.MINI_REMOTE -> "Choose a device and up to 5 remote buttons. Long-press the widget anytime to edit."
                WidgetKind.DPAD_REMOTE -> "Choose a TV or streamer for home-screen D-Pad navigation and 1-tap Touchpad / Swipe Pad overlay access."
                WidgetKind.QUICK_ACTION -> "Pick any device command, D-Pad / Swipe Pad / Trackpad launcher, PC key shortcut, app, or Smart Lights control."
            }
            textSize = 13f
            setTextColor(theme.secondaryText)
            setPadding(0, dp(4), 0, 0)
        })
        root.addView(header)

        // Scrollable configuration body
        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f,
            )
        }
        contentContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(6), dp(16), dp(16))
        }
        scroll.addView(contentContainer)
        root.addView(scroll)

        // Bottom Save bar
        val footer = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(16), dp(10), dp(16), dp(16))
        }
        val accent = ThemeManager.getActiveAccentColor(this) ?: theme.btnAccentBg
        val cancelBtn = TextView(this).apply {
            text = "Cancel"
            textSize = 15f
            gravity = Gravity.CENTER
            setTextColor(theme.secondaryText)
            background = UiKit.roundedBg(theme.surfaceBg, 14f * d)
            layoutParams = LinearLayout.LayoutParams(0, dp(48), 1f).apply { marginEnd = dp(10) }
            setOnClickListener { finish() }
        }
        val saveBtn = TextView(this).apply {
            text = "Save Widget"
            textSize = 15f
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            setTextColor(ColorUtil.contrastText(accent))
            background = UiKit.roundedBg(accent, 14f * d)
            layoutParams = LinearLayout.LayoutParams(0, dp(48), 2f)
            setOnClickListener { saveAndFinish() }
        }
        footer.addView(cancelBtn)
        footer.addView(saveBtn)
        root.addView(footer)

        setContentView(root)
        renderForm(theme, initialLabel)
    }

    private fun renderForm(theme: ThemeConfig, preserveLabel: String? = null) {
        val d = resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        val labelText = preserveLabel ?: customLabelInput?.text?.toString().orEmpty()

        contentContainer.removeAllViews()

        if (kind == WidgetKind.DPAD_REMOTE) {
            val tvNavDevices = QuickAccessPrefs.controllableDevices(prefs)
                .filter { DeviceCapabilities.forDevice(it).supportsTvNav }
            if (targetDeviceId.isNotBlank() && tvNavDevices.none { it.id == targetDeviceId }) {
                targetDeviceId = tvNavDevices.firstOrNull()?.id.orEmpty()
            }
            val effectiveTv = tvNavDevices.firstOrNull { it.id == targetDeviceId }
                ?: TvStore.active(prefs)?.takeIf { DeviceCapabilities.forDevice(it).supportsTvNav }
                ?: tvNavDevices.firstOrNull()
            val effectiveCaps = effectiveTv?.let { DeviceCapabilities.forDevice(it) }
            val inAppPad = QuickAccessPrefs.getInAppPreferredPadMode(prefs, effectiveTv)
            val overlayPad = QuickAccessPrefs.preferredOverlayPadForDpadWidget(prefs, effectiveTv)
            val overlayDesc = if (overlayPad == inAppPad) {
                "${QuickAccessPrefs.padModeFullLabel(overlayPad, effectiveCaps)} (matches in-app default)"
            } else {
                "${QuickAccessPrefs.padModeFullLabel(overlayPad, effectiveCaps)} (in-app default: ${QuickAccessPrefs.padModeFullLabel(inAppPad, effectiveCaps)})"
            }

            contentContainer.addView(sectionHeader("TARGET TV / STREAMER", theme))
            val devCard = makeCard(theme)
            devCard.addView(pickerRow(
                title = "Device",
                value = dpadTargetLabel(tvNavDevices),
                theme = theme,
            ) { openDevicePicker(theme, filter = { DeviceCapabilities.forDevice(it).supportsTvNav }) })
            if (effectiveTv != null) {
                devCard.addView(divider(theme))
                devCard.addView(infoRow(
                    title = "Overlay Pad Button",
                    value = overlayDesc,
                    theme = theme,
                ))
            }
            contentContainer.addView(devCard)
        } else if (kind == WidgetKind.MINI_REMOTE) {
            val effectiveTarget = QuickAccessPrefs.resolveControllableDevice(prefs, targetDeviceId)
            val targetCaps = effectiveTarget?.let { DeviceCapabilities.forDevice(it) }
            val inAppPadLabel = effectiveTarget?.let {
                QuickAccessPrefs.padModeFullLabel(QuickAccessPrefs.getInAppPreferredPadMode(prefs, it), targetCaps)
            }
            val allowedCmds = WidgetCommand.miniPickerOptionsFor(
                effectiveTarget,
                QuickAccessPrefs.controllableDevices(prefs),
            )
            // Drop any previously checked buttons unsupported by the current target device
            miniSelected.retainAll(allowedCmds.toSet())
            if (miniSelected.isEmpty()) {
                miniSelected.addAll(WidgetCommand.defaultMiniButtonsFor(effectiveTarget).filter { it in allowedCmds })
                if (miniSelected.isEmpty() && allowedCmds.isNotEmpty()) miniSelected.add(allowedCmds.first())
            }

            contentContainer.addView(sectionHeader("TARGET DEVICE", theme))
            val devCard = makeCard(theme)
            devCard.addView(pickerRow(
                title = "Device",
                value = QuickAccessPrefs.targetDisplayLabel(prefs, targetDeviceId),
                theme = theme,
            ) { openDevicePicker(theme) })
            contentContainer.addView(devCard)

            contentContainer.addView(sectionHeader("BUTTONS (1–5)", theme, topMarginDp = 18))
            val btnCard = makeCard(theme)
            val trackCsl = ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                intArrayOf(theme.switchTrackOn, theme.switchTrackOff),
            )
            val thumbCsl = ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                intArrayOf(theme.switchThumbOn, theme.switchThumbOff),
            )
            allowedCmds.forEachIndexed { idx, cmd ->
                if (idx > 0) btnCard.addView(divider(theme))
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(16), dp(10), dp(12), dp(10))
                }
                val labelCol = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                }
                labelCol.addView(TextView(this).apply {
                    text = cmd.labelFor(targetCaps)
                    textSize = 15f
                    setTextColor(theme.primaryText)
                })
                if (cmd == WidgetCommand.OPEN_PAD && inAppPadLabel != null) {
                    labelCol.addView(TextView(this).apply {
                        text = "Opens $inAppPadLabel by default (matches in-app)"
                        textSize = 12f
                        setTextColor(theme.secondaryText)
                        setPadding(0, dp(2), 0, 0)
                    })
                }
                row.addView(labelCol)
                val sw = Switch(this).apply {
                    isChecked = cmd in miniSelected
                    trackTintList = trackCsl
                    thumbTintList = thumbCsl
                    setOnCheckedChangeListener { _, checked ->
                        if (checked) {
                            if (miniSelected.size >= WidgetCommand.MAX_MINI_BUTTONS) {
                                isChecked = false
                                Toast.makeText(
                                    this@WidgetConfigActivity,
                                    "Select up to ${WidgetCommand.MAX_MINI_BUTTONS} buttons",
                                    Toast.LENGTH_SHORT,
                                ).show()
                            } else {
                                miniSelected.add(cmd)
                            }
                        } else {
                            if (miniSelected.size <= 1) {
                                isChecked = true
                                Toast.makeText(this@WidgetConfigActivity, "Keep at least 1 button", Toast.LENGTH_SHORT).show()
                            } else {
                                miniSelected.remove(cmd)
                            }
                        }
                    }
                }
                row.addView(sw)
                row.setOnClickListener { sw.toggle() }
                btnCard.addView(row)
            }
            contentContainer.addView(btnCard)
        } else {
            // Quick Action category selector pills
            val controllable = QuickAccessPrefs.controllableDevices(prefs)
            val hasPc = controllable.any { TvStore.isPc(it) }
            val hasAppCapable = controllable.any { DeviceCapabilities.forDevice(it).supportsAppShortcuts }
            val hasSmartHome = TvStore.list(prefs).any { TvStore.isSmartHome(it) }
            val categories = ActionCategory.entries.filter {
                (it != ActionCategory.LIGHTS || hasSmartHome) &&
                    (it != ActionCategory.APP || hasAppCapable) &&
                    (it != ActionCategory.SHORTCUT || hasPc)
            }
            if (qaCategory == ActionCategory.LIGHTS && !hasSmartHome) qaCategory = ActionCategory.COMMAND
            if (qaCategory == ActionCategory.APP && !hasAppCapable) qaCategory = ActionCategory.COMMAND
            if (qaCategory == ActionCategory.SHORTCUT && !hasPc) qaCategory = ActionCategory.COMMAND

            contentContainer.addView(sectionHeader("ACTION TYPE", theme))
            val catRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                )
            }
            val accent = ThemeManager.getActiveAccentColor(this) ?: theme.btnAccentBg
            categories.forEachIndexed { idx, cat ->
                val selected = cat == qaCategory
                val pill = TextView(this).apply {
                    text = cat.label
                    textSize = 13f
                    setTypeface(null, if (selected) Typeface.BOLD else Typeface.NORMAL)
                    gravity = Gravity.CENTER
                    setTextColor(if (selected) ColorUtil.contrastText(accent) else theme.secondaryText)
                    background = UiKit.roundedBg(if (selected) accent else theme.surfaceBg, 12f * d)
                    layoutParams = LinearLayout.LayoutParams(0, dp(40), 1f).apply {
                        if (idx > 0) marginStart = dp(8)
                    }
                    setOnClickListener {
                        if (qaCategory != cat) {
                            qaCategory = cat
                            renderForm(theme)
                        }
                    }
                }
                catRow.addView(pill)
            }
            contentContainer.addView(catRow)

            contentContainer.addView(sectionHeader("ACTION DETAILS", theme, topMarginDp = 18))
            val detailsCard = makeCard(theme)
            when (qaCategory) {
                ActionCategory.COMMAND -> {
                    val effectiveTarget = QuickAccessPrefs.resolveControllableDevice(prefs, targetDeviceId)
                    val targetCaps = effectiveTarget?.let { DeviceCapabilities.forDevice(it) }
                    val allowedCmds = WidgetCommand.quickActionOptionsFor(effectiveTarget, controllable)
                    if (qaCommand !in allowedCmds && allowedCmds.isNotEmpty()) {
                        qaCommand = allowedCmds.first()
                    }
                    detailsCard.addView(pickerRow(
                        title = "Device",
                        value = QuickAccessPrefs.targetDisplayLabel(prefs, targetDeviceId),
                        theme = theme,
                    ) { openDevicePicker(theme) })
                    detailsCard.addView(divider(theme))
                    detailsCard.addView(pickerRow(
                        title = "Command",
                        value = if (qaCommand == WidgetCommand.OPEN_PAD && effectiveTarget != null) {
                            val inAppPad = QuickAccessPrefs.padModeFullLabel(
                                QuickAccessPrefs.getInAppPreferredPadMode(prefs, effectiveTarget),
                                targetCaps,
                            )
                            "${qaCommand.labelFor(targetCaps)} · default: $inAppPad"
                        } else {
                            qaCommand.labelFor(targetCaps)
                        },
                        theme = theme,
                    ) { openCommandPicker(theme, allowedCmds, targetCaps) })
                }
                ActionCategory.SHORTCUT -> {
                    val pcs = controllable.filter { TvStore.isPc(it) }
                    if (targetDeviceId.isNotBlank() && pcs.none { it.id == targetDeviceId }) {
                        targetDeviceId = pcs.firstOrNull()?.id.orEmpty()
                        qaShortcutSpec = ""
                        qaShortcutLabel = ""
                    }
                    val effectivePc = pcs.firstOrNull { it.id == targetDeviceId }
                        ?: TvStore.active(prefs)?.takeIf { TvStore.isPc(it) }
                        ?: pcs.firstOrNull()
                    val shortcuts = effectivePc?.let { PcShortcutStore.listForDevice(prefs, it.id) }.orEmpty()
                    if (qaShortcutSpec.isBlank() && shortcuts.isNotEmpty()) {
                        qaShortcutSpec = shortcuts.first().spec
                        qaShortcutLabel = shortcuts.first().label
                    }
                    detailsCard.addView(pickerRow(
                        title = "PC Device",
                        value = effectivePc?.name ?: "No PC saved",
                        theme = theme,
                    ) {
                        openDevicePicker(
                            theme = theme,
                            clearAppOnChange = true,
                            filter = { TvStore.isPc(it) },
                        )
                    })
                    detailsCard.addView(divider(theme))
                    detailsCard.addView(pickerRow(
                        title = "Key Shortcut",
                        value = if (qaShortcutLabel.isNotBlank()) qaShortcutLabel else "Choose shortcut…",
                        theme = theme,
                    ) { openPcShortcutPicker(theme, shortcuts) })
                }
                ActionCategory.APP -> {
                    val appDevices = controllable.filter { DeviceCapabilities.forDevice(it).supportsAppShortcuts }
                    if (targetDeviceId.isNotBlank() && appDevices.none { it.id == targetDeviceId }) {
                        targetDeviceId = appDevices.firstOrNull()?.id.orEmpty()
                        qaAppId = ""
                        qaAppTitle = ""
                    }
                    detailsCard.addView(pickerRow(
                        title = "Device",
                        value = QuickAccessPrefs.targetDisplayLabel(prefs, targetDeviceId),
                        theme = theme,
                    ) {
                        openDevicePicker(
                            theme = theme,
                            clearAppOnChange = true,
                            filter = { DeviceCapabilities.forDevice(it).supportsAppShortcuts },
                        )
                    })
                    detailsCard.addView(divider(theme))
                    val apps = loadShortcutsForTarget()
                    if (qaAppId.isBlank() && apps.isNotEmpty()) {
                        qaAppId = apps.first().id
                        qaAppTitle = apps.first().title
                    }
                    detailsCard.addView(pickerRow(
                        title = "App Shortcut",
                        value = if (qaAppTitle.isNotBlank()) qaAppTitle else if (apps.isEmpty()) "No saved shortcuts on this device" else "Choose app…",
                        theme = theme,
                    ) { openAppPicker(theme, apps) })
                }
                ActionCategory.LIGHTS -> {
                    detailsCard.addView(pickerRow(
                        title = "Lights / Group",
                        value = lightsTargetLabel(),
                        theme = theme,
                    ) { openLightsTargetPicker(theme) })
                    detailsCard.addView(divider(theme))
                    val actionLabel = if (qaLightsSceneId.isNotBlank()) "Scene: $qaLightsSceneName" else qaLightsMode.label
                    detailsCard.addView(pickerRow(
                        title = "Light Action",
                        value = actionLabel,
                        theme = theme,
                    ) { openLightsActionPicker(theme) })
                }
                ActionCategory.OPEN -> {
                    detailsCard.addView(pickerRow(
                        title = "Device to Open",
                        value = QuickAccessPrefs.targetDisplayLabel(prefs, targetDeviceId),
                        theme = theme,
                    ) { openDevicePicker(theme) })
                }
            }
            contentContainer.addView(detailsCard)
        }

        // Optional custom label
        contentContainer.addView(sectionHeader("LABEL (OPTIONAL)", theme, topMarginDp = 18))
        val labelCard = makeCard(theme)
        val input = EditText(this).apply {
            setText(labelText)
            hint = "Leave blank for automatic label"
            setTextColor(theme.primaryText)
            setHintTextColor(ColorUtil.withAlpha(theme.secondaryText, 0x88))
            background = null
            textSize = 15f
            isSingleLine = true
            setPadding(dp(16), dp(14), dp(16), dp(14))
        }
        customLabelInput = input
        labelCard.addView(input)
        contentContainer.addView(labelCard)
    }

    private fun dpadTargetLabel(tvNavDevices: List<TvStore.Tv>): String {
        if (tvNavDevices.isEmpty()) return "No TV / streaming device saved"
        if (targetDeviceId.isBlank()) {
            val active = TvStore.active(prefs)?.takeIf { DeviceCapabilities.forDevice(it).supportsTvNav }
                ?: tvNavDevices.first()
            return "Follow active TV (${active.name})"
        }
        return tvNavDevices.firstOrNull { it.id == targetDeviceId }?.name ?: tvNavDevices.first().name
    }

    private fun openDevicePicker(
        theme: ThemeConfig,
        clearAppOnChange: Boolean = false,
        filter: (TvStore.Tv) -> Boolean = { true },
    ) {
        val devices = QuickAccessPrefs.controllableDevices(prefs).filter(filter)
        val items = buildList {
            add(Triple("", "Follow active device", targetDeviceId.isBlank()))
            devices.forEach { dev ->
                add(Triple(dev.id, "${dev.name} (${DeviceCapabilities.forDevice(dev).displayLabel})", dev.id == targetDeviceId))
            }
        }
        showPickerSheet("Target Device", items) { id ->
            if (clearAppOnChange && id != targetDeviceId) {
                qaAppId = ""
                qaAppTitle = ""
                qaShortcutSpec = ""
                qaShortcutLabel = ""
            }
            targetDeviceId = id
            renderForm(theme)
        }
    }

    private fun openPcShortcutPicker(theme: ThemeConfig, shortcuts: List<PcShortcutStore.Shortcut>) {
        if (shortcuts.isEmpty()) {
            Toast.makeText(this, "No PC shortcuts saved yet", Toast.LENGTH_SHORT).show()
            return
        }
        val items = shortcuts.map { Triple(it.spec, "${it.label} (${it.spec})", it.spec == qaShortcutSpec) }
        showPickerSheet("PC Key Shortcut", items) { spec ->
            val picked = shortcuts.firstOrNull { it.spec == spec } ?: return@showPickerSheet
            qaShortcutSpec = picked.spec
            qaShortcutLabel = picked.label
            renderForm(theme)
        }
    }

    private fun openCommandPicker(
        theme: ThemeConfig,
        allowedCmds: List<WidgetCommand>,
        caps: DeviceCapabilities?,
    ) {
        val items = allowedCmds.map { Triple(it.id, it.labelFor(caps), it == qaCommand) }
        showPickerSheet("Command", items) { id ->
            WidgetCommand.fromId(id)?.let { qaCommand = it }
            renderForm(theme)
        }
    }

    private fun loadShortcutsForTarget(): List<WebOsClient.TvApp> {
        val target = QuickAccessPrefs.resolveControllableDevice(prefs, targetDeviceId) ?: return emptyList()
        val key = if (TvStore.isWifiPc(target)) "wifi_pc_shortcuts_${target.id}" else "app_shortcuts_${target.id}"
        val raw = prefs.getString(key, null)
        if (!raw.isNullOrBlank()) {
            val parsed = runCatching {
                val arr = JSONArray(raw)
                buildList {
                    for (i in 0 until arr.length()) {
                        val o = arr.getJSONObject(i)
                        val id = o.optString("id")
                        val title = o.optString("title", id)
                        if (id.isNotBlank()) add(WebOsClient.TvApp(id, title, o.optString("iconUrl").ifBlank { null }))
                    }
                }
            }.getOrDefault(emptyList())
            if (parsed.isNotEmpty()) return parsed
        }
        return if (TvStore.isLgTv(target)) WebOsClient(this).loadShortcuts() else emptyList()
    }

    private fun openAppPicker(theme: ThemeConfig, apps: List<WebOsClient.TvApp>) {
        if (apps.isEmpty()) {
            Toast.makeText(this, "Open Settings › App Shortcuts to add apps for this device first", Toast.LENGTH_LONG).show()
            return
        }
        val items = apps.map { Triple(it.id, it.title, it.id == qaAppId) }
        showPickerSheet("Choose App", items) { id ->
            val picked = apps.firstOrNull { it.id == id } ?: return@showPickerSheet
            qaAppId = picked.id
            qaAppTitle = picked.title
            renderForm(theme)
        }
    }

    private fun lightsTargetLabel(): String {
        val profiles = TvStore.list(prefs).filter { TvStore.isSmartHome(it) }
        val profile = profiles.firstOrNull { it.id == qaLightsProfileId } ?: profiles.firstOrNull()
            ?: return "No Smart Lights added"
        if (qaLightsGroupId.isBlank()) return "All lights (${profile.name})"
        val grp = SmartHomeStore.loadGroups(prefs, profile.id).firstOrNull { it.id == qaLightsGroupId }
        return if (grp != null) "${grp.name} (${profile.name})" else "All lights (${profile.name})"
    }

    private fun openLightsTargetPicker(theme: ThemeConfig) {
        val profiles = TvStore.list(prefs).filter { TvStore.isSmartHome(it) }
        if (profiles.isEmpty()) return
        val items = buildList {
            for (p in profiles) {
                add(Triple("${p.id}|", "All lights (${p.name})", p.id == qaLightsProfileId && qaLightsGroupId.isBlank()))
                SmartHomeStore.loadGroups(prefs, p.id).forEach { g ->
                    add(Triple("${p.id}|${g.id}", "${g.name} (${p.name})", p.id == qaLightsProfileId && g.id == qaLightsGroupId))
                }
            }
        }
        showPickerSheet("Lights Target", items) { key ->
            val parts = key.split('|', limit = 2)
            qaLightsProfileId = parts.getOrElse(0) { "" }
            qaLightsGroupId = parts.getOrElse(1) { "" }
            renderForm(theme)
        }
    }

    private fun openLightsActionPicker(theme: ThemeConfig) {
        val profiles = TvStore.list(prefs).filter { TvStore.isSmartHome(it) }
        val profile = profiles.firstOrNull { it.id == qaLightsProfileId } ?: profiles.firstOrNull() ?: return
        val scenes = SmartHomeStore.loadScenes(prefs, profile.id)
        val items = buildList {
            LightsPowerMode.entries.forEach { mode ->
                add(Triple("mode:${mode.id}", mode.label, qaLightsSceneId.isBlank() && qaLightsMode == mode))
            }
            scenes.forEach { scene ->
                add(Triple("scene:${scene.id}", "Scene: ${scene.name}", qaLightsSceneId == scene.id))
            }
        }
        showPickerSheet("Light Action", items) { key ->
            if (key.startsWith("mode:")) {
                qaLightsMode = LightsPowerMode.fromId(key.removePrefix("mode:"))
                qaLightsSceneId = ""
                qaLightsSceneName = ""
            } else if (key.startsWith("scene:")) {
                val sid = key.removePrefix("scene:")
                val sc = scenes.firstOrNull { it.id == sid }
                if (sc != null) {
                    qaLightsSceneId = sc.id
                    qaLightsSceneName = sc.name
                }
            }
            renderForm(theme)
        }
    }

    private fun saveAndFinish() {
        val customLabel = customLabelInput?.text?.toString()?.trim().orEmpty()
        val action: WidgetAction = when (qaCategory) {
            ActionCategory.COMMAND -> WidgetAction.DeviceCmd(qaCommand)
            ActionCategory.SHORTCUT -> {
                if (qaShortcutSpec.isBlank()) {
                    Toast.makeText(this, "Choose a PC key shortcut first", Toast.LENGTH_SHORT).show()
                    return
                }
                WidgetAction.PcKeyShortcut(qaShortcutSpec, qaShortcutLabel)
            }
            ActionCategory.APP -> {
                if (qaAppId.isBlank()) {
                    Toast.makeText(this, "Choose an app shortcut first", Toast.LENGTH_SHORT).show()
                    return
                }
                WidgetAction.LaunchApp(qaAppId, qaAppTitle)
            }
            ActionCategory.LIGHTS -> {
                if (qaLightsSceneId.isNotBlank()) {
                    WidgetAction.LightsScene(qaLightsProfileId, qaLightsGroupId, qaLightsSceneId, qaLightsSceneName)
                } else {
                    WidgetAction.LightsPower(qaLightsProfileId, qaLightsGroupId, qaLightsMode)
                }
            }
            ActionCategory.OPEN -> WidgetAction.OpenRemote
        }

        val orderedButtons = WidgetCommand.entries.filter { it in miniSelected }
            .take(WidgetCommand.MAX_MINI_BUTTONS)
            .ifEmpty { WidgetCommand.DEFAULT_MINI_BUTTONS }

        val cfg = WidgetConfig(
            widgetId = widgetId,
            kind = kind,
            targetDeviceId = targetDeviceId,
            customLabel = customLabel,
            action = action,
            buttons = orderedButtons,
        )
        WidgetConfigStore.save(prefs, cfg)

        val mgr = AppWidgetManager.getInstance(this)
        when (kind) {
            WidgetKind.MINI_REMOTE -> WidgetRenderer.updateMiniRemote(this, mgr, widgetId)
            WidgetKind.DPAD_REMOTE -> WidgetRenderer.updateDpadRemote(this, mgr, widgetId)
            WidgetKind.QUICK_ACTION -> WidgetRenderer.updateQuickAction(this, mgr, widgetId)
        }

        setResult(RESULT_OK, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId))
        finish()
    }

    private fun sectionHeader(text: String, theme: ThemeConfig, topMarginDp: Int = 6): TextView {
        val d = resources.displayMetrics.density
        return TextView(this).apply {
            this.text = text
            textSize = 11.5f
            letterSpacing = 0.06f
            setTextColor(theme.secondaryText)
            setPadding((4 * d).toInt(), (topMarginDp * d).toInt(), (4 * d).toInt(), (8 * d).toInt())
        }
    }

    private fun makeCard(theme: ThemeConfig): LinearLayout {
        val d = resources.displayMetrics.density
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = UiKit.roundedBg(theme.surfaceBg, 16f * d)
        }
    }

    private fun divider(theme: ThemeConfig): View {
        val d = resources.displayMetrics.density
        return View(this).apply {
            setBackgroundColor(theme.divider)
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 1).apply {
                marginStart = (16 * d).toInt()
            }
        }
    }

    private fun pickerRow(title: String, value: String, theme: ThemeConfig, onClick: () -> Unit): LinearLayout {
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

    private fun infoRow(title: String, value: String, theme: ThemeConfig): LinearLayout {
        val d = resources.displayMetrics.density
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((16 * d).toInt(), (11 * d).toInt(), (16 * d).toInt(), (11 * d).toInt())
            addView(TextView(this@WidgetConfigActivity).apply {
                text = title
                textSize = 14f
                setTextColor(theme.primaryText)
            })
            addView(TextView(this@WidgetConfigActivity).apply {
                text = value
                textSize = 12.5f
                setTextColor(theme.secondaryText)
                setPadding(0, (2 * d).toInt(), 0, 0)
            })
        }
    }
}
