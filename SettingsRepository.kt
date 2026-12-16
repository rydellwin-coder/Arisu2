package com.instant.screentranslator

import android.content.Context
import androidx.core.content.edit

class SettingsRepository(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    var useGemini: Boolean
        get() = prefs.getBoolean("use_gemini", false)
        set(value) = prefs.edit { putBoolean("use_gemini", value) }

    var apiKey: String
        get() = prefs.getString("api_key", "").orEmpty()
        set(value) = prefs.edit { putString("api_key", value) }

    var model: String
        get() = prefs.getString("model", null)?.ifBlank { null } ?: "gemini-3.5-flash-lite"
        set(value) = prefs.edit { putString("model", value) }
}
