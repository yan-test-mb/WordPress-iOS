package org.wordpress.android.port

import java.time.ZoneId
import java.time.ZoneOffset
import java.util.UUID

data class SiteSettings(val title: String, val tagline: String)

data class SiteSettingsDraft(val title: String? = null, val tagline: String? = null)

internal data class SiteMetadata(
    val title: String,
    val canManageSite: Boolean,
    val timeZone: ZoneId? = null,
    val fromResponse: Boolean = true,
)

data class SiteAccount(val username: String, val displayName: String, val email: String)

interface SitePreferences {
    fun settings(): SiteSettings
    fun saveSettings(previous: SiteSettings, updated: SiteSettings): SiteSettings
    fun account(): SiteAccount
    fun saveAccount(previous: SiteAccount, updated: SiteAccount): SiteAccount
}

data class SiteSummary(
    val id: String,
    val label: String,
    val address: String? = null,
    val wordpressComId: Long? = null,
    val canCreatePost: Boolean = true,
    val timeZone: ZoneId? = null,
) {
    companion object {
        internal fun wordpressCom(
            id: Long, label: String, address: String, canEditPosts: Boolean, timeZone: ZoneId? = null,
        ): SiteSummary = SiteSummary("wordpress.com:$id", label, address, id, canEditPosts, timeZone)
    }
}

internal fun siteTimeZone(name: String, offsetHours: Double = Double.NaN): ZoneId? =
    runCatching { ZoneId.of(name) }.getOrNull()
        ?: offsetHours.takeIf { it in -18.0..18.0 }?.let { ZoneOffset.ofTotalSeconds((it * 3600).toInt()) }

internal data class SiteSession(
    val summary: SiteSummary,
    val posts: Posts,
    val preferences: SitePreferences? = null,
    val canManageSite: Boolean = false,
    val connectionId: String = UUID.randomUUID().toString(),
    val customTypesWithCreatePermission: Set<String> = emptySet(),
)

internal class SiteSessions {
    private val sessions = linkedMapOf<String, SiteSession>()

    val summaries: List<SiteSummary> get() = sessions.values.map(SiteSession::summary)

    operator fun get(id: String?): SiteSession? = sessions[id]

    fun put(session: SiteSession) {
        sessions[session.summary.id] = session
    }

    fun replaceWordPressCom(sites: List<SiteSession>) {
        sessions.values.removeAll { it.summary.wordpressComId != null }
        sites.forEach(::put)
    }

    fun remove(id: String): SiteSession? {
        sessions.remove(id)
        return sessions.values.firstOrNull()
    }
}

enum class AppAppearance(val label: String) {
    System("System default"), Light("Light"), Dark("Dark");

    companion object {
        fun fromPreference(value: String?): AppAppearance = entries.firstOrNull { it.name == value } ?: Light
    }
}
