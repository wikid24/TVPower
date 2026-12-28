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

// ── Reusable Scan & Add Lights Dialog ────────────────────────────────────

@Suppress("DEPRECATION")
fun SmartHomeUi.showScanAndAddDialog(
    activity: Activity,
    prefs: SharedPreferences,
    profileId: String,
    controller: SmartHomeController? = null,
    onSaved: () -> Unit,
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
        text = activity.getString(R.string.lights_add_title)
        textSize = 19f
        setTypeface(null, Typeface.BOLD)
        setTextColor(theme.primaryText)
    })
    root.addView(TextView(activity).apply {
        text = YeelightDriver.setupHint
        textSize = 12.5f
        setTextColor(theme.secondaryText)
        setLineSpacing(dp(2f).toFloat(), 1f)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).also {
            it.topMargin = dp(6f)
            it.bottomMargin = dp(14f)
        }
    })

    val statusRow = LinearLayout(activity).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).also { it.bottomMargin = dp(10f) }
    }
    val spinner = ProgressBar(activity).apply {
        layoutParams = LinearLayout.LayoutParams(dp(20f), dp(20f)).also { it.marginEnd = dp(10f) }
    }
    val statusText = TextView(activity).apply {
        text = activity.getString(R.string.lights_scanning_wifi)
        textSize = 13f
        setTextColor(theme.secondaryText)
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
    }
    val rescanBtn = TextView(activity).apply {
        text = activity.getString(R.string.lights_scan_again)
        textSize = 13f
        setTypeface(null, Typeface.BOLD)
        setTextColor(accent)
        visibility = View.GONE
        isClickable = true
        isFocusable = true
        setPadding(dp(8f), dp(4f), dp(4f), dp(4f))
    }
    statusRow.addView(spinner)
    statusRow.addView(statusText)
    statusRow.addView(rescanBtn)
    root.addView(statusRow)

    val resultsBox = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).also { it.bottomMargin = dp(14f) }
    }
    root.addView(resultsBox)

    root.addView(TextView(activity).apply {
        text = activity.getString(R.string.lights_add_by_ip_header)
        isAllCaps = true
        textSize = 11f
        letterSpacing = 0.06f
        setTypeface(null, Typeface.BOLD)
        setTextColor(theme.sectionLabel)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).also { it.bottomMargin = dp(6f) }
    })

    val manualRow = LinearLayout(activity).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    val ipField = EditText(activity).apply {
        hint = activity.getString(R.string.hint_ip_address)
        inputType = InputType.TYPE_CLASS_TEXT
        setSingleLine()
        setTextColor(theme.primaryText)
        setHintTextColor(ColorUtil.withAlpha(theme.secondaryText, 0x80))
        setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
        background = GradientDrawable().apply {
            cornerRadius = 10f * d
            setColor(theme.windowBg)
            setStroke(dp(1f), theme.btnGhostBorder)
        }
        layoutParams = LinearLayout.LayoutParams(0, dp(42f), 1f).also { it.marginEnd = dp(8f) }
    }
    val addIpBtn = Button(activity).apply {
        text = activity.getString(R.string.common_add)
        isAllCaps = false
        setTypeface(null, Typeface.BOLD)
        setTextColor(accentFg)
        background = GradientDrawable().apply { cornerRadius = 10f * d; setColor(accent) }
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(42f))
    }
    manualRow.addView(ipField)
    manualRow.addView(addIpBtn)
    root.addView(manualRow)

    // Home Assistant server bridge card
    val haCard = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(14f), dp(12f), dp(14f), dp(12f))
        background = GradientDrawable().apply {
            cornerRadius = 12f * d
            setColor(ColorUtil.mix(theme.surfaceBg, accent, 0.12f))
            setStroke(dp(1f), ColorUtil.mix(theme.surfaceBg, accent, 0.42f))
        }
        isClickable = true
        isFocusable = true
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).also { it.topMargin = dp(14f) }
        setOnClickListener {
            dialog.dismiss()
            SmartHomeUi.showHomeAssistantConnectDialog(
                activity = activity,
                prefs = prefs,
                profileId = profileId,
                controller = controller,
                onSaved = onSaved,
            )
        }
    }
    haCard.addView(TextView(activity).apply {
        text = activity.getString(R.string.ha_connect_btn)
        textSize = 14.5f
        setTypeface(null, Typeface.BOLD)
        setTextColor(accent)
    })
    haCard.addView(TextView(activity).apply {
        text = activity.getString(R.string.ha_connect_card_sub)
        textSize = 12f
        setTextColor(theme.secondaryText)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).also { it.topMargin = dp(3f) }
    })
    root.addView(haCard)

    root.addView(Button(activity).apply {
        text = activity.getString(R.string.common_done)
        isAllCaps = false
        setTextColor(theme.primaryText)
        background = GradientDrawable().apply {
            cornerRadius = 10f * d; setColor(0); setStroke(dp(1f), theme.btnGhostBorder)
        }
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            dp(44f),
        ).also { it.topMargin = dp(16f) }
        setOnClickListener { dialog.dismiss() }
    })

    fun runScan() {
        spinner.visibility = View.VISIBLE
        rescanBtn.visibility = View.GONE
        statusText.text = activity.getString(R.string.lights_scanning_wifi)
        resultsBox.removeAllViews()
        AppExecutors.io {
            val found = SmartDriverRegistry.discoverAll(activity, timeoutMs = 2400L)
            activity.runOnUiThread {
                if (!dialog.isShowing) return@runOnUiThread
                spinner.visibility = View.GONE
                rescanBtn.visibility = View.VISIBLE
                if (found.isEmpty()) {
                    statusText.text = activity.getString(R.string.lights_none_found_auto)
                    return@runOnUiThread
                }
                val existingIds = SmartHomeStore.loadDevices(prefs, profileId).map { it.id }.toSet()
                statusText.text = activity.resources.getQuantityString(R.plurals.lights_found_count, found.size, found.size)

                val unadded = found.filter { it.device.id !in existingIds }
                if (unadded.size >= 2) {
                    resultsBox.addView(Button(activity).apply {
                        text = activity.getString(R.string.lights_add_all_new_fmt, unadded.size)
                        isAllCaps = false
                        setTypeface(null, Typeface.BOLD)
                        setTextColor(accentFg)
                        background = GradientDrawable().apply { cornerRadius = 10f * d; setColor(accent) }
                        layoutParams = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            dp(42f),
                        ).also { it.bottomMargin = dp(10f) }
                        setOnClickListener {
                            SmartHomeStore.upsertDevices(prefs, profileId, unadded.map { it.device })
                            unadded.forEach { dvc ->
                                dvc.initialState?.let { controller?.seedState(dvc.device.id, it) }
                            }
                            onSaved()
                            Toast.makeText(activity, activity.resources.getQuantityString(R.plurals.lights_added_count, unadded.size, unadded.size), Toast.LENGTH_SHORT).show()
                            dialog.dismiss()
                        }
                    })
                }

                found.forEachIndexed { idx, item ->
                    val already = item.device.id in existingIds
                    val row = LinearLayout(activity).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
                        background = GradientDrawable().apply {
                            cornerRadius = 12f * d
                            setColor(theme.windowBg)
                            setStroke(dp(1f), theme.divider)
                        }
                        layoutParams = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT,
                        ).also { if (idx > 0) it.topMargin = dp(6f) }
                    }
                    val info = LinearLayout(activity).apply {
                        orientation = LinearLayout.VERTICAL
                        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                    }
                    info.addView(TextView(activity).apply {
                        text = item.device.name
                        textSize = 14.5f
                        setTypeface(null, Typeface.BOLD)
                        setTextColor(theme.primaryText)
                    })
                    val driverLabel = SmartDriverRegistry.byId(item.device.driverId)?.displayName ?: item.device.driverId
                    info.addView(TextView(activity).apply {
                        text = "$driverLabel · ${item.device.host}"
                        textSize = 12f
                        setTextColor(theme.secondaryText)
                    })
                    val actionBtn = TextView(activity).apply {
                        text = activity.getString(if (already) R.string.lights_added_badge else R.string.common_add)
                        textSize = 12.5f
                        setTypeface(null, Typeface.BOLD)
                        setTextColor(if (already) theme.secondaryText else accentFg)
                        setPadding(dp(12f), dp(6f), dp(12f), dp(6f))
                        background = GradientDrawable().apply {
                            cornerRadius = 10f * d
                            setColor(if (already) ColorUtil.withAlpha(theme.secondaryText, 0x22) else accent)
                        }
                        isClickable = !already
                        isFocusable = !already
                        if (!already) {
                            setOnClickListener {
                                SmartHomeStore.upsertDevice(prefs, profileId, item.device)
                                item.initialState?.let { st -> controller?.seedState(item.device.id, st) }
                                onSaved()
                                text = activity.getString(R.string.lights_added_badge)
                                setTextColor(theme.secondaryText)
                                background = GradientDrawable().apply {
                                    cornerRadius = 10f * d
                                    setColor(ColorUtil.withAlpha(theme.secondaryText, 0x22))
                                }
                                isClickable = false
                            }
                        }
                    }
                    row.addView(info)
                    row.addView(actionBtn)
                    resultsBox.addView(row)
                }
            }
        }
    }

    rescanBtn.setOnClickListener { runScan() }
    addIpBtn.setOnClickListener {
        val ip = ipField.text.toString().trim()
        if (!SmartHomeUi.IPV4_REGEX.matches(ip) || !YeelightProto.isPrivateIpv4(ip)) {
            ipField.error = activity.getString(R.string.lights_err_local_ipv4)
            return@setOnClickListener
        }
        addIpBtn.isEnabled = false
        addIpBtn.text = "…"
        AppExecutors.io {
            YeelightDriver.bindContext(activity)
            val probed = YeelightDriver.probeManual(ip)
            activity.runOnUiThread {
                if (!dialog.isShowing) return@runOnUiThread
                addIpBtn.isEnabled = true
                addIpBtn.text = activity.getString(R.string.common_add)
                if (probed != null) {
                    SmartHomeStore.upsertDevice(prefs, profileId, probed.device)
                    probed.initialState?.let { controller?.seedState(probed.device.id, it) }
                    onSaved()
                    Toast.makeText(activity, activity.getString(R.string.lights_added_name_fmt, probed.device.name), Toast.LENGTH_SHORT).show()
                    dialog.dismiss()
                } else {
                    ipField.error = activity.getString(R.string.lights_err_no_yeelight_fmt, ip)
                }
            }
        }
    }

    dialog.setContentView(scroll)
    dialog.window?.apply {
        setBackgroundDrawable(GradientDrawable().apply { cornerRadius = 18f * d; setColor(theme.surfaceBg) })
        setLayout((activity.resources.displayMetrics.widthPixels * 0.92f).toInt(), WindowManager.LayoutParams.WRAP_CONTENT)
        setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
    }
    if (activity.isAlive()) {
        UiKit.bindDestroyAutoDismiss(dialog)
        dialog.show()
        runScan()
    }
}

