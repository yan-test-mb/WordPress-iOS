package org.wordpress.android.port

import java.util.UUID

data class SiteSettings(val title: String, val tagline: String)

internal data class SiteMetadata(val title: String, val canManageSite: Boolean)

data class SiteAccount(val username: String, val displayName: String, val email: String)

interface SitePreferences {
    fun settings(): SiteSettings
    fun saveSettings(previous: SiteSettings, updated: SiteSettings): SiteSettings
    fun account(): SiteAccount
    fun saveAccount(previous: SiteAccount, updated: SiteAccount): SiteAccount
}

data class SiteSummary(val id: String, val label: String, val address: String? = null)

internal data class SiteSession(
    val summary: SiteSummary,
    val posts: Posts,
    val preferences: SitePreferences? = null,
    val canManageSite: Boolean = false,
    val connectionId: String = UUID.randomUUID().toString(),
)

internal class SiteSessions {
    private val sessions = linkedMapOf<String, SiteSession>()

    val summaries: List<SiteSummary> get() = sessions.values.map(SiteSession::summary)

    operator fun get(id: String?): SiteSession? = sessions[id]

    fun put(session: SiteSession) {
        sessions[session.summary.id] = session
    }

    fun remove(id: String): SiteSession? {
        sessions.remove(id)
        return sessions.values.firstOrNull()
    }
}

enum class AppAppearance(val label: String) {
    System("System default"), Light("Light"), Dark("Dark");

    companion object {
        fun fromPreference(value: String?): AppAppearance = entries.firstOrNull { it.name == value } ?: System
    }
}
