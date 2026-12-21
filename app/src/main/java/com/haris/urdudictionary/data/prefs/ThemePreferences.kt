package com.haris.urdudictionary.data.prefs

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class AppThemeOption(val storageKey: String, val displayName: String, val subtitle: String) {
    SYSTEM("system", "System Default", "Follows device light/dark mode"),
    LIGHT("light", "Crisp Daylight", "High-contrast light palette"),
    DARK("dark", "Midnight Ink", "Comfortable dark reading palette"),
    SEPIA("sepia", "Warm Sepia", "Paper-like tint for long study"),
    EMERALD("emerald", "Emerald Urdu", "Classic deep emerald & ivory accents");

    companion object {
        fun fromKey(key: String?): AppThemeOption =
            entries.firstOrNull { it.storageKey == key } ?: SYSTEM
    }
}

class ThemePreferences(context: Context) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _selectedTheme = MutableStateFlow(
        AppThemeOption.fromKey(prefs.getString(KEY_THEME, AppThemeOption.SYSTEM.storageKey))
    )
    val selectedTheme: StateFlow<AppThemeOption> = _selectedTheme.asStateFlow()

    private val _historyLimit = MutableStateFlow(
        prefs.getInt(KEY_HISTORY_LIMIT, DEFAULT_HISTORY_LIMIT)
    )
    val historyLimit: StateFlow<Int> = _historyLimit.asStateFlow()

    private val _suggestionLimit = MutableStateFlow(
        prefs.getInt(KEY_SUGGESTION_LIMIT, DEFAULT_SUGGESTION_LIMIT)
    )
    val suggestionLimit: StateFlow<Int> = _suggestionLimit.asStateFlow()

    fun setTheme(option: AppThemeOption) {
        prefs.edit().putString(KEY_THEME, option.storageKey).apply()
        _selectedTheme.value = option
    }

    fun setHistoryLimit(limit: Int) {
        val clamped = limit.coerceIn(10, 500)
        prefs.edit().putInt(KEY_HISTORY_LIMIT, clamped).apply()
        _historyLimit.value = clamped
    }

    fun setSuggestionLimit(limit: Int) {
        val clamped = limit.coerceIn(5, 50)
        prefs.edit().putInt(KEY_SUGGESTION_LIMIT, clamped).apply()
        _suggestionLimit.value = clamped
    }

    companion object {
        private const val PREFS_NAME = "urdu_dictionary_prefs"
        private const val KEY_THEME = "selected_theme"
        private const val KEY_HISTORY_LIMIT = "history_limit"
        private const val KEY_SUGGESTION_LIMIT = "suggestion_limit"
        const val DEFAULT_HISTORY_LIMIT = 100
        const val DEFAULT_SUGGESTION_LIMIT = 20
    }
}
