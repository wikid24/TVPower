package com.nic.lgpower.ui.main.pc

import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.text.TextUtils
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.nic.lgpower.R
import com.nic.lgpower.core.AppExecutors
import com.nic.lgpower.core.TvStore
import com.nic.lgpower.devices.pc.PcFileTransferManager
import com.nic.lgpower.devices.pc.PcShortcutStore
import com.nic.lgpower.devices.pc.WifiPcClient
import com.nic.lgpower.devices.pc.WifiPcProto
import com.nic.lgpower.ui.localizedLabel
import com.nic.lgpower.ui.main.MainActivity
import com.nic.lgpower.ui.theme.ColorUtil
import com.nic.lgpower.ui.theme.ThemeConfig
import com.nic.lgpower.ui.theme.ThemeManager
import com.nic.lgpower.ui.views.UiKit
import com.nic.lgpower.ui.views.WrapLayout
import com.nic.lgpower.ui.views.createDraggableBottomSheet
import java.nio.charset.StandardCharsets

/**
 * Returns `true` when [spec] is `action:share` or `action:send_files` and sharing is currently
 * unavailable (Bluetooth PC, older PC Server without `CAP_SHARING`, or `Disable Sharing` enabled).
 */
internal fun MainActivity.isPcSharingActionDimmed(spec: String): Boolean {
    val sys = PcShortcutStore.SystemAction.fromSpec(spec) ?: return false
    if (sys != PcShortcutStore.SystemAction.SHARE && sys != PcShortcutStore.SystemAction.SEND_FILES) {
        return false
    }
    if (!wifiPcMode) return true
    if (isDemoActive()) return false
    if (!wifiPc.isConnected()) return false
    return wifiPc.sharingAvailability() != WifiPcClient.SharingAvailability.ENABLED
}

private fun MainActivity.ensureWifiSharingReady(actionLabel: String): TvStore.Tv? {
    if (!wifiPcMode) {
        Toast.makeText(this, getString(R.string.pc_action_requires_wifi_fmt, actionLabel), Toast.LENGTH_SHORT).show()
        return null
    }
    if (isDemoActive()) {
        showDemoAction(actionLabel)
        return null
    }
    if (!wifiPc.isConnected()) {
        reconnectActivePc(userTappedBanner = true)
        Toast.makeText(this, getString(R.string.pc_connecting), Toast.LENGTH_SHORT).show()
        return null
    }
    val active = TvStore.active(appPrefs) ?: return null
    when (wifiPc.sharingAvailability()) {
        WifiPcClient.SharingAvailability.UNSUPPORTED -> {
            // Re-handshake live in case the user just updated TV Power PC Server on their computer
            wifiPc.reconnectNow()
            Toast.makeText(this, R.string.pc_sharing_update_server_toast, Toast.LENGTH_LONG).show()
            return null
        }
        WifiPcClient.SharingAvailability.DISABLED -> {
            Toast.makeText(
                this,
                getString(R.string.pc_sharing_disabled_toast_fmt, active.name),
                Toast.LENGTH_LONG,
            ).show()
            return null
        }
        WifiPcClient.SharingAvailability.ENABLED -> return active
    }
}

internal fun MainActivity.dismissPcSharingDialogs() {
    runCatching { activePcShareDialog?.dismiss() }
    activePcShareDialog = null
    runCatching { activePcTransferQueueDialog?.dismiss() }
    activePcTransferQueueDialog = null
    runCatching { activePcCancelDialog?.dismiss() }
    activePcCancelDialog = null
}

/** Opens Android's multi-document picker to send one or more files to the active Wi-Fi PC. */
internal fun MainActivity.launchPcFilePicker() {
    val active = ensureWifiSharingReady(
        PcShortcutStore.SystemAction.SEND_FILES.localizedLabel(this),
    ) ?: return
    if (!PcFileTransferManager.canEnqueueFor(active.id)) {
        val curName = PcFileTransferManager.currentState().deviceName.ifBlank { getString(R.string.pc_default_name) }
        Toast.makeText(this, getString(R.string.pc_xfer_busy_other_device_fmt, curName), Toast.LENGTH_LONG).show()
        showPcTransferQueueSheet()
        return
    }
    pendingFileShareDeviceId = active.id
    try {
        pcFilePickerLauncher.launch(arrayOf("*/*"))
    } catch (_: Exception) {
        pendingFileShareDeviceId = null
        Toast.makeText(this, R.string.pc_xfer_err_source_unreadable, Toast.LENGTH_SHORT).show()
    }
}

