package com.nic.lgpower

import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * Per-PC categorized shortcuts & system actions (Keyboard shortcuts, Media controls,
 * Windows/Linux Display presets, and Power / Wake-on-LAN actions) with per-category
 * show/hide visibility and collapsible bar state.
 */
object PcShortcutStore {

    enum class Category(val key: String, val label: String) {
        CUSTOM("custom", "Shortcuts"),
        MEDIA("media", "Media"),
        DISPLAY("display", "Display"),
        POWER("power", "Power");

        companion object {
            fun fromKey(key: String?): Category =
                entries.firstOrNull { it.key == key } ?: CUSTOM
        }
    }

    /** Non-keystroke PC actions (display switching, lock, sleep, reboot, shutdown, Wake-on-LAN). */
    enum class SystemAction(
        val spec: String,
        val label: String,
        val category: Category,
        val wireId: Int?,
        val confirmMessage: String?,
        val btFallbackSpec: String?,
    ) {
        DISPLAY_INTERNAL("action:display_internal", "PC Only", Category.DISPLAY, WifiPcProto.SYS_DISPLAY_INTERNAL, null, "Win+P"),
        DISPLAY_CLONE("action:display_clone", "Duplicate", Category.DISPLAY, WifiPcProto.SYS_DISPLAY_CLONE, null, "Win+P"),
        DISPLAY_EXTEND("action:display_extend", "Extend", Category.DISPLAY, WifiPcProto.SYS_DISPLAY_EXTEND, null, "Win+P"),
        DISPLAY_EXTERNAL("action:display_external", "2nd Screen", Category.DISPLAY, WifiPcProto.SYS_DISPLAY_EXTERNAL, null, "Win+P"),
        WAKE_ON_LAN("action:wol", "Wake on LAN", Category.POWER, null, null, null),
        LOCK("action:lock", "Lock", Category.POWER, WifiPcProto.SYS_LOCK, null, "Win+L"),
        SLEEP("action:sleep", "Sleep", Category.POWER, WifiPcProto.SYS_SLEEP, "Put this PC to sleep?", null),
        MONITOR_OFF("action:monitor_off", "Screen Off", Category.POWER, WifiPcProto.SYS_MONITOR_OFF, null, null),
        REBOOT("action:reboot", "Reboot", Category.POWER, WifiPcProto.SYS_REBOOT, "Reboot this PC now?", null),
        SHUTDOWN("action:shutdown", "Power Off", Category.POWER, WifiPcProto.SYS_SHUTDOWN, "Shut down this PC now?", null);

        companion object {
            fun fromSpec(spec: String): SystemAction? =
                entries.firstOrNull { it.spec.equals(spec.trim(), ignoreCase = true) }
        }
    }

    enum class ButtonSize(
        val key: String,
        val label: String,
        val textSp: Float,
        val padHDp: Int,
        val padVDp: Int,
        val gapDp: Int,
    ) {
        SMALL("small", "Small", 11f, 10, 5, 6),
        MEDIUM("medium", "Medium", 13.5f, 13, 8, 7),
        LARGE("large", "Large", 15.5f, 16, 11, 8);

        companion object {
            fun fromKey(key: String?): ButtonSize =
                entries.firstOrNull { it.key == key } ?: MEDIUM
        }
    }

    private const val PREF_BUTTON_SIZE = "pc_shortcut_button_size"

    fun getButtonSize(prefs: SharedPreferences): ButtonSize =
        ButtonSize.fromKey(prefs.getString(PREF_BUTTON_SIZE, ButtonSize.MEDIUM.key))

    fun setButtonSize(prefs: SharedPreferences, size: ButtonSize) {
        prefs.edit().putString(PREF_BUTTON_SIZE, size.key).apply()
    }

    fun cycleButtonSize(prefs: SharedPreferences): ButtonSize {
        val all = ButtonSize.entries
        val next = all[(all.indexOf(getButtonSize(prefs)) + 1) % all.size]
        setButtonSize(prefs, next)
        return next
    }

    data class Shortcut(
        val id: String,
        val label: String,
        val spec: String,
        val category: Category = defaultCategoryFor(spec),
    )

    data class PresetItem(
        val label: String,
        val spec: String,
        val category: Category,
    )

