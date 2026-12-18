package io.github.pasnya.anarise.data

import android.content.Context
import org.json.JSONArray

object ConfigHistoryManager {
    private const val PREFS_NAME = "vless_history_prefs"
    private const val KEY_HISTORY = "config_history"

    // A single endpoint may have several independent credentials or transports.
    fun findDuplicate(context: Context, link: String): String? =
        getHistory(context).firstOrNull { it == link.trim() }

    fun saveConfigToHistory(context: Context, link: String) {
        val trimmed = link.trim()
        if (trimmed.isBlank()) return
        val currentHistory = getHistory(context).toMutableList()

        currentHistory.remove(trimmed)
        currentHistory.add(0, trimmed) // Insert at top
        saveHistory(context, currentHistory)
    }

    fun getHistory(context: Context): List<String> {
        val jsonStr = SecurePreferences.getString(context, KEY_HISTORY)
            ?: migrateLegacyHistory(context)
            ?: return emptyList()
        return try {
            val jsonArray = JSONArray(jsonStr)
            val list = mutableListOf<String>()
            for (i in 0 until jsonArray.length()) {
                list.add(jsonArray.getString(i))
            }
            list
        } catch (e: Exception) {
            emptyList()
        }
    }

    fun deleteFromHistory(context: Context, link: String) {
        val trimmed = link.trim()
        val currentHistory = getHistory(context).toMutableList()
        currentHistory.remove(trimmed)
        saveHistory(context, currentHistory)
    }

    fun replaceSubscriptionHistory(context: Context, history: List<String>) {
        SecurePreferences.putEncrypted(context, KEY_HISTORY, JSONArray(history).toString())
    }

    private fun saveHistory(context: Context, history: List<String>) {
        val jsonArray = JSONArray()
        history.forEach { jsonArray.put(it) }
        SecurePreferences.putString(context, KEY_HISTORY, jsonArray.toString())
    }

    private fun migrateLegacyHistory(context: Context): String? {
        val legacy = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_HISTORY, null) ?: return null
        SecurePreferences.putString(context, KEY_HISTORY, legacy)
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().remove(KEY_HISTORY).apply()
        return legacy
    }
}
