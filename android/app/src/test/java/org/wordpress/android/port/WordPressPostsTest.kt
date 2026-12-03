package org.wordpress.android.port

import okhttp3.Credentials
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class WordPressPostsTest {
    @Test
    fun verifiesSessionAndLoadsPageAndRawPost() {
        val requests = mutableListOf<Request>()
        val listedDraft = JSONObject(draft).apply {
            getJSONObject("title").remove("raw")
            getJSONObject("content").remove("raw")
        }
        val transport = transport { request ->
            requests += request
            when (request.url.encodedPath) {
                "/blog/wp-json/wp/v2/users/me" -> reply(request, 200, """{"id":1}""")
                "/blog/wp-json/wp/v2/posts" -> reply(request, 200, "[$listedDraft]", pages = "3")
                "/blog/wp-json/wp/v2/posts/7" -> reply(request, 200, draft)
                else -> error("Unexpected route: ${request.url}")
            }
        }
        val posts = WordPressPosts.connect("example.org/blog", "writer", "abcd efgh", transport)

        val page = posts.list(2)
        assertTrue(page.hasMore)
        assertEquals(listOf(7L), page.posts.map(Post::id))
        assertEquals("2", requests[1].url.queryParameter("page"))
        assertEquals("any", requests[1].url.queryParameter("status"))
        assertEquals("view", requests[1].url.queryParameter("context"))
        val opened = posts.open(7)
        assertEquals("Draft & preview", opened.title)
        assertTrue(opened.isEditable)
        assertEquals("Draft &amp; preview", page.posts.single().displayTitle)
        assertEquals("<!-- wp:paragraph --><p>Hello</p><!-- /wp:paragraph -->", opened.body)
        assertEquals("<p>Hello</p>", page.posts.single().preview)
        assertTrue(requests.all {
            it.url.isHttps && it.url.host == "example.org" &&
                it.header("Authorization") == Credentials.basic("writer", "abcdefgh")
        })
    }

    @Test
    fun opensRenderedReadOnlyPostWhenEditContextIsForbidden() {
        for (status in listOf(401, 403)) {
            val contexts = mutableListOf<String?>()
            val transport = transport { request ->
                if (request.url.encodedPath.endsWith("/users/me")) {
                    reply(request, 200, """{"id":1}""")
                } else {
                    val context = request.url.queryParameter("context")
                    contexts += context
                    when (context) {
                        "edit" -> reply(request, status, "")
                        "view" -> reply(request, 200, """
                            {"id":7,"status":"publish","title":{"rendered":"Public post"},
                            "content":{"rendered":"<p>Public content</p>"}}
                        """.trimIndent())
                        else -> error("Unexpected context: $context")
                    }
                }
            }
            val post = WordPressPosts.connect("https://example.org", "writer", "token", transport).open(7)

            assertEquals(listOf("edit", "view"), contexts)
            assertFalse(post.isEditable)
            assertEquals("Public post", post.displayTitle)
            assertEquals("<p>Public content</p>", post.preview)
        }
    }

    @Test
    fun distinguishesCredentialRejectionFromOtherClientErrors() {
        fun forbiddenStatus(status: Int) =
            """{"code":"rest_invalid_param","data":{"details":{"status":{"code":"rest_forbidden_status","data":{"status":$status}}}}}"""

        for ((status, body, rejected) in listOf(
            Triple(400, """{"code":"incorrect_password"}""", true),
            Triple(401, """{"code":"incorrect_password"}""", true),
            Triple(400, forbiddenStatus(401), true),
            Triple(400, forbiddenStatus(403), false),
            Triple(400, """{"code":"rest_invalid_param"}""", false),
            Triple(400, "Bad Request", false),
            Triple(403, """{"code":"rest_forbidden"}""", false),
        )) {
            val transport = transport { request ->
                if (request.url.encodedPath.endsWith("/users/me")) {
                    reply(request, 200, """{"id":1}""")
                } else {
                    reply(request, status, body)
                }
            }
            val posts = WordPressPosts.connect("https://example.org", "writer", "token", transport)
            val error = assertThrows(WordPressRequestException::class.java) { posts.list(1) }
            assertEquals(status, error.status)
            assertEquals(rejected, error.credentialsRejected)
        }
    }

    @Test
    fun checksCurrentUserWhenWordPress56OmitsStatusErrorDetails() {
        for ((userStatus, userResponse, rejected) in listOf(
            Triple(401, """{"code":"rest_not_logged_in"}""", true),
            Triple(200, """{"id":1}""", false),
            Triple(403, """{"code":"rest_forbidden"}""", false),
            Triple(503, "", false),
        )) {
            val routes = mutableListOf<String>()
            val transport = transport { request ->
                val route = request.url.encodedPath
                routes += route
                when (route) {
                    "/wp-json/wp/v2/users/me" -> if (routes.size == 1) {
                        reply(request, 200, """{"id":1}""")
                    } else {
                        reply(request, userStatus, userResponse)
                    }
                    "/wp-json/wp/v2/posts" -> reply(
                        request,
                        400,
                        """{"code":"rest_invalid_param","data":{"status":400,"params":{"status":"Status is forbidden."}}}""",
                    )
                    else -> error("Unexpected route: $route")
                }
            }
            val posts = WordPressPosts.connect("https://example.org", "writer", "token", transport)
            val error = assertThrows(WordPressRequestException::class.java) { posts.list(1) }
            assertEquals(400, error.status)
            assertEquals(rejected, error.credentialsRejected)
            assertEquals(listOf("/wp-json/wp/v2/users/me", "/wp-json/wp/v2/posts", "/wp-json/wp/v2/users/me"), routes)
        }
    }

    @Test
    fun createsDraftPreservesStatusOnEditAndPublishesOnlyWhenRequested() {
        val writes = mutableListOf<Pair<String, JSONObject>>()
        val transport = transport { request ->
            if (request.method == "GET") {
                reply(request, 200, """{"id":1}""")
            } else {
                val buffer = Buffer()
                checkNotNull(request.body).writeTo(buffer)
                writes += request.url.encodedPath to JSONObject(buffer.readUtf8())
                reply(request, 200, draft)
            }
        }
        val posts = WordPressPosts.connect("https://example.org/wp-json", "writer", "token", transport)
        val previous = Post(7, "First", "Original body")
        posts.save(null, "First", "Original body", null)
        posts.save(previous, "Edited", "<!-- wp:paragraph --><p>Changed</p><!-- /wp:paragraph -->", null)
        posts.save(previous, "Edited", "Changed", "publish")

        assertEquals("/wp-json/wp/v2/posts", writes[0].first)
        assertEquals("draft", writes[0].second.getString("status"))
        assertFalse(writes[0].second.has("date_gmt"))
        assertEquals("/wp-json/wp/v2/posts/7", writes[1].first)
        assertFalse(writes[1].second.has("status"))
        assertFalse(writes[1].second.has("date_gmt"))
        assertEquals("Edited", writes[1].second.getString("title"))
        assertEquals("<!-- wp:paragraph --><p>Changed</p><!-- /wp:paragraph -->", writes[1].second.getString("content"))
        assertEquals("publish", writes[2].second.getString("status"))
        assertTrue(writes[2].second.has("date_gmt"))
        assertTrue(writes[2].second.isNull("date_gmt"))
    }

    @Test
    fun publishingPreservesPastDateButResetsFutureAndFloatingDates() {
        val writes = mutableListOf<JSONObject>()
        val fixtures = listOf("2000-01-01T12:00:00", "2999-01-01T12:00:00", JSONObject.NULL)
        var currentDate: Any = fixtures.first()
        val transport = transport { request ->
            if (request.method == "POST") {
                val buffer = Buffer()
                checkNotNull(request.body).writeTo(buffer)
                writes += JSONObject(buffer.readUtf8())
            }
            val response = if (request.url.encodedPath.endsWith("/users/me")) {
                """{"id":1}"""
            } else {
                JSONObject(draft).put("date_gmt", currentDate).toString()
            }
            reply(request, 200, response)
        }
        val posts = WordPressPosts.connect("https://example.org", "writer", "token", transport)
        for (date in fixtures) {
            currentDate = date
            val previous = posts.open(7)
            posts.save(previous, previous.title, previous.body, "publish")
        }

        assertEquals(listOf("publish", "publish", "publish"), writes.map { it.getString("status") })
        assertFalse(writes[0].has("date_gmt"))
        for (params in writes.drop(1)) {
            assertTrue(params.has("date_gmt"))
            assertTrue(params.isNull("date_gmt"))
        }
    }

    @Test
    fun editingOnlyTitleDoesNotResendTheOldBodyAndEmptyEditsAreIncluded() {
        val writes = mutableListOf<JSONObject>()
        val transport = transport { request ->
            if (request.method == "POST") {
                val buffer = Buffer()
                checkNotNull(request.body).writeTo(buffer)
                writes += JSONObject(buffer.readUtf8())
            }
            reply(request, 200, if (request.url.encodedPath.endsWith("/users/me")) """{"id":1}""" else draft)
        }
        val posts = WordPressPosts.connect("https://example.org", "writer", "token", transport)
        val previous = posts.open(7)

        posts.save(previous, "New title", previous.body, null)
        posts.save(previous, previous.title, "", null)
        posts.save(previous, previous.title, previous.body, null)

        assertEquals(2, writes.size)
        assertEquals("New title", writes[0].getString("title"))
        assertFalse(writes[0].has("content"))
        assertFalse(writes[1].has("title"))
        assertEquals("", writes[1].getString("content"))
    }

    @Test
    fun fallsBackToQueryStyleRestRootForSubdirectorySite() {
        val routes = mutableListOf<String?>()
        val transport = transport { request ->
            val route = request.url.queryParameter("rest_route")
            routes += route
            when (route) {
                null -> reply(request, 404, "")
                "/wp/v2/users/me" -> reply(request, 200, """{"id":1}""")
                "/wp/v2/posts" -> reply(request, 200, "[]")
                else -> error("Unexpected route: $route")
            }
        }
        val posts = WordPressPosts.connect("https://example.org/blog/", "writer", "token", transport)

        assertFalse(posts.list(1).hasMore)
        assertEquals(listOf(null, "/wp/v2/users/me", "/wp/v2/posts"), routes)
    }

    @Test
    fun refusesHttpAndDoesNotFollowRedirectWithCredentials() {
        assertThrows(IllegalArgumentException::class.java) {
            WordPressPosts.connect("http://example.org", "writer", "token")
        }
        val localhost = HeldCertificate.Builder().addSubjectAlternativeName("localhost").build()
        val serverCertificates = HandshakeCertificates.Builder().heldCertificate(localhost).build()
        val clientCertificates = HandshakeCertificates.Builder().addTrustedCertificate(localhost.certificate).build()
        val transport = OkHttpClient.Builder()
            .sslSocketFactory(clientCertificates.sslSocketFactory(), clientCertificates.trustManager)
            .build()
        MockWebServer().use { site ->
            site.useHttps(serverCertificates.sslSocketFactory(), false)
            MockWebServer().use { otherOrigin ->
                otherOrigin.useHttps(serverCertificates.sslSocketFactory(), false)
                otherOrigin.enqueue(MockResponse().setBody("""{"id":1}"""))
                site.enqueue(MockResponse().setResponseCode(301).addHeader("Location", otherOrigin.url("/")))

                assertEquals(301, assertThrows(WordPressRequestException::class.java) {
                    WordPressPosts.connect(site.url("/").toString(), "writer", "token", transport)
                }.status)
                assertEquals(1, site.requestCount)
                assertEquals(0, otherOrigin.requestCount)
            }
        }
    }

    private fun transport(reply: (Request) -> Response): OkHttpClient =
        OkHttpClient.Builder().addInterceptor { reply(it.request()) }.build()

    private fun reply(request: Request, status: Int, json: String, pages: String = "1"): Response =
        Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(status)
            .message(status.toString())
            .header("X-WP-TotalPages", pages)
            .body(json.toResponseBody())
            .build()

    private val draft = """
        {
          "id":7,
          "status":"draft",
          "title":{"raw":"Draft & preview","rendered":"Draft &amp; preview"},
          "content":{"raw":"<!-- wp:paragraph --><p>Hello</p><!-- /wp:paragraph -->","rendered":"<p>Hello</p>"}
        }
    """.trimIndent()
}
