package org.wordpress.android.port

import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test

class WordPressComOAuthTest {
    private val redirect = "https://app.example.org/oauth2-callback"

    @Test
    fun authorizesInBrowserWithGlobalScopeAndUniqueState() {
        val first = WordPressComOAuth.newState()
        val second = WordPressComOAuth.newState()
        val oauth = oauth()
        val url = oauth.authorizationUrl(first)

        assertNotEquals(first, second)
        assertEquals(43, first.length)
        assertEquals("public-api.wordpress.com", url.host)
        assertEquals("/oauth2/authorize", url.encodedPath)
        assertEquals("preview-id", url.queryParameter("client_id"))
        assertEquals(redirect, url.queryParameter("redirect_uri"))
        assertEquals("code", url.queryParameter("response_type"))
        assertEquals("global", url.queryParameter("scope"))
        assertEquals(first, url.queryParameter("state"))
        assertNull(url.queryParameter("client_secret"))
        assertFalse(WordPressComOAuth("", "", "").isConfigured)
    }

    @Test
    fun rejectsUnexpectedOriginsAndStatesAndHandlesDenial() {
        val oauth = oauth()
        val callback = oauth.callback("$redirect?state=expected&code=a%2Bb", "expected")
        assertEquals("a+b", (callback as WordPressComOAuth.Callback.Code).value)
        assertSame(WordPressComOAuth.Callback.Denied, oauth.callback("$redirect?state=expected&error=access_denied", "expected"))
        assertSame(WordPressComOAuth.Callback.Invalid, oauth.callback("$redirect?state=expected&code=a&code=b", "expected"))
        assertSame(WordPressComOAuth.Callback.Invalid, oauth.callback("$redirect?state=expected&code=a&error=access_denied", "expected"))
        assertNull(oauth.callback("$redirect?state=wrong&code=a", "expected"))
        assertNull(oauth.callback("$redirect?state=expected&state=expected&code=a", "expected"))
        assertNull(oauth.callback("$redirect?code=a", "expected"))
        assertNull(oauth.callback("$redirect-extra?state=expected&code=a", "expected"))
        assertNull(oauth.callback("$redirect?state=expected&code=a#fragment", "expected"))
        assertNull(oauth.callback("http://app.example.org/oauth2-callback?state=expected&code=a", "expected"))
        assertNull(oauth.callback("https://other.example.org/oauth2-callback?state=expected&code=a", "expected"))
    }

    @Test
    fun exchangesCodeAndUsesBearerOnlyAtTheWordPressComApi() {
        val requests = mutableListOf<Request>()
        val oauth = oauth { request ->
            requests += request
            when (request.url.encodedPath) {
                "/oauth2/token" -> reply(request, 200, """{"access_token":"preview-token"}""")
                "/rest/v1.1/me/sites" -> reply(request, 200, """
                    {"sites":[
                        {"ID":123,"name":"Primary site","URL":"https://site.example.org"},
                        {"ID":789,"name":"","URL":"https://other.example.org"}
                    ]}
                """.trimIndent())
                "/wp/v2/sites/123/posts" -> reply(request, 200, "[]")
                else -> error("Unexpected route")
            }
        }

        val token = oauth.exchange("code+value")
        val sites = oauth.sites(token)
        assertEquals(listOf(123L, 789L), sites.map(SiteSummary::wordpressComId))
        assertEquals("Primary site", sites[0].label)
        assertEquals("https://other.example.org", sites[1].label)
        assertEquals(emptyList<Post>(), oauth.posts(sites.first(), token).list(1).posts)
        assertEquals("POST", requests[0].method)
        val form = Buffer().also { requests[0].body!!.writeTo(it) }.readUtf8()
        assertEquals(
            "grant_type=authorization_code&client_id=preview-id&client_secret=preview-secret" +
                "&redirect_uri=https%3A%2F%2Fapp.example.org%2Foauth2-callback&code=code%2Bvalue",
            form,
        )
        assertEquals("all", requests[1].url.queryParameter("site_visibility"))
        assertEquals("1", requests[2].url.queryParameter("page"))
        assertNull(requests[0].header("Authorization"))
        assertEquals(listOf("Bearer preview-token", "Bearer preview-token"), requests.drop(1).map { it.header("Authorization") })
        assertEquals(setOf("https://public-api.wordpress.com"), requests.map { "${it.url.scheme}://${it.url.host}" }.toSet())
    }

