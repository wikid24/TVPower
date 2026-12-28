package com.nic.lgpower.ui.smarthome

import com.nic.lgpower.devices.smarthome.*

import android.annotation.SuppressLint
import android.app.Activity
import android.app.Dialog
import android.content.ClipData
import android.content.Context
import android.content.SharedPreferences
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.view.DragEvent
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import kotlin.math.hypot
import com.nic.lgpower.R
import com.nic.lgpower.ui.theme.ColorUtil
import com.nic.lgpower.ui.theme.ThemeConfig
import com.nic.lgpower.ui.theme.ThemeManager
import com.nic.lgpower.ui.views.WrapLayout

/**
 * Fast, 1-tap Smart Home / Lights UI panel and reusable setup/control/preset dialogs.
 *
 * Built strictly against [SmartDevice], [SmartGroup], [SmartScene], and [SmartDriverRegistry]
 * so future drivers (WiZ, WLED, Govee, Hue, Shelly, Home Assistant) and device kinds
 * (switches, plugs, blinds) render seamlessly without UI rewrites.
 */
object SmartHomeUi {

    // Subtle muted OLED-friendly indicator tints (never blinding white or loud yellow)
    internal val SOFT_BULB_WARM = 0xFFCFA968.toInt()
    internal val SOFT_TEMP_TRACK = 0xFFC8A978.toInt()
    internal val HEAT_ORANGE = 0xFFEA7B43.toInt()
    internal val COOL_BLUE = 0xFF4CA8F5.toInt()
    internal val REMOVE_RED = 0xFFE05555.toInt()
    internal val IPV4_REGEX = Regex("^((25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)\\.){3}(25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)$")

    @androidx.annotation.DrawableRes
    internal fun iconResForKind(kind: SmartDeviceKind): Int = when (kind) {
        SmartDeviceKind.LIGHT -> R.drawable.ic_lightbulb
        SmartDeviceKind.SWITCH -> R.drawable.ic_smart_switch
        SmartDeviceKind.PLUG -> R.drawable.ic_smart_plug
        SmartDeviceKind.BLIND -> R.drawable.ic_smart_blind
        SmartDeviceKind.FAN -> R.drawable.ic_smart_fan
        SmartDeviceKind.CLIMATE -> R.drawable.ic_smart_thermostat
        SmartDeviceKind.SCENE -> R.drawable.ic_smart_scene
        SmartDeviceKind.OTHER -> R.drawable.ic_smart_switch
    }

    internal fun hvacModeLabel(context: Context, mode: String): String = when (mode.lowercase()) {
        "off" -> context.getString(R.string.ha_hvac_off)
        "heat" -> context.getString(R.string.ha_hvac_heat)
        "cool" -> context.getString(R.string.ha_hvac_cool)
        "auto" -> context.getString(R.string.ha_hvac_auto)
        "heat_cool" -> context.getString(R.string.ha_hvac_heat_cool)
        "dry" -> context.getString(R.string.ha_hvac_dry)
        "fan_only" -> context.getString(R.string.ha_hvac_fan_only)
        else -> mode.replaceFirstChar { it.uppercase() }
    }

    internal fun formatTemp(value: Float, unit: String): String {
        val rounded = kotlin.math.round(value * 10f) / 10f
        return if (rounded % 1f == 0f) "${rounded.toInt()}$unit" else "$rounded$unit"
    }

    internal fun mutedTrackColor(activity: Activity, theme: ThemeConfig): Int {
        val devAccent = ThemeManager.getActiveAccentColor(activity)
        return if (devAccent != null) ColorUtil.mix(theme.surfaceBg, devAccent, 0.72f)
        else theme.switchTrackOn
    }

    internal fun mutedThumbColor(activity: Activity, theme: ThemeConfig): Int {
        val devAccent = ThemeManager.getActiveAccentColor(activity)
        return if (devAccent != null) ColorUtil.mix(theme.surfaceBg, devAccent, 0.85f)
        else ColorUtil.mix(theme.surfaceBg, theme.primaryText, 0.62f)
    }

    internal fun mutedTempTrackColor(theme: ThemeConfig): Int =
        ColorUtil.mix(theme.surfaceBg, SOFT_TEMP_TRACK, 0.60f)

    internal fun mutedActionColor(activity: Activity, theme: ThemeConfig): Int =
        ThemeManager.getActiveAccentColor(activity)
            ?: ColorUtil.mix(theme.secondaryText, theme.primaryText, 0.45f)

    internal fun stylePowerButton(btn: ImageButton, isOn: Boolean, activity: Activity, theme: ThemeConfig, d: Float) {
        val devAccent = ThemeManager.getActiveAccentColor(activity)
        val targetDesc = btn.context.getString(if (isOn) R.string.lights_turn_off else R.string.lights_turn_on)
        if (btn.contentDescription != targetDesc) btn.contentDescription = targetDesc
        val gd = (btn.background as? GradientDrawable)?.mutate() as? GradientDrawable
            ?: GradientDrawable().apply { shape = GradientDrawable.OVAL }.also { btn.background = it }
        gd.shape = GradientDrawable.OVAL
        val strokePx = (1f * d).toInt()
        if (isOn) {
            val bg = if (devAccent != null) {
                ColorUtil.mix(theme.surfaceBg, devAccent, 0.30f)
            } else {
                ColorUtil.mix(theme.surfaceBg, theme.primaryText, 0.16f)
            }
            val border = if (devAccent != null) {
                ColorUtil.mix(theme.surfaceBg, devAccent, 0.62f)
            } else {
                theme.btnGhostBorderPressed
            }
            val iconTint = if (devAccent != null) {
                ColorUtil.mix(devAccent, theme.primaryText, 0.25f)
            } else {
                ColorUtil.mix(theme.secondaryText, theme.primaryText, 0.78f)
            }
            if (btn.imageTintList?.defaultColor != iconTint) {
                btn.imageTintList = ColorStateList.valueOf(iconTint)
            }
            gd.setColor(bg)
            gd.setStroke(strokePx, border)
        } else {
            val iconTint = ColorUtil.withAlpha(theme.secondaryText, 0xAA)
            if (btn.imageTintList?.defaultColor != iconTint) {
                btn.imageTintList = ColorStateList.valueOf(iconTint)
            }
            gd.setColor(ColorUtil.withAlpha(theme.secondaryText, 0x12))
            gd.setStroke(strokePx, theme.divider)
        }
    }

    internal fun attachLeadingIcon(tv: TextView, @androidx.annotation.DrawableRes iconRes: Int, sizePx: Int, tint: Int, padPx: Int) {
        val drawable = androidx.core.content.ContextCompat.getDrawable(tv.context, iconRes)?.mutate() ?: return
        drawable.setBounds(0, 0, sizePx, sizePx)
        androidx.core.graphics.drawable.DrawableCompat.setTint(drawable, tint)
        tv.setCompoundDrawablesRelative(drawable, null, null, null)
        tv.compoundDrawablePadding = padPx
    }

}
