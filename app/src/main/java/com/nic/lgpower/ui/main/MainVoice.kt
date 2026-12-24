package com.nic.lgpower.ui.main

import android.Manifest
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.nic.lgpower.R
import com.nic.lgpower.core.TvStore
import com.nic.lgpower.devices.androidtv.ShieldClient
import com.nic.lgpower.devices.androidtv.ShieldProto
import com.nic.lgpower.ui.theme.ColorUtil
import com.nic.lgpower.ui.theme.ThemeManager
import com.nic.lgpower.ui.views.UiKit
import com.nic.lgpower.ui.views.createDraggableBottomSheet
import kotlin.math.sqrt

/**
 * NVIDIA Shield / Android TV microphone voice search over Android TV Remote Protocol v2 (port 6466).
 *
 * Streams live 8 kHz, 16-bit mono raw PCM chunks (`RemoteVoicePayload` field 31) to Shield's
 * `AtvRemote.VoiceFeature`, which upsamples to 16 kHz for Google Assistant (`katniss`) and
 * in-app voice search (Play Store, SmartTube, YouTube, etc.).
 */
internal fun MainActivity.requestShieldVoiceSearch() {
    if (isDemoActive()) {
        showDemoAction(getString(R.string.remote_voice_search))
        return
    }
    if (!shieldMode) return
    if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
        startShieldVoiceSearch(existingSessionId = null)
    } else {
        ActivityCompat.requestPermissions(
            this,
            arrayOf(Manifest.permission.RECORD_AUDIO),
            MainActivity.REQ_MIC_PERM,
        )
    }
}

internal fun MainActivity.stopShieldVoiceSearch(cancelOnTv: Boolean = false) {
    voiceCancelOnTv = cancelOnTv
    voiceStopRequested = true
    runCatching { voiceSheetDialog?.dismiss() }
    voiceSheetDialog = null
}

