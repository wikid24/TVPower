package com.nic.lgpower.ui.main.pc

import com.nic.lgpower.ui.main.*

import android.animation.ValueAnimator
import android.app.ActivityManager
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.hardware.ConsumerIrManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.animation.LinearInterpolator
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.widget.doAfterTextChanged
import com.nic.lgpower.R
import com.nic.lgpower.core.AppExecutors
import com.nic.lgpower.core.DeviceApp
import com.nic.lgpower.core.TvStore
import com.nic.lgpower.devices.pc.BluetoothHidClient
import com.nic.lgpower.devices.pc.HidProtocol
import com.nic.lgpower.devices.pc.PcShortcutStore
import com.nic.lgpower.ui.pc.applyPcCategoryHeaderIcon
import com.nic.lgpower.devices.pc.WifiPcClient
import com.nic.lgpower.devices.pc.WifiPcDiscovery
import com.nic.lgpower.devices.webos.WebOsClient
import com.nic.lgpower.ui.gestures.PcTouchpadGesture
import com.nic.lgpower.ui.localizedLabel
import com.nic.lgpower.ui.main.MainActivity.TvStatus
import com.nic.lgpower.ui.pc.PcShortcutsVisualEditor
import com.nic.lgpower.ui.pc.applyPcShortcutMediaIcon
import com.nic.lgpower.ui.pc.showPcAppPickerDialog
import com.nic.lgpower.ui.pc.showPcShortcutDialog
import com.nic.lgpower.ui.setup.SetupActivity
import com.nic.lgpower.ui.theme.ColorUtil
import com.nic.lgpower.ui.theme.ThemeConfig
import com.nic.lgpower.ui.theme.ThemeManager
import com.nic.lgpower.ui.views.PcKeyEditText
import com.nic.lgpower.ui.views.WrapLayout
import com.nic.lgpower.ui.views.createDraggableBottomSheet
import com.nic.lgpower.ui.views.showPickerSheet
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Spacious full-width bottom sheet for secondary PC categories (Media, Display, Power & custom)
 * with a live in-place **Edit** mode so users drag & drop chips directly on the actual shortcuts
 * layout and see changes on the Top Bar & categories in real time.
 */
