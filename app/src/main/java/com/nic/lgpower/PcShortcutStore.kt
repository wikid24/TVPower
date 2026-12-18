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
        CUSTOM("custom", "Top Bar"),
        MEDIA("media", "Media"),
        MISC("misc", "Miscellaneous"),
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
        ButtonSize.fromKey(prefs.getString(TvStore.devKey(prefs, PREF_BUTTON_SIZE), ButtonSize.MEDIUM.key))

    fun setButtonSize(prefs: SharedPreferences, size: ButtonSize) {
        prefs.edit().putString(TvStore.devKey(prefs, PREF_BUTTON_SIZE), size.key).apply()
    }

    fun cycleButtonSize(prefs: SharedPreferences): ButtonSize {
        val all = ButtonSize.entries
        val next = all[(all.indexOf(getButtonSize(prefs)) + 1) % all.size]
        setButtonSize(prefs, next)
        return next
    }

    /** Represents either one of the 4 built-in [Category] entries or a user-created custom category. */
    data class CategoryInfo(
        val key: String,
        val label: String,
        val isBuiltIn: Boolean,
    )

    data class Shortcut(
        val id: String,
        val label: String,
        val spec: String,
        val categoryKey: String = defaultCategoryFor(spec).key,
    ) {
        constructor(
            id: String,
            label: String,
            spec: String,
            category: Category,
        ) : this(id, label, spec, category.key)

        val category: Category get() = Category.fromKey(categoryKey)
    }

    data class PresetItem(
        val label: String,
        val spec: String,
        val category: Category,
    )

    val PRESETS: List<PresetItem> = listOf(
        // Media controls (monochrome vector icons applied automatically)
        PresetItem("Prev", "Prev", Category.MEDIA),
        PresetItem("Play/Pause", "Play/Pause", Category.MEDIA),
        PresetItem("Next", "Next", Category.MEDIA),
        PresetItem("Stop", "Stop", Category.MEDIA),
        PresetItem("Mute", "Mute", Category.MEDIA),
        PresetItem("Vol+", "Vol+", Category.MEDIA),
        PresetItem("Vol-", "Vol-", Category.MEDIA),
        // Miscellaneous window / system shortcuts
        PresetItem("Alt+Tab", "Alt+Tab", Category.MISC),
        PresetItem("Alt+F4", "Alt+F4", Category.MISC),
        PresetItem("Task Mgr", "Ctrl+Shift+Esc", Category.MISC),
        PresetItem("Win+D", "Win+D", Category.MISC),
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
        PresetItem("Win+Shift+←", "Win+Shift+Left", Category.CUSTOM),
        PresetItem("Win+Shift+→", "Win+Shift+Right", Category.CUSTOM),
        PresetItem("Ctrl+C", "Ctrl+C", Category.CUSTOM),
        PresetItem("Ctrl+V", "Ctrl+V", Category.CUSTOM),
        PresetItem("Ctrl+Z", "Ctrl+Z", Category.CUSTOM),
        PresetItem("Ctrl+Y", "Ctrl+Y", Category.CUSTOM),
        PresetItem("Ctrl+Shift+Z", "Ctrl+Shift+Z", Category.CUSTOM),
    )

    private val DEFAULT_CUSTOM = listOf(
        PresetItem("Ctrl+C", "Ctrl+C", Category.CUSTOM),
        PresetItem("Ctrl+V", "Ctrl+V", Category.CUSTOM),
    )

    private val DEFAULT_MISC = listOf(
        PresetItem("Alt+Tab", "Alt+Tab", Category.MISC),
        PresetItem("Alt+F4", "Alt+F4", Category.MISC),
        PresetItem("Task Mgr", "Ctrl+Shift+Esc", Category.MISC),
        PresetItem("Win+D", "Win+D", Category.MISC),
    )

    private val DEFAULT_BUILTINS = listOf(
        PresetItem("Prev", "Prev", Category.MEDIA),
        PresetItem("Play", "Play/Pause", Category.MEDIA),
        PresetItem("Next", "Next", Category.MEDIA),
        PresetItem("Mute", "Mute", Category.MEDIA),
    ) + DEFAULT_MISC + listOf(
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
    private fun seededMiscKey(prefs: SharedPreferences): String = "pc_misc_seeded_v2${devSuffix(prefs)}"
    private fun hiddenCatsKey(prefs: SharedPreferences): String = "pc_hidden_cats${devSuffix(prefs)}"
    private fun catOrderKey(prefs: SharedPreferences): String = "pc_cat_order${devSuffix(prefs)}"
    private fun customCatsKey(prefs: SharedPreferences): String = "pc_custom_cats${devSuffix(prefs)}"
    private fun activeCatKey(prefs: SharedPreferences): String = "pc_active_cat${devSuffix(prefs)}"
    private fun collapsedKey(prefs: SharedPreferences): String = "pc_shortcuts_collapsed${devSuffix(prefs)}"

    fun builtInCategories(): List<CategoryInfo> =
        Category.entries.map { CategoryInfo(it.key, it.label, isBuiltIn = true) }

    fun getCustomCategories(prefs: SharedPreferences): List<CategoryInfo> {
        val raw = prefs.getString(customCatsKey(prefs), "[]") ?: "[]"
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.getJSONObject(i)
                val k = o.optString("key").trim()
                val label = o.optString("label").trim()
                if (k.isEmpty() || label.isEmpty() || Category.entries.any { it.key == k }) null
                else CategoryInfo(k, label, isBuiltIn = false)
            }
        }.getOrDefault(emptyList())
    }

    private fun saveCustomCategories(prefs: SharedPreferences, custom: List<CategoryInfo>) {
        val arr = JSONArray()
        custom.filter { !it.isBuiltIn }.forEach {
            arr.put(JSONObject().put("key", it.key).put("label", it.label))
        }
        prefs.edit().putString(customCatsKey(prefs), arr.toString()).apply()
    }

    fun addCustomCategory(prefs: SharedPreferences, label: String): CategoryInfo? {
        val clean = label.trim()
        if (clean.isEmpty()) return null
        val existing = getCustomCategories(prefs)
        val info = CategoryInfo(
            key = "user_${UUID.randomUUID().toString().replace("-", "").take(10)}",
            label = clean,
            isBuiltIn = false,
        )
        saveCustomCategories(prefs, existing + info)
        val order = allCategories(prefs).map { it.key }
        setCategoryOrderKeys(prefs, order)
        return info
    }

    fun renameCustomCategory(prefs: SharedPreferences, key: String, newLabel: String): Boolean {
        val clean = newLabel.trim()
        if (clean.isEmpty() || Category.entries.any { it.key == key }) return false
        val current = getCustomCategories(prefs)
        if (current.none { it.key == key }) return false
        saveCustomCategories(prefs, current.map { if (it.key == key) it.copy(label = clean) else it })
        return true
    }

    fun removeCustomCategory(prefs: SharedPreferences, key: String): Boolean {
        if (Category.entries.any { it.key == key }) return false
        val current = getCustomCategories(prefs)
        if (current.none { it.key == key }) return false
        saveCustomCategories(prefs, current.filter { it.key != key })
        save(prefs, list(prefs).filter { it.categoryKey != key })
        val hidden = getHiddenCategoryKeys(prefs).toMutableSet().apply { remove(key) }
        prefs.edit().putString(hiddenCatsKey(prefs), hidden.joinToString(",")).apply()
        val order = allCategories(prefs).map { it.key }.filter { it != key }
        setCategoryOrderKeys(prefs, order)
        return true
    }

    /** Parses a comma-separated category order string and appends any missing built-in categories. */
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

    /** Pure helper ordering [available] categories according to comma-separated [raw] keys. */
    fun parseCategoryOrderKeys(raw: String?, available: List<CategoryInfo>): List<CategoryInfo> {
        val byKey = available.associateBy { it.key }
        val ordered = if (raw.isNullOrBlank()) {
            emptyList()
        } else {
            raw.split(',').mapNotNull { byKey[it.trim()] }.distinctBy { it.key }
        }
        val seen = ordered.map { it.key }.toSet()
        return ordered + available.filter { it.key !in seen }
    }

    fun allCategories(prefs: SharedPreferences): List<CategoryInfo> {
        val combined = builtInCategories() + getCustomCategories(prefs)
        return parseCategoryOrderKeys(prefs.getString(catOrderKey(prefs), ""), combined)
    }

    fun getCategoryOrder(prefs: SharedPreferences): List<Category> =
        parseCategoryOrder(prefs.getString(catOrderKey(prefs), ""))

    fun setCategoryOrderKeys(prefs: SharedPreferences, orderedKeys: List<String>) {
        val valid = (builtInCategories() + getCustomCategories(prefs)).map { it.key }.toSet()
        val dedup = orderedKeys.filter { it in valid }.distinct()
        val missing = (builtInCategories() + getCustomCategories(prefs))
            .map { it.key }
            .filter { it !in dedup }
        prefs.edit().putString(catOrderKey(prefs), (dedup + missing).joinToString(",")).apply()
    }

    fun setCategoryOrder(prefs: SharedPreferences, order: List<Category>) {
        setCategoryOrderKeys(prefs, order.map { it.key })
    }

    fun getHiddenCategoryKeys(prefs: SharedPreferences): Set<String> {
        val raw = prefs.getString(hiddenCatsKey(prefs), "") ?: ""
        if (raw.isBlank()) return emptySet()
        return raw.split(',').map { it.trim() }.filter { it.isNotEmpty() }.toSet()
    }

    fun isCategoryVisible(prefs: SharedPreferences, categoryKey: String): Boolean =
        categoryKey !in getHiddenCategoryKeys(prefs)

    fun isCategoryVisible(prefs: SharedPreferences, category: Category): Boolean =
        isCategoryVisible(prefs, category.key)

    fun setCategoryVisible(prefs: SharedPreferences, categoryKey: String, visible: Boolean) {
        val next = getHiddenCategoryKeys(prefs).toMutableSet()
        if (visible) next.remove(categoryKey) else next.add(categoryKey)
        prefs.edit().putString(hiddenCatsKey(prefs), next.joinToString(",")).apply()
    }

    /** All secondary categories shown inside the More ▾ menu, in the user's preferred order. */
    fun moreCategories(prefs: SharedPreferences): List<CategoryInfo> =
        allCategories(prefs).filter { it.key != Category.CUSTOM.key }

    /** Visible secondary categories shown inside the More ▾ menu, in the user's preferred order. */
    fun visibleMoreCategories(prefs: SharedPreferences): List<CategoryInfo> {
        val hidden = getHiddenCategoryKeys(prefs)
        return moreCategories(prefs).filter { it.key !in hidden }
    }

    fun setCategoryVisible(prefs: SharedPreferences, category: Category, visible: Boolean) {
        setCategoryVisible(prefs, category.key, visible)
    }

    fun visibleCategoryInfos(prefs: SharedPreferences): List<CategoryInfo> {
        val hidden = getHiddenCategoryKeys(prefs)
        return allCategories(prefs).filter { it.key !in hidden }
    }

    fun visibleCategories(prefs: SharedPreferences): List<Category> {
        val hidden = getHiddenCategoryKeys(prefs)
        return getCategoryOrder(prefs).filter { it.key !in hidden }
    }

    fun getActiveCategoryKey(prefs: SharedPreferences): String {
        val visible = visibleCategoryInfos(prefs)
        val saved = prefs.getString(activeCatKey(prefs), Category.CUSTOM.key) ?: Category.CUSTOM.key
        return if (visible.any { it.key == saved }) saved else (visible.firstOrNull()?.key ?: Category.CUSTOM.key)
    }

    fun setActiveCategoryKey(prefs: SharedPreferences, categoryKey: String) {
        prefs.edit().putString(activeCatKey(prefs), categoryKey).apply()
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
                Shortcut(UUID.randomUUID().toString(), p.label, p.spec, p.category.key)
            }
            save(prefs, seeded)
            prefs.edit()
                .putBoolean(seededBuiltinsKey(prefs), true)
                .putBoolean(seededMiscKey(prefs), true)
                .apply()
            return seeded
        }
        val knownCustomKeys = getCustomCategories(prefs).map { it.key }.toSet()
        val builtInKeys = Category.entries.map { it.key }.toSet()
        var items = runCatching {
            val arr = JSONArray(prefs.getString(k, "[]"))
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.getJSONObject(i)
                val spec = o.optString("spec").trim()
                if (spec.isEmpty()) null
                else {
                    val rawCat = o.optString("cat", "").trim()
                    val resolvedKey = when {
                        rawCat in builtInKeys || rawCat in knownCustomKeys -> rawCat
                        else -> defaultCategoryFor(spec).key
                    }
                    val rawLabel = o.optString("label").ifBlank { defaultLabelFor(spec) }
                    val cleanLabel = stripLegacyMediaEmoji(spec, rawLabel)
                    Shortcut(
                        id = o.optString("id").ifBlank { UUID.randomUUID().toString() },
                        label = cleanLabel,
                        spec = spec,
                        categoryKey = resolvedKey,
                    )
                }
            }
        }.getOrDefault(emptyList())

        var dirty = false
        // One-time non-destructive upgrade for existing PCs: append Media/Misc/Display/Power defaults
        if (!prefs.getBoolean(seededBuiltinsKey(prefs), false)) {
            val existingSpecs = items.map { it.spec.lowercase() }.toSet()
            val additions = DEFAULT_BUILTINS
                .filter { it.spec.lowercase() !in existingSpecs }
                .map { Shortcut(UUID.randomUUID().toString(), it.label, it.spec, it.category.key) }
            items = items + additions
            prefs.edit().putBoolean(seededBuiltinsKey(prefs), true).apply()
            dirty = true
        }
        // One-time upgrade for existing PCs: seed Miscellaneous category below Media and move
        // default window/system shortcuts (Alt+Tab, Alt+F4, Task Mgr, Win+D) out of Top Bar into Misc.
        if (!prefs.getBoolean(seededMiscKey(prefs), false)) {
            val miscSpecs = DEFAULT_MISC.map { it.spec.lowercase() }.toSet()
            items = items.map { s ->
                if (s.categoryKey == Category.CUSTOM.key && s.spec.lowercase() in miscSpecs) {
                    s.copy(categoryKey = Category.MISC.key)
                } else {
                    s
                }
            }
            val presentSpecs = items.map { it.spec.lowercase() }.toSet()
            val missingMisc = DEFAULT_MISC
                .filter { it.spec.lowercase() !in presentSpecs }
                .map { Shortcut(UUID.randomUUID().toString(), it.label, it.spec, Category.MISC.key) }
            items = items + missingMisc
            // Place "misc" right below "media" if the user already has a saved category order without it
            val savedOrder = prefs.getString(catOrderKey(prefs), "") ?: ""
            if (savedOrder.isNotBlank()) {
                val keys = savedOrder.split(',').map { it.trim() }.filter { it.isNotEmpty() }.toMutableList()
                if (Category.MISC.key !in keys) {
                    val mediaIdx = keys.indexOf(Category.MEDIA.key)
                    if (mediaIdx >= 0) keys.add(mediaIdx + 1, Category.MISC.key)
                    else keys.add(Category.MISC.key)
                    prefs.edit().putString(catOrderKey(prefs), keys.joinToString(",")).apply()
                }
            }
            prefs.edit().putBoolean(seededMiscKey(prefs), true).apply()
            dirty = true
        }
        if (dirty) save(prefs, items)
        return items
    }

    /** Strips legacy emoji glyphs from media shortcut labels now that monochrome vector icons are used. */
    fun stripLegacyMediaEmoji(spec: String, label: String): String {
        if (HidProtocol.parseShortcut(spec) !is HidProtocol.ParsedShortcut.ConsumerKey) return label
        val cleaned = label
            .replace("⏮", "")
            .replace("⏯", "")
            .replace("⏭", "")
            .replace("⏹", "")
            .replace("🔇", "")
            .replace("\uFE0F", "")
            .trim()
        return cleaned.ifBlank { defaultLabelFor(spec) }
    }

    fun listForCategoryKey(prefs: SharedPreferences, categoryKey: String): List<Shortcut> =
        list(prefs).filter { it.categoryKey == categoryKey }

    fun listForCategory(prefs: SharedPreferences, category: Category): List<Shortcut> =
        listForCategoryKey(prefs, category.key)

    /**
     * Pure helper returning a new full shortcut list with items in [category] arranged in
     * [orderedCategoryItems] order while preserving all other categories unchanged.
     */
    fun applyCategoryShortcutOrder(
        all: List<Shortcut>,
        category: Category,
        orderedCategoryItems: List<Shortcut>,
    ): List<Shortcut> {
        val others = all.filter { it.categoryKey != category.key }
        val normalized = orderedCategoryItems.map { it.copy(categoryKey = category.key) }
        return others + normalized
    }

    /**
     * Pure helper used by [resetDefaultCategories]: replaces all shortcuts belonging to the 4
     * built-in categories with fresh defaults while keeping shortcuts inside custom categories.
     */
    fun buildResetDefaultShortcuts(
        existing: List<Shortcut>,
        customCategoryKeys: Set<String>,
    ): List<Shortcut> {
        val customShortcuts = existing.filter { it.categoryKey in customCategoryKeys }
        val freshBuiltins = (DEFAULT_CUSTOM + DEFAULT_BUILTINS).map { p ->
            Shortcut(UUID.randomUUID().toString(), p.label, p.spec, p.category.key)
        }
        return freshBuiltins + customShortcuts
    }

    /**
     * Restores the 4 built-in categories (Shortcuts, Media, Display, Power) to their default
     * shortcuts, visibility, and default order while preserving user-created custom
     * categories and their shortcuts.
     */
    fun resetDefaultCategories(prefs: SharedPreferences) {
        val customCats = getCustomCategories(prefs)
        val customKeys = customCats.map { it.key }.toSet()
        val rebuilt = buildResetDefaultShortcuts(list(prefs), customKeys)
        save(prefs, rebuilt)
        // Unhide all built-in categories while preserving hidden state of custom categories
        val builtInKeys = Category.entries.map { it.key }.toSet()
        val remainingHidden = getHiddenCategoryKeys(prefs).filter { it !in builtInKeys }
        prefs.edit()
            .putString(hiddenCatsKey(prefs), remainingHidden.joinToString(","))
            .putBoolean(seededBuiltinsKey(prefs), true)
            .putBoolean(seededMiscKey(prefs), true)
            .apply()
        // Put built-ins back in default order, followed by any custom categories
        val defaultOrder = Category.entries.map { it.key } + customCats.map { it.key }
        setCategoryOrderKeys(prefs, defaultOrder)
    }

    fun save(prefs: SharedPreferences, items: List<Shortcut>) {
        val arr = JSONArray()
        items.forEach {
            arr.put(
                JSONObject()
                    .put("id", it.id)
                    .put("label", it.label)
                    .put("spec", it.spec)
                    .put("cat", it.categoryKey)
            )
        }
        prefs.edit().putString(key(prefs), arr.toString()).apply()
    }

    fun add(
        prefs: SharedPreferences,
        label: String,
        spec: String,
        categoryKey: String = defaultCategoryFor(spec).key,
    ): Shortcut? {
        val cleanSpec = spec.trim()
        if (!isValidSpec(cleanSpec)) return null
        val item = Shortcut(
            id = UUID.randomUUID().toString(),
            label = label.trim().ifBlank { defaultLabelFor(cleanSpec) },
            spec = cleanSpec,
            categoryKey = categoryKey,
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
            .remove("pc_misc_seeded_v2_$deviceId")
            .remove("pc_hidden_cats_$deviceId")
            .remove("pc_cat_order_$deviceId")
            .remove("pc_custom_cats_$deviceId")
            .remove("pc_active_cat_$deviceId")
            .remove("pc_shortcuts_collapsed_$deviceId")
            .remove("${PREF_BUTTON_SIZE}_$deviceId")
            .apply()
    }
}
