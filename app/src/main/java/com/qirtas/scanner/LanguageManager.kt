package com.qirtas.scanner

import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import java.util.Locale

/**
 * App language: Arabic is the default UI language, English is the
 * secondary option, switched in-app (Settings). No appcompat dependency:
 * the locale is applied by wrapping the base context of the Application
 * and the Activity, and the choice is stored in SharedPreferences so it
 * survives process restarts.
 *
 * Numbers/dates follow the locale (ar_EG -> Arabic-Indic digits) via the
 * platform formatters; see DESIGN.md Language & RTL.
 */
object LanguageManager {
    const val ARABIC = "ar"
    const val ENGLISH = "en"
    const val DEFAULT = ARABIC

    private const val PREFS = "qirtas_prefs"
    private const val KEY_LANGUAGE = "language"

    fun currentTag(context: Context): String {
        val tag = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_LANGUAGE, null)
        return if (tag == ENGLISH || tag == ARABIC) tag else DEFAULT
    }

    fun localeFor(tag: String): Locale =
        if (tag == ENGLISH) Locale.ENGLISH else Locale("ar", "EG")

    /** Builds a Configuration with the saved (or default) locale and layout direction applied. */
    fun overrideConfig(context: Context): Configuration {
        val locale = localeFor(currentTag(context))
        Locale.setDefault(locale)
        return Configuration(context.resources.configuration).apply {
            setLocale(locale)
            setLayoutDirection(locale)
        }
    }

    /** Returns a context with the saved (or default) locale applied. */
    fun wrap(context: Context): Context =
        context.createConfigurationContext(overrideConfig(context))

    /** Persists the choice and restarts the activity in the new locale. */
    fun setLanguage(activity: Activity, tag: String) {
        val normalized = if (tag == ENGLISH) ENGLISH else ARABIC
        activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_LANGUAGE, normalized).apply()
        activity.recreate()
    }
}
