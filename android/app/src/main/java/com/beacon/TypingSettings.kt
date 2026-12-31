package com.beacon

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

// D-118: the You tab's "Show when you're typing" switch, on unless turned off. Off, this
// phone never says you're typing or recording; you still see when others are. Same plain
// SharedPreferences file as the other settings.
class TypingSettings(context: Context) {
    private val preferences = context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)

    private val _enabled = MutableStateFlow(preferences.getBoolean(KEY_ENABLED, true))
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()

    fun set(enabled: Boolean) {
        preferences.edit().putBoolean(KEY_ENABLED, enabled).apply()
        _enabled.value = enabled
    }

    private companion object {
        const val PREFERENCES_NAME = "beacon_settings"
        const val KEY_ENABLED = "share_typing"
    }
}
