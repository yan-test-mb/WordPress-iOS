package org.wordpress.android.port

import androidx.compose.runtime.saveable.SaverScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.wordpress.android.port.editor.PostSettingsDraft

class PostEditDraftTest {
    @Test
    fun restoresOnlyForTheSamePost() {
        val draft = PostEditDraft(
            title = "Changed title",
            body = "Changed content",
            confirmPublish = true,
            codeMode = true,
            settings = PostSettingsDraft(
                status = "future",
                scheduledDateGmt = "2026-12-20T09:00:00",
                excerpt = "Summary",
                slug = "changed-title",
                sticky = true,
                format = "quote",
                allowComments = false,
                allowPings = false,
                password = "secret",
                featuredMediaId = 42L,
            ),
        )
        val saver = postEditDraftSaver(7L)
        val saved = checkNotNull(with(saver) { SaverScope { true }.save(draft) })
        val expected = draft.copy(settings = draft.settings.copy(password = "", passwordNeedsReentry = true))

        assertFalse((saved as List<*>).contains(draft.settings.password))
        assertEquals(expected, saver.restore(saved))
        assertNull(postEditDraftSaver(8L).restore(saved))
        assertNull(postEditDraftSaver(null).restore(saved))

        val newPostSaver = postEditDraftSaver(null)
        val newPostSaved = checkNotNull(with(newPostSaver) { SaverScope { true }.save(draft) })
        assertEquals(expected, newPostSaver.restore(newPostSaved))
        assertNull(saver.restore(newPostSaved))
    }

    @Test
    fun restoredSettingsRequireReentryOrExplicitRemovalBeforePublishing() {
        val settings = PostSettingsDraft(status = "publish", password = "post-access-secret")
        val saver = postSettingsDraftSaver
        val saved = checkNotNull(with(saver) { SaverScope { true }.save(settings) })
        val restored = checkNotNull(saver.restore(saved))

        assertFalse((saved as List<*>).contains(settings.password))
        assertEquals("", restored.password)
        assertEquals("Password protected", restored.visibilityLabel())
        assertTrue(restored.isPasswordMissing)
        assertEquals("Re-enter the post password or remove password protection.", restored.validate())
        assertNull(restored.copy(password = settings.password).validate())
        assertNull(restored.withoutPassword().validate())
        assertEquals("Public", restored.withoutPassword().visibilityLabel())
    }

    @Test
    fun whitespaceOnlyPasswordStillRequiresReentryAfterRestore() {
        val password = "   "
        val post = Post(id = 7L, title = "Protected post", body = "", status = "publish", password = password)
        val draft = PostEditDraft(post.title, post.body, settings = PostSettingsDraft.fromPost(post))
        val saver = postEditDraftSaver(post.id)
        val saved = checkNotNull(with(saver) { SaverScope { true }.save(draft) })
        val restored = checkNotNull(saver.restore(saved)).settings

        assertFalse((saved as List<*>).contains(password))
        assertEquals("", restored.password)
        assertEquals("Password protected", restored.visibilityLabel())
        assertTrue(restored.isPasswordMissing)
        assertEquals("Re-enter the post password or remove password protection.", restored.validate())
        assertNull(restored.copy(password = password).validate())
    }

    @Test
    fun reenteringThePasswordOfARestoredPinnedDraftDoesNotUnpinIt() {
        val savedOnSite = PostSettingsDraft(status = "pending", sticky = true)
        val edited = savedOnSite.copy(password = "selected-password")
        val saver = postSettingsDraftSaver
        val saved = checkNotNull(with(saver) { SaverScope { true }.save(edited) })
        val restored = checkNotNull(saver.restore(saved))

        val reentered = restored.copy(password = "replacement-password")
        assertTrue(reentered.stickyAfterPasswordChange(savedOnSite, restored))
        assertFalse(reentered.stickyAfterPasswordChange(savedOnSite, savedOnSite))
    }
}
