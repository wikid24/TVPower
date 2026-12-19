package com.nic.lgpower

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import org.json.JSONObject
import java.io.File

object ThemeManager {

    private const val PREF_KEY = "theme_id"
    private val cache = mutableMapOf<String, ThemeConfig>()
    // Cached custom-theme timestamps (-1L = built-in / not a custom file) to avoid flash stat() on UI thread
    private val customStamps = java.util.concurrent.ConcurrentHashMap<String, Long>()

    // Dark and Light are pinned to the top of the picker, in that order; the rest
    // (built-in then custom) follow alphabetically by name.
    private val pinnedOrder = listOf("dark", "light")

    /** Global fallback theme chosen in Settings (used by devices without a per-device theme override). */
    fun getGlobalThemeId(context: Context): String =
        prefs(context).getString(PREF_KEY, "dark") ?: "dark"

    /** Effective theme ID for the currently active device (falls back to [getGlobalThemeId]). */
    fun getActiveThemeId(context: Context): String {
        val p = prefs(context)
        val devTheme = TvStore.active(p)?.themeId
        if (!devTheme.isNullOrBlank() && themeExists(context, devTheme)) return devTheme
        return getGlobalThemeId(context)
    }

    fun setActiveThemeId(context: Context, id: String) =
        prefs(context).edit().putString(PREF_KEY, id).apply()

    fun getActiveTheme(context: Context): ThemeConfig =
        runCatching { loadTheme(context, getActiveThemeId(context)) }
            .getOrElse { loadTheme(context, "dark") }

    fun getThemeById(context: Context, id: String): ThemeConfig? =
        runCatching { loadTheme(context, id) }.getOrNull()

    /** Effective accent color for the currently active device (null by default / when disabled). */
    fun getActiveAccentColor(context: Context): Int? =
        TvStore.effectiveAccent(TvStore.active(prefs(context)))

    /** Whether to show the active device's accent color on the D-pad OK button (per-device, disabled by default). */
    fun isAccentOkButtonEnabled(context: Context): Boolean =
        TvStore.active(prefs(context))?.accentOkButton == true

    /** Base theme + custom-file timestamp (excludes per-device accent overrides). */
    fun getActiveBaseThemeSignature(context: Context): String {
        val id = getActiveThemeId(context)
        val stamp = customStamp(context, id).coerceAtLeast(0L)
        return "$id:$stamp"
    }

    /**
     * Compact visual-state token covering the effective theme, custom theme edits, active
     * device accent color, and OK-button accent setting so MainActivity updates cleanly
     * whenever appearance changes.
     */
    fun getActiveVisualSignature(context: Context): String {
        val base = getActiveBaseThemeSignature(context)
        val accent = getActiveAccentColor(context)?.toString() ?: "off"
        val okAccent = if (isAccentOkButtonEnabled(context)) "1" else "0"
        return "$base:$accent:$okAccent"
    }

    private fun themeExists(context: Context, id: String): Boolean {
        if (cache.containsKey(id)) return true
        if (customFile(context, id).exists()) return true
        return (context.assets.list("themes") ?: emptyArray()).contains("$id.json")
    }

    fun listThemes(context: Context): List<ThemeConfig> {
        val builtIn = (context.assets.list("themes") ?: emptyArray())
            .filter { it.endsWith(".json") }
            .map { it.removeSuffix(".json") }
        val custom = customDir(context).listFiles { f -> f.extension == "json" }
            ?.map { it.nameWithoutExtension } ?: emptyList()
        return (builtIn + custom).distinct()
            .mapNotNull { runCatching { loadTheme(context, it) }.getOrNull() }
            .sortedWith(compareBy(
                { pinnedOrder.indexOf(it.id).let { i -> if (i == -1) Int.MAX_VALUE else i } },
                { it.name.lowercase() }
            ))
    }

    // ── Custom theme persistence ───────────────────────────────────────────────

    private fun customDir(context: Context): File =
        File(context.filesDir, "themes").apply { if (!exists()) mkdirs() }

    private fun customFile(context: Context, id: String) = File(customDir(context), "$id.json")

    private fun customStamp(context: Context, id: String): Long {
        customStamps[id]?.let { return it }
        val f = customFile(context, id)
        val stamp = if (f.exists()) f.lastModified() else -1L
        customStamps[id] = stamp
        return stamp
    }

    fun isCustom(context: Context, id: String): Boolean = customStamp(context, id) >= 0L

    /** Persist a user theme (by its seed colors) and refresh the cache. */
    fun saveCustom(context: Context, theme: ThemeConfig) {
        val f = customFile(context, theme.id)
        f.writeText(theme.toSeedJson().toString(2))
        cache[theme.id] = theme
        customStamps[theme.id] = f.lastModified().coerceAtLeast(1L)
    }

    fun deleteCustom(context: Context, id: String) {
        customFile(context, id).delete()
        cache.remove(id)
        customStamps[id] = -1L
        val p = prefs(context)
        TvStore.clearThemeReference(p, id)
        if (getGlobalThemeId(context) == id) setActiveThemeId(context, "dark")
    }

    /** A fresh, unused id for a new custom theme. */
    fun newCustomId(context: Context): String {
        var n = 1
        while (customFile(context, "custom_$n").exists()) n++
        return "custom_$n"
    }

    /** Reads all custom theme seed JSON files for settings backup export. */
    fun exportCustomThemes(context: Context): Map<String, JSONObject> {
        val out = LinkedHashMap<String, JSONObject>()
        val files = customDir(context).listFiles { f -> f.isFile && f.extension == "json" } ?: return out
        for (file in files.sortedBy { it.name }) {
            val id = file.nameWithoutExtension
            runCatching { out[id] = JSONObject(file.readText()) }
        }
        return out
    }

    /** Replaces all custom theme JSON files on disk (used when restoring a settings backup). */
    fun replaceCustomThemes(context: Context, themes: Map<String, JSONObject>) {
        val dir = customDir(context)
        dir.listFiles { f -> f.isFile && f.extension == "json" }?.forEach { it.delete() }
        for ((id, json) in themes) {
            // Defense-in-depth against path traversal on untrusted backup files
            if (!id.matches(Regex("^[a-zA-Z0-9_-]{1,64}$"))) continue
            customFile(context, id).writeText(json.toString(2))
        }
        cache.clear()
        customStamps.clear()
    }

    private fun loadTheme(context: Context, id: String): ThemeConfig {
        cache[id]?.let { return it }
        val custom = customFile(context, id)
        val cfg = if (custom.exists()) {
            ThemeConfig.fromSeedJson(JSONObject(custom.readText()))
        } else {
            val text = context.assets.open("themes/$id.json").bufferedReader().readText()
            ThemeConfig.fromJson(JSONObject(text))
        }
        return cfg.also { cache[id] = it }
    }

    private fun prefs(context: Context) =
        context.getSharedPreferences("webos", Context.MODE_PRIVATE)

    /** Walk the view tree applying colors to any view that carries a theme tag. */
    fun applyToRoot(root: View, theme: ThemeConfig) = walkViews(root, theme)

    private fun walkViews(view: View, theme: ThemeConfig) {
        applyTag(view, theme)
        if (view is ViewGroup) repeat(view.childCount) { walkViews(view.getChildAt(it), theme) }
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
