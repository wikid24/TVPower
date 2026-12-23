package com.nic.lgpower.ui.widgets

import android.appwidget.AppWidgetManager
import android.content.Intent
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.DecelerateInterpolator
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.core.widget.doAfterTextChanged
import com.nic.lgpower.R
import com.nic.lgpower.core.AppPrefs
import com.nic.lgpower.core.DeviceCapabilities
import com.nic.lgpower.core.TvStore
import com.nic.lgpower.devices.pc.PcShortcutStore
import com.nic.lgpower.devices.smarthome.SmartHomeStore
import com.nic.lgpower.quickaccess.QuickAccessPrefs
import com.nic.lgpower.ui.theme.ColorUtil
import com.nic.lgpower.ui.theme.SystemBars
import com.nic.lgpower.ui.theme.ThemeConfig
import com.nic.lgpower.ui.theme.ThemeManager
import com.nic.lgpower.ui.views.UiKit

/**
 * Unified, WYSIWYG live-preview configuration and reconfiguration screen for all three
 * home-screen widgets ([QuickActionWidgetProvider], [MiniRemoteWidgetProvider], and
 * [DpadRemoteWidgetProvider]).
 *
 * Users edit directly on a live preview of their widget:
 * - **Shortcut Button:** Live tile preview updating instantly as device, action, or label changes.
 * - **Remote Bar:** Tap any button in the live bar to swap or remove it, drag horizontally to
 *   reorder in-place with smooth slide animations, and tap `+` to add up to 5 buttons.
 * - **D-Pad Remote:** Tap ANY of the 9 grid buttons or bottom-bar buttons to customize it,
 *   drag any two grid buttons to swap slots, drag bottom-bar buttons to reorder, and reset
 *   to the device's default layout in one tap.
 */
