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
    val snap = controller.statesSnapshot()

    // Focused settings sheet: only controls NOT already exposed on the main card.
    // - Single Light: White Warmth (spectrum slider + live Kelvin preview) & RGB Color Swatches
    // - Group: RGB Color Swatches (only if group contains RGB-capable lights; Power/Bright/Temp/Blinds/Fan/Presets live on the Group card)
    // - Scene: "Managed in Home Assistant" info note
    // - All other devices (Blinds, Fans, Thermostats, Switches, Plugs): Rename + Remove (live controls live on the card)
    if (singleDevice?.kind == SmartDeviceKind.SCENE) {
        root.addView(TextView(activity).apply {
            text = activity.getString(R.string.ha_scene_managed_info)
            textSize = 12.5f
            setTextColor(theme.secondaryText)
            setLineSpacing(dp(2f).toFloat(), 1f)
            setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
            background = GradientDrawable().apply {
                cornerRadius = 10f * d
                setColor(theme.windowBg)
                setStroke(dp(1f), theme.divider)
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).also { it.bottomMargin = dp(14f) }
        })
    }

    // Single-light Color Temperature slider (Group cards already expose Temp inline)
    if (singleDevice != null && singleDevice.supports(SmartCapability.COLOR_TEMP)) {
        val minCt = singleDevice.minColorTemp
        val maxCt = singleDevice.maxColorTemp.coerceAtLeast(minCt + 100)
        var liveCt = (snap[singleDevice.id]?.colorTemp ?: 4000).coerceIn(minCt, maxCt)

        val ctBadge = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val ctSwatch = View(activity).apply {
            layoutParams = LinearLayout.LayoutParams(dp(11f), dp(11f)).also { it.marginEnd = dp(6f) }
        }
        val ctValue = TextView(activity).apply {
            text = "${SmartHomeUi.kelvinLabel(activity, liveCt)} · ${liveCt}K"
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            setTextColor(theme.primaryText)
        }
        SmartHomeUi.updateKelvinSwatch(ctSwatch, liveCt, d, theme)
        ctBadge.addView(ctSwatch)
        ctBadge.addView(ctValue)

        val ctHeader = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).also { it.bottomMargin = dp(6f) }
        }
        ctHeader.addView(TextView(activity).apply {
            text = activity.getString(R.string.lights_section_warmth)
            isAllCaps = true
            textSize = 11f
            letterSpacing = 0.06f
            setTypeface(null, Typeface.BOLD)
            setTextColor(theme.sectionLabel)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        ctHeader.addView(ctBadge)
        root.addView(ctHeader)

        val ctBar = SeekBar(activity).apply {
            max = (maxCt - minCt) / 100
            progress = (liveCt - minCt) / 100
            SmartHomeUi.styleColorTempSeekBar(this, minCt, maxCt, liveCt, d, theme)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).also { it.bottomMargin = dp(14f) }
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    liveCt = (minCt + progress * 100).coerceIn(minCt, maxCt)
                    ctValue.text = "${SmartHomeUi.kelvinLabel(activity, liveCt)} · ${liveCt}K"
                    SmartHomeUi.updateColorTempThumb(this@apply, liveCt, d, theme)
                    SmartHomeUi.updateKelvinSwatch(ctSwatch, liveCt, d, theme)
                    if (fromUser) {
                        controller.setDevicesColorTemp(listOf(singleDevice), liveCt, "sheet:$key", immediate = false)
                    }
                }
                override fun onStopTrackingTouch(seekBar: SeekBar?) {
                    liveCt = (minCt + (seekBar?.progress ?: 0) * 100).coerceIn(minCt, maxCt)
                    controller.setDevicesColorTemp(listOf(singleDevice), liveCt, "sheet:$key", immediate = true)
                }
            })
        }
        root.addView(ctBar)
    }

    // Color Swatches (for RGB-capable single lights or groups containing RGB-capable lights)
    val rgbTargets = currentTargets.filter { it.supports(SmartCapability.COLOR_RGB) }
    if (rgbTargets.isNotEmpty()) {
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
                    controller.setDevicesRgb(rgbTargets, rgb24)
                }
            })
        }
        root.addView(wrap)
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
        if (structureDirty && activity.isAlive()) onStructureChanged()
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

