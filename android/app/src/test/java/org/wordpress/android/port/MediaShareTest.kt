package org.wordpress.android.port

import org.junit.Assert.assertEquals
import org.junit.Test

class MediaShareTest {
    @Test
    fun multipleFileSharesWriteSeparateCharSequences() {
        val links = listOf("https://example.org/one.jpg", "https://example.org/two.jpg")
        val extras = mutableListOf<ArrayList<CharSequence>>()
        MediaShare.writeFallbackLinks(links, multiple = true, sendText = { error("Expected a list") }, sendTexts = { extras.add(it) })
        assertEquals(listOf(links), extras)
    }

    @Test
    fun singleFileSharesWriteOneString() {
        val links = listOf("https://example.org/one.jpg", "https://example.org/two.jpg")
        val extras = mutableListOf<String>()
        MediaShare.writeFallbackLinks(links, multiple = false, sendText = { extras.add(it) }, sendTexts = { error("Expected text") })
        assertEquals(listOf(links.joinToString("\n")), extras)
    }
}
