package org.wordpress.android.port

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SelfHostedPostDraftLocationTest {
    private val root = "https://example.org/sub/wp-json/"
    private val draft = SelfHostedPostDraftLocation(root, 42L, "editor-id", "book", CustomPostFilter.All)

    @Test
    fun distinctRestRootsDoNotMatchEvenWithTheSameSiteAddressAndUserId() {
        val original = session(root)
        val other = session("https://example.org/sub/index.php?rest_route=/")

        assertEquals(original.summary.id, other.summary.id)
        assertTrue(draft.belongsTo(original))
        assertFalse(draft.belongsTo(other))
    }

    @Test
    fun sameRootAndVerifiedUserMatchAfterCredentialRenewal() {
        val renewed = session("https://EXAMPLE.org:443/sub/wp-json/", "renewed-credential")

        assertTrue(draft.belongsTo(renewed))
        assertFalse(draft.belongsTo(session(root, userId = 7L)))
        assertFalse(draft.belongsTo(session(root, userId = null)))
    }

    @Test
    fun standardAndQueuedDraftsUseTheSameRestRootBinding() {
        val standard = draft.copy(typeSlug = null)
        val queued = standard.copy(queuedEditorId = -1L)
        val renewed = session(root, "renewed-credential")
        val other = session("https://example.org/sub/index.php?rest_route=/")

        for (location in listOf(standard, queued)) {
            assertTrue(location.belongsTo(renewed))
            assertFalse(location.belongsTo(other))
            assertFalse(location.belongsTo(session(root, userId = null)))
        }
    }

    private fun session(root: String, password: String = "original-credential", userId: Long? = 42L): SiteSession {
        val posts = WordPressPosts.restore(SelfHostedCredentials(root, "reader", password, userId))
        return SiteSession(SiteSummary(posts.siteAddress, posts.siteLabel), posts)
    }
}
