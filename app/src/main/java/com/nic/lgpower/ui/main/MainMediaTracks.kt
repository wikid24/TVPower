package com.nic.lgpower.ui.main

import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.widget.doAfterTextChanged
import com.nic.lgpower.R
import com.nic.lgpower.core.AppExecutors
import com.nic.lgpower.core.CommandResult
import com.nic.lgpower.core.DemoMode
import com.nic.lgpower.core.TvStore
import com.nic.lgpower.devices.media.MediaTrack
import com.nic.lgpower.devices.media.MediaTrackKind
import com.nic.lgpower.devices.media.MediaTracksDemoData
import com.nic.lgpower.devices.media.MediaTracksResult
import com.nic.lgpower.ui.theme.ColorUtil
import com.nic.lgpower.ui.theme.ThemeManager
import com.nic.lgpower.ui.views.createDraggableBottomSheet
import java.util.concurrent.atomic.AtomicInteger

/**
 * Draggable bottom sheet for selecting Subtitle and Audio tracks on Kodi, Plex, and Jellyfin.
 *
 * - Combines Subtitles and Audio in a single 2-tab sheet so users can switch both in one visit
 *   (e.g. Japanese audio + English subtitles) without reopening menus.
 * - Automatically displays a live search/filter bar whenever a tab has 6+ tracks so large
 *   Blu-ray/remux track lists (20–40+ subtitles) are effortless to narrow down.
 * - Updates the active checkmark immediately in-place so users can audition tracks quickly.
 */
