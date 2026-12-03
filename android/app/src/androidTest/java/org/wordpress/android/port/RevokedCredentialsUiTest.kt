package org.wordpress.android.port

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import java.io.IOException
import java.net.UnknownHostException
import java.util.concurrent.atomic.AtomicBoolean
import okhttp3.Credentials
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONObject
import org.junit.After
import org.junit.Rule
import org.junit.Test

class RevokedCredentialsUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val selfHostedSession get() = SelfHostedSessionStore(compose.activity.application)
    private val revoked = AtomicBoolean()
    private val offline = AtomicBoolean()
    private val transport = OkHttpClient.Builder().addInterceptor { chain ->
        if (offline.get()) throw IOException("Test connection is offline")
        val request = chain.request()
        val oldPassword = request.header("Authorization") == Credentials.basic("writer", "oldpassword")
        val rejected = revoked.get() && oldPassword
        val scheduled = request.url.queryParameter("status") == "future"
        val (status, body) = when (request.url.encodedPath) {
            "/wp-json/wp/v2/users/me" -> 200 to """{"id":1}"""
            "/wp-json/wp/v2/posts" -> if (rejected) {
                400 to """{"code":"rest_invalid_param","data":{"details":{"status":{"code":"rest_forbidden_status","data":{"status":401}}}}}"""
            } else if (scheduled) {
                200 to "[]"
            } else {
                val title = if (oldPassword) "Cached post" else "Fresh post"
                200 to """[{"id":1,"status":"publish","title":{"rendered":"$title"},"content":{"rendered":"Hello"}}]"""
            }
            "/wp-json/wp/v2/posts/1" -> if (request.method == "POST") {
                val payload = JSONObject(Buffer().also { checkNotNull(request.body).writeTo(it) }.readUtf8())
                check(!payload.getBoolean("sticky") && payload.getString("password") == "post-password")
                400 to """{"code":"rest_invalid_field","message":"A sticky post can not be password protected.","data":{"status":400}}"""
            } else {
                200 to """{"id":1,"status":"pending","sticky":true,"title":{"raw":"Cached post","rendered":"Cached post"},"content":{"raw":"Hello","rendered":"Hello"}}"""
            }
            else -> error("Unexpected route: ${request.url}")
        }
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
            .code(status).message(status.toString()).header("X-WP-TotalPages", if (scheduled) "0" else "2")
            .body(body.toResponseBody()).build()
    }.build()

    @After
    fun clearSelfHostedSession() = selfHostedSession.clear()

    @Test
    fun selfHostedSignInShowsDistinctFailuresAndClearsTheOldError() {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val (status, body) = when (request.url.host) {
                "rest-disabled.test" -> 403 to """{"code":"rest_disabled"}"""
                "not-wordpress.test" -> 404 to "<html>Not found</html>"
                "unreachable.test" -> throw UnknownHostException()
                else -> error("Unexpected request: ${request.url}")
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(status).message(status.toString()).body(body.toResponseBody()).build()
        }.build()
        val activity = compose.activity
        selfHostedSession.clear()
        val factory = viewModelFactory {
            initializer {
                PostingViewModel(activity.application, WordPressComOAuth("", "", "")) { site, username, password ->
                    WordPressPosts.connect(site, username, password, client)
                }
            }
        }
        val notifications = ViewModelProvider(activity)[NotificationsViewModel::class]
        compose.setContent { WordPressApp(ViewModelProvider(activity, factory)[PostingViewModel::class], notifications) {} }
        field("Username").performTextReplacement("test-user")
        field("Application password").performTextReplacement("not-a-real-password")

        val disabled = "This site's WordPress REST API is disabled. Enable it to connect; XML-RPC-only sites aren't supported."
        field("Site address").performTextReplacement("https://rest-disabled.test")
        compose.onNodeWithText("Connect").performScrollTo().performClick()
        waitFor(disabled)
        compose.onNodeWithText(disabled).assertIsDisplayed()
        captureSignInScreenshot("A7-rest-disabled")

        val nonWordPress = "This address didn't return a WordPress REST API. Check that it points to a WordPress site with REST enabled."
        field("Site address").performTextReplacement("https://not-wordpress.test")
        compose.onNodeWithText(disabled).assertDoesNotExist()
        compose.onNodeWithText("Connect").performScrollTo().performClick()
        waitFor(nonWordPress)
        compose.onNodeWithText(nonWordPress).assertIsDisplayed()
        captureSignInScreenshot("A8-not-wordpress")

        val unreachable = "The site's hostname could not be found. Check the site address."
        field("Site address").performTextReplacement("https://unreachable.test")
        compose.onNodeWithText("Connect").performScrollTo().performClick()
        waitFor(unreachable)
        compose.onNodeWithText(unreachable).assertIsDisplayed()
        captureSignInScreenshot("A8-unreachable")

        val clear = compose.onNodeWithContentDescription("Clear site address")
        clear.assertIsDisplayed().performClick()
        compose.onNodeWithText(unreachable).assertDoesNotExist()
        clear.assertDoesNotExist()
        compose.onNodeWithText("Connect").assertIsNotEnabled()
        captureSignInScreenshot("A9-address-cleared")

        field("Site address").performTextReplacement("https://unreachable.test")
        compose.onNodeWithText("Connect").performScrollTo().performClick()
        waitFor(unreachable)
        field("Site address").performTextReplacement("")
        compose.onNodeWithText(unreachable).assertDoesNotExist()
        compose.onNodeWithText("Connect").assertIsNotEnabled()
    }

    @Test
    fun refreshAfterRevocationShowsReconnectAndAcceptsAReplacementPassword() {
        setUpSelfHostedApp()

        connect("oldpassword")
        waitFor("Cached post")
        check(selfHostedSession.hasCredentials())
        revoked.set(true)
        compose.onNodeWithText("Refresh").performClick()

        waitFor("Reconnect your site")
        check(!selfHostedSession.hasCredentials())
        compose.onNodeWithText("WordPress no longer accepts your application password.", substring = true)
            .assertIsDisplayed()
        compose.onNodeWithText("Cached post").assertDoesNotExist()
        compose.onNodeWithText("Reconnect").assertIsDisplayed().performClick()

        compose.onNodeWithText("Connect your site").assertIsDisplayed()
        compose.onNodeWithText("Connect").performScrollTo().assertIsNotEnabled()
        connect("newpassword")
        waitFor("Fresh post")
        check(selfHostedSession.hasCredentials())
        compose.onNodeWithText("Reconnect").assertDoesNotExist()
    }

    @Test
    fun replacingStickyWithPasswordShowsWordPressValidationMessage() {
        setUpSelfHostedApp()
        connect("oldpassword")
        waitFor("Cached post")
        compose.onNodeWithText("Cached post").performClick()
        waitFor("Edit post")
        compose.onNodeWithText("Edit post").performClick()
        compose.onNodeWithText("Pending review · Public").performClick()

        field("Post password (optional)").performTextReplacement("post-password")
        compose.onNodeWithText("Stick to the top of the blog")
            .performScrollTo().performClick()
        compose.onNodeWithText("Done").performClick()
        compose.onNodeWithText("Update pending post").performScrollTo().performClick()

        val message = "A sticky post can not be password protected."
        waitFor(message)
        compose.onNodeWithText(message).assertIsDisplayed()
        compose.onNodeWithText("WordPress couldn't complete the request (HTTP 400).").assertDoesNotExist()
        capturePostSettingsScreenshot("android-post-settings-sticky-password")
    }

    @Test
    fun paginationKeepsPostsOnNetworkFailureButShowsReconnectOnRevocation() {
        setUpSelfHostedApp()
        connect("oldpassword")
        waitFor("Cached post")

        val loadMore = compose.onNodeWithText("Load more posts")
        val postsList = compose.onNode(hasScrollToNodeAction())
        offline.set(true)
        postsList.performScrollToNode(hasText("Load more posts"))
        loadMore.performClick()
        waitFor("Couldn't connect to the site. Check the address and connection.")
        postsList.performScrollToNode(hasText("Cached post"))
        compose.onNodeWithText("Cached post").assertIsDisplayed()
        compose.onNodeWithText("Reconnect").assertDoesNotExist()

        offline.set(false)
        revoked.set(true)
        postsList.performScrollToNode(hasText("Load more posts"))
        loadMore.performClick()

        waitFor("Reconnect your site")
        compose.onNodeWithText("Cached post").assertDoesNotExist()
        compose.onNodeWithText("Reconnect").performScrollTo().assertIsDisplayed()
    }

    private fun setUpSelfHostedApp() {
        val activity = compose.activity
        val factory = viewModelFactory {
            initializer {
                PostingViewModel(activity.application, WordPressComOAuth("", "", "")) { site, username, password ->
                    WordPressPosts.connect(site, username, password, transport)
                }
            }
        }
        val notifications = ViewModelProvider(activity)[NotificationsViewModel::class]
        compose.setContent { WordPressApp(ViewModelProvider(activity, factory)[PostingViewModel::class], notifications) {} }
    }

    @Test
    fun refreshAfterOAuthRevocationClearsTheTokenAndStartsSignInAgain() {
        reconnectAfterOAuthRevocation(fromStats = false)
    }

    @Test
    fun statsPermissionErrorKeepsSessionButRevokedTokenStartsSignInAgain() {
        reconnectAfterOAuthRevocation(fromStats = true)
    }

    private fun reconnectAfterOAuthRevocation(fromStats: Boolean) {
        val activity = compose.activity
        val session = WordPressComSessionStore(activity)
        val redirectUri = "https://example.org/oauth2-callback"
        val transport = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val oldToken = request.header("Authorization") == "Bearer old-token"
            val (status, body) = when (request.url.encodedPath) {
                "/oauth2/token" -> 200 to if (revoked.get()) """{"access_token":"new-token"}"""
                    else """{"access_token":"old-token"}"""
                "/rest/v1.1/me/sites" -> 200 to
                    """{"sites":[{"ID":7,"name":"OAuth site","URL":"https://example.org","capabilities":{"edit_posts":true}}]}"""
                "/rest/v1.1/me" -> 200 to """{"ID":1}"""
                "/wp/v2/sites/7/posts" -> if (revoked.get() && oldToken) {
                    400 to """{"code":"rest_invalid_param","data":{"details":{"status":{"code":"rest_forbidden_status","data":{"status":401}}}}}"""
                } else if (request.url.queryParameter("status") == "future") {
                    200 to "[]"
                } else {
                    val title = if (oldToken) "Cached OAuth post" else "Fresh OAuth post"
                    200 to """[{"id":1,"status":"publish","title":{"rendered":"$title"},"content":{"rendered":"Hello"}}]"""
                }
                "/rest/v1.1/sites/7/stats/visits/" -> if (revoked.get() && oldToken) {
                    400 to """{"error":"invalid_token"}"""
                } else {
                    403 to """{"error":"unauthorized"}"""
                }
                in StatsRanking.entries.map { "/rest/v1.1/sites/7/stats/${it.endpoint}/" } ->
                    200 to """{"summary":null}"""
                else -> error("Unexpected route: ${request.url}")
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(status).message(status.toString()).body(body.toResponseBody()).build()
        }.build()
        session.clearToken()
        session.clearPending()
        try {
            val factory = viewModelFactory {
                initializer {
                    PostingViewModel(activity.application, WordPressComOAuth("test-id", "test-secret", redirectUri, transport))
                }
            }
            val posting = compose.runOnUiThread { ViewModelProvider(activity, factory)[PostingViewModel::class] }
            var authorization: HttpUrl? = null
            val notifications = ViewModelProvider(activity)[NotificationsViewModel::class]
            compose.setContent { WordPressApp(posting, notifications) { authorization = posting.startWordPressCom() } }
            fun finishSignIn() = compose.runOnIdle {
                val state = checkNotNull(authorization?.queryParameter("state"))
                authorization = null
                posting.finishWordPressCom("$redirectUri?code=test-code&state=$state")
            }

            compose.onNodeWithText("Sign in to WordPress.com").performClick()
            finishSignIn()
            waitFor("OAuth site")
            compose.onNodeWithText("OAuth site").performClick()
            waitFor("Cached OAuth post")
            if (fromStats) {
                compose.onNodeWithText("Stats").performClick()
                waitFor("These stats aren’t available with this account or site plan.")
                check(session.hasToken())
            }
            revoked.set(true)
            compose.onNodeWithText(if (fromStats) "Refresh stats" else "Refresh").performClick()

            waitFor("Reconnect your site")
            compose.onNodeWithText("WordPress.com no longer accepts this sign-in.", substring = true).assertIsDisplayed()
            compose.onNodeWithText("Cached OAuth post").assertDoesNotExist()
            if (fromStats) compose.onNodeWithText("Traffic").assertDoesNotExist()
            check(!session.hasToken())
            compose.onNodeWithText("Reconnect").performClick()
            finishSignIn()
            waitFor("OAuth site")
            compose.onNodeWithText("OAuth site").performClick()
            waitFor("Fresh OAuth post")
        } finally {
            session.clearToken()
            session.clearPending()
        }
    }

    private fun connect(password: String) {
        field("Site address").performTextReplacement("https://example.org")
        field("Username").performTextReplacement("writer")
        field("Application password").performTextReplacement(password)
        compose.onNodeWithText("Connect").performScrollTo().performClick()
    }

    private fun field(label: String) = compose.onNode(hasSetTextAction() and hasText(label)).performScrollTo()

    private fun waitFor(text: String) {
        compose.waitUntil("exactly one node with text \"$text\"", 5_000) {
            compose.onAllNodesWithText(text).fetchSemanticsNodes().size == 1
        }
    }
}