    val PRESETS: List<PresetItem> = listOf(
        // Media controls
        PresetItem("⏮ Prev", "Prev", Category.MEDIA),
        PresetItem("⏯ Play/Pause", "Play/Pause", Category.MEDIA),
        PresetItem("⏭ Next", "Next", Category.MEDIA),
        PresetItem("⏹ Stop", "Stop", Category.MEDIA),
        PresetItem("🔇 Mute", "Mute", Category.MEDIA),
        PresetItem("Vol+", "Vol+", Category.MEDIA),
        PresetItem("Vol-", "Vol-", Category.MEDIA),
        // Windows / Linux display presets
        PresetItem("PC Only", SystemAction.DISPLAY_INTERNAL.spec, Category.DISPLAY),
        PresetItem("Duplicate", SystemAction.DISPLAY_CLONE.spec, Category.DISPLAY),
        PresetItem("Extend", SystemAction.DISPLAY_EXTEND.spec, Category.DISPLAY),
        PresetItem("2nd Screen", SystemAction.DISPLAY_EXTERNAL.spec, Category.DISPLAY),
        // Power & System actions
        PresetItem("Wake on LAN", SystemAction.WAKE_ON_LAN.spec, Category.POWER),
        PresetItem("Lock", SystemAction.LOCK.spec, Category.POWER),
        PresetItem("Sleep", SystemAction.SLEEP.spec, Category.POWER),
        PresetItem("Screen Off", SystemAction.MONITOR_OFF.spec, Category.POWER),
        PresetItem("Reboot", SystemAction.REBOOT.spec, Category.POWER),
        PresetItem("Power Off", SystemAction.SHUTDOWN.spec, Category.POWER),
        // Common keyboard shortcuts
        PresetItem("Alt+Tab", "Alt+Tab", Category.CUSTOM),
        PresetItem("Alt+F4", "Alt+F4", Category.CUSTOM),
        PresetItem("Win+D", "Win+D", Category.CUSTOM),
        PresetItem("Win+Shift+←", "Win+Shift+Left", Category.CUSTOM),
        PresetItem("Win+Shift+→", "Win+Shift+Right", Category.CUSTOM),
        PresetItem("Ctrl+C", "Ctrl+C", Category.CUSTOM),
        PresetItem("Ctrl+V", "Ctrl+V", Category.CUSTOM),
        PresetItem("Ctrl+Z", "Ctrl+Z", Category.CUSTOM),
        PresetItem("Ctrl+W", "Ctrl+W", Category.CUSTOM),
        PresetItem("Task Mgr", "Ctrl+Shift+Esc", Category.CUSTOM),
    )

    private val DEFAULT_CUSTOM = listOf(
        PresetItem("Alt+Tab", "Alt+Tab", Category.CUSTOM),
        PresetItem("Alt+F4", "Alt+F4", Category.CUSTOM),
        PresetItem("Win+D", "Win+D", Category.CUSTOM),
        PresetItem("Ctrl+C", "Ctrl+C", Category.CUSTOM),
        PresetItem("Ctrl+V", "Ctrl+V", Category.CUSTOM),
    )

    private val DEFAULT_BUILTINS = listOf(
        PresetItem("⏮ Prev", "Prev", Category.MEDIA),
        PresetItem("⏯ Play", "Play/Pause", Category.MEDIA),
        PresetItem("⏭ Next", "Next", Category.MEDIA),
        PresetItem("🔇 Mute", "Mute", Category.MEDIA),
        PresetItem("PC Only", SystemAction.DISPLAY_INTERNAL.spec, Category.DISPLAY),
        PresetItem("Duplicate", SystemAction.DISPLAY_CLONE.spec, Category.DISPLAY),
        PresetItem("Extend", SystemAction.DISPLAY_EXTEND.spec, Category.DISPLAY),
        PresetItem("2nd Screen", SystemAction.DISPLAY_EXTERNAL.spec, Category.DISPLAY),
        PresetItem("Wake on LAN", SystemAction.WAKE_ON_LAN.spec, Category.POWER),
        PresetItem("Lock", SystemAction.LOCK.spec, Category.POWER),
        PresetItem("Sleep", SystemAction.SLEEP.spec, Category.POWER),
        PresetItem("Screen Off", SystemAction.MONITOR_OFF.spec, Category.POWER),
        PresetItem("Reboot", SystemAction.REBOOT.spec, Category.POWER),
        PresetItem("Power Off", SystemAction.SHUTDOWN.spec, Category.POWER),
    )

    fun isValidSpec(spec: String): Boolean =
        SystemAction.fromSpec(spec) != null || HidProtocol.parseShortcut(spec) != null

    fun defaultLabelFor(spec: String): String =
        SystemAction.fromSpec(spec)?.label ?: HidProtocol.compactLabel(spec)

