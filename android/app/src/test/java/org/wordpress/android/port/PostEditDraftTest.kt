package org.wordpress.android.port

import androidx.compose.runtime.saveable.SaverScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.wordpress.android.port.editor.PostSettingsDraft

class PostEditDraftTest {
    @Test
    fun restoresScopedDraftOnlyForTheSameSiteAndAccount() {
        val owner = SelfHostedDraftOwner("https://example.org/", "Editor", 1L)
        val baseline = PostEditDraft("Queued title", "Queued body")
        val draft = baseline.copy(body = "Unsaved body")
        val saver = postEditDraftSaver(7L, baseline, owner)
        val saved = checkNotNull(with(saver) { SaverScope { true }.save(draft) })

        assertEquals(draft, postEditDraftSaver(7L, baseline, owner.copy(username = "Renamed")).restore(saved))
        assertEquals(draft, postEditDraftSaver(7L, baseline, owner.copy(username = "editor", userId = null)).restore(saved))
        assertNull(postEditDraftSaver(7L, baseline, owner.copy(userId = 2L)).restore(saved))
        assertNull(postEditDraftSaver(7L, baseline, owner.copy(username = "AnotherEditor", userId = null)).restore(saved))
        assertNull(postEditDraftSaver(7L, baseline, owner.copy(siteId = "https://example.net/")).restore(saved))
        assertNull(postEditDraftSaver(7L, baseline).restore(saved))
    }

    @Test
    fun rejectsAnUnscopedDraftWhenRestoringForAnAccount() {
        val draft = PostEditDraft("Changed title", "Changed content")
        val saver = postEditDraftSaver(7L)
        val saved = checkNotNull(with(saver) { SaverScope { true }.save(draft) })

        val owner = SelfHostedDraftOwner("https://example.org/", "editor", 1L)
        assertNull(postEditDraftSaver(7L, owner = owner).restore(saved))
    }

    @Test
    fun keepsServerVisibilityWhenRestoringPrivateWouldConflictWithItsNewPassword() {
        val baseline = PostEditDraft("Queued title", "Queued body")
        val draft = baseline.copy(
            title = "Unsaved title",
            confirmPublish = true,
            settings = baseline.settings.copy(status = "private", excerpt = "Unsaved excerpt"),
        )
        val latest = baseline.copy(settings = baseline.settings.copy(password = "server-password"))
        val saver = postEditDraftSaver(7L, baseline)
        val saved = checkNotNull(with(saver) { SaverScope { true }.save(draft) })

        val restored = checkNotNull(postEditDraftSaver(7L, latest).restore(saved))
        assertEquals(
            latest.copy(
                title = draft.title,
                settings = latest.settings.copy(excerpt = "Unsaved excerpt"),
                visibilityResetOnRestore = true,
            ),
            restored,
        )
        assertNull(restored.settings.validate())
    }

    @Test
    fun restoresOnlyEditedFieldsOverTheLatestPost() {
        val baseline = PostEditDraft("Queued title", "Queued body", settings = PostSettingsDraft(categoryIds = listOf(1)))
        val draft = baseline.copy(body = "Unsaved body", settings = baseline.settings.copy(excerpt = "Unsaved excerpt"))
        val latest = baseline.copy(
            title = "Server title",
            body = "Server body",
            settings = baseline.settings.copy(categoryIds = listOf(2)),
        )
        val saver = postEditDraftSaver(7L, baseline)
        val saved = checkNotNull(with(saver) { SaverScope { true }.save(draft) })

        assertEquals(
            draft.copy(title = latest.title, settings = draft.settings.copy(categoryIds = listOf(2))),
            postEditDraftSaver(7L, latest).restore(saved),
        )
    }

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

        assertEquals(draft, saver.restore(saved))
        assertNull(postEditDraftSaver(8L).restore(saved))
        assertNull(postEditDraftSaver(null).restore(saved))

        val newPostSaver = postEditDraftSaver(null)
        val newPostSaved = checkNotNull(with(newPostSaver) { SaverScope { true }.save(draft) })
        assertEquals(draft, newPostSaver.restore(newPostSaved))
        assertNull(saver.restore(newPostSaved))
    }
}
