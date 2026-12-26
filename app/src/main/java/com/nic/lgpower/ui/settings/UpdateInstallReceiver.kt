package com.nic.lgpower.ui.settings

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build

/**
 * Internal receiver for [PackageInstaller.Session.commit] status callbacks so TVPower can
 * launch the system update confirmation UI cleanly from the active foreground Activity.
 */
class UpdateInstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val token = intent.getLongExtra(EXTRA_COMMIT_TOKEN, -1L)
        if (token < 0L) return
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        val message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
        when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val confirmIntent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(Intent.EXTRA_INTENT)
                }
                AppUpdaterUi.onSessionUserAction(context.applicationContext, token, confirmIntent)
            }
            PackageInstaller.STATUS_SUCCESS -> {
                AppUpdaterUi.onSessionFinished(token, success = true, aborted = false, message = null)
            }
            PackageInstaller.STATUS_FAILURE_ABORTED -> {
                AppUpdaterUi.onSessionFinished(token, success = false, aborted = true, message = message)
            }
            else -> {
                AppUpdaterUi.onSessionFinished(token, success = false, aborted = false, message = message)
            }
        }
    }

    companion object {
        internal const val EXTRA_COMMIT_TOKEN = "com.nic.lgpower.EXTRA_UPDATE_COMMIT_TOKEN"
    }
}
