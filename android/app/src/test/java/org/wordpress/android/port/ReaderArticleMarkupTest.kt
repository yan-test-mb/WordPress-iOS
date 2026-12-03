package org.wordpress.android.port

import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderArticleMarkupTest {
    @Test
    fun blockedEmbedsBecomeLinksWithoutChangingArticleText() {
        val original = "https://example.org/posts/article/"
        val markup = articleMarkupWithMediaLinks(
            """<p>Before.</p>
                <iframe src="//www.youtube.com/embed/abcd"></iframe>
                <video><source src="../video.mp4"></video>
                <iframe src="javascript:alert(1)"></iframe>
                <p>After.</p>""",
            original,
        )
        val document = Jsoup.parseBodyFragment(markup)
        assertTrue(document.select("iframe, video, source").isEmpty())
        assertEquals(
            listOf("https://www.youtube.com/embed/abcd", "https://example.org/posts/video.mp4", original),
            document.select("a").map { it.attr("href") },
        )
        assertTrue(document.text().startsWith("Before."))
        assertTrue(document.text().endsWith("After."))
    }
}