internal fun MainActivity.onPcFilesPicked(uris: List<Uri>) {
    val savedId = pendingFileShareDeviceId
    pendingFileShareDeviceId = null
    val device = savedId?.let { id -> TvStore.list(appPrefs).firstOrNull { it.id == id } }
        ?: TvStore.active(appPrefs)
    if (uris.isEmpty() || device == null || !TvStore.isWifiPc(device)) return
    // Best-effort read permission persistence before handing off to Foreground Service
    val persistedGrants = HashSet<String>()
    uris.forEach { uri ->
        val ok = runCatching {
            contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            true
        }.getOrDefault(false)
        if (ok) persistedGrants.add(uri.toString())
    }
    PcFileTransferManager.enqueueUris(
        context = this,
        device = device,
        uris = uris,
        persistedGrantUris = persistedGrants,
        onRejectedBusy = { busyName ->
            runOnUiThread {
                if (!isFinishing && !isDestroyed) {
                    Toast.makeText(
                        this,
                        getString(R.string.pc_xfer_busy_other_device_fmt, busyName.ifBlank { getString(R.string.pc_default_name) }),
                        Toast.LENGTH_LONG,
                    ).show()
                    showPcTransferQueueSheet()
                }
            }
        },
    )
}

/**
 * Opens the compact Clipboard & Link Sharing bottom sheet for the active Wi-Fi PC.
 */
