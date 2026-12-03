package org.wordpress.android.port

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class SiteSessionsTest {
    @Test
    fun independentRepositoriesAreKeptWhenReplacingOrRemovingASite() {
        val sessions = SiteSessions()
        val first = session("https://example.org/")
        val second = session("https://example.org/blog/")
        val replacement = session(first.summary.id)

        sessions.put(first)
        sessions.put(second)
        sessions.put(replacement)

        assertEquals(listOf(first.summary, second.summary), sessions.summaries)
        assertSame(replacement.posts, sessions[first.summary.id]?.posts)
        assertSame(second.posts, sessions[second.summary.id]?.posts)
        assertSame(second, sessions.remove(first.summary.id))
        assertNull(sessions[first.summary.id])
        assertEquals(listOf(second.summary), sessions.summaries)
        assertNull(sessions.remove(second.summary.id))
    }

    @Test
    fun appearancePreservesTheLightDefaultForMissingOrUnknownPreferences() {
        assertEquals(AppAppearance.Light, AppAppearance.fromPreference(null))
        assertEquals(AppAppearance.Light, AppAppearance.fromPreference("unknown"))
        assertEquals(AppAppearance.System, AppAppearance.fromPreference("System"))
        assertEquals(AppAppearance.Dark, AppAppearance.fromPreference("Dark"))
    }

    @Test
    fun formStateScopeSurvivesSiteUpdatesButNotReconnection() {
        val first = session("https://example.org/")
        val updated = first.copy(summary = first.summary.copy(label = "New title"))
        val reconnected = session(first.summary.id)

        assertEquals(first.connectionId, updated.connectionId)
        assertNotEquals(first.connectionId, reconnected.connectionId)
    }

    private fun session(id: String): SiteSession {
        val posts = object : Posts {
            override fun list(page: Int): PostPage = error("Unexpected list")
            override fun open(id: Long): Post = error("Unexpected open")
            override fun save(previous: Post?, title: String, body: String, status: String?): Post = error("Unexpected save")
        }
        return SiteSession(SiteSummary(id, "Site", id), posts)
    }
}
