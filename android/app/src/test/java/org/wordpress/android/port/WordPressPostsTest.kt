package org.wordpress.android.port

import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLHandshakeException
import okhttp3.Credentials
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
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
            val firstAttempt = listOf("/wp-json/wp/v2/users/me", "/wp-json/wp/v2/posts", "/wp-json/wp/v2/users/me")
            assertEquals(if (rejected) firstAttempt else firstAttempt + "/wp-json/wp/v2/posts", routes)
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
    fun parsesAndSavesPublishingOptionsWithMinimalDiff() {
        val writes = mutableListOf<JSONObject>()
        val richPost = """
            {
              "id": 9,
              "status": "draft",
              "title": {"raw": "My Post", "rendered": "My Post"},
              "content": {"raw": "<!-- wp:paragraph --><p>Body</p><!-- /wp:paragraph -->", "rendered": "<p>Body</p>"},
              "excerpt": {"raw": "Initial excerpt", "rendered": "<p>Initial excerpt</p>"},
              "slug": "my-post",
              "sticky": false,
              "format": "standard",
              "comment_status": "open",
              "ping_status": "open",
              "password": ""
            }
        """.trimIndent()
        val transport = transport { request ->
            if (request.method == "POST") {
                val buffer = Buffer()
                checkNotNull(request.body).writeTo(buffer)
                writes += JSONObject(buffer.readUtf8())
            }
            reply(request, 200, if (request.url.encodedPath.endsWith("/users/me")) """{"id":1}""" else richPost)
        }
        val posts = WordPressPosts.connect("https://example.org", "writer", "token", transport)
        val opened = posts.open(9)
        assertEquals("Initial excerpt", opened.excerpt)
        assertEquals("my-post", opened.slug)
        assertFalse(opened.sticky)

        val scheduledAt = java.time.Instant.parse("2027-01-15T14:30:00Z")
        posts.save(
            opened,
            opened.title,
            opened.body,
            PostSaveOptions(
                status = "future",
                dateGmt = scheduledAt,
                excerpt = "Updated excerpt",
                slug = "my-post",
                sticky = true,
                format = "quote",
                commentStatus = "closed",
                pingStatus = "open",
                password = "secret",
            ),
        )

        assertEquals(1, writes.size)
        val payload = writes.single()
        assertEquals("future", payload.getString("status"))
        assertEquals("2027-01-15T14:30:00", payload.getString("date_gmt"))
        assertEquals("Updated excerpt", payload.getString("excerpt"))
        assertFalse(payload.has("slug"))
        assertTrue(payload.getBoolean("sticky"))
        assertEquals("quote", payload.getString("format"))
        assertEquals("closed", payload.getString("comment_status"))
        assertFalse(payload.has("ping_status"))
        assertEquals("secret", payload.getString("password"))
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
    fun distinguishesDisabledRestFromWordPressPermissionErrors() {
        val disabled = transport { request -> reply(request, 403, """{"code":"rest_disabled"}""") }
        assertEquals(
            "This site's WordPress REST API is disabled. Enable it to connect; XML-RPC-only sites aren't supported.",
            assertThrows(SiteSignInException::class.java) {
                WordPressPosts.connect("https://example.org", "writer", "token", disabled)
            }.message,
        )

        for ((status, code) in listOf(401 to "incorrect_password", 403 to "rest_forbidden_context")) {
            val rejected = transport { request -> reply(request, status, """{"code":"$code"}""") }
            assertEquals(status, assertThrows(WordPressRequestException::class.java) {
                WordPressPosts.connect("https://example.org", "writer", "token", rejected)
            }.status)
        }
    }

    @Test
    fun distinguishesMissingWordPressRestFromMissingSignInRoute() {
        for (status in listOf(200, 404)) {
            val nonWordPress = transport { request -> reply(request, status, "<html>A regular website</html>") }
            assertEquals(
                "This address didn't return a WordPress REST API. Check that it points to a WordPress site with REST enabled.",
                assertThrows(SiteSignInException::class.java) {
                    WordPressPosts.connect("https://example.org", "writer", "token", nonWordPress)
                }.message,
            )
        }
        val noSignInRoute = transport { request ->
            val body = if (request.url.queryParameter("rest_route") == null) {
                """{"code":"rest_no_route"}"""
            } else {
                "<html>Not found</html>"
            }
            reply(request, 404, body)
        }
        assertEquals(
            "The site's WordPress REST API does not provide the sign-in endpoint.",
            assertThrows(SiteSignInException::class.java) {
                WordPressPosts.connect("https://example.org", "writer", "token", noSignInRoute)
            }.message,
        )
    }

    @Test
    fun distinguishesDnsTimeoutConnectionAndTlsFailures() {
        for ((failure, message) in listOf(
            UnknownHostException() to "The site's hostname could not be found. Check the site address.",
            SocketTimeoutException() to "The connection to the site timed out. Try again.",
            ConnectException() to "Couldn't reach the site. Check the address and your connection.",
            SSLHandshakeException("test") to "Couldn't establish a secure connection to the site. Check its HTTPS certificate.",
        )) {
            assertEquals(message, assertThrows(SiteSignInException::class.java) {
                WordPressPosts.connect("https://example.org", "writer", "token", transport { throw failure })
            }.message)
        }
    }

    @Test
    fun restoresTheDiscoveredRestRootAndCredentialsWithoutProbingForItAgain() {
        val requests = mutableListOf<Request>()
        val transport = transport { request ->
            requests += request
            reply(request, 200, "[]")
        }

        val credentials = SelfHostedCredentials("https://example.org/blog/?rest_route=/", "writer", "abcd efgh")
        val posts = WordPressPosts.restore(credentials, transport)
        assertTrue(requests.isEmpty())

        posts.list(1)
        val request = requests.single()
        assertEquals("/blog/", request.url.encodedPath)
        assertEquals("/wp/v2/posts", request.url.queryParameter("rest_route"))
        assertEquals(Credentials.basic("writer", "abcdefgh"), request.header("Authorization"))
    }

    @Test
    fun creatingPostSendsExplicitOpenDiscussionSettings() {
        val writes = mutableListOf<JSONObject>()
        val transport = transport { request ->
            if (request.method == "POST") {
                val buffer = Buffer()
                checkNotNull(request.body).writeTo(buffer)
                writes += JSONObject(buffer.readUtf8())
            }
            val response = if (request.url.encodedPath.endsWith("/users/me")) """{"id":1}""" else draft
            reply(request, 200, response)
        }
        val posts = WordPressPosts.connect("https://example.org/wp-json", "writer", "token", transport)
        posts.save(
            previous = null,
            title = "Discussion post",
            body = "Hello",
            options = PostSaveOptions(status = "draft", commentStatus = "open", pingStatus = "open"),
        )

        assertEquals(1, writes.size)
        assertEquals("open", writes[0].getString("comment_status"))
        assertEquals("open", writes[0].getString("ping_status"))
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

    @Test
    fun normalizesSiteIdentityAcrossRestRootFormatsButDistinguishesSubdirectories() {
        val transport = transport { request -> reply(request, 200, """{"id":1}""") }
        val addresses = listOf(
            "EXAMPLE.org/blog",
            "https://example.org/blog/wp-json/",
            "https://example.org/blog/?rest_route=/",
            "https://example.org/blog/index.php?rest_route=/",
        )

        assertTrue(addresses.all {
            WordPressPosts.connect(it, "writer", "token", transport).siteAddress == "https://example.org/blog/"
        })
        assertEquals(
            "https://example.org/another/",
            WordPressPosts.connect("example.org/another", "writer", "token", transport).siteAddress,
        )
    }

    @Test
    fun preservesExplicitIndexPhpForApiRequestsButNotAsThePublicSiteAddress() {
        val transport = transport { request ->
            assertEquals("/index.php", request.url.encodedPath)
            assertEquals("/wp/v2/users/me", request.url.queryParameter("rest_route"))
            reply(request, 200, """{"id":1}""")
        }
        val posts = WordPressPosts.connect("example.org/index.php?rest_route=/", "writer", "token", transport)
        assertEquals("https://example.org/", posts.siteAddress)
    }

    @Test
    fun readsSiteSettingsAndOnlySavesChangedFields() {
        val requests = mutableListOf<Request>()
        val transport = transport { request ->
            requests += request
            when (request.url.queryParameter("rest_route")) {
                "/wp/v2/users/me" -> reply(request, 200, """{"id":1}""")
                "/wp/v2/settings" -> reply(request, 200, if (request.method == "GET") {
                    """{"title":"My site","description":"Old tagline"}"""
                } else {
                    """{"title":"My site","description":""}"""
                })
                else -> error("Unexpected route: ${request.url}")
            }
        }
        val posts = WordPressPosts.connect("example.org/blog/?rest_route=/", "writer", "token", transport)
        val settings = posts.settings()
        assertEquals(SiteSettings("My site", "Old tagline"), settings)
        assertEquals(settings, posts.saveSettings(settings, settings))
        val updated = settings.copy(tagline = "")
        assertEquals(updated, posts.saveSettings(settings, updated))
        assertEquals(listOf("GET", "GET", "POST"), requests.map { it.method })
        val body = requestBody(requests.last())
        assertEquals(setOf("description"), body.keys().asSequence().toSet())
        assertEquals("", body.getString("description"))
    }

    @Test
    fun readsAndUpdatesTheAuthenticatedAccountWithoutSendingUsername() {
        val requests = mutableListOf<Request>()
        val transport = transport { request ->
            requests += request
            assertEquals("/wp-json/wp/v2/users/me", request.url.encodedPath)
            assertEquals("edit", request.url.queryParameter("context"))
            assertEquals(Credentials.basic("writer", "token"), request.header("Authorization"))
            reply(request, 200, if (request.method == "GET") {
                """{"id":1,"username":"writer","name":"Writer","email":"writer@example.org"}"""
            } else {
                """{"id":1,"username":"writer","name":"New Name","email":"writer@example.org"}"""
            })
        }
        val posts = WordPressPosts.connect("example.org", "writer", "token", transport)
        val account = posts.account()
        assertEquals(SiteAccount("writer", "Writer", "writer@example.org"), account)
        val updated = account.copy(displayName = "New Name")
        assertEquals(updated, posts.saveAccount(account, updated))
        assertEquals(listOf("GET", "GET", "POST"), requests.map { it.method })
        val body = requestBody(requests.last())
        assertEquals(setOf("name"), body.keys().asSequence().toSet())
        assertEquals("New Name", body.getString("name"))
    }

    @Test
    fun keepsEmailSignInAuthenticatedAfterChangingAccountEmail() {
        val oldEmail = "writer@example.org"
        val newEmail = "new@example.org"
        var email = oldEmail
        var signedIn = false
        val transport = transport { request ->
            val authorization = Credentials.basic(if (signedIn) "writer" else oldEmail, "token")
            assertEquals(authorization, request.header("Authorization"))
            signedIn = true
            when (request.url.encodedPath) {
                "/wp-json/wp/v2/users/me" -> {
                    if (request.method == "POST") email = requestBody(request).getString("email")
                    reply(request, 200, """{"id":1,"username":"writer","name":"Writer","email":"$email"}""")
                }
                "/wp-json/wp/v2/posts" -> reply(request, 200, "[]")
                else -> error("Unexpected route: ${request.url}")
            }
        }
        val posts = WordPressPosts.connect("example.org", oldEmail, "token", transport)
        val account = posts.account()
        assertEquals(newEmail, posts.saveAccount(account, account.copy(email = newEmail)).email)
        assertTrue(posts.list(1).posts.isEmpty())
        val restored = WordPressPosts.restore(posts.credentials("token"), transport)
        assertEquals(posts.siteAddress, restored.siteAddress)
        assertTrue(restored.list(1).posts.isEmpty())
    }

    @Test
    fun onlyDefinitiveSettingsDenialsHideSiteSettingsAndAccountRemainsAvailable() {
        for ((status, canManage) in listOf(200 to true, 403 to false, 404 to false, 503 to true)) {
            val transport = transport { request ->
                when (request.url.encodedPath) {
                    "/wp-json/wp/v2/users/me" ->
                        reply(request, 200, """{"id":1,"username":"writer","name":"Writer","email":"writer@example.org"}""")
                    "/wp-json/wp/v2/settings" -> {
                        assertEquals("title", request.url.queryParameter("_fields"))
                        reply(request, status, """{"title":"My site"}""")
                    }
                    "/wp-json/" -> {
                        assertEquals("name", request.url.queryParameter("_fields"))
                        reply(request, 200, """{"name":"Alpha"}""")
                    }
                    else -> error("Unexpected route: ${request.url}")
                }
            }
            val posts = WordPressPosts.connect("example.org", "writer", "token", transport)
            assertEquals(SiteMetadata(if (status == 200) "My site" else "Alpha", canManage), posts.siteMetadata())
            assertEquals("writer", posts.account().username)
        }
    }

    @Test
    fun retriesAnInterruptedSettingsReadOnAReusedTlsConnectionButNotAWrite() {
        val localhost = HeldCertificate.Builder().addSubjectAlternativeName("localhost").build()
        val serverCertificates = HandshakeCertificates.Builder().heldCertificate(localhost).build()
        val clientCertificates = HandshakeCertificates.Builder().addTrustedCertificate(localhost.certificate).build()
        val transport = OkHttpClient.Builder()
            .sslSocketFactory(clientCertificates.sslSocketFactory(), clientCertificates.trustManager)
            .build()
        MockWebServer().use { site ->
            site.useHttps(serverCertificates.sslSocketFactory(), false)
            site.enqueue(MockResponse().setBody("""{"id":1}"""))
            site.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
            site.enqueue(MockResponse().setBody("""{"title":"Alpha","description":"A site"}"""))
            site.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
            val posts = WordPressPosts.connect(site.url("/").toString(), "writer", "token", transport)

            val settings = posts.settings()
            assertEquals(SiteSettings("Alpha", "A site"), settings)
            assertThrows(IOException::class.java) {
                posts.saveSettings(settings, settings.copy(title = "Beta"))
            }
            assertEquals(4, site.requestCount)
            val requests = List(4) { site.takeRequest() }
            assertEquals(listOf(0, 1, 0, 1), requests.map { it.sequenceNumber })
            assertEquals(listOf("GET", "GET", "GET", "POST"), requests.map { it.method })
        }
    }

    private fun requestBody(request: Request): JSONObject {
        val buffer = Buffer()
        checkNotNull(request.body).writeTo(buffer)
        return JSONObject(buffer.readUtf8())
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