    @Test
    fun offlineEditsAreScopedToTheAuthenticatedAccountAndSite() {
        val oauth = oauth { request ->
            assertEquals("/rest/v1.1/me", request.url.encodedPath)
            when (request.header("Authorization")) {
                "Bearer writer-one" -> reply(request, 200, """{"ID":11}""")
                "Bearer writer-two" -> reply(request, 200, """{"ID":12}""")
                else -> error("Unexpected account")
            }
        }
        val site = SiteSummary("wordpress.com:42", "Shared site", "https://shared.example.org", wordpressComId = 42)
        assertEquals("wordpress.com:42:user:11", oauth.posts(site, "writer-one", oauth.userId("writer-one")).offlineEditsKey)
        assertEquals("wordpress.com:42:user:12", oauth.posts(site, "writer-two", oauth.userId("writer-two")).offlineEditsKey)
    }

    @Test
    fun requestsAllPostStatusesOnlyForSitesWithEditingRights() {
        val requests = mutableListOf<Request>()
        val oauth = oauth { request ->
            requests += request
            when (request.url.encodedPath) {
                "/rest/v1.1/me/sites" -> reply(request, 200, """
                    {"sites":[
                        {"ID":1,"URL":"https://writer.example.org","capabilities":{"edit_posts":true}},
                        {"ID":2,"URL":"https://viewer.example.org","capabilities":{"edit_posts":false}},
                        {"ID":3,"URL":"https://unknown.example.org"}
                    ]}
                """.trimIndent())
                "/wp/v2/sites/1/posts" -> reply(request, 200, "[]")
                "/wp/v2/sites/2/posts", "/wp/v2/sites/3/posts" -> {
                    if (request.url.queryParameter("status") == "publish") reply(request, 200, """
                        [{"id":7,"status":"publish","title":{"rendered":"Public post"},"content":{"rendered":"Hello"}}]
                    """.trimIndent()) else reply(request, 403, "")
                }
                else -> error("Unexpected route")
            }
        }

        val sites = oauth.sites("preview-token")
        val pages = sites.map { oauth.posts(it, "preview-token").list(1) }
        assertEquals(listOf("any", "future", "publish", "publish"), requests.drop(1).map { it.url.queryParameter("status") })
        assertEquals("Public post", pages[1].posts.single().displayTitle)
        assertFalse(pages[1].posts.single().isEditable)
    }

    @Test
    fun requestsActiveSitesAndSkipsDeletedEntries() {
        val oauth = oauth { request ->
            assertEquals("/rest/v1.1/me/sites", request.url.encodedPath)
            assertEquals("active", request.url.queryParameter("site_activity"))
            reply(request, 200, """
                {"sites":[
                    {"ID":1,"URL":"https://active.example.org","is_deleted":false},
                    {"ID":2,"is_deleted":true},
                    {"ID":3,"is_deleted":1},
                    {"ID":4,"URL":"https://other.example.org"}
                ]}
            """.trimIndent())
        }

        assertEquals(listOf(1L, 4L), oauth.sites("preview-token").map(SiteSummary::wordpressComId))
    }

    @Test
    fun reportsRedirectAndUnauthorizedResponsesAsFailures() {
        val oauth = oauth { request ->
            if (request.method == "POST") reply(request, 302, """{"access_token":"not-a-success"}""")
            else reply(request, 401, """{"error":"authorization_required"}""")
        }
        assertEquals(302, assertThrows(WordPressComAuthException::class.java) { oauth.exchange("code") }.status)
        assertEquals(401, assertThrows(WordPressComAuthException::class.java) { oauth.sites("preview-token") }.status)
    }

    @Test
    fun distinguishesRejectedTokensFromPermissionErrors() {
        val site = SiteSummary.wordpressCom(1, "Site", "https://example.org", canEditPosts = false)
        for ((status, body, rejected) in listOf(
            Triple(400, """{"error":"invalid_token"}""", true),
            Triple(401, """{"code":"oauth2_invalid_token"}""", true),
            Triple(403, """{"code":"unauthorized"}""", false),
        )) {
            val oauth = oauth { request -> reply(request, status, body) }
            val sitesError = assertThrows(WordPressComAuthException::class.java) { oauth.sites("preview-token") }
            val postsError = assertThrows(WordPressRequestException::class.java) { oauth.posts(site, "preview-token").list(1) }
            assertEquals(rejected, sitesError.credentialsRejected)
            assertEquals(rejected, postsError.credentialsRejected)
        }
    }

    private fun oauth(respond: (Request) -> Response = { error("Unexpected request") }): WordPressComOAuth {
        val client = OkHttpClient.Builder().addInterceptor { respond(it.request()) }.build()
        return WordPressComOAuth("preview-id", "preview-secret", redirect, client)
    }

    private fun reply(request: Request, status: Int, body: String) = Response.Builder()
        .request(request).protocol(Protocol.HTTP_1_1).code(status).message("fixture").body(body.toResponseBody()).build()
}
