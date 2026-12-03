package org.wordpress.android.port

import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderArticleMarkupTest {
    @Test
    fun blockedEmbedsBecomeLinksWithoutChangingArticleText() {
        val original = "https://example.org/posts/article/"
        val markup = ReaderArticleMarkup(
            """<p>Before.</p>
                <iframe src="//www.youtube.com/embed/abcd"></iframe>
                <video><source src="../video.mp4"></video>
                <iframe src="javascript:alert(1)"></iframe>
                <p>After.</p>""",
            original,
        )
        val document = Jsoup.parseBodyFragment(markup.html)
        assertTrue(document.select("iframe, video, source").isEmpty())
        assertEquals(
            listOf("https://www.youtube.com/embed/abcd", "https://example.org/posts/video.mp4", original),
            document.select("a").map { it.attr("href") },
        )
        assertTrue(document.text().startsWith("Before."))
        assertTrue(document.text().endsWith("After."))
    }

    @Test
    fun photoLinksRespectExistingDestinationsAndUseTheTappedGalleryIndex() {
        val markup = ReaderArticleMarkup(
            """<img src="/single" alt="Single photo">
                <figure class="wp-block-gallery">
                    <div class="gallery"><img src="/first.jpg"></div>
                    <a href="/second.jpg"><img src="/second.jpg" data-orig-size="800,1600"
                        srcset="/second-small.jpg 400w, /second-large.jpg 800w"></a>
                </figure>
                <a href="/story"><span><img src="/cover.jpg"></span></a>
                <a href="/full.png"><img src="/thumb.jpg"></a>
                <img src="/story.jpg" class="wp-story-image">""",
            "https://example.org/post",
        )
        val links = Jsoup.parseBodyFragment(markup.html).select("a").map { it.attr("href") }
        assertEquals("/story", links[3])
        assertEquals(4, markup.photos.size)
        assertEquals("Single photo", markup.photos.getValue(links[0]).photos.single().alt)
        assertEquals(0, markup.photos.getValue(links[1]).index)
        val gallery = markup.photos.getValue(links[2])
        assertEquals(1, gallery.index)
        assertEquals(listOf("/first.jpg", "/second.jpg"), gallery.photos.map { it.source.encodedPath })
        assertEquals("/second-small.jpg", gallery.photos[1].bestSource(800).encodedPath)
        assertEquals("/second-large.jpg", gallery.photos[1].bestSource(1000).encodedPath)
        assertEquals("/full.png", markup.photos.getValue(links[4]).photos.single().source.encodedPath)
    }

    @Test
    fun galleryUsesLinkedFullSizeFilesAndKeepsDuplicateThumbnailsAtTheirOwnIndices() {
        val markup = ReaderArticleMarkup(
            """<div class="gallery">
                <img src="/thumb.jpg" alt="First">
                <a href="/full.jpg"><img src="/thumb.jpg" alt="Second"></a>
                <img src="/thumb.jpg" alt="Third">
                <a href="/page"><img src="/fourth.jpg"></a>
            </div>""",
            "https://example.org/post",
        )
        assertEquals(listOf(0, 1, 2), markup.photos.values.map { it.index })
        assertEquals(
            listOf("/thumb.jpg", "/full.jpg", "/thumb.jpg", "/fourth.jpg"),
            markup.photos.values.first().photos.map { it.source.encodedPath },
        )
        assertEquals("/page", Jsoup.parseBodyFragment(markup.html).select("a").last()?.attr("href"))
    }

    @Test
    fun photoLinkWrapsTheWholePictureAndKeepsItsResponsiveSources() {
        val markup = ReaderArticleMarkup(
            """<picture><source srcset="/wide.webp"><img src="/fallback.jpg"></picture>""",
            "https://example.org/post",
        )
        val link = Jsoup.parseBodyFragment(markup.html).select("a").single()
        assertEquals("/wide.webp", link.select("picture > source").single().attr("srcset"))
        assertEquals("/fallback.jpg", link.select("picture > img").single().attr("src"))
        assertEquals("/fallback.jpg", markup.photos.getValue(link.attr("href")).photos.single().source.encodedPath)
    }
}
