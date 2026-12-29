package com.nic.lgpower.core

import android.app.Activity
import android.app.LocaleManager
import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.os.LocaleList
import androidx.core.content.edit
import com.nic.lgpower.R
import com.nic.lgpower.quickaccess.QuickAccessPrefs
import java.util.Locale

/**
 * Per-app language manager working across Android 8–16 (API 26–36) without AppCompat:
 * - On Android 13+ (API 33+), delegates directly to the system [LocaleManager] so changes
 *   stay 100% synchronized with Android Settings › App Languages.
 * - On Android 8–12 (API 26–32), persists the chosen language tag in [AppPrefs] and wraps
 *   each Activity's base context via [wrapContext].
 */
object AppLocaleManager {

    const val PREF_APP_LANGUAGE = "app_language_tag"
    const val TAG_SYSTEM = ""

    data class AppLanguage(
        val tag: String,
        val nativeName: String,
    )

    val SUPPORTED_LANGUAGES: List<AppLanguage> = listOf(
        AppLanguage("en", "English"),
        AppLanguage("fr", "Français"),
    )

    /** Normalizes any BCP-47 tag (e.g. `"fr-CA"`, `"en_US"`) to a supported language tag or `""`. */
    fun normalizeTag(raw: String?): String {
        val clean = raw?.trim().orEmpty()
        if (clean.isEmpty()) return TAG_SYSTEM
        val primary = clean.substringBefore('-').substringBefore('_')
        return SUPPORTED_LANGUAGES.firstOrNull {
            it.tag.equals(clean, ignoreCase = true) || it.tag.equals(primary, ignoreCase = true)
        }?.tag ?: TAG_SYSTEM
    }

    /** Returns the currently active override tag (`"en"`, `"fr"`, …), or `""` for System default. */
    fun getSelectedTag(context: Context): String {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val lm = context.getSystemService(LocaleManager::class.java)
            val locales = lm?.applicationLocales
            if (locales != null && !locales.isEmpty) {
                return normalizeTag(locales.get(0)?.toLanguageTag())
            }
            return TAG_SYSTEM
        }
        return normalizeTag(AppPrefs.get(context).getString(PREF_APP_LANGUAGE, TAG_SYSTEM))
    }

    /** Human-readable display name for the active language (each language shown in its own script). */
    fun displayLabel(context: Context, tag: String = getSelectedTag(context)): String {
        val normalized = normalizeTag(tag)
        if (normalized.isEmpty()) return context.getString(R.string.settings_language_system)
        return SUPPORTED_LANGUAGES.firstOrNull { it.tag == normalized }?.nativeName
            ?: Locale.forLanguageTag(normalized).let { loc ->
                loc.getDisplayLanguage(loc).replaceFirstChar { it.titlecase(loc) }
            }
    }

    /** Applies the selected language (`""` for System default) and refreshes active UI, widgets, and notifications. */
    fun setSelectedTag(activity: Activity, tag: String) {
        val normalized = normalizeTag(tag)
        val current = getSelectedTag(activity)
        val prefs = AppPrefs.get(activity)
        prefs.edit { putString(PREF_APP_LANGUAGE, normalized) }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val lm = activity.getSystemService(LocaleManager::class.java)
            if (lm != null && normalized != current) {
                lm.applicationLocales = if (normalized.isEmpty()) {
                    LocaleList.getEmptyLocaleList()
                } else {
                    LocaleList.forLanguageTags(normalized)
                }
            }
        } else if (normalized != current) {
            activity.recreate()
        }

        // Keep lock-screen notification & home-screen widgets aligned with the new language
        AppExecutors.io {
            val localizedCtx = wrapContext(activity.applicationContext)
            runCatching { QuickAccessPrefs.notifyActiveDeviceChanged(localizedCtx, prefs) }
        }
    }

    /**
     * Applies a restored language tag from a `.tvpower` backup without requiring an Activity,
     * syncing Android 13+'s system [LocaleManager] alongside [AppPrefs].
     */
    fun applyRestoredTag(context: Context, rawTag: String?) {
        val appCtx = context.applicationContext
        val normalized = normalizeTag(rawTag)
        AppPrefs.get(appCtx).edit { putString(PREF_APP_LANGUAGE, normalized) }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val lm = appCtx.getSystemService(LocaleManager::class.java)
            if (lm != null && normalized != getSelectedTag(appCtx)) {
                lm.applicationLocales = if (normalized.isEmpty()) {
                    LocaleList.getEmptyLocaleList()
                } else {
                    LocaleList.forLanguageTags(normalized)
                }
            }
        }
    }

    private val systemDefaultLocale: Locale = Locale.getDefault()

    /** Wraps an Activity's base context on Android 8–12 when an explicit language override is set. */
    fun wrapContext(base: Context): Context {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) return base
        val tag = runCatching {
            normalizeTag(AppPrefs.get(base).getString(PREF_APP_LANGUAGE, TAG_SYSTEM))
        }.getOrDefault(TAG_SYSTEM)
        if (tag.isEmpty()) {
            Locale.setDefault(systemDefaultLocale)
            return base
        }
        val locale = Locale.forLanguageTag(tag)
        Locale.setDefault(locale)
        val config = Configuration(base.resources.configuration)
        config.setLocales(LocaleList(locale))
        return base.createConfigurationContext(config)
    }
}
