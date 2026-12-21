package com.nic.lgpower.testutil

import android.content.SharedPreferences

/**
 * Thread-safe, zero-Robolectric [SharedPreferences] fake shared across pure-JVM unit tests.
 */
class InMemorySharedPreferences(
    initial: Map<String, Any?> = emptyMap(),
) : SharedPreferences {

    private val lock = Any()
    private val map = LinkedHashMap<String, Any?>(initial)

    override fun getAll(): MutableMap<String, *> = synchronized(lock) { LinkedHashMap(map) }

    override fun getString(key: String?, defValue: String?): String? =
        synchronized(lock) { (map[key] as? String) ?: defValue }

    @Suppress("UNCHECKED_CAST")
    override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
        synchronized(lock) { (map[key] as? Set<String>)?.toMutableSet() ?: defValues }

    override fun getInt(key: String?, defValue: Int): Int =
        synchronized(lock) { (map[key] as? Int) ?: defValue }

    override fun getLong(key: String?, defValue: Long): Long =
        synchronized(lock) { (map[key] as? Long) ?: defValue }

    override fun getFloat(key: String?, defValue: Float): Float =
        synchronized(lock) { (map[key] as? Float) ?: defValue }

    override fun getBoolean(key: String?, defValue: Boolean): Boolean =
        synchronized(lock) { (map[key] as? Boolean) ?: defValue }

    override fun contains(key: String?): Boolean =
        synchronized(lock) { map.containsKey(key) }

    override fun registerOnSharedPreferenceChangeListener(
        listener: SharedPreferences.OnSharedPreferenceChangeListener?,
    ) = Unit

    override fun unregisterOnSharedPreferenceChangeListener(
        listener: SharedPreferences.OnSharedPreferenceChangeListener?,
    ) = Unit

    override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
        private var cleared = false
        private val removed = HashSet<String>()
        private val updates = LinkedHashMap<String, Any?>()

        override fun putString(key: String?, value: String?) = apply { if (key != null) updates[key] = value }
        override fun putStringSet(key: String?, values: MutableSet<String>?) = apply { if (key != null) updates[key] = values?.toSet() }
        override fun putInt(key: String?, value: Int) = apply { if (key != null) updates[key] = value }
        override fun putLong(key: String?, value: Long) = apply { if (key != null) updates[key] = value }
        override fun putFloat(key: String?, value: Float) = apply { if (key != null) updates[key] = value }
        override fun putBoolean(key: String?, value: Boolean) = apply { if (key != null) updates[key] = value }
        override fun remove(key: String?) = apply { if (key != null) removed.add(key) }
        override fun clear() = apply { cleared = true; removed.clear(); updates.clear() }

        override fun commit(): Boolean {
            synchronized(lock) {
                if (cleared) map.clear()
                removed.forEach { map.remove(it) }
                for ((k, v) in updates) {
                    if (v == null) map.remove(k) else map[k] = v
                }
            }
            return true
        }

        override fun apply() {
            commit()
        }
    }
}
