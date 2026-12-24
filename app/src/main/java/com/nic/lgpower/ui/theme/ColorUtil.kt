package com.nic.lgpower.ui.theme

import android.graphics.Color
import java.util.Locale

/** Small color-math helpers shared by the theme engine and the editor. */
object ColorUtil {

    /** Linear blend of two colors in RGB space. t=0 → a, t=1 → b. */
    fun mix(a: Int, b: Int, t: Float): Int {
        val s = t.coerceIn(0f, 1f)
        return Color.rgb(
            (Color.red(a)   + (Color.red(b)   - Color.red(a))   * s).toInt(),
            (Color.green(a) + (Color.green(b) - Color.green(a)) * s).toInt(),
            (Color.blue(a)  + (Color.blue(b)  - Color.blue(a))  * s).toInt()
        )
    }

    /** Same opaque RGB, new alpha (0..255). */
    fun withAlpha(color: Int, alpha: Int): Int =
        Color.argb(alpha.coerceIn(0, 255), Color.red(color), Color.green(color), Color.blue(color))

    /** Perceived luminance, 0 (black) .. 1 (white). */
    fun luminance(color: Int): Float =
        (0.299f * Color.red(color) + 0.587f * Color.green(color) + 0.114f * Color.blue(color)) / 255f

    /** Black or white, whichever reads better on top of [color]. */
    fun contrastText(color: Int): Int =
        if (luminance(color) > 0.55f) 0xFF1A1A1A.toInt() else 0xFFFFFFFF.toInt()

    /** Theme-aware destructive/error text color with >= 4.5:1 contrast on both light and dark surfaces. */
    fun dangerText(bgColor: Int): Int =
        if (luminance(bgColor) > 0.55f) 0xFFC62828.toInt() else 0xFFFF6B6B.toInt()

    /** Theme-aware positive/Wake-on-LAN text color with crisp contrast on both light and dark surfaces. */
    fun successText(bgColor: Int): Int =
        if (luminance(bgColor) > 0.55f) 0xFF15803D.toInt() else 0xFF34C759.toInt()

    /** Theme-aware amber/warning accent with crisp contrast on both light and dark surfaces. */
    fun warningText(bgColor: Int): Int =
        if (luminance(bgColor) > 0.55f) 0xFFB45309.toInt() else 0xFFF59E0B.toInt()

    /**
     * Distinct, fixed transport tint for Wi-Fi PC (green) vs Bluetooth PC (blue) badges so both
     * connections stay instantly distinguishable even when sharing the same device accent color.
     */
    fun pcTransportIconTint(isWifi: Boolean, bgColor: Int): Int {
        val candidates = if (isWifi) {
            intArrayOf(
                0xFF34C759.toInt(), // vivid emerald (dark surfaces)
                0xFF15803D.toInt(), // rich green (light surfaces)
                0xFF86EFAC.toInt(), // bright mint green (saturated dark accents)
                0xFF064E3B.toInt(), // deep forest green (bright/green accents)
            )
        } else {
            intArrayOf(
                0xFF5AC8FA.toInt(), // vivid sky blue (dark surfaces)
                0xFF0066CC.toInt(), // classic Bluetooth blue (light surfaces)
                0xFFBAE6FD.toInt(), // crisp ice blue (saturated dark accents)
                0xFF0C2D6B.toInt(), // deep royal blue (bright/cyan accents)
            )
        }
        fun score(fg: Int): Float {
            val lumDiff = kotlin.math.abs(luminance(fg) - luminance(bgColor))
            val dr = (Color.red(fg) - Color.red(bgColor)) / 255f
            val dg = (Color.green(fg) - Color.green(bgColor)) / 255f
            val db = (Color.blue(fg) - Color.blue(bgColor)) / 255f
            val rgbDist = kotlin.math.sqrt((dr * dr + dg * dg + db * db) / 3f)
            return lumDiff * 0.75f + rgbDist * 0.25f
        }
        val preferred = if (luminance(bgColor) > 0.55f) candidates[1] else candidates[0]
        if (score(preferred) >= 0.34f) return preferred
        return candidates.maxBy { score(it) }
    }

    /** "#RRGGBB" (alpha dropped) for display in the editor. */
    fun toHex(color: Int): String =
        String.format(Locale.US, "#%06X", 0xFFFFFF and color)

    /** "#AARRGGBB", used when persisting so semi-transparent values survive. */
    fun toHexArgb(color: Int): String =
        String.format(Locale.US, "#%08X", color)

    /** Parse "#RGB", "#RRGGBB" or "#AARRGGBB"; returns null on malformed input. */
    fun parseOrNull(text: String): Int? = runCatching {
        var s = text.trim()
        if (!s.startsWith("#")) s = "#$s"
        if (s.length == 4) // #RGB → #RRGGBB
            s = "#" + s.substring(1).map { "$it$it" }.joinToString("")
        Color.parseColor(s)
    }.getOrNull()
}
