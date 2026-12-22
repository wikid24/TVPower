package com.nic.lgpower.ui.setup

import com.nic.lgpower.devices.androidtv.ShieldMouseClient

import android.app.Activity
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.view.View
import android.view.WindowManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import com.nic.lgpower.R
import com.nic.lgpower.ui.theme.ThemeManager
import com.nic.lgpower.ui.views.isAlive

internal fun Activity.showShieldServicePairDialog(
    shieldMouseClient: ShieldMouseClient,
    ip: String,
    existingDialog: AlertDialog? = null,
    title: String = "Pair NVIDIA Shield",
    pinPromptText: String = "Enter the PIN displayed on your NVIDIA Shield to load installed apps, shortcuts, Settings, and trackpad:",
    successToast: String = "NVIDIA Shield connected",
    onDialogShown: (AlertDialog) -> Unit = {},
    onPaired: () -> Unit = {},
) {
    if (!isAlive() || ip.isBlank() || existingDialog?.isShowing == true) return
    val theme = ThemeManager.getActiveTheme(this)
    val d = resources.displayMetrics.density
    val statusTv = TextView(this).apply {
        text = getString(R.string.setup_shield_requesting_pin)
        textSize = 14f
        setTextColor(theme.secondaryText)
    }
    val pinField = EditText(this).apply {
        hint = getString(R.string.setup_shield_pin_hint)
        setSingleLine()
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS
        setTextColor(theme.primaryText)
        setHintTextColor(theme.secondaryText)
        visibility = View.GONE
        background = GradientDrawable().apply {
            setColor(theme.windowBg); cornerRadius = 10 * d
            setStroke((1f * d).toInt(), theme.btnGhostBorder)
        }
        setPadding((12 * d).toInt(), (10 * d).toInt(), (12 * d).toInt(), (10 * d).toInt())
    }
    val wrap = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding((20 * d).toInt(), (12 * d).toInt(), (20 * d).toInt(), 0)
        addView(statusTv)
        addView(pinField, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).also { it.topMargin = (12 * d).toInt() })
    }
    val dialog = AlertDialog.Builder(this)
        .setTitle(title)
        .setView(wrap)
        .setPositiveButton(R.string.common_pair, null)
        .setNegativeButton(R.string.common_cancel) { _, _ -> shieldMouseClient.disconnect() }
        .create()
    dialog.setOnCancelListener { shieldMouseClient.disconnect() }
    dialog.window?.setBackgroundDrawable(GradientDrawable().apply {
        setColor(theme.surfaceBg); cornerRadius = 16 * d
    })
    onDialogShown(dialog)
    dialog.show()
    dialog.findViewById<TextView>(androidx.appcompat.R.id.alertTitle)?.setTextColor(theme.primaryText)
    val pairBtn = dialog.getButton(AlertDialog.BUTTON_POSITIVE).apply {
        setTextColor(theme.btnAccentBg)
        isEnabled = false
    }
    dialog.getButton(AlertDialog.BUTTON_NEGATIVE)?.setTextColor(theme.secondaryText)

    shieldMouseClient.startPairing(
        ip = ip,
        onPinShown = {
            runOnUiThread {
                if (!isAlive() || !dialog.isShowing) return@runOnUiThread
                statusTv.text = pinPromptText
                pinField.visibility = View.VISIBLE
                pinField.requestFocus()
                pairBtn.isEnabled = true
                dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
            }
        },
        onPaired = {
            runOnUiThread {
                if (!isAlive()) return@runOnUiThread
                if (dialog.isShowing) dialog.dismiss()
                Toast.makeText(this, successToast, Toast.LENGTH_SHORT).show()
                onPaired()
            }
        },
        onFailed = { msg ->
            runOnUiThread {
                if (!isAlive() || !dialog.isShowing) return@runOnUiThread
                statusTv.text = msg
                pairBtn.isEnabled = false
            }
        },
    )

    pairBtn.setOnClickListener {
        val code = pinField.text.toString().trim()
        if (code.isEmpty()) return@setOnClickListener
        pairBtn.isEnabled = false
        statusTv.text = getString(R.string.setup_verifying_pin)
        shieldMouseClient.submitPin(
            pinCode = code,
            onSuccess = {
                runOnUiThread {
                    if (!isAlive()) return@runOnUiThread
                    if (dialog.isShowing) dialog.dismiss()
                    Toast.makeText(this, successToast, Toast.LENGTH_SHORT).show()
                    onPaired()
                }
            },
            onFailed = { msg ->
                runOnUiThread {
                    if (!isAlive() || !dialog.isShowing) return@runOnUiThread
                    statusTv.text = msg
                    pairBtn.isEnabled = true
                }
            },
        )
    }
}
