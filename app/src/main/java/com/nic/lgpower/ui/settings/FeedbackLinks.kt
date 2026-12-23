package com.nic.lgpower.ui.settings

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.widget.Toast
import com.nic.lgpower.BuildConfig
import com.nic.lgpower.R

/** Opens a prefilled GitHub issue on wikid24/TVPower for feedback and bug reports. */
object FeedbackLinks {
    const val ISSUES_URL = "https://github.com/wikid24/TVPower/issues"
    const val NEW_ISSUE_URL = "https://github.com/wikid24/TVPower/issues/new"

    fun body(): String = buildString {
        append("### Description\n\n")
        append("\n\n")
        append("### Environment\n")
        append("- App: TV Power ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})\n")
        append("- Android: ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})\n")
        append("- Device: ${Build.MANUFACTURER} ${Build.MODEL}\n")
    }

    fun uri(): Uri =
        Uri.parse("$NEW_ISSUE_URL?body=${Uri.encode(body())}")

    fun open(context: Context) {
        val intent = Intent(Intent.ACTION_VIEW, uri())
        try {
            context.startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("GitHub Issues URL", ISSUES_URL))
            Toast.makeText(context, context.getString(R.string.settings_no_browser_copied_fmt, ISSUES_URL), Toast.LENGTH_LONG).show()
        }
    }
}