internal fun MainActivity.openPcShareSheet() {
    val active = ensureWifiSharingReady(PcShortcutStore.SystemAction.SHARE.label) ?: return
    runCatching { activePcShareDialog?.dismiss() }
    val theme = ThemeManager.getActiveTheme(this)
    val accent = ThemeManager.getActiveAccentColor(this) ?: theme.btnAccentBg
    val d = resources.displayMetrics.density
    fun dp(v: Int) = (v * d).toInt()

    val sheet = createDraggableBottomSheet(
        theme = theme,
        horizontalPaddingDp = 18,
        bottomPaddingDp = 22,
        defaultHeightFraction = 0.64f,
    )
    val dialog = sheet.dialog
    activePcShareDialog = dialog
    dialog.setOnDismissListener {
        if (activePcShareDialog === dialog) activePcShareDialog = null
    }
    val root = sheet.sheetRoot

    val titleView = TextView(this).apply {
        text = getString(R.string.pc_share_title_fmt, active.name)
        textSize = 18f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(theme.primaryText)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).also { it.bottomMargin = dp(12) }
    }
    root.addView(titleView)

    val scroll = object : ScrollView(this) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val mode = View.MeasureSpec.getMode(heightMeasureSpec)
            val size = View.MeasureSpec.getSize(heightMeasureSpec)
            val maxH = (resources.displayMetrics.heightPixels * 0.72f).toInt()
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
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        )
    }
    val content = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        layoutParams = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
        )
    }
    scroll.addView(content)
    root.addView(scroll)

    fun makeActionBtn(label: String, primary: Boolean, enabled: Boolean = true, onClick: () -> Unit): TextView {
        return TextView(this).apply {
            text = label
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setPadding(dp(13), dp(8), dp(13), dp(8))
            setTextColor(if (primary) ColorUtil.contrastText(accent) else theme.primaryText)
            background = GradientDrawable().apply {
                cornerRadius = 10f * d
                if (primary) {
                    setColor(accent)
                } else {
                    setColor(theme.circleBtnBg)
                    setStroke(dp(1), theme.btnGhostBorder)
                }
            }
            alpha = if (enabled) 1f else 0.4f
            isEnabled = enabled
            isClickable = enabled
            isFocusable = enabled
            if (enabled) {
                UiKit.applyRipple(this, theme, radiusDp = 10f)
                setOnClickListener {
                    it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    onClick()
                }
            }
        }
    }

    fun countClipboardLines(text: String): Int {
        if (text.isEmpty()) return 0
        var lines = 1
        var i = 0
        val len = text.length
        while (i < len) {
            val c = text[i]
            if (c == '\n') {
                lines++
            } else if (c == '\r') {
                lines++
                if (i + 1 < len && text[i + 1] == '\n') i++
            }
            i++
        }
        return lines
    }

    fun bindOverflowMeta(previewTv: TextView, metaTv: TextView, fullText: String) {
        metaTv.visibility = View.GONE
        if (fullText.isBlank()) return
        val cappedPreview = fullText.length > 600
        previewTv.post {
            val layout = previewTv.layout
            val truncatedByLayout = layout != null && (
                layout.lineCount > 3 ||
                    (layout.lineCount > 0 && layout.getEllipsisCount(layout.lineCount - 1) > 0)
                )
            if (cappedPreview || truncatedByLayout) {
                val nf = java.text.NumberFormat.getIntegerInstance()
                val charsStr = nf.format(fullText.length)
                val lineCount = countClipboardLines(fullText)
                metaTv.text = if (lineCount > 1) {
                    getString(R.string.pc_share_meta_chars_lines_fmt, charsStr, nf.format(lineCount))
                } else {
                    getString(R.string.pc_share_meta_chars_fmt, charsStr)
                }
                metaTv.visibility = View.VISIBLE
            }
        }
    }

    fun makeCard(sectionTitle: String): Pair<LinearLayout, TextView> {
        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(2), dp(6), dp(2), dp(6))
        }
        headerRow.addView(TextView(this).apply {
            text = sectionTitle
            isAllCaps = true
            textSize = 11f
            letterSpacing = 0.06f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(theme.sectionLabel)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        val metaTv = TextView(this).apply {
            textSize = 11f
            setTextColor(theme.secondaryText)
            maxLines = 1
            visibility = View.GONE
        }
        headerRow.addView(metaTv)
        content.addView(headerRow)

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = GradientDrawable().apply {
                cornerRadius = 14f * d
                setColor(theme.surfaceBg)
                setStroke(dp(1), theme.divider)
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).also { it.bottomMargin = dp(10) }
        }.also { content.addView(it) }
        return card to metaTv
    }

    // 1. Phone Clipboard -> PC (strict plain text only: strips rich text/HTML, rejects images/URIs/Intents)
    val (phoneCard, phoneMetaTv) = makeCard(getString(R.string.pc_share_phone_clipboard))
    val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
    val clip = runCatching { cm?.primaryClip }.getOrNull()
    val clipDesc = clip?.description
    val hasClipItem = clip != null && clip.itemCount > 0
    val isSensitive = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
        clipDesc?.extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE, false) == true
    val isTextClip = clipDesc != null && (
        clipDesc.hasMimeType(ClipDescription.MIMETYPE_TEXT_PLAIN) ||
            clipDesc.hasMimeType(ClipDescription.MIMETYPE_TEXT_HTML)
        )
    val phoneText = if (clip != null && clip.itemCount > 0 && isTextClip) {
        runCatching {
            val item = clip.getItemAt(0)
            // Prefer item.text (automatically strips Android Spanned rich-text styling to clean plain UTF-8);
            // fall back to stripping HTML only when a clipboard entry provides htmlText without plain text.
            // Never call coerceToText(), which would stringify file/image content:// URIs or Intents.
            val plain = item.text?.toString()
            if (!plain.isNullOrEmpty()) {
                plain
            } else {
                val html = item.htmlText
                if (!html.isNullOrBlank()) {
                    android.text.Html.fromHtml(html, android.text.Html.FROM_HTML_MODE_LEGACY).toString()
                } else ""
            }
        }.getOrDefault("")
    } else ""
    val isNonTextClip = hasClipItem && !isTextClip
    // O(1) oversized guard before UTF-8 encoding (each UTF-16 char is >= 1 UTF-8 byte)
    val phoneUtf8Bytes = when {
        phoneText.isEmpty() -> 0
        phoneText.length > WifiPcProto.MAX_CLIPBOARD_BYTES -> phoneText.length
        else -> phoneText.toByteArray(StandardCharsets.UTF_8).size
    }
    val phoneTooLarge = phoneUtf8Bytes > WifiPcProto.MAX_CLIPBOARD_BYTES
    val phoneUrl = if (!isSensitive && !phoneTooLarge) WifiPcProto.extractHttpUrl(phoneText) else null

    val phonePreview = TextView(this).apply {
        text = when {
            isNonTextClip -> getString(R.string.pc_share_phone_non_text)
            phoneText.isBlank() -> getString(R.string.pc_share_phone_empty)
            phoneTooLarge -> getString(
                R.string.pc_share_too_large_size_fmt,
                PcFileTransferManager.formatBytes(phoneUtf8Bytes.toLong()),
            )
            isSensitive -> "••••••••  (${getString(R.string.pc_share_sensitive_hidden)})"
            else -> phoneText.take(600).trim()
        }
        textSize = 13.5f
        maxLines = 3
        ellipsize = TextUtils.TruncateAt.END
        setTextColor(if (isNonTextClip || phoneText.isBlank() || phoneTooLarge) theme.secondaryText else theme.primaryText)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).also { it.bottomMargin = dp(10) }
    }
    phoneCard.addView(phonePreview)
    if (!isNonTextClip && !isSensitive && !phoneTooLarge && phoneText.isNotBlank()) {
        bindOverflowMeta(phonePreview, phoneMetaTv, phoneText)
    }

    val canSendPhone = !isNonTextClip && phoneText.isNotBlank() && !phoneTooLarge
    val phoneActions = WrapLayout(this).apply {
        hGapPx = dp(8)
        vGapPx = dp(8)
    }
    phoneActions.addView(makeActionBtn(getString(R.string.pc_share_paste_now), primary = true, enabled = canSendPhone) {
        dialog.dismiss()
        AppExecutors.io {
            val res = wifiPc.sendClipboard(phoneText, pasteNow = true)
            runOnUiThread {
                if (!isFinishing && !isDestroyed) {
                    val msg = if (res.ok) getString(R.string.pc_share_pasted_pc_toast, active.name)
                    else res.message.ifBlank { getString(R.string.pc_sharing_disabled_generic) }
                    Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
                }
            }
        }
    })
    phoneActions.addView(makeActionBtn(getString(R.string.pc_share_copy_to_pc), primary = false, enabled = canSendPhone) {
        dialog.dismiss()
        AppExecutors.io {
            val res = wifiPc.sendClipboard(phoneText, pasteNow = false)
            runOnUiThread {
                if (!isFinishing && !isDestroyed) {
                    val msg = if (res.ok) getString(R.string.pc_share_copied_pc_toast, active.name)
                    else res.message.ifBlank { getString(R.string.pc_sharing_disabled_generic) }
                    Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
                }
            }
        }
    })
    if (phoneUrl != null) {
        phoneActions.addView(makeActionBtn(getString(R.string.pc_share_open_link_pc), primary = false, enabled = true) {
            dialog.dismiss()
            AppExecutors.io {
                val res = wifiPc.openUrlOnPc(phoneUrl)
                runOnUiThread {
                    if (!isFinishing && !isDestroyed) {
                        val msg = if (res.ok) getString(R.string.pc_share_opened_link_toast, active.name)
                        else res.message.ifBlank { getString(R.string.pc_sharing_disabled_generic) }
                        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
                    }
                }
            }
        })
    }
    phoneCard.addView(phoneActions)

    // 2. PC Clipboard -> Phone (fetched on demand)
    val (pcCard, pcMetaTv) = makeCard(getString(R.string.pc_share_pc_clipboard))
    val pcPreview = TextView(this).apply {
        text = getString(R.string.pc_share_pc_loading)
        textSize = 13.5f
        maxLines = 3
        ellipsize = TextUtils.TruncateAt.END
        setTextColor(theme.secondaryText)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).also { it.bottomMargin = dp(10) }
    }
    pcCard.addView(pcPreview)

    val pcActions = WrapLayout(this).apply {
        hGapPx = dp(8)
        vGapPx = dp(8)
    }
    pcCard.addView(pcActions)

    AppExecutors.io {
        val resp = wifiPc.fetchClipboard()
        runOnUiThread {
            if (!dialog.isShowing || isFinishing || isDestroyed) return@runOnUiThread
            pcActions.removeAllViews()
            pcMetaTv.visibility = View.GONE
            when (resp.status) {
                WifiPcProto.CLIPBOARD_STATUS_OK -> {
                    val trimmed = resp.text.take(600).trim()
                    pcPreview.text = if (trimmed.isEmpty()) getString(R.string.pc_share_pc_empty) else trimmed
                    pcPreview.setTextColor(if (trimmed.isEmpty()) theme.secondaryText else theme.primaryText)
                    if (resp.text.isNotBlank()) {
                        bindOverflowMeta(pcPreview, pcMetaTv, resp.text)
                        pcActions.addView(makeActionBtn(getString(R.string.pc_share_copy_to_phone), primary = false) {
                            runCatching { cm?.setPrimaryClip(ClipData.newPlainText("TV Power PC", resp.text)) }
                            // Android 13+ already displays a native clipboard confirmation overlay
                            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                                Toast.makeText(this, R.string.pc_share_copied_phone_toast, Toast.LENGTH_SHORT).show()
                            }
                            dialog.dismiss()
                        })
                    }
                    val pcUrl = WifiPcProto.extractHttpUrl(resp.text)
                    if (pcUrl != null) {
                        pcActions.addView(makeActionBtn(getString(R.string.pc_share_open_on_phone), primary = false) {
                            dialog.dismiss()
                            val opened = runCatching {
                                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(pcUrl)))
                                true
                            }.getOrDefault(false)
                            if (!opened) {
                                Toast.makeText(this, R.string.pc_sharing_no_browser_on_phone, Toast.LENGTH_SHORT).show()
                            }
                        })
                    }
                }
                WifiPcProto.CLIPBOARD_STATUS_EMPTY -> {
                    pcPreview.text = getString(R.string.pc_share_pc_empty)
                }
                WifiPcProto.CLIPBOARD_STATUS_TOO_LARGE -> {
                    pcPreview.text = getString(R.string.pc_share_too_large)
                }
                WifiPcProto.CLIPBOARD_STATUS_DISABLED -> {
                    pcPreview.text = getString(R.string.pc_sharing_disabled_toast_fmt, active.name)
                }
                else -> {
                    pcPreview.text = resp.text.ifBlank { getString(R.string.pc_xfer_err_generic) }
                }
            }
        }
    }

    // 3. Files -> PC Share Folder (integrated into Share sheet for single-entry discoverability)
    val (filesCard, _) = makeCard(getString(R.string.pc_share_files_section))
    val xferState = PcFileTransferManager.currentState()
    val xferRunningHere = xferState.running && xferState.deviceId == active.id
    val filesDesc = TextView(this).apply {
        text = if (xferRunningHere) {
            val activeItem = xferState.activeItem
            val name = activeItem?.displayName ?: xferState.items.firstOrNull()?.displayName.orEmpty()
            val pct = activeItem?.percent ?: 0
            if (xferState.totalCount > 1) {
                "↑ ${xferState.activeIndex1Based}/${xferState.totalCount} · $name ($pct%)"
            } else {
                "↑ $name ($pct%)"
            }
        } else {
            getString(R.string.pc_share_files_desc)
        }
        textSize = 13f
        maxLines = 2
        ellipsize = TextUtils.TruncateAt.END
        setTextColor(if (xferRunningHere) accent else theme.secondaryText)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).also { it.bottomMargin = dp(10) }
    }
    filesCard.addView(filesDesc)

    val filesActions = WrapLayout(this).apply {
        hGapPx = dp(8)
        vGapPx = dp(8)
    }
    val sendBtnLabel = if (xferRunningHere) {
        getString(R.string.pc_share_add_files_btn)
    } else {
        getString(R.string.pc_share_send_files_btn)
    }
    filesActions.addView(makeActionBtn(sendBtnLabel, primary = true, enabled = true) {
        dialog.dismiss()
        launchPcFilePicker()
    })
    if (xferRunningHere) {
        filesActions.addView(makeActionBtn(getString(R.string.pc_share_view_queue_btn), primary = false, enabled = true) {
            dialog.dismiss()
            showPcTransferQueueSheet()
        })
    }
    filesCard.addView(filesActions)

    sheet.bindScrollableContent(scroll, titleView)
    sheet.show()
}

