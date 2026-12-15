package com.nic.lgpower

import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * Per-PC custom keyboard shortcuts (e.g. "Alt+F4", "Win+Shift+Left") stored in SharedPreferences.
 */
object PcShortcutStore {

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
    )

    val PRESETS: List<Pair<String, String>> = listOf(
        "Alt+F4" to "Alt+F4",
        "Win+Shift+←" to "Win+Shift+Left",
        "Win+Shift+→" to "Win+Shift+Right",
        "Alt+Tab" to "Alt+Tab",
        "Win+D" to "Win+D",
        "Win+L" to "Win+L",
        "Ctrl+C" to "Ctrl+C",
        "Ctrl+V" to "Ctrl+V",
        "Ctrl+Z" to "Ctrl+Z",
        "Ctrl+W" to "Ctrl+W",
        "Ctrl+Shift+Esc" to "Ctrl+Shift+Esc",
        "Esc" to "Esc",
        "Play" to "Play/Pause",
        "Mute" to "Mute",
        "Vol+" to "Vol+",
        "Vol-" to "Vol-",
    )

    private val DEFAULTS = listOf(
        "Alt+Tab" to "Alt+Tab",
        "Alt+F4" to "Alt+F4",
        "Win+D" to "Win+D",
        "Ctrl+C" to "Ctrl+C",
        "Ctrl+V" to "Ctrl+V",
    )

    private fun key(prefs: SharedPreferences): String =
        TvStore.activeId(prefs)?.let { "pc_shortcuts_$it" } ?: "pc_shortcuts"

    fun list(prefs: SharedPreferences): List<Shortcut> {
        val k = key(prefs)
        if (!prefs.contains(k)) {
            val seeded = DEFAULTS.map { (label, spec) ->
                Shortcut(UUID.randomUUID().toString(), label, spec)
            }
            save(prefs, seeded)
            return seeded
        }
        return runCatching {
            val arr = JSONArray(prefs.getString(k, "[]"))
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.getJSONObject(i)
                val spec = o.optString("spec").trim()
                if (spec.isEmpty()) null
                else Shortcut(
                    id = o.optString("id").ifBlank { UUID.randomUUID().toString() },
                    label = o.optString("label").ifBlank { HidProtocol.compactLabel(spec) },
                    spec = spec,
                )
            }
        }.getOrDefault(emptyList())
    }

    fun save(prefs: SharedPreferences, items: List<Shortcut>) {
        val arr = JSONArray()
        items.forEach {
            arr.put(
                JSONObject()
                    .put("id", it.id)
                    .put("label", it.label)
                    .put("spec", it.spec)
            )
        }
        prefs.edit().putString(key(prefs), arr.toString()).apply()
    }

    fun add(prefs: SharedPreferences, label: String, spec: String): Shortcut? {
        val cleanSpec = spec.trim()
        if (HidProtocol.parseShortcut(cleanSpec) == null) return null
        val item = Shortcut(
            id = UUID.randomUUID().toString(),
            label = label.trim().ifBlank { HidProtocol.compactLabel(cleanSpec) },
            spec = cleanSpec,
        )
        save(prefs, list(prefs) + item)
        return item
    }

    fun remove(prefs: SharedPreferences, id: String) {
        save(prefs, list(prefs).filter { it.id != id })
    }

    fun removeForDevice(prefs: SharedPreferences, deviceId: String) {
        prefs.edit().remove("pc_shortcuts_$deviceId").apply()
    }
}