// ── Reusable Create / Edit Group Dialog (used from Settings; pre-fills default name) ──

@Suppress("DEPRECATION")
fun SmartHomeUi.showGroupEditorDialog(
    activity: Activity,
    prefs: SharedPreferences,
    profileId: String,
    existing: SmartGroup?,
    onSaved: () -> Unit,
) {
    val devices = SmartHomeStore.loadDevices(prefs, profileId)
    val theme = ThemeManager.getActiveTheme(activity)
    val accent = ThemeManager.getActiveAccentColor(activity) ?: theme.btnAccentBg
    val accentFg = ColorUtil.contrastText(accent)
    val d = activity.resources.displayMetrics.density
    fun dp(v: Float) = (v * d).toInt()

    val defaultName = existing?.name ?: SmartHomeStore.nextDefaultGroupName(prefs, profileId)

    val dialog = Dialog(activity)
    dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)

    val scroll = ScrollView(activity).apply { isFillViewport = true }
    val root = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(20f), dp(20f), dp(20f), dp(20f))
        isFocusableInTouchMode = true
    }
    scroll.addView(root)

    root.addView(TextView(activity).apply {
        text = activity.getString(if (existing == null) R.string.lights_group_new_title else R.string.lights_group_edit_title)
        textSize = 19f
        setTypeface(null, Typeface.BOLD)
        setTextColor(theme.primaryText)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).also { it.bottomMargin = dp(12f) }
    })

    val nameField = createImmediateKeyboardEditText(activity, defaultName, activity.getString(R.string.lights_group_name_hint), theme, d).apply {
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            dp(46f),
        ).also { it.bottomMargin = dp(14f) }
    }
    root.addView(nameField)

    val selectedIds = LinkedHashSet<String>(existing?.deviceIds ?: emptyList())
    if (devices.isNotEmpty()) {
        root.addView(TextView(activity).apply {
            text = activity.getString(R.string.lights_section_in_group_drag)
            isAllCaps = true
            textSize = 11f
            letterSpacing = 0.06f
            setTypeface(null, Typeface.BOLD)
            setTextColor(theme.sectionLabel)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).also { it.bottomMargin = dp(6f) }
        })
        devices.forEach { dev ->
            root.addView(CheckBox(activity).apply {
                text = dev.name
                textSize = 14.5f
                setTextColor(theme.primaryText)
                buttonTintList = ColorStateList.valueOf(accent)
                isChecked = dev.id in selectedIds
                setPadding(dp(8f), dp(6f), dp(8f), dp(6f))
                setOnCheckedChangeListener { _, checked ->
                    if (checked) selectedIds.add(dev.id) else selectedIds.remove(dev.id)
                }
            })
        }
    }

    val btnRow = LinearLayout(activity).apply {
        orientation = LinearLayout.HORIZONTAL
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).also { it.topMargin = dp(16f) }
    }
    if (existing != null) {
        btnRow.addView(Button(activity).apply {
            text = activity.getString(R.string.common_delete)
            isAllCaps = false
            setTextColor(ColorUtil.dangerText(theme.surfaceBg))
            background = GradientDrawable().apply {
                cornerRadius = 10f * d; setColor(0); setStroke(dp(1f), theme.btnGhostBorder)
            }
            layoutParams = LinearLayout.LayoutParams(0, dp(44f), 1f).also { it.marginEnd = dp(8f) }
            setOnClickListener {
                activity.showWarningSheet(
                    chipText = activity.getString(R.string.lights_delete_group),
                    title = activity.getString(R.string.lights_delete_group),
                    body = activity.getString(R.string.lights_confirm_delete_group_fmt, existing.name),
                    buttonText = activity.getString(R.string.common_delete),
                    cancelClosesScreen = false,
                    onAccept = {
                        SmartHomeStore.removeGroup(prefs, profileId, existing.id)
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
        layoutParams = LinearLayout.LayoutParams(0, dp(44f), 1f).also { it.marginEnd = dp(8f) }
        setOnClickListener { dialog.dismiss() }
    })
    btnRow.addView(Button(activity).apply {
        text = activity.getString(R.string.common_save)
        isAllCaps = false
        setTypeface(null, Typeface.BOLD)
        setTextColor(accentFg)
        background = GradientDrawable().apply { cornerRadius = 10f * d; setColor(accent) }
        layoutParams = LinearLayout.LayoutParams(0, dp(44f), 1f)
        setOnClickListener {
            val chosenName = nameField.text.toString().trim().ifEmpty { defaultName }
            val group = SmartGroup(
                id = existing?.id.orEmpty(),
                name = chosenName,
                deviceIds = devices.map { it.id }.filter { it in selectedIds },
            )
            SmartHomeStore.upsertGroup(prefs, profileId, group)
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