// ── Always-Visible File Transfer Progress Banner & Live Queue Sheet ─────────

private class TransferBannerHolder(
    val runningGroup: LinearLayout,
    val titleTv: TextView,
    val statsTv: TextView,
    val cancelBtn: TextView,
    val progressBar: ProgressBar,
    val errorGroup: LinearLayout,
    val errTitleTv: TextView,
    val errReasonTv: TextView,
    val errActionsRow: WrapLayout,
    var lastThemeSig: String = "",
    var lastErrorSig: String = "",
    var lastTitle: String = "",
    var lastStats: String = "",
    var lastProgress: Int = -1,
    var lastIndeterminate: Boolean? = null,
)

internal fun MainActivity.attachPcTransferObserver() {
    detachPcTransferObserver()
    val listener: (PcFileTransferManager.BatchState) -> Unit = { st ->
        runOnUiThread {
            if (!isFinishing && !isDestroyed) {
                renderPcTransferBanner(st)
            }
        }
    }
    pcTransferListener = listener
    PcFileTransferManager.addListener(listener)
    renderPcTransferBanner(PcFileTransferManager.currentState())
}

internal fun MainActivity.detachPcTransferObserver() {
    pcTransferListener?.let { PcFileTransferManager.removeListener(it) }
    pcTransferListener = null
}

