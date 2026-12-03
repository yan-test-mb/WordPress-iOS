package org.wordpress.android.port

import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Test

class MediaShareTest {
    @Test
    fun fallbackLinksExcludeSignedQueriesAndFragments() {
        val publicUrl = "https://example.org/public.jpg"
        val missingUrls = listOf(
            "https://example.org/private.jpg?X-Amz-Signature=test-signature",
            "https://example.org/private.jpg#access_token=test-token",
            publicUrl,
        )

        assertEquals(listOf(publicUrl), missingUrls.mapNotNull { MediaShare.fallbackLink(it.toHttpUrl()) })
    }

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