internal fun MainActivity.showPcMoreCategoriesSheet(startInEditMode: Boolean = false) {
    val theme = ThemeManager.getActiveTheme(this)
    val accentColor = ThemeManager.getActiveAccentColor(this) ?: theme.btnAccentBg
    val d = resources.displayMetrics.density
    fun dp(v: Int) = (v * d).toInt()
    var editMode = startInEditMode

    val sheet = createDraggableBottomSheet(
        theme = theme,
        horizontalPaddingDp = 18,
        bottomPaddingDp = 24,
        defaultHeightFraction = if (startInEditMode) 0.70f else 0.50f,
    )
    val dialog = sheet.dialog
    val root = sheet.sheetRoot

    val header = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = android.view.Gravity.CENTER_VERTICAL
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).also { it.bottomMargin = dp(4) }
    }
    val titleView = TextView(this).apply {
        text = getString(if (editMode) R.string.pc_organize_shortcuts_title else R.string.common_more)
        textSize = 17.5f
        typeface = android.graphics.Typeface.DEFAULT_BOLD
        maxLines = 1
        setTextColor(theme.primaryText)
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
    }
    header.addView(titleView)

    fun shortSizeLabel(s: PcShortcutStore.ButtonSize): String = when (s) {
        PcShortcutStore.ButtonSize.SMALL -> getString(R.string.pc_size_small)
        PcShortcutStore.ButtonSize.MEDIUM -> getString(R.string.pc_size_medium)
        PcShortcutStore.ButtonSize.LARGE -> getString(R.string.pc_size_large)
    }

    fun styleEditPill(btn: TextView, active: Boolean) {
        btn.text = if (active) getString(R.string.common_done) else getString(R.string.pc_organize_button)
        btn.setTextColor(if (active) ColorUtil.contrastText(accentColor) else theme.primaryText)
        btn.background = GradientDrawable().apply {
            cornerRadius = 9f * d
            if (active) {
                setColor(accentColor)
            } else {
                setColor(theme.surfaceBg)
                setStroke(dp(1), theme.btnGhostBorder)
            }
        }
    }

    val sizeBtn = TextView(this).apply {
        text = shortSizeLabel(PcShortcutStore.getButtonSize(appPrefs))
        textSize = 11.5f
        typeface = android.graphics.Typeface.DEFAULT_BOLD
        maxLines = 1
        setTextColor(theme.secondaryText)
        setPadding(dp(9), dp(5), dp(9), dp(5))
        background = GradientDrawable().apply {
            cornerRadius = 9f * d
            setColor(theme.surfaceBg)
            setStroke(dp(1), theme.btnGhostBorder)
        }
    }
    val editToggleBtn = TextView(this).apply {
        textSize = 12f
        typeface = android.graphics.Typeface.DEFAULT_BOLD
        maxLines = 1
        setPadding(dp(10), dp(5), dp(10), dp(5))
    }
    styleEditPill(editToggleBtn, editMode)

    header.addView(editToggleBtn)
    header.addView(sizeBtn, LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.WRAP_CONTENT,
        LinearLayout.LayoutParams.WRAP_CONTENT,
    ).also { it.marginStart = dp(6) })
    root.addView(header)

    val editHintView = TextView(this).apply {
        text = getString(R.string.pc_editor_help_hint)
        textSize = 11.5f
        setTextColor(theme.secondaryText)
        visibility = if (editMode) View.VISIBLE else View.GONE
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).also { it.bottomMargin = dp(8) }
    }
    root.addView(editHintView)

    val scroll = object : android.widget.ScrollView(this) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val mode = View.MeasureSpec.getMode(heightMeasureSpec)
            val size = View.MeasureSpec.getSize(heightMeasureSpec)
            val maxH = if (editMode) {
                (resources.displayMetrics.heightPixels * 0.72f).toInt()
            } else {
                sheet.defaultHeightPx
            }
            val constrained = if (mode == View.MeasureSpec.EXACTLY) {
                heightMeasureSpec
            } else {
                val limit = if (mode == View.MeasureSpec.AT_MOST) minOf(size, maxH) else maxH
                View.MeasureSpec.makeMeasureSpec(limit, View.MeasureSpec.AT_MOST)
            }
            super.onMeasure(widthMeasureSpec, constrained)
        }
    }.apply {
        isVerticalScrollBarEnabled = false
        isFillViewport = false
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        )
    }
    val body = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        layoutParams = android.widget.FrameLayout.LayoutParams(
            android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
            android.widget.FrameLayout.LayoutParams.WRAP_CONTENT,
        )
    }
    scroll.addView(body)
    root.addView(scroll)

    // Optional live Now Playing bar inside the More sheet when configured to "In More Menu"
    val showNpInMore = wifiPcMode &&
        com.nic.lgpower.devices.pc.PcModePrefs.getNowPlayingLocation(appPrefs, TvStore.activeId(appPrefs)) ==
        com.nic.lgpower.devices.pc.PcModePrefs.NowPlayingLocation.MORE_MENU
    var moreNpCard: LinearLayout? = null
    var moreNpTitle: TextView? = null
    var moreNpSub: TextView? = null
    var moreNpPrev: ImageButton? = null
    var moreNpPlayPause: ImageButton? = null
    var moreNpNext: ImageButton? = null

    fun bindMoreNowPlaying(np: com.nic.lgpower.devices.pc.WifiPcProto.PcNowPlaying?) {
        val card = moreNpCard ?: return
        if (editMode || np == null || !np.hasTrack) {
            card.visibility = View.GONE
            return
        }
        card.visibility = View.VISIBLE
        moreNpTitle?.text = np.title.ifBlank { np.artist }
        val subtitle = buildString {
            if (np.artist.isNotBlank() && np.title.isNotBlank()) append(np.artist)
            if (np.source.isNotBlank()) {
                if (isNotEmpty()) append(" · ")
                append(np.source)
            }
        }
        moreNpSub?.apply {
            text = subtitle
            visibility = if (subtitle.isNotBlank()) View.VISIBLE else View.GONE
        }
        moreNpPlayPause?.setImageResource(if (np.playing) R.drawable.ic_pause else R.drawable.ic_play)
        moreNpPrev?.apply {
            isEnabled = np.canPrev
            isClickable = np.canPrev
            alpha = if (np.canPrev) 1.0f else 0.28f
        }
        moreNpNext?.apply {
            isEnabled = np.canNext
            isClickable = np.canNext
            alpha = if (np.canNext) 1.0f else 0.28f
        }
    }

    val npListener: ((com.nic.lgpower.devices.pc.WifiPcProto.PcNowPlaying?) -> Unit)? = if (showNpInMore) {
        val listener: (com.nic.lgpower.devices.pc.WifiPcProto.PcNowPlaying?) -> Unit = { np ->
            runOnUiThread {
                if (dialog.isShowing && !isFinishing && !isDestroyed) {
                    bindMoreNowPlaying(np)
                }
            }
        }
        wifiPc.addNowPlayingListener(listener)
        listener
    } else null

    lateinit var renderSheet: () -> Unit
    val sharingListener: ((com.nic.lgpower.devices.pc.WifiPcClient.SharingAvailability) -> Unit)? =
        if (wifiPcMode && !isDemoActive()) {
            val listener: (com.nic.lgpower.devices.pc.WifiPcClient.SharingAvailability) -> Unit = {
                runOnUiThread {
                    if (dialog.isShowing && !isFinishing && !isDestroyed) renderSheet()
                }
            }
            wifiPc.addSharingListener(listener)
            listener
        } else null
    dialog.setOnDismissListener {
        npListener?.let { wifiPc.removeNowPlayingListener(it) }
        sharingListener?.let { wifiPc.removeSharingListener(it) }
    }
    renderSheet = render@{
        val savedScrollY = scroll.scrollY
        body.removeAllViews()
        moreNpCard = null

        if (showNpInMore && !editMode) {
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
                setPadding(dp(12), dp(8), dp(8), dp(8))
                background = GradientDrawable().apply {
                    cornerRadius = 13f * d
                    setColor(theme.surfaceBg)
                    setStroke(dp(1), theme.btnGhostBorder)
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).also { it.bottomMargin = dp(12) }
            }
            card.addView(android.widget.ImageView(this).apply {
                setImageResource(R.drawable.ic_sound)
                imageTintList = ColorStateList.valueOf(accentColor)
                scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
                layoutParams = LinearLayout.LayoutParams(dp(18), dp(18)).also { it.marginEnd = dp(9) }
            })
            val textCol = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                    .also { it.marginEnd = dp(6) }
            }
            val titleTv = TextView(this).apply {
                textSize = 13f
                typeface = android.graphics.Typeface.DEFAULT_BOLD
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                setTextColor(theme.primaryText)
            }
            val subTv = TextView(this).apply {
                textSize = 11.5f
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                setTextColor(theme.secondaryText)
            }
            textCol.addView(titleTv)
            textCol.addView(subTv)
            card.addView(textCol)

            val controls = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutDirection = View.LAYOUT_DIRECTION_LTR
                gravity = android.view.Gravity.CENTER_VERTICAL
            }
            fun makeNpBtn(iconRes: Int, descRes: Int, sizeDp: Int, usage: Int): ImageButton =
                ImageButton(this).apply {
                    setImageResource(iconRes)
                    imageTintList = ColorStateList.valueOf(theme.primaryText)
                    setBackgroundColor(Color.TRANSPARENT)
                    scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
                    setPadding(dp(6), dp(6), dp(6), dp(6))
                    contentDescription = getString(descRes)
                    layoutParams = LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp))
                    setOnClickListener {
                        it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                        if (isDemoActive()) {
                            val nextNp = when (usage) {
                                HidProtocol.CONSUMER_PREV_TRACK -> com.nic.lgpower.core.DemoMode.demoPcMediaPrev()
                                HidProtocol.CONSUMER_NEXT_TRACK -> com.nic.lgpower.core.DemoMode.demoPcMediaNext()
                                else -> com.nic.lgpower.core.DemoMode.demoPcMediaTogglePlayPause()
                            }
                            bindMoreNowPlaying(nextNp)
                            renderPcNowPlaying(nextNp)
                            return@setOnClickListener
                        }
                        pcSink().sendShortcut(HidProtocol.ParsedShortcut.ConsumerKey(usage))
                        nudgePcNowPlayingRefresh()
                    }
                }
            val prevB = makeNpBtn(R.drawable.ic_skip_previous, R.string.pc_now_playing_prev, 32, HidProtocol.CONSUMER_PREV_TRACK)
            val playB = makeNpBtn(R.drawable.ic_play, R.string.pc_now_playing_play_pause, 34, HidProtocol.CONSUMER_PLAY_PAUSE)
            val nextB = makeNpBtn(R.drawable.ic_skip_next, R.string.pc_now_playing_next, 32, HidProtocol.CONSUMER_NEXT_TRACK)
            controls.addView(prevB)
            controls.addView(playB)
            controls.addView(nextB)
            card.addView(controls)

            moreNpCard = card
            moreNpTitle = titleTv
            moreNpSub = subTv
            moreNpPrev = prevB
            moreNpPlayPause = playB
            moreNpNext = nextB
            body.addView(card)
            bindMoreNowPlaying(if (isDemoActive()) com.nic.lgpower.core.DemoMode.demoPcNowPlaying() else wifiPc.currentNowPlaying())
        }
        val chipSize = PcShortcutStore.getButtonSize(appPrefs)
        sizeBtn.text = shortSizeLabel(chipSize)
        titleView.text = if (editMode) getString(R.string.pc_organize_shortcuts_title) else getString(R.string.common_more)
        editHintView.visibility = if (editMode) View.VISIBLE else View.GONE
        styleEditPill(editToggleBtn, editMode)
        scroll.requestLayout()

        if (editMode) {
            PcShortcutsVisualEditor.renderEditableCategoryCards(
                activity = this,
                prefs = appPrefs,
                container = body,
                scroll = scroll,
                theme = theme,
                accentColor = accentColor,
                wifiPc = if (wifiPcMode) wifiPc else null,
                onMutated = {
                    if (!isFinishing && !isDestroyed) {
                        refreshPcShortcuts()
                        refreshShortcuts()
                        if (dialog.isShowing) renderSheet()
                    }
                },
            )
            scroll.post { scroll.scrollTo(0, savedScrollY) }
            return@render
        }

        val topBarKey = PcShortcutStore.Category.CUSTOM.key
        val topBarHidden = !PcShortcutStore.isCategoryVisible(appPrefs, topBarKey)
        val showTopBarInMore = topBarHidden || pcCouchMode
        val topBarCat = PcShortcutStore.allCategories(appPrefs).firstOrNull { it.key == topBarKey }
        val topBarItems = if (showTopBarInMore) PcShortcutStore.listForCategoryKey(appPrefs, topBarKey) else emptyList()

        val pinnedPcApps = if (wifiPcMode) wifiPc.loadShortcuts() else emptyList()
        val secondaryCats = buildList {
            if (showTopBarInMore && topBarCat != null && topBarItems.isNotEmpty()) {
                add(topBarCat)
            }
            PcShortcutStore.visibleMoreCategories(appPrefs, includePcApps = wifiPcMode).forEach { cat ->
                if (cat.key != PcShortcutStore.PC_APPS_CATEGORY_KEY || pinnedPcApps.isNotEmpty()) {
                    add(cat)
                }
            }
        }

        if (secondaryCats.isEmpty()) {
            val emptyCard = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(16), dp(16), dp(16), dp(16))
                background = GradientDrawable().apply {
                    cornerRadius = 14f * d
                    setColor(theme.surfaceBg)
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                )
            }
            emptyCard.addView(TextView(this).apply {
                text = getString(R.string.pc_sheet_all_hidden)
                textSize = 14f
                setTextColor(theme.secondaryText)
            })
            emptyCard.addView(Button(this).apply {
                text = getString(R.string.pc_sheet_show_categories)
                isAllCaps = false
                textSize = 14f
                typeface = android.graphics.Typeface.DEFAULT_BOLD
                setTextColor(theme.btnAccentText)
                background = GradientDrawable().apply {
                    cornerRadius = 10f * d
                    setColor(theme.btnAccentBg)
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    dp(42),
                ).also { it.topMargin = dp(12) }
                setOnClickListener {
                    it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    editMode = true
                    renderSheet()
                }
            })
            body.addView(emptyCard)
        } else {
            val missingMoreIcons = ArrayList<Pair<DeviceApp, android.widget.ImageView>>()
            val chipIconPx = dp(when (chipSize) {
                PcShortcutStore.ButtonSize.SMALL -> 16
                PcShortcutStore.ButtonSize.MEDIUM -> 18
                PcShortcutStore.ButtonSize.LARGE -> 20
            })

            secondaryCats.forEachIndexed { idx, cat ->
                if (cat.key == PcShortcutStore.PC_APPS_CATEGORY_KEY) {
                    val appsCard = LinearLayout(this).apply {
                        orientation = LinearLayout.VERTICAL
                        setPadding(dp(14), dp(12), dp(14), dp(14))
                        background = GradientDrawable().apply {
                            cornerRadius = 14f * d
                            setColor(theme.surfaceBg)
                        }
                        layoutParams = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT,
                        ).also { if (idx > 0) it.topMargin = dp(12) }
                    }
                    val appsHeader = LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = android.view.Gravity.CENTER_VERTICAL
                        layoutParams = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT,
                        ).also { it.bottomMargin = dp(10) }
                    }
                    appsHeader.addView(TextView(this).apply {
                        text = cat.localizedLabel(context).uppercase()
                        textSize = 12f
                        letterSpacing = 0.06f
                        typeface = android.graphics.Typeface.DEFAULT_BOLD
                        setTextColor(theme.sectionLabel)
                        applyPcCategoryHeaderIcon(cat.key, theme.sectionLabel)
                        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                    })
                    appsHeader.addView(TextView(this).apply {
                        text = getString(R.string.pc_sheet_add_app)
                        textSize = 12.5f
                        typeface = android.graphics.Typeface.DEFAULT_BOLD
                        setTextColor(theme.btnAccentBg)
                        setPadding(dp(10), dp(2), dp(2), dp(2))
                        setOnClickListener {
                            it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                            showPcAppPickerDialog(this@showPcMoreCategoriesSheet, wifiPc) {
                                refreshShortcuts()
                                renderSheet()
                            }
                        }
                    })
                    appsCard.addView(appsHeader)

                    val appsWrap = WrapLayout(this).apply {
                        hGapPx = dp(chipSize.gapDp)
                        vGapPx = dp(chipSize.gapDp)
                        layoutParams = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT,
                        )
                    }
                    pinnedPcApps.forEach { app ->
                        val chip = LinearLayout(this).apply {
                            orientation = LinearLayout.HORIZONTAL
                            gravity = android.view.Gravity.CENTER_VERTICAL
                            setPadding(dp(chipSize.padHDp), dp(chipSize.padVDp), dp(chipSize.padHDp), dp(chipSize.padVDp))
                            background = GradientDrawable().apply {
                                cornerRadius = 10f * d
                                setColor(theme.circleBtnBg)
                                setStroke(dp(1), theme.btnGhostBorder)
                            }
                            isClickable = true
                            isFocusable = true
                            setOnClickListener {
                                it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                                if (isDemoActive()) {
                                    showDemoAction("Launch ${app.title}")
                                    dialog.dismiss()
                                    return@setOnClickListener
                                }
                                if (!wifiPc.isConnected()) {
                                    Toast.makeText(it.context, getString(R.string.pc_not_connected_wifi_reconnecting), Toast.LENGTH_SHORT).show()
                                    reconnectActivePc()
                                    return@setOnClickListener
                                }
                                maybeAutoSwitchLinkedTvOnInput()
                                wifiPc.launchApp(app.id)
                                dialog.dismiss()
                            }
                            setOnLongClickListener {
                                it.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                                editMode = true
                                renderSheet()
                                true
                            }
                        }
                        val iconView = android.widget.ImageView(this).apply {
                            scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
                            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                            layoutParams = LinearLayout.LayoutParams(chipIconPx, chipIconPx).also { it.marginEnd = dp(6) }
                        }
                        val cached = wifiPc.loadCachedAppIconMemoryOnly(app.id)
                        if (cached != null) {
                            iconView.setImageBitmap(cached)
                            iconView.visibility = View.VISIBLE
                        } else {
                            iconView.visibility = View.GONE
                            missingMoreIcons.add(app to iconView)
                        }
                        chip.addView(iconView)
                        chip.addView(TextView(this).apply {
                            text = app.title
                            textSize = chipSize.textSp
                            setTextColor(theme.primaryText)
                            maxLines = 1
                            ellipsize = android.text.TextUtils.TruncateAt.END
                        })
                        appsWrap.addView(chip)
                    }
                    appsCard.addView(appsWrap)
                    body.addView(appsCard)
                    return@forEachIndexed
                }

                val isMovedTopBar = cat.key == topBarKey
                val card = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(14), dp(12), dp(14), dp(14))
                    background = GradientDrawable().apply {
                        cornerRadius = 14f * d
                        setColor(theme.surfaceBg)
                    }
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).also { if (idx > 0) it.topMargin = dp(12) }
                }

                val catHeader = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = android.view.Gravity.CENTER_VERTICAL
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).also { it.bottomMargin = dp(10) }
                }
                val catLabel = cat.localizedLabel(this)
                val catTitle = if (cat.key == PcShortcutStore.Category.MEDIA.key) {
                    getString(R.string.pc_sheet_cat_stays_open_fmt, catLabel.uppercase())
                } else {
                    catLabel.uppercase()
                }
                catHeader.addView(TextView(this).apply {
                    text = catTitle
                    textSize = 12f
                    letterSpacing = 0.06f
                    typeface = android.graphics.Typeface.DEFAULT_BOLD
                    setTextColor(theme.sectionLabel)
                    applyPcCategoryHeaderIcon(cat.key, theme.sectionLabel)
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                })
                if (isMovedTopBar && topBarHidden && !pcCouchMode) {
                    catHeader.addView(TextView(this).apply {
                        text = getString(R.string.pc_sheet_show_on_top)
                        textSize = 11.5f
                        typeface = android.graphics.Typeface.DEFAULT_BOLD
                        setTextColor(accentColor)
                        setPadding(dp(8), dp(2), dp(8), dp(2))
                        background = GradientDrawable().apply {
                            cornerRadius = 8f * d
                            setColor(ColorUtil.withAlpha(accentColor, 0x1A))
                            setStroke(dp(1), ColorUtil.withAlpha(accentColor, 0x66))
                        }
                        setOnClickListener {
                            it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                            PcShortcutStore.setCategoryVisible(appPrefs, topBarKey, true)
                            refreshPcShortcuts()
                            renderSheet()
                        }
                    })
                }
                catHeader.addView(TextView(this).apply {
                    text = getString(R.string.pc_sheet_add_shortcut)
                    textSize = 12.5f
                    typeface = android.graphics.Typeface.DEFAULT_BOLD
                    setTextColor(theme.btnAccentBg)
                    setPadding(dp(10), dp(2), dp(2), dp(2))
                    setOnClickListener {
                        it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                        showPcShortcutDialog(appPrefs, initialCategoryKey = cat.key) {
                            refreshPcShortcuts()
                            renderSheet()
                        }
                    }
                })
                card.addView(catHeader)

                val catWrap = WrapLayout(this).apply {
                    hGapPx = dp(chipSize.gapDp)
                    vGapPx = dp(chipSize.gapDp)
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    )
                }
                val items = PcShortcutStore.listForCategoryKey(appPrefs, cat.key)
                if (items.isEmpty()) {
                    catWrap.addView(TextView(this).apply {
                        text = getString(R.string.pc_sheet_no_shortcuts)
                        textSize = 13f
                        setTextColor(theme.secondaryText)
                    })
                } else {
                    val stayOpen = cat.key == PcShortcutStore.Category.MEDIA.key
                    items.forEach { item ->
                        catWrap.addView(
                            buildPcShortcutChip(
                                item = item,
                                size = chipSize,
                                theme = theme,
                                onTap = {
                                    val sys = PcShortcutStore.SystemAction.fromSpec(item.spec)
                                    val opensOwnModal = sys == PcShortcutStore.SystemAction.SHARE ||
                                        sys == PcShortcutStore.SystemAction.SEND_FILES
                                    if (opensOwnModal) {
                                        dialog.dismiss()
                                        executePcShortcut(item)
                                    } else {
                                        executePcShortcut(item)
                                        if (!stayOpen) dialog.dismiss()
                                    }
                                },
                                onLongPress = {
                                    showPcShortcutQuickActions(
                                        item = item,
                                        onEnterEditMode = {
                                            editMode = true
                                            renderSheet()
                                        },
                                        onChanged = {
                                            refreshPcShortcuts()
                                            renderSheet()
                                        },
                                    )
                                },
                            )
                        )
                    }
                }
                card.addView(catWrap)
                body.addView(card)
            }
            if (missingMoreIcons.isNotEmpty() && !isDemoActive()) {
                AppExecutors.io {
                    missingMoreIcons.forEach { (app, iv) ->
                        val bmp = wifiPc.fetchAppIcon(app.id) ?: return@forEach
                        runOnUiThread {
                            if (dialog.isShowing && !isFinishing) {
                                iv.setImageBitmap(bmp)
                                iv.visibility = View.VISIBLE
                            }
                        }
                    }
                }
            }
        }
    }

    editToggleBtn.setOnClickListener {
        it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        editMode = !editMode
        renderSheet()
    }
    sizeBtn.setOnClickListener {
        it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        PcShortcutStore.cycleButtonSize(appPrefs)
        refreshPcShortcuts()
        renderSheet()
    }

    renderSheet()
    sheet.bindScrollableContent(scroll, titleView, editHintView)
    sheet.show()
}

