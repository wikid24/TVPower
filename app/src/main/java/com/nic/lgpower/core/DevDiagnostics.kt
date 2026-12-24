package com.nic.lgpower.core

import android.content.SharedPreferences
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CopyOnWriteArraySet

/**
 * Lightweight in-memory diagnostic ring buffer and Developer Mode protocol isolation switches.
 *
 * - All override preferences use the `dev_demo_` prefix so [SettingsBackup] automatically excludes
 *   them and they never migrate into user backups.
 * - Overrides are only honored while [DemoMode.isEnabled] is true, and are cleared whenever
 *   Developer Preview Mode is turned off.
 */
object DevDiagnostics {

    private const val MAX_ENTRIES = 250

    const val PREF_SHIELD_BLOCK_6466 = "dev_demo_shield_block_6466"
    const val PREF_SHIELD_BLOCK_8987 = "dev_demo_shield_block_8987"
    const val PREF_SHIELD_DISABLE_6466_IME = "dev_demo_shield_disable_6466_ime"

    private val lock = Any()
    private val ring = ArrayDeque<String>(MAX_ENTRIES)
    private val listeners = CopyOnWriteArraySet<() -> Unit>()
    private val timeFmt = object : ThreadLocal<SimpleDateFormat>() {
        override fun initialValue(): SimpleDateFormat =
            SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
    }

    fun log(tag: String, message: String) {
        val ts = timeFmt.get()?.format(Date()) ?: "00:00:00.000"
        val line = "$ts [$tag] $message"
        synchronized(lock) {
            if (ring.size >= MAX_ENTRIES) ring.removeFirst()
            ring.addLast(line)
        }
        listeners.forEach { runCatching { it() } }
    }

    fun entries(): List<String> = synchronized(lock) { ring.toList() }

    fun clear() {
        synchronized(lock) { ring.clear() }
        listeners.forEach { runCatching { it() } }
    }

    fun addListener(listener: () -> Unit) {
        listeners.add(listener)
    }

    fun removeListener(listener: () -> Unit) {
        listeners.remove(listener)
    }

    fun isShield6466Blocked(prefs: SharedPreferences): Boolean =
        DemoMode.isEnabled(prefs) && prefs.getBoolean(PREF_SHIELD_BLOCK_6466, false)

    fun setShield6466Blocked(prefs: SharedPreferences, blocked: Boolean) {
        prefs.edit().putBoolean(PREF_SHIELD_BLOCK_6466, blocked).apply()
        log("DevLab", "override block6466=$blocked")
    }

    fun isShield8987Blocked(prefs: SharedPreferences): Boolean =
        DemoMode.isEnabled(prefs) && prefs.getBoolean(PREF_SHIELD_BLOCK_8987, false)

    fun setShield8987Blocked(prefs: SharedPreferences, blocked: Boolean) {
        prefs.edit().putBoolean(PREF_SHIELD_BLOCK_8987, blocked).apply()
        log("DevLab", "override block8987=$blocked")
    }

    fun isShield6466ImeDisabled(prefs: SharedPreferences): Boolean =
        DemoMode.isEnabled(prefs) && prefs.getBoolean(PREF_SHIELD_DISABLE_6466_IME, false)

    fun setShield6466ImeDisabled(prefs: SharedPreferences, disabled: Boolean) {
        prefs.edit().putBoolean(PREF_SHIELD_DISABLE_6466_IME, disabled).apply()
        log("DevLab", "override disable6466Ime=$disabled")
    }

    fun resetOverrides(prefs: SharedPreferences) {
        prefs.edit()
            .remove(PREF_SHIELD_BLOCK_6466)
            .remove(PREF_SHIELD_BLOCK_8987)
            .remove(PREF_SHIELD_DISABLE_6466_IME)
            .apply()
    }

    fun activeOverridesSummary(prefs: SharedPreferences): String {
        val active = buildList {
            if (isShield6466Blocked(prefs)) add("block6466")
            if (isShield8987Blocked(prefs)) add("block8987")
            if (isShield6466ImeDisabled(prefs)) add("disable6466Ime")
        }
        return if (active.isEmpty()) "none" else active.joinToString(", ")
    }
}
