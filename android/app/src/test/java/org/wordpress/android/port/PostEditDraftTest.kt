package org.wordpress.android.port

import androidx.compose.runtime.saveable.SaverScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PostEditDraftTest {
    @Test
    fun restoresOnlyForTheSamePost() {
        val draft = PostEditDraft("Changed title", "Changed content", confirmPublish = true)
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