internal fun MainActivity.renderPcTransferBanner(
    state: PcFileTransferManager.BatchState,
    forceRestyle: Boolean = false,
) {
    // Show confirmation toast once when a batch completes cleanly
    if (state.completionSeq > lastSeenTransferCompletionSeq && state.completedCleanlyCount > 0) {
        lastSeenTransferCompletionSeq = state.completionSeq
        val msg = if (state.completedCleanlyCount == 1) {
            getString(R.string.pc_xfer_sent_one_toast_fmt, state.deviceName)
        } else {
            getString(R.string.pc_xfer_sent_many_toast_fmt, state.completedCleanlyCount, state.deviceName)
        }
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }

    // Place the compact transfer strip IN-FLOW inside main_scroll_inner right below the title &
    // quick-switch pills (never floating over remotes or blocking taps on any other device).
    val host = findViewById<LinearLayout>(R.id.main_scroll_inner) ?: return
    val existing = host.findViewWithTag<LinearLayout>("pc_transfer_banner")

    if (!state.hasVisibleBanner) {
        if (existing != null) {
            (existing.getTag(R.id.main_root) as? TransferBannerHolder)?.let { h ->
                if (h.progressBar.isIndeterminate) h.progressBar.isIndeterminate = false
                h.lastIndeterminate = false
            }
            existing.visibility = View.GONE
        }
        return
    }

    val theme = ThemeManager.getActiveTheme(this)
    val accent = ThemeManager.getActiveAccentColor(this) ?: theme.btnAccentBg
    val themeSig = "${ThemeManager.getActiveVisualSignature(this)}|$accent"
    val d = resources.displayMetrics.density
    fun dp(v: Int) = (v * d).toInt()

    val banner = existing ?: LinearLayout(this).apply {
        tag = "pc_transfer_banner"
        orientation = LinearLayout.VERTICAL
        setPadding(dp(12), dp(6), dp(8), dp(6))
        isClickable = true
        isFocusable = true

        val runningGroup = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }
        val topRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titleTv = TextView(context).apply {
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.MIDDLE
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                .also { it.marginEnd = dp(6) }
        }
        val statsTv = TextView(context).apply {
            textSize = 11f
            maxLines = 1
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).also { it.marginEnd = dp(6) }
        }
        val cancelBtn = TextView(context).apply {
            text = "✕"
            textSize = 12.5f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            contentDescription = context.getString(R.string.common_cancel)
            layoutParams = LinearLayout.LayoutParams(dp(30), dp(30))
        }
        topRow.addView(titleTv)
        topRow.addView(statsTv)
        topRow.addView(cancelBtn)

        val progressBar = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(3),
            ).also { it.topMargin = dp(4) }
        }
        runningGroup.addView(topRow)
        runningGroup.addView(progressBar)

        val errorGroup = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }
        val errTitleTv = TextView(context).apply {
            textSize = 12.5f
            typeface = Typeface.DEFAULT_BOLD
        }
        val errReasonTv = TextView(context).apply {
            textSize = 11.5f
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, dp(2), 0, dp(6))
        }
        val errActionsRow = WrapLayout(context).apply {
            hGapPx = dp(8)
            vGapPx = dp(6)
        }
        errorGroup.addView(errTitleTv)
        errorGroup.addView(errReasonTv)
        errorGroup.addView(errActionsRow)

        addView(runningGroup)
        addView(errorGroup)

        setTag(
            R.id.main_root,
            TransferBannerHolder(
                runningGroup = runningGroup,
                titleTv = titleTv,
                statsTv = statsTv,
                cancelBtn = cancelBtn,
                progressBar = progressBar,
                errorGroup = errorGroup,
                errTitleTv = errTitleTv,
                errReasonTv = errReasonTv,
                errActionsRow = errActionsRow,
            ),
        )

        val lp = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply {
            topMargin = dp(6)
            bottomMargin = dp(2)
        }
        val tvBody = findViewById<View>(R.id.tv_remote_body)
        val insertIdx = if (tvBody != null) {
            host.indexOfChild(tvBody).coerceAtLeast(0)
        } else {
            host.childCount.coerceAtMost(2)
        }
        host.addView(this, insertIdx, lp)
    }

    val holder = banner.getTag(R.id.main_root) as? TransferBannerHolder ?: return
    if (banner.visibility != View.VISIBLE) {
        banner.visibility = View.VISIBLE
    }
    if (existing == null) {
        banner.setOnClickListener { showPcTransferQueueSheet() }
        holder.cancelBtn.setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            promptOrCancelPcTransfer(PcFileTransferManager.currentState())
        }
    }

    if (existing == null || forceRestyle || holder.lastThemeSig != themeSig) {
        holder.lastThemeSig = themeSig
        holder.lastErrorSig = "" // force re-theming error action pills if visible
        banner.background = GradientDrawable().apply {
            cornerRadius = 11f * d
            setColor(theme.surfaceBg)
            setStroke(dp(1), ColorUtil.withAlpha(accent, 0x66))
        }
        holder.titleTv.setTextColor(theme.primaryText)
        holder.statsTv.setTextColor(theme.secondaryText)
        holder.cancelBtn.setTextColor(theme.primaryText)
        holder.cancelBtn.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(theme.circleBtnBg)
            setStroke(dp(1), theme.btnGhostBorder)
        }
        UiKit.applyRipple(holder.cancelBtn, theme, radiusDp = 15f)
        holder.progressBar.progressTintList = ColorStateList.valueOf(accent)
        holder.progressBar.progressBackgroundTintList = ColorStateList.valueOf(theme.divider)
        holder.errTitleTv.setTextColor(ColorUtil.dangerText(theme.surfaceBg))
        holder.errReasonTv.setTextColor(theme.secondaryText)
    }

    if (state.running) {
        if (holder.runningGroup.visibility != View.VISIBLE) holder.runningGroup.visibility = View.VISIBLE
        if (holder.errorGroup.visibility != View.GONE) holder.errorGroup.visibility = View.GONE
        val active = state.activeItem
        val fileName = active?.displayName ?: state.items.firstOrNull()?.displayName.orEmpty()
        val nextTitle = if (state.totalCount > 1) {
            "↑ ${state.activeIndex1Based}/${state.totalCount} · $fileName"
        } else {
            "↑ $fileName"
        }
        if (holder.lastTitle != nextTitle) {
            holder.lastTitle = nextTitle
            holder.titleTv.text = nextTitle
        }
        val nextStats = when {
            active == null || active.status == PcFileTransferManager.FileStatus.PREPARING ->
                "…"
            state.bytesPerSec > 0L ->
                "${active.percent}% · ${PcFileTransferManager.formatSpeed(state.bytesPerSec)}"
            else -> "${active.percent}%"
        }
        if (holder.lastStats != nextStats) {
            holder.lastStats = nextStats
            holder.statsTv.text = nextStats
        }
        val indeterminate = active == null || active.status == PcFileTransferManager.FileStatus.PREPARING
        if (holder.lastIndeterminate != indeterminate) {
            holder.lastIndeterminate = indeterminate
            holder.progressBar.isIndeterminate = indeterminate
        }
        if (!indeterminate && holder.lastProgress != active.percent) {
            holder.lastProgress = active.percent
            holder.progressBar.progress = active.percent
        }
    } else {
        if (holder.runningGroup.visibility != View.GONE) holder.runningGroup.visibility = View.GONE
        if (holder.errorGroup.visibility != View.VISIBLE) holder.errorGroup.visibility = View.VISIBLE
        if (holder.progressBar.isIndeterminate) {
            holder.progressBar.isIndeterminate = false
            holder.lastIndeterminate = false
        }
        holder.errTitleTv.text = getString(R.string.pc_xfer_banner_interrupted_fmt, state.sentCount, state.totalCount)
        val errReason = state.fatalError
            ?: state.items.firstOrNull { it.status == PcFileTransferManager.FileStatus.FAILED }?.errorMessage
            ?: getString(R.string.pc_xfer_err_generic)
        holder.errReasonTv.text = errReason

        val errSig = "${state.remainingRetryableCount}|$themeSig"
        if (holder.lastErrorSig != errSig) {
            holder.lastErrorSig = errSig
            holder.errActionsRow.removeAllViews()
            if (state.remainingRetryableCount > 0) {
                holder.errActionsRow.addView(makeBannerPill(
                    label = getString(R.string.pc_xfer_retry_remaining_fmt, state.remainingRetryableCount),
                    theme = theme,
                    accent = accent,
                    primary = true,
                ) {
                    PcFileTransferManager.retryRemaining(this)
                })
            }
            holder.errActionsRow.addView(makeBannerPill(getString(R.string.pc_xfer_details), theme, accent, primary = false) {
                showPcTransferQueueSheet()
            })
            holder.errActionsRow.addView(makeBannerPill(getString(R.string.common_close), theme, accent, primary = false) {
                PcFileTransferManager.dismiss(this)
            })
        }
    }
}

