package com.nic.lgpower.ui.views

import android.app.Activity
import android.content.SharedPreferences
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.WindowManager
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import com.nic.lgpower.R
import com.nic.lgpower.core.RemoteExtraButton
import com.nic.lgpower.core.TvStore
import com.nic.lgpower.ui.theme.ColorUtil
import com.nic.lgpower.ui.theme.ThemeManager

/**
 * Reusable themed bottom sheet allowing users to show or hide optional extra buttons
 * independently for a specific saved device (accessible from Settings or by long-pressing
 * any extra button on the remote).
 */
fun Activity.showExtraButtonsSheet(
    prefs: SharedPreferences,
    device: TvStore.Tv,
    onChanged: () -> Unit,
) {
    val available = RemoteExtraButton.availableFor(device.type)
    if (available.isEmpty()) return

    val theme = ThemeManager.getActiveTheme(this)
    val d = resources.displayMetrics.density
    fun dp(v: Int) = (v * d).toInt()
    val accent = TvStore.effectiveAccent(device) ?: theme.btnAccentBg

    val visibleSet = RemoteExtraButton.visibleFor(prefs, device.id, device.type).toMutableSet()

    val sheet = createDraggableBottomSheet(
        theme = theme,
        horizontalPaddingDp = 18,
        bottomPaddingDp = 22,
        defaultHeightFraction = 0.52f,
    )
    val dialog = sheet.dialog
    val root = sheet.sheetRoot

    // Title + subtitle
    val titleView = TextView(this).apply {
        text = getString(R.string.extras_sheet_title, device.name)
        textSize = 18f
        setTypeface(null, Typeface.BOLD)
        setTextColor(theme.primaryText)
    }
    root.addView(titleView)
    val subtitleView = TextView(this).apply {
        text = getString(R.string.extras_sheet_subtitle, device.name)
        textSize = 12.5f
        setTextColor(theme.secondaryText)
        setLineSpacing(2f * d, 1f)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dp(4); bottomMargin = dp(12) }
    }
    root.addView(subtitleView)

    // Quick-action bar: Show All / Hide All / Reset
    val switches = LinkedHashMap<RemoteExtraButton, Switch>()
    var suppressSwitchCallbacks = false

    var lastWasEmpty = visibleSet.isEmpty()

    fun persistAndNotify() {
        RemoteExtraButton.setVisibleFor(prefs, device.id, device.type, visibleSet)
        onChanged()
        val nowEmpty = visibleSet.isEmpty()
        if (nowEmpty && !lastWasEmpty) {
            Toast.makeText(this, getString(R.string.extras_hidden_hint), Toast.LENGTH_LONG).show()
        }
        lastWasEmpty = nowEmpty
    }

    fun syncSwitches() {
        suppressSwitchCallbacks = true
        switches.forEach { (btn, sw) -> sw.isChecked = btn in visibleSet }
        suppressSwitchCallbacks = false
    }

    val quickRow = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply { bottomMargin = dp(12) }
    }
    fun chip(label: String, onClick: () -> Unit): TextView = TextView(this).apply {
        text = label
        textSize = 12.5f
        setTypeface(null, Typeface.BOLD)
        setTextColor(theme.primaryText)
        gravity = Gravity.CENTER
        setPadding(dp(12), dp(7), dp(12), dp(7))
        background = GradientDrawable().apply {
            setColor(theme.circleBtnBg)
            cornerRadius = 16f * d
        }
        setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            onClick()
        }
    }
    quickRow.addView(chip(getString(R.string.extras_show_all)) {
        visibleSet.clear()
        visibleSet.addAll(available)
        syncSwitches()
        persistAndNotify()
    })
    quickRow.addView(View(this).apply { layoutParams = LinearLayout.LayoutParams(dp(8), 1) })
    quickRow.addView(chip(getString(R.string.extras_hide_all)) {
        visibleSet.clear()
        syncSwitches()
        persistAndNotify()
    })
    quickRow.addView(View(this).apply { layoutParams = LinearLayout.LayoutParams(0, 1, 1f) })
    quickRow.addView(chip(getString(R.string.common_reset)) {
        RemoteExtraButton.resetToDefaults(prefs, device.id)
        visibleSet.clear()
        visibleSet.addAll(RemoteExtraButton.visibleFor(prefs, device.id, device.type))
        lastWasEmpty = visibleSet.isEmpty()
        syncSwitches()
        onChanged()
    })
    root.addView(quickRow)

    // Scrollable toggle list
    val listCard = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = GradientDrawable().apply {
            setColor(theme.windowBg)
            cornerRadius = 14f * d
        }
        clipToOutline = true
    }

    available.forEachIndexed { idx, btn ->
        if (idx > 0) {
            listCard.addView(View(this).apply {
                setBackgroundColor(theme.divider)
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 1).apply {
                    marginStart = dp(56)
                }
            })
        }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(10), dp(14), dp(10))
            minimumHeight = dp(56)
        }
        val iconBadge: View = if (btn == RemoteExtraButton.NUMPAD) {
            TextView(this).apply {
                text = "123"
                textSize = 11.5f
                setTypeface(null, Typeface.BOLD)
                setTextColor(theme.circleBtnIconTint)
                gravity = Gravity.CENTER
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(theme.circleBtnBg)
                }
                layoutParams = LinearLayout.LayoutParams(dp(34), dp(34)).apply { marginEnd = dp(12) }
            }
        } else {
            ImageView(this).apply {
                setImageResource(btn.iconRes)
                scaleType = ImageView.ScaleType.CENTER_INSIDE
                setPadding(dp(7), dp(7), dp(7), dp(7))
                if (btn != RemoteExtraButton.COLORS) {
                    imageTintList = ColorStateList.valueOf(theme.circleBtnIconTint)
                }
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(theme.circleBtnBg)
                }
                layoutParams = LinearLayout.LayoutParams(dp(34), dp(34)).apply { marginEnd = dp(12) }
            }
        }
        row.addView(iconBadge)

        val textCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(10)
            }
        }
        textCol.addView(TextView(this).apply {
            text = btn.titleFor(this@showExtraButtonsSheet, device.type)
            textSize = 15f
            setTextColor(theme.primaryText)
        })
        textCol.addView(TextView(this).apply {
            text = btn.descriptionFor(this@showExtraButtonsSheet, device.type)
            textSize = 12f
            setTextColor(theme.secondaryText)
            maxLines = 2
        })
        row.addView(textCol)

        val sw = Switch(this).apply {
            isChecked = btn in visibleSet
            thumbTintList = ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                intArrayOf(Color.WHITE, theme.secondaryText),
            )
            trackTintList = ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                intArrayOf(accent, ColorUtil.withAlpha(theme.secondaryText, 0x44)),
            )
            setOnCheckedChangeListener { _, checked ->
                if (suppressSwitchCallbacks) return@setOnCheckedChangeListener
                if (checked) visibleSet.add(btn) else visibleSet.remove(btn)
                persistAndNotify()
            }
        }
        switches[btn] = sw
        row.addView(sw)
        row.setOnClickListener { sw.toggle() }
        listCard.addView(row)
    }

    val scroll = object : ScrollView(this) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val mode = View.MeasureSpec.getMode(heightMeasureSpec)
            val size = View.MeasureSpec.getSize(heightMeasureSpec)
            val constrained = if (mode == View.MeasureSpec.EXACTLY) {
                heightMeasureSpec
            } else {
                val limit = if (mode == View.MeasureSpec.AT_MOST) minOf(size, sheet.defaultHeightPx) else sheet.defaultHeightPx
                View.MeasureSpec.makeMeasureSpec(limit, View.MeasureSpec.AT_MOST)
            }
            super.onMeasure(widthMeasureSpec, constrained)
        }
    }.apply {
        isVerticalScrollBarEnabled = false
        addView(listCard)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        )
    }
    root.addView(scroll)

    // Done button
    root.addView(TextView(this).apply {
        text = getString(R.string.common_done)
        textSize = 15f
        setTypeface(null, Typeface.BOLD)
        setTextColor(ColorUtil.contrastText(accent))
        gravity = Gravity.CENTER
        background = GradientDrawable().apply {
            setColor(accent)
            cornerRadius = 12f * d
        }
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            dp(46),
        ).apply { topMargin = dp(14) }
        setOnClickListener { dialog.dismiss() }
    })

    sheet.bindScrollableContent(scroll, titleView, subtitleView)
    sheet.show()
}
