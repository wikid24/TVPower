package com.nic.lgpower

import android.app.Activity
import android.os.Bundle
import android.os.VibrationEffect
import android.os.Vibrator
import android.widget.Toast

class AppShortcutActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val appId = intent.getStringExtra("app_id") ?: run { finish(); return }
        val title = intent.getStringExtra("app_title") ?: appId

        getSystemService(Vibrator::class.java)
            ?.vibrate(VibrationEffect.createOneShot(50, VibrationEffect.DEFAULT_AMPLITUDE))

        AppExecutors.io {
            val prefs = getSharedPreferences("webos", MODE_PRIVATE)
            val result = when {
                TvStore.activeIsAndroidTvFamily(prefs) -> ShieldClient(this).launchApp(appId)
                TvStore.activeIsSamsung(prefs) -> {
                    when (val r = SamsungTvClient(this).launchApp(appId)) {
                        SamsungTvClient.Result.Success -> WebOsClient.Result.Success
                        is SamsungTvClient.Result.Error -> WebOsClient.Result.Error(r.message)
                    }
                }
                else -> {
                    val client = WebOsClient(this)
                    // The shared session may be a socket left half-open while the phone slept
                    client.resetConnection()
                    client.launchApp(appId)
                }
            }
            runOnUiThread {
                when (result) {
                    is WebOsClient.Result.NeedsPairing ->
                        Toast.makeText(
                            this,
                            if (TvStore.activeIsShield(prefs)) "Open TV Power to finish pairing your Shield, then tap again"
                            else "Accept pairing on your TV, then tap again",
                            Toast.LENGTH_LONG,
                        ).show()
                    is WebOsClient.Result.Error ->
                        Toast.makeText(this, "Error launching $title: ${result.message}", Toast.LENGTH_SHORT).show()
                    else -> {}
                }
                finish()
            }
        }
    }
}