internal fun MainActivity.showMediaTracksSheet(
    initialKind: MediaTrackKind = MediaTrackKind.SUBTITLE,
) {
    if (activeMediaTracksDialog?.isShowing == true) return
    val activeDev = TvStore.active(appPrefs) ?: return
    val isKodi = TvStore.isKodi(activeDev)
    val isPlex = TvStore.isPlex(activeDev)
    val isJellyfin = TvStore.isJellyfin(activeDev)
    if (!isKodi && !isPlex && !isJellyfin) return

    val theme = ThemeManager.getActiveTheme(this)
    val accent = ThemeManager.getActiveAccentColor(this) ?: theme.btnAccentBg
    val onAccent = ColorUtil.contrastText(accent)
    val d = resources.displayMetrics.density
    fun dp(v: Int) = (v * d).toInt()
    val isDemo = DemoMode.isDemoDevice(activeDev)
    val ecosystemLabel = when {
        isKodi -> "Kodi"
        isPlex -> "Plex"
        else -> "Jellyfin"
    }

    val sheet = createDraggableBottomSheet(
        theme = theme,
        horizontalPaddingDp = 16,
        bottomPaddingDp = 16,
        defaultHeightFraction = 0.34f,
    )
    val root = sheet.sheetRoot

    val loadGen = AtomicInteger(0)
    val selectGen = AtomicInteger(0)
    var activeKind = initialKind
    var currentResult: MediaTracksResult? = null
    var filterQuery = ""
    var demoActiveSubId: String? = "0"
    var demoActiveAudioId: String? = "a0"
    var kodiSubOffsetMs = 0
    var kodiAudioOffsetMs = 0

    // ─── Header Row ──────────────────────────────────────────────────────────────
    val headerRow = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply { bottomMargin = dp(10) }
    }
    val titleCol = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
    }
    val titleView = TextView(this).apply {
        text = getString(R.string.media_tracks_title)
        textSize = 16.5f
        setTypeface(null, Typeface.BOLD)
        setTextColor(theme.primaryText)
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }
    val subtitleView = TextView(this).apply {
        text = currentMediaNowPlaying?.title?.takeIf { it.isNotBlank() } ?: ecosystemLabel
        textSize = 12f
        setTextColor(theme.secondaryText)
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dp(1) }
    }
    titleCol.addView(titleView)
    titleCol.addView(subtitleView)

    val refreshBtn = ImageButton(this).apply {
        setImageResource(R.drawable.ic_refresh)
        imageTintList = ColorStateList.valueOf(theme.secondaryText)
        scaleType = ImageView.ScaleType.CENTER_INSIDE
        setPadding(dp(8), dp(8), dp(8), dp(8))
        contentDescription = getString(R.string.media_tracks_refresh)
        background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(theme.surfaceBg)
        }
        layoutParams = LinearLayout.LayoutParams(dp(34), dp(34)).apply { marginEnd = dp(8) }
    }
    val closeBtn = TextView(this).apply {
        text = "✕"
        textSize = 15f
        setTypeface(null, Typeface.BOLD)
        setTextColor(theme.secondaryText)
        gravity = Gravity.CENTER
        contentDescription = getString(R.string.common_close)
        isClickable = true
        isFocusable = true
        background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(theme.surfaceBg)
        }
        layoutParams = LinearLayout.LayoutParams(dp(34), dp(34))
        setOnClickListener { sheet.dialog.dismiss() }
    }
    headerRow.addView(titleCol)
    headerRow.addView(refreshBtn)
    headerRow.addView(closeBtn)
    root.addView(headerRow)

    // ─── Segmented Tab Row (Subtitles | Audio) ──────────────────────────────────
    val tabTrack = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        setPadding(dp(4), dp(4), dp(4), dp(4))
        background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 14f * d
            setColor(theme.surfaceBg)
            setStroke(dp(1).coerceAtLeast(1), theme.btnGhostBorder)
        }
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply { bottomMargin = dp(10) }
    }
    fun makeTabPill(): TextView = TextView(this).apply {
        textSize = 13f
        setTypeface(null, Typeface.BOLD)
        gravity = Gravity.CENTER
        setPadding(dp(10), dp(8), dp(10), dp(8))
        isClickable = true
        isFocusable = true
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
    }
    val tabSubs = makeTabPill()
    val tabAudio = makeTabPill()
    tabTrack.addView(tabSubs)
    tabTrack.addView(tabAudio)
    root.addView(tabTrack)

    // ─── Live Filter Row (auto-shown when active tab has 6+ tracks) ─────────────
    val searchRow = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(12), dp(2), dp(6), dp(2))
        background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 12f * d
            setColor(theme.surfaceBg)
            setStroke(dp(1).coerceAtLeast(1), theme.btnGhostBorder)
        }
        visibility = View.GONE
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            dp(40),
        ).apply { bottomMargin = dp(10) }
    }
    val searchInput = EditText(this).apply {
        hint = getString(R.string.media_tracks_filter_hint)
        setHintTextColor(theme.secondaryText)
        setTextColor(theme.primaryText)
        textSize = 13.5f
        background = null
        isSingleLine = true
        imeOptions = EditorInfo.IME_ACTION_DONE
        setPadding(0, 0, dp(6), 0)
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)
    }
    val clearFilterBtn = TextView(this).apply {
        text = "✕"
        textSize = 13f
        setTextColor(theme.secondaryText)
        gravity = Gravity.CENTER
        isClickable = true
        isFocusable = true
        visibility = View.GONE
        layoutParams = LinearLayout.LayoutParams(dp(28), dp(28))
        setOnClickListener { searchInput.setText("") }
    }
    searchRow.addView(searchInput)
    searchRow.addView(clearFilterBtn)
    root.addView(searchRow)

    // ─── Scrollable Content Container ────────────────────────────────────────────
    // Fixed initial height (half-screen total, freely resizable via top drag handle) so switching
    // between Subtitles and Audio never jumps or resizes the sheet.
    val scroll = ScrollView(this).apply {
        isVerticalScrollBarEnabled = true
        isFillViewport = true
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            sheet.defaultHeightPx.coerceAtLeast(dp(220)),
        )
    }
    val contentCol = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        layoutParams = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
        )
    }
    scroll.addView(contentCol)
    root.addView(scroll)

    // ─── Kodi Subtitle & Audio Sync Offset Bar (pinned cleanly below track list) ─
    val syncBar = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(12), dp(9), dp(12), dp(9))
        background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 12f * d
            setColor(theme.surfaceBg)
            setStroke(dp(1).coerceAtLeast(1), theme.btnGhostBorder)
        }
        visibility = View.GONE
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dp(10) }
    }
    val syncHeaderRow = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply { bottomMargin = dp(7) }
    }
    val syncTitleTv = TextView(this).apply {
        textSize = 12.5f
        setTypeface(null, Typeface.BOLD)
        setTextColor(theme.primaryText)
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
    }
    val syncDeltaTv = TextView(this).apply {
        textSize = 12f
        setTypeface(null, Typeface.BOLD)
        setTextColor(theme.secondaryText)
        maxLines = 1
    }
    val syncResetBtn = TextView(this).apply {
        text = getString(R.string.media_tracks_sync_reset)
        textSize = 11f
        setTypeface(null, Typeface.BOLD)
        setTextColor(theme.secondaryText)
        setPadding(dp(8), dp(2), dp(8), dp(2))
        isClickable = true
        isFocusable = true
        visibility = View.GONE
        background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 6f * d
            setColor(ColorUtil.withAlpha(theme.windowBg, 0xCC))
            setStroke(dp(1).coerceAtLeast(1), theme.btnGhostBorder)
        }
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply { marginStart = dp(8) }
    }
    syncHeaderRow.addView(syncTitleTv)
    syncHeaderRow.addView(syncDeltaTv)
    syncHeaderRow.addView(syncResetBtn)
    syncBar.addView(syncHeaderRow)

    val syncButtonsRow = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        layoutDirection = View.LAYOUT_DIRECTION_LTR
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        )
    }
    fun makeSyncStepBtn(label: String, isCoarse: Boolean, hasStartMargin: Boolean): TextView = TextView(this).apply {
        text = label
        textSize = 12f
        setTypeface(null, Typeface.BOLD)
        setTextColor(if (isCoarse) theme.primaryText else theme.primaryText)
        gravity = Gravity.CENTER
        setPadding(dp(6), dp(8), dp(6), dp(8))
        isClickable = true
        isFocusable = true
        background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 10f * d
            setColor(if (isCoarse) ColorUtil.withAlpha(accent, 0x22) else theme.circleBtnBg)
            if (isCoarse) setStroke(dp(1).coerceAtLeast(1), ColorUtil.withAlpha(accent, 0x66))
        }
        layoutParams = LinearLayout.LayoutParams(
            0,
            LinearLayout.LayoutParams.WRAP_CONTENT,
            1f,
        ).apply { if (hasStartMargin) marginStart = dp(6) }
    }
    val syncMinus1sBtn = makeSyncStepBtn(getString(R.string.media_tracks_sync_minus_1s), isCoarse = true, hasStartMargin = false)
    val syncMinusFineBtn = makeSyncStepBtn(getString(R.string.media_tracks_sync_earlier_fmt, 100), isCoarse = false, hasStartMargin = true)
    val syncPlusFineBtn = makeSyncStepBtn(getString(R.string.media_tracks_sync_later_fmt, 100), isCoarse = false, hasStartMargin = true)
    val syncPlus1sBtn = makeSyncStepBtn(getString(R.string.media_tracks_sync_plus_1s), isCoarse = true, hasStartMargin = true)
    syncButtonsRow.addView(syncMinus1sBtn)
    syncButtonsRow.addView(syncMinusFineBtn)
    syncButtonsRow.addView(syncPlusFineBtn)
    syncButtonsRow.addView(syncPlus1sBtn)
    syncBar.addView(syncButtonsRow)
    if (isKodi) root.addView(syncBar)

    fun formatSyncDelta(deltaMs: Int): String {
        val absMs = kotlin.math.abs(deltaMs)
        return when {
            deltaMs == 0 -> getString(R.string.media_tracks_sync_delta_zero)
            absMs >= 1000 -> {
                val secStr = String.format(java.util.Locale.US, "%.1f", absMs / 1000.0).removeSuffix(".0")
                if (deltaMs > 0) getString(R.string.media_tracks_sync_delta_sec_pos_fmt, secStr)
                else getString(R.string.media_tracks_sync_delta_sec_neg_fmt, secStr)
            }
            deltaMs > 0 -> getString(R.string.media_tracks_sync_delta_pos_fmt, absMs)
            else -> getString(R.string.media_tracks_sync_delta_neg_fmt, absMs)
        }
    }

    fun updateSyncBar() {
        if (!isKodi) return
        val res = currentResult
        val showSync = res != null && !res.nothingPlaying && res.error == null
        syncBar.visibility = if (showSync) View.VISIBLE else View.GONE
        if (!showSync) return
        val isSubTab = activeKind == MediaTrackKind.SUBTITLE
        val delta = if (isSubTab) kodiSubOffsetMs else kodiAudioOffsetMs
        syncTitleTv.text = getString(if (isSubTab) R.string.media_tracks_sub_sync_title else R.string.media_tracks_audio_sync_title)
        syncDeltaTv.text = formatSyncDelta(delta)
        syncDeltaTv.setTextColor(if (delta == 0) theme.secondaryText else accent)
        syncResetBtn.visibility = if (delta != 0) View.VISIBLE else View.GONE
    }

    fun nudgeSync(deltaMs: Int) {
        if (deltaMs == 0) return
        val isSubTab = activeKind == MediaTrackKind.SUBTITLE
        if (isSubTab) {
            kodiSubOffsetMs += deltaMs
        } else {
            kodiAudioOffsetMs += deltaMs
        }
        updateSyncBar()
        if (isDemo) return
        AppExecutors.io {
            val res = if (isSubTab) {
                kodiClient.nudgeSubtitleDelay(deltaMs, activeDev.ip, activeDev.clientKey)
            } else {
                kodiClient.nudgeAudioDelay(deltaMs, activeDev.ip, activeDev.clientKey)
            }
            if (res !is CommandResult.Success) {
                runOnUiThread {
                    if (!isFinishing && !isDestroyed && sheet.dialog.isShowing) {
                        if (isSubTab) kodiSubOffsetMs -= deltaMs else kodiAudioOffsetMs -= deltaMs
                        updateSyncBar()
                        val msg = (res as? CommandResult.Error)?.message
                            ?: getString(R.string.media_tracks_switch_failed)
                        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
    }
    syncMinus1sBtn.setOnClickListener { v ->
        v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        nudgeSync(-1000)
    }
    syncMinusFineBtn.setOnClickListener { v ->
        v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        nudgeSync(-100)
    }
    syncPlusFineBtn.setOnClickListener { v ->
        v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        nudgeSync(100)
    }
    syncPlus1sBtn.setOnClickListener { v ->
        v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        nudgeSync(1000)
    }
    syncResetBtn.setOnClickListener { v ->
        v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        val isSubTab = activeKind == MediaTrackKind.SUBTITLE
        val cur = if (isSubTab) kodiSubOffsetMs else kodiAudioOffsetMs
        if (cur != 0) nudgeSync(-cur)
    }

    fun styleTabs() {
        val res = currentResult
        val subCount = res?.subtitles?.size
        val audCount = res?.audioTracks?.size
        tabSubs.text = if (subCount != null) {
            getString(R.string.media_tracks_tab_subtitles_count_fmt, subCount)
        } else {
            getString(R.string.action_subtitles)
        }
        tabAudio.text = if (audCount != null) {
            getString(R.string.media_tracks_tab_audio_count_fmt, audCount)
        } else {
            getString(R.string.media_tracks_tab_audio)
        }

        fun applyPill(tv: TextView, selected: Boolean) {
            tv.setTextColor(if (selected) onAccent else theme.secondaryText)
            tv.background = if (selected) {
                GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = 10f * d
                    setColor(accent)
                }
            } else {
                null
            }
        }
        applyPill(tabSubs, activeKind == MediaTrackKind.SUBTITLE)
        applyPill(tabAudio, activeKind == MediaTrackKind.AUDIO)
    }

    fun makeBadge(label: String, highlighted: Boolean = false): TextView = TextView(this).apply {
        text = label
        textSize = 10.5f
        setTypeface(null, Typeface.BOLD)
        setTextColor(if (highlighted) onAccent else theme.secondaryText)
        setPadding(dp(6), dp(2), dp(6), dp(2))
        background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 6f * d
            setColor(if (highlighted) accent else ColorUtil.withAlpha(theme.windowBg, 0xCC))
        }
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply { marginStart = dp(6) }
    }

    lateinit var loadTracks: () -> Unit
    lateinit var renderContent: () -> Unit

    fun selectTrack(kind: MediaTrackKind, trackId: String?) {
        val res = currentResult ?: return
        val prevRes = res
        val sGen = selectGen.incrementAndGet()
        val updated = when (kind) {
            MediaTrackKind.SUBTITLE -> res.copy(
                subtitlesEnabled = trackId != null,
                activeSubtitleId = trackId,
                subtitles = res.subtitles.map { it.copy(isActive = trackId != null && it.id == trackId) },
            )
            MediaTrackKind.AUDIO -> res.copy(
                activeAudioId = trackId,
                audioTracks = res.audioTracks.map { it.copy(isActive = it.id == trackId) },
            )
        }
        currentResult = updated
        if (isDemo) {
            if (kind == MediaTrackKind.SUBTITLE) demoActiveSubId = trackId else demoActiveAudioId = trackId
            renderContent()
            return
        }
        renderContent()

        AppExecutors.io {
            val cmdRes: CommandResult = when {
                isKodi -> when (kind) {
                    MediaTrackKind.SUBTITLE -> kodiClient.setSubtitleTrack(
                        subtitleIndex = trackId?.toIntOrNull(),
                        playerId = res.playerId,
                        address = activeDev.ip,
                        creds = activeDev.clientKey,
                    )
                    MediaTrackKind.AUDIO -> {
                        val idx = trackId?.toIntOrNull()
                        if (idx != null) {
                            kodiClient.setAudioTrack(idx, res.playerId, activeDev.ip, activeDev.clientKey)
                        } else CommandResult.Error("Invalid audio track")
                    }
                }
                isJellyfin -> when (kind) {
                    MediaTrackKind.SUBTITLE -> jellyfinClient.setSubtitleTrack(
                        streamIndex = trackId?.toIntOrNull(),
                        address = activeDev.ip,
                        authRaw = activeDev.clientKey,
                    )
                    MediaTrackKind.AUDIO -> {
                        val idx = trackId?.toIntOrNull()
                        if (idx != null) {
                            jellyfinClient.setAudioTrack(idx, activeDev.ip, activeDev.clientKey)
                        } else CommandResult.Error("Invalid audio track")
                    }
                }
                isPlex -> when (kind) {
                    MediaTrackKind.SUBTITLE -> plexClient.setSubtitleTrack(
                        deviceId = activeDev.id,
                        streamId = trackId,
                        partId = res.plexPartId,
                        serverAddress = res.plexServerAddress,
                        mediaType = res.mediaType,
                        address = activeDev.ip,
                        targetId = activeDev.clientKey,
                    )
                    MediaTrackKind.AUDIO -> {
                        if (trackId != null) {
                            plexClient.setAudioTrack(
                                deviceId = activeDev.id,
                                streamId = trackId,
                                partId = res.plexPartId,
                                serverAddress = res.plexServerAddress,
                                mediaType = res.mediaType,
                                address = activeDev.ip,
                                targetId = activeDev.clientKey,
                            )
                        } else CommandResult.Error("Invalid audio track")
                    }
                }
                else -> CommandResult.Error("Unsupported device")
            }
            if (cmdRes !is CommandResult.Success) {
                runOnUiThread {
                    if (!isFinishing && !isDestroyed && sheet.dialog.isShowing && selectGen.get() == sGen) {
                        currentResult = prevRes
                        renderContent()
                        val msg = (cmdRes as? CommandResult.Error)?.message
                            ?: getString(R.string.media_tracks_switch_failed)
                        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
    }

    fun addTrackRow(
        primaryLabel: String,
        secondaryDetail: String,
        isActive: Boolean,
        isDefault: Boolean = false,
        isForced: Boolean = false,
        isSdh: Boolean = false,
        onClick: () -> Unit,
    ) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(10))
            isClickable = true
            isFocusable = true
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 12f * d
                setColor(
                    if (isActive) ColorUtil.withAlpha(accent, 0x26) else theme.surfaceBg,
                )
                setStroke(
                    dp(1).coerceAtLeast(1),
                    if (isActive) accent else theme.btnGhostBorder,
                )
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp(7) }
            setOnClickListener { v ->
                v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                onClick()
            }
        }

        val textCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        val topLine = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
        }
        val titleTv = TextView(this).apply {
            text = primaryLabel
            textSize = 14f
            setTypeface(null, if (isActive) Typeface.BOLD else Typeface.NORMAL)
            setTextColor(theme.primaryText)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
        }
        topLine.addView(titleTv)
        if (isForced) topLine.addView(makeBadge(getString(R.string.media_tracks_badge_forced)))
        if (isSdh) topLine.addView(makeBadge(getString(R.string.media_tracks_badge_sdh)))
        if (isDefault) topLine.addView(makeBadge(getString(R.string.media_tracks_badge_default)))
        textCol.addView(topLine)

        if (secondaryDetail.isNotBlank()) {
            val detailTv = TextView(this).apply {
                text = secondaryDetail
                textSize = 11.5f
                setTextColor(theme.secondaryText)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = dp(2) }
            }
            textCol.addView(detailTv)
        }

        row.addView(textCol)

        if (isActive) {
            val check = TextView(this).apply {
                text = "✓"
                textSize = 15f
                setTypeface(null, Typeface.BOLD)
                setTextColor(accent)
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(dp(24), dp(24)).apply { marginStart = dp(8) }
            }
            row.addView(check)
        }

        contentCol.addView(row)
    }

    fun showStatusMessage(message: String, actionLabel: String? = null, onAction: (() -> Unit)? = null) {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(16), dp(28), dp(16), dp(24))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
        }
        val tv = TextView(this).apply {
            text = message
            textSize = 13.5f
            setTextColor(theme.secondaryText)
            gravity = Gravity.CENTER
        }
        box.addView(tv)
        if (actionLabel != null && onAction != null) {
            val btn = TextView(this).apply {
                text = actionLabel
                textSize = 13f
                setTypeface(null, Typeface.BOLD)
                setTextColor(onAccent)
                gravity = Gravity.CENTER
                setPadding(dp(18), dp(9), dp(18), dp(9))
                isClickable = true
                isFocusable = true
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = 99f * d
                    setColor(accent)
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = dp(14) }
                setOnClickListener { v ->
                    v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    onAction()
                }
            }
            box.addView(btn)
        }
        contentCol.addView(box)
    }

    renderContent = {
        styleTabs()
        updateSyncBar()
        contentCol.removeAllViews()
        val res = currentResult
        if (res == null) {
            searchRow.visibility = View.GONE
            val box = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(dp(16), dp(32), dp(16), dp(24))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                )
            }
            val spinner = ProgressBar(this).apply {
                indeterminateTintList = ColorStateList.valueOf(accent)
                layoutParams = LinearLayout.LayoutParams(dp(30), dp(30))
            }
            val label = TextView(this).apply {
                text = getString(R.string.media_tracks_loading)
                textSize = 13f
                setTextColor(theme.secondaryText)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = dp(10) }
            }
            box.addView(spinner)
            box.addView(label)
            contentCol.addView(box)
        } else if (res.nothingPlaying) {
            searchRow.visibility = View.GONE
            subtitleView.text = ecosystemLabel
            showStatusMessage(
                message = getString(R.string.media_tracks_nothing_playing_fmt, ecosystemLabel),
                actionLabel = getString(R.string.media_tracks_refresh),
                onAction = { loadTracks() },
            )
        } else if (res.needsServerSetup && isPlex) {
            searchRow.visibility = View.GONE
            showStatusMessage(
                message = res.error ?: getString(R.string.media_tracks_plex_needs_server),
                actionLabel = getString(R.string.media_tracks_open_library_setup),
                onAction = {
                    sheet.dialog.dismiss()
                    showMediaLibrarySheet()
                },
            )
        } else if (res.error != null) {
            searchRow.visibility = View.GONE
            showStatusMessage(
                message = res.error,
                actionLabel = getString(R.string.media_tracks_refresh),
                onAction = { loadTracks() },
            )
        } else {
            if (res.mediaTitle.isNotBlank()) subtitleView.text = res.mediaTitle
            val tracks: List<MediaTrack> = if (activeKind == MediaTrackKind.SUBTITLE) {
                res.subtitles
            } else {
                res.audioTracks
            }
            // Keep filter bar visibility consistent across both tabs (based on the larger tab) so
            // switching between Subtitles and Audio never shifts the sheet height.
            val showFilter = maxOf(res.subtitles.size, res.audioTracks.size) >= 6
            searchRow.visibility = if (showFilter) View.VISIBLE else View.GONE
            val q = if (showFilter) filterQuery.trim().lowercase() else ""

            if (activeKind == MediaTrackKind.SUBTITLE) {
                val offLabel = getString(R.string.media_tracks_off)
                if (q.isEmpty() || offLabel.lowercase().contains(q) || "none".contains(q) || "disable".contains(q)) {
                    addTrackRow(
                        primaryLabel = offLabel,
                        secondaryDetail = getString(R.string.media_tracks_off_desc),
                        isActive = !res.subtitlesEnabled || res.activeSubtitleId == null,
                        onClick = { selectTrack(MediaTrackKind.SUBTITLE, null) },
                    )
                }
            }

            val filtered = if (q.isEmpty()) {
                tracks
            } else {
                tracks.filter { t ->
                    t.title.lowercase().contains(q) ||
                        t.detail.lowercase().contains(q) ||
                        t.language.lowercase().contains(q) ||
                        (t.isForced && "forced".contains(q)) ||
                        (t.isHearingImpaired && ("sdh".contains(q) || "hearing".contains(q))) ||
                        (t.isDefault && "default".contains(q))
                }
            }

            if (filtered.isEmpty()) {
                val emptyMsg = when {
                    q.isNotEmpty() -> getString(R.string.media_tracks_no_matches_fmt, filterQuery.trim())
                    activeKind == MediaTrackKind.SUBTITLE -> getString(R.string.media_tracks_none_subtitles)
                    else -> getString(R.string.media_tracks_none_audio)
                }
                showStatusMessage(emptyMsg)
            } else {
                filtered.forEach { t ->
                    addTrackRow(
                        primaryLabel = t.title,
                        secondaryDetail = t.detail,
                        isActive = t.isActive,
                        isDefault = t.isDefault,
                        isForced = t.isForced,
                        isSdh = t.isHearingImpaired,
                        onClick = { selectTrack(t.kind, t.id) },
                    )
                }
            }
        }
    }

    loadTracks = {
        val gen = loadGen.incrementAndGet()
        currentResult = null
        renderContent()
        if (isDemo) {
            val demoTitle = currentMediaNowPlaying?.title ?: when {
                isKodi -> "Dune: Part Two"
                isPlex -> "Half Loop"
                else -> "Interstellar"
            }
            currentResult = MediaTracksDemoData.sample(
                mediaTitle = demoTitle,
                activeSubId = demoActiveSubId,
                activeAudioId = demoActiveAudioId,
            )
            renderContent()
        } else {
            AppExecutors.io {
                val loaded = when {
                    isKodi -> kodiClient.getTracks(activeDev.ip, activeDev.clientKey)
                    isJellyfin -> jellyfinClient.getTracks(activeDev.ip, activeDev.clientKey)
                    else -> plexClient.getTracks(activeDev.id, activeDev.ip, activeDev.clientKey)
                }
                runOnUiThread {
                    if (isFinishing || isDestroyed || !sheet.dialog.isShowing || loadGen.get() != gen) return@runOnUiThread
                    selectGen.incrementAndGet()
                    currentResult = loaded
                    renderContent()
                }
            }
        }
    }

    fun switchTab(kind: MediaTrackKind) {
        if (activeKind == kind) return
        activeKind = kind
        filterQuery = ""
        if (searchInput.text.isNotEmpty()) searchInput.setText("")
        scroll.scrollTo(0, 0)
        renderContent()
    }

    tabSubs.setOnClickListener { v ->
        v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        switchTab(MediaTrackKind.SUBTITLE)
    }
    tabAudio.setOnClickListener { v ->
        v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        switchTab(MediaTrackKind.AUDIO)
    }
    refreshBtn.setOnClickListener { v ->
        v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        loadTracks()
    }
    searchInput.doAfterTextChanged { ed ->
        val next = ed?.toString().orEmpty()
        clearFilterBtn.visibility = if (next.isNotEmpty()) View.VISIBLE else View.GONE
        if (filterQuery != next) {
            filterQuery = next
            renderContent()
        }
    }
    activeMediaTracksDialog = sheet.dialog
    sheet.dialog.setOnDismissListener {
        loadGen.incrementAndGet()
        selectGen.incrementAndGet()
        if (activeMediaTracksDialog === sheet.dialog) activeMediaTracksDialog = null
    }

    sheet.bindScrollableContent(scroll, titleCol)
    sheet.show()
    loadTracks()
}
