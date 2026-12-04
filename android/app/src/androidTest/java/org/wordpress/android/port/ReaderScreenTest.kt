package org.wordpress.android.port

import android.content.ClipboardManager
import android.content.Context
import android.content.res.Configuration
import android.graphics.Point
import android.os.Build
import android.view.ViewGroup
import android.webkit.WebView
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewModelScope
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import java.io.IOException
import java.util.Locale
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.roundToInt
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class ReaderScreenTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private lateinit var reader: ReaderViewModel

    @After
    fun closeReader() {
        if (::reader.isInitialized) reader.viewModelScope.cancel()
    }

    @Test
    fun arabicDateKeepsItsOrderInAnEnglishByline() {
        launchReader(locale = Locale.forLanguageTag("ar")) {
            """{"cards":[{"type":"post","data":{"ID":1,"site_ID":2,"title":"Dated article",
                "author":{"name":"A writer"},"date":"2026-12-03T10:00:00Z",
                "discussion":{"comment_count":26}}}]}"""
        }
        waitFor("Dated article")
        compose.onNodeWithText("Comments (٢٦)").assertIsDisplayed()
        val results = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText("By A writer", substring = true, useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(results) }
        val layout = results.single()
        val label = layout.layoutInput.text.text
        val fields = label.indices.filter { label[it].isDigit() && (it == 0 || !label[it - 1].isDigit()) }
        assertEquals(label, 3, fields.size)
        assertTrue("The date should use Arabic-Indic digits: $label", label.filter(Char::isDigit).all { it in '٠'..'٩' })
        val (day, month, year) = fields.map { layout.getBoundingBox(it).left }
        assertTrue("The Arabic date should read day/month/year from right to left", day > month && month > year)
    }

    @Test
    fun articleHeaderScrollsAwayAtMaximumTextSize() {
        val preferences = compose.activity.getSharedPreferences("reader_display", Context.MODE_PRIVATE)
        val previousZoom = preferences.getInt("zoom", 100)
        preferences.edit().putInt("zoom", 180).commit()
        try {
            val article = JSONObject()
                .put("ID", 1).put("site_ID", 2).put("site_name", "Site for accessible reading")
                .put("title", "An article with a long title that needs several lines at the maximum text size")
                .put("content", (1..30).joinToString("") { "<p>Readable paragraph $it</p>" })
            launchReader(narrow = true) { path ->
                when (path) {
                    "/wpcom/v2/read/streams/discover" -> """{"cards":[{"type":"post","data":$article}]}"""
                    "/rest/v1.2/read/sites/2/posts/1/" -> article.toString()
                    else -> """{"posts":[]}"""
                }
            }
            val title = compose.onNodeWithText(article.getString("title"))
            waitFor(article.getString("title"))
            title.performClick()
            title.assertIsDisplayed()
            compose.waitUntil(10_000) { compose.runOnUiThread { currentWebView()?.canScrollVertically(1) == true } }
            val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
            repeat(2) {
                device.swipe(device.displayWidth / 2, device.displayHeight * 3 / 4,
                    device.displayWidth / 2, device.displayHeight / 4, 24)
            }
            title.assertIsNotDisplayed()
            compose.onNodeWithText("Back").assertIsDisplayed()
        } finally {
            preferences.edit().putInt("zoom", previousZoom).commit()
        }
    }

    @Test
    fun horizontalSwipeKeepsSingleArticlePhotoOpen() {
        val photo = ReaderPhoto("https://example.org/photo.jpg".toHttpUrl(), "Single photo")
        compose.setContent {
            var open by remember { mutableStateOf(true) }
            if (open) {
                ReaderPhotoViewer(ReaderPhotoSelection(listOf(photo), index = 0)) { open = false }
            }
        }
        val close = compose.onNodeWithContentDescription("Close viewer")
        close.assertIsDisplayed()
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        device.swipe(device.displayWidth * 4 / 5, device.displayHeight / 2,
            device.displayWidth / 5, device.displayHeight / 2, 30)
        close.assertIsDisplayed()
        val dialog = compose.onNode(isDialog())
        dialog.performTouchInput {
            swipe(centerRight - Offset(width * 0.1f, height * 0.08f),
                centerLeft + Offset(width * 0.1f, height * 0.08f), durationMillis = 120)
        }
        close.assertIsDisplayed()
        dialog.performTouchInput {
            swipe(center, center + Offset(-width * 0.40f, width * 0.39f), durationMillis = 100)
        }
        close.assertIsDisplayed()
        dialog.performTouchInput { swipe(center, center + Offset(0f, height * 0.3f), durationMillis = 120) }
        close.assertDoesNotExist()
    }

    @Test
    fun tappingAnArticlePhotoOpensTheGalleryAtThatPhotoAndCanDismissIt() {
        val restoration = StateRestorationTester(compose)
        val article = """{"ID":1,"site_ID":2,"title":"Photo article","URL":"https://example.org/article/",
            "content":"<figure class='wp-block-gallery'><img src='/first.jpg' alt='First photo' width='120' height='70'><br><img src='/second.jpg' alt='Second photo' width='120' height='70'></figure>"}"""
        launchReader(restoration = restoration) { path ->
            when (path) {
                "/wpcom/v2/read/streams/discover" -> """{"cards":[{"type":"post","data":$article}]}"""
                "/rest/v1.2/read/sites/2/posts/1/" -> article
                else -> """{"posts":[]}"""
            }
        }
        waitFor("Photo article")
        compose.onNodeWithText("Photo article").performClick()
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        fun tapSecondPhoto() {
            lateinit var photo: UiObject2
            compose.waitUntil(10_000) {
                val image = device.findObject(By.desc("Second photo")) ?: device.findObject(By.text("Second photo"))
                if (image != null) photo = image
                image != null
            }
            photo.click()
        }
        tapSecondPhoto()
        val close = compose.onNodeWithContentDescription("Close viewer")
        close.assertIsDisplayed()
        compose.onNodeWithText("2 / 2").assertIsDisplayed()
        device.swipe(device.displayWidth / 5, device.displayHeight / 2, device.displayWidth * 4 / 5, device.displayHeight / 2, 30)
        waitFor("1 / 2")
        restoration.emulateSavedInstanceStateRestore()
        waitFor("1 / 2")
        val dialog = compose.onNode(isDialog())
        dialog.performTouchInput { swipe(center, center + Offset(0f, height * 0.05f), durationMillis = 400) }
        close.assertIsDisplayed()
        dialog.performTouchInput { swipe(center, center + Offset(0f, height * 0.3f), durationMillis = 120) }
        close.assertDoesNotExist()
        compose.onNodeWithText("Photo article").assertIsDisplayed()
        tapSecondPhoto()
        close.performClick()
        close.assertDoesNotExist()
        compose.onNodeWithText("Photo article").assertIsDisplayed()
    }

    @Test
    fun pullingDownRefreshesTheDiscoverFeed() {
        val requests = AtomicInteger()
        launchReader {
            val request = requests.incrementAndGet()
            """{"cards":[{"type":"post","data":{"ID":1,"site_ID":2,"title":"Article version $request"}}]}"""
        }
        waitFor("Article version 1")
        compose.onNodeWithTag("reader-feed").performTouchInput { swipeDown() }
        waitFor("Article version 2")
        compose.onNodeWithText("Article version 1").assertDoesNotExist()
    }

    @Test
    fun offlineTagFeedReloadsAfterConnectivityReturns() {
        val online = MutableStateFlow(false)
        launchReader(networkChanges = online) { path ->
            when (path) {
                "/wpcom/v2/read/streams/discover" -> """{"cards":[]}"""
                "/rest/v1.2/read/tags/photography/posts" -> {
                    if (!online.value) throw IOException("No network")
                    """{"posts":[{"ID":1,"site_ID":2,"title":"Recovered tag article"}]}"""
                }
                else -> error("Unexpected Reader request: $path")
            }
        }
        compose.onNodeWithText("Tags").performScrollTo().performClick()
        compose.onNode(hasSetTextAction()).performTextInput("photography")
        compose.onNodeWithText("Browse").performClick()
        waitFor("No internet connection. Some content may be unavailable while offline.")
        online.value = true
        waitFor("Recovered tag article")
        compose.onNodeWithText("No internet connection. Some content may be unavailable while offline.").assertDoesNotExist()
    }

    @Test
    fun offlineDailyPromptsReloadsAfterConnectivityReturns() {
        val online = MutableStateFlow(false)
        launchReader(networkChanges = online) { path ->
            when (path) {
                "/wpcom/v2/read/streams/discover" -> """{"cards":[]}"""
                "/rest/v1.2/read/tags/dailyprompt/posts" -> {
                    if (!online.value) throw IOException("No network")
                    """{"posts":[{"ID":1,"site_ID":2,"title":"Recovered daily prompt"}]}"""
                }
                else -> error("Unexpected Reader request: $path")
            }
        }
        compose.onNodeWithText("Daily Prompts").performScrollTo().performClick()
        waitFor("No internet connection. Some content may be unavailable while offline.")
        online.value = true
        waitFor("Recovered daily prompt")
        compose.onNodeWithText("No internet connection. Some content may be unavailable while offline.").assertDoesNotExist()
    }

    @Test
    fun publicSiteFeedRetriesATransientFailureWithoutRefresh() {
        val requests = AtomicInteger()
        launchReader { path ->
            when (path) {
                "/wpcom/v2/read/streams/discover" ->
                    """{"cards":[{"type":"post","data":{"ID":1,"site_ID":2,"title":"Discover article","site_name":"Example Site"}}]}"""
                "/rest/v1.2/read/sites/2/posts" -> {
                    if (requests.incrementAndGet() == 1) throw IOException("Connection interrupted")
                    """{"posts":[{"ID":2,"site_ID":2,"title":"Recovered site article"}]}"""
                }
                else -> error("Unexpected Reader request: $path")
            }
        }
        waitFor("Example Site")
        compose.onNodeWithText("Example Site").performClick()
        waitFor("Recovered site article")
        assertEquals(2, requests.get())
    }

    @Test
    fun siteFeedReloadsWhenValidatedInternetReturnsAfterItsRetryFails() {
        val validated = MutableStateFlow(true)
        val requests = AtomicInteger()
        launchReader(networkChanges = validated) { path ->
            when (path) {
                "/wpcom/v2/read/streams/discover" ->
                    """{"cards":[{"type":"post","data":{"ID":1,"site_ID":2,"title":"Discover article","site_name":"Example Site"}}]}"""
                "/rest/v1.2/read/sites/2/posts" -> when (requests.incrementAndGet()) {
                    1 -> throw IOException("Connection interrupted")
                    2 -> {
                        validated.value = false
                        throw IOException("Network lost internet access")
                    }
                    else -> """{"posts":[{"ID":2,"site_ID":2,"title":"Reconnected site article"}]}"""
                }
                else -> error("Unexpected Reader request: $path")
            }
        }
        waitFor("Example Site")
        compose.onNodeWithText("Example Site").performClick()
        waitFor("No internet connection. Some content may be unavailable while offline.")
        assertEquals(2, requests.get())
        validated.value = true
        waitFor("Reconnected site article")
        assertEquals(3, requests.get())
    }

    @Test
    fun siteFeedRecoversWhenValidationReturnsBeforeTheInFlightFailure() {
        verifyReconnectDuringFeedLoad(site = true, reconnectBeforeFailure = true)
    }

    @Test
    fun tagFeedRecoversWhenTheFirstRequestAfterValidationAlsoFails() {
        verifyReconnectDuringFeedLoad(site = false, reconnectBeforeFailure = false)
    }

    private fun verifyReconnectDuringFeedLoad(site: Boolean, reconnectBeforeFailure: Boolean) {
        val firstRequest = CountDownLatch(1)
        val failFirst = CountDownLatch(1)
        val requests = AtomicInteger()
        val endpoint = if (site) "/rest/v1.2/read/sites/2/posts" else "/rest/v1.2/read/tags/travel/posts"
        val title = if (site) "Recovered site feed" else "Recovered travel tag"
        launchReader(useDeviceNetwork = true) { path ->
            when (path) {
                "/wpcom/v2/read/streams/discover" ->
                    """{"cards":[{"type":"post","data":{"ID":1,"site_ID":2,"title":"Discover article","site_name":"Example Site"}}]}"""
                endpoint -> when (requests.incrementAndGet()) {
                    1 -> {
                        firstRequest.countDown()
                        check(failFirst.await(40, TimeUnit.SECONDS))
                        throw IOException("In-flight request lost its connection")
                    }
                    2 -> throw IOException("First request after reconnect failed")
                    else -> """{"posts":[{"ID":2,"site_ID":2,"title":"$title"}]}"""
                }
                else -> error("Unexpected Reader request: $path")
            }
        }
        waitFor("Example Site")
        compose.withNetworkDisabled { reconnect ->
            try {
                if (site) {
                    compose.onNodeWithText("Example Site").performClick()
                } else {
                    compose.onNodeWithText("Tags").performScrollTo().performClick()
                    compose.onNode(hasSetTextAction()).performTextInput("travel")
                    compose.onNodeWithText("Browse").performClick()
                }
                assertTrue(firstRequest.await(5, TimeUnit.SECONDS))
                if (!reconnectBeforeFailure) {
                    failFirst.countDown()
                    waitFor("No internet connection. Some content may be unavailable while offline.")
                }
                reconnect()
                failFirst.countDown()
                waitFor(title)
                assertEquals(3, requests.get())
            } finally {
                failFirst.countDown()
            }
        }
    }

    @Test
    fun feedWithExhaustedRetryReloadsOnTheNextValidatedConnection() {
        val online = MutableStateFlow(true)
        val requests = AtomicInteger()
        launchReader(networkChanges = online) { path ->
            when (path) {
                "/wpcom/v2/read/streams/discover" -> {
                    if (requests.incrementAndGet() <= 2) throw IOException("Connection interrupted")
                    """{"cards":[{"type":"post","data":{"ID":1,"site_ID":2,"title":"Recovered Discover feed"}}]}"""
                }
                else -> error("Unexpected Reader request: $path")
            }
        }
        waitFor("Couldn’t load this feed. Try again.")
        assertEquals(2, requests.get())
        compose.runOnIdle { online.value = false }
        compose.runOnIdle { online.value = true }
        waitFor("Recovered Discover feed")
        assertEquals(3, requests.get())
    }

    @Test
    fun searchSuggestsMatchingRecentTermsAndTappingOneSearchesAgain() {
        val preferences = compose.activity.getSharedPreferences("reader_search", Context.MODE_PRIVATE)
        preferences.edit().clear().commit()
        try {
            launchReader { path ->
                when (path) {
                    "/wpcom/v2/read/streams/discover" -> """{"cards":[]}"""
                    "/rest/v1.2/read/search" -> """{"posts":[{"ID":1,"site_ID":2,"title":"Found article"}]}"""
                    else -> error("Unexpected Reader request: $path")
                }
            }
            compose.onNodeWithText("Search").performScrollTo().performClick()
            compose.onNode(hasSetTextAction()).performTextInput("Photography")
            compose.onNodeWithText("Go").performClick()
            waitFor("Found article")
            compose.onNode(hasSetTextAction()).performTextReplacement("phot")
            compose.onNodeWithText("Recent searches").assertIsDisplayed()
            compose.onNodeWithText("Photography").performClick()
            waitFor("Found article")
            compose.onNodeWithText("Recent searches").assertDoesNotExist()
            compose.runOnIdle { assertEquals(ReaderFeed.Search("Photography", false), reader.state.feed) }
        } finally {
            preferences.edit().clear().commit()
        }
    }

    @Test
    fun recentSearchesAreClearedWhenReaderAccountChanges() {
        val preferences = compose.activity.getSharedPreferences("reader_search", Context.MODE_PRIVATE)
        preferences.edit().clear().commit()
        try {
            launchReader(token = "first-session") { path ->
                when (path) {
                    "/wpcom/v2/read/streams/discover", "/rest/v1.3/read/menu" -> "{}"
                    "/wpcom/v2/read/saved/keys" -> """{"keys":[]}"""
                    "/rest/v1.2/read/search" -> """{"posts":[{"ID":1,"site_ID":2,"title":"Found article"}]}"""
                    else -> error("Unexpected Reader request: $path")
                }
            }
            fun search(term: String) {
                compose.onNode(hasSetTextAction()).performTextReplacement(term)
                compose.onNodeWithText("Go").performClick()
                waitFor("Found article")
                compose.onNode(hasSetTextAction()).performTextReplacement("")
                compose.onNodeWithText(term).assertIsDisplayed()
            }
            compose.runOnIdle { assertEquals(true, reader.state.signedIn) }
            compose.onNodeWithText("Search").performScrollTo().performClick()
            search("First account")

            compose.runOnIdle { reader.start("second-session") }
            compose.onNodeWithText("First account").assertDoesNotExist()
            compose.runOnIdle { assertEquals(false, preferences.contains("history")) }
            search("Second account")

            compose.runOnIdle {
                WordPressComSessionStore(compose.activity).clearToken()
                assertEquals(false, preferences.contains("history"))
                reader.start(null)
            }
            compose.onNodeWithText("Search Reader").assertIsDisplayed()
            compose.onNodeWithText("Second account").assertDoesNotExist()
            compose.onNodeWithText("Recent searches").assertDoesNotExist()
        } finally {
            preferences.edit().clear().commit()
        }
    }

    @Test
    fun guestSearchesPersistAfterSignInAndSignOutOutsideReader() {
        val preferences = compose.activity.getSharedPreferences("reader_search", Context.MODE_PRIVATE)
        preferences.edit().clear().commit()
        val restoration = StateRestorationTester(compose)
        try {
            launchReader(restoration = restoration, recreateReader = true) { path ->
                when (path) {
                    "/wpcom/v2/read/streams/discover" -> """{"cards":[]}"""
                    "/rest/v1.2/read/search" -> """{"posts":[{"ID":1,"site_ID":2,"title":"Found article"}]}"""
                    else -> error("Unexpected Reader request: $path")
                }
            }
            compose.onNodeWithText("Search").performScrollTo().performClick()
            compose.onNode(hasSetTextAction()).performTextInput("Before sign-out")
            compose.onNodeWithText("Go").performClick()
            waitFor("Found article")
            compose.runOnIdle {
                val session = WordPressComSessionStore(compose.activity)
                session.saveToken("unused-session")
                session.clearToken()
                reader.start(null)
            }
            compose.onNode(hasSetTextAction()).performTextReplacement("After sign-out")
            compose.onNodeWithText("Go").performClick()
            waitFor("Found article")

            restoration.emulateSavedInstanceStateRestore()
            compose.onNodeWithText("Search").performScrollTo().performClick()
            waitFor("After sign-out")
            compose.onNodeWithText("Before sign-out").assertDoesNotExist()
        } finally {
            preferences.edit().clear().commit()
        }
    }

    @Test
    fun backFromRelatedArticleKeepsTheParentScrollPosition() {
        launchRelatedArticles()
        val parentScrollY = openRelatedFromBottomOfParent()
        compose.onNodeWithText("Back").performClick()
        waitFor("Parent article")
        compose.waitUntil("parent WebView restores scrollY=$parentScrollY", 10_000) {
            compose.runOnUiThread { currentWebView()?.scrollY == parentScrollY }
        }
    }

    @Test
    fun reopeningArticleAfterLeavingItsRelatedChainStartsAtTheTop() {
        launchRelatedArticles()
        compose.onNodeWithText("Example site").performClick()
        waitForSiteArticleFeed("initial site article feed is loaded")
        waitForRelatedChain("site parent article appears in the initial feed", 5_000) {
            hasUniqueText("Site parent article")
        }
        compose.onNodeWithText("Site parent article").performScrollTo().performClick()
        val parent = compose.runOnIdle { checkNotNull(reader.state.article) }
        var scrollRequested = false
        waitForRelatedChain("parent WebView scroll is saved") {
            val view = compose.runOnUiThread { currentWebView() } ?: return@waitForRelatedChain false
            if (!scrollRequested && evaluateWebScript(
                    view, "document.readyState === 'complete' && !!document.querySelector('footer a.reader-related')",
                ) == "true"
            ) {
                compose.runOnUiThread {
                    if (currentWebView() === view && view.canScrollVertically(1)) {
                        scrollRequested = true
                        view.postVisualStateCallback(0, object : WebView.VisualStateCallback() {
                            override fun onComplete(requestId: Long) {
                                if (currentWebView() === view) view.scrollTo(0, view.height)
                            }
                        })
                    }
                }
            }
            compose.runOnUiThread {
                val savedScrollY = reader.articleScroll(parent).first
                currentWebView() === view && savedScrollY > 0 && view.scrollY == savedScrollY
            }
        }
        val previousScrollY = compose.runOnIdle { reader.articleScroll(parent).first }
        assertTrue(previousScrollY > 0)
        val originalView = compose.runOnUiThread { checkNotNull(currentWebView()) }
        val related = runBlocking { reader.relatedPosts(parent).single().post }
        compose.runOnIdle { reader.openRelated(related) }
        compose.onNodeWithText("Related article").assertIsDisplayed()

        compose.onNodeWithText("Example site").performClick()
        waitForSiteArticleFeed("site article feed is loaded after leaving the related chain")
        compose.onNodeWithText("Site parent article").performScrollTo().performClick()

        waitForRelatedChain("the reopened site article has loaded in a new WebView") {
            compose.runOnUiThread {
                currentWebView()?.let { view ->
                    view !== originalView && (view.canScrollVertically(-1) || view.canScrollVertically(1))
                } == true
            }
        }
        compose.onNodeWithText("Site parent article").assertIsDisplayed()
        assertEquals(0, compose.runOnUiThread { checkNotNull(currentWebView()).scrollY })
    }

    private fun waitForSiteArticleFeed(description: String) {
        waitForRelatedChain(description) {
            compose.runOnIdle {
                reader.state.feed is ReaderFeed.Site && reader.state.article == null && !reader.state.loading
            }
        }
    }

    private fun waitForRelatedChain(description: String, timeoutMillis: Long = 10_000, condition: () -> Boolean) {
        try {
            compose.waitUntil(description, timeoutMillis, condition)
        } catch (timeout: ComposeTimeoutException) {
            val state = runCatching {
                compose.runOnUiThread {
                    val state = reader.state
                    val webView = currentWebView()
                    val feedLoaded = state.feed is ReaderFeed.Site && !state.loading
                    val savedScrollY = state.article?.let { reader.articleScroll(it).first }
                    "feedLoaded=$feedLoaded feedLoading=${state.loading} feedHasError=${state.error != null} " +
                        "feedPosts=${state.posts.size} " +
                        "articleId=${state.article?.id} articleLoading=${state.loadingArticle} " +
                        "savedScrollY=$savedScrollY liveScrollY=${webView?.scrollY} " +
                        "webViewContentHeight=${webView?.contentHeight} canScrollDown=${webView?.canScrollVertically(1)}"
                }
            }.getOrElse { "readerStateUnavailable=${it.javaClass.simpleName}" }
            val articleRendered = runCatching {
                val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
                device.findObject(By.text("Long article"))?.visibleBounds?.height()?.let { it > 0 } == true
            }.getOrNull()
            throw AssertionError("Timed out waiting for $description: $state articleRendered=$articleRendered", timeout)
        }
    }

    private fun launchRelatedArticles() {
        val article = """{"ID":1,"site_ID":2,"site_name":"Example site","title":"Parent article","content":"<div style='height:4000px'>Long article</div>"}"""
        val related = """{"ID":3,"site_ID":2,"site_name":"Example site","title":"Related article","content":"Related body","excerpt":"Related excerpt"}"""
        launchReader { path ->
            when (path) {
                "/wpcom/v2/read/streams/discover" -> """{"cards":[{"type":"post","data":$article}]}"""
                "/rest/v1.2/read/sites/2/posts" -> """{"posts":[${article.replace("Parent article", "Site parent article")}]}"""
                "/rest/v1.2/read/site/2/post/1/related" -> """{"posts":[$related]}"""
                else -> """{"posts":[]}"""
            }
        }
        waitFor("Parent article")
    }

    private fun openRelatedFromBottomOfParent(): Int {
        waitFor("Parent article")
        compose.onNodeWithText("Parent article").performScrollTo().performClick()
        val parent = compose.runOnIdle { checkNotNull(reader.state.article) }
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        lateinit var linkPoint: Point
        var parentScrollY = 0
        compose.waitUntil("related footer link is visible and the parent scroll position is saved", 10_000) {
            val view = compose.runOnUiThread { currentWebView() } ?: return@waitUntil false
            val point = webTargetPoint(view, "footer a.reader-related") ?: return@waitUntil false
            val savedScrollY = compose.runOnUiThread {
                view.scrollY.takeIf { currentWebView() === view && it == reader.articleScroll(parent).first } ?: 0
            }
            if (savedScrollY > 0) {
                linkPoint = point
                parentScrollY = savedScrollY
            }
            savedScrollY > 0
        }
        assertTrue(device.click(linkPoint.x, linkPoint.y))
        compose.waitUntil("footer tap opens the related article", 10_000) {
            compose.runOnIdle { reader.state.article?.id == 3L }
        }
        compose.onNodeWithText("Related article").assertIsDisplayed()
        return parentScrollY
    }

    private fun webTargetPoint(view: WebView, selector: String): Point? {
        val coordinates = evaluateWebScript(
            view,
            """(() => {
                const target = document.querySelector(${JSONObject.quote(selector)});
                if (!target) return null;
                target.scrollIntoView({block: 'center'});
                const {left, top, width, height} = target.getBoundingClientRect();
                const x = left + width / 2, y = top + height / 2;
                return target.contains(document.elementFromPoint(x, y)) ? [x, y, innerWidth] : null;
            })()""",
        ) ?: return null
        if (coordinates == "null") return null
        val point = JSONArray(coordinates)
        return compose.runOnUiThread {
            if (currentWebView() !== view) return@runOnUiThread null
            val origin = IntArray(2).also(view::getLocationOnScreen)
            val scale = view.width / point.getDouble(2)
            Point(origin[0] + (point.getDouble(0) * scale).roundToInt(), origin[1] + (point.getDouble(1) * scale).roundToInt())
        }
    }

    private fun evaluateWebScript(view: WebView, script: String): String? {
        val result = CompletableFuture<String>()
        val javascriptWasEnabled = compose.runOnUiThread {
            view.settings.javaScriptEnabled.also {
                view.settings.javaScriptEnabled = true
                view.evaluateJavascript(script) { value -> result.complete(value) }
            }
        }
        return try {
            result.get(1, TimeUnit.SECONDS)
        } catch (_: TimeoutException) {
            null
        } finally {
            compose.runOnUiThread {
                if (view.isAttachedToWindow) view.settings.javaScriptEnabled = javascriptWasEnabled
            }
        }
    }

    private fun currentWebView(group: ViewGroup = compose.activity.window.decorView as ViewGroup): WebView? =
        (0 until group.childCount).firstNotNullOfOrNull { index ->
            when (val view = group.getChildAt(index)) {
                is WebView -> view
                is ViewGroup -> currentWebView(view)
                else -> null
            }
        }

    @Test
    fun tagFieldLabelFitsOnOneLineOnANarrowScreenWithLargeText() {
        launchReader(narrow = true) { """{"cards":[]}""" }
        compose.onNodeWithText("Tags").performScrollTo().performClick()
        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNode(hasText("Tag") or hasText("Tag (e.g. photography)"), useUnmergedTree = true)
            .assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        assertEquals(1, layouts.single().lineCount)
    }

    @Test
    fun savedStateReopensArticleWithAFreshReaderAndBackReturnsToItsFeed() {
        val restoration = StateRestorationTester(compose)
        val article = """{"ID":1,"site_ID":2,"title":"Example article","content":"Article body"}"""
        val online = MutableStateFlow(true)
        val prefs = compose.activity.getSharedPreferences("reader_saved_posts", Context.MODE_PRIVATE)
        prefs.edit().remove("posts").commit()
        try {
            launchReader(networkChanges = online, restoration = restoration, recreateReader = true) { path ->
                if (!online.value) throw IOException("No network")
                when (path) {
                    "/wpcom/v2/read/streams/discover" -> """{"cards":[{"type":"post","data":$article}]}"""
                    "/rest/v1.2/read/sites/2/posts/1/" -> article.replace("Example article", "Updated article")
                    else -> error("Unexpected Reader request: $path")
                }
            }
            waitFor("Example article")
            compose.onNodeWithText("Example article").performClick()
            compose.onNodeWithText("Save").performScrollTo().performClick()
            waitFor("Remove save")
            compose.onNodeWithText("Discover").assertDoesNotExist()
            val original = reader

            restoration.emulateSavedInstanceStateRestore()

            compose.runOnIdle { check(reader !== original) }
            waitFor("Updated article")
            compose.onNodeWithText("Discover").assertDoesNotExist()

            online.value = false
            restoration.emulateSavedInstanceStateRestore()

            waitFor("Example article")
            compose.onNodeWithText("Remove save").assertIsDisplayed()
            compose.onNodeWithText("Back").performClick()
            compose.onNodeWithText("Discover").assertIsSelected()
        } finally {
            prefs.edit().remove("posts").commit()
        }
    }

    @Test
    fun articleCanCopyItsLink() {
        val url = "https://example.org/article"
        launchReader {
            """{"cards":[{"type":"post","data":{"ID":1,"site_ID":2,"title":"Example article","URL":"$url","content":"Article"}}]}"""
        }
        waitFor("Example article")
        compose.onNodeWithText("Example article").performClick()
        compose.onNodeWithText("Share").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("More").performScrollTo().performClick()
        compose.onNodeWithText("Copy link").performClick()
        compose.runOnIdle {
            val clipboard = compose.activity.getSystemService(ClipboardManager::class.java)
            assertEquals(url, clipboard?.primaryClip?.getItemAt(0)?.text)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
            val clipboardPreview = By.res("com.android.systemui", "clipboard_preview")
            device.wait(Until.findObject(clipboardPreview), 2_000)?.let {
                device.findObject(By.text("Example article")).click()
                check(device.wait(Until.gone(clipboardPreview), 2_000))
            }
        }
    }

    @Test
    fun emptyFollowingLinksToDiscover() {
        launchReader("test") { path ->
            if (path.endsWith("/following")) """{"posts":[]}""" else """{"cards":[]}"""
        }
        waitFor("No articles found.")
        compose.onNodeWithText("Following").performClick()
        waitFor("Explore Discover")
        compose.onNodeWithText("Explore Discover").performClick()
        compose.onNodeWithText("Discover").assertIsSelected()
    }

    @Test
    fun signedInCardCanLikeSaveAndFollowWithoutOpeningTheArticle() {
        launchReader("test") { path ->
            when (path) {
                "/wpcom/v2/read/streams/discover" ->
                    """{"cards":[{"type":"post","data":{"ID":1,"site_ID":2,"title":"Example article",
                        "URL":"https://example.org","likes_enabled":true,"like_count":3}}]}"""
                "/rest/v1.3/read/menu" -> "{}"
                "/rest/v1.1/sites/2/posts/1/likes/new", "/rest/v1.1/sites/2/follows/new" -> "{}"
                "/wpcom/v2/read/saved/keys" -> """{"keys":[]}"""
                "/wpcom/v2/read/saved/new" -> """{"saved":true,"key":{"blog_id":2,"post_id":1}}"""
                else -> error("Unexpected Reader request: $path")
            }
        }
        waitFor("Like (3)")
        compose.onNodeWithText("Like (3)").performClick()
        waitFor("Unlike (4)")
        waitFor("Save")
        compose.onNodeWithText("Save").performClick()
        waitFor("Remove save")
        compose.onNodeWithText("More").performScrollTo().performClick()
        compose.onNodeWithText("Follow site").performClick()
        compose.waitUntil(5_000) { compose.runOnIdle { !reader.state.updating && reader.state.posts.single().following } }
        compose.onNodeWithText("More").performScrollTo().performClick()
        compose.onNodeWithText("Unfollow site").assertIsDisplayed()
        compose.runOnIdle { assertEquals(null, reader.state.article) }
    }

    @Test
    fun cardWaitsForBookmarkStatusBeforeAllowingRemoval() {
        val releaseKeys = CountDownLatch(1)
        launchReader("test") { path ->
            when (path) {
                "/wpcom/v2/read/streams/discover" -> """{"cards":[{"type":"post","data":{"ID":1,"site_ID":2,"title":"Saved article"}}]}"""
                "/rest/v1.3/read/menu" -> "{}"
                "/wpcom/v2/read/saved/keys" -> {
                    check(releaseKeys.await(10, TimeUnit.SECONDS))
                    """{"keys":[{"blog_id":2,"post_id":1}]}"""
                }
                else -> error("Unexpected Reader request: $path")
            }
        }
        try {
            waitFor("Bookmark")
            compose.onNodeWithText("Bookmark").assertIsNotEnabled()
        } finally {
            releaseKeys.countDown()
        }
        waitFor("Remove save")
    }

    @Test
    fun commentDialogAndDraftSurviveSavedStateRestoration() {
        val restoration = StateRestorationTester(compose)
        launchReader("test", restoration = restoration) { path ->
            when (path) {
                "/wpcom/v2/read/streams/discover" ->
                    """{"cards":[{"type":"post","data":{"ID":1,"site_ID":2,"title":"An article",
                        "discussion":{"comments_open":true}}}]}"""
                "/rest/v1.1/sites/2/posts/1/replies" -> """{"found":0,"comments":[]}"""
                "/wpcom/v2/read/saved/keys" -> """{"keys":[]}"""
                "/rest/v1.3/read/menu" -> "{}"
                else -> error("Unexpected Reader request: $path")
            }
        }
        waitFor("Comments (0)")
        compose.onNodeWithText("Comments (0)").performClick()
        compose.onNodeWithText("Write a comment").performTextInput("Unsent reply")
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithText("Comments").assertIsDisplayed()
        compose.onNodeWithText("Unsent reply").assertIsDisplayed()
    }

    @Test
    fun commentReplyKeepsItsTargetAcrossRestorationAndPostsToTheThread() {
        val restoration = StateRestorationTester(compose)
        val postedToThread = AtomicBoolean(false)
        val releaseComments = CountDownLatch(1)
        launchReader("test", restoration = restoration) { path ->
            when (path) {
                "/wpcom/v2/read/streams/discover" ->
                    """{"cards":[{"type":"post","data":{"ID":1,"site_ID":2,"title":"An article","content":"Body",
                        "discussion":{"comments_open":true,"comment_count":1}}}]}"""
                "/rest/v1.1/sites/2/posts/1/replies" -> {
                    check(releaseComments.await(10, TimeUnit.SECONDS))
                    """{"found":1,"comments":[{"ID":9,"author":{"name":"Alice"},"content":"First comment"}]}"""
                }
                "/rest/v1.1/sites/2/comments/9/replies/new" -> {
                    postedToThread.set(true)
                    "{}"
                }
                "/rest/v1.3/read/menu" -> "{}"
                "/wpcom/v2/read/saved/keys" -> """{"keys":[]}"""
                else -> error("Unexpected Reader request: $path")
            }
        }
        waitFor("Comments (1)", "comments button is available before opening the dialog")
        try {
            compose.onNodeWithText("Comments (1)").performClick()
            compose.onNodeWithText("Comments").assertIsDisplayed()
        } finally {
            releaseComments.countDown()
        }
        val replyToAlice = hasText("Reply to Alice") and hasClickAction()
        compose.waitUntil("Alice's comment offers Reply before restoration", 5_000) {
            compose.onAllNodes(replyToAlice).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNode(replyToAlice).performClick()
        compose.onNodeWithText("Cancel reply to Alice").assertIsDisplayed()
        restoration.emulateSavedInstanceStateRestore()
        waitFor("Cancel reply to Alice", "reply target is retained after restoration")
        waitFor("First comment", "first comment is visible after restoration")
        compose.onNode(hasSetTextAction()).performTextInput("Thread reply")
        val postReply = hasText("Post reply") and isEnabled()
        compose.waitUntil("Post reply is enabled after entering the reply", 5_000) {
            compose.onAllNodes(postReply).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNode(postReply).performClick()
        waitFor("Write a comment", "composer resets after posting the thread reply")
        assertTrue(postedToThread.get())
        compose.onNodeWithText("Cancel reply to Alice").assertDoesNotExist()
    }

    @Test
    fun backFromSiteAndListStreamsReturnsToTheirParentFeeds() {
        launchReader("test") { path ->
            when (path) {
                "/wpcom/v2/read/streams/discover" -> """{"cards":[]}"""
                "/rest/v1.3/read/menu" ->
                    """{"subscribed":{"one":{"type":"list","owner":"alice","slug":"design","title":"Design"}}}"""
                "/wpcom/v2/read/saved/keys" -> """{"keys":[]}"""
                "/rest/v1.2/read/following/mine" ->
                    """{"subscriptions":[{"blog_ID":42,"name":"Subscribed site"}],"total_subscriptions":1}"""
                "/rest/v1.2/read/sites/42/posts", "/rest/v1.2/read/list/alice/design/posts" -> """{"posts":[]}"""
                else -> error("Unexpected Reader request: $path")
            }
        }
        compose.onNodeWithText("Subscriptions").performScrollTo().performClick()
        waitFor("Subscribed site")
        compose.onNodeWithText("Subscribed site").performClick()
        waitFor("No articles found.")
        compose.onNodeWithText("Back").performClick()
        compose.onNodeWithText("Subscriptions").assertIsSelected()
        waitFor("Subscribed site")
        compose.onNodeWithText("Lists").performScrollTo().performClick()
        waitFor("Design")
        compose.onNodeWithText("Design").performClick()
        waitFor("No articles found.")
        compose.onNodeWithText("Back").performClick()
        waitFor("Design")
        compose.runOnIdle { assertEquals(ReaderFeed.Lists, reader.state.feed) }
    }

    @Test
    fun backFromSiteKeepsLoadedPagesAndTheNextCursor() {
        var requests = 0
        launchReader { path ->
            when (path) {
                "/wpcom/v2/read/streams/discover" -> when (++requests) {
                    1 -> """{"cards":[{"type":"post","data":{"ID":1,"site_ID":2,"title":"First","site_name":"Example Site"}}],"next_page_handle":"second"}"""
                    2 -> """{"cards":[{"type":"post","data":{"ID":2,"site_ID":2,"title":"Second"}}],"next_page_handle":"third"}"""
                    else -> error("Back should restore the loaded Discover feed without requesting it again")
                }
                "/rest/v1.2/read/sites/2/posts" -> """{"posts":[]}"""
                else -> error("Unexpected Reader request: $path")
            }
        }
        waitFor("Load more")
        compose.onNodeWithText("Load more").performClick()
        compose.waitUntil(5_000) { compose.runOnIdle { reader.state.next == "third" } }
        compose.onNodeWithText("Example Site").performClick()
        waitFor("No articles found.")
        compose.onNodeWithText("Back").performClick()
        compose.runOnIdle {
            assertEquals(listOf("First", "Second"), reader.state.posts.map { it.titleHtml })
            assertEquals("third", reader.state.next)
        }
    }

    @Test
    fun articleSiteHeadingReturnsToTheCurrentlyOpenSiteStream() {
        launchReader { path ->
            when (path) {
                "/wpcom/v2/read/streams/discover" ->
                    """{"cards":[{"type":"post","data":{"ID":1,"site_ID":2,"title":"Discover article","site_name":"Find Site"}}]}"""
                "/rest/v1.2/read/sites/2/posts" ->
                    """{"posts":[{"ID":2,"site_ID":2,"title":"Site article","site_name":"Example Site","content":"Body"}]}"""
                else -> error("Unexpected Reader request: $path")
            }
        }
        waitFor("Find Site")
        compose.onNodeWithText("Find Site").performClick()
        waitFor("Site article")
        compose.onNodeWithText("Site article").performClick()
        compose.runOnIdle { assertEquals(2L, reader.state.article?.id) }
        compose.onNodeWithText("Example Site").performClick()
        compose.runOnIdle {
            assertEquals(null, reader.state.article)
            assertEquals("rest/v1.2/read/sites/2/posts", (reader.state.feed as ReaderFeed.Site).site.path)
            assertEquals(listOf(2L), reader.state.posts.map { it.id })
        }
    }

    @Test
    fun removingALocalBookmarkInASiteStreamAlsoRemovesItFromTheParentSavedFeed() {
        val post = """{"ID":987,"site_ID":654,"site_name":"Bookmark Site","title":"Bookmark article"}"""
        launchReader { path ->
            when (path) {
                "/wpcom/v2/read/streams/discover" -> """{"cards":[{"type":"post","data":$post}]}"""
                "/rest/v1.2/read/sites/654/posts" -> """{"posts":[$post]}"""
                else -> error("Unexpected Reader request: $path")
            }
        }
        waitFor("Bookmark article")
        compose.runOnIdle {
            val article = reader.state.posts.single()
            if (!reader.state.isSaved(article)) reader.toggleSave(article)
        }
        compose.onNodeWithText("Saved").performScrollTo().performClick()
        waitFor("Bookmark Site")
        compose.onNodeWithText("Bookmark Site").performClick()
        waitFor("Remove save")
        compose.onNodeWithText("Remove save").performClick()
        compose.onNodeWithText("Back").performClick()
        compose.runOnIdle {
            assertEquals(ReaderFeed.Saved, reader.state.feed)
            assertEquals(false, reader.state.posts.any { it.id == 987L })
        }
    }

    @Test
    fun disconnectedFeedShowsOfflineStatus() {
        launchReader(networkChanges = MutableStateFlow(false)) { throw IOException("No network") }
        waitFor("No internet connection. Some content may be unavailable while offline.")
        compose.onNodeWithText("Couldn’t load this feed. Try again.").assertDoesNotExist()
    }

    @Test
    fun articleReadingPreferencesPersistTheSelectedTextSize() {
        val preferences = compose.activity.getSharedPreferences("reader_display", Context.MODE_PRIVATE)
        preferences.edit().clear().commit()
        try {
            launchReader {
                """{"cards":[{"type":"post","data":{"ID":1,"site_ID":2,"title":"An article","content":"Body"}}]}"""
            }
            waitFor("An article")
            compose.onNodeWithText("An article").performClick()
            compose.onNodeWithText("More").performScrollTo().performClick()
            compose.onNodeWithText("Larger text").performClick()
            compose.runOnIdle { assertEquals(120, preferences.getInt("zoom", 100)) }
        } finally {
            preferences.edit().clear().commit()
        }
    }

    @Test
    fun articleDisplaySettingsSelectAndPersistMoreThemesAndFonts() {
        val preferences = compose.activity.getSharedPreferences("reader_display", Context.MODE_PRIVATE)
        preferences.edit().clear().commit()
        try {
            launchReader {
                """{"cards":[{"type":"post","data":{"ID":1,"site_ID":2,"title":"Display article","content":"Body"}}]}"""
            }
            waitFor("Display article")
            compose.onNodeWithText("Display article").performClick()
            compose.onNodeWithText("More").performScrollTo().performClick()
            compose.onNodeWithText("Display settings").performClick()
            compose.onNodeWithText("Sepia").performScrollTo().performClick()
            compose.onNodeWithText("Sepia").assertIsSelected()
            compose.onNodeWithText("Monospace").performScrollTo().performClick()
            compose.onNodeWithText("Monospace").assertIsSelected()
            compose.onNodeWithText("Done").performClick()
            compose.onNodeWithText("Back").performClick()
            compose.onNodeWithText("Display article").performClick()
            compose.onNodeWithText("More").performScrollTo().performClick()
            compose.onNodeWithText("Display settings").performClick()
            compose.onNodeWithText("Sepia").performScrollTo().assertIsSelected()
            compose.onNodeWithText("Monospace").performScrollTo().assertIsSelected()
        } finally {
            preferences.edit().clear().commit()
        }
    }

    @Test
    fun moreMenuOffersReportBlockAndTranslateAndBlockingRemovesPosts() {
        val preferences = compose.activity.getSharedPreferences("reader_blocks", Context.MODE_PRIVATE)
        preferences.edit().clear().commit()
        val blockedSite = AtomicBoolean(false)
        try {
            val author = """{"ID":1,"site_ID":2,"title":"Article by author","URL":"https://example.org/a","author":{"ID":7}}"""
            val site = """{"ID":2,"site_ID":2,"title":"Other article from site","URL":"https://example.org/b","author":{"ID":8}}"""
            launchReader("test") { path ->
                when (path) {
                    "/wpcom/v2/read/streams/discover" -> """{"cards":[{"type":"post","data":$author},{"type":"post","data":$site}]}"""
                    "/rest/v1.3/read/menu" -> "{}"
                    "/wpcom/v2/read/saved/keys" -> """{"keys":[]}"""
                    "/rest/v1.1/me" -> """{"ID":42}"""
                    "/rest/v1.1/me/block/sites/2/new" -> """{"success":${blockedSite.compareAndSet(false, true)}}"""
                    else -> error("Unexpected Reader request: $path")
                }
            }
            waitFor("Article by author")
            compose.onNodeWithText("Article by author").performClick()
            compose.onNodeWithText("More").performScrollTo().performClick()
            compose.onNodeWithText("Translate").performScrollTo().performClick()
            compose.onNodeWithText("Open in browser").assertIsDisplayed()
            compose.onNodeWithText("Cancel").performClick()
            compose.onNodeWithText("More").performScrollTo().performClick()
            compose.onNodeWithText("Report post").performScrollTo().performClick()
            compose.onNodeWithText("Open form").assertIsDisplayed()
            compose.onNodeWithText("Cancel").performClick()
            compose.onNodeWithText("More").performScrollTo().performClick()
            compose.onNodeWithText("Block user").performScrollTo().performClick()
            compose.onNodeWithText("Block").performClick()
            waitFor("Other article from site")
            compose.onNodeWithText("Article by author").assertDoesNotExist()
            compose.onNodeWithText("More").performScrollTo().performClick()
            compose.onNodeWithText("Block site").performScrollTo().performClick()
            compose.onNodeWithText("Block").performClick()
            waitFor("No articles found.")
            assertEquals(true, blockedSite.get())
        } finally {
            preferences.edit().clear().commit()
        }
    }

    private fun launchReader(
        token: String? = null,
        networkChanges: StateFlow<Boolean> = MutableStateFlow(true),
        restoration: StateRestorationTester? = null,
        narrow: Boolean = false,
        recreateReader: Boolean = false,
        locale: Locale? = null,
        useDeviceNetwork: Boolean = false,
        response: (String) -> String,
    ) {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(response(request.url.encodedPath).toResponseBody()).build()
        }.build()
        val application = compose.activity.application
        fun newReader() = if (useDeviceNetwork) ReaderViewModel(application, ReaderApi(client))
            else ReaderViewModel(application, ReaderApi(client), { networkChanges.value }, networkChanges)
        if (recreateReader) {
            checkNotNull(restoration).setContent {
                val current = remember { newReader().also { reader = it } }
                DisposableEffect(current) { onDispose { current.viewModelScope.cancel() } }
                ReaderScreen(current, close = {})
            }
            return
        }
        reader = newReader()
        if (restoration == null) {
            compose.setContent {
                if (narrow) {
                    CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 2f)) {
                        Box(Modifier.width(320.dp)) { ReaderScreen(reader, close = {}) }
                    }
                } else if (locale != null) {
                    val configuration = Configuration(LocalConfiguration.current).apply { setLocale(locale) }
                    CompositionLocalProvider(LocalConfiguration provides configuration) {
                        ReaderScreen(reader, close = {}, accessToken = token?.let { { it } })
                    }
                } else {
                    ReaderScreen(reader, close = {}, accessToken = token?.let { { it } })
                }
            }
        } else {
            restoration.setContent { ReaderScreen(reader, close = {}, accessToken = token?.let { { it } }) }
        }
    }

    private fun waitFor(text: String, step: String? = null) =
        compose.waitUntil(listOfNotNull(step, "exactly one node with text \"$text\"").joinToString(": "), 5_000) {
            hasUniqueText(text)
        }

    private fun hasUniqueText(text: String) =
        runCatching { compose.onNodeWithText(text).fetchSemanticsNode() }.isSuccess
}
