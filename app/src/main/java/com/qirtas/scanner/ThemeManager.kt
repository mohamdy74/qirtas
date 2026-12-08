package com.qirtas.scanner

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Dark-mode choice: a user toggle in Settings. Light is the default.
 * Stored in SharedPreferences; MainActivity collects [isDark] and passes
 * it to QirtasTheme, so toggling recomposes immediately with no restart.
 * (System dark mode is intentionally NOT followed: the user asked for an
 * explicit toggle with light as the default.)
 */
object ThemeManager {
    private const val PREFS = "qirtas_prefs"
    private const val KEY_DARK = "dark_theme"

    private val _isDark = MutableStateFlow(false)
    val isDark: StateFlow<Boolean> = _isDark.asStateFlow()

    fun init(context: Context) {
        _isDark.value = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_DARK, false)
    }

    fun setDark(context: Context, dark: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_DARK, dark).apply()
        _isDark.value = dark
    }
}