    fun defaultCategoryFor(spec: String): Category {
        SystemAction.fromSpec(spec)?.let { return it.category }
        val parsed = HidProtocol.parseShortcut(spec)
        if (parsed is HidProtocol.ParsedShortcut.ConsumerKey) return Category.MEDIA
        return Category.CUSTOM
    }

    fun displaySubtitleFor(spec: String): String {
        val sys = SystemAction.fromSpec(spec) ?: return spec
        return when (sys) {
            SystemAction.DISPLAY_INTERNAL -> "Display · PC Screen Only"
            SystemAction.DISPLAY_CLONE -> "Display · Duplicate"
            SystemAction.DISPLAY_EXTEND -> "Display · Extend"
            SystemAction.DISPLAY_EXTERNAL -> "Display · Second Screen Only"
            SystemAction.WAKE_ON_LAN -> "Wake-on-LAN (Magic Packet)"
            SystemAction.LOCK -> "System · Lock Screen"
            SystemAction.SLEEP -> "System · Sleep"
            SystemAction.MONITOR_OFF -> "System · Turn Off Display"
            SystemAction.REBOOT -> "System · Reboot PC"
            SystemAction.SHUTDOWN -> "System · Shut Down PC"
        }
    }

    private fun devSuffix(prefs: SharedPreferences): String =
        TvStore.activeId(prefs)?.let { "_$it" } ?: ""

    private fun key(prefs: SharedPreferences): String = "pc_shortcuts${devSuffix(prefs)}"
    private fun seededBuiltinsKey(prefs: SharedPreferences): String = "pc_cats_seeded_v1${devSuffix(prefs)}"
    private fun hiddenCatsKey(prefs: SharedPreferences): String = "pc_hidden_cats${devSuffix(prefs)}"
    private fun catOrderKey(prefs: SharedPreferences): String = "pc_cat_order${devSuffix(prefs)}"
    private fun activeCatKey(prefs: SharedPreferences): String = "pc_active_cat${devSuffix(prefs)}"
    private fun collapsedKey(prefs: SharedPreferences): String = "pc_shortcuts_collapsed${devSuffix(prefs)}"

    /** Parses a comma-separated category order string and appends any missing categories in default order. */
    fun parseCategoryOrder(raw: String?): List<Category> {
        val parsed = if (raw.isNullOrBlank()) {
            emptyList()
        } else {
            raw.split(',').mapNotNull { token ->
                Category.entries.firstOrNull { it.key == token.trim() }
            }.distinct()
        }
        return parsed + Category.entries.filter { it !in parsed }
    }

    fun getCategoryOrder(prefs: SharedPreferences): List<Category> =
        parseCategoryOrder(prefs.getString(catOrderKey(prefs), ""))

    fun setCategoryOrder(prefs: SharedPreferences, order: List<Category>) {
        val normalized = (order.distinct() + Category.entries.filter { it !in order })
        prefs.edit().putString(catOrderKey(prefs), normalized.joinToString(",") { it.key }).apply()
    }

    fun getHiddenCategories(prefs: SharedPreferences): Set<Category> {
        val raw = prefs.getString(hiddenCatsKey(prefs), "") ?: ""
        if (raw.isBlank()) return emptySet()
        return raw.split(',').mapNotNull { token ->
            Category.entries.firstOrNull { it.key == token.trim() }
        }.toSet()
    }

    fun isCategoryVisible(prefs: SharedPreferences, category: Category): Boolean =
        category !in getHiddenCategories(prefs)

    fun setCategoryVisible(prefs: SharedPreferences, category: Category, visible: Boolean) {
        val next = getHiddenCategories(prefs).toMutableSet()
        if (visible) next.remove(category) else next.add(category)
        prefs.edit().putString(hiddenCatsKey(prefs), next.joinToString(",") { it.key }).apply()
    }

    fun visibleCategories(prefs: SharedPreferences): List<Category> {
        val hidden = getHiddenCategories(prefs)
        return getCategoryOrder(prefs).filter { it !in hidden }
    }

    fun getActiveCategory(prefs: SharedPreferences): Category {
        val visible = visibleCategories(prefs)
        val saved = Category.fromKey(prefs.getString(activeCatKey(prefs), Category.CUSTOM.key))
        return if (saved in visible) saved else (visible.firstOrNull() ?: Category.CUSTOM)
    }

    fun setActiveCategory(prefs: SharedPreferences, category: Category) {
        prefs.edit().putString(activeCatKey(prefs), category.key).apply()
    }

