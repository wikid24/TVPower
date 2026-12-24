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
import java.util.Locale


// ── Light Preset / Profile Editor Dialog (create, edit, live-preview, delete) ──

@Suppress("DEPRECATION")
fun SmartHomeUi.showPresetEditorDialog(
    activity: Activity,
    prefs: SharedPreferences,
    profileId: String,
    existing: SmartScene?,
    initialBrightness: Int = 80,
    initialColorTemp: Int = 3500,
    previewController: SmartHomeController? = null,
    previewTargets: List<SmartDevice> = emptyList(),
    onSaved: () -> Unit,
) {
    val theme = ThemeManager.getActiveTheme(activity)
    val accent = ThemeManager.getActiveAccentColor(activity) ?: theme.btnAccentBg
    val accentFg = ColorUtil.contrastText(accent)
    val d = activity.resources.displayMetrics.density
    fun dp(v: Float) = (v * d).toInt()

    val defaultName = existing?.name ?: SmartHomeStore.nextDefaultSceneName(prefs, profileId)
    var chosenBright = (existing?.brightness ?: initialBrightness).coerceIn(1, 100)
    var chosenCt = (existing?.colorTemp ?: initialColorTemp).coerceIn(YeelightProto.MIN_COLOR_TEMP, YeelightProto.MAX_COLOR_TEMP)
    var chosenRgb: Int? = existing?.rgb
    var useRgbMode = chosenRgb != null

    val dialog = Dialog(activity)
    dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)

    val scroll = ScrollView(activity).apply { isFillViewport = true }
    val root = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(20f), dp(18f), dp(20f), dp(20f))
        isFocusableInTouchMode = true
    }
    scroll.addView(root)

    root.addView(TextView(activity).apply {
        text = activity.getString(if (existing == null) R.string.lights_preset_new_title else R.string.lights_preset_edit_title)
        textSize = 13f
        letterSpacing = 0.05f
        setTypeface(null, Typeface.BOLD)
        setTextColor(theme.sectionLabel)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).also { it.bottomMargin = dp(8f) }
    })

    val nameField = createImmediateKeyboardEditText(
        activity = activity,
        initialText = defaultName,
        hintText = activity.getString(R.string.lights_preset_name_hint),
        theme = theme,
        d = d,
        titleStyle = true,
    ).apply {
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).also { it.bottomMargin = dp(14f) }
    }
    root.addView(nameField)

    // Brightness slider
    val brightValue = TextView(activity).apply {
        text = "$chosenBright%"
        textSize = 12f
        setTextColor(theme.secondaryText)
    }
    root.addView(labeledSliderHeader(activity.getString(R.string.right_pill_brightness), brightValue, theme))
    root.addView(SeekBar(activity).apply {
        max = 99
        progress = chosenBright - 1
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

    // Mode switcher: White Temp vs Color (RGB)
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
            it.marginEnd = dp(8f)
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
    root.addView(modeRow)

    // White Temp container
    val whiteContainer = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).also { it.bottomMargin = dp(14f) }
    }
    val ctValue = TextView(activity).apply {
        text = "${chosenCt}K"
        textSize = 12f
        setTextColor(theme.secondaryText)
    }
    whiteContainer.addView(labeledSliderHeader(activity.getString(R.string.lights_section_color_temp), ctValue, theme))
    whiteContainer.addView(SeekBar(activity).apply {
        val minCt = YeelightProto.MIN_COLOR_TEMP
        val maxCt = YeelightProto.MAX_COLOR_TEMP
        max = (maxCt - minCt) / 100
        progress = (chosenCt - minCt) / 100
        progressTintList = ColorStateList.valueOf(SmartHomeUi.mutedTempTrackColor(theme))
        thumbTintList = ColorStateList.valueOf(SmartHomeUi.mutedThumbColor(activity, theme))
        progressBackgroundTintList = ColorStateList.valueOf(theme.switchTrackOff)
        setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                chosenCt = (minCt + progress * 100).coerceIn(minCt, maxCt)
                ctValue.text = "${chosenCt}K"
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
    root.addView(whiteContainer)

    // RGB Swatches container
    val rgbContainer = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).also { it.bottomMargin = dp(14f) }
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
    root.addView(rgbContainer)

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

    fun refreshModeUi() {
        btnWhiteMode.setTextColor(if (!useRgbMode) accentFg else theme.secondaryText)
        btnWhiteMode.background = GradientDrawable().apply {
            cornerRadius = 10f * d
            setColor(if (!useRgbMode) accent else theme.windowBg)
            if (useRgbMode) setStroke(dp(1f), theme.btnGhostBorder)
        }
        btnColorMode.setTextColor(if (useRgbMode) accentFg else theme.secondaryText)
        btnColorMode.background = GradientDrawable().apply {
            cornerRadius = 10f * d
            setColor(if (useRgbMode) accent else theme.windowBg)
            if (!useRgbMode) setStroke(dp(1f), theme.btnGhostBorder)
        }
        whiteContainer.visibility = if (useRgbMode) View.GONE else View.VISIBLE
        rgbContainer.visibility = if (useRgbMode) View.VISIBLE else View.GONE
        if (useRgbMode) {
            if (chosenRgb == null) chosenRgb = SmartScene.COLOR_SWATCHES[2].second
            refreshSwatchSelection()
        }
    }
    btnWhiteMode.setOnClickListener { useRgbMode = false; refreshModeUi() }
    btnColorMode.setOnClickListener { useRgbMode = true; refreshModeUi() }
    refreshModeUi()

    val btnRow = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
    if (existing != null) {
        btnRow.addView(Button(activity).apply {
            text = activity.getString(R.string.common_delete)
            isAllCaps = false
            setTextColor(ColorUtil.dangerText(theme.surfaceBg))
            background = GradientDrawable().apply {
                cornerRadius = 10f * d; setColor(0); setStroke(dp(1f), theme.btnGhostBorder)
            }
            layoutParams = LinearLayout.LayoutParams(0, dp(42f), 1f).also { it.marginEnd = dp(8f) }
            setOnClickListener {
                activity.showWarningSheet(
                    chipText = activity.getString(R.string.common_delete),
                    title = activity.getString(R.string.common_delete),
                    body = activity.getString(R.string.lights_confirm_delete_preset_fmt, existing.name),
                    buttonText = activity.getString(R.string.common_delete),
                    cancelClosesScreen = false,
                    onAccept = {
                        SmartHomeStore.removeScene(prefs, profileId, existing.id)
                        onSaved()
                        if (dialog.isShowing) dialog.dismiss()
                    },
                )
            }
        })
    }
    btnRow.addView(Button(activity).apply {
        text = activity.getString(R.string.common_cancel)
        isAllCaps = false
        setTextColor(theme.secondaryText)
        background = GradientDrawable().apply {
            cornerRadius = 10f * d; setColor(0); setStroke(dp(1f), theme.btnGhostBorder)
        }
        layoutParams = LinearLayout.LayoutParams(0, dp(42f), 1f).also { it.marginEnd = dp(8f) }
        setOnClickListener { dialog.dismiss() }
    })
    btnRow.addView(Button(activity).apply {
        text = activity.getString(R.string.common_save)
        isAllCaps = false
        setTypeface(null, Typeface.BOLD)
        setTextColor(accentFg)
        background = GradientDrawable().apply { cornerRadius = 10f * d; setColor(accent) }
        layoutParams = LinearLayout.LayoutParams(0, dp(42f), 1f)
        setOnClickListener {
            val cleanName = nameField.text.toString().trim().ifEmpty { defaultName }
            val updated = SmartScene(
                id = existing?.id.orEmpty(),
                name = cleanName,
                powerOn = true,
                brightness = chosenBright,
                colorTemp = if (useRgbMode) null else chosenCt,
                rgb = if (useRgbMode) (chosenRgb ?: SmartScene.COLOR_SWATCHES[2].second) else null,
            )
            SmartHomeStore.upsertScene(prefs, profileId, updated)
            onSaved()
            dialog.dismiss()
        }
    })
    root.addView(btnRow)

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

// ── Manage All Light Presets Dialog (for Settings & Group Sheet) ─────────

fun SmartHomeUi.showManagePresetsDialog(
    activity: Activity,
    prefs: SharedPreferences,
    profileId: String,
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
        setPadding(dp(20f), dp(20f), dp(20f), dp(20f))
    }
    scroll.addView(root)

    root.addView(TextView(activity).apply {
        text = activity.getString(R.string.lights_presets_title)
        textSize = 19f
        setTypeface(null, Typeface.BOLD)
        setTextColor(theme.primaryText)
    })
    root.addView(TextView(activity).apply {
        text = activity.getString(R.string.lights_presets_sub)
        textSize = 12.5f
        setTextColor(theme.secondaryText)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).also {
            it.topMargin = dp(4f)
            it.bottomMargin = dp(14f)
        }
    })

    val listBox = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).also { it.bottomMargin = dp(14f) }
    }
    root.addView(listBox)

    fun rebuildList() {
        listBox.removeAllViews()
        val scenes = SmartHomeStore.loadScenes(prefs, profileId)
        if (scenes.isEmpty()) {
            listBox.addView(TextView(activity).apply {
                text = activity.getString(R.string.lights_presets_empty)
                textSize = 13f
                setTextColor(theme.secondaryText)
                setPadding(dp(4f), dp(8f), dp(4f), dp(8f))
            })
            return
        }
        scenes.forEachIndexed { idx, scene ->
            val row = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(12f), dp(11f), dp(12f), dp(11f))
                background = GradientDrawable().apply {
                    cornerRadius = 12f * d
                    setColor(theme.windowBg)
                    setStroke(dp(1f), theme.divider)
                }
                isClickable = true
                isFocusable = true
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).also { if (idx > 0) it.topMargin = dp(6f) }
                setOnClickListener {
                    showPresetEditorDialog(activity, prefs, profileId, existing = scene) {
                        rebuildList()
                        onChanged()
                    }
                }
            }
            if (scene.rgb != null) {
                row.addView(View(activity).apply {
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(0xFF000000.toInt() or (scene.rgb and 0xFFFFFF))
                    }
                    layoutParams = LinearLayout.LayoutParams(dp(12f), dp(12f)).also { it.marginEnd = dp(10f) }
                })
            }
            val info = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            info.addView(TextView(activity).apply {
                text = scene.name
                textSize = 14.5f
                setTypeface(null, Typeface.BOLD)
                setTextColor(theme.primaryText)
            })
            val spec = buildString {
                scene.brightness?.let { append("$it%") }
                if (scene.rgb != null) {
                    if (isNotEmpty()) append(" · ")
                    append(String.format(Locale.US, "#%06X", scene.rgb and 0xFFFFFF))
                } else if (scene.colorTemp != null) {
                    if (isNotEmpty()) append(" · ")
                    append("${scene.colorTemp}K")
                }
            }
            info.addView(TextView(activity).apply {
                text = spec.ifEmpty { activity.getString(R.string.lights_power_on) }
                textSize = 12f
                setTextColor(theme.secondaryText)
            })
            row.addView(info)
            row.addView(TextView(activity).apply {
                text = activity.getString(R.string.lights_edit_chevron)
                textSize = 12.5f
                setTypeface(null, Typeface.BOLD)
                setTextColor(accent)
            })
            listBox.addView(row)
        }
    }
    rebuildList()

    root.addView(Button(activity).apply {
        text = activity.getString(R.string.lights_new_preset_btn)
        isAllCaps = false
        setTypeface(null, Typeface.BOLD)
        setTextColor(accentFg)
        background = GradientDrawable().apply { cornerRadius = 10f * d; setColor(accent) }
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            dp(44f),
        ).also { it.bottomMargin = dp(8f) }
        setOnClickListener {
            showPresetEditorDialog(activity, prefs, profileId, existing = null) {
                rebuildList()
                onChanged()
            }
        }
    })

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
                    SmartHomeStore.resetDefaultScenes(prefs, profileId)
                    rebuildList()
                    onChanged()
                },
            )
        }
    })
    bottomRow.addView(Button(activity).apply {
        text = activity.getString(R.string.common_done)
        isAllCaps = false
        setTextColor(theme.primaryText)
        background = GradientDrawable().apply {
            cornerRadius = 10f * d; setColor(0); setStroke(dp(1f), theme.btnGhostBorder)
        }
        layoutParams = LinearLayout.LayoutParams(0, dp(42f), 1f)
        setOnClickListener { dialog.dismiss() }
    })
    root.addView(bottomRow)

    dialog.setContentView(scroll)
    dialog.window?.apply {
        setBackgroundDrawable(GradientDrawable().apply { cornerRadius = 18f * d; setColor(theme.surfaceBg) })
        setLayout((activity.resources.displayMetrics.widthPixels * 0.92f).toInt(), WindowManager.LayoutParams.WRAP_CONTENT)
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

