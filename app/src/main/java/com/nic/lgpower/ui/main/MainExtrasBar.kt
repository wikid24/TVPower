package com.nic.lgpower.ui.main

import com.nic.lgpower.ui.main.media.*

import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.widget.Button
import android.widget.HorizontalScrollView
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.nic.lgpower.R
import com.nic.lgpower.core.RemoteExtraButton
import com.nic.lgpower.core.TvStore
import com.nic.lgpower.devices.webos.WebOsClient
import com.nic.lgpower.devices.RemoteKey
import com.nic.lgpower.devices.androidtv.ShieldProto
import com.nic.lgpower.ui.theme.ThemeManager
import com.nic.lgpower.ui.views.showExtraButtonsSheet

/**
 * Dynamic single-row renderer for the per-device bottom extra buttons bar across all TVs,
 * streaming boxes, and Kodi.
 *
 * - Keeps the remote vertically uncluttered (one clean bottom row — never stacked rows).
 * - On streamers & Kodi, `Rewind`, `Play/Pause`, and `Forward` live right inside this customizable
 *   row alongside device-specific extras (`Search`, `Stop`, `OSD`, `Replay`, `Find`, etc.).
 * - Long-pressing any extra button (or opening Settings → Controls → Extra remote buttons) lets
 *   users hide or show individual buttons per device.
 */
internal fun MainActivity.usesAlwaysVisibleMediaBar(): Boolean = pcCouchMode

internal fun MainActivity.restoreRestingBottomRow() {
    val normalRow = findViewById<LinearLayout>(R.id.normal_bottom_row) ?: return
    val mediaRow = findViewById<View>(R.id.media_buttons_row) ?: return
    if (usesAlwaysVisibleMediaBar()) {
        normalRow.visibility = View.GONE
        mediaRow.visibility = View.VISIBLE
    } else {
        mediaRow.visibility = View.GONE
        normalRow.visibility = if (normalRow.childCount > 0) View.VISIBLE else View.GONE
    }
}