private fun MainActivity.makeBannerPill(
    label: String,
    theme: ThemeConfig,
    accent: Int,
    primary: Boolean,
    onClick: () -> Unit,
): TextView {
    val d = resources.displayMetrics.density
    fun dp(v: Int) = (v * d).toInt()
    return TextView(this).apply {
        text = label
        textSize = 12f
        typeface = Typeface.DEFAULT_BOLD
        setPadding(dp(11), dp(6), dp(11), dp(6))
        setTextColor(if (primary) ColorUtil.contrastText(accent) else theme.primaryText)
        background = GradientDrawable().apply {
            cornerRadius = 9f * d
            if (primary) setColor(accent)
            else {
                setColor(theme.circleBtnBg)
                setStroke(dp(1), theme.btnGhostBorder)
            }
        }
        UiKit.applyRipple(this, theme, radiusDp = 9f)
        setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            onClick()
        }
    }
}

internal fun MainActivity.promptOrCancelPcTransfer(state: PcFileTransferManager.BatchState) {
    if (!state.hasMultipleRemaining) {
        PcFileTransferManager.cancelAll()
        return
    }
    runCatching { activePcCancelDialog?.dismiss() }
    val theme = ThemeManager.getActiveTheme(this)
    val d = AlertDialog.Builder(this)
        .setTitle(R.string.pc_xfer_cancel_prompt_title)
        .setItems(
            arrayOf(
                getString(R.string.pc_xfer_cancel_current),
                getString(R.string.pc_xfer_cancel_all),
            ),
        ) { _, which ->
            if (which == 0) PcFileTransferManager.cancelCurrentFile()
            else PcFileTransferManager.cancelAll()
        }
        .setNegativeButton(R.string.common_close, null)
        .create()
    activePcCancelDialog = d
    d.setOnDismissListener {
        if (activePcCancelDialog === d) activePcCancelDialog = null
    }
    if (isFinishing || isDestroyed) return
    UiKit.bindDestroyAutoDismiss(d)
    d.show()
    UiKit.styleAlertDialog(d, theme)
}

