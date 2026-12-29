package com.nic.lgpower.ui.theme

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import com.nic.lgpower.core.AppPrefs
import com.nic.lgpower.core.TvStore
import org.json.JSONObject
import java.util.Locale

/**
 * Loads and applies the built-in JSON themes (`assets/themes/<id>.json`) and per-device
 * appearance overrides (theme + accent color + OK button accent).
 */
object ThemeManager {

    internal const val PREF_KEY = "theme_id"
    private val cache = java.util.concurrent.ConcurrentHashMap<String, ThemeConfig>()
    @Volatile private var availableThemeIds: Set<String>? = null

    // Dark and Light are pinned to the top of the picker; other presets follow alphabetically.
    private val pinnedOrder = listOf("dark", "light")

    /** Global fallback theme chosen in Settings (used by devices without a per-device theme override). */
    fun getGlobalThemeId(context: Context): String =
        prefs(context).getString(PREF_KEY, "dark") ?: "dark"

    /** Effective theme ID for the currently active device (falls back to [getGlobalThemeId]). */
    fun getActiveThemeId(context: Context): String {
        val p = prefs(context)
        val devTheme = TvStore.active(p)?.themeId
        if (!devTheme.isNullOrBlank() && themeExists(context, devTheme)) return devTheme
        val global = getGlobalThemeId(context)
        return if (themeExists(context, global)) global else "dark"
    }

    fun setActiveThemeId(context: Context, id: String) =
        prefs(context).edit().putString(PREF_KEY, id).apply()

    fun getActiveTheme(context: Context): ThemeConfig =
        runCatching { loadTheme(context, getActiveThemeId(context)) }
            .getOrElse { loadTheme(context, "dark") }

    /**
     * Resolves the effective theme for a specific [device] (e.g. a pinned widget / QuickPad target),
     * falling back to [getGlobalThemeId] rather than a different active device's override.
     */
    fun getThemeForDevice(context: Context, device: TvStore.Tv?): ThemeConfig {
        val devTheme = device?.themeId
        val id = when {
            !devTheme.isNullOrBlank() && themeExists(context, devTheme) -> devTheme
            themeExists(context, getGlobalThemeId(context)) -> getGlobalThemeId(context)
            else -> "dark"
        }
        return runCatching { loadTheme(context, id) }.getOrElse { loadTheme(context, "dark") }
    }

    fun getThemeById(context: Context, id: String): ThemeConfig? =
        runCatching { loadTheme(context, id) }.getOrNull()

    /** Effective accent color for the currently active device (null by default / when disabled). */
    fun getActiveAccentColor(context: Context): Int? =
        TvStore.effectiveAccent(TvStore.active(prefs(context)))

    /** Whether to show the active device's accent color on the D-pad OK button (per-device, disabled by default). */
    fun isAccentOkButtonEnabled(context: Context): Boolean =
        TvStore.active(prefs(context))?.accentOkButton == true

    /** Base theme ID (excludes per-device accent overrides). */
    fun getActiveBaseThemeSignature(context: Context): String = getActiveThemeId(context)

    /**
     * Compact visual-state token covering the effective theme, active device accent color,
     * and OK-button accent setting so MainActivity updates cleanly whenever appearance changes.
     */
    fun getActiveVisualSignature(context: Context): String {
        val base = getActiveBaseThemeSignature(context)
        val accent = getActiveAccentColor(context)?.toString() ?: "off"
        val okAccent = if (isAccentOkButtonEnabled(context)) "1" else "0"
        return "$base:$accent:$okAccent"
    }

    private fun getAvailableThemeIds(context: Context): Set<String> {
        availableThemeIds?.let { return it }
        val ids = (context.assets.list("themes") ?: emptyArray())
            .asSequence()
            .filter { it.endsWith(".json") }
            .map { it.removeSuffix(".json") }
            .toSet()
        availableThemeIds = ids
        return ids
    }

    private fun themeExists(context: Context, id: String): Boolean {
        if (cache.containsKey(id)) return true
        return id in getAvailableThemeIds(context)
    }

    fun listThemes(context: Context): List<ThemeConfig> =
        getAvailableThemeIds(context)
            .mapNotNull { runCatching { loadTheme(context, it) }.getOrNull() }
            .sortedWith(compareBy(
                { pinnedOrder.indexOf(it.id).let { i -> if (i == -1) Int.MAX_VALUE else i } },
                { it.name.lowercase(Locale.ROOT) }
            ))

    private fun loadTheme(context: Context, id: String): ThemeConfig {
        cache[id]?.let { return it }
        val text = context.assets.open("themes/$id.json").bufferedReader().use { it.readText() }
        return ThemeConfig.fromJson(JSONObject(text)).also { cache[id] = it }
    }

    private fun prefs(context: Context) =
        AppPrefs.get(context)

    /** Walk the view tree applying colors to any view that carries a theme tag. */
    fun applyToRoot(root: View, theme: ThemeConfig) = walkViews(root, theme)

    private fun walkViews(view: View, theme: ThemeConfig) {
        applyTag(view, theme)
        if (view is android.widget.Switch) {
            styleSwitch(view, theme)
        }
        if (view is ViewGroup) repeat(view.childCount) { walkViews(view.getChildAt(it), theme) }
    }

    fun styleSwitch(sw: android.widget.Switch, theme: ThemeConfig) {
        val states = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
        sw.trackTintList = android.content.res.ColorStateList(
            states,
            intArrayOf(theme.switchTrackOn, theme.switchTrackOff),
        )
        sw.thumbTintList = android.content.res.ColorStateList(
            states,
            intArrayOf(theme.switchThumbOn, theme.switchThumbOff),
        )
    }

    private fun applyTag(view: View, theme: ThemeConfig) {
        val density = view.context.resources.displayMetrics.density
        when (view.tag as? String) {
            "window_bg"     -> view.setBackgroundColor(theme.windowBg)
            "surface_bg"    -> view.background = roundRect(theme.surfaceBg, 14f * density)
            "btn_label"     -> (view as? TextView)?.setTextColor(theme.secondaryText)
            "section_label" -> (view as? TextView)?.setTextColor(theme.sectionLabel)
            "row_label"     -> (view as? TextView)?.setTextColor(theme.primaryText)
            "row_value"     -> (view as? TextView)?.setTextColor(theme.secondaryText)
            "divider"       -> view.setBackgroundColor(theme.divider)
            "chevron"       -> (view as? android.widget.ImageView)?.imageTintList =
                android.content.res.ColorStateList.valueOf(ColorUtil.withAlpha(theme.secondaryText, 0x99))
            "circle_btn"    -> view.background = oval(theme.circleBtnBg)
            "dpad_ring"     -> view.background = oval(theme.dpadRingBg)
            "pill"          -> view.background = roundRect(theme.pillBg, 28f * density)
            "pill_divider"  -> view.setBackgroundColor(theme.pillDivider)
            "pill_label"    -> (view as? TextView)?.setTextColor(theme.pillLabelText)
            "title"         -> (view as? TextView)?.setTextColor(theme.primaryText)
        }
    }

    private fun oval(color: Int) = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(color)
    }

    private fun roundRect(color: Int, radius: Float) = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = radius
        setColor(color)
    }
}
