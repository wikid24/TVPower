package com.nic.lgpower.ui.smarthome

import com.nic.lgpower.devices.smarthome.*
import android.annotation.SuppressLint
import android.app.Activity
import android.app.Dialog
import android.content.ClipData
import android.content.Context
import android.content.SharedPreferences
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.view.DragEvent
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import kotlin.math.hypot
import com.nic.lgpower.R
import com.nic.lgpower.core.AppExecutors
import com.nic.lgpower.ui.theme.ColorUtil
import com.nic.lgpower.ui.theme.ThemeConfig
import com.nic.lgpower.ui.theme.ThemeManager
import com.nic.lgpower.ui.views.UiKit
import com.nic.lgpower.ui.views.isAlive
import com.nic.lgpower.ui.views.showWarningSheet
import com.nic.lgpower.ui.views.WrapLayout

// ── 1-Tap Light / Group Settings & Control Sheet (inline editable name + instant keyboard) ──

@Suppress("DEPRECATION")
fun SmartHomeUi.showControlSheet(
    activity: Activity,
    prefs: SharedPreferences,
    profileId: String,
    title: String,
    targets: List<SmartDevice>,
    group: SmartGroup?,
    controller: SmartHomeController,
    onStructureChanged: () -> Unit,
) {
    val theme = ThemeManager.getActiveTheme(activity)
    val accent = ThemeManager.getActiveAccentColor(activity) ?: theme.btnAccentBg
    val accentFg = ColorUtil.contrastText(accent)
    val d = activity.resources.displayMetrics.density
    fun dp(v: Float) = (v * d).toInt()

    val dialog = Dialog(activity)
    dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)

    val scroll = ScrollView(activity).apply { isFillViewport = true }
    val root = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(20f), dp(18f), dp(20f), dp(20f))
        isFocusableInTouchMode = true
    }
    scroll.addView(root)

    val currentTargets = ArrayList(targets)
    val firstState = currentTargets.firstOrNull()?.let { controller.stateOf(it.id) }
    val key = group?.id ?: currentTargets.firstOrNull()?.id ?: "all"
    var structureDirty = false

    // Inline editable name textbox (keyboard opens immediately on tap; auto-saves)
    var lastSavedName = title
    val nameField = createImmediateKeyboardEditText(
        activity = activity,
        initialText = title,
        hintText = activity.getString(if (group != null) R.string.lights_group_name_hint else R.string.lights_light_name_hint),
        theme = theme,
        d = d,
        titleStyle = true,
    ).apply {
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        )
    }

    fun persistNameNow() {
        val clean = nameField.text.toString().trim()
        if (clean.isEmpty() || clean == lastSavedName) return
        lastSavedName = clean
        if (group != null) {
            SmartHomeStore.renameGroup(prefs, profileId, group.id, clean)
        } else if (currentTargets.size == 1) {
            SmartHomeStore.renameDevice(prefs, profileId, currentTargets[0].id, clean)
        }
        structureDirty = true
    }

    nameField.addTextChangedListener(object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
        override fun afterTextChanged(s: Editable?) { persistNameNow() }
    })
    nameField.setOnEditorActionListener { v, actionId, _ ->
        if (actionId == EditorInfo.IME_ACTION_DONE) {
            persistNameNow()
            hideKeyboard(activity, v)
            v.clearFocus()
            true
        } else false
    }
    root.addView(nameField)

    val sub = if (group != null) {
        activity.resources.getQuantityString(R.plurals.lights_rename_group_sub, currentTargets.size, currentTargets.size)
    } else {
        val dev = currentTargets.firstOrNull()
        val driverName = dev?.let { SmartDriverRegistry.byId(it.driverId)?.displayName } ?: activity.getString(R.string.lights_smart_light_default)
        activity.getString(R.string.lights_rename_device_sub_fmt, driverName, dev?.host.orEmpty())
    }
    val subtitleView = TextView(activity).apply {
        text = sub
        textSize = 12f
        setTextColor(theme.secondaryText)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).also {
            it.topMargin = dp(4f)
            it.bottomMargin = dp(14f)
        }
    }
    root.addView(subtitleView)

    val singleDevice = if (group == null && currentTargets.size == 1) currentTargets[0] else null

    // Primary Action row (kind-aware: Run for Scenes, Open/Stop/Close for Blinds, Turn On/Off otherwise)
    if (currentTargets.isNotEmpty()) {
        val powerRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).also { it.bottomMargin = dp(14f) }
        }
        when (singleDevice?.kind) {
            SmartDeviceKind.SCENE -> {
                powerRow.addView(TextView(activity).apply {
                    text = activity.getString(R.string.ha_run_btn)
                    textSize = 14f
                    gravity = Gravity.CENTER
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(theme.pillLabelText)
                    setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
                    SmartHomeUi.attachLeadingIcon(this, R.drawable.ic_smart_scene, dp(16f), theme.pillLabelText, dp(6f))
                    background = GradientDrawable().apply {
                        cornerRadius = 10f * d
                        setColor(ColorUtil.mix(theme.surfaceBg, accent, 0.25f))
                        setStroke(dp(1f), ColorUtil.mix(theme.surfaceBg, accent, 0.55f))
                    }
                    isClickable = true
                    isFocusable = true
                    layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                    setOnClickListener {
                        it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                        controller.triggerScene(singleDevice)
                        Toast.makeText(activity, activity.getString(R.string.ha_triggered_toast_fmt, singleDevice.name), Toast.LENGTH_SHORT).show()
                    }
                })
            }
            SmartDeviceKind.BLIND -> {
                fun blindBtn(labelRes: Int, highlight: Boolean, marginEndDp: Float, onTap: () -> Unit) = TextView(activity).apply {
                    text = activity.getString(labelRes)
                    textSize = 13.5f
                    gravity = Gravity.CENTER
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(if (highlight) theme.pillLabelText else theme.secondaryText)
                    setPadding(dp(10f), dp(10f), dp(10f), dp(10f))
                    background = GradientDrawable().apply {
                        cornerRadius = 10f * d
                        setColor(if (highlight) ColorUtil.mix(theme.surfaceBg, accent, 0.25f) else theme.windowBg)
                        setStroke(dp(1f), if (highlight) ColorUtil.mix(theme.surfaceBg, accent, 0.55f) else theme.btnGhostBorder)
                    }
                    isClickable = true
                    isFocusable = true
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).also {
                        if (marginEndDp > 0f) it.marginEnd = dp(marginEndDp)
                    }
                    setOnClickListener {
                        it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                        onTap()
                    }
                }
                powerRow.addView(blindBtn(R.string.ha_blind_open, true, 6f) { controller.setDevicePower(singleDevice, true) })
                powerRow.addView(blindBtn(R.string.ha_blind_stop, false, 6f) { controller.stopCover(singleDevice) })
                powerRow.addView(blindBtn(R.string.ha_blind_close, false, 0f) { controller.setDevicePower(singleDevice, false) })
            }
            else -> {
                powerRow.addView(TextView(activity).apply {
                    text = activity.getString(R.string.lights_turn_on)
                    textSize = 14f
                    gravity = Gravity.CENTER
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(theme.pillLabelText)
                    setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
                    SmartHomeUi.attachLeadingIcon(this, R.drawable.ic_power, dp(16f), theme.pillLabelText, dp(6f))
                    background = GradientDrawable().apply {
                        cornerRadius = 10f * d
                        setColor(ColorUtil.mix(theme.surfaceBg, accent, 0.25f))
                        setStroke(dp(1f), ColorUtil.mix(theme.surfaceBg, accent, 0.55f))
                    }
                    isClickable = true
                    isFocusable = true
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).also { it.marginEnd = dp(8f) }
                    setOnClickListener {
                        it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                        controller.setDevicesPower(currentTargets, true)
                    }
                })
                powerRow.addView(TextView(activity).apply {
                    text = activity.getString(R.string.lights_turn_off)
                    textSize = 14f
                    gravity = Gravity.CENTER
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(theme.secondaryText)
                    setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
                    SmartHomeUi.attachLeadingIcon(this, R.drawable.ic_power, dp(16f), ColorUtil.withAlpha(theme.secondaryText, 0x99), dp(6f))
                    background = GradientDrawable().apply {
                        cornerRadius = 10f * d; setColor(theme.windowBg); setStroke(dp(1f), theme.btnGhostBorder)
                    }
                    isClickable = true
                    isFocusable = true
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                    setOnClickListener {
                        it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                        controller.setDevicesPower(currentTargets, false)
                    }
                })
            }
        }
        root.addView(powerRow)
    }

    // Cover Position / Fan Speed slider (single blind or fan)
    if (singleDevice != null && (singleDevice.supports(SmartCapability.POSITION) || singleDevice.supports(SmartCapability.FAN_SPEED))) {
        val isBlind = singleDevice.kind == SmartDeviceKind.BLIND
        var livePos = (firstState?.position ?: 100).coerceIn(0, 100)
        val posValue = TextView(activity).apply {
            text = "$livePos%"
            textSize = 12f
            setTextColor(theme.secondaryText)
        }
        root.addView(labeledSliderHeader(
            activity.getString(if (isBlind) R.string.ha_position_label else R.string.ha_fan_speed_label),
            posValue,
            theme,
        ))
        root.addView(SeekBar(activity).apply {
            max = 100
            progress = livePos
            progressTintList = ColorStateList.valueOf(SmartHomeUi.mutedTrackColor(activity, theme))
            thumbTintList = ColorStateList.valueOf(SmartHomeUi.mutedThumbColor(activity, theme))
            progressBackgroundTintList = ColorStateList.valueOf(theme.switchTrackOff)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).also { it.bottomMargin = dp(14f) }
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    livePos = progress.coerceIn(0, 100)
                    posValue.text = "$livePos%"
                    if (fromUser) controller.setDevicePosition(singleDevice, livePos, "sheet:$key", immediate = false)
                }
                override fun onStopTrackingTouch(seekBar: SeekBar?) {
                    livePos = (seekBar?.progress ?: 0).coerceIn(0, 100)
                    controller.setDevicePosition(singleDevice, livePos, "sheet:$key", immediate = true)
                }
            })
        })
    }

    // Climate Thermostat controls (Target Temp stepper + HVAC Mode selector)
    if (singleDevice != null && singleDevice.supports(SmartCapability.CLIMATE)) {
        val st = firstState ?: SmartDeviceState(online = true)
        var liveTarget = (st.targetTemp ?: st.currentTemp ?: ((st.minTemp + st.maxTemp) / 2f)).coerceIn(st.minTemp, st.maxTemp)
        val tempReadout = TextView(activity).apply {
            text = SmartHomeUi.formatTemp(liveTarget, st.tempUnit)
            textSize = 18f
            setTypeface(null, Typeface.BOLD)
            setTextColor(theme.primaryText)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        root.addView(TextView(activity).apply {
            text = activity.getString(R.string.ha_climate_target_label)
            isAllCaps = true
            textSize = 11f
            letterSpacing = 0.06f
            setTypeface(null, Typeface.BOLD)
            setTextColor(theme.sectionLabel)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).also { it.bottomMargin = dp(8f) }
        })
        val stepRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).also { it.bottomMargin = dp(14f) }
        }
        fun stepBtn(symbol: String, delta: Float) = TextView(activity).apply {
            text = symbol
            textSize = 20f
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            setTextColor(theme.primaryText)
            background = GradientDrawable().apply {
                cornerRadius = 10f * d
                setColor(theme.windowBg)
                setStroke(dp(1f), theme.btnGhostBorder)
            }
            isClickable = true
            isFocusable = true
            layoutParams = LinearLayout.LayoutParams(dp(56f), dp(42f))
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                liveTarget = (liveTarget + delta).coerceIn(st.minTemp, st.maxTemp)
                tempReadout.text = SmartHomeUi.formatTemp(liveTarget, st.tempUnit)
                controller.setClimateTargetTemp(singleDevice, liveTarget)
            }
        }
        stepRow.addView(stepBtn("−", -st.tempStep))
        stepRow.addView(tempReadout)
        stepRow.addView(stepBtn("+", st.tempStep))
        root.addView(stepRow)

        val modes = st.hvacModes.ifEmpty { listOf("off", "heat", "cool", "auto") }
        var activeMode = st.hvacMode.ifEmpty { "off" }
        root.addView(TextView(activity).apply {
            text = activity.getString(R.string.ha_climate_mode_label)
            isAllCaps = true
            textSize = 11f
            letterSpacing = 0.06f
            setTypeface(null, Typeface.BOLD)
            setTextColor(theme.sectionLabel)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).also { it.bottomMargin = dp(8f) }
        })
        val modeWrap = WrapLayout(activity).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).also { it.bottomMargin = dp(14f) }
        }
        val modeChips = ArrayList<Pair<String, TextView>>()
        fun styleModeChips() {
            modeChips.forEach { (m, tv) ->
                val sel = m == activeMode
                val modeTint = when (m) {
                    "heat" -> SmartHomeUi.HEAT_ORANGE
                    "cool" -> SmartHomeUi.COOL_BLUE
                    else -> accent
                }
                tv.setTextColor(if (sel) theme.pillLabelText else theme.secondaryText)
                tv.background = GradientDrawable().apply {
                    cornerRadius = 10f * d
                    setColor(if (sel) ColorUtil.mix(theme.surfaceBg, modeTint, 0.28f) else theme.windowBg)
                    setStroke(dp(1f), if (sel) ColorUtil.mix(theme.surfaceBg, modeTint, 0.65f) else theme.btnGhostBorder)
                }
            }
        }
        for (m in modes) {
            val chip = TextView(activity).apply {
                text = SmartHomeUi.hvacModeLabel(activity, m)
                textSize = 13f
                setTypeface(null, Typeface.BOLD)
                setPadding(dp(14f), dp(8f), dp(14f), dp(8f))
                isClickable = true
                isFocusable = true
                layoutParams = ViewGroup.MarginLayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { marginEnd = dp(8f); bottomMargin = dp(8f) }
                setOnClickListener {
                    it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    activeMode = m
                    styleModeChips()
                    controller.setClimateHvacMode(singleDevice, m)
                }
            }
            modeChips.add(m to chip)
            modeWrap.addView(chip)
        }
        styleModeChips()
        root.addView(modeWrap)
    }

    var liveBright = (firstState?.brightness ?: 100).coerceIn(1, 100)
    var liveCt = (firstState?.colorTemp ?: 4000).coerceIn(YeelightProto.MIN_COLOR_TEMP, YeelightProto.MAX_COLOR_TEMP)

    // Brightness slider
    if (currentTargets.any { it.supports(SmartCapability.BRIGHTNESS) }) {
        val brightValue = TextView(activity).apply {
            text = "$liveBright%"
            textSize = 12f
            setTextColor(theme.secondaryText)
        }
        root.addView(labeledSliderHeader(activity.getString(R.string.right_pill_brightness), brightValue, theme))
        root.addView(SeekBar(activity).apply {
            max = 99
            progress = liveBright - 1
            progressTintList = ColorStateList.valueOf(SmartHomeUi.mutedTrackColor(activity, theme))
            thumbTintList = ColorStateList.valueOf(SmartHomeUi.mutedThumbColor(activity, theme))
            progressBackgroundTintList = ColorStateList.valueOf(theme.switchTrackOff)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).also { it.bottomMargin = dp(14f) }
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    liveBright = (progress + 1).coerceIn(1, 100)
                    brightValue.text = "$liveBright%"
                    if (fromUser) controller.setDevicesBrightness(currentTargets, liveBright, "sheet:$key", immediate = false)
                }
                override fun onStopTrackingTouch(seekBar: SeekBar?) {
                    liveBright = ((seekBar?.progress ?: 99) + 1).coerceIn(1, 100)
                    controller.setDevicesBrightness(currentTargets, liveBright, "sheet:$key", immediate = true)
                }
            })
        })
    }

    // Color Temperature slider (Warm 1700K <-> Cool 6500K)
    if (currentTargets.any { it.supports(SmartCapability.COLOR_TEMP) }) {
        val minCt = currentTargets.minOf { it.minColorTemp }
        val maxCt = currentTargets.maxOf { it.maxColorTemp }.coerceAtLeast(minCt + 100)
        liveCt = liveCt.coerceIn(minCt, maxCt)
        val ctValue = TextView(activity).apply {
            text = "${liveCt}K"
            textSize = 12f
            setTextColor(theme.secondaryText)
        }
        root.addView(labeledSliderHeader(activity.getString(R.string.lights_section_warmth), ctValue, theme))
        root.addView(SeekBar(activity).apply {
            max = (maxCt - minCt) / 100
            progress = (liveCt - minCt) / 100
            progressTintList = ColorStateList.valueOf(SmartHomeUi.mutedTempTrackColor(theme))
            thumbTintList = ColorStateList.valueOf(SmartHomeUi.mutedThumbColor(activity, theme))
            progressBackgroundTintList = ColorStateList.valueOf(theme.switchTrackOff)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).also { it.bottomMargin = dp(14f) }
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    liveCt = (minCt + progress * 100).coerceIn(minCt, maxCt)
                    ctValue.text = "${liveCt}K"
                    if (fromUser) controller.setDevicesColorTemp(currentTargets, liveCt, "sheet:$key", immediate = false)
                }
                override fun onStopTrackingTouch(seekBar: SeekBar?) {
                    liveCt = (minCt + (seekBar?.progress ?: 0) * 100).coerceIn(minCt, maxCt)
                    controller.setDevicesColorTemp(currentTargets, liveCt, "sheet:$key", immediate = true)
                }
            })
        })
    }

    // Color Swatches (for RGB-capable bulbs)
    if (currentTargets.any { it.supports(SmartCapability.COLOR_RGB) }) {
        root.addView(TextView(activity).apply {
            text = activity.getString(R.string.lights_section_color)
            isAllCaps = true
            textSize = 11f
            letterSpacing = 0.06f
            setTypeface(null, Typeface.BOLD)
            setTextColor(theme.sectionLabel)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).also { it.bottomMargin = dp(8f) }
        })
        val wrap = WrapLayout(activity).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).also { it.bottomMargin = dp(14f) }
        }
        for ((swatchName, rgb24) in SmartScene.COLOR_SWATCHES) {
            val fullColor = 0xFF000000.toInt() or rgb24
            wrap.addView(View(activity).apply {
                contentDescription = swatchName
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(fullColor)
                    setStroke(dp(1.5f), ColorUtil.withAlpha(theme.primaryText, 0x35))
                }
                isClickable = true
                isFocusable = true
                layoutParams = ViewGroup.MarginLayoutParams(dp(34f), dp(34f)).apply {
                    marginEnd = dp(8f)
                    bottomMargin = dp(8f)
                }
                setOnClickListener {
                    it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    controller.setDevicesRgb(currentTargets, rgb24)
                }
            })
        }
        root.addView(wrap)
    }

    // Editable presets strip inside the sheet (only relevant when at least one light is targeted)
    if (currentTargets.any { it.kind == SmartDeviceKind.LIGHT }) {
        val presetWrap = WrapLayout(activity).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).also { it.bottomMargin = dp(14f) }
        }
        lateinit var populateSheetPresets: () -> Unit

        val presetsHeader = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).also { it.bottomMargin = dp(6f) }
        }
        presetsHeader.addView(TextView(activity).apply {
            text = activity.getString(R.string.lights_section_presets_hint)
            isAllCaps = true
            textSize = 11f
            letterSpacing = 0.06f
            setTypeface(null, Typeface.BOLD)
            setTextColor(theme.sectionLabel)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        presetsHeader.addView(TextView(activity).apply {
            text = activity.getString(R.string.lights_manage)
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            setTextColor(accent)
            setPadding(dp(8f), dp(2f), 0, dp(2f))
            isClickable = true
            isFocusable = true
            setOnClickListener {
                showManagePresetsDialog(activity, prefs, profileId) {
                    structureDirty = true
                    populateSheetPresets()
                }
            }
        })
        root.addView(presetsHeader)

        populateSheetPresets = {
            presetWrap.removeAllViews()
            val scenes = SmartHomeStore.loadScenes(prefs, profileId)
            for (scene in scenes) {
                presetWrap.addView(TextView(activity).apply {
                    text = scene.name
                    textSize = 12f
                    setTypeface(null, Typeface.BOLD)
                    gravity = Gravity.CENTER
                    setTextColor(theme.primaryText)
                    setPadding(dp(11f), dp(7f), dp(11f), dp(7f))
                    background = GradientDrawable().apply {
                        cornerRadius = 10f * d
                        setColor(theme.windowBg)
                        setStroke(dp(1f), theme.btnGhostBorder)
                    }
                    isClickable = true
                    isFocusable = true
                    layoutParams = ViewGroup.MarginLayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    ).apply {
                        marginEnd = dp(6f)
                        bottomMargin = dp(6f)
                    }
                    setOnClickListener {
                        it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                        controller.applyScene(scene, currentTargets)
                    }
                    setOnLongClickListener {
                        it.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                        showPresetEditorDialog(
                            activity = activity,
                            prefs = prefs,
                            profileId = profileId,
                            existing = scene,
                            previewController = controller,
                            previewTargets = currentTargets,
                            onSaved = {
                                structureDirty = true
                                populateSheetPresets()
                            },
                        )
                        true
                    }
                })
            }
            presetWrap.addView(TextView(activity).apply {
                text = activity.getString(R.string.lights_save_preset)
                textSize = 12f
                setTypeface(null, Typeface.BOLD)
                setTextColor(accent)
                setPadding(dp(11f), dp(7f), dp(11f), dp(7f))
                background = GradientDrawable().apply {
                    cornerRadius = 10f * d
                    setColor(ColorUtil.withAlpha(theme.windowBg, 0x80))
                    setStroke(dp(1f), theme.btnGhostBorder)
                }
                isClickable = true
                isFocusable = true
                layoutParams = ViewGroup.MarginLayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { bottomMargin = dp(6f) }
                setOnClickListener {
                    showPresetEditorDialog(
                        activity = activity,
                        prefs = prefs,
                        profileId = profileId,
                        existing = null,
                        initialBrightness = liveBright,
                        initialColorTemp = liveCt,
                        previewController = controller,
                        previewTargets = currentTargets,
                        onSaved = {
                            structureDirty = true
                            populateSheetPresets()
                        },
                    )
                }
            })
        }
        populateSheetPresets()
        root.addView(presetWrap)
    }

    // For Groups: inline member checkboxes right in the same sheet
    if (group != null) {
        val allDevices = controller.devices()
        if (allDevices.isNotEmpty()) {
            root.addView(TextView(activity).apply {
                text = activity.getString(R.string.lights_section_in_group)
                isAllCaps = true
                textSize = 11f
                letterSpacing = 0.06f
                setTypeface(null, Typeface.BOLD)
                setTextColor(theme.sectionLabel)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).also { it.bottomMargin = dp(4f) }
            })
            val selectedIds = LinkedHashSet<String>(group.deviceIds)
            allDevices.forEach { dev ->
                root.addView(CheckBox(activity).apply {
                    text = dev.name
                    textSize = 14f
                    setTextColor(theme.primaryText)
                    buttonTintList = ColorStateList.valueOf(accent)
                    isChecked = dev.id in selectedIds
                    setPadding(dp(6f), dp(4f), dp(6f), dp(4f))
                    setOnCheckedChangeListener { _, checked ->
                        if (checked) {
                            selectedIds.add(dev.id)
                            SmartHomeStore.addDeviceToGroup(prefs, profileId, group.id, dev.id)
                        } else {
                            selectedIds.remove(dev.id)
                            SmartHomeStore.removeDeviceFromGroup(prefs, profileId, group.id, dev.id)
                        }
                        currentTargets.clear()
                        currentTargets.addAll(allDevices.filter { it.id in selectedIds })
                        subtitleView.text = activity.resources.getQuantityString(
                            R.plurals.lights_rename_group_sub,
                            currentTargets.size,
                            currentTargets.size,
                        )
                        structureDirty = true
                    }
                })
            }
        }
    }

    val manageRow = LinearLayout(activity).apply {
        orientation = LinearLayout.HORIZONTAL
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).also { it.topMargin = dp(12f) }
    }
    if (group != null) {
        manageRow.addView(Button(activity).apply {
            text = activity.getString(R.string.lights_delete_group)
            isAllCaps = false
            setTextColor(ColorUtil.dangerText(theme.surfaceBg))
            background = GradientDrawable().apply {
                cornerRadius = 10f * d; setColor(0); setStroke(dp(1f), theme.btnGhostBorder)
            }
            layoutParams = LinearLayout.LayoutParams(0, dp(42f), 1f).also { it.marginEnd = dp(8f) }
            setOnClickListener {
                activity.showWarningSheet(
                    chipText = activity.getString(R.string.lights_delete_group),
                    title = activity.getString(R.string.lights_delete_group),
                    body = activity.getString(R.string.lights_confirm_delete_group_fmt, group.name),
                    buttonText = activity.getString(R.string.common_delete),
                    cancelClosesScreen = false,
                    onAccept = {
                        SmartHomeStore.removeGroup(prefs, profileId, group.id)
                        structureDirty = true
                        if (dialog.isShowing) dialog.dismiss()
                    },
                )
            }
        })
    } else if (currentTargets.size == 1) {
        val dev = currentTargets[0]
        manageRow.addView(Button(activity).apply {
            text = activity.getString(R.string.lights_remove_light)
            isAllCaps = false
            setTextColor(ColorUtil.dangerText(theme.surfaceBg))
            background = GradientDrawable().apply {
                cornerRadius = 10f * d; setColor(0); setStroke(dp(1f), theme.btnGhostBorder)
            }
            layoutParams = LinearLayout.LayoutParams(0, dp(42f), 1f).also { it.marginEnd = dp(8f) }
            setOnClickListener {
                activity.showWarningSheet(
                    chipText = activity.getString(R.string.lights_remove_light),
                    title = activity.getString(R.string.lights_remove_light),
                    body = activity.getString(R.string.lights_confirm_remove_light_fmt, dev.name),
                    buttonText = activity.getString(R.string.common_remove),
                    cancelClosesScreen = false,
                    onAccept = {
                        SmartHomeStore.removeDevice(prefs, profileId, dev.id)
                        structureDirty = true
                        if (dialog.isShowing) dialog.dismiss()
                    },
                )
            }
        })
    }
    manageRow.addView(Button(activity).apply {
        text = activity.getString(R.string.common_done)
        isAllCaps = false
        setTypeface(null, Typeface.BOLD)
        setTextColor(accentFg)
        background = GradientDrawable().apply { cornerRadius = 10f * d; setColor(accent) }
        layoutParams = LinearLayout.LayoutParams(0, dp(42f), 1f)
        setOnClickListener {
            persistNameNow()
            dialog.dismiss()
        }
    })
    root.addView(manageRow)

    dialog.setOnDismissListener {
        persistNameNow()
        if (structureDirty) onStructureChanged()
    }

    dialog.setContentView(scroll)
    dialog.window?.apply {
        setBackgroundDrawable(GradientDrawable().apply { cornerRadius = 18f * d; setColor(theme.surfaceBg) })
        setLayout((activity.resources.displayMetrics.widthPixels * 0.92f).toInt(), WindowManager.LayoutParams.WRAP_CONTENT)
        clearFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM)
        setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
    }
    if (activity.isAlive()) {
        UiKit.bindDestroyAutoDismiss(dialog)
        dialog.show()
    }
}

