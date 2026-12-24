package com.nic.lgpower.ui.settings

import android.app.Activity
import android.app.Dialog
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.FileProvider
import java.text.DateFormat
import java.util.Date
import com.nic.lgpower.ui.main.MainActivity
import com.nic.lgpower.R
import com.nic.lgpower.core.AppExecutors
import com.nic.lgpower.core.SettingsBackup
import com.nic.lgpower.core.TvStore
import com.nic.lgpower.quickaccess.NotificationMiniRemote
import com.nic.lgpower.ui.setup.SetupActivity
import com.nic.lgpower.ui.theme.ColorUtil
import com.nic.lgpower.ui.theme.ThemeConfig
import com.nic.lgpower.ui.theme.ThemeManager
import com.nic.lgpower.ui.views.UiKit
import com.nic.lgpower.ui.views.attachSheetDragToDismiss
import com.nic.lgpower.ui.views.createSheetHandleZone

/**
 * Themed bottom sheets and SAF / Share Sheet orchestration for portable
 * `.tvpower` backup & restore. Shared by [SettingsActivity], [SetupActivity],
 * and [MainActivity] (for tap-to-open `.tvpower` files).
 */
object SettingsBackupUi {

    fun createSaveDocumentIntent(fileName: String): Intent =
        Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "application/octet-stream"
            putExtra(Intent.EXTRA_TITLE, fileName)
        }

    fun createOpenDocumentIntent(): Intent =
        Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
        }

    fun writeBackupToUri(
        activity: Activity,
        uri: Uri,
        bytes: ByteArray,
        onComplete: (Boolean) -> Unit = {},
    ) {
        AppExecutors.io {
            val ok = runCatching {
                activity.contentResolver.openOutputStream(uri, "wt")?.use { out ->
                    out.write(bytes)
                    out.flush()
                } ?: throw IllegalStateException("Could not open destination file")
            }.isSuccess
            activity.runOnUiThread {
                if (!activity.isFinishing && !activity.isDestroyed) {
                    Toast.makeText(
                        activity,
                        activity.getString(if (ok) R.string.backup_saved else R.string.backup_save_failed),
                        Toast.LENGTH_SHORT,
                    ).show()
                }
                onComplete(ok)
            }
        }
    }

    /** Shows the Backup bottom sheet with optional passphrase + Save / Share actions. */
    fun showBackupSheet(
        activity: Activity,
        prefs: SharedPreferences,
        onLaunchSavePicker: (bytes: ByteArray, fileName: String) -> Unit,
    ) {
        val theme = ThemeManager.getActiveTheme(activity)
        val d = activity.resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()

        val dialog = Dialog(activity)
        val content = sheetContainer(activity, theme, ::dp)

        content.addView(TextView(activity).apply {
            text = activity.getString(R.string.settings_backup_now)
            textSize = 18f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(theme.primaryText)
        })
        content.addView(TextView(activity).apply {
            text = activity.getString(R.string.backup_sheet_desc)
            textSize = 13f
            setTextColor(theme.secondaryText)
            setPadding(0, dp(6), 0, dp(14))
        })

        val (passRow, passEdit) = buildPassphraseInput(
            activity = activity,
            theme = theme,
            dp = ::dp,
            hint = activity.getString(R.string.backup_passphrase_optional_hint),
        )
        content.addView(passRow)

        content.addView(TextView(activity).apply {
            text = activity.getString(R.string.backup_passphrase_help)
            textSize = 12f
            setTextColor(ColorUtil.withAlpha(theme.secondaryText, 0xCC))
            setPadding(0, dp(8), 0, dp(16))
        })

        val btnRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
        }
        val shareBtn = sheetButton(activity, activity.getString(R.string.common_share), theme, accent = false, dp = ::dp)
        val saveBtn = sheetButton(activity, activity.getString(R.string.backup_save_file), theme, accent = true, dp = ::dp)

        btnRow.addView(
            shareBtn,
            LinearLayout.LayoutParams(0, dp(46), 1f).apply { marginEnd = dp(10) },
        )
        btnRow.addView(
            saveBtn,
            LinearLayout.LayoutParams(0, dp(46), 1f),
        )
        content.addView(btnRow)

        fun generateAndRun(isShare: Boolean) {
            val passphrase = passEdit.text.toString().ifEmpty { null }
            shareBtn.isEnabled = false
            saveBtn.isEnabled = false
            if (passphrase != null) {
                (if (isShare) shareBtn else saveBtn).text = activity.getString(R.string.backup_encrypting)
            }
            val fileName = SettingsBackup.suggestedFileName()
            AppExecutors.io {
                val result = runCatching {
                    SettingsBackup.createBackupBytes(activity.applicationContext, prefs, passphrase)
                }
                activity.runOnUiThread {
                    if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                    val bytes = result.getOrNull()
                    if (bytes == null) {
                        shareBtn.isEnabled = true
                        saveBtn.isEnabled = true
                        shareBtn.text = activity.getString(R.string.common_share)
                        saveBtn.text = activity.getString(R.string.backup_save_file)
                        Toast.makeText(activity, activity.getString(R.string.backup_create_failed), Toast.LENGTH_SHORT).show()
                        return@runOnUiThread
                    }
                    dialog.dismiss()
                    if (isShare) {
                        shareBackupBytes(activity, bytes, fileName)
                    } else {
                        onLaunchSavePicker(bytes, fileName)
                    }
                }
            }
        }

        saveBtn.setOnClickListener { generateAndRun(isShare = false) }
        shareBtn.setOnClickListener { generateAndRun(isShare = true) }

        showBottomDialog(dialog, content, softInputAdjust = true)
    }

    private fun shareBackupBytes(activity: Activity, bytes: ByteArray, fileName: String) {
        AppExecutors.io {
            val uri = runCatching {
                val file = SettingsBackup.writeShareTempFile(activity.applicationContext, bytes, fileName)
                FileProvider.getUriForFile(activity, "${activity.packageName}.fileprovider", file)
            }.getOrNull()
            activity.runOnUiThread {
                if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                if (uri == null) {
                    Toast.makeText(activity, activity.getString(R.string.backup_share_prepare_failed), Toast.LENGTH_SHORT).show()
                    return@runOnUiThread
                }
                val share = Intent(Intent.ACTION_SEND).apply {
                    type = "application/octet-stream"
                    putExtra(Intent.EXTRA_STREAM, uri)
                    putExtra(Intent.EXTRA_SUBJECT, activity.getString(R.string.backup_share_subject))
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                runCatching {
                    activity.startActivity(Intent.createChooser(share, activity.getString(R.string.backup_share_chooser_title)))
                }.onFailure {
                    Toast.makeText(activity, activity.getString(R.string.backup_share_no_app), Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    /** Rejects unsupported URI schemes, own FileProvider authority, or `file://` URIs pointing into app-private storage. */
    private fun validateRestoreUri(context: Activity, uri: Uri) {
        val scheme = uri.scheme?.lowercase(java.util.Locale.US)
        when (scheme) {
            "content" -> {
                if (uri.authority.equals("${context.packageName}.fileprovider", ignoreCase = true)) {
                    throw SecurityException("Cannot restore from internal app cache URI.")
                }
                return
            }
            "file" -> {
                val path = uri.path ?: throw SecurityException("Invalid backup file path.")
                val targetCanon = java.io.File(path).canonicalPath
                val privateDataCanon = context.applicationContext.dataDir.canonicalPath
                val allowedBackupCache = java.io.File(context.applicationContext.cacheDir, "backups").canonicalPath
                val inPrivateData = targetCanon == privateDataCanon ||
                    targetCanon.startsWith(privateDataCanon + java.io.File.separator)
                val inAllowedCache = targetCanon.startsWith(allowedBackupCache + java.io.File.separator)
                if (inPrivateData && !inAllowedCache) {
                    throw SecurityException("Refusing to open private app file.")
                }
            }
            else -> throw SecurityException("Unsupported backup URI scheme.")
        }
    }

    /** Reads a `.tvpower` URI, prompts for passphrase if encrypted, previews, and restores. */
    fun handleRestoreUri(
        activity: Activity,
        prefs: SharedPreferences,
        uri: Uri,
        onRestored: () -> Unit = { restartApp(activity) },
    ) {
        AppExecutors.io {
            val readResult = runCatching {
                validateRestoreUri(activity, uri)
                activity.contentResolver.openInputStream(uri)?.use { stream ->
                    SettingsBackup.readBoundedBytes(stream)
                } ?: throw IllegalStateException(activity.getString(R.string.backup_open_failed))
            }
            val inspectResult = readResult.map { SettingsBackup.inspect(it) }
            activity.runOnUiThread {
                if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                inspectResult.onFailure { err ->
                    Toast.makeText(
                        activity,
                        err.message ?: activity.getString(R.string.backup_read_failed),
                        Toast.LENGTH_LONG,
                    ).show()
                }.onSuccess { result ->
                    when (result) {
                        is SettingsBackup.InspectResult.Ready ->
                            showRestorePreviewSheet(activity, prefs, result.backup, onRestored)
                        is SettingsBackup.InspectResult.NeedsPassphrase ->
                            showPassphraseUnlockSheet(activity, prefs, result.envelope, onRestored)
                        is SettingsBackup.InspectResult.UnsupportedVersion ->
                            Toast.makeText(
                                activity,
                                activity.getString(R.string.backup_unsupported_version_fmt, result.format),
                                Toast.LENGTH_LONG,
                            ).show()
                        is SettingsBackup.InspectResult.Invalid ->
                            Toast.makeText(activity, result.message, Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
    }

    private fun showPassphraseUnlockSheet(
        activity: Activity,
        prefs: SharedPreferences,
        envelope: SettingsBackup.EncryptedEnvelope,
        onRestored: () -> Unit,
    ) {
        val theme = ThemeManager.getActiveTheme(activity)
        val d = activity.resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()

        val dialog = Dialog(activity)
        val content = sheetContainer(activity, theme, ::dp)

        content.addView(TextView(activity).apply {
            text = activity.getString(R.string.backup_encrypted_title)
            textSize = 18f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(theme.primaryText)
        })
        val meta = buildMetaLine(activity, envelope.createdAtMs, envelope.appVersion, encrypted = true)
        content.addView(TextView(activity).apply {
            text = if (meta.isNotEmpty()) activity.getString(R.string.backup_unlock_prompt_fmt, meta)
            else activity.getString(R.string.backup_unlock_prompt)
            textSize = 13f
            setTextColor(theme.secondaryText)
            setPadding(0, dp(6), 0, dp(14))
        })

        val (passRow, passEdit) = buildPassphraseInput(
            activity = activity,
            theme = theme,
            dp = ::dp,
            hint = activity.getString(R.string.backup_passphrase_hint),
        )
        content.addView(passRow)

        val errorTv = TextView(activity).apply {
            textSize = 12f
            setTextColor(0xFFE05555.toInt())
            setPadding(0, dp(8), 0, 0)
            visibility = View.GONE
        }
        content.addView(errorTv)

        val btnRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(16) }
        }
        val cancelBtn = sheetButton(activity, activity.getString(R.string.common_cancel), theme, accent = false, dp = ::dp)
        val unlockBtn = sheetButton(activity, activity.getString(R.string.backup_unlock), theme, accent = true, dp = ::dp)
        btnRow.addView(cancelBtn, LinearLayout.LayoutParams(0, dp(46), 1f).apply { marginEnd = dp(10) })
        btnRow.addView(unlockBtn, LinearLayout.LayoutParams(0, dp(46), 1f))
        content.addView(btnRow)

        cancelBtn.setOnClickListener { dialog.dismiss() }
        unlockBtn.setOnClickListener {
            val pass = passEdit.text.toString()
            if (pass.isEmpty()) {
                errorTv.text = activity.getString(R.string.backup_enter_passphrase_err)
                errorTv.visibility = View.VISIBLE
                return@setOnClickListener
            }
            errorTv.visibility = View.GONE
            unlockBtn.isEnabled = false
            cancelBtn.isEnabled = false
            unlockBtn.text = activity.getString(R.string.backup_unlocking)
            AppExecutors.io {
                val res = SettingsBackup.decrypt(envelope, pass)
                activity.runOnUiThread {
                    if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                    when (res) {
                        is SettingsBackup.DecryptResult.Ready -> {
                            dialog.dismiss()
                            showRestorePreviewSheet(activity, prefs, res.backup, onRestored)
                        }
                        SettingsBackup.DecryptResult.WrongPassphrase -> {
                            unlockBtn.isEnabled = true
                            cancelBtn.isEnabled = true
                            unlockBtn.text = activity.getString(R.string.backup_unlock)
                            errorTv.text = activity.getString(R.string.backup_wrong_passphrase)
                            errorTv.visibility = View.VISIBLE
                            passEdit.selectAll()
                            passEdit.requestFocus()
                        }
                        is SettingsBackup.DecryptResult.Invalid -> {
                            dialog.dismiss()
                            Toast.makeText(activity, res.message, Toast.LENGTH_LONG).show()
                        }
                    }
                }
            }
        }

        showBottomDialog(dialog, content, softInputAdjust = true)
        passEdit.requestFocus()
        @Suppress("DEPRECATION")
        dialog.window?.setSoftInputMode(
            WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or
                WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE
        )
    }

    private fun showRestorePreviewSheet(
        activity: Activity,
        prefs: SharedPreferences,
        backup: SettingsBackup.ParsedBackup,
        onRestored: () -> Unit,
    ) {
        val theme = ThemeManager.getActiveTheme(activity)
        val d = activity.resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()

        val dialog = Dialog(activity)
        val content = sheetContainer(activity, theme, ::dp)

        content.addView(TextView(activity).apply {
            text = activity.getString(R.string.backup_restore_title)
            textSize = 18f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(theme.primaryText)
        })

        // Summary card
        val summaryCard = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = GradientDrawable().apply {
                setColor(theme.windowBg)
                cornerRadius = 12 * d
                setStroke(dp(1), theme.divider)
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(12) }
        }
        summaryCard.addView(TextView(activity).apply {
            text = buildCountsLine(activity, backup.summary)
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(theme.primaryText)
        })
        val meta = buildMetaLine(
            activity,
            backup.summary.createdAtMs,
            backup.summary.appVersion,
            backup.summary.encrypted,
        )
        if (meta.isNotEmpty()) {
            summaryCard.addView(TextView(activity).apply {
                text = meta
                textSize = 12f
                setTextColor(theme.secondaryText)
                setPadding(0, dp(4), 0, 0)
            })
        }
        content.addView(summaryCard)

        val hasExisting = TvStore.list(prefs).isNotEmpty()
        if (hasExisting) {
            content.addView(TextView(activity).apply {
                text = activity.getString(R.string.backup_restore_warning)
                textSize = 13f
                setTextColor(theme.secondaryText)
                setPadding(0, dp(12), 0, 0)
            })
        }
        if (backup.summary.hasBluetoothPc) {
            content.addView(TextView(activity).apply {
                text = activity.getString(R.string.backup_restore_bt_note)
                textSize = 12f
                setTextColor(ColorUtil.withAlpha(theme.secondaryText, 0xCC))
                setPadding(0, dp(8), 0, 0)
            })
        }
        if (backup.summary.hasMiniRemoteEnabled && !NotificationMiniRemote.hasNotificationPermission(activity)) {
            content.addView(TextView(activity).apply {
                text = activity.getString(R.string.backup_restore_lockscreen_note)
                textSize = 12f
                setTextColor(ColorUtil.withAlpha(theme.secondaryText, 0xCC))
                setPadding(0, dp(8), 0, 0)
            })
        }

        val btnRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(18) }
        }
        val cancelBtn = sheetButton(activity, activity.getString(R.string.common_cancel), theme, accent = false, dp = ::dp)
        val restoreBtn = sheetButton(activity, activity.getString(R.string.backup_btn_restore), theme, accent = true, dp = ::dp)
        btnRow.addView(cancelBtn, LinearLayout.LayoutParams(0, dp(46), 1f).apply { marginEnd = dp(10) })
        btnRow.addView(restoreBtn, LinearLayout.LayoutParams(0, dp(46), 1f))
        content.addView(btnRow)

        cancelBtn.setOnClickListener { dialog.dismiss() }
        restoreBtn.setOnClickListener {
            restoreBtn.isEnabled = false
            cancelBtn.isEnabled = false
            restoreBtn.text = activity.getString(R.string.backup_restoring)
            AppExecutors.io {
                val ok = runCatching {
                    SettingsBackup.applyBackup(activity.applicationContext, prefs, backup)
                }.getOrDefault(false)
                activity.runOnUiThread {
                    if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                    dialog.dismiss()
                    if (ok) {
                        Toast.makeText(activity, activity.getString(R.string.backup_restored_ok), Toast.LENGTH_SHORT).show()
                        onRestored()
                    } else {
                        Toast.makeText(activity, activity.getString(R.string.backup_restore_failed), Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }

        showBottomDialog(dialog, content, softInputAdjust = false)
    }

    /** Restarts into [MainActivity] with a clean task stack so restored settings take effect everywhere. */
    fun restartApp(activity: Activity) {
        val intent = Intent(activity, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        }
        activity.startActivity(intent)
        activity.finish()
    }

    // ── Shared bottom-sheet primitives ────────────────────────────────────────

    private fun sheetContainer(
        activity: Activity,
        theme: ThemeConfig,
        dp: (Int) -> Int,
    ): LinearLayout {
        val d = activity.resources.displayMetrics.density
        return LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(4), dp(20), dp(20))
            background = GradientDrawable().apply {
                setColor(theme.surfaceBg)
                val r = 20 * d
                cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
            }
            val handleZone = activity.createSheetHandleZone(
                color = ColorUtil.withAlpha(theme.secondaryText, 0x55),
                pillWidthDp = 38,
                bottomMarginDp = 6,
            ).also { it.tag = "sheet_drag_handle" }
            addView(handleZone)
        }
    }

    private fun buildPassphraseInput(
        activity: Activity,
        theme: ThemeConfig,
        dp: (Int) -> Int,
        hint: String,
    ): Pair<LinearLayout, EditText> {
        val d = activity.resources.displayMetrics.density
        val row = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable().apply {
                setColor(theme.windowBg)
                cornerRadius = 11 * d
                setStroke(dp(1), theme.btnGhostBorder)
            }
            setPadding(dp(12), 0, dp(4), 0)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(48),
            )
        }
        var visible = false
        val edit = EditText(activity).apply {
            this.hint = hint
            setSingleLine()
            background = null
            textSize = 15f
            setTextColor(theme.primaryText)
            setHintTextColor(ColorUtil.withAlpha(theme.secondaryText, 0x99))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)
        }
        val eye = ImageView(activity).apply {
            setImageResource(R.drawable.ic_visibility_off)
            setColorFilter(theme.secondaryText)
            contentDescription = context.getString(R.string.backup_show_passphrase_desc)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setPadding(dp(10), dp(10), dp(10), dp(10))
            layoutParams = LinearLayout.LayoutParams(dp(42), dp(42))
            isClickable = true
            isFocusable = true
            setOnClickListener {
                visible = !visible
                val sel = edit.selectionEnd.coerceAtLeast(0)
                edit.inputType = if (visible) {
                    InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                } else {
                    InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                }
                edit.setSelection(sel.coerceAtMost(edit.text.length))
                setImageResource(if (visible) R.drawable.ic_visibility else R.drawable.ic_visibility_off)
                contentDescription = context.getString(if (visible) R.string.backup_hide_passphrase_desc else R.string.backup_show_passphrase_desc)
            }
        }
        row.addView(edit)
        row.addView(eye)
        return row to edit
    }

    private fun sheetButton(
        activity: Activity,
        label: String,
        theme: ThemeConfig,
        accent: Boolean,
        dp: (Int) -> Int,
    ): TextView {
        val d = activity.resources.displayMetrics.density
        return TextView(activity).apply {
            text = label
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setTextColor(if (accent) theme.btnAccentText else theme.primaryText)
            background = if (accent) {
                UiKit.roundedBg(theme.btnAccentBg, 11 * d)
            } else {
                UiKit.roundedBg(0, 11 * d, strokeWidthPx = dp(1), strokeColor = theme.btnGhostBorder)
            }
            isClickable = true
            isFocusable = true
        }
    }

    private fun showBottomDialog(dialog: Dialog, content: View, softInputAdjust: Boolean) {
        val handle = content.findViewWithTag<View>("sheet_drag_handle")
        if (handle != null) {
            attachSheetDragToDismiss(dialog, content, handle)
        }
        UiKit.showBottomSheetDialog(dialog, content, softInputAdjust = softInputAdjust)
    }

    private fun buildCountsLine(context: Activity, summary: SettingsBackup.BackupSummary): String {
        val res = context.resources
        val parts = ArrayList<String>(3)
        parts.add(res.getQuantityString(R.plurals.backup_count_devices, summary.deviceCount, summary.deviceCount))
        if (summary.smartLightCount > 0) {
            parts.add(res.getQuantityString(R.plurals.backup_count_smart_lights, summary.smartLightCount, summary.smartLightCount))
        }
        if (summary.customThemeCount > 0) {
            parts.add(res.getQuantityString(R.plurals.backup_count_custom_themes, summary.customThemeCount, summary.customThemeCount))
        }
        return parts.joinToString(" · ")
    }

    private fun buildMetaLine(context: Activity, createdAtMs: Long, appVersion: String, encrypted: Boolean): String {
        val parts = ArrayList<String>(3)
        if (createdAtMs > 0L) {
            val formatted = DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(createdAtMs))
            parts.add(context.getString(R.string.backup_meta_created_fmt, formatted))
        }
        if (appVersion.isNotBlank()) parts.add("v$appVersion")
        if (encrypted) parts.add(context.getString(R.string.backup_meta_encrypted))
        return parts.joinToString(" · ")
    }
}
