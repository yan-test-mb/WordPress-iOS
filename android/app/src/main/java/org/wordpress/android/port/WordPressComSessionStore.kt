package org.wordpress.android.port

import android.content.Context

internal class WordPressComSessionStore(context: Context) {
    private val preferences = context.getSharedPreferences("wordpress_com_session", Context.MODE_PRIVATE)
    private val token = EncryptedSessionPreference(preferences, "token", "wordpress_com_oauth")
    private val readerSearchHistory = ReaderSearchHistory(context)

    fun hasToken(): Boolean = token.exists()

    fun readToken(): String? = token.read()

    fun saveToken(value: String) = token.save(value)

    fun clearToken() {
        token.clear()
        readerSearchHistory.clear()
    }

    fun pendingState(now: Long = System.currentTimeMillis()): String? {
        val age = now - preferences.getLong("started", 0)
        return if (age in 0..15 * 60 * 1000L) preferences.getString("state", null) else null
    }

    fun startSignIn(state: String) {
        preferences.edit().putString("state", state).putLong("started", System.currentTimeMillis()).apply()
    }

    fun clearPending() {
        preferences.edit().remove("state").remove("started").apply()
    }
}