internal fun MainActivity.startShieldVoiceSearch(existingSessionId: Int? = null) {
    if (!shieldMode || isDemoActive() || isFinishing || isDestroyed) return
    if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
        return
    }
    if (!voiceSearchActive.compareAndSet(false, true)) {
        // Second tap while listening finishes cleanly and submits immediately
        voiceStopRequested = true
        return
    }
    voiceStopRequested = false
    voiceCancelOnTv = false

    val theme = ThemeManager.getActiveTheme(this)
    val accent = ThemeManager.getActiveAccentColor(this) ?: theme.btnAccentBg
    val d = resources.displayMetrics.density
    fun dp(v: Int) = (v * d).toInt()

    val devName = TvStore.active(appPrefs)?.name?.ifBlank { null }
        ?: if (androidTvMode) "Android TV" else "SHIELD"

    val sheet = createDraggableBottomSheet(
        theme = theme,
        horizontalPaddingDp = 22,
        bottomPaddingDp = 22,
    )
    val root = sheet.sheetRoot

    val headerCol = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        )
    }

    val micBadge = ImageView(this).apply {
        setImageResource(R.drawable.ic_mic)
        imageTintList = ColorStateList.valueOf(accent)
        setPadding(dp(16), dp(16), dp(16), dp(16))
        background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(ColorUtil.withAlpha(accent, 0x24))
            setStroke(dp(1).coerceAtLeast(1), ColorUtil.withAlpha(accent, 0x66))
        }
        layoutParams = LinearLayout.LayoutParams(dp(64), dp(64)).apply {
            bottomMargin = dp(12)
        }
    }
    headerCol.addView(micBadge)

    val titleTv = TextView(this).apply {
        text = getString(R.string.voice_listening_title)
        setTextColor(theme.primaryText)
        textSize = 18f
        setTypeface(null, Typeface.BOLD)
        gravity = Gravity.CENTER
    }
    headerCol.addView(titleTv)

    val subtitleTv = TextView(this).apply {
        text = if (existingSessionId != null) {
            getString(R.string.voice_speak_prompt)
        } else {
            getString(R.string.voice_connecting_prompt, devName)
        }
        setTextColor(theme.secondaryText)
        textSize = 13f
        gravity = Gravity.CENTER
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dp(4) }
    }
    headerCol.addView(subtitleTv)

    // 9-bar live audio amplitude visualizer
    val barCount = 9
    val barsRow = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            dp(40),
        ).apply {
            topMargin = dp(16)
            bottomMargin = dp(18)
        }
    }
    val bars = List(barCount) { idx ->
        View(this).apply {
            background = GradientDrawable().apply {
                cornerRadius = 99f * d
                setColor(ColorUtil.withAlpha(accent, 0x66))
            }
            layoutParams = LinearLayout.LayoutParams(dp(5), dp(8)).apply {
                if (idx > 0) marginStart = dp(6)
            }
        }.also { barsRow.addView(it) }
    }
    headerCol.addView(barsRow)

    // Bottom action row: Cancel (ghost) + Done (accent)
    val btnRow = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        )
    }

    val cancelBtn = TextView(this).apply {
        text = getString(R.string.common_cancel)
        setTextColor(theme.primaryText)
        textSize = 14f
        setTypeface(null, Typeface.BOLD)
        gravity = Gravity.CENTER
        setPadding(dp(16), dp(12), dp(16), dp(12))
        background = GradientDrawable().apply {
            cornerRadius = 14f * d
            setColor(theme.circleBtnBg)
            setStroke(dp(1).coerceAtLeast(1), theme.btnGhostBorder)
        }
        setRipple(this, rippleColor(theme), 14f)
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = dp(8)
        }
        setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            voiceCancelOnTv = true
            voiceStopRequested = true
            sheet.dialog.dismiss()
        }
    }

    val doneBtn = TextView(this).apply {
        text = getString(R.string.voice_done)
        setTextColor(ColorUtil.contrastText(accent))
        textSize = 14f
        setTypeface(null, Typeface.BOLD)
        gravity = Gravity.CENTER
        setPadding(dp(16), dp(12), dp(16), dp(12))
        background = GradientDrawable().apply {
            cornerRadius = 14f * d
            setColor(accent)
        }
        setRipple(this, rippleColor(theme), 14f)
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginStart = dp(8)
        }
        setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            voiceStopRequested = true
            sheet.dialog.dismiss()
        }
    }
    btnRow.addView(cancelBtn)
    btnRow.addView(doneBtn)
    headerCol.addView(btnRow)
    root.addView(headerCol)

    sheet.dialog.setOnDismissListener {
        voiceStopRequested = true
        if (voiceSheetDialog === sheet.dialog) voiceSheetDialog = null
    }
    UiKit.bindDestroyAutoDismiss(sheet.dialog)
    voiceSheetDialog?.dismiss()
    voiceSheetDialog = sheet.dialog
    sheet.show()

    fun updateBars(level01: Float, heardSpeech: Boolean) {
        if (!sheet.dialog.isShowing || isFinishing || isDestroyed) return
        val weights = floatArrayOf(0.42f, 0.62f, 0.80f, 0.95f, 1.0f, 0.95f, 0.80f, 0.62f, 0.42f)
        for (i in bars.indices) {
            val hDp = (6f + level01 * weights[i] * 30f).coerceIn(6f, 36f)
            val lp = bars[i].layoutParams
            val targetH = (hDp * d).toInt()
            if (lp.height != targetH) {
                lp.height = targetH
                bars[i].layoutParams = lp
            }
            (bars[i].background as? GradientDrawable)?.setColor(
                ColorUtil.withAlpha(accent, if (level01 > 0.14f) 0xE6 else 0x55),
            )
        }
        subtitleTv.text = getString(
            if (heardSpeech) R.string.voice_hearing_prompt else R.string.voice_speak_prompt,
        )
    }

    Thread({
        var recorder: AudioRecord? = null
        var sessionId: Int? = null
        val remoteEndCb: (Int) -> Unit = { endedSid ->
            if (endedSid == 0 || sessionId == endedSid) {
                voiceStopRequested = true
            }
        }
        try {
            val sid = if (existingSessionId != null) {
                if (shieldClient.acknowledgeVoiceSession(existingSessionId)) existingSessionId else null
            } else {
                shieldClient.startVoiceSession(timeoutMs = 2_500L, keyCode = ShieldProto.KEYCODE_SEARCH)
            }
            if (sid == null) {
                return@Thread
            }
            sessionId = sid
            shieldClient.onVoiceEndedRemotely = remoteEndCb

            runOnUiThread {
                if (sheet.dialog.isShowing) {
                    subtitleTv.text = getString(R.string.voice_speak_prompt)
                }
            }

            val sampleRate = ShieldClient.VOICE_SAMPLE_RATE
            val channel = AudioFormat.CHANNEL_IN_MONO
            val enc = AudioFormat.ENCODING_PCM_16BIT
            val minBuf = AudioRecord.getMinBufferSize(sampleRate, channel, enc).coerceAtLeast(ShieldClient.VOICE_CHUNK_BYTES * 2)
            val recBufSize = maxOf(minBuf * 2, ShieldClient.VOICE_CHUNK_BYTES * 4)

            recorder = try {
                AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, sampleRate, channel, enc, recBufSize)
            } catch (_: SecurityException) {
                null
            }
            if (recorder == null || recorder.state != AudioRecord.STATE_INITIALIZED) {
                runCatching { recorder?.release() }
                recorder = try {
                    AudioRecord(MediaRecorder.AudioSource.MIC, sampleRate, channel, enc, recBufSize)
                } catch (_: SecurityException) {
                    null
                }
            }
            if (recorder == null || recorder.state != AudioRecord.STATE_INITIALIZED) {
                runOnUiThread {
                    if (!isFinishing && !isDestroyed) {
                        Toast.makeText(this, R.string.voice_mic_unavailable, Toast.LENGTH_SHORT).show()
                    }
                }
                return@Thread
            }

            recorder.startRecording()
            val chunkBuf = ByteArray(ShieldClient.VOICE_CHUNK_BYTES)
            val startedAt = System.currentTimeMillis()
            val maxDurationMs = 12_000L
            var speechDetected = false
            var speechFrames = 0
            var lastSpeechAtMs = startedAt
            var lastUiMs = 0L

            while (!voiceStopRequested) {
                val now = System.currentTimeMillis()
                if (now - startedAt >= maxDurationMs) break

                val read = recorder.read(chunkBuf, 0, chunkBuf.size)
                if (read < 0) break
                if (read == 0) continue

                if (!shieldClient.sendVoiceChunk(sid, chunkBuf, read)) {
                    break
                }

                // Compute RMS amplitude from 16-bit little-endian PCM for live meter & auto-endpointing
                var sumSq = 0.0
                val sampleCount = read / 2
                var i = 0
                while (i + 1 < read) {
                    val lo = chunkBuf[i].toInt() and 0xFF
                    val hi = chunkBuf[i + 1].toInt()
                    val s = (hi shl 8) or lo
                    sumSq += s.toDouble() * s.toDouble()
                    i += 2
                }
                val rms = if (sampleCount > 0) sqrt(sumSq / sampleCount) else 0.0
                val level01 = ((rms - 180.0) / 3600.0).toFloat().coerceIn(0f, 1f)

                if (rms > 650.0) {
                    speechFrames++
                    if (speechFrames >= 2) {
                        speechDetected = true
                    }
                    lastSpeechAtMs = now
                } else if (speechDetected && (now - lastSpeechAtMs) >= 1_600L) {
                    // Clean trailing silence after speech — stop & submit automatically
                    break
                }

                if (now - lastUiMs >= 80L) {
                    lastUiMs = now
                    val heard = speechDetected
                    runOnUiThread { updateBars(level01, heard) }
                }
            }
        } finally {
            if (shieldClient.onVoiceEndedRemotely === remoteEndCb) {
                shieldClient.onVoiceEndedRemotely = null
            }
            runCatching { recorder?.stop() }
            runCatching { recorder?.release() }
            val cancelTv = voiceCancelOnTv
            sessionId?.let { sid ->
                shieldClient.endVoiceSession(sid)
                if (cancelTv) {
                    shieldClient.pressBack()
                }
            }
            voiceSearchActive.set(false)
            runOnUiThread {
                if (!isFinishing && !isDestroyed && sheet.dialog.isShowing) {
                    runCatching { sheet.dialog.dismiss() }
                }
                if (voiceSheetDialog === sheet.dialog) voiceSheetDialog = null
            }
        }
    }, "shield-voice").start()
}
