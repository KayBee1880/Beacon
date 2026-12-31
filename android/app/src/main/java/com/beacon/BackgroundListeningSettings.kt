package com.beacon

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

// D-112: the You tab's "Receive with Beacon closed" switch, on unless turned off. Same
// plain SharedPreferences file as the theme (D-093): one non-sensitive setting, needed
// at once (BeaconService reads it when Android restarts it), with no reason to wait on
// the database.
class BackgroundListeningSettings(context: Context) {
    private val preferences = context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)

    private val _enabled = MutableStateFlow(preferences.getBoolean(KEY_ENABLED, true))
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()

    fun set(enabled: Boolean) {
        preferences.edit().putBoolean(KEY_ENABLED, enabled).apply()
        _enabled.value = enabled
    }

    private companion object {
        const val PREFERENCES_NAME = "beacon_settings"
        const val KEY_ENABLED = "background_listening"
    }
}