internal fun MainActivity.renderRemoteExtrasBar(force: Boolean = false) {
    val normalRow = findViewById<LinearLayout>(R.id.normal_bottom_row) ?: return
    if (smartHomeMode || pcMode) {
        normalRow.removeAllViews()
        normalRow.visibility = View.GONE
        lastExtrasRenderKey = null
        return
    }

    val activeDev = TvStore.active(appPrefs)
    val deviceType = activeDev?.type ?: TvStore.TYPE_WEBOS
    val visibleButtons = RemoteExtraButton.visibleFor(appPrefs, activeDev?.id, deviceType)
    val theme = ThemeManager.getActiveTheme(this)
    val renderKey = buildString {
        append(activeDev?.id.orEmpty()).append('|')
        append(deviceType).append('|')
        append(theme.circleBtnBg).append('|')
        append(theme.circleBtnIconTint).append('|')
        append(theme.secondaryText).append('|')
        append(visibleButtons.joinToString(",") { it.id })
    }
    if (!force && lastExtrasRenderKey == renderKey) {
        if (!colorRowOpen) {
            normalRow.visibility = if (visibleButtons.isNotEmpty()) View.VISIBLE else View.GONE
        }
        return
    }
    lastExtrasRenderKey = renderKey

    normalRow.removeAllViews()
    if (visibleButtons.isEmpty()) {
        normalRow.visibility = View.GONE
        return
    }

    val d = resources.displayMetrics.density
    val isLandscape = resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
    val baseSizePx = resources.getDimensionPixelSize(R.dimen.bottom_btn_size)
    // In portrait use generous 52dp circles when <= 4 buttons, standard bottom size for 5–6,
    // compact 42dp for 7, and a horizontal strip for 8+. In landscape honor compact bottom_btn_size
    // so everything fits vertically without scrolling, and scroll horizontally when 6+ sit in the left pane.
    val useHorizontalScroll = if (isLandscape) visibleButtons.size >= 6 else visibleButtons.size >= 8
    val btnSizePx = when {
        isLandscape -> baseSizePx
        useHorizontalScroll -> baseSizePx
        visibleButtons.size >= 7 -> minOf(baseSizePx, (42 * d).toInt())
        visibleButtons.size <= 4 -> maxOf(baseSizePx, (52 * d).toInt())
        else -> baseSizePx
    }
    val ripple = rippleColor(theme)
    val iconTint = ColorStateList.valueOf(theme.circleBtnIconTint)
    val circleDrawable: () -> GradientDrawable = {
        GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(theme.circleBtnBg)
        }
    }

    val hostRow: LinearLayout = if (useHorizontalScroll) {
        normalRow.weightSum = 1f
        val inner = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
        }
        val scroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
            addView(inner)
        }
        normalRow.addView(scroll)
        inner
    } else {
        normalRow.weightSum = visibleButtons.size.toFloat()
        normalRow
    }

    val slotMinWidthPx = (56 * d).toInt()

    visibleButtons.forEach { extra ->
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            layoutParams = if (useHorizontalScroll) {
                LinearLayout.LayoutParams(slotMinWidthPx, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    marginEnd = (4 * d).toInt()
                }
            } else {
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
        }
        val btnView: View = if (extra == RemoteExtraButton.NUMPAD) {
            Button(this).apply {
                id = R.id.btn_numpad
                text = "123"
                isAllCaps = false
                setTextColor(theme.circleBtnIconTint)
                textSize = if (visibleButtons.size >= 7 && !useHorizontalScroll) 12.5f else 14f
                setTypeface(null, Typeface.BOLD)
                setPadding(0, 0, 0, 0)
                minWidth = 0
                minimumWidth = 0
                minHeight = 0
                minimumHeight = 0
                contentDescription = extra.titleFor(context, deviceType)
                background = circleDrawable()
                layoutParams = LinearLayout.LayoutParams(btnSizePx, btnSizePx)
                setRipple(this, ripple)
            }
        } else {
            ImageButton(this).apply {
                if (extra == RemoteExtraButton.SCREEN_OFF) id = R.id.btn_screen_off
                setImageResource(extra.iconResFor(deviceType))
                scaleType = ImageView.ScaleType.CENTER_INSIDE
                val pad = (btnSizePx * 0.25f).toInt().coerceAtLeast((9 * d).toInt())
                setPadding(pad, pad, pad, pad)
                if (extra != RemoteExtraButton.COLORS) {
                    imageTintList = iconTint
                }
                contentDescription = extra.titleFor(context, deviceType)
                background = circleDrawable()
                layoutParams = LinearLayout.LayoutParams(btnSizePx, btnSizePx)
                setRipple(this, ripple)
            }
        }

        // Preserve smooth Shield/Android TV hold-to-seek for Rewind & Fast Forward;
        // all other buttons support click + long-press to open the Extra Buttons customizer.
        val shieldHoldKey = if (shieldMode) {
            when (extra) {
                RemoteExtraButton.REWIND -> ShieldProto.KEYCODE_MEDIA_REWIND
                RemoteExtraButton.FAST_FORWARD -> ShieldProto.KEYCODE_MEDIA_FAST_FORWARD
                else -> null
            }
        } else null

        if (shieldHoldKey != null) {
            setShieldHoldButton(btnView, shieldHoldKey) {
                handleExtraButtonTap(extra)
            }
        } else {
            btnView.setOnClickListener { v ->
                v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                handleExtraButtonTap(extra)
            }
            btnView.setOnLongClickListener { v ->
                v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                val dev = TvStore.active(appPrefs)
                if (dev != null) {
                    showExtraButtonsSheet(appPrefs, dev) {
                        renderRemoteExtrasBar(force = true)
                    }
                }
                true
            }
        }

        val label = TextView(this).apply {
            text = extra.labelFor(context, deviceType)
            setTextColor(theme.secondaryText)
            textSize = if (visibleButtons.size >= 7 && !useHorizontalScroll) 10f else 10.5f
            maxLines = 1
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = (5 * d).toInt() }
        }

        col.addView(btnView)
        col.addView(label)
        hostRow.addView(col)
    }

    if (!colorRowOpen) {
        normalRow.visibility = View.VISIBLE
    }
}

