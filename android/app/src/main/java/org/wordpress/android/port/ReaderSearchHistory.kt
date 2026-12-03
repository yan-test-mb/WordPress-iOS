package org.wordpress.android.port

import android.content.Context
import android.util.Base64
import java.security.MessageDigest
import org.json.JSONArray

internal class ReaderSearchHistory(context: Context) {
    private val preferences = context.getSharedPreferences("reader_search", Context.MODE_PRIVATE)

    fun changeScope(token: String?): Boolean {
        val scope = token?.let {
            Base64.encodeToString(MessageDigest.getInstance("SHA-256").digest(it.toByteArray()), Base64.NO_WRAP)
        } ?: "guest"
        if (preferences.getString("scope", null) == scope) return false
        preferences.edit().remove("history").putString("scope", scope).apply()
        return true
    }

    fun read(): List<String> = runCatching {
        val history = JSONArray(preferences.getString("history", "[]"))
        List(history.length(), history::getString)
    }.getOrDefault(emptyList())

    fun save(history: List<String>) {
        preferences.edit().putString("history", JSONArray(history).toString()).apply()
    }

    fun clear() {
        preferences.edit().remove("history").remove("scope").apply()
    }
}
