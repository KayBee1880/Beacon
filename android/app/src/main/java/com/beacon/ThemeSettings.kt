package com.beacon

import android.content.Context
import com.beacon.ui.ThemeChoice
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

// D-093: the theme picked on the You tab, kept across launches. Plain SharedPreferences,
// not the encrypted database: it's one non-sensitive setting, it has to be readable
// before the first frame so the app doesn't flash the wrong theme, and it shouldn't wait
// on SQLCipher opening the database.
class ThemeSettings(context: Context) {
    private val preferences = context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)

    private val _choice = MutableStateFlow(parseThemeChoice(preferences.getString(KEY_THEME, null)))
    val choice: StateFlow<ThemeChoice> = _choice.asStateFlow()

    fun set(choice: ThemeChoice) {
        preferences.edit().putString(KEY_THEME, choice.name).apply()
        _choice.value = choice
    }

    private companion object {
        const val PREFERENCES_NAME = "beacon_settings"
        const val KEY_THEME = "theme"
    }
}

// Anything unreadable (never set, or a value from some future version) means SYSTEM.
fun parseThemeChoice(stored: String?): ThemeChoice =
    ThemeChoice.entries.firstOrNull { it.name == stored } ?: ThemeChoice.SYSTEM
