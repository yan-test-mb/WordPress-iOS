package org.wordpress.android.port

import okhttp3.HttpUrl.Companion.toHttpUrl

import java.time.LocalDateTime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import okhttp3.Credentials
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class WordPressMediaTest {
    @Test
    fun mediaAuthorizationIsRestrictedToWordPressComInfrastructure() {
        val site = SiteSummary("wordpress.com:123", "Example", "https://example.wordpress.com", wordpressComId = 123)
        val media = WordPressPosts.forWordPressCom(site, "test-token", OkHttpClient(), userId = 1).mediaRepository()

        assertEquals("Bearer test-token", media.mediaAuthorization("https://public-api.wordpress.com/file.mp4".toHttpUrl()))
        assertNull(media.mediaAuthorization("https://public-api.wordpress.com:8443/file.mp4".toHttpUrl()))
        assertEquals("Bearer test-token", media.mediaAuthorization("https://example.files.wordpress.com/file.mp4".toHttpUrl()))
        assertEquals("Bearer test-token", media.mediaAuthorization("https://video.wp.com/file.mp4".toHttpUrl()))
        assertNull(media.mediaAuthorization("https://example.org/file.mp4".toHttpUrl()))
        assertNull(media.mediaAuthorization("https://wordpress.com.example.org/file.mp4".toHttpUrl()))
        assertNull(media.mediaAuthorization("http://public-api.wordpress.com/file.mp4".toHttpUrl()))
    }

    @Test
    fun videoFramesUsePlaybackAuthorizationWithoutForwardingItAcrossDomains() {
        val site = SiteSummary("wordpress.com:123", "Example", "https://example.wordpress.com", wordpressComId = 123)
        val media = WordPressPosts.forWordPressCom(site, "test-token", OkHttpClient(), userId = 1).mediaRepository()
        val video = MediaItem(1, MediaMetadata("Video"), "video.mp4", "video/mp4", sourceUrl = "https://video.wp.com/file.mp4")

        val noRedirect = mapOf("android-allow-cross-domain-redirect" to "0")
        assertEquals(noRedirect + ("Authorization" to "Bearer test-token"), videoFrameHeaders(video, media::mediaAuthorization))
        assertEquals(noRedirect, videoFrameHeaders(video.copy(sourceUrl = "https://example.org/file.mp4"), media::mediaAuthorization))
        assertTrue(videoFrameHeaders(video.copy(sourceUrl = "http://video.wp.com/file.mp4"), media::mediaAuthorization).isEmpty())
    }

    @Test
    fun loadsFilteredMediaFromTheAuthenticatedSiteWithPagingAndRawMetadata() = withSite { site, media ->
        site.enqueue(ok("[$image]").addHeader("X-WP-Total", "70"))

        val page = media.list(30, MediaKind.Image)

        val request = site.takeRequest()
        assertEquals("/blog/", request.requestUrl?.encodedPath)
        assertEquals("/wp/v2/media", request.requestUrl?.queryParameter("rest_route"))
        assertEquals("edit", request.requestUrl?.queryParameter("context"))
        assertEquals("30", request.requestUrl?.queryParameter("offset"))
        assertNull(request.requestUrl?.queryParameter("page"))
        assertEquals("image", request.requestUrl?.queryParameter("media_type"))
        assertEquals(Credentials.basic("writer", "testtoken"), request.getHeader("Authorization"))
        assertEquals(31, page.nextOffset)
        val item = page.items.single()
        assertEquals(MediaMetadata("Sun & sea", "A raw <em>caption</em>", "A beach", "Original description"), item.metadata)
        assertEquals("beach.jpg", item.fileName)
        assertEquals("https://cdn.example.org/beach-300.jpg", item.thumbnail)
        assertEquals(LocalDateTime.of(2026, 1, 2, 3, 4, 5), item.uploadedAt)
        assertEquals(1200, item.width)
        assertEquals(800, item.height)
    }

    @Test
    fun filtersDocumentsAcrossMimeGroupsWithoutRequiringNewerCoreArrayFilters() = withSite { site, media ->
        site.enqueue(ok("""[
            $image,
            {"id":8,"mime_type":"application/pdf","source_url":"https://example.org/guide.pdf"},
            {"id":9,"mime_type":"text/plain","source_url":"https://example.org/readme.txt"}
        ]""").addHeader("X-WP-Total", "4"))
        site.enqueue(ok("[$image]").addHeader("X-WP-Total", "4"))

        val page = media.list(0, MediaKind.Document)
        assertEquals(listOf("guide.pdf", "readme.txt"), page.items.map(MediaItem::fileName))
        assertNull(page.nextOffset)
        assertNull(site.takeRequest().requestUrl?.queryParameter("media_type"))
        assertEquals("3", site.takeRequest().requestUrl?.queryParameter("offset"))
    }

    @Test
    fun searchesFilenamesAcrossPagesWithoutMatchingTitlesAndReadsVideoDuration() = withSite { site, media ->
        site.enqueue(ok("[$image]").addHeader("X-WP-Total", "2"))
        site.enqueue(ok("""[{"id":8,"mime_type":"video/mp4","media_details":{"file":"2026/WP-Clip.mp4","length":8}}]""")
            .addHeader("X-WP-Total", "2"))

        val page = media.search(0, null, "wp-clip")

        assertEquals(listOf("WP-Clip.mp4"), page.items.map(MediaItem::fileName))
        assertEquals(8, page.items.single().durationSeconds)
        assertNull(page.nextOffset)
        assertEquals("0", site.takeRequest().requestUrl?.queryParameter("offset"))
        assertEquals("1", site.takeRequest().requestUrl?.queryParameter("offset"))
    }

    @Test
    fun matchesDocumentMetadataAcrossPagesWithoutReturningOtherKinds() = withSite { site, media ->
        site.enqueue(ok("""[
            {"id":7,"mime_type":"image/jpeg","title":{"raw":"Orchard photo"}}
        ]""").addHeader("X-WP-Total", "5"))
        site.enqueue(ok("""[
            {"id":8,"mime_type":"application/pdf","title":{"raw":"Orchard map"}},
            {"id":9,"mime_type":"text/plain","caption":{"raw":"The orchard in spring"}},
            {"id":10,"mime_type":"text/plain","description":{"raw":"Orchard planting instructions"}},
            {"id":11,"mime_type":"text/plain","title":{"raw":"Unrelated notes"}}
        ]""").addHeader("X-WP-Total", "5"))

        val page = media.search(0, MediaKind.Document, "ORCHARD")

        assertEquals(listOf(8L, 9L, 10L), page.items.map(MediaItem::id))
        assertNull(page.nextOffset)
        assertNull(site.takeRequest().requestUrl?.queryParameter("media_type"))
        assertEquals("1", site.takeRequest().requestUrl?.queryParameter("offset"))
    }

    @Test
    fun resumesTheRestCollectionAtItsShiftedOffsetAfterDeletion() = withSite { site, media ->
        fun response(ids: IntRange, total: Int) = ok(ids.joinToString(prefix = "[", postfix = "]") {
            """{"id":$it,"mime_type":"image/jpeg"}"""
        }).addHeader("X-WP-Total", total)
        site.enqueue(response(1..30, 31))
        site.enqueue(ok("""{"deleted":true}"""))
        site.enqueue(response(31..31, 30))
        val library = MediaLibraryViewModel(CoroutineScope(Dispatchers.Unconfined), Dispatchers.Unconfined)

        library.open(media)
        assertEquals("0", site.takeRequest().requestUrl?.queryParameter("offset"))
        library.select(library.state.items.last())
        library.delete()
        assertEquals("DELETE", site.takeRequest().method)
        library.loadMore()

        assertEquals("29", site.takeRequest().requestUrl?.queryParameter("offset"))
        assertEquals((1L..29).toList() + 31L, library.state.items.map(MediaItem::id))
        assertNull(library.state.nextOffset)
    }

    @Test
    fun editsRawMetadataUploadsMultipartAndPermanentlyDeletesTheSelectedAttachment() = withSite { site, media ->
        site.enqueue(ok("[$image]"))
        val before = media.list(0, null).items.single()
        site.takeRequest()
        val changes = MediaMetadata("Updated", "", "New alt", "Updated description")
        val updated = image.replace("Sun & sea", "Updated").replace("A raw <em>caption</em>", "")
            .replace("A beach", "New alt").replace("Original description", "Updated description")
        site.enqueue(ok(updated))
        site.enqueue(ok(updated).setResponseCode(201))
        site.enqueue(ok("""{"deleted":true}"""))

        assertEquals(changes, media.update(before, changes).metadata)
        val edit = site.takeRequest()
        assertEquals("POST", edit.method)
        assertEquals("/wp/v2/media/7", edit.requestUrl?.queryParameter("rest_route"))
        val payload = JSONObject(edit.body.readUtf8())
        assertEquals("Updated", payload.getString("title"))
        assertEquals("", payload.getString("caption"))
        assertEquals("New alt", payload.getString("alt_text"))
        assertEquals("Updated description", payload.getString("description"))
        assertEquals(325_000L, before.sizeBytes)

        assertEquals(7L, media.upload(MediaUpload("beach.jpg", "image/jpeg", { "test bytes".byteInputStream() }, 10)).id)
        val upload = site.takeRequest()
        assertEquals("POST", upload.method)
        assertEquals("/wp/v2/media", upload.requestUrl?.queryParameter("rest_route"))
        assertTrue(upload.getHeader("Content-Type")!!.startsWith("multipart/form-data;"))
        val multipart = upload.body.readUtf8()
        assertTrue(multipart.contains("""name="file"; filename="beach.jpg""""))
        assertTrue(multipart.contains("Content-Type: image/jpeg"))
        assertTrue(multipart.contains("test bytes"))

        media.delete(7)
        val delete = site.takeRequest()
        assertEquals("DELETE", delete.method)
        assertEquals("/wp/v2/media/7", delete.requestUrl?.queryParameter("rest_route"))
        assertEquals("true", delete.requestUrl?.queryParameter("force"))
    }

    @Test
    fun reportsServerFailuresWithoutFollowingAuthenticatedRedirects() = withSite { site, media ->
        site.enqueue(MockResponse().setResponseCode(302).addHeader("Location", site.url("/elsewhere")))
        assertEquals(302, assertThrows(WordPressRequestException::class.java) { media.delete(7) }.status)
        assertEquals(2, site.requestCount)

        site.enqueue(MockResponse().setResponseCode(403))
        assertEquals(403, assertThrows(WordPressRequestException::class.java) { media.list(0, null) }.status)
    }

    @Test
    fun usesTheSelectedWordPressComSiteRouteAndBearerSession() {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            assertEquals("public-api.wordpress.com", request.url.host)
            assertEquals("/wp/v2/sites/123/media", request.url.encodedPath)
            assertEquals("edit", request.url.queryParameter("context"))
            assertEquals("Bearer test-token", request.header("Authorization"))
            Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body("[$image]".toResponseBody())
                .build()
        }.build()
        val site = SiteSummary("wordpress.com:123", "Example", "https://example.wordpress.com", wordpressComId = 123)
        val media = WordPressPosts.forWordPressCom(site, "test-token", client, userId = 1).mediaRepository()

        assertEquals(7L, media.list(0, null).items.single().id)
    }

    private fun withSite(test: (MockWebServer, MediaRepository) -> Unit) {
        val certificate = HeldCertificate.Builder().addSubjectAlternativeName("localhost").build()
        val serverTls = HandshakeCertificates.Builder().heldCertificate(certificate).build()
        val clientTls = HandshakeCertificates.Builder().addTrustedCertificate(certificate.certificate).build()
        val client = OkHttpClient.Builder().sslSocketFactory(clientTls.sslSocketFactory(), clientTls.trustManager).build()
        MockWebServer().use { site ->
            site.useHttps(serverTls.sslSocketFactory(), false)
            site.enqueue(ok("""{"id":1}"""))
            val posts = WordPressPosts.connect(site.url("/blog/?rest_route=/").toString(), "writer", "test token", client)
            assertEquals("/wp/v2/users/me", site.takeRequest().requestUrl?.queryParameter("rest_route"))
            test(site, posts.mediaRepository())
        }
    }

    private fun ok(body: String): MockResponse = MockResponse().setBody(body)

    private val image = """{
        "id":7,"mime_type":"image/jpeg","source_url":"https://cdn.example.org/beach.jpg",
        "title":{"raw":"Sun & sea","rendered":"Sun &amp; sea"},
        "caption":{"raw":"A raw <em>caption</em>"},"alt_text":"A beach","date":"2026-01-02T03:04:05",
        "description":{"raw":"Original description"},
        "media_details":{"file":"2026/01/beach.jpg","width":1200,"height":800,"filesize":325000,
            "sizes":{"medium":{"source_url":"https://cdn.example.org/beach-300.jpg"}}}
    }""".trimIndent()
}
