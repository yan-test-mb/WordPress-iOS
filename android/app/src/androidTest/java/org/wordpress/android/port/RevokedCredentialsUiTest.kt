package org.wordpress.android.port

import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import java.io.IOException
import java.net.UnknownHostException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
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
    private val canListAllPosts = AtomicBoolean()
    private val startsPasswordProtected = AtomicBoolean()
    private val savedSticky = AtomicBoolean(true)
    private val savedPostPassword = AtomicReference("")
    private val explicitlyResticks = AtomicBoolean()
    private val replacesPassword = AtomicBoolean()
    private val transport = OkHttpClient.Builder().addInterceptor { chain ->
        if (offline.get()) throw IOException("Test connection is offline")
        val request = chain.request()
        val oldPassword = request.header("Authorization") == Credentials.basic("writer", "oldpassword")
        val subscriber = request.header("Authorization") == Credentials.basic("subscriber", "test-password")
        val rejected = revoked.get() && oldPassword
        val scheduled = request.url.queryParameter("status") == "future"
        val (status, body) = when (request.url.encodedPath) {
            "/" -> 200 to """<link rel="https://api.w.org/" href="/wp-json/">"""
            "/wp-json/wp/v2/users/me" -> if (request.method == "POST") {
                400 to """{"code":"rest_invalid_param","message":"Invalid parameter(s): email","data":{"params":{"email":"Invalid email address."}}}"""
            } else 200 to if (subscriber) {
                """{"id":1,"username":"subscriber","name":"Subscriber","email":"subscriber@example.org","capabilities":{"read":true}}"""
            } else """{"id":1}"""
            "/wp-json/wp/v2/settings" -> if (subscriber) 403 to "{}" else 200 to """{"title":"Self-hosted site"}"""
            "/wp-json/wp/v2/types" -> 200 to "{}"
            "/wp-json/" -> 200 to """{"name":"Self-hosted site","namespaces":["wp/v2"]}"""
            "/wp-json/wp/v2/posts" -> if (subscriber) {
                if (request.url.queryParameter("status") == "publish") {
                    200 to """[{"id":1,"status":"publish","title":{"rendered":"Published post"},"content":{"rendered":"Hello"}}]"""
                } else if (canListAllPosts.get()) {
                    200 to """[{"id":2,"status":"draft","title":{"rendered":"Draft post"},"content":{"rendered":"Hello"}}]"""
                } else {
                    400 to """{"code":"rest_invalid_param","data":{"details":{"status":{"code":"rest_forbidden_status","data":{"status":403}}}}}"""
                }
            } else if (rejected) {
                400 to """{"code":"rest_invalid_param","data":{"details":{"status":{"code":"rest_forbidden_status","data":{"status":401}}}}}"""
            } else if (scheduled) {
                200 to "[]"
            } else {
                val title = if (oldPassword) "Cached post" else "Fresh post"
                200 to """[{"id":1,"status":"publish","title":{"rendered":"$title"},"content":{"rendered":"Hello"}}]"""
            }
            "/wp-json/wp/v2/posts/1" -> if (request.method == "POST") {
                val payload = JSONObject(Buffer().also { checkNotNull(request.body).writeTo(it) }.readUtf8())
                if (startsPasswordProtected.get()) {
                    check(payload.getBoolean("sticky") && !payload.has("password"))
                    400 to """{"code":"rest_invalid_field","message":"Sorry, you cannot stick a private post.","data":{"status":400}}"""
                } else if (explicitlyResticks.get()) {
                    val password = if (replacesPassword.get()) "replacement" else "post-password"
                    check(payload.getBoolean("sticky") && payload.getString("password") == password)
                    400 to """{"code":"rest_invalid_field","message":"Sorry, you cannot stick a private post.","data":{"status":400}}"""
                } else {
                    if (savedSticky.get() && payload.optString("password").isNotEmpty()) {
                        400 to """{"code":"rest_invalid_field","message":"A sticky post can not be password protected.","data":{"status":400}}"""
                    } else {
                        if (payload.has("sticky")) savedSticky.set(payload.getBoolean("sticky"))
                        if (payload.has("password")) savedPostPassword.set(payload.getString("password"))
                        200 to pendingPost(savedSticky.get(), savedPostPassword.get())
                    }
                }
            } else {
                val protected = startsPasswordProtected.get()
                200 to pendingPost(!protected && savedSticky.get(), if (protected) "post-password" else savedPostPassword.get())
            }
            else -> error("Unexpected route: ${request.url}")
        }
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
            .code(status).message(status.toString()).header("X-WP-TotalPages", if (scheduled) "0" else "2")
            .body(body.toResponseBody()).build()
    }.build()

    private fun pendingPost(sticky: Boolean, password: String) =
        """{"id":1,"status":"pending","sticky":$sticky,"password":"$password","title":{"raw":"Cached post","rendered":"Cached post"},"content":{"raw":"Hello","rendered":"Hello"}}"""

    @After
    fun clearSelfHostedSession() = selfHostedSession.clear()

    @Test
    fun subscriberCanConnectAndOpenAccountSettingsWithoutPermissionToListAllPosts() {
        setUpSelfHostedApp()
        connect("test-password", username = "subscriber")
        waitFor("My Site")
        compose.onNodeWithText("Me").performClick()
        compose.onNodeWithText("Account settings").performClick()
        waitFor("Display name")
        compose.onNodeWithText("subscriber@example.org").assertIsDisplayed()
    }

    @Test
    fun accountSaveShowsWordPressEmailErrorAndClearsItOnEdit() {
        setUpSelfHostedApp()
        connect("test-password", username = "subscriber")
        waitFor("My Site")
        compose.onNodeWithText("Me").performClick()
        compose.onNodeWithText("Account settings").performClick()
        waitFor("Display name")
        field("Email address").performTextReplacement("not-an-email")
        val save = compose.onNodeWithText("Save changes")
        save.performScrollTo().performClick()

        waitFor("Invalid email address.")
        compose.onNodeWithText("Invalid email address.").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("WordPress couldn't complete the request (HTTP 400).").assertDoesNotExist()
        field("Email address").performTextReplacement("corrected@example.org")
        compose.onNodeWithText("Invalid email address.").assertDoesNotExist()
    }

    @Test
    fun postListingPermissionIsReevaluatedOnRefreshEvenWithoutEditPostsInCapabilities() {
        setUpSelfHostedApp()
        connect("test-password", username = "subscriber")
        openPosts()
        waitFor("Published post")
        compose.onNodeWithText("New post").assertDoesNotExist()
        canListAllPosts.set(true)
        compose.onNodeWithText("Refresh").performClick()
        waitFor("Draft post")
        compose.onNodeWithText("New post").assertIsDisplayed()
    }

    @Test
    fun selfHostedSignInShowsDistinctFailuresAndClearsTheOldError() {
        val finishDiscovery = CountDownLatch(1)
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            check(request.header("Authorization") == null)
            val (status, body) = when (request.url.host) {
                "rest-disabled.test" -> if (request.url.encodedPath == "/wp-json/") {
                    403 to """{"code":"rest_disabled","message":"The REST API is disabled on this site."}"""
                } else 200 to """<meta name="generator" content="WordPress">"""
                "rest-missing.test" -> if (request.url.encodedPath == "/" && request.url.query == null) {
                    200 to """<meta name="generator" content="WordPress">"""
                } else 404 to "<html>Not found</html>"
                "not-wordpress.test" -> 404 to "<html>Not found</html>"
                "unreachable.test" -> throw UnknownHostException()
                "example.com" -> if (request.url.encodedPath == "/wp-json/") {
                    check(finishDiscovery.await(10, TimeUnit.SECONDS))
                    200 to """{"namespaces":["wp/v2"]}"""
                } else 200 to """<link rel="https://api.w.org/" href="/wp-json/">"""
                else -> error("Unexpected request: ${request.url}")
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(status).message(status.toString()).body(body.toResponseBody()).build()
        }.build()
        val activity = compose.activity
        selfHostedSession.clear()
        val factory = viewModelFactory {
            initializer {
                PostingViewModel(
                    activity.application, WordPressComOAuth("", "", ""),
                    discoverSelfHosted = { WordPressPosts.discoverSite(it, client) },
                    connectToSite = { _, _, _ -> error("Discovery must not attempt credential sign-in") },
                )
            }
        }
        val notifications = ViewModelProvider(activity)[NotificationsViewModel::class]
        val reader = ViewModelProvider(activity)[ReaderViewModel::class]
        compose.setContent {
            WordPressApp(ViewModelProvider(activity, factory)[PostingViewModel::class], reader, notifications) {}
        }
        compose.onNodeWithText("Enter your existing site address").performScrollTo().performClick()
        fun expectAddressError(site: String, error: String, screenshot: String) {
            enterSiteAddress(site)
            waitFor(error)
            compose.onNodeWithText(error).assertIsDisplayed()
            field("Site address").assertIsDisplayed()
            compose.onNodeWithText("Application password").assertDoesNotExist()
            captureSignInScreenshot(screenshot)
        }

        val disabled = "The REST API is disabled on this site."
        expectAddressError("https://rest-disabled.test", disabled, "address-rest-disabled")

        val missing = "The site's REST API is disabled. Please update your site settings to enable REST API."
        expectAddressError("https://rest-missing.test", missing, "address-rest-not-found")
        compose.onNodeWithText(disabled).assertDoesNotExist()

        val nonWordPress = "This address didn't return a WordPress REST API. Check that it points to a WordPress site with REST enabled."
        expectAddressError("https://not-wordpress.test", nonWordPress, "address-not-wordpress")

        val unreachable = "The site's hostname could not be found. Check the site address."
        expectAddressError("https://unreachable.test", unreachable, "address-unreachable")

        compose.onNodeWithContentDescription("Clear site address").performScrollTo().assertIsDisplayed().performClick()
        compose.onNodeWithText(unreachable).assertDoesNotExist()
        field("Site address").assertIsDisplayed()
        compose.onNodeWithText("Continue").assertIsNotEnabled()

        try {
            enterSiteAddress("example.com")
            val checking = "Checking site…"
            waitFor(checking)
            compose.onNodeWithText(checking).assertIsNotEnabled()
            compose.onNodeWithText("Application password").assertDoesNotExist()
            captureSignInScreenshot("address-checking")
        } finally {
            finishDiscovery.countDown()
        }
        waitFor("Application password")
        compose.onNodeWithText("Application password").assertIsDisplayed()
        compose.onNodeWithText("example.com").assertIsDisplayed()
        compose.onNodeWithText("Connect").assertIsNotEnabled()
        captureSignInScreenshot("address-success-credentials")
        compose.onNodeWithText("Edit site address").performScrollTo().performClick()
        field("Site address").assertIsDisplayed()
        compose.onNodeWithText("Application password").assertDoesNotExist()
    }

    @Test
    fun openingReaderKeepsTheConnectionDraft() {
        val restoration = StateRestorationTester(compose)
        setUpSelfHostedApp(restoration)
        compose.onNodeWithText("Enter your existing site address").performScrollTo().performClick()
        enterSiteAddress("https://example.org")
        waitFor("Application password")
        field("Username").performTextReplacement("test-user")
        field("Application password").performTextReplacement("not-a-real-password")
        compose.activityRule.scenario.onActivity { activity ->
            WindowCompat.getInsetsController(activity.window, activity.window.decorView).hide(WindowInsetsCompat.Type.ime())
        }

        compose.onNodeWithText("Reader").performClick()
        waitFor("Back")
        compose.onNodeWithText("Back").performClick()

        compose.onNodeWithText("https://example.org").assertExists()
        compose.onNode(hasSetTextAction() and hasText("test-user")).assertExists()
        compose.onNodeWithText("Connect").assertIsEnabled()

        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithText("Connect").assertIsNotEnabled()
    }

    @Test
    fun refreshAfterRevocationShowsReconnectAndAcceptsAReplacementPassword() {
        setUpSelfHostedApp()
        connect("oldpassword")
        openPosts()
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
        compose.onNodeWithText("Connect").assertDoesNotExist()
        connect("newpassword")
        openPosts()
        waitFor("Fresh post")
        check(selfHostedSession.hasCredentials())
        compose.onNodeWithText("Reconnect").assertDoesNotExist()
    }

    @Test
    fun addingPasswordClearsStickyOnSave() {
        openPendingPostSettings("Pending review · Public")
        field("Post password (optional)").performTextReplacement("temporary")
        field("Post password (optional)").performTextReplacement("")
        compose.onNodeWithText("Done").performClick()
        compose.onNodeWithText("Pending review · Public").performClick()
        compose.onNodeWithText("Stick to the top of the blog").performScrollTo().assertIsOn()
        field("Post password (optional)").performTextReplacement("post-password")
        compose.onNodeWithText("Stick to the top of the blog").performScrollTo().assertIsOff()
        compose.onNodeWithText("Done").performClick()
        compose.onNodeWithText("Update pending post").performScrollTo().performClick()
        waitFor("Back to posts")
        compose.onNodeWithText("Cached post").assertIsDisplayed()
        compose.onNodeWithText("Password protected").assertIsDisplayed()
        check(!savedSticky.get())
        check(savedPostPassword.get() == "post-password")
    }

    @Test
    fun turningStickyOnAfterEnteringANewPasswordSendsBothChanges() {
        explicitlyResticks.set(true)
        openPendingPostSettings("Pending review · Public")
        field("Post password (optional)").performTextReplacement("post-password")
        compose.onNodeWithText("Stick to the top of the blog").performScrollTo().performClick()
        compose.onNodeWithText("Done").performClick()
        compose.onNodeWithText("Update pending post").performScrollTo().performClick()
        waitFor("Sorry, you cannot stick a private post.")
    }

    @Test
    fun replacingAnUnpublishedPasswordDoesNotDropTheCheckedStickySetting() {
        explicitlyResticks.set(true)
        replacesPassword.set(true)
        openPendingPostSettings("Pending review · Public")
        field("Post password (optional)").performTextReplacement("post-password")
        compose.onNodeWithText("Done").performClick()

        compose.onNodeWithText("Pending review · Password protected").performClick()
        compose.onNodeWithText("Stick to the top of the blog").performScrollTo().performClick()
        field("Post password (optional)").performTextReplacement("")
        field("Post password (optional)").performTextReplacement("replacement")
        compose.onNodeWithText("Stick to the top of the blog").performScrollTo().assertIsOn()
        compose.onNodeWithText("Done").performClick()
        compose.onNodeWithText("Update pending post").performScrollTo().performClick()
        waitFor("Sorry, you cannot stick a private post.")
    }

    @Test
    fun makingPasswordProtectedPostStickyShowsWordPressValidationMessage() {
        startsPasswordProtected.set(true)
        openPendingPostSettings("Pending review · Password protected")
        compose.onNodeWithText("Stick to the top of the blog")
            .performScrollTo().performClick()
        compose.onNodeWithText("Done").performClick()
        compose.onNodeWithText("Update pending post").performScrollTo().performClick()

        val message = "Sorry, you cannot stick a private post."
        waitFor(message)
        compose.onNodeWithText(message).assertIsDisplayed()
        compose.onNodeWithText("WordPress couldn't complete the request (HTTP 400).").assertDoesNotExist()
        capturePostSettingsScreenshot("android-post-settings-sticky-password")
    }

    private fun openPendingPostSettings(chip: String) {
        setUpSelfHostedApp()
        connect("oldpassword")
        openPosts()
        waitFor("Cached post")
        compose.onNodeWithText("Cached post").performClick()
        waitFor("Edit post")
        compose.onNodeWithText("Edit post").performClick()
        compose.onNodeWithText(chip).performClick()
    }

    @Test
    fun paginationKeepsPostsOnNetworkFailureButShowsReconnectOnRevocation() {
        setUpSelfHostedApp()
        connect("oldpassword")
        openPosts()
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

    private fun setUpSelfHostedApp(restoration: StateRestorationTester? = null) {
        val activity = compose.activity
        val factory = viewModelFactory {
            initializer {
                PostingViewModel(
                    activity.application, WordPressComOAuth("", "", ""),
                    discoverSelfHosted = { WordPressPosts.discoverSite(it, transport) },
                    connectToSite = { site, username, password -> WordPressPosts.connect(site, username, password, transport) },
                )
            }
        }
        val notifications = ViewModelProvider(activity)[NotificationsViewModel::class]
        val reader = ViewModelProvider(activity)[ReaderViewModel::class]
        val content: @Composable () -> Unit = {
            WordPressApp(ViewModelProvider(activity, factory)[PostingViewModel::class], reader, notifications) {}
        }
        if (restoration == null) compose.setContent(content) else restoration.setContent(content)
    }

    @Test
    fun refreshAfterOAuthRevocationClearsTheTokenAndStartsSignInAgain() {
        reconnectAfterOAuthRevocation(fromStats = false)
    }

    @Test
    fun statsPermissionErrorKeepsSessionButRevokedTokenStartsSignInAgain() {
        reconnectAfterOAuthRevocation(fromStats = true)
    }

    @Test
    fun rejectedSiteRefreshCanReturnToAConnectedSelfHostedSite() {
        reconnectAfterOAuthRevocation(fromStats = false, refreshFromMySites = true)
    }

    @Test
    fun oauthCallbackOnColdStartCompletesWithASavedSelfHostedSite() {
        reconnectAfterOAuthRevocation(fromStats = false, coldStart = true)
    }

    @Test
    fun readerReblogChoosesAWritableSiteAndStartsANewDraft() {
        val activity = compose.activity
        val session = WordPressComSessionStore(activity)
        val saved = AtomicReference<JSONObject?>()
        val requestedSiteMedia = AtomicBoolean()
        val saveCount = AtomicInteger()
        val allowSaveResponse = CountDownLatch(1)
        val transport = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val body = when (request.url.encodedPath) {
                "/rest/v1.1/me/sites" -> """{"sites":[
                    {"ID":7,"name":"First site","URL":"https://first.example","capabilities":{"edit_posts":true}},
                    {"ID":8,"name":"Second site","URL":"https://second.example","capabilities":{"edit_posts":true}},
                    {"ID":9,"name":"Read-only site","URL":"https://readonly.example","capabilities":{"edit_posts":false}}]}"""
                "/rest/v1.1/me" -> """{"ID":99}"""
                "/wpcom/v2/read/streams/discover" -> """{"cards":[{"type":"post","data":{
                    "ID":11,"site_ID":12,"title":"A reader article","URL":"https://example.org/article",
                    "excerpt":"<p>Quote me.</p>","content":"Full source text"}}]}"""
                "/wpcom/v2/read/saved/keys" -> """{"keys":[]}"""
                "/rest/v1.3/read/menu" -> "{}"
                "/wp/v2/sites/8/media" -> {
                    requestedSiteMedia.set(true)
                    "[]"
                }
                "/wp/v2/sites/8/posts" -> {
                    check(request.method == "POST")
                    saveCount.incrementAndGet()
                    val buffer = Buffer()
                    checkNotNull(request.body).writeTo(buffer)
                    saved.set(JSONObject(buffer.readUtf8()))
                    check(allowSaveResponse.await(15, TimeUnit.SECONDS))
                    """{"id":19,"status":"draft","title":{"raw":"A reader article","rendered":"A reader article"},
                        "content":{"raw":"Quote me.","rendered":"Quote me."}}"""
                }
                else -> error("Unexpected route: ${request.url}")
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(body.toResponseBody()).build()
        }.build()
        session.saveToken("test-token")
        try {
            val factory = viewModelFactory {
                initializer {
                    PostingViewModel(activity.application, WordPressComOAuth("test-id", "test-secret", "https://example.org/oauth2-callback", transport))
                }
            }
            val posting = compose.runOnUiThread {
                ViewModelProvider(activity, factory)[PostingViewModel::class].also { it.restoreSavedConnections() }
            }
            val reader = ReaderViewModel(activity.application, ReaderApi(transport))
            val notifications = ViewModelProvider(activity)[NotificationsViewModel::class]
            val restoration = StateRestorationTester(compose)
            restoration.setContent { WordPressApp(posting, reader, notifications) {} }

            waitFor("First site")
            compose.onNodeWithText("Reader").performClick()
            waitFor("Reblog")
            compose.onNodeWithText("Reblog").performScrollTo().performClick()
            compose.onNodeWithText("Read-only site").assertDoesNotExist()
            compose.onNodeWithText("Search sites").performTextReplacement("Second")
            compose.onNodeWithText("First site").assertDoesNotExist()
            compose.onNodeWithText("Second site").performClick()

            compose.onNodeWithText("New post").assertIsDisplayed()
            compose.onNodeWithText("A reader article").assertExists()
            field("Title").performTextReplacement("Edited reblog")
            compose.onNodeWithText("More").performClick()
            compose.onNodeWithText("Post Settings").performClick()
            field("Post password (optional)").performTextReplacement("test-post-password")
            compose.onNodeWithText("Done").performSemanticsAction(SemanticsActions.OnClick)
            restoration.emulateSavedInstanceStateRestore()
            compose.onNodeWithText("New post").assertIsDisplayed()
            compose.onNodeWithText("Edited reblog").assertExists()
            compose.onNodeWithText("+ Add block").performScrollTo().performClick()
            compose.onNode(hasText("Image") and hasAnyAncestor(isDialog())).performScrollTo().performClick()
            compose.onNodeWithText("From device").assertExists()
            compose.onNodeWithText("Site Media").performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
            compose.onNodeWithText("Choose image from Site Media").assertIsDisplayed()
            compose.waitUntil("the selected site's media is requested", 5_000) { requestedSiteMedia.get() }
            compose.onNode(hasText("Cancel") and hasAnyAncestor(isDialog())).performClick()
            compose.onNodeWithText("Save draft").performScrollTo().performClick()
            compose.waitUntil("the draft save is in progress", 5_000) { saved.get() != null }
            restoration.emulateSavedInstanceStateRestore()
            compose.onNodeWithText("Save draft").assertIsNotEnabled()
            allowSaveResponse.countDown()
            waitFor("Reblog")
            compose.onNodeWithText("New post").assertDoesNotExist()
            check(saveCount.get() == 1)
            val post = checkNotNull(saved.get())
            check(post.getString("title") == "Edited reblog")
            check(post.getString("status") == "draft")
            check(post.getString("password") == "test-post-password")
            check("Quote me." in post.getString("content"))
            check("https://example.org/article" in post.getString("content"))
            check("Full source text" !in post.getString("content"))
        } finally {
            allowSaveResponse.countDown()
            session.clearToken()
        }
    }

    private fun reconnectAfterOAuthRevocation(
        fromStats: Boolean,
        refreshFromMySites: Boolean = false,
        coldStart: Boolean = false,
        retryOfflineDraft: Boolean = false,
    ) {
        val activity = compose.activity
        val session = WordPressComSessionStore(activity)
        val redirectUri = "https://example.org/oauth2-callback"
        val draftOffline = AtomicBoolean(retryOfflineDraft)
        val offlinePrefs = activity.getSharedPreferences("offline-post-edits", 0)
        val offlineKey = "wordpress.com:7:user:99"
        val transport = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val oldToken = request.header("Authorization") == "Bearer old-token"
            val (status, body) = when (request.url.encodedPath) {
                "/oauth2/token" -> 200 to if (revoked.get()) """{"access_token":"new-token"}"""
                    else """{"access_token":"old-token"}"""
                "/" -> 200 to """<link rel="https://api.w.org/" href="/wp-json/">"""
                "/wp-json/" -> 200 to """{"namespaces":["wp/v2"]}"""
                "/wp-json/wp/v2/users/me" -> 200 to """{"id":1}"""
                "/wp-json/wp/v2/settings" -> 200 to """{"title":"Self-hosted site"}"""
                "/wp-json/wp/v2/types", "/wp/v2/sites/7/types" -> 200 to "{}"
                "/wp-json/wp/v2/posts" -> 200 to
                    """[{"id":1,"status":"publish","title":{"rendered":"Self-hosted post"},"content":{"rendered":"Hello"}}]"""
                "/rest/v1.1/me/sites" -> if (revoked.get() && oldToken) 401 to """{"error":"invalid_token"}""" else 200 to
                    """{"sites":[{"ID":7,"name":"OAuth site","URL":"https://example.org","capabilities":{"edit_posts":true}}]}"""
                "/rest/v1.1/me" -> 200 to if (retryOfflineDraft) """{"ID":99}""" else """{"ID":1}"""
                "/wp/v2/sites/7/posts" -> if (request.method == "POST" && retryOfflineDraft) {
                    if (draftOffline.get()) throw IOException("Test connection is offline")
                    201 to """{"id":9,"status":"draft","title":{"raw":"Pending draft","rendered":"Pending draft"},"content":{"raw":"Offline body","rendered":"Offline body"}}"""
                } else if (revoked.get() && oldToken) {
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
        if (retryOfflineDraft) check(offlinePrefs.edit().remove(offlineKey).commit())
        try {
            if (coldStart) {
                selfHostedSession.save(SelfHostedCredentials("https://127.0.0.1:1/wp-json/", "test-user", "test-password"))
                session.startSignIn("pending-state")
            }
            val factory = viewModelFactory {
                initializer {
                    PostingViewModel(
                        activity.application, WordPressComOAuth("test-id", "test-secret", redirectUri, transport),
                        discoverSelfHosted = { WordPressPosts.discoverSite(it, transport) },
                        connectToSite = { site, username, password -> WordPressPosts.connect(site, username, password, transport) },
                    )
                }
            }
            val posting = compose.runOnUiThread { ViewModelProvider(activity, factory)[PostingViewModel::class] }
            var authorization: HttpUrl? = null
            val notifications = ViewModelProvider(activity)[NotificationsViewModel::class]
            val reader = ViewModelProvider(activity)[ReaderViewModel::class]
            if (coldStart) {
                compose.runOnUiThread {
                    posting.finishWordPressCom("$redirectUri?code=test-code&state=pending-state")
                    posting.restoreSavedConnections()
                }
            }
            compose.setContent { WordPressApp(posting, reader, notifications) { authorization = posting.startWordPressCom() } }
            fun finishSignIn() = compose.runOnIdle {
                val state = checkNotNull(authorization?.queryParameter("state"))
                authorization = null
                posting.finishWordPressCom("$redirectUri?code=test-code&state=$state")
            }

            if (refreshFromMySites) {
                connect("localpassword")
                waitFor("Switch site")
                compose.onNodeWithText("Switch site").performClick()
                compose.onNodeWithText("Add a site").performClick()
            }
            if (!coldStart) {
                compose.onNodeWithText("Sign in to WordPress.com").performClick()
                finishSignIn()
            }
            waitFor("OAuth site")
            if (coldStart) {
                waitFor("127.0.0.1")
                check(session.hasToken())
                return
            }
            if (refreshFromMySites) {
                revoked.set(true)
                compose.onNodeWithText("Refresh WordPress.com sites").performClick()
                waitFor("Reconnect your site")
                check(!session.hasToken())
                compose.onNodeWithText("Back").performClick()
                compose.onNodeWithText("My Sites").assertIsDisplayed()
                compose.onNodeWithText("OAuth site").assertDoesNotExist()
                compose.onNodeWithText("Self-hosted site").performClick()
                openPosts()
                waitFor("Self-hosted post")
                return
            }
            compose.onNodeWithText("OAuth site").performClick()
            openPosts()
            waitFor("Cached OAuth post")
            if (retryOfflineDraft) {
                compose.onNodeWithText("New post").performClick()
                compose.runOnIdle { posting.save("Pending draft", "Offline body") }
                waitFor("Offline changes")
                compose.onNodeWithText("Back to posts").performClick()
                compose.onNodeWithText("Switch site").performClick()
                compose.onNodeWithText("Refresh WordPress.com sites").performClick()
                compose.waitUntil(5_000) { !posting.state.busy }
                compose.onNodeWithText("Back").performClick()
                waitFor("Pending draft")
                draftOffline.set(false)
                compose.onNodeWithContentDescription("More options for Pending draft").performClick()
                compose.onNodeWithText("Retry").performClick()
                compose.waitUntil(5_000) {
                    compose.onAllNodesWithText("Offline changes").fetchSemanticsNodes().isEmpty()
                }
                compose.onNodeWithText("Pending draft").assertIsDisplayed()
                return
            }
            compose.onNodeWithText("Switch site").performClick()
            compose.onNodeWithText("My Sites").assertIsDisplayed()
            compose.onNodeWithText("Back").performClick()
            compose.onNodeWithText("Cached OAuth post").assertIsDisplayed()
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
            openPosts()
            waitFor("Fresh OAuth post")
        } finally {
            if (retryOfflineDraft) check(offlinePrefs.edit().remove(offlineKey).commit())
            session.clearToken()
            session.clearPending()
        }
    }

    @Test
    fun wordpressComOfflineDraftCanRetryAfterRefreshingMySites() {
        reconnectAfterOAuthRevocation(fromStats = false, retryOfflineDraft = true)
    }

    private fun connect(password: String, username: String = "writer") {
        compose.onNodeWithText("Enter your existing site address").performScrollTo().performClick()
        enterSiteAddress("https://example.org")
        waitFor("Application password")
        field("Username").performTextReplacement(username)
        field("Application password").performTextReplacement(password)
        compose.onNodeWithText("Connect").performScrollTo().performClick()
    }

    private fun enterSiteAddress(site: String) {
        field("Site address").performTextReplacement(site)
        compose.onNodeWithText("Continue").performScrollTo().performClick()
    }

    private fun field(label: String) = compose.onNode(hasSetTextAction() and hasText(label)).performScrollTo()

    private fun openPosts() {
        waitFor("Posts")
        compose.onNodeWithText("Posts").performClick()
    }

    private fun waitFor(text: String) {
        try {
            compose.waitUntil("exactly one node with text \"$text\"", 5_000) {
                compose.onAllNodesWithText(text).fetchSemanticsNodes().size == 1
            }
        } catch (timeout: ComposeTimeoutException) {
            if (text != "My Site" && text != "Posts") throw timeout
            val count = runCatching { compose.onAllNodesWithText(text).fetchSemanticsNodes().size }.getOrNull()
            val detail = runCatching {
                compose.runOnUiThread {
                    val activity = compose.activity
                    val state = ViewModelProvider(activity)[PostingViewModel::class].state
                    val decor = activity.window.decorView
                    val imeVisible = ViewCompat.getRootWindowInsets(decor)?.isVisible(WindowInsetsCompat.Type.ime())
                    "screen=${state.screen} busy=${state.busy} hasError=${state.error != null} " +
                        "focused=${decor.hasWindowFocus()} ime=$imeVisible"
                }
            }.getOrElse { "screenStateUnavailable=${it.javaClass.simpleName}" }
            throw AssertionError("Timed out waiting for exactly one node with text \"$text\": count=$count $detail", timeout)
        }
    }
}
