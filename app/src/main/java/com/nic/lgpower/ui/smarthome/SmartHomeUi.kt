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
    internal val HEAT_ORANGE = 0xFFEA7B43.toInt()
    internal val COOL_BLUE = 0xFF4CA8F5.toInt()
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

    private val KELVIN_STOPS: Array<Pair<Int, Int>> = arrayOf(
        1700 to 0xFFFF8B38.toInt(), // Deep candle amber
        2200 to 0xFFFFAA55.toInt(), // Warm candlelight
        2700 to 0xFFFFCA7A.toInt(), // Soft warm white
        3500 to 0xFFFFE6BD.toInt(), // Soft white
        4200 to 0xFFFFF6E8.toInt(), // Neutral white
        5200 to 0xFFE6F2FF.toInt(), // Crisp daylight
        6500 to 0xFFB8DCFF.toInt(), // Cool sky white
    )

    /** Maps a Kelvin color temperature (1700K–6500K) to a smooth, accurate visual preview color. */
    internal fun kelvinToColor(kelvin: Int): Int {
        val k = kelvin.coerceIn(KELVIN_STOPS.first().first, KELVIN_STOPS.last().first)
        for (i in 0 until KELVIN_STOPS.size - 1) {
            val (k0, c0) = KELVIN_STOPS[i]
            val (k1, c1) = KELVIN_STOPS[i + 1]
            if (k <= k1) {
                val t = if (k1 > k0) (k - k0).toFloat() / (k1 - k0).toFloat() else 0f
                return ColorUtil.mix(c0, c1, t)
            }
        }
        return KELVIN_STOPS.last().second
    }

    /** Short human-friendly warmth label paired with the numeric Kelvin readout. */
    internal fun kelvinLabel(context: Context, kelvin: Int): String = when {
        kelvin < 2200 -> context.getString(R.string.ha_ct_candle)
        kelvin < 3100 -> context.getString(R.string.ha_ct_warm)
        kelvin < 3800 -> context.getString(R.string.ha_ct_soft)
        kelvin < 4600 -> context.getString(R.string.ha_ct_neutral)
        kelvin < 5600 -> context.getString(R.string.ha_ct_daylight)
        else -> context.getString(R.string.ha_ct_cool)
    }

    /** Styles a [SeekBar] with a slim warm-to-cool Kelvin spectrum track matching standard sliders. */
    internal fun styleColorTempSeekBar(
        seekBar: SeekBar,
        minCt: Int,
        maxCt: Int,
        currentKelvin: Int,
        d: Float,
        theme: ThemeConfig,
    ) {
        val steps = 8
        val span = (maxCt - minCt).coerceAtLeast(100)
        val colors = IntArray(steps + 1) { idx ->
            kelvinToColor(minCt + (span * idx) / steps)
        }
        val trackHeight = (3f * d).toInt().coerceAtLeast(3)
        val isLightSurface = ColorUtil.luminance(theme.surfaceBg) > 0.55f
        val track = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, colors).apply {
            cornerRadius = 1.5f * d
            setSize(-1, trackHeight)
            if (isLightSurface) {
                setStroke(1, ColorUtil.withAlpha(theme.primaryText, 0x22))
            }
        }
        val transparent = android.graphics.drawable.ColorDrawable(0)
        val trackLayer = android.graphics.drawable.LayerDrawable(arrayOf(track, transparent)).apply {
            setId(0, android.R.id.background)
            setId(1, android.R.id.progress)
            setLayerHeight(0, trackHeight)
            setLayerGravity(0, Gravity.CENTER_VERTICAL)
            setLayerHeight(1, trackHeight)
            setLayerGravity(1, Gravity.CENTER_VERTICAL)
        }
        seekBar.progressTintList = null
        seekBar.progressBackgroundTintList = null
        seekBar.thumbTintList = null
        seekBar.splitTrack = false
        seekBar.progressDrawable = trackLayer
        updateColorTempThumb(seekBar, currentKelvin, d, theme)
    }

    /** Updates the circular thumb of a Color Temp [SeekBar] to match [kelvin] live while dragging. */
    internal fun updateColorTempThumb(seekBar: SeekBar, kelvin: Int, d: Float, theme: ThemeConfig) {
        val size = (14.5f * d).toInt().coerceAtLeast(12)
        val stroke = (1.25f * d).toInt().coerceAtLeast(1)
        val isLightSurface = ColorUtil.luminance(theme.surfaceBg) > 0.55f
        val strokeColor = if (isLightSurface) {
            ColorUtil.withAlpha(theme.primaryText, 0x55)
        } else {
            ColorUtil.withAlpha(theme.windowBg, 0xD8)
        }
        val thumb = (seekBar.thumb as? GradientDrawable)?.mutate() as? GradientDrawable
            ?: GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setSize(size, size)
            }.also { seekBar.thumb = it }
        thumb.setColor(kelvinToColor(kelvin))
        thumb.setStroke(stroke, strokeColor)
        seekBar.invalidate()
    }

    /** Updates a small preview swatch dot next to a Kelvin readout. */
    internal fun updateKelvinSwatch(dot: View, kelvin: Int, d: Float, theme: ThemeConfig) {
        val gd = (dot.background as? GradientDrawable)?.mutate() as? GradientDrawable
            ?: GradientDrawable().apply { shape = GradientDrawable.OVAL }.also { dot.background = it }
        gd.shape = GradientDrawable.OVAL
        gd.setColor(kelvinToColor(kelvin))
        gd.setStroke((1f * d).toInt().coerceAtLeast(1), ColorUtil.withAlpha(theme.primaryText, 0x38))
    }

    internal fun mutedActionColor(activity: Activity, theme: ThemeConfig): Int =
        ThemeManager.getActiveAccentColor(activity)
            ?: ColorUtil.mix(theme.secondaryText, theme.primaryText, 0.45f)

    internal fun stylePowerButton(
        btn: ImageButton,
        isOn: Boolean,
        activity: Activity,
        theme: ThemeConfig,
        d: Float,
        activeColor: Int? = null,
    ) {
        val fillColor = activeColor ?: ThemeManager.getActiveAccentColor(activity) ?: SOFT_BULB_WARM
        val targetDesc = btn.context.getString(if (isOn) R.string.lights_turn_off else R.string.lights_turn_on)
        if (btn.contentDescription != targetDesc) btn.contentDescription = targetDesc
        val gd = (btn.background as? GradientDrawable)?.mutate() as? GradientDrawable
            ?: GradientDrawable().apply { shape = GradientDrawable.OVAL }.also { btn.background = it }
        gd.shape = GradientDrawable.OVAL
        val strokePx = (1.25f * d).toInt().coerceAtLeast(1)
        if (isOn) {
            val iconTint = ColorUtil.contrastText(fillColor)
            if (btn.imageTintList?.defaultColor != iconTint) {
                btn.imageTintList = ColorStateList.valueOf(iconTint)
            }
            gd.setColor(fillColor)
            gd.setStroke(strokePx, fillColor)
        } else {
            val iconTint = ColorUtil.withAlpha(theme.secondaryText, 0x88)
            if (btn.imageTintList?.defaultColor != iconTint) {
                btn.imageTintList = ColorStateList.valueOf(iconTint)
            }
            gd.setColor(ColorUtil.withAlpha(theme.secondaryText, 0x0E))
            gd.setStroke(strokePx, theme.btnGhostBorder)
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