class WidgetConfigActivity : ComponentActivity() {

    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(com.nic.lgpower.core.AppLocaleManager.wrapContext(newBase))
    }

    internal val prefs by lazy { AppPrefs.get(this) }
    private var widgetId = AppWidgetManager.INVALID_APPWIDGET_ID
    internal var kind = WidgetKind.QUICK_ACTION

    // Shared mutable state edited on screen
    internal var targetDeviceId = ""
    internal var customLabelText = ""
    private var customLabelInput: EditText? = null

    // Quick Action state
    internal enum class ActionCategory(@param:androidx.annotation.StringRes val labelRes: Int) {
        COMMAND(R.string.widget_row_command),
        SHORTCUT(R.string.action_keys_short),
        APP(R.string.action_app_short),
        LIGHTS(R.string.setup_type_lights),
        OPEN(R.string.action_open_short),
    }

    internal var qaCategory = ActionCategory.COMMAND
    internal var qaCommand = WidgetCommand.POWER
    internal var qaShortcutSpec = ""
    internal var qaShortcutLabel = ""
    internal var qaAppId = ""
    internal var qaAppTitle = ""
    internal var qaLightsProfileId = ""
    internal var qaLightsGroupId = ""
    internal var qaLightsMode = LightsPowerMode.TOGGLE
    internal var qaLightsSceneId = ""
    internal var qaLightsSceneName = ""

    // Mini Remote state (ordered list preserving exact user drag order)
    internal val miniButtons = mutableListOf<WidgetCommand>()

    // D-Pad Remote state (9-slot 3×3 grid + 1–5 bottom-bar buttons)
    internal val dpadSlots = mutableListOf<WidgetCommand>()
    internal val dpadBottomButtons = mutableListOf<WidgetCommand>()
    internal var dpadCustomized = false

    internal lateinit var rootScroll: ScrollView
    internal lateinit var previewStage: FrameLayout
    private lateinit var contentContainer: LinearLayout

    internal val touchSlop by lazy { ViewConfiguration.get(this).scaledTouchSlop.toFloat() }
    internal val slideInterpolator = DecelerateInterpolator()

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
        customLabelText = existing.customLabel

        val initialTarget = resolveEffectiveTarget()
        miniButtons.clear()
        miniButtons.addAll(WidgetCommand.effectiveMiniButtonsFor(existing.buttons, initialTarget))

        dpadCustomized = existing.dpadSlots.size == WidgetCommand.DPAD_GRID_SIZE ||
            existing.dpadBottomCustom ||
            existing.dpadBottomButtons.isNotEmpty()
        dpadSlots.clear()
        dpadSlots.addAll(WidgetCommand.effectiveDpadSlotsFor(existing.dpadSlots, initialTarget))
        dpadBottomButtons.clear()
        dpadBottomButtons.addAll(
            WidgetCommand.effectiveDpadBottomFor(
                existing.dpadBottomButtons,
                initialTarget,
                dpadSlots,
                allowEmpty = existing.dpadBottomCustom,
            )
        )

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

        if (qaLightsProfileId.isBlank()) {
            qaLightsProfileId = TvStore.list(prefs).firstOrNull { TvStore.isSmartHome(it) }?.id.orEmpty()
        }

        if (savedInstanceState != null) {
            restoreDraftState(savedInstanceState)
        }

        buildUi()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("w_target", targetDeviceId)
        outState.putString("w_label", customLabelText)
        outState.putString("w_qa_cat", qaCategory.name)
        outState.putString("w_qa_cmd", qaCommand.id)
        outState.putString("w_qa_spec", qaShortcutSpec)
        outState.putString("w_qa_slabel", qaShortcutLabel)
        outState.putString("w_qa_app_id", qaAppId)
        outState.putString("w_qa_app_title", qaAppTitle)
        outState.putString("w_qa_lprof", qaLightsProfileId)
        outState.putString("w_qa_lgrp", qaLightsGroupId)
        outState.putString("w_qa_lmode", qaLightsMode.id)
        outState.putString("w_qa_lscene_id", qaLightsSceneId)
        outState.putString("w_qa_lscene_name", qaLightsSceneName)
        outState.putStringArrayList("w_mini", ArrayList(miniButtons.map { it.id }))
        outState.putStringArrayList("w_dpad_slots", ArrayList(dpadSlots.map { it.id }))
        outState.putStringArrayList("w_dpad_bottom", ArrayList(dpadBottomButtons.map { it.id }))
        outState.putBoolean("w_dpad_custom", dpadCustomized)
    }

    private fun restoreDraftState(b: Bundle) {
        b.getString("w_target")?.let { targetDeviceId = it }
        b.getString("w_label")?.let { customLabelText = it }
        b.getString("w_qa_cat")?.let { name ->
            ActionCategory.entries.firstOrNull { it.name == name }?.let { qaCategory = it }
        }
        b.getString("w_qa_cmd")?.let { WidgetCommand.fromId(it)?.let { c -> qaCommand = c } }
        b.getString("w_qa_spec")?.let { qaShortcutSpec = it }
        b.getString("w_qa_slabel")?.let { qaShortcutLabel = it }
        b.getString("w_qa_app_id")?.let { qaAppId = it }
        b.getString("w_qa_app_title")?.let { qaAppTitle = it }
        b.getString("w_qa_lprof")?.let { qaLightsProfileId = it }
        b.getString("w_qa_lgrp")?.let { qaLightsGroupId = it }
        b.getString("w_qa_lmode")?.let { qaLightsMode = LightsPowerMode.fromId(it) }
        b.getString("w_qa_lscene_id")?.let { qaLightsSceneId = it }
        b.getString("w_qa_lscene_name")?.let { qaLightsSceneName = it }
        b.getStringArrayList("w_mini")?.let { ids ->
            miniButtons.clear()
            miniButtons.addAll(ids.mapNotNull { WidgetCommand.fromId(it) })
        }
        b.getStringArrayList("w_dpad_slots")?.let { ids ->
            val mapped = ids.mapNotNull { WidgetCommand.fromId(it) }
            if (mapped.size == WidgetCommand.DPAD_GRID_SIZE) {
                dpadSlots.clear()
                dpadSlots.addAll(mapped)
            }
        }
        b.getStringArrayList("w_dpad_bottom")?.let { ids ->
            dpadBottomButtons.clear()
            dpadBottomButtons.addAll(ids.mapNotNull { WidgetCommand.fromId(it) })
        }
        dpadCustomized = b.getBoolean("w_dpad_custom", dpadCustomized)
    }

    internal fun resolveEffectiveTarget(): TvStore.Tv? {
        if (kind == WidgetKind.DPAD_REMOTE) {
            val controllable = QuickAccessPrefs.controllableDevices(prefs)
            if (controllable.isEmpty()) return null
            if (targetDeviceId.isNotBlank()) {
                controllable.firstOrNull { it.id == targetDeviceId }?.let { return it }
            }
            val active = TvStore.active(prefs)
            if (active != null && DeviceCapabilities.forDevice(active).supportsTvNav) return active
            return controllable.firstOrNull { DeviceCapabilities.forDevice(it).supportsTvNav }
                ?: active
                ?: controllable.first()
        }
        return QuickAccessPrefs.resolveControllableDevice(prefs, targetDeviceId)
    }

    internal fun syncButtonsForTargetChange() {
        val target = resolveEffectiveTarget()
        val caps = target?.let { DeviceCapabilities.forDevice(it) }
        if (kind == WidgetKind.MINI_REMOTE) {
            val filtered = WidgetCommand.effectiveMiniButtonsFor(miniButtons, target)
            miniButtons.clear()
            miniButtons.addAll(filtered)
        } else if (kind == WidgetKind.DPAD_REMOTE) {
            if (!dpadCustomized) {
                dpadSlots.clear()
                dpadSlots.addAll(WidgetCommand.defaultDpadSlotsFor(target))
                dpadBottomButtons.clear()
                dpadBottomButtons.addAll(WidgetCommand.defaultDpadBottomFor(target, dpadSlots))
            } else {
                val filteredGrid = WidgetCommand.effectiveDpadSlotsFor(dpadSlots, target)
                dpadSlots.clear()
                dpadSlots.addAll(filteredGrid)
                val filteredBottom = WidgetCommand.effectiveDpadBottomFor(
                    dpadBottomButtons,
                    target,
                    dpadSlots,
                    allowEmpty = dpadCustomized,
                )
                dpadBottomButtons.clear()
                dpadBottomButtons.addAll(filteredBottom)
            }
        } else if (qaCategory == ActionCategory.COMMAND && caps != null) {
            val allowed = WidgetCommand.quickActionOptionsFor(target, QuickAccessPrefs.controllableDevices(prefs))
            if (qaCommand !in allowed && allowed.isNotEmpty()) qaCommand = allowed.first()
        }
    }

    private fun buildUi() {
        val theme = ThemeManager.getActiveTheme(this)
        val accent = ThemeManager.getActiveAccentColor(this) ?: theme.btnAccentBg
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

        // Top header bar
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(14), dp(20), dp(10))
        }
        header.addView(TextView(this).apply {
            text = when (kind) {
                WidgetKind.MINI_REMOTE -> getString(R.string.widget_config_mini_title)
                WidgetKind.DPAD_REMOTE -> getString(R.string.widget_config_dpad_title)
                WidgetKind.QUICK_ACTION -> getString(R.string.widget_config_quick_title)
            }
            textSize = 21f
            setTypeface(null, Typeface.BOLD)
            setTextColor(theme.primaryText)
        })
        header.addView(TextView(this).apply {
            text = when (kind) {
                WidgetKind.MINI_REMOTE -> getString(R.string.widget_config_mini_sub)
                WidgetKind.DPAD_REMOTE -> getString(R.string.widget_config_dpad_sub)
                WidgetKind.QUICK_ACTION -> getString(R.string.widget_config_quick_sub)
            }
            textSize = 13f
            setTextColor(theme.secondaryText)
            setPadding(0, dp(3), 0, 0)
        })
        root.addView(header)

        rootScroll = ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(4), dp(16), dp(20))
        }

        // 1:1 Live Interactive Widget Preview Stage at the top of the screen
        previewStage = FrameLayout(this).apply {
            background = UiKit.roundedBg(
                ColorUtil.withAlpha(theme.surfaceBg, 0x70),
                22f * d,
                strokeWidthPx = dp(1),
                strokeColor = ColorUtil.withAlpha(theme.divider, 0xBB),
            )
            setPadding(dp(14), dp(14), dp(14), dp(14))
            clipChildren = false
            clipToPadding = false
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp(14) }
        }
        body.addView(previewStage)

        contentContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
        }
        body.addView(contentContainer)
        rootScroll.addView(body)
        root.addView(rootScroll)

        // Sticky bottom Save button bar
        val footer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(theme.windowBg)
            setPadding(dp(16), dp(10), dp(16), dp(16))
        }
        footer.addView(TextView(this).apply {
            text = getString(R.string.widget_save_btn)
            textSize = 15.5f
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            setTextColor(ColorUtil.contrastText(accent))
            background = UiKit.roundedBg(accent, 14f * d)
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(50))
            setOnClickListener { saveAndFinish() }
        })
        root.addView(footer)

        setContentView(root)
        SystemBars.applyTo(this, root, theme.windowBg, includeIme = true)
        SystemBars.styleWindow(this, theme)

        renderAll(theme)
    }

    internal fun renderAll(theme: ThemeConfig) {
        // Build/normalize form state first so live preview reflects category & target updates immediately
        renderForm(theme)
        renderLivePreview(theme)
    }


    // ── Compact Settings Form Below Preview ─────────────────────────────────

    private fun renderForm(theme: ThemeConfig) {
        val d = resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        contentContainer.removeAllViews()

        when (kind) {
            WidgetKind.DPAD_REMOTE -> {
                val target = resolveEffectiveTarget()
                val caps = target?.let { DeviceCapabilities.forDevice(it) }
                val overlayPad = QuickAccessPrefs.preferredOverlayPadForDpadWidget(prefs, target)

                contentContainer.addView(sectionHeader(getString(R.string.common_device), theme, topMarginDp = 0))
                val card = makeCard(theme)
                card.addView(pickerRow(
                    title = getString(R.string.settings_lock_screen_target),
                    value = QuickAccessPrefs.targetDisplayLabel(this, prefs, targetDeviceId),
                    theme = theme,
                ) {
                    openDevicePicker(theme, filter = { DeviceCapabilities.forDevice(it).supportsTvNav })
                })
                card.addView(divider(theme))
                card.addView(infoRow(
                    title = getString(R.string.widget_header_overlay_btn),
                    value = getString(
                        R.string.widget_pad_matches_in_app_fmt,
                        QuickAccessPrefs.padModeFullLabel(this, overlayPad, caps),
                    ),
                    theme = theme,
                ))
                contentContainer.addView(card)
            }

            WidgetKind.MINI_REMOTE -> {
                contentContainer.addView(sectionHeader(getString(R.string.common_device), theme, topMarginDp = 0))
                val targetCard = makeCard(theme)
                targetCard.addView(pickerRow(
                    title = getString(R.string.settings_lock_screen_target),
                    value = QuickAccessPrefs.targetDisplayLabel(this, prefs, targetDeviceId),
                    theme = theme,
                ) { openDevicePicker(theme) })
                contentContainer.addView(targetCard)
            }

            WidgetKind.QUICK_ACTION -> {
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

                contentContainer.addView(sectionHeader(getString(R.string.widget_section_action_type), theme, topMarginDp = 0))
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
                        text = getString(cat.labelRes)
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
                                renderAll(theme)
                            }
                        }
                    }
                    catRow.addView(pill)
                }
                contentContainer.addView(catRow)

                contentContainer.addView(sectionHeader(getString(R.string.widget_section_details), theme, topMarginDp = 16))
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
                            title = getString(R.string.common_device),
                            value = QuickAccessPrefs.targetDisplayLabel(this, prefs, targetDeviceId),
                            theme = theme,
                        ) { openDevicePicker(theme) })
                        detailsCard.addView(divider(theme))
                        detailsCard.addView(pickerRow(
                            title = getString(R.string.widget_row_command),
                            value = if (qaCommand == WidgetCommand.OPEN_PAD && effectiveTarget != null) {
                                val inAppPad = QuickAccessPrefs.padModeFullLabel(
                                    this,
                                    QuickAccessPrefs.getInAppPreferredPadMode(prefs, effectiveTarget),
                                    targetCaps,
                                )
                                getString(R.string.widget_pad_default_dot_fmt, qaCommand.labelFor(this, targetCaps), inAppPad)
                            } else {
                                qaCommand.labelFor(this, targetCaps)
                            },
                            theme = theme,
                        ) { openCommandPicker(theme, allowedCmds, targetCaps) })
                    }
                    ActionCategory.SHORTCUT -> {
                        val pcs = controllable.filter { TvStore.isPc(it) }
                        if (targetDeviceId.isBlank() || pcs.none { it.id == targetDeviceId }) {
                            val defaultPc = TvStore.active(prefs)?.takeIf { TvStore.isPc(it) }
                                ?: pcs.firstOrNull()
                            targetDeviceId = defaultPc?.id.orEmpty()
                            if (pcs.none { it.id == targetDeviceId }) {
                                qaShortcutSpec = ""
                                qaShortcutLabel = ""
                            }
                        }
                        val effectivePc = pcs.firstOrNull { it.id == targetDeviceId }
                            ?: pcs.firstOrNull()
                        val shortcuts = effectivePc?.let { PcShortcutStore.listForDevice(prefs, it.id) }.orEmpty()
                        if (qaShortcutSpec.isBlank() && shortcuts.isNotEmpty()) {
                            qaShortcutSpec = shortcuts.first().spec
                            qaShortcutLabel = shortcuts.first().label
                        }
                        detailsCard.addView(pickerRow(
                            title = getString(R.string.widget_row_pc_device),
                            value = effectivePc?.name ?: getString(R.string.widget_no_pc_saved),
                            theme = theme,
                        ) {
                            openDevicePicker(
                                theme = theme,
                                clearAppOnChange = true,
                                allowFollowActive = false,
                                filter = { TvStore.isPc(it) },
                            )
                        })
                        detailsCard.addView(divider(theme))
                        detailsCard.addView(pickerRow(
                            title = getString(R.string.widget_row_key_shortcut),
                            value = if (qaShortcutLabel.isNotBlank()) qaShortcutLabel else getString(R.string.widget_choose_shortcut),
                            theme = theme,
                        ) { openPcShortcutPicker(theme, shortcuts) })
                    }
                    ActionCategory.APP -> {
                        val appDevices = controllable.filter { DeviceCapabilities.forDevice(it).supportsAppShortcuts }
                        if (targetDeviceId.isBlank() || appDevices.none { it.id == targetDeviceId }) {
                            val defaultAppDev = TvStore.active(prefs)?.takeIf { DeviceCapabilities.forDevice(it).supportsAppShortcuts }
                                ?: appDevices.firstOrNull()
                            targetDeviceId = defaultAppDev?.id.orEmpty()
                            if (appDevices.none { it.id == targetDeviceId }) {
                                qaAppId = ""
                                qaAppTitle = ""
                            }
                        }
                        detailsCard.addView(pickerRow(
                            title = getString(R.string.common_device),
                            value = appDevices.firstOrNull { it.id == targetDeviceId }?.name ?: getString(R.string.widget_no_supported_device),
                            theme = theme,
                        ) {
                            openDevicePicker(
                                theme = theme,
                                clearAppOnChange = true,
                                allowFollowActive = false,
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
                            title = getString(R.string.widget_row_app_shortcut),
                            value = if (qaAppTitle.isNotBlank()) {
                                qaAppTitle
                            } else if (apps.isEmpty()) {
                                getString(R.string.widget_no_saved_shortcuts)
                            } else {
                                getString(R.string.widget_choose_app)
                            },
                            theme = theme,
                        ) { openAppPicker(theme, apps) })
                    }
                    ActionCategory.LIGHTS -> {
                        detailsCard.addView(pickerRow(
                            title = getString(R.string.widget_row_lights_group),
                            value = lightsTargetLabel(),
                            theme = theme,
                        ) { openLightsTargetPicker(theme) })
                        detailsCard.addView(divider(theme))
                        detailsCard.addView(pickerRow(
                            title = getString(R.string.widget_row_lights_action),
                            value = if (qaLightsSceneId.isNotBlank()) {
                                getString(R.string.widget_preset_fmt, qaLightsSceneName)
                            } else {
                                getString(qaLightsMode.labelRes)
                            },
                            theme = theme,
                        ) { openLightsActionPicker(theme) })
                    }
                    ActionCategory.OPEN -> {
                        detailsCard.addView(pickerRow(
                            title = getString(R.string.widget_row_device_to_open),
                            value = QuickAccessPrefs.targetDisplayLabel(this, prefs, targetDeviceId),
                            theme = theme,
                        ) { openDevicePicker(theme, includeSmartHome = true) })
                    }
                }
                contentContainer.addView(detailsCard)
            }
        }

        // Optional Custom Label (updates live preview as you type)
        contentContainer.addView(sectionHeader(getString(R.string.widget_section_custom_label), theme, topMarginDp = 16))
        val labelCard = makeCard(theme)
        val input = EditText(this).apply {
            setText(customLabelText)
            hint = getString(R.string.widget_custom_label_hint)
            setTextColor(theme.primaryText)
            setHintTextColor(theme.secondaryText)
            textSize = 15f
            isSingleLine = true
            background = null
            setPadding(dp(16), dp(14), dp(16), dp(14))
            doAfterTextChanged {
                val next = it?.toString().orEmpty()
                if (next != customLabelText) {
                    customLabelText = next
                    renderLivePreview(theme)
                }
            }
        }
        customLabelInput = input
        labelCard.addView(input)
        contentContainer.addView(labelCard)
    }


    // ── Save & Update Home-Screen Widget ────────────────────────────────────

    private fun saveAndFinish() {
        val customLabel = customLabelInput?.text?.toString()?.trim() ?: customLabelText.trim()
        val action: WidgetAction = when (kind) {
            WidgetKind.QUICK_ACTION -> when (qaCategory) {
                ActionCategory.SHORTCUT -> {
                    if (qaShortcutSpec.isBlank()) {
                        Toast.makeText(this, getString(R.string.widget_choose_pc_shortcut_first), Toast.LENGTH_SHORT).show()
                        return
                    }
                    WidgetAction.PcKeyShortcut(qaShortcutSpec, qaShortcutLabel)
                }
                ActionCategory.APP -> {
                    if (qaAppId.isBlank()) {
                        Toast.makeText(this, getString(R.string.widget_choose_app_shortcut_first), Toast.LENGTH_SHORT).show()
                        return
                    }
                    WidgetAction.LaunchApp(qaAppId, qaAppTitle)
                }
                else -> currentQuickAction()
            }
            else -> WidgetAction.DeviceCmd(WidgetCommand.POWER)
        }

        val orderedMini = miniButtons.distinct()
            .take(WidgetCommand.MAX_MINI_BUTTONS)
            .ifEmpty { WidgetCommand.DEFAULT_MINI_BUTTONS }

        val cfg = WidgetConfig(
            widgetId = widgetId,
            kind = kind,
            targetDeviceId = targetDeviceId,
            customLabel = customLabel,
            action = action,
            buttons = orderedMini,
            dpadSlots = if (kind == WidgetKind.DPAD_REMOTE && dpadCustomized && dpadSlots.size == WidgetCommand.DPAD_GRID_SIZE) {
                dpadSlots.toList()
            } else {
                emptyList()
            },
            dpadBottomButtons = if (kind == WidgetKind.DPAD_REMOTE && dpadCustomized) {
                dpadBottomButtons.distinct().take(WidgetCommand.MAX_MINI_BUTTONS)
            } else {
                emptyList()
            },
            dpadBottomCustom = kind == WidgetKind.DPAD_REMOTE && dpadCustomized,
        )
        WidgetConfigStore.save(prefs, cfg)
        com.nic.lgpower.core.network.HomeNetworkDetector.syncNetworkMonitor(this, prefs)

        val appCtx = applicationContext
        val savedKind = kind
        val savedWidgetId = widgetId
        com.nic.lgpower.core.AppExecutors.forDevice("__widget_refresh__") {
            val mgr = AppWidgetManager.getInstance(appCtx)
            when (savedKind) {
                WidgetKind.MINI_REMOTE -> WidgetRenderer.updateMiniRemote(appCtx, mgr, savedWidgetId)
                WidgetKind.DPAD_REMOTE -> WidgetRenderer.updateDpadRemote(appCtx, mgr, savedWidgetId)
                WidgetKind.QUICK_ACTION -> WidgetRenderer.updateQuickAction(appCtx, mgr, savedWidgetId)
            }
        }

        setResult(RESULT_OK, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId))
        finish()
    }

}
