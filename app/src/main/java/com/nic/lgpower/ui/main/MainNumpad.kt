package com.nic.lgpower.ui.main

import android.app.Dialog
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.WindowManager
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.nic.lgpower.R
import com.nic.lgpower.core.CommandResult
import com.nic.lgpower.core.DemoMode
import com.nic.lgpower.core.TvStore
import com.nic.lgpower.devices.NumpadKey
import com.nic.lgpower.devices.RemoteDriverRegistry
import com.nic.lgpower.ui.theme.ColorUtil
import com.nic.lgpower.ui.theme.ThemeManager
import com.nic.lgpower.ui.views.attachSheetDragToDismiss
import com.nic.lgpower.ui.views.createSheetHandleZone

/**
 * Compact bottom-sheet Numpad overlay for TVs supporting numeric channel entry.
 *
 * Keeps the dimmed remote visible above it so users never feel trapped in a separate screen:
 * tap anywhere outside the sheet, tap the top-right Close button, or press Back to dismiss.
 */
internal fun MainActivity.showNumpadSheet() {
    if (isFinishing || isDestroyed) return
    if (numpadDialog?.isShowing == true) return

    val activeDev = TvStore.active(appPrefs)
    val theme = ThemeManager.getActiveTheme(this)
    val accent = TvStore.effectiveAccent(activeDev) ?: theme.btnAccentBg
    val d = resources.displayMetrics.density
    fun dp(v: Int) = (v * d).toInt()
    val ripple = rippleColor(theme)

    fun dispatchDigit(digit: Int): CommandResult {
        if (isDemoActive()) {
            showDemoAction("Digit $digit")
            return CommandResult.Success
        }
        val dev = TvStore.active(appPrefs) ?: return CommandResult.Error(getString(R.string.err_no_device_configured))
        return RemoteDriverRegistry.forDevice(dev)?.sendDigit(this, appPrefs, dev, digit)
            ?: CommandResult.Success
    }

    fun dispatchNumpad(key: NumpadKey): CommandResult {
        if (isDemoActive()) {
            showDemoAction(DemoMode.numpadLabel(key))
            return CommandResult.Success
        }
        val dev = TvStore.active(appPrefs) ?: return CommandResult.Error(getString(R.string.err_no_device_configured))
        return RemoteDriverRegistry.forDevice(dev)?.sendNumpadKey(this, appPrefs, dev, key)
            ?: CommandResult.Success
    }

    val dialog = Dialog(this)
    val root = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = GradientDrawable().apply {
            setColor(theme.surfaceBg)
            cornerRadii = floatArrayOf(22f * d, 22f * d, 22f * d, 22f * d, 0f, 0f, 0f, 0f)
        }
        setPadding(dp(18), dp(4), dp(18), dp(22))
    }

    // Thumb-friendly drag handle zone
    val handleZone = createSheetHandleZone(
        color = ColorUtil.withAlpha(theme.secondaryText, 0x55),
        pillWidthDp = 38,
        bottomMarginDp = 4,
    )
    root.addView(handleZone)

    // Compact header: Title + inline digit echo + clear Close (X) button
    val headerRow = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply { bottomMargin = dp(12) }
    }
    headerRow.addView(TextView(this).apply {
        text = getString(R.string.numpad_title)
        textSize = 17f
        setTypeface(null, Typeface.BOLD)
        setTextColor(theme.primaryText)
    })

    val readoutView = TextView(this).apply {
        text = ""
        textSize = 18f
        setTypeface(null, Typeface.BOLD)
        letterSpacing = 0.08f
        setTextColor(accent)
        gravity = Gravity.CENTER
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginStart = dp(12)
            marginEnd = dp(12)
        }
    }
    headerRow.addView(readoutView)

    fun echoDigit(s: String) {
        readoutHandler.removeCallbacksAndMessages(null)
        readoutView.animate().cancel()
        readoutView.alpha = 1f
        val cur = if (readoutView.text.length >= 6) "" else readoutView.text.toString()
        readoutView.text = cur + s
        readoutHandler.postDelayed({
            readoutView.animate().alpha(0f).setDuration(450).withEndAction {
                readoutView.text = ""
                readoutView.alpha = 1f
            }.start()
        }, 2_200L)
    }

    val closeBtn = ImageButton(this).apply {
        setImageResource(R.drawable.ic_close)
        scaleType = ImageView.ScaleType.CENTER_INSIDE
        setPadding(dp(8), dp(8), dp(8), dp(8))
        imageTintList = ColorStateList.valueOf(theme.circleBtnIconTint)
        contentDescription = getString(R.string.remote_close_numpad)
        background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(theme.circleBtnBg)
            setStroke(dp(1), theme.btnGhostBorder)
        }
        layoutParams = LinearLayout.LayoutParams(dp(36), dp(36))
        setRipple(this, ripple)
        setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            dialog.dismiss()
        }
    }
    headerRow.addView(closeBtn)
    root.addView(headerRow)

    val keyBgColor = theme.circleBtnBg
    fun makeDialKey(
        label: String,
        contentDesc: String = label,
        isAccent: Boolean = false,
        textSizeSp: Float = 21f,
        onClick: () -> Unit,
    ): TextView = TextView(this).apply {
        text = label
        contentDescription = contentDesc
        textSize = textSizeSp
        setTypeface(null, if (isAccent) Typeface.BOLD else Typeface.NORMAL)
        setTextColor(if (isAccent) ColorUtil.contrastText(accent) else theme.primaryText)
        gravity = Gravity.CENTER
        background = GradientDrawable().apply {
            setColor(if (isAccent) accent else keyBgColor)
            cornerRadius = 14f * d
            if (!isAccent) setStroke(dp(1), theme.btnGhostBorder)
        }
        setRipple(this, ripple, 14f)
        setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            onClick()
        }
    }

    // 3x4 thumb-friendly dialer: 1-9, Dash, 0, OK
    val keyHeight = dp(52)
    val keyGap = dp(8)
    val digitRows = listOf(
        listOf(1, 2, 3),
        listOf(4, 5, 6),
        listOf(7, 8, 9),
    )
    digitRows.forEachIndexed { rowIdx, digits ->
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                keyHeight,
            ).apply { if (rowIdx > 0) topMargin = keyGap }
        }
        digits.forEachIndexed { colIdx, digit ->
            val key = makeDialKey("$digit") {
                echoDigit("$digit")
                sendKeyCommand(haptic = false) { dispatchDigit(digit) }
            }
            key.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f).apply {
                if (colIdx > 0) marginStart = keyGap
            }
            row.addView(key)
        }
        root.addView(row)
    }

    // Bottom dialer row: Dash (–) | 0 | OK
    val bottomDialRow = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        layoutDirection = View.LAYOUT_DIRECTION_LTR
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            keyHeight,
        ).apply { topMargin = keyGap }
    }
    bottomDialRow.addView(
        makeDialKey("–", contentDesc = getString(R.string.numpad_dash_desc), textSizeSp = 22f) {
            echoDigit("–")
            sendKeyCommand(haptic = false) { dispatchNumpad(NumpadKey.DASH) }
        }.apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)
        }
    )
    bottomDialRow.addView(
        makeDialKey("0") {
            echoDigit("0")
            sendKeyCommand(haptic = false) { dispatchDigit(0) }
        }.apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f).apply {
                marginStart = keyGap
            }
        }
    )
    bottomDialRow.addView(
        makeDialKey(getString(R.string.common_ok), contentDesc = getString(R.string.numpad_enter_desc), isAccent = true, textSizeSp = 15.5f) {
            sendKeyCommand(haptic = false) { dispatchNumpad(NumpadKey.ENTER) }
        }.apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f).apply {
                marginStart = keyGap
            }
        }
    )
    root.addView(bottomDialRow)

    // Compact TV channel utility strip (Ch −, Ch +, List, Live TV)
    val utilityRow = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            dp(42),
        ).apply { topMargin = dp(12) }
    }
    val utilities = listOf(
        Triple(getString(R.string.remote_ch_down_short), getString(R.string.remote_channel_down), NumpadKey.CH_DOWN),
        Triple(getString(R.string.remote_ch_up_short), getString(R.string.remote_channel_up), NumpadKey.CH_UP),
        Triple(getString(R.string.remote_list_short), getString(R.string.remote_channel_list), NumpadKey.LIST),
        Triple(getString(R.string.remote_live_tv), getString(R.string.remote_live_tv), NumpadKey.LIVE_TV),
    )
    utilities.forEachIndexed { idx, (label, desc, key) ->
        val chip = TextView(this).apply {
            text = label
            contentDescription = desc
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            setTextColor(theme.primaryText)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                setColor(theme.windowBg)
                cornerRadius = 12f * d
                setStroke((1f * d).toInt(), theme.divider)
            }
            setRipple(this, ripple, 12f)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f).apply {
                if (idx > 0) marginStart = dp(6)
            }
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                sendKeyCommand(haptic = false) { dispatchNumpad(key) }
            }
        }
        utilityRow.addView(chip)
    }
    root.addView(utilityRow)

    dialog.setContentView(root)
    dialog.setCanceledOnTouchOutside(true)
    dialog.setOnDismissListener {
        readoutHandler.removeCallbacksAndMessages(null)
        if (numpadDialog === dialog) numpadDialog = null
    }
    dialog.window?.apply {
        setBackgroundDrawableResource(android.R.color.transparent)
        setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.WRAP_CONTENT)
        setGravity(Gravity.BOTTOM)
        addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        setDimAmount(0.55f)
        attributes = attributes.also { it.windowAnimations = android.R.style.Animation_InputMethod }
    }
    attachSheetDragToDismiss(dialog, root, handleZone, headerRow)
    com.nic.lgpower.ui.views.UiKit.applyBottomSheetInsets(dialog, root)
    if (isFinishing || isDestroyed) return
    com.nic.lgpower.ui.views.UiKit.bindDestroyAutoDismiss(dialog)
    numpadDialog = dialog
    dialog.show()
}
