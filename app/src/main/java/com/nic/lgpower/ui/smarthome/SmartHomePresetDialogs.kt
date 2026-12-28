package com.nic.lgpower.ui.smarthome

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.SharedPreferences
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import com.nic.lgpower.R
import com.nic.lgpower.devices.smarthome.*
import com.nic.lgpower.ui.theme.ColorUtil
import com.nic.lgpower.ui.theme.ThemeConfig
import com.nic.lgpower.ui.theme.ThemeManager
import com.nic.lgpower.ui.views.UiKit
import com.nic.lgpower.ui.views.WrapLayout
import com.nic.lgpower.ui.views.isAlive
import com.nic.lgpower.ui.views.showWarningSheet

// ── Unified Single-Sheet Lighting Presets Manager & Inline Editor (no stacked dialogs) ──

@Suppress("DEPRECATION")
fun SmartHomeUi.showManagePresetsDialog(
    activity: Activity,
    prefs: SharedPreferences,
    profileId: String,
    initialBrightness: Int = 80,
    initialColorTemp: Int = 3500,
    previewController: SmartHomeController? = null,
    previewTargets: List<SmartDevice> = emptyList(),
    onChanged: () -> Unit,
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

    // Header: "Lighting Presets" + "+ New" action (consistent with GROUPS + Group / DEVICES + Add)
    val headerRow = LinearLayout(activity).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).also { it.bottomMargin = dp(12f) }
    }
    headerRow.addView(TextView(activity).apply {
        text = activity.getString(R.string.lights_presets_title)
        textSize = 19f
        setTypeface(null, Typeface.BOLD)
        setTextColor(theme.primaryText)
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
    })
    val newHeaderBtn = TextView(activity).apply {
        text = activity.getString(R.string.lights_preset_new_chip)
        textSize = 13f
        setTypeface(null, Typeface.BOLD)
        setTextColor(accent)
        setPadding(dp(10f), dp(6f), dp(4f), dp(6f))
        isClickable = true
        isFocusable = true
    }
    headerRow.addView(newHeaderBtn)
    root.addView(headerRow)

    // Selectable preset pills strip (tap any preset to edit it inline below — zero stacked popups)
    val pillsWrap = WrapLayout(activity).apply {
        hGapPx = dp(6f)
        vGapPx = dp(6f)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).also { it.bottomMargin = dp(12f) }
    }
    root.addView(pillsWrap)

    // Inline editor card
    val editorCard = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(14f), dp(14f), dp(14f), dp(14f))
        background = GradientDrawable().apply {
            cornerRadius = 14f * d
            setColor(theme.windowBg)
            setStroke(dp(1f), theme.divider)
        }
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).also { it.bottomMargin = dp(12f) }
    }
    root.addView(editorCard)

    var selectedId: String? = SmartHomeStore.loadScenes(prefs, profileId).firstOrNull()?.id

    lateinit var rebuildPillsAndEditor: () -> Unit

    fun loadEditor(existing: SmartScene?) {
        editorCard.removeAllViews()
        val defaultName = existing?.name ?: SmartHomeStore.nextDefaultSceneName(prefs, profileId)
        var chosenBright = (existing?.brightness ?: initialBrightness).coerceIn(1, 100)
        var chosenCt = (existing?.colorTemp ?: initialColorTemp).coerceIn(YeelightProto.MIN_COLOR_TEMP, YeelightProto.MAX_COLOR_TEMP)
        var chosenRgb: Int? = existing?.rgb
        var useRgbMode = chosenRgb != null

        editorCard.addView(TextView(activity).apply {
            text = activity.getString(if (existing == null) R.string.lights_preset_new_title else R.string.lights_preset_edit_title)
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

        // Name field (clean surfaceBg contrast inside the windowBg card)
        val nameField = createImmediateKeyboardEditText(
            activity = activity,
            initialText = defaultName,
            hintText = activity.getString(R.string.lights_preset_name_hint),
            theme = theme,
            d = d,
            titleStyle = false,
        ).apply {
            setTypeface(null, Typeface.BOLD)
            background = GradientDrawable().apply {
                cornerRadius = 10f * d
                setColor(theme.surfaceBg)
                setStroke(dp(1f), theme.btnGhostBorder)
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).also { it.bottomMargin = dp(12f) }
        }
        editorCard.addView(nameField)

        // Brightness slider
        val brightValue = TextView(activity).apply {
            text = "$chosenBright%"
            textSize = 12f
            setTextColor(theme.secondaryText)
        }
        editorCard.addView(labeledSliderHeader(activity.getString(R.string.right_pill_brightness), brightValue, theme))
        editorCard.addView(SeekBar(activity).apply {
            max = 99
            progress = chosenBright - 1
            progressTintList = ColorStateList.valueOf(SmartHomeUi.mutedTrackColor(activity, theme))
            thumbTintList = ColorStateList.valueOf(SmartHomeUi.mutedThumbColor(activity, theme))
            progressBackgroundTintList = ColorStateList.valueOf(theme.switchTrackOff)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).also { it.bottomMargin = dp(12f) }
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    chosenBright = (progress + 1).coerceIn(1, 100)
                    brightValue.text = "$chosenBright%"
                    if (fromUser && previewController != null && previewTargets.isNotEmpty()) {
                        previewController.setDevicesBrightness(previewTargets, chosenBright, "preset_b", immediate = false)
                    }
                }
                override fun onStopTrackingTouch(seekBar: SeekBar?) {
                    if (previewController != null && previewTargets.isNotEmpty()) {
                        previewController.setDevicesBrightness(previewTargets, chosenBright, "preset_b", immediate = true)
                    }
                }
            })
        })

        // Subtle segmented mode toggle matching the app's OLED theme (White Temp | Color)
        val modeRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).also { it.bottomMargin = dp(12f) }
        }
        val btnWhiteMode = TextView(activity).apply {
            text = activity.getString(R.string.lights_white_temp)
            textSize = 12.5f
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(dp(10f), dp(8f), dp(10f), dp(8f))
            isClickable = true
            isFocusable = true
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).also {
                it.marginEnd = dp(6f)
            }
        }
        val btnColorMode = TextView(activity).apply {
            text = activity.getString(R.string.lights_color_rgb)
            textSize = 12.5f
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(dp(10f), dp(8f), dp(10f), dp(8f))
            isClickable = true
            isFocusable = true
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        modeRow.addView(btnWhiteMode)
        modeRow.addView(btnColorMode)
        editorCard.addView(modeRow)

        // White Temp section (slim spectrum track + live swatch preview)
        val whiteContainer = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).also { it.bottomMargin = dp(12f) }
        }
        val ctBadge = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).also { it.marginStart = dp(8f) }
        }
        val ctSwatch = View(activity).apply {
            layoutParams = LinearLayout.LayoutParams(dp(10f), dp(10f)).also { it.marginEnd = dp(6f) }
        }
        val ctValue = TextView(activity).apply {
            text = "${SmartHomeUi.kelvinLabel(activity, chosenCt)} · ${chosenCt}K"
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            setTextColor(theme.primaryText)
        }
        SmartHomeUi.updateKelvinSwatch(ctSwatch, chosenCt, d, theme)
        ctBadge.addView(ctSwatch)
        ctBadge.addView(ctValue)
        val ctHeader = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).also { it.bottomMargin = dp(4f) }
        }
        ctHeader.addView(TextView(activity).apply {
            text = activity.getString(R.string.lights_section_color_temp)
            isAllCaps = true
            textSize = 11f
            letterSpacing = 0.06f
            setTypeface(null, Typeface.BOLD)
            setTextColor(theme.sectionLabel)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        ctHeader.addView(ctBadge)
        whiteContainer.addView(ctHeader)

        whiteContainer.addView(SeekBar(activity).apply {
            val minCt = YeelightProto.MIN_COLOR_TEMP
            val maxCt = YeelightProto.MAX_COLOR_TEMP
            max = (maxCt - minCt) / 100
            progress = (chosenCt - minCt) / 100
            SmartHomeUi.styleColorTempSeekBar(this, minCt, maxCt, chosenCt, d, theme)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    chosenCt = (minCt + progress * 100).coerceIn(minCt, maxCt)
                    ctValue.text = "${SmartHomeUi.kelvinLabel(activity, chosenCt)} · ${chosenCt}K"
                    SmartHomeUi.updateColorTempThumb(this@apply, chosenCt, d, theme)
                    SmartHomeUi.updateKelvinSwatch(ctSwatch, chosenCt, d, theme)
                    if (fromUser && previewController != null && previewTargets.isNotEmpty()) {
                        previewController.setDevicesColorTemp(previewTargets, chosenCt, "preset_ct", immediate = false)
                    }
                }
                override fun onStopTrackingTouch(seekBar: SeekBar?) {
                    if (previewController != null && previewTargets.isNotEmpty()) {
                        previewController.setDevicesColorTemp(previewTargets, chosenCt, "preset_ct", immediate = true)
                    }
                }
            })
        })
        editorCard.addView(whiteContainer)

        // RGB Swatches section
        val rgbContainer = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).also { it.bottomMargin = dp(12f) }
        }
        val swatchViews = ArrayList<Pair<Int, View>>()
        val wrap = WrapLayout(activity)
        for ((swatchName, rgb24) in SmartScene.COLOR_SWATCHES) {
            val sw = View(activity).apply {
                contentDescription = swatchName
                isClickable = true
                isFocusable = true
                layoutParams = ViewGroup.MarginLayoutParams(dp(34f), dp(34f)).apply {
                    marginEnd = dp(8f)
                    bottomMargin = dp(8f)
                }
            }
            swatchViews.add(rgb24 to sw)
            wrap.addView(sw)
        }
        rgbContainer.addView(wrap)
        editorCard.addView(rgbContainer)

        fun refreshSwatchSelection() {
            val selectedRgb = chosenRgb ?: SmartScene.COLOR_SWATCHES.first().second
            for ((rgb24, sw) in swatchViews) {
                val selected = rgb24 == selectedRgb
                sw.background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(0xFF000000.toInt() or rgb24)
                    setStroke(
                        dp(if (selected) 3f else 1.5f),
                        if (selected) theme.primaryText else ColorUtil.withAlpha(theme.primaryText, 0x35),
                    )
                }
            }
        }
        for ((rgb24, sw) in swatchViews) {
            sw.setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                chosenRgb = rgb24
                refreshSwatchSelection()
                if (previewController != null && previewTargets.isNotEmpty()) {
                    previewController.setDevicesRgb(previewTargets, rgb24)
                }
            }
        }

        fun styleSegBtn(btn: TextView, active: Boolean) {
            btn.setTextColor(if (active) theme.pillLabelText else theme.secondaryText)
            btn.background = GradientDrawable().apply {
                cornerRadius = 10f * d
                setColor(if (active) ColorUtil.mix(theme.surfaceBg, accent, 0.25f) else theme.surfaceBg)
                setStroke(dp(1f), if (active) ColorUtil.mix(theme.surfaceBg, accent, 0.60f) else theme.btnGhostBorder)
            }
        }
        fun refreshModeUi() {
            styleSegBtn(btnWhiteMode, !useRgbMode)
            styleSegBtn(btnColorMode, useRgbMode)
            whiteContainer.visibility = if (useRgbMode) View.GONE else View.VISIBLE
            rgbContainer.visibility = if (useRgbMode) View.VISIBLE else View.GONE
            if (useRgbMode) {
                if (chosenRgb == null) chosenRgb = SmartScene.COLOR_SWATCHES[2].second
                refreshSwatchSelection()
            }
        }
        btnWhiteMode.setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            useRgbMode = false
            refreshModeUi()
        }
        btnColorMode.setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            useRgbMode = true
            refreshModeUi()
        }
        refreshModeUi()

        // Inline Delete + Save row inside the editor card
        val actionRow = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
        if (existing != null) {
            actionRow.addView(Button(activity).apply {
                text = activity.getString(R.string.common_delete)
                isAllCaps = false
                setTextColor(ColorUtil.dangerText(theme.windowBg))
                background = GradientDrawable().apply {
                    cornerRadius = 10f * d; setColor(0); setStroke(dp(1f), theme.btnGhostBorder)
                }
                layoutParams = LinearLayout.LayoutParams(0, dp(40f), 1f).also { it.marginEnd = dp(8f) }
                setOnClickListener {
                    activity.showWarningSheet(
                        chipText = activity.getString(R.string.common_delete),
                        title = activity.getString(R.string.common_delete),
                        body = activity.getString(R.string.lights_confirm_delete_preset_fmt, existing.name),
                        buttonText = activity.getString(R.string.common_delete),
                        cancelClosesScreen = false,
                        onAccept = {
                            val remaining = SmartHomeStore.removeScene(prefs, profileId, existing.id)
                            selectedId = remaining.firstOrNull()?.id
                            onChanged()
                            rebuildPillsAndEditor()
                        },
                    )
                }
            })
        }
        actionRow.addView(Button(activity).apply {
            text = activity.getString(R.string.common_save)
            isAllCaps = false
            setTypeface(null, Typeface.BOLD)
            setTextColor(accentFg)
            background = GradientDrawable().apply { cornerRadius = 10f * d; setColor(accent) }
            layoutParams = LinearLayout.LayoutParams(0, dp(40f), 1f)
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                hideKeyboard(activity, nameField)
                val cleanName = nameField.text.toString().trim().ifEmpty { defaultName }
                val updated = SmartScene(
                    id = existing?.id.orEmpty(),
                    name = cleanName,
                    powerOn = true,
                    brightness = chosenBright,
                    colorTemp = if (useRgbMode) null else chosenCt,
                    rgb = if (useRgbMode) (chosenRgb ?: SmartScene.COLOR_SWATCHES[2].second) else null,
                )
                val savedList = SmartHomeStore.upsertScene(prefs, profileId, updated)
                selectedId = savedList.firstOrNull { s -> s.id == updated.id }?.id
                    ?: savedList.lastOrNull { s -> s.name == cleanName }?.id
                Toast.makeText(activity, activity.getString(R.string.lights_preset_saved_fmt, cleanName), Toast.LENGTH_SHORT).show()
                onChanged()
                rebuildPillsAndEditor()
            }
        })
        editorCard.addView(actionRow)
    }

    rebuildPillsAndEditor = {
        pillsWrap.removeAllViews()
        val scenes = SmartHomeStore.loadScenes(prefs, profileId)
        val selectedScene = selectedId?.let { id -> scenes.firstOrNull { it.id == id } }
        if (selectedId != null && selectedScene == null) {
            selectedId = scenes.firstOrNull()?.id
        }
        val activeScene = selectedId?.let { id -> scenes.firstOrNull { it.id == id } }

        for (scene in scenes) {
            val isSelected = scene.id == activeScene?.id
            val pill = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(11f), dp(7f), dp(11f), dp(7f))
                background = GradientDrawable().apply {
                    cornerRadius = 10f * d
                    setColor(if (isSelected) ColorUtil.mix(theme.surfaceBg, accent, 0.22f) else theme.windowBg)
                    setStroke(dp(1f), if (isSelected) accent else theme.btnGhostBorder)
                }
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    selectedId = scene.id
                    if (previewController != null && previewTargets.isNotEmpty()) {
                        previewController.applyScene(scene, previewTargets)
                    }
                    rebuildPillsAndEditor()
                }
            }
            val dotColor = when {
                scene.rgb != null -> 0xFF000000.toInt() or (scene.rgb and 0xFFFFFF)
                scene.colorTemp != null -> SmartHomeUi.kelvinToColor(scene.colorTemp)
                else -> SmartHomeUi.SOFT_BULB_WARM
            }
            pill.addView(View(activity).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(dotColor)
                }
                layoutParams = LinearLayout.LayoutParams(dp(8f), dp(8f)).also { it.marginEnd = dp(6f) }
            })
            pill.addView(TextView(activity).apply {
                text = scene.name
                textSize = 12.5f
                setTypeface(null, Typeface.BOLD)
                setTextColor(if (isSelected) theme.primaryText else theme.secondaryText)
            })
            pillsWrap.addView(pill)
        }

        // Show "+ New" pill highlight when creating a new preset
        if (selectedId == null) {
            pillsWrap.addView(TextView(activity).apply {
                text = activity.getString(R.string.lights_preset_new_chip)
                textSize = 12.5f
                setTypeface(null, Typeface.BOLD)
                setTextColor(theme.primaryText)
                setPadding(dp(11f), dp(7f), dp(11f), dp(7f))
                background = GradientDrawable().apply {
                    cornerRadius = 10f * d
                    setColor(ColorUtil.mix(theme.surfaceBg, accent, 0.22f))
                    setStroke(dp(1f), accent)
                }
            })
        }

        loadEditor(activeScene)
    }

    newHeaderBtn.setOnClickListener {
        it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        selectedId = null
        rebuildPillsAndEditor()
    }
    rebuildPillsAndEditor()

    // Footer: Reset Defaults + Done
    val bottomRow = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
    bottomRow.addView(Button(activity).apply {
        text = activity.getString(R.string.lights_reset_defaults)
        isAllCaps = false
        setTextColor(theme.secondaryText)
        background = GradientDrawable().apply {
            cornerRadius = 10f * d; setColor(0); setStroke(dp(1f), theme.btnGhostBorder)
        }
        layoutParams = LinearLayout.LayoutParams(0, dp(42f), 1f).also { it.marginEnd = dp(8f) }
        setOnClickListener {
            activity.showWarningSheet(
                chipText = activity.getString(R.string.lights_reset_defaults),
                title = activity.getString(R.string.lights_reset_defaults),
                body = activity.getString(R.string.lights_confirm_reset_presets),
                buttonText = activity.getString(R.string.common_reset),
                cancelClosesScreen = false,
                onAccept = {
                    val defaults = SmartHomeStore.resetDefaultScenes(prefs, profileId)
                    selectedId = defaults.firstOrNull()?.id
                    onChanged()
                    rebuildPillsAndEditor()
                },
            )
        }
    })
    bottomRow.addView(Button(activity).apply {
        text = activity.getString(R.string.common_done)
        isAllCaps = false
        setTypeface(null, Typeface.BOLD)
        setTextColor(theme.primaryText)
        background = GradientDrawable().apply {
            cornerRadius = 10f * d; setColor(theme.windowBg); setStroke(dp(1f), theme.btnGhostBorder)
        }
        layoutParams = LinearLayout.LayoutParams(0, dp(42f), 1f)
        setOnClickListener { dialog.dismiss() }
    })
    root.addView(bottomRow)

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