internal fun MainActivity.showPcTransferQueueSheet() {
    val initialState = PcFileTransferManager.currentState()
    if (initialState.items.isEmpty()) return
    runCatching { activePcTransferQueueDialog?.dismiss() }
    val theme = ThemeManager.getActiveTheme(this)
    val accent = ThemeManager.getActiveAccentColor(this) ?: theme.btnAccentBg
    val d = resources.displayMetrics.density
    fun dp(v: Int) = (v * d).toInt()

    val sheet = createDraggableBottomSheet(
        theme = theme,
        horizontalPaddingDp = 18,
        bottomPaddingDp = 22,
        defaultHeightFraction = 0.55f,
    )
    val dialog = sheet.dialog
    activePcTransferQueueDialog = dialog
    val root = sheet.sheetRoot
    val titleView = TextView(this).apply {
        text = getString(R.string.pc_xfer_queue_title_fmt, initialState.deviceName)
        textSize = 18f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(theme.primaryText)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).also { it.bottomMargin = dp(10) }
    }
    root.addView(titleView)

    val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    val scroll = object : ScrollView(this) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val mode = View.MeasureSpec.getMode(heightMeasureSpec)
            val size = View.MeasureSpec.getSize(heightMeasureSpec)
            val maxH = (resources.displayMetrics.heightPixels * 0.55f).toInt()
            val constrained = if (mode == View.MeasureSpec.EXACTLY) {
                heightMeasureSpec
            } else {
                val limit = if (mode == View.MeasureSpec.AT_MOST) minOf(size, maxH) else maxH
                View.MeasureSpec.makeMeasureSpec(limit, View.MeasureSpec.AT_MOST)
            }
            super.onMeasure(widthMeasureSpec, constrained)
        }
    }.apply {
        addView(list)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        )
    }
    root.addView(scroll)

    val footer = WrapLayout(this).apply {
        hGapPx = dp(8)
        vGapPx = dp(8)
        setPadding(0, dp(10), 0, 0)
    }
    root.addView(footer)

    var lastItemIdsSig = ""
    var lastFooterSig = ""
    val statusViewsById = LinkedHashMap<String, TextView>()

    fun formatItemStatus(item: PcFileTransferManager.FileItem): Pair<String, Int> {
        val statusText = when (item.status) {
            PcFileTransferManager.FileStatus.SENT ->
                "✓ ${getString(R.string.pc_xfer_status_sent)} · ${PcFileTransferManager.formatBytes(item.sizeBytes)}"
            PcFileTransferManager.FileStatus.SENDING ->
                "${PcFileTransferManager.formatBytes(item.bytesSent)} / ${PcFileTransferManager.formatBytes(item.sizeBytes)} (${item.percent}%)"
            PcFileTransferManager.FileStatus.PREPARING -> getString(R.string.pc_xfer_banner_preparing)
            PcFileTransferManager.FileStatus.QUEUED ->
                "${getString(R.string.pc_xfer_status_queued)} · ${PcFileTransferManager.formatBytes(item.sizeBytes)}"
            PcFileTransferManager.FileStatus.CANCELLED -> getString(R.string.pc_xfer_status_cancelled)
            PcFileTransferManager.FileStatus.FAILED ->
                "✕ ${item.errorMessage ?: getString(R.string.pc_xfer_err_generic)}"
        }
        val statusColor = when (item.status) {
            PcFileTransferManager.FileStatus.SENT -> ColorUtil.successText(theme.surfaceBg)
            PcFileTransferManager.FileStatus.FAILED -> ColorUtil.dangerText(theme.surfaceBg)
            PcFileTransferManager.FileStatus.SENDING -> accent
            else -> theme.secondaryText
        }
        return statusText to statusColor
    }

    fun renderQueueState(state: PcFileTransferManager.BatchState) {
        if (state.items.isEmpty()) {
            dialog.dismiss()
            return
        }
        val nextTitle = getString(R.string.pc_xfer_queue_title_fmt, state.deviceName)
        if (titleView.text?.toString() != nextTitle) titleView.text = nextTitle

        val itemIdsSig = state.items.joinToString("|") { it.id }
        if (itemIdsSig != lastItemIdsSig) {
            lastItemIdsSig = itemIdsSig
            val savedScrollY = scroll.scrollY
            list.removeAllViews()
            statusViewsById.clear()
            state.items.forEach { item ->
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(12), dp(9), dp(12), dp(9))
                    background = GradientDrawable().apply {
                        cornerRadius = 10f * d
                        setColor(theme.surfaceBg)
                        setStroke(dp(1), theme.divider)
                    }
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).also { it.bottomMargin = dp(6) }
                }
                row.addView(TextView(this).apply {
                    text = item.displayName
                    textSize = 13.5f
                    typeface = Typeface.DEFAULT_BOLD
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.MIDDLE
                    setTextColor(theme.primaryText)
                })
                val (statusText, statusColor) = formatItemStatus(item)
                val statusTv = TextView(this).apply {
                    text = statusText
                    textSize = 12f
                    setTextColor(statusColor)
                    setPadding(0, dp(2), 0, 0)
                }
                statusViewsById[item.id] = statusTv
                row.addView(statusTv)
                list.addView(row)
            }
            scroll.post { scroll.scrollTo(0, savedScrollY) }
        } else {
            // Update existing row status TextViews in-place with zero view inflation churn
            state.items.forEach { item ->
                val statusTv = statusViewsById[item.id] ?: return@forEach
                val (statusText, statusColor) = formatItemStatus(item)
                if (statusTv.text?.toString() != statusText) statusTv.text = statusText
                if (statusTv.currentTextColor != statusColor) statusTv.setTextColor(statusColor)
            }
        }

        val footerSig = "${state.running}|${state.hasMultipleRemaining}|${state.remainingRetryableCount}"
        if (footerSig != lastFooterSig) {
            lastFooterSig = footerSig
            footer.removeAllViews()
            if (state.running) {
                if (state.hasMultipleRemaining) {
                    footer.addView(makeBannerPill(getString(R.string.pc_xfer_cancel_current), theme, accent, primary = false) {
                        PcFileTransferManager.cancelCurrentFile()
                    })
                }
                footer.addView(makeBannerPill(getString(R.string.pc_xfer_cancel_all), theme, accent, primary = false) {
                    PcFileTransferManager.cancelAll()
                })
            } else {
                if (state.remainingRetryableCount > 0) {
                    footer.addView(makeBannerPill(
                        getString(R.string.pc_xfer_retry_remaining_fmt, state.remainingRetryableCount),
                        theme,
                        accent,
                        primary = true,
                    ) {
                        PcFileTransferManager.retryRemaining(this)
                    })
                }
                footer.addView(makeBannerPill(getString(R.string.common_close), theme, accent, primary = false) {
                    PcFileTransferManager.dismiss(this)
                    dialog.dismiss()
                })
            }
        }
    }

    val liveListener: (PcFileTransferManager.BatchState) -> Unit = { st ->
        runOnUiThread {
            if (dialog.isShowing && !isFinishing && !isDestroyed) {
                renderQueueState(st)
            }
        }
    }
    PcFileTransferManager.addListener(liveListener)
    dialog.setOnDismissListener {
        PcFileTransferManager.removeListener(liveListener)
        if (activePcTransferQueueDialog === dialog) activePcTransferQueueDialog = null
    }

    renderQueueState(initialState)
    sheet.bindScrollableContent(scroll, titleView)
    sheet.show()
}