    fun isCollapsed(prefs: SharedPreferences): Boolean =
        prefs.getBoolean(collapsedKey(prefs), false)

    fun setCollapsed(prefs: SharedPreferences, collapsed: Boolean) {
        prefs.edit().putBoolean(collapsedKey(prefs), collapsed).apply()
    }

    fun list(prefs: SharedPreferences): List<Shortcut> {
        val k = key(prefs)
        if (!prefs.contains(k)) {
            val seeded = (DEFAULT_CUSTOM + DEFAULT_BUILTINS).map { p ->
                Shortcut(UUID.randomUUID().toString(), p.label, p.spec, p.category)
            }
            save(prefs, seeded)
            prefs.edit().putBoolean(seededBuiltinsKey(prefs), true).apply()
            return seeded
        }
        val items = runCatching {
            val arr = JSONArray(prefs.getString(k, "[]"))
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.getJSONObject(i)
                val spec = o.optString("spec").trim()
                if (spec.isEmpty()) null
                else {
                    val catStr = o.optString("cat", "")
                    val cat = if (catStr.isNotBlank()) Category.fromKey(catStr) else defaultCategoryFor(spec)
                    Shortcut(
                        id = o.optString("id").ifBlank { UUID.randomUUID().toString() },
                        label = o.optString("label").ifBlank { defaultLabelFor(spec) },
                        spec = spec,
                        category = cat,
                    )
                }
            }
        }.getOrDefault(emptyList())

        // One-time non-destructive upgrade for existing PCs: append Media/Display/Power defaults
        if (!prefs.getBoolean(seededBuiltinsKey(prefs), false)) {
            val existingSpecs = items.map { it.spec.lowercase() }.toSet()
            val additions = DEFAULT_BUILTINS
                .filter { it.spec.lowercase() !in existingSpecs }
                .map { Shortcut(UUID.randomUUID().toString(), it.label, it.spec, it.category) }
            val merged = items + additions
            save(prefs, merged)
            prefs.edit().putBoolean(seededBuiltinsKey(prefs), true).apply()
            return merged
        }
        return items
    }

    fun listForCategory(prefs: SharedPreferences, category: Category): List<Shortcut> =
        list(prefs).filter { it.category == category }

    /**
     * Pure helper returning a new full shortcut list with items in [category] arranged in
     * [orderedCategoryItems] order while preserving all other categories unchanged.
     */
    fun applyCategoryShortcutOrder(
        all: List<Shortcut>,
        category: Category,
        orderedCategoryItems: List<Shortcut>,
    ): List<Shortcut> {
        val others = all.filter { it.category != category }
        val normalized = orderedCategoryItems.map { it.copy(category = category) }
        return others + normalized
    }

    fun reorderCategoryShortcuts(
        prefs: SharedPreferences,
        category: Category,
        orderedCategoryItems: List<Shortcut>,
    ) {
        save(prefs, applyCategoryShortcutOrder(list(prefs), category, orderedCategoryItems))
    }

    fun save(prefs: SharedPreferences, items: List<Shortcut>) {
        val arr = JSONArray()
        items.forEach {
            arr.put(
                JSONObject()
                    .put("id", it.id)
                    .put("label", it.label)
                    .put("spec", it.spec)
                    .put("cat", it.category.key)
            )
        }
        prefs.edit().putString(key(prefs), arr.toString()).apply()
    }

    fun add(
        prefs: SharedPreferences,
        label: String,
        spec: String,
        category: Category = defaultCategoryFor(spec),
    ): Shortcut? {
        val cleanSpec = spec.trim()
        if (!isValidSpec(cleanSpec)) return null
        val item = Shortcut(
            id = UUID.randomUUID().toString(),
            label = label.trim().ifBlank { defaultLabelFor(cleanSpec) },
            spec = cleanSpec,
            category = category,
        )
        save(prefs, list(prefs) + item)
        return item
    }

    fun remove(prefs: SharedPreferences, id: String) {
        save(prefs, list(prefs).filter { it.id != id })
    }

    fun removeForDevice(prefs: SharedPreferences, deviceId: String) {
        prefs.edit()
            .remove("pc_shortcuts_$deviceId")
            .remove("pc_cats_seeded_v1_$deviceId")
            .remove("pc_hidden_cats_$deviceId")
            .remove("pc_cat_order_$deviceId")
            .remove("pc_active_cat_$deviceId")
            .remove("pc_shortcuts_collapsed_$deviceId")
            .apply()
    }
}