/** Creates an inline EditText that immediately shows the soft keyboard when tapped. */
internal fun createImmediateKeyboardEditText(
    activity: Activity,
    initialText: String,
    hintText: String,
    theme: ThemeConfig,
    d: Float,
    titleStyle: Boolean = false,
): EditText {
    fun dp(v: Float) = (v * d).toInt()
    return EditText(activity).apply {
        setText(initialText)
        hint = hintText
        textSize = if (titleStyle) 19f else 15f
        if (titleStyle) setTypeface(null, Typeface.BOLD)
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
        imeOptions = EditorInfo.IME_ACTION_DONE
        setSingleLine()
        setTextColor(theme.primaryText)
        setHintTextColor(ColorUtil.withAlpha(theme.secondaryText, 0x80))
        setPadding(dp(12f), dp(9f), dp(12f), dp(9f))
        background = GradientDrawable().apply {
            cornerRadius = 10f * d
            setColor(theme.windowBg)
            setStroke(dp(1f), theme.btnGhostBorder)
        }
        val openKeyboard: () -> Unit = {
            requestFocus()
            setSelection(text?.length ?: 0)
            post {
                val imm = activity.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
                imm?.showSoftInput(this, InputMethodManager.SHOW_IMPLICIT)
            }
        }
        setOnClickListener { openKeyboard() }
        setOnFocusChangeListener { _, hasFocus ->
            if (hasFocus) {
                setSelection(text?.length ?: 0)
                post {
                    val imm = activity.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
                    imm?.showSoftInput(this, InputMethodManager.SHOW_IMPLICIT)
                }
            }
        }
    }
}

internal fun hideKeyboard(activity: Activity, view: View) {
    val imm = activity.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
    imm?.hideSoftInputFromWindow(view.windowToken, 0)
}

internal fun labeledSliderHeader(label: String, valueView: TextView, theme: ThemeConfig): LinearLayout =
    LinearLayout(valueView.context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        addView(TextView(context).apply {
            text = label
            isAllCaps = true
            textSize = 11f
            letterSpacing = 0.06f
            setTypeface(null, Typeface.BOLD)
            setTextColor(theme.sectionLabel)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        addView(valueView)
    }