private fun MainActivity.handleExtraButtonTap(extra: RemoteExtraButton) {
    when (extra) {
        RemoteExtraButton.SCREEN_OFF -> {
            if (!lgMode && !sonyMode) return
            if (isDemoActive()) {
                setScreenOffButton(!currentScreenOff)
                showDemoAction(if (currentScreenOff) "Screen Off" else "Screen On")
                return
            }
            if (sonyMode) {
                val active = TvStore.active(appPrefs) ?: return
                val driver = com.nic.lgpower.devices.RemoteDriverRegistry.forDevice(active) ?: return
                val targetOff = !currentScreenOff
                setScreenOffButton(targetOff)
                val gen = switchGeneration
                sendCommand {
                    val res = driver.setScreenOff(this, appPrefs, active, targetOff)
                    if (res !is com.nic.lgpower.core.CommandResult.Success) {
                        runOnUiThread {
                            if (switchGeneration == gen && sonyMode && !isFinishing && !isDestroyed) {
                                setScreenOffButton(!targetOff)
                            }
                        }
                    }
                    res
                }
                return
            }
            if (currentScreenOff) return
            setScreenOffButton(true)
            val gen = switchGeneration
            sendCommand {
                val raw = webOsClient.turnOffScreen()
                if (raw !is com.nic.lgpower.core.CommandResult.Success) {
                    runOnUiThread {
                        if (switchGeneration == gen && lgMode && !isFinishing && !isDestroyed) {
                            setScreenOffButton(false)
                        }
                    }
                    if (raw is com.nic.lgpower.core.CommandResult.Error && WebOsClient.isNoPowerServiceError(raw.message)) {
                        return@sendCommand com.nic.lgpower.core.CommandResult.Error(
                            getString(R.string.lg_screen_off_unsupported),
                        )
                    }
                }
                raw
            }
        }
        RemoteExtraButton.PICTURE -> {
            when {
                lgMode -> showPicturePicker()
                vizioMode -> showVizioPicturePicker()
            }
        }
        RemoteExtraButton.SOUND -> {
            when {
                lgMode -> showSoundPicker()
                vizioMode -> showVizioSoundPicker()
            }
        }
        RemoteExtraButton.SOUND_OUTPUT -> {
            when {
                lgMode -> showSoundPicker(initialTab = SOUND_TAB_OUTPUT)
                sonyMode -> showSonySoundOutputPicker()
                vizioMode -> showVizioSoundPicker(initialTab = SOUND_TAB_OUTPUT)
            }
        }
        RemoteExtraButton.MORE_ACTIONS -> {
            if (!lgMode) return
            if (isDemoActive()) {
                showDemoAction("More Actions (…)")
            } else {
                sendKeyCommand { webOsClient.openMoreActions() }
            }
        }
        RemoteExtraButton.NUMPAD -> showNumpadSheet()
        RemoteExtraButton.COLORS -> {
            if (!colorRowJustDismissed) {
                slideRowId = R.id.color_buttons_row
                colorRowOpen = true
                slideRow().visibility = View.VISIBLE
                findViewById<View>(R.id.normal_bottom_row).visibility = View.GONE
            }
        }
        RemoteExtraButton.REWIND -> sendKeyCommand { dispatchActiveRemoteKey(RemoteKey.REWIND) }
        RemoteExtraButton.PLAY_PAUSE -> sendKeyCommand { dispatchActiveRemoteKey(RemoteKey.PLAY_PAUSE) }
        RemoteExtraButton.FAST_FORWARD -> sendKeyCommand { dispatchActiveRemoteKey(RemoteKey.FAST_FORWARD) }
        RemoteExtraButton.AMBIENT -> sendKeyCommand { dispatchActiveRemoteKey(RemoteKey.AMBIENT) }
        RemoteExtraButton.GUIDE -> sendKeyCommand { dispatchActiveRemoteKey(RemoteKey.GUIDE) }
        RemoteExtraButton.CAPTIONS -> {
            if (kodiMode || plexMode || jellyfinMode) {
                showMediaTracksSheet(com.nic.lgpower.devices.media.MediaTrackKind.SUBTITLE)
            } else {
                sendKeyCommand { dispatchActiveRemoteKey(RemoteKey.CAPTIONS) }
            }
        }
        RemoteExtraButton.INFO -> sendKeyCommand { dispatchActiveRemoteKey(RemoteKey.INFO) }
        RemoteExtraButton.OSD -> sendKeyCommand { dispatchActiveRemoteKey(RemoteKey.OSD) }
        RemoteExtraButton.STOP -> sendKeyCommand { dispatchActiveRemoteKey(RemoteKey.STOP) }
        RemoteExtraButton.AUDIO_TRACK -> {
            if (kodiMode || plexMode || jellyfinMode) {
                showMediaTracksSheet(com.nic.lgpower.devices.media.MediaTrackKind.AUDIO)
            } else {
                sendKeyCommand { dispatchActiveRemoteKey(RemoteKey.AUDIO_TRACK) }
            }
        }
        RemoteExtraButton.EXIT -> sendKeyCommand { dispatchActiveRemoteKey(RemoteKey.EXIT) }
        RemoteExtraButton.INSTANT_REPLAY -> sendKeyCommand { dispatchActiveRemoteKey(RemoteKey.INSTANT_REPLAY) }
        RemoteExtraButton.FIND_REMOTE -> sendKeyCommand { dispatchActiveRemoteKey(RemoteKey.FIND_REMOTE) }
        RemoteExtraButton.SEARCH -> sendKeyCommand { dispatchActiveRemoteKey(RemoteKey.SEARCH) }
        RemoteExtraButton.DEVICE_SETTINGS -> sendKeyCommand { dispatchActiveRemoteKey(RemoteKey.DEVICE_SETTINGS) }
    }
}
