package org.wordpress.android.port

import androidx.compose.runtime.saveable.SaverScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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

        assertEquals(draft, saver.restore(saved))
        assertNull(postEditDraftSaver(8L).restore(saved))
        assertNull(postEditDraftSaver(null).restore(saved))

        val newPostSaver = postEditDraftSaver(null)
        val newPostSaved = checkNotNull(with(newPostSaver) { SaverScope { true }.save(draft) })
        assertEquals(draft, newPostSaver.restore(newPostSaved))
        assertNull(saver.restore(newPostSaved))
    }
}
