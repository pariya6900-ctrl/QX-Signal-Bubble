package com.example.data

import android.content.Context

/**
 * Stores the user-provided Gemini API key and Gemini toggle strictly on-device in a
 * private SharedPreferences file excluded from Android Auto Backup and device transfer.
 *
 * The full key is never logged or returned to any UI text field after saving.
 */
object GeminiSettingsStore {
    const val PREFS_NAME = "qx_gemini_private_prefs"
    private const val KEY_API_KEY = "gemini_api_key"
    private const val KEY_ENABLED = "gemini_enabled"

    fun saveApiKey(context: Context, rawKey: String): Boolean {
        val cleaned = rawKey.trim()
        if (cleaned.isEmpty()) return false
        prefs(context).edit().putString(KEY_API_KEY, cleaned).apply()
        return true
    }

    fun clearApiKey(context: Context) {
        prefs(context).edit().remove(KEY_API_KEY).apply()
    }

    fun getApiKey(context: Context): String? {
        return prefs(context).getString(KEY_API_KEY, null)?.trim()?.takeIf { it.isNotEmpty() }
    }

    fun hasApiKey(context: Context): Boolean = getApiKey(context) != null

    fun getMaskedKey(context: Context): String? {
        val key = getApiKey(context) ?: return null
        return maskKey(key)
    }

    fun isEnabled(context: Context): Boolean {
        return prefs(context).getBoolean(KEY_ENABLED, false)
    }

    fun setEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_ENABLED, enabled).apply()
    }

    fun maskKey(key: String): String {
        val trimmed = key.trim()
        if (trimmed.isEmpty()) return ""
        return if (trimmed.length >= 8) {
            "••••••••${trimmed.takeLast(4)}"
        } else {
            "••••••••"
        }
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
}
