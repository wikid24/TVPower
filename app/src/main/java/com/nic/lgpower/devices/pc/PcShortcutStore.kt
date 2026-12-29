package com.nic.lgpower.devices.pc

import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import com.nic.lgpower.core.TvStore
import java.util.Locale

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

    /** First-class category key for pinned Windows Apps & Steam Games on Wi-Fi PCs. */
    const val PC_APPS_CATEGORY_KEY = "pc_apps"
    val PC_APPS_CATEGORY_INFO = CategoryInfo(PC_APPS_CATEGORY_KEY, "PC Apps & Games", isBuiltIn = true)

    /** Non-keystroke PC actions (display switching, lock, sleep, reboot, shutdown, Wake-on-LAN). */
    enum class SystemAction(
        val spec: String,
        val label: String,
        val category: Category,
        val wireId: Int?,
        val requiresConfirmation: Boolean,
        val btFallbackSpec: String?,
    ) {
        DISPLAY_INTERNAL("action:display_internal", "PC Only", Category.DISPLAY, WifiPcProto.SYS_DISPLAY_INTERNAL, false, "Win+P"),
        DISPLAY_CLONE("action:display_clone", "Duplicate", Category.DISPLAY, WifiPcProto.SYS_DISPLAY_CLONE, false, "Win+P"),
        DISPLAY_EXTEND("action:display_extend", "Extend", Category.DISPLAY, WifiPcProto.SYS_DISPLAY_EXTEND, false, "Win+P"),
        DISPLAY_EXTERNAL("action:display_external", "2nd Screen", Category.DISPLAY, WifiPcProto.SYS_DISPLAY_EXTERNAL, false, "Win+P"),
        WAKE_ON_LAN("action:wol", "Wake on LAN", Category.POWER, null, false, null),
        LOCK("action:lock", "Lock", Category.POWER, WifiPcProto.SYS_LOCK, false, "Win+L"),
        SLEEP("action:sleep", "Sleep", Category.POWER, WifiPcProto.SYS_SLEEP, true, null),
        MONITOR_OFF("action:monitor_off", "Screen Off", Category.POWER, WifiPcProto.SYS_MONITOR_OFF, false, null),
        REBOOT("action:reboot", "Reboot", Category.POWER, WifiPcProto.SYS_REBOOT, true, null),
        SHUTDOWN("action:shutdown", "Power Off", Category.POWER, WifiPcProto.SYS_SHUTDOWN, true, null),
        SHARE("action:share", "Share", Category.CUSTOM, null, false, null),
        SEND_FILES("action:send_files", "Send Files", Category.MISC, null, false, null);

        companion object {
            fun fromSpec(spec: String): SystemAction? =
                entries.firstOrNull { it.spec.equals(spec.trim(), ignoreCase = true) }
        }
    }

    enum class ButtonSize(
        val key: String,
        val textSp: Float,
        val padHDp: Int,
        val padVDp: Int,
        val gapDp: Int,
    ) {
        SMALL("small", 11f, 10, 5, 6),
        MEDIUM("medium", 13.5f, 13, 8, 7),
        LARGE("large", 15.5f, 16, 11, 8);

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

    private val DEFAULT_MEDIA_PRESETS: List<PresetItem> = listOf(
        PresetItem("Prev", "Prev", Category.MEDIA),
        PresetItem("Play/Pause", "Play/Pause", Category.MEDIA),
        PresetItem("Next", "Next", Category.MEDIA),
        PresetItem("Stop", "Stop", Category.MEDIA),
        PresetItem("Mute", "Mute", Category.MEDIA),
        PresetItem("Vol+", "Vol+", Category.MEDIA),
        PresetItem("Vol-", "Vol-", Category.MEDIA),
    )

    private val DEFAULT_POWER_PRESETS: List<PresetItem> = listOf(
        PresetItem("Wake on LAN", SystemAction.WAKE_ON_LAN.spec, Category.POWER),
        PresetItem("Lock", SystemAction.LOCK.spec, Category.POWER),
        PresetItem("Sleep", SystemAction.SLEEP.spec, Category.POWER),
        PresetItem("Screen Off", SystemAction.MONITOR_OFF.spec, Category.POWER),
        PresetItem("Reboot", SystemAction.REBOOT.spec, Category.POWER),
        PresetItem("Power Off", SystemAction.SHUTDOWN.spec, Category.POWER),
    )

    val PRESETS: List<PresetItem> = DEFAULT_MEDIA_PRESETS + listOf(
        // Miscellaneous window / system shortcuts (Windows / Linux)
        PresetItem("Alt+Tab", "Alt+Tab", Category.MISC),
        PresetItem("Alt+F4", "Alt+F4", Category.MISC),
        PresetItem("Task Mgr", "Ctrl+Shift+Esc", Category.MISC),
        PresetItem("Win+D", "Win+D", Category.MISC),
        PresetItem("Send Files", SystemAction.SEND_FILES.spec, Category.MISC),
        // Windows / Linux display presets
        PresetItem("PC Only", SystemAction.DISPLAY_INTERNAL.spec, Category.DISPLAY),
        PresetItem("Duplicate", SystemAction.DISPLAY_CLONE.spec, Category.DISPLAY),
        PresetItem("Extend", SystemAction.DISPLAY_EXTEND.spec, Category.DISPLAY),
        PresetItem("2nd Screen", SystemAction.DISPLAY_EXTERNAL.spec, Category.DISPLAY),
    ) + DEFAULT_POWER_PRESETS + listOf(
        // Common keyboard shortcuts
        PresetItem("Share", SystemAction.SHARE.spec, Category.CUSTOM),
        PresetItem("Win+Shift+←", "Win+Shift+Left", Category.CUSTOM),
        PresetItem("Win+Shift+→", "Win+Shift+Right", Category.CUSTOM),
        PresetItem("Ctrl+C", "Ctrl+C", Category.CUSTOM),
        PresetItem("Ctrl+V", "Ctrl+V", Category.CUSTOM),
        PresetItem("Ctrl+Z", "Ctrl+Z", Category.CUSTOM),
        PresetItem("Ctrl+Y", "Ctrl+Y", Category.CUSTOM),
        PresetItem("Ctrl+Shift+Z", "Ctrl+Shift+Z", Category.CUSTOM),
    )

    val MACOS_PRESETS: List<PresetItem> = DEFAULT_MEDIA_PRESETS + listOf(
        // macOS window / system shortcuts (no Display presets: macOS ignores SYS_DISPLAY_*)
        PresetItem("Cmd+Tab", "Cmd+Tab", Category.MISC),
        PresetItem("Cmd+Q", "Cmd+Q", Category.MISC),
        PresetItem("Spotlight", "Cmd+Space", Category.MISC),
        PresetItem("Mission Ctrl", "Ctrl+Up", Category.MISC),
        PresetItem("Force Quit", "Cmd+Opt+Esc", Category.MISC),
        PresetItem("Hide App", "Cmd+H", Category.MISC),
        PresetItem("Send Files", SystemAction.SEND_FILES.spec, Category.MISC),
    ) + DEFAULT_POWER_PRESETS + listOf(
        // Common macOS keyboard shortcuts
        PresetItem("Share", SystemAction.SHARE.spec, Category.CUSTOM),
        PresetItem("Cmd+C", "Cmd+C", Category.CUSTOM),
        PresetItem("Cmd+V", "Cmd+V", Category.CUSTOM),
        PresetItem("Cmd+Z", "Cmd+Z", Category.CUSTOM),
        PresetItem("Cmd+Shift+Z", "Cmd+Shift+Z", Category.CUSTOM),
        PresetItem("Cmd+W", "Cmd+W", Category.CUSTOM),
        PresetItem("Cmd+T", "Cmd+T", Category.CUSTOM),
        PresetItem("Cmd+M", "Cmd+M", Category.CUSTOM),
    )

    private val DEFAULT_CUSTOM = listOf(
        PresetItem("Ctrl+C", "Ctrl+C", Category.CUSTOM),
        PresetItem("Ctrl+V", "Ctrl+V", Category.CUSTOM),
        PresetItem("Share", SystemAction.SHARE.spec, Category.CUSTOM),
    )

    private val MACOS_DEFAULT_CUSTOM = listOf(
        PresetItem("Cmd+C", "Cmd+C", Category.CUSTOM),
        PresetItem("Cmd+V", "Cmd+V", Category.CUSTOM),
        PresetItem("Share", SystemAction.SHARE.spec, Category.CUSTOM),
    )

    private val DEFAULT_MISC = listOf(
        PresetItem("Alt+Tab", "Alt+Tab", Category.MISC),
        PresetItem("Alt+F4", "Alt+F4", Category.MISC),
        PresetItem("Task Mgr", "Ctrl+Shift+Esc", Category.MISC),
        PresetItem("Win+D", "Win+D", Category.MISC),
    )

    private val MACOS_DEFAULT_MISC = listOf(
        PresetItem("Cmd+Tab", "Cmd+Tab", Category.MISC),
        PresetItem("Cmd+Q", "Cmd+Q", Category.MISC),
        PresetItem("Spotlight", "Cmd+Space", Category.MISC),
        PresetItem("Mission Ctrl", "Ctrl+Up", Category.MISC),
    )

    private val DEFAULT_MEDIA_SHORTCUTS = listOf(
        PresetItem("Prev", "Prev", Category.MEDIA),
        PresetItem("Play", "Play/Pause", Category.MEDIA),
        PresetItem("Next", "Next", Category.MEDIA),
        PresetItem("Mute", "Mute", Category.MEDIA),
    )

    private val DEFAULT_DISPLAY_SHORTCUTS = listOf(
        PresetItem("PC Only", SystemAction.DISPLAY_INTERNAL.spec, Category.DISPLAY),
        PresetItem("Duplicate", SystemAction.DISPLAY_CLONE.spec, Category.DISPLAY),
        PresetItem("Extend", SystemAction.DISPLAY_EXTEND.spec, Category.DISPLAY),
        PresetItem("2nd Screen", SystemAction.DISPLAY_EXTERNAL.spec, Category.DISPLAY),
    )

    private val DEFAULT_BUILTINS = DEFAULT_MEDIA_SHORTCUTS + DEFAULT_MISC + DEFAULT_DISPLAY_SHORTCUTS + DEFAULT_POWER_PRESETS

    private val MACOS_DEFAULT_BUILTINS = DEFAULT_MEDIA_SHORTCUTS + MACOS_DEFAULT_MISC + DEFAULT_POWER_PRESETS

    /** Returns the preset catalog tailored for [hostOs] (omits Display presets on macOS). */
    fun presetsFor(hostOs: PcModePrefs.HostOs): List<PresetItem> =
        if (hostOs.isMacOs) MACOS_PRESETS else PRESETS

    /** Returns the initial default shortcuts tailored for [hostOs] (omitting Wi-Fi sharing actions on Bluetooth PCs). */
    fun defaultShortcutsFor(
        hostOs: PcModePrefs.HostOs,
        includeWifiSharing: Boolean = true,
    ): List<PresetItem> {
        val all = if (hostOs.isMacOs) MACOS_DEFAULT_CUSTOM + MACOS_DEFAULT_BUILTINS
        else DEFAULT_CUSTOM + DEFAULT_BUILTINS
        return if (includeWifiSharing) all
        else all.filter { it.spec != SystemAction.SHARE.spec && it.spec != SystemAction.SEND_FILES.spec }
    }

    fun isValidSpec(spec: String): Boolean =
        SystemAction.fromSpec(spec) != null || HidProtocol.parseShortcut(spec) != null

    fun defaultLabelFor(spec: String, hostOs: PcModePrefs.HostOs = PcModePrefs.HostOs.UNKNOWN): String =
        SystemAction.fromSpec(spec)?.label ?: HidProtocol.compactLabel(spec, macOs = hostOs.isMacOs)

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
            SystemAction.SHARE -> "Clipboard & Open Link on PC"
            SystemAction.SEND_FILES -> "Send Files to PC over Wi-Fi"
        }
    }

    private fun devSuffix(prefs: SharedPreferences): String =
        TvStore.activeId(prefs)?.let { "_$it" } ?: ""

    private fun key(prefs: SharedPreferences): String = "pc_shortcuts${devSuffix(prefs)}"
    private fun seededBuiltinsKey(prefs: SharedPreferences): String = "pc_cats_seeded_v1${devSuffix(prefs)}"
    private fun seededMiscKey(prefs: SharedPreferences): String = "pc_misc_seeded_v2${devSuffix(prefs)}"
    private fun seededSharingKey(prefs: SharedPreferences): String = "pc_sharing_seeded_v3${devSuffix(prefs)}"
    private fun consolidatedSendFilesKey(prefs: SharedPreferences): String = "pc_send_files_in_share_v4${devSuffix(prefs)}"
    private fun hiddenCatsKey(prefs: SharedPreferences): String = "pc_hidden_cats${devSuffix(prefs)}"
    private fun catOrderKey(prefs: SharedPreferences): String = "pc_cat_order${devSuffix(prefs)}"
    private fun customCatsKey(prefs: SharedPreferences): String = "pc_custom_cats${devSuffix(prefs)}"

    private data class ListCache(
        val key: String,
        val raw: String,
        val customRaw: String,
        val shortcuts: List<Shortcut>,
    )

    @Volatile private var listCache: ListCache? = null

    private fun isActiveBluetoothPc(prefs: SharedPreferences): Boolean =
        TvStore.active(prefs)?.type == TvStore.TYPE_BT_PC

    fun builtInCategories(hostOs: PcModePrefs.HostOs = PcModePrefs.HostOs.UNKNOWN): List<CategoryInfo> =
        Category.entries
            .filter { hostOs.supportsDisplaySwitching || it != Category.DISPLAY }
            .map { CategoryInfo(it.key, it.label, isBuiltIn = true) }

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

    fun allCategories(prefs: SharedPreferences, includePcApps: Boolean = false): List<CategoryInfo> {
        val base = builtInCategories(PcModePrefs.getHostOs(prefs))
        val combined = if (includePcApps) {
            listOf(base.first(), PC_APPS_CATEGORY_INFO) + base.drop(1) + getCustomCategories(prefs)
        } else {
            base + getCustomCategories(prefs)
        }
        val raw = prefs.getString(catOrderKey(prefs), "").orEmpty()
        if (includePcApps && raw.isNotBlank() && !raw.split(',').any { it.trim() == PC_APPS_CATEGORY_KEY }) {
            // Place PC Apps & Games right after Top Bar on first upgrade until the user drags it elsewhere
            val ordered = parseCategoryOrderKeys(raw, combined).toMutableList()
            val idx = ordered.indexOfFirst { it.key == PC_APPS_CATEGORY_KEY }
            if (idx > 1) {
                val item = ordered.removeAt(idx)
                ordered.add(1, item)
            }
            return ordered
        }
        return parseCategoryOrderKeys(raw, combined)
    }

    fun setCategoryOrderKeys(prefs: SharedPreferences, orderedKeys: List<String>) {
        val includePcApps = PC_APPS_CATEGORY_KEY in orderedKeys
        val allBase = buildList {
            addAll(builtInCategories(PcModePrefs.getHostOs(prefs)))
            if (includePcApps) add(PC_APPS_CATEGORY_INFO)
            addAll(getCustomCategories(prefs))
        }
        val valid = allBase.map { it.key }.toSet()
        val dedup = orderedKeys.filter { it in valid }.distinct()
        val missing = allBase.map { it.key }.filter { it !in dedup }
        prefs.edit().putString(catOrderKey(prefs), (dedup + missing).joinToString(",")).apply()
    }

    fun getHiddenCategoryKeys(prefs: SharedPreferences): Set<String> {
        val raw = prefs.getString(hiddenCatsKey(prefs), "") ?: ""
        if (raw.isBlank()) return emptySet()
        return raw.split(',').map { it.trim() }.filter { it.isNotEmpty() }.toSet()
    }

    fun isCategoryVisible(prefs: SharedPreferences, categoryKey: String): Boolean =
        categoryKey !in getHiddenCategoryKeys(prefs)

    fun setCategoryVisible(prefs: SharedPreferences, categoryKey: String, visible: Boolean) {
        val next = getHiddenCategoryKeys(prefs).toMutableSet()
        if (visible) next.remove(categoryKey) else next.add(categoryKey)
        prefs.edit().putString(hiddenCatsKey(prefs), next.joinToString(",")).apply()
    }

    /** All secondary categories shown inside the More ▾ menu, in the user's preferred order. */
    fun moreCategories(prefs: SharedPreferences, includePcApps: Boolean = false): List<CategoryInfo> =
        allCategories(prefs, includePcApps).filter { it.key != Category.CUSTOM.key }

    /** Visible secondary categories shown inside the More ▾ menu, in the user's preferred order. */
    fun visibleMoreCategories(prefs: SharedPreferences, includePcApps: Boolean = false): List<CategoryInfo> {
        val hidden = getHiddenCategoryKeys(prefs)
        return moreCategories(prefs, includePcApps).filter { it.key !in hidden }
    }

    fun list(prefs: SharedPreferences): List<Shortcut> {
        val k = key(prefs)
        if (!prefs.contains(k)) {
            val hostOs = PcModePrefs.getHostOs(prefs)
            val includeWifiSharing = !isActiveBluetoothPc(prefs)
            val seeded = defaultShortcutsFor(hostOs, includeWifiSharing).map { p ->
                Shortcut(UUID.randomUUID().toString(), p.label, p.spec, p.category.key)
            }
            save(prefs, seeded)
            prefs.edit()
                .putBoolean(seededBuiltinsKey(prefs), true)
                .putBoolean(seededMiscKey(prefs), true)
                .putBoolean(seededSharingKey(prefs), true)
                .putBoolean(consolidatedSendFilesKey(prefs), true)
                .apply()
            return seeded
        }
        val raw = prefs.getString(k, "[]") ?: "[]"
        val customRaw = prefs.getString(customCatsKey(prefs), "") ?: ""
        val seededAll = prefs.getBoolean(seededBuiltinsKey(prefs), false) &&
            prefs.getBoolean(seededMiscKey(prefs), false) &&
            prefs.getBoolean(seededSharingKey(prefs), false) &&
            prefs.getBoolean(consolidatedSendFilesKey(prefs), false)
        val cached = listCache
        if (seededAll && cached != null && cached.key == k && cached.raw == raw && cached.customRaw == customRaw) {
            return cached.shortcuts
        }
        val knownCustomKeys = getCustomCategories(prefs).map { it.key }.toSet()
        val builtInKeys = Category.entries.map { it.key }.toSet()
        var items = runCatching {
            val arr = JSONArray(raw)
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
            val existingSpecs = items.map { it.spec.lowercase(Locale.ROOT) }.toSet()
            val additions = DEFAULT_BUILTINS
                .filter { it.spec.lowercase(Locale.ROOT) !in existingSpecs }
                .map { Shortcut(UUID.randomUUID().toString(), it.label, it.spec, it.category.key) }
            items = items + additions
            prefs.edit().putBoolean(seededBuiltinsKey(prefs), true).apply()
            dirty = true
        }
        // One-time upgrade for existing PCs: seed Miscellaneous category below Media and move
        // default window/system shortcuts (Alt+Tab, Alt+F4, Task Mgr, Win+D) out of Top Bar into Misc.
        if (!prefs.getBoolean(seededMiscKey(prefs), false)) {
            val miscSpecs = DEFAULT_MISC.map { it.spec.lowercase(Locale.ROOT) }.toSet()
            items = items.map { s ->
                if (s.categoryKey == Category.CUSTOM.key && s.spec.lowercase(Locale.ROOT) in miscSpecs) {
                    s.copy(categoryKey = Category.MISC.key)
                } else {
                    s
                }
            }
            val presentSpecs = items.map { it.spec.lowercase(Locale.ROOT) }.toSet()
            val missingMisc = DEFAULT_MISC
                .filter { it.spec.lowercase(Locale.ROOT) !in presentSpecs }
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
        // One-time non-destructive upgrade for existing PCs: add Share (Top Bar)
        if (!prefs.getBoolean(seededSharingKey(prefs), false)) {
            val activeDev = TvStore.active(prefs)
            if (activeDev == null || activeDev.type != TvStore.TYPE_BT_PC) {
                val presentSpecs = items.map { it.spec.lowercase(Locale.ROOT) }.toSet()
                if (SystemAction.SHARE.spec !in presentSpecs) {
                    items = items + Shortcut(
                        UUID.randomUUID().toString(),
                        SystemAction.SHARE.label,
                        SystemAction.SHARE.spec,
                        Category.CUSTOM.key,
                    )
                    dirty = true
                }
            }
            prefs.edit().putBoolean(seededSharingKey(prefs), true).apply()
        }
        // One-time cleanup: Send Files now lives inside the unified Share sheet rather than
        // cluttering Miscellaneous by default (power users can still re-add it via Add Shortcut).
        if (!prefs.getBoolean(consolidatedSendFilesKey(prefs), false)) {
            val filtered = items.filterNot {
                it.categoryKey == Category.MISC.key &&
                    it.spec.equals(SystemAction.SEND_FILES.spec, ignoreCase = true)
            }
            if (filtered.size != items.size) {
                items = filtered
                dirty = true
            }
            prefs.edit().putBoolean(consolidatedSendFilesKey(prefs), true).apply()
        }
        if (dirty) {
            save(prefs, items)
        } else {
            listCache = ListCache(k, raw, customRaw, items)
        }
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
        hostOs: PcModePrefs.HostOs = PcModePrefs.HostOs.UNKNOWN,
        includeWifiSharing: Boolean = true,
    ): List<Shortcut> {
        val customShortcuts = existing.filter { it.categoryKey in customCategoryKeys }
        val freshBuiltins = defaultShortcutsFor(hostOs, includeWifiSharing).map { p ->
            Shortcut(UUID.randomUUID().toString(), p.label, p.spec, p.category.key)
        }
        return freshBuiltins + customShortcuts
    }

    /**
     * Restores the built-in categories (Top Bar, Media, Miscellaneous, Display on Windows/Linux,
     * and Power) to their default shortcuts, visibility, and default order while preserving
     * user-created custom categories and their shortcuts.
     */
    fun resetDefaultCategories(prefs: SharedPreferences) {
        val hostOs = PcModePrefs.getHostOs(prefs)
        val includeWifiSharing = !isActiveBluetoothPc(prefs)
        val customCats = getCustomCategories(prefs)
        val customKeys = customCats.map { it.key }.toSet()
        val rebuilt = buildResetDefaultShortcuts(list(prefs), customKeys, hostOs, includeWifiSharing)
        save(prefs, rebuilt)
        // Unhide all built-in categories (including PC Apps & Games) while preserving hidden state of custom categories
        val builtInKeys = Category.entries.map { it.key }.toSet() + PC_APPS_CATEGORY_KEY
        val remainingHidden = getHiddenCategoryKeys(prefs).filter { it !in builtInKeys }
        prefs.edit()
            .putString(hiddenCatsKey(prefs), remainingHidden.joinToString(","))
            .putBoolean(seededBuiltinsKey(prefs), true)
            .putBoolean(seededMiscKey(prefs), true)
            .putBoolean(seededSharingKey(prefs), true)
            .apply()
        // Put built-ins back in default order (with PC Apps & Games right after Top Bar), followed by custom categories
        val defaultOrder = listOf(Category.CUSTOM.key, PC_APPS_CATEGORY_KEY) +
            builtInCategories(hostOs).filter { it.key != Category.CUSTOM.key }.map { it.key } +
            customCats.map { it.key }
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

    /**
     * Pure helper for live drag-and-drop: moves [draggedId] into [targetCategoryKey], optionally
     * positioning it relative to [targetShortcutId].
     * - When moving within the same category onto [targetShortcutId]: shifts past [targetShortcutId]
     *   in the drag direction so dragging item 0 onto item 2 places it at index 2.
     * - When moving from another category onto [targetShortcutId]: inserts directly before it.
     * - When [targetShortcutId] is null: appends at the end of [targetCategoryKey].
     */
    fun moveShortcut(
        all: List<Shortcut>,
        draggedId: String,
        targetCategoryKey: String,
        targetShortcutId: String? = null,
    ): List<Shortcut> {
        val draggedIdx = all.indexOfFirst { it.id == draggedId }
        if (draggedIdx < 0) return all
        if (targetShortcutId == draggedId) return all
        val dragged = all[draggedIdx]
        val sameCategory = dragged.categoryKey == targetCategoryKey
        val originalTargetIdx = if (targetShortcutId != null) {
            all.indexOfFirst { it.id == targetShortcutId }
        } else -1

        val moved = dragged.copy(categoryKey = targetCategoryKey)
        val without = all.toMutableList().apply { removeAt(draggedIdx) }

        if (targetShortcutId != null && originalTargetIdx >= 0) {
            val idxInWithout = without.indexOfFirst { it.id == targetShortcutId }
            if (idxInWithout >= 0) {
                val insertAt = if (sameCategory && draggedIdx < originalTargetIdx) {
                    idxInWithout + 1
                } else {
                    idxInWithout
                }
                without.add(insertAt, moved)
                return without
            }
        }
        // Dropped on category background or empty category: place right after last item in that category
        val lastInTarget = without.indexOfLast { it.categoryKey == targetCategoryKey }
        if (lastInTarget >= 0) {
            without.add(lastInTarget + 1, moved)
        } else {
            without.add(moved)
        }
        return without
    }

    fun moveShortcut(
        prefs: SharedPreferences,
        draggedId: String,
        targetCategoryKey: String,
        targetShortcutId: String? = null,
    ): Boolean {
        val before = list(prefs)
        val after = moveShortcut(before, draggedId, targetCategoryKey, targetShortcutId)
        if (after == before) return false
        save(prefs, after)
        return true
    }

    /**
     * Pure helper for live insertion-caret (`|`) drag-and-drop: removes [draggedId], assigns it
     * to [targetCategoryKey], and inserts it at [targetIndexInCategory] among the remaining items
     * in [targetCategoryKey] (`0` = first, `>= count` = last).
     */
    fun moveShortcutToIndex(
        all: List<Shortcut>,
        draggedId: String,
        targetCategoryKey: String,
        targetIndexInCategory: Int,
    ): List<Shortcut> {
        val draggedIdx = all.indexOfFirst { it.id == draggedId }
        if (draggedIdx < 0) return all
        val moved = all[draggedIdx].copy(categoryKey = targetCategoryKey)
        val without = all.toMutableList().apply { removeAt(draggedIdx) }

        val targetIndices = without.indices.filter { without[it].categoryKey == targetCategoryKey }
        val clamped = targetIndexInCategory.coerceIn(0, targetIndices.size)
        val insertAt = when {
            targetIndices.isEmpty() -> without.size
            clamped == targetIndices.size -> targetIndices.last() + 1
            else -> targetIndices[clamped]
        }
        without.add(insertAt, moved)
        return without
    }

    fun moveShortcutToIndex(
        prefs: SharedPreferences,
        draggedId: String,
        targetCategoryKey: String,
        targetIndexInCategory: Int,
    ): Boolean {
        val before = list(prefs)
        val after = moveShortcutToIndex(before, draggedId, targetCategoryKey, targetIndexInCategory)
        if (after == before) return false
        save(prefs, after)
        return true
    }

    /**
     * Pure helper to move an item identified by [draggedId] to [targetIndex] inside an ordered list
     * (used for live drag-reordering of pinned PC Apps & Steam Games).
     */
    fun <T> moveItemByIdToIndex(
        items: List<T>,
        draggedId: String,
        targetIndex: Int,
        idOf: (T) -> String,
    ): List<T> {
        val fromIdx = items.indexOfFirst { idOf(it) == draggedId }
        if (fromIdx < 0) return items
        val list = items.toMutableList()
        val item = list.removeAt(fromIdx)
        val clamped = targetIndex.coerceIn(0, list.size)
        list.add(clamped, item)
        return list
    }

    /**
     * Pure helper that shifts [categoryKey] up (`delta < 0`) or down (`delta > 0`) within the
     * secondary category list while keeping [Category.CUSTOM] (`Top Bar`) anchored first.
     */
    fun moveCategoryRelative(orderedKeys: List<String>, categoryKey: String, delta: Int): List<String> {
        if (categoryKey == Category.CUSTOM.key || delta == 0) return orderedKeys
        val secondary = orderedKeys.filter { it != Category.CUSTOM.key }.toMutableList()
        val idx = secondary.indexOf(categoryKey)
        if (idx < 0) return orderedKeys
        val nextIdx = (idx + delta).coerceIn(0, secondary.lastIndex)
        if (nextIdx == idx) return orderedKeys
        val item = secondary.removeAt(idx)
        secondary.add(nextIdx, item)
        return listOf(Category.CUSTOM.key) + secondary
    }

    fun moveMoreCategory(prefs: SharedPreferences, categoryKey: String, delta: Int): Boolean {
        val current = allCategories(prefs).map { it.key }
        val updated = moveCategoryRelative(current, categoryKey, delta)
        if (updated == current) return false
        setCategoryOrderKeys(prefs, updated)
        return true
    }

    /**
     * Reads saved keyboard shortcuts for a specific PC [deviceId] without mutating active device prefs.
     * Falls back to default PC presets when that PC has not saved custom shortcuts yet (or JSON is corrupt).
     */
    fun listForDevice(prefs: SharedPreferences, deviceId: String): List<Shortcut> {
        if (deviceId.isBlank()) return list(prefs)
        val dev = TvStore.list(prefs).firstOrNull { it.id == deviceId }
        val includeWifiSharing = dev?.type != TvStore.TYPE_BT_PC
        val hostOs = PcModePrefs.getHostOs(prefs, deviceId)
        val defaults = {
            defaultShortcutsFor(hostOs, includeWifiSharing).map { p ->
                Shortcut(p.spec, p.label, p.spec, p.category.key)
            }
        }
        val raw = prefs.getString("pc_shortcuts_$deviceId", null)
        if (raw.isNullOrBlank()) return defaults()
        val builtInKeys = Category.entries.map { it.key }.toSet()
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.getJSONObject(i)
                val spec = o.optString("spec").trim()
                if (spec.isEmpty()) null
                else {
                    val rawLabel = o.optString("label").ifBlank { defaultLabelFor(spec) }
                    val rawCat = o.optString("cat", "").trim()
                    val catKey = if (rawCat.isNotEmpty() && (rawCat in builtInKeys || rawCat.startsWith("c_"))) {
                        rawCat
                    } else {
                        defaultCategoryFor(spec).key
                    }
                    Shortcut(
                        id = o.optString("id").ifBlank { spec },
                        label = stripLegacyMediaEmoji(spec, rawLabel),
                        spec = spec,
                        categoryKey = catKey,
                    )
                }
            }
        }.getOrElse { defaults() }
    }

    fun removeForDevice(prefs: SharedPreferences, deviceId: String) {
        listCache = null
        prefs.edit()
            .remove("pc_shortcuts_$deviceId")
            .remove("pc_cats_seeded_v1_$deviceId")
            .remove("pc_misc_seeded_v2_$deviceId")
            .remove("pc_sharing_seeded_v3_$deviceId")
            .remove("pc_hidden_cats_$deviceId")
            .remove("pc_cat_order_$deviceId")
            .remove("pc_custom_cats_$deviceId")
            .remove("pc_active_cat_$deviceId")
            .remove("pc_shortcuts_collapsed_$deviceId")
            .remove("${PREF_BUTTON_SIZE}_$deviceId")
            .apply()
    }
}
