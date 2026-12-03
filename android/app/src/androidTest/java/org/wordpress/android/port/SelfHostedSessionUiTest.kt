package org.wordpress.android.port

import android.app.Activity
import android.app.Application
import android.net.ConnectivityManager
import android.os.Bundle
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.text.AnnotatedString
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import java.io.IOException
import java.time.Instant
import java.util.Date
import java.util.TimeZone
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SelfHostedSessionUiTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test
    @SdkSuppress(minSdkVersion = 29)
    fun scheduledPostShowsTheSiteTimeInListPreviewAndSettings() {
        val siteTimeZone = AtomicReference("Australia/Sydney")
        val post = """{"id":42,"status":"future","date_gmt":"2099-06-01T16:30:00",
            "title":{"raw":"Site time example","rendered":"Site time example"},"content":{"raw":"","rendered":""}}"""
        fun postFor(zone: String) = if (zone == "America/Los_Angeles") {
            JSONObject(post).put("date", "2099-06-01T09:30:00").toString()
        } else post
        val transport = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val zone = siteTimeZone.get()
            val body = when (request.url.encodedPath) {
                "/wp-json/wp/v2/posts" -> "[${postFor(zone)}]"
                "/wp-json/wp/v2/posts/42" -> postFor(zone)
                "/wp-json/wp/v2/settings" -> """{"title":"Sydney site","timezone":"$zone"}"""
                "/wp-json/wp/v2/types" -> "{}"
                "/wp-json/wp/v2/users/me" -> """{"id":1,"capabilities":{}}"""
                else -> error("Unexpected route: ${request.url.encodedPath}")
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body(body.toResponseBody()).build()
        }.build()
        withRestoredSession(transport) {
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val locale = context.resources.configuration.locales[0]
            val date = Date.from(Instant.parse("2099-06-01T16:30:00Z"))
            fun labelFor(zoneId: String): String {
                val zone = TimeZone.getTimeZone(zoneId)
                val time = android.text.format.DateFormat.getTimeFormat(context)
                    .apply { timeZone = zone }.format(date)
                val day = java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM, locale)
                    .apply { timeZone = zone }.format(date)
                return android.icu.text.RelativeDateTimeFormatter.getInstance(locale).combineDateAndTime(day, time)
            }
            fun String.withNormalizedSpaces() = map { if (it.isWhitespace()) ' ' else it }.joinToString("")
            fun scheduledShowing(label: String) = SemanticsMatcher("Scheduled label showing $label") { node ->
                node.config.getOrNull(SemanticsProperties.Text)?.any {
                    it.text.withNormalizedSpaces() == "Scheduled · $label".withNormalizedSpaces()
                } == true
            }
            val label = labelFor(siteTimeZone.get())
            val scheduled = scheduledShowing(label)

            waitFor("My Site")
            compose.onNodeWithText("Posts").performClick()
            waitFor("Site time example")
            capturePostRegressionScreenshot("post-site-time-list")
            val listShowsSiteTime = compose.onAllNodes(scheduled).fetchSemanticsNodes().isNotEmpty()
            compose.onNodeWithText("Site time example").performClick()
            waitFor("Edit post")
            capturePostRegressionScreenshot("post-site-time-preview")
            val previewShowsSiteTime = compose.onAllNodes(scheduled).fetchSemanticsNodes().isNotEmpty()
            compose.onNodeWithText("Edit post").performClick()
            compose.onNodeWithText("More").performScrollTo().performClick()
            compose.onNodeWithText("Post Settings").performClick()
            waitFor(label)
            compose.onNodeWithText(label).performScrollTo().assertIsDisplayed()
            capturePostRegressionScreenshot("post-site-time-settings")

            assertTrue("The post list should show the site time $label", listShowsSiteTime)
            assertTrue("The preview should show the site time $label", previewShowsSiteTime)

            compose.onNodeWithText("Done").performClick()
            compose.onNodeWithText("Cancel").performClick()
            compose.onNodeWithText("Back to posts").performClick()
            siteTimeZone.set("America/Los_Angeles")
            val refreshed = scheduledShowing(labelFor(siteTimeZone.get()))
            compose.onNodeWithText("Refresh").performClick()
            compose.waitUntil(10_000) { compose.onAllNodes(refreshed).fetchSemanticsNodes().isNotEmpty() }
            compose.onNode(refreshed).assertIsDisplayed()
            compose.onNodeWithText("Site time example").performClick()
            waitFor("Edit post")
            compose.onNode(refreshed).assertIsDisplayed()
        }
    }

    @Test
    fun backAndRelaunchKeepConnectionUntilDisconnected() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val device = UiDevice.getInstance(instrumentation)
        val store = SelfHostedSessionStore(context)
        store.save(SelfHostedCredentials("https://127.0.0.1:1/wp-json/", "test-user", "test-app-password"))
        try {
            ActivityScenario.launch(MainActivity::class.java).use {
                assertConnected()
                compose.onNodeWithText("Posts").performClick()
                waitFor("Refresh")
                device.pressBack()
                assertTrue("Back should leave the app", device.wait(Until.gone(By.pkg(context.packageName).depth(0)), 5_000))
            }
            ActivityScenario.launch(MainActivity::class.java).use {
                assertConnected()
                compose.onNodeWithText("Me").performClick()
                compose.onNodeWithText("Disconnect site").performClick()
                compose.onNodeWithText("Disconnect").performClick()
                waitFor("Connect your site")
            }
            ActivityScenario.launch(MainActivity::class.java).use {
                compose.onNodeWithText("Connect your site").assertIsDisplayed()
                compose.onNodeWithText("Disconnect").assertDoesNotExist()
            }
        } finally {
            store.clear()
        }
    }

    @Test
    fun restoringWithoutAViewModelReturnsToSiteSettingsForTheSavedConnection() {
        val store = SelfHostedSessionStore(InstrumentationRegistry.getInstrumentation().targetContext)
        store.save(SelfHostedCredentials("https://127.0.0.1:1/wp-json/", "test-user", "test-app-password"))
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                assertConnected()
                compose.onNodeWithText("Site settings").performClick()
                waitFor("Try again")

                scenario.onActivity { it.viewModelStore.clear() }
                scenario.recreate()

                waitFor("Try again")
                compose.onNodeWithText("Site settings").assertIsDisplayed()
                compose.onNodeWithText("Back").performClick()
                assertConnected()
            }
        } finally {
            store.clear()
        }
    }

    @Test
    @SdkSuppress(minSdkVersion = 29)
    fun restoringWithoutAViewModelReopensTheNotificationsGate() {
        assertGateIsRestored("Notifications", "Sign in to WordPress.com to view account notifications.")
    }

    @Test
    @SdkSuppress(minSdkVersion = 29)
    fun restoringWithoutAViewModelReopensTheStatsGate() {
        assertGateIsRestored(
            "Stats",
            "Stats require a WordPress.com session and a site with Jetpack Stats. " +
                "A self-hosted application password can’t access WordPress.com stats.",
        )
    }

    private fun assertGateIsRestored(destination: String, message: String) {
        withRestoredSession(customPostTransport(hasBooks = { false })) { scenario ->
            waitFor("My Site")
            compose.onNodeWithText("Posts").performClick()
            waitFor("All posts")
            val gate = hasText(destination) and isEnabled()
            compose.waitUntil(5_000) { compose.onAllNodes(gate).fetchSemanticsNodes().size == 1 }
            compose.onNode(gate).performScrollTo().performClick()
            compose.onNodeWithText(message).assertIsDisplayed()

            scenario.onActivity { it.viewModelStore.clear() }
            scenario.recreate()

            waitFor(message)
            compose.onNodeWithText(message).assertIsDisplayed()
            compose.onNodeWithText("Back to posts").performClick()
            compose.onNodeWithText("All posts").assertIsDisplayed()
        }
    }

    @Test
    @SdkSuppress(minSdkVersion = 29)
    fun backingOutOfRestoredMediaDoesNotOfferPostCreationToASubscriber() {
        withRestoredSession(customPostTransport(restrictPosts = { true })) { scenario ->
            waitFor("My Site")
            compose.onNodeWithText("Posts").performClick()
            waitFor("Media library")
            compose.onNodeWithText("New post").assertDoesNotExist()
            compose.onNodeWithText("Media library").performClick()
            waitFor("Back to posts")

            scenario.onActivity { it.viewModelStore.clear() }
            scenario.recreate()

            waitFor("Back to posts")
            compose.onNodeWithText("Back to posts").performClick()
            waitFor("Media library")
            compose.onNodeWithText("New post").assertDoesNotExist()
        }
    }

    @Test
    @SdkSuppress(minSdkVersion = 29)
    fun restoringWithoutAViewModelReopensMediaWithItsSearch() {
        val holdRestore = AtomicBoolean(false)
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val transport = customPostTransport(postRequest = { _, _ ->
            if (holdRestore.compareAndSet(true, false)) {
                started.countDown()
                check(release.await(15, TimeUnit.SECONDS))
            }
            "[]"
        })
        withRestoredSession(transport) { scenario ->
            waitFor("My Site")
            compose.onNodeWithText("Posts").performClick()
            waitFor("Media library")
            compose.onNodeWithText("Media library").performClick()
            waitFor("Search media")
            compose.onNode(hasText("Search media") and hasSetTextAction()).performTextReplacement("portrait")
            waitFor("No Results for “portrait”")

            holdRestore.set(true)
            try {
                scenario.onActivity { it.viewModelStore.clear() }
                scenario.recreate()
                assertTrue(started.await(5, TimeUnit.SECONDS))
                capturePostRegressionScreenshot("round4-restore")
                compose.onNodeWithText("Connect your site").assertDoesNotExist()
                compose.onNodeWithText("Restoring media library…").assertIsDisplayed()
            } finally {
                release.countDown()
            }

            waitFor("No Results for “portrait”")
            compose.onNode(hasText("portrait") and hasSetTextAction()).assertExists()
            capturePostRegressionScreenshot("round4-restored-search")
        }
    }

    @Test
    @SdkSuppress(minSdkVersion = 29)
    fun restoringMediaOfflineKeepsTheSearchForRetry() {
        val online = AtomicBoolean(true)
        withRestoredSession(customPostTransport(online = online::get)) { scenario ->
            waitFor("My Site")
            compose.onNodeWithText("Posts").performClick()
            waitFor("Media library")
            compose.onNodeWithText("Media library").performClick()
            waitFor("Search media")
            compose.onNode(hasText("Search media") and hasSetTextAction()).performTextReplacement("portrait")
            waitFor("No Results for “portrait”")

            online.set(false)
            scenario.onActivity { it.viewModelStore.clear() }
            scenario.recreate()

            waitFor("Back to posts")
            compose.onNode(hasText("portrait") and hasSetTextAction()).assertExists()
            online.set(true)
            compose.onNodeWithText("Refresh").performClick()
            waitFor("No Results for “portrait”")
            compose.onNodeWithText("Back to posts").performClick()
            waitFor("New post")
            compose.onNodeWithText("No published posts yet.").assertDoesNotExist()
        }
    }

    @Test
    @SdkSuppress(minSdkVersion = 29)
    fun restoringWithoutAViewModelKeepsUnsavedMediaDetails() {
        val media = """{"id":42,"source_url":"https://example.org/diagram.png","mime_type":"image/png","title":{"raw":"Diagram"}}"""
        val transport = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val response = when (request.url.encodedPath) {
                "/wp-json/" -> """{"gmt_offset":"0","timezone_string":""}"""
                "/wp-json/wp/v2/posts" -> "[]"
                "/wp-json/wp/v2/types" -> "{}"
                "/wp-json/wp/v2/settings" -> """{"title":"Media site","timezone":"UTC"}"""
                "/wp-json/wp/v2/media" -> "[$media]"
                "/wp-json/wp/v2/media/42" -> media
                else -> error("Unexpected route: ${request.url.encodedPath}")
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body(response.toResponseBody()).build()
        }.build()
        withRestoredSession(transport) { scenario ->
            waitFor("My Site")
            compose.onNodeWithText("Posts").performScrollTo().performClick()
            waitFor("Media library")
            compose.onNodeWithText("Media library").performClick()
            waitFor("Diagram")
            compose.onNodeWithText("Diagram").performClick()
            compose.onNodeWithText("Details").performClick()
            val title = compose.onNode(hasSetTextAction() and hasText("Title"))
            val caption = compose.onNode(hasSetTextAction() and hasText("Caption"))
            title.performScrollTo().performTextReplacement("Unsaved diagram")
            caption.performScrollTo().performTextReplacement("A caption that has not been saved")

            scenario.onActivity { it.viewModelStore.clear() }
            scenario.recreate()

            waitFor("Back to library")
            title.performScrollTo().assertTextContains("Unsaved diagram")
            caption.performScrollTo().assertTextContains("A caption that has not been saved")
            compose.onNodeWithText("Back to library").performClick()
            waitFor("Discard changes?")
        }
    }

    @Test
    @SdkSuppress(minSdkVersion = 29)
    fun aSecondProcessDeathWhileMediaIsRestoringKeepsTheDraft() {
        val holdRestore = AtomicBoolean()
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val snapshot = AtomicReference<Bundle>()
        val transport = mediaTransport(postsStatus = {
            if (holdRestore.compareAndSet(true, false)) {
                started.countDown()
                check(release.await(20, TimeUnit.SECONDS))
            }
            200
        })
        withRestoredSession(transport, snapshot) { scenario ->
            editMediaTitle()
            holdRestore.set(true)
            try {
                scenario.onActivity { it.viewModelStore.clear() }
                scenario.recreate()
                assertTrue(started.await(10, TimeUnit.SECONDS))
                scenario.onActivity {
                    snapshot.set(Bundle().also { saved ->
                        InstrumentationRegistry.getInstrumentation().callActivityOnSaveInstanceState(it, saved)
                    })
                    it.viewModelStore.clear()
                }
            } finally {
                release.countDown()
            }
            scenario.recreate()
            waitFor("Unsaved diagram")
        }
    }

    @Test
    @SdkSuppress(minSdkVersion = 29)
    fun restoredDetailsOpenTheSelectedImageFromALaterPage() {
        withRestoredSession(mediaTransport(paged = true)) { scenario ->
            editMediaTitle()
            scenario.onActivity { it.viewModelStore.clear() }
            scenario.recreate()
            waitFor("Back to library")
            compose.waitUntil(10_000) {
                compose.onNodeWithText("Open viewer").fetchSemanticsNode().config
                    .let { androidx.compose.ui.semantics.SemanticsProperties.Disabled !in it }
            }
            compose.onNodeWithText("Open viewer").performScrollTo().performClick()
            waitFor("Close viewer")
            compose.onNodeWithText("Diagram").assertIsDisplayed()
        }
    }

    @Test
    @SdkSuppress(minSdkVersion = 29)
    fun reconnectingAsTheSameAccountRecoversTheUnsavedMediaDraft() {
        val rejectPassword = AtomicBoolean()
        withRestoredSession(mediaTransport(postsStatus = { if (rejectPassword.get()) 401 else 200 })) { scenario ->
            editMediaTitle()
            rejectPassword.set(true)
            scenario.onActivity { it.viewModelStore.clear() }
            scenario.recreate()
            waitFor("Reconnect your site")
            compose.onNodeWithText("Reconnect").performClick()
            waitFor("Connect your site")
            rejectPassword.set(false)
            scenario.onActivity {
                ViewModelProvider(it)[PostingViewModel::class]
                    .connect("https://example.org", "TEST-USER", "new-test-password")
            }
            waitFor("Unsaved diagram")
        }
    }

    @Test
    @SdkSuppress(minSdkVersion = 29)
    fun restartingInDemoMediaKeepsTheOtherSitesPendingDraft() {
        val rejectPassword = AtomicBoolean()
        withRestoredSession(mediaTransport(postsStatus = { if (rejectPassword.get()) 401 else 200 })) { scenario ->
            editMediaTitle()
            rejectPassword.set(true)
            scenario.onActivity { it.viewModelStore.clear() }
            scenario.recreate()
            waitFor("Reconnect your site")
            compose.onNodeWithText("Reconnect").performClick()
            compose.onNodeWithText("Try demo").performScrollTo().performClick()
            waitFor("My Site")
            compose.onNodeWithText("Posts").performScrollTo().performClick()
            waitFor("Media library")
            compose.onNodeWithText("Media library").performClick()
            waitFor("Add media")
            scenario.onActivity { it.viewModelStore.clear() }
            scenario.recreate()
            waitFor("Add media")
            compose.onNodeWithText("Unsaved diagram").assertDoesNotExist()
            rejectPassword.set(false)
            scenario.onActivity {
                ViewModelProvider(it)[PostingViewModel::class]
                    .connect("https://example.org", "test-user", "new-test-password")
            }
            waitFor("Unsaved diagram")
        }
    }

    private fun editMediaTitle() {
        waitFor("My Site")
        compose.onNodeWithText("Posts").performScrollTo().performClick()
        waitFor("Media library")
        compose.onNodeWithText("Media library").performClick()
        waitFor("Diagram")
        compose.onNodeWithText("Diagram").performClick()
        compose.onNodeWithText("Details").performClick()
        compose.onNode(hasSetTextAction() and hasText("Title")).performScrollTo().performTextReplacement("Unsaved diagram")
    }

    private fun mediaTransport(paged: Boolean = false, postsStatus: () -> Int = { 200 }) =
        OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val path = request.url.encodedPath
            val diagram = """{"id":42,"source_url":"https://example.org/diagram.png","mime_type":"image/png","title":{"raw":"Diagram"}}"""
            val first = """{"id":1,"source_url":"https://example.org/first.png","mime_type":"image/png","title":{"raw":"First photo"}}"""
            val response = when (path) {
                "/wp-json/" -> """{"gmt_offset":"0","timezone_string":""}"""
                "/wp-json/wp/v2/posts" -> "[]"
                "/wp-json/wp/v2/types" -> "{}"
                "/wp-json/wp/v2/settings" -> """{"title":"Media site","timezone":"UTC"}"""
                "/wp-json/wp/v2/media" -> if (paged && request.url.queryParameter("offset") == "0") "[$first]" else "[$diagram]"
                "/wp-json/wp/v2/media/42" -> diagram
                else -> error("Unexpected route: $path")
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(if (path == "/wp-json/wp/v2/posts") postsStatus() else 200).message("Test fixture")
                .header("X-WP-Total", if (paged) "2" else "1").body(response.toResponseBody()).build()
        }.build()

    @Test
    @SdkSuppress(minSdkVersion = 29)
    fun savingASearchedDraftOfflineUpdatesTheSearchResult() {
        val online = AtomicBoolean(true)
        val post = """{"id":42,"status":"draft","title":{"raw":"Garden notes","rendered":"Garden notes"},
            "content":{"raw":"","rendered":""}}"""
        val transport = customPostTransport(postRequest = { _, path ->
            if (!online.get()) throw IOException("Offline")
            if (path.endsWith("/posts/42")) post else "[$post]"
        })
        withRestoredSession(transport) {
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val edits = LocalPostEdits(context.getSharedPreferences("offline-post-edits", 0))
            val key = "https://example.org/wp-json/:user:1"
            try {
                waitFor("My Site")
                compose.onNodeWithText("Posts").performClick()
                waitFor("Search")
                compose.onNodeWithText("Search").performClick()
                compose.onNode(hasSetTextAction()).performTextReplacement("Garden")
                waitFor("Garden notes")
                compose.onNodeWithText("Garden notes").performClick()
                waitFor("Edit post")
                compose.onNodeWithText("Edit post").performClick()
                compose.onNode(hasText("Title") and hasSetTextAction()).performTextReplacement("Garden revision")
                online.set(false)
                compose.onNodeWithText("Save draft").performScrollTo().performClick()
                waitFor("Back to posts")
                compose.onNodeWithText("Back to posts").performClick()

                waitFor("Garden revision")
                compose.onNodeWithText("Garden revision").assertIsDisplayed()
                compose.onNodeWithText("Garden notes").assertDoesNotExist()
                compose.onNodeWithText("Couldn't connect to the site. Check the address and connection.").assertDoesNotExist()
            } finally {
                edits.remove(key, 42)
            }
        }
    }

    @Test
    @SdkSuppress(minSdkVersion = 29)
    fun restoringWithoutAViewModelKeepsAnUnsavedSelfHostedPost() {
        withRestoredSession(customPostTransport(hasBooks = { false })) { scenario ->
            waitFor("My Site")
            compose.onNodeWithText("Posts").performClick()
            waitFor("New post")
            compose.onNodeWithText("New post").performClick()
            compose.onNode(hasText("Title") and hasSetTextAction()).performTextReplacement("Unsaved article")
            scenario.onActivity { it.viewModelStore.clear() }
            scenario.recreate()

            waitFor("Unsaved article")
            compose.onNodeWithText("Unsaved article").assertIsDisplayed()
            compose.onNodeWithText("Save draft").performScrollTo().assertIsDisplayed()
        }
    }

    @Test
    @SdkSuppress(minSdkVersion = 29)
    fun legacyOfflineDraftRecoversAfterVerificationOnTheSameRestRoot() {
        restoreLegacyOfflineDraft("https://example.org/wp-json/")
    }

    @Test
    @SdkSuppress(minSdkVersion = 29)
    fun legacyOfflineDraftDoesNotRecoverAfterVerificationOnAnotherRestRoot() {
        restoreLegacyOfflineDraft("https://other.example.org/wp-json/")
    }

    private fun restoreLegacyOfflineDraft(restoredRoot: String) {
        val originalRoot = "https://example.org/wp-json/"
        val online = AtomicBoolean(false)
        withRestoredSession(customPostTransport(online = online::get), userId = null) { scenario ->
            waitFor("My Site")
            compose.onNodeWithText("Posts").performClick()
            waitFor("Couldn't connect to the site. Check the address and connection.")
            compose.onNodeWithText("New post").performClick()
            compose.onNode(hasText("Title") and hasSetTextAction()).performTextReplacement("Legacy offline draft")

            val store = SelfHostedSessionStore(InstrumentationRegistry.getInstrumentation().targetContext)
            if (restoredRoot != originalRoot) {
                store.save(SelfHostedCredentials(restoredRoot, "test-user", "test-app-password"))
            }
            online.set(true)
            scenario.onActivity { it.viewModelStore.clear() }
            scenario.recreate()

            if (restoredRoot == originalRoot) {
                waitFor("Legacy offline draft")
                compose.onNodeWithText("Legacy offline draft").assertIsDisplayed()
            } else {
                waitFor("Books")
                compose.onNodeWithText("Legacy offline draft").assertDoesNotExist()
            }
            assertEquals(1L, checkNotNull(store.read()?.userId))
        }
    }

    @Test
    @SdkSuppress(minSdkVersion = 29)
    fun restoringAnUnsavedArticleDoesNotRequireConnectivity() {
        val online = AtomicBoolean(true)
        withRestoredSession(customPostTransport(online = online::get)) { scenario ->
            openNewArticle()
            compose.withNetworkDisabled {
                online.set(false)
                scenario.onActivity { it.viewModelStore.clear() }
                scenario.recreate()

                waitFor("Unsaved article")
                compose.onNodeWithText("Unsaved article").assertIsDisplayed()
                compose.onNodeWithText("Save draft").performScrollTo().assertIsDisplayed()
            }
        }
    }

    @Test
    @SdkSuppress(minSdkVersion = 29)
    fun reconnectingAfterAnOfflineLaunchRefreshesTheSiteNameAndCustomTypes() {
        val online = AtomicBoolean(true)
        withRestoredSession(customPostTransport(online = online::get)) { scenario ->
            waitFor("Books")
            compose.withNetworkDisabled { reconnect ->
                online.set(false)
                scenario.onActivity { it.viewModelStore.clear() }
                scenario.recreate()
                waitFor("example.org")
                online.set(true)
                reconnect()

                waitFor("Books")
                compose.onAllNodesWithText("Bookstore")[0].assertIsDisplayed()
                compose.onNodeWithText("Books").assertIsDisplayed()
            }
        }
    }

    @Test
    @SdkSuppress(minSdkVersion = 29)
    fun reconnectingRefreshesSiteDetailsEvenWhenQueuedEditsAreListedOffline() {
        val online = AtomicBoolean(true)
        withRestoredSession(customPostTransport(online = online::get)) { scenario ->
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val edits = LocalPostEdits(context.getSharedPreferences("offline-post-edits", 0))
            val key = "https://example.org/wp-json/:user:1"
            try {
                openNewArticle()
                compose.withNetworkDisabled { reconnect ->
                    online.set(false)
                    compose.onNodeWithText("Save draft").performScrollTo().performClick()
                    waitFor("Back to posts")
                    compose.onNodeWithText("Back to posts").performClick()
                    compose.onNodeWithText("My Site").performClick()
                    assertTrue(edits.list(key).isNotEmpty())
                    scenario.onActivity { it.viewModelStore.clear() }
                    scenario.recreate()
                    waitFor("example.org")
                    online.set(true)
                    reconnect()

                    waitFor("Books")
                    compose.onAllNodesWithText("Bookstore")[0].assertIsDisplayed()
                    compose.onNodeWithText("Books").assertIsDisplayed()
                }
            } finally {
                edits.list(key).forEach { edits.remove(key, it.id) }
            }
        }
    }

    @Test
    @SdkSuppress(minSdkVersion = 29)
    fun restoringAnUnsavedArticleWorksWithAnUnvalidatedDefaultNetwork() {
        val online = AtomicBoolean(true)
        withRestoredSession(customPostTransport(online = online::get), networkValidated = { false }) { scenario ->
            openNewArticle()
            online.set(false)
            scenario.onActivity { it.viewModelStore.clear() }
            scenario.recreate()

            waitFor("Unsaved article")
            compose.onNodeWithText("Unsaved article").assertIsDisplayed()
        }
    }

    @Test
    @SdkSuppress(minSdkVersion = 29)
    fun reconnectingRefreshesTheSiteNameWhenEditContextDiscoveryIsDenied() {
        val online = AtomicBoolean(true)
        val transport = OkHttpClient.Builder().addInterceptor { chain ->
            if (!online.get()) throw IOException("Offline")
            val request = chain.request()
            val (status, body) = when (request.url.encodedPath) {
                "/wp-json/wp/v2/posts" -> 200 to "[]"
                "/wp-json/wp/v2/settings", "/wp-json/wp/v2/types" -> 403 to "{}"
                "/wp-json/" -> 200 to """{"name":"Public site name","gmt_offset":0}"""
                else -> error("Unexpected route: ${request.url.encodedPath}")
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(status).message("Test fixture").body(body.toResponseBody()).build()
        }.build()
        withRestoredSession(transport) { scenario ->
            waitFor("Public site name")
            compose.withNetworkDisabled { reconnect ->
                online.set(false)
                scenario.onActivity { it.viewModelStore.clear() }
                scenario.recreate()
                waitFor("example.org")
                online.set(true)
                reconnect()

                waitFor("Public site name")
                compose.onAllNodesWithText("Public site name")[0].assertIsDisplayed()
            }
        }
    }

    @Test
    @SdkSuppress(minSdkVersion = 29)
    fun refreshingPostsRecoversThePendingDraftAfterAnOfflineLaunch() {
        val online = AtomicBoolean(true)
        withRestoredSession(customPostTransport(postRequest = { _, _ ->
            if (!online.get()) throw IOException("Offline")
            "[]"
        }), networkValidated = { true }) { scenario ->
            openNewArticle()
            online.set(false)
            scenario.onActivity { it.viewModelStore.clear() }
            scenario.recreate()
            waitFor("Couldn't connect to the site. Check the address and connection.")
            online.set(true)
            compose.onNodeWithText("Refresh").performClick()

            waitFor("Unsaved article")
            compose.onNodeWithText("Unsaved article").assertIsDisplayed()
        }
    }

    @Test
    @SdkSuppress(minSdkVersion = 29)
    fun refreshingPostsRecoversThePendingDraftWhenCreationAccessReturns() {
        val restricted = AtomicBoolean(false)
        withRestoredSession(customPostTransport(restrictPosts = restricted::get)) { scenario ->
            openNewArticle()
            restricted.set(true)
            scenario.onActivity { it.viewModelStore.clear() }
            scenario.recreate()
            waitFor("No published posts yet.")
            compose.onNodeWithText("New post").assertDoesNotExist()

            restricted.set(false)
            compose.onNodeWithText("Refresh").performClick()
            waitFor("Unsaved article")
            compose.onNodeWithText("Unsaved article").assertIsDisplayed()
        }
    }

    @Test
    @SdkSuppress(minSdkVersion = 29)
    fun anUnvalidatedNetworkDoesNotBypassPostingPermissionsWhenTheSiteResponds() {
        val restricted = AtomicBoolean(false)
        val transport = customPostTransport(restrictPosts = restricted::get)
        withRestoredSession(transport, networkValidated = { false }) { scenario ->
            openNewArticle()
            restricted.set(true)
            scenario.onActivity { it.viewModelStore.clear() }
            scenario.recreate()
            waitFor("No published posts yet.")
            compose.onNodeWithText("New post").assertDoesNotExist()
            compose.onNodeWithText("Unsaved article").assertDoesNotExist()

            restricted.set(false)
            compose.onNodeWithText("Refresh").performClick()
            waitFor("Unsaved article")
            compose.onNodeWithText("Unsaved article").assertIsDisplayed()
        }
    }

    @Test
    @SdkSuppress(minSdkVersion = 29)
    fun coldSyncDoesNotReuploadTheRecordedPostIfTheQueueWasNotCleared() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val queued = LocalPostEdits(context.getSharedPreferences("offline-post-edits", 0))
        val creations = context.getSharedPreferences("custom-post-creations", 0)
        val credentials = SelfHostedCredentials("https://example.org/wp-json/", "test-user", "test-app-password", 1)
        val offlinePosts = WordPressPosts.restore(credentials, customPostTransport(online = { false }))
        val token = UUID.randomUUID().toString()
        val pending = OfflinePostSync(queued)
            .save(offlinePosts, null, "Queued article", "", PostSaveOptions(status = "draft"), token).post
        check(creations.edit().putLong(token, 42L).commit())
        val creates = AtomicInteger()
        val updates = AtomicInteger()
        val uploaded = bookResponse.replace("Unsaved manuscript", "Queued article")
        val transport = customPostTransport(postRequest = { method, path ->
            when {
                method == "POST" && path.endsWith("/posts") -> {
                    creates.incrementAndGet()
                    uploaded
                }
                method == "POST" && path.endsWith("/posts/42") -> {
                    updates.incrementAndGet()
                    uploaded
                }
                path.endsWith("/posts/42") -> uploaded
                else -> "[]"
            }
        })
        try {
            withRestoredSession(transport) {
                waitFor("My Site")
                compose.waitUntil(10_000) { queued.list(checkNotNull(offlinePosts.offlineEditsKey)).isEmpty() }
                assertEquals(0, creates.get())
                assertEquals(0, updates.get())
            }
        } finally {
            queued.remove(checkNotNull(offlinePosts.offlineEditsKey), pending.id)
            creations.edit().remove(token).commit()
        }
    }

    @Test
    @SdkSuppress(minSdkVersion = 29)
    fun reopeningAnOfflineDraftTwiceKeepsNewerUnsavedEdits() {
        val snapshot = AtomicReference<Bundle>()
        val firstSaveStarted = CountDownLatch(1)
        val releaseFirstSave = CountDownLatch(1)
        val offline = AtomicBoolean(false)
        val transport = customPostTransport(postRequest = { method, _ ->
            if (method == "POST") {
                firstSaveStarted.countDown()
                check(releaseFirstSave.await(10, TimeUnit.SECONDS))
                throw IOException("Offline")
            }
            if (offline.get()) throw IOException("Offline")
            "[]"
        })
        withRestoredSession(transport, snapshot) { scenario ->
            openNewArticle()
            lateinit var posting: PostingViewModel
            scenario.onActivity { posting = ViewModelProvider(it)[PostingViewModel::class] }
            compose.onNodeWithText("Save draft").performScrollTo().performClick()
            try {
                assertTrue(firstSaveStarted.await(10, TimeUnit.SECONDS))
                scenario.onActivity {
                    snapshot.set(Bundle().also { saved ->
                        InstrumentationRegistry.getInstrumentation().callActivityOnSaveInstanceState(it, saved)
                    })
                }
            } finally {
                releaseFirstSave.countDown()
            }
            compose.waitUntil(10_000) { posting.state.current?.hasOfflineChanges == true && !posting.state.busy }
            val pendingId = checkNotNull(posting.state.current).id
            try {
                offline.set(true)
                scenario.onActivity { it.viewModelStore.clear() }
                scenario.recreate()
                waitFor("Save draft")
                compose.onNode(hasText("Title") and hasSetTextAction()).performTextReplacement("Newer unsaved title")
                scenario.onActivity { it.viewModelStore.clear() }
                scenario.recreate()

                waitFor("Newer unsaved title")
                compose.onNodeWithText("Newer unsaved title").assertIsDisplayed()
            } finally {
                val context = InstrumentationRegistry.getInstrumentation().targetContext
                LocalPostEdits(context.getSharedPreferences("offline-post-edits", 0))
                    .remove("https://example.org/wp-json/:user:1", pendingId)
            }
        }
    }

    @Test
    @SdkSuppress(minSdkVersion = 29)
    fun openingAQueuedDraftFromTheListKeepsUnsavedEditsAfterRecreation() {
        val online = AtomicBoolean(true)
        val uploaded = AtomicInteger()
        val transport = customPostTransport(postRequest = { method, path ->
            if (!online.get()) throw IOException("Offline")
            when {
                method == "POST" -> {
                    uploaded.incrementAndGet()
                    bookResponse
                }
                path.endsWith("/posts/42") -> bookResponse
                else -> "[]"
            }
        })
        withRestoredSession(transport) { scenario ->
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val edits = LocalPostEdits(context.getSharedPreferences("offline-post-edits", 0))
            val key = "https://example.org/wp-json/:user:1"
            try {
                openNewArticle()
                online.set(false)
                compose.onNodeWithText("Save draft").performScrollTo().performClick()
                waitFor("Edit post")
                compose.onNodeWithText("Back to posts").performClick()
                waitFor("Unsaved article")
                compose.onNodeWithText("Unsaved article").performClick()
                waitFor("Edit post")
                compose.onNodeWithText("Edit post").performClick()
                compose.onNode(hasText("Title") and hasSetTextAction()).performTextReplacement("Newer unsaved title")
                online.set(true)
                scenario.onActivity { it.viewModelStore.clear() }
                scenario.recreate()

                waitFor("Newer unsaved title")
                compose.onNodeWithText("Newer unsaved title").assertIsDisplayed()
                assertEquals(1, uploaded.get())
            } finally {
                edits.list(key).forEach { edits.remove(key, it.id) }
            }
        }
    }

    @Test
    @SdkSuppress(minSdkVersion = 29)
    fun reopeningAnExistingDraftWithQueuedEditsKeepsNewerUnsavedChanges() {
        val online = AtomicBoolean(true)
        val post = """{"id":42,"status":"draft","title":{"raw":"Garden notes","rendered":"Garden notes"},
            "content":{"raw":"","rendered":""}}"""
        val transport = customPostTransport(postRequest = { _, path ->
            if (!online.get()) throw IOException("Offline")
            if (path.endsWith("/posts/42")) post else "[$post]"
        })
        withRestoredSession(transport) { scenario ->
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val edits = LocalPostEdits(context.getSharedPreferences("offline-post-edits", 0))
            val title = compose.onNode(hasText("Title") and hasSetTextAction())
            try {
                waitFor("My Site")
                compose.onNodeWithText("Posts").performClick()
                waitFor("Garden notes")
                compose.onNodeWithText("Garden notes").performClick()
                waitFor("Edit post")
                compose.onNodeWithText("Edit post").performClick()
                title.performTextReplacement("Queued garden revision")
                online.set(false)
                compose.onNodeWithText("Save draft").performScrollTo().performClick()
                waitFor("Offline changes")
                compose.onNodeWithText("Back to posts").performClick()
                compose.onNodeWithText("Queued garden revision").performClick()
                waitFor("Edit post")
                compose.onNodeWithText("Edit post").performClick()
                title.performTextReplacement("Newer unsaved garden revision")
                scenario.onActivity { it.viewModelStore.clear() }
                scenario.recreate()

                waitFor("Newer unsaved garden revision")
                title.assert(SemanticsMatcher.expectValue(
                    SemanticsProperties.EditableText, AnnotatedString("Newer unsaved garden revision"),
                ))
            } finally {
                edits.remove("https://example.org/wp-json/:user:1", 42)
            }
        }
    }

    @Test
    @SdkSuppress(minSdkVersion = 29)
    fun restoringAQueuedDraftKeepsTheBodyMergedDuringStartupSync() {
        val online = AtomicBoolean(true)
        val uploaded = AtomicInteger()
        fun post(title: String, body: String, second: String) =
            """{"id":42,"status":"draft","title":{"raw":"$title","rendered":"$title"},
                "content":{"raw":"<p>$body</p>","rendered":"<p>$body</p>"},
                "modified_gmt":"2026-01-01T00:00:$second"}"""
        val remote = AtomicReference(post("Garden notes", "Original body", "00"))
        val transport = customPostTransport(postRequest = { method, path ->
            if (!online.get()) throw IOException("Offline")
            when {
                method == "POST" -> {
                    uploaded.incrementAndGet()
                    post("Queued garden revision", "Body edited on the server", "02").also(remote::set)
                }
                path.endsWith("/posts/42") -> remote.get()
                else -> "[${remote.get()}]"
            }
        })
        withRestoredSession(transport) { scenario ->
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val edits = LocalPostEdits(context.getSharedPreferences("offline-post-edits", 0))
            val title = compose.onNode(hasText("Title") and hasSetTextAction())
            try {
                waitFor("My Site")
                compose.onNodeWithText("Posts").performClick()
                waitFor("Garden notes")
                compose.onNodeWithText("Garden notes").performClick()
                waitFor("Edit post")
                compose.onNodeWithText("Edit post").performClick()
                title.performTextReplacement("Queued garden revision")
                online.set(false)
                compose.onNodeWithText("Save draft").performScrollTo().performClick()
                waitFor("Offline changes")
                compose.onNodeWithText("Edit post").performClick()
                title.performTextReplacement("Newer unsaved garden revision")

                remote.set(post("Garden notes", "Body edited on the server", "01"))
                online.set(true)
                scenario.onActivity { it.viewModelStore.clear() }
                scenario.recreate()

                waitFor("Newer unsaved garden revision")
                assertEquals(1, uploaded.get())
                title.assert(SemanticsMatcher.expectValue(
                    SemanticsProperties.EditableText, AnnotatedString("Newer unsaved garden revision"),
                ))
                compose.onNode(hasText("Content") and hasSetTextAction()).assert(SemanticsMatcher.expectValue(
                    SemanticsProperties.EditableText, AnnotatedString("Body edited on the server"),
                ))
            } finally {
                edits.remove("https://example.org/wp-json/:user:1", 42)
            }
        }
    }

    @Test
    @SdkSuppress(minSdkVersion = 29)
    fun restoringAQueuedDraftClosesTheImagePickerWhenSyncChangesTheBody() {
        val online = AtomicBoolean(true)
        val uploaded = AtomicInteger()
        fun image(name: String) = "<!-- wp:image -->\n<figure class=\"wp-block-image\">" +
            "<img src=\"https://example.org/$name.png\" alt=\"$name\"/></figure>\n<!-- /wp:image -->"
        fun post(title: String, body: String, second: String) = JSONObject()
            .put("id", 42).put("status", "draft").put("title", JSONObject().put("raw", title).put("rendered", title))
            .put("content", JSONObject().put("raw", body).put("rendered", body))
            .put("modified_gmt", "2026-01-01T00:00:$second")
            .toString()
        val originalBody = image("Original")
        val mergedBody = image("Inserted") + "\n\n" + originalBody
        val remote = AtomicReference(post("Garden notes", originalBody, "00"))
        val transport = customPostTransport(postRequest = { method, path ->
            if (!online.get()) throw IOException("Offline")
            when {
                method == "POST" -> {
                    uploaded.incrementAndGet()
                    post("Queued garden revision", mergedBody, "02").also(remote::set)
                }
                path.endsWith("/posts/42") -> remote.get()
                else -> "[${remote.get()}]"
            }
        })
        withRestoredSession(transport) { scenario ->
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val edits = LocalPostEdits(context.getSharedPreferences("offline-post-edits", 0))
            val title = compose.onNode(hasText("Title") and hasSetTextAction())
            try {
                waitFor("My Site")
                compose.onNodeWithText("Posts").performClick()
                waitFor("Garden notes")
                compose.onNodeWithText("Garden notes").performClick()
                waitFor("Edit post")
                compose.onNodeWithText("Edit post").performClick()
                title.performTextReplacement("Queued garden revision")
                online.set(false)
                compose.onNodeWithText("Save draft").performScrollTo().performClick()
                waitFor("Offline changes")
                compose.onNodeWithText("Edit post").performClick()
                compose.onNodeWithText("Site Media").performScrollTo().performClick()
                waitFor("Choose image from Site Media")

                remote.set(post("Garden notes", mergedBody, "01"))
                online.set(true)
                scenario.onActivity { it.viewModelStore.clear() }
                scenario.recreate()

                waitFor("Queued garden revision")
                assertEquals(1, uploaded.get())
                compose.onNodeWithText("Choose image from Site Media").assertDoesNotExist()
                compose.onNode(hasText("https://example.org/Inserted.png") and hasSetTextAction()).performScrollTo()
                    .assertIsDisplayed()
            } finally {
                edits.remove("https://example.org/wp-json/:user:1", 42)
            }
        }
    }

    @Test
    @SdkSuppress(minSdkVersion = 29)
    fun reopeningSettingsAfterAVisibilityResetCannotReapplyTheOldChoice() {
        val online = AtomicBoolean(true)
        fun post(title: String, password: String, second: String) =
            """{"id":42,"status":"draft","title":{"raw":"$title","rendered":"$title"},
                "content":{"raw":"","rendered":""},
                "password":"$password","modified_gmt":"2026-01-01T00:00:$second"}"""
        val remote = AtomicReference(post("Garden notes", "", "00"))
        val transport = customPostTransport(postRequest = { method, path ->
            if (!online.get()) throw IOException("Offline")
            when {
                method == "POST" -> post("Queued garden revision", "server-password", "02").also(remote::set)
                path.endsWith("/posts/42") -> remote.get()
                else -> "[${remote.get()}]"
            }
        })
        withRestoredSession(transport) { scenario ->
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val edits = LocalPostEdits(context.getSharedPreferences("offline-post-edits", 0))
            val title = compose.onNode(hasText("Title") and hasSetTextAction())
            try {
                waitFor("My Site")
                compose.onNodeWithText("Posts").performClick()
                waitFor("Garden notes")
                compose.onNodeWithText("Garden notes").performClick()
                waitFor("Edit post")
                compose.onNodeWithText("Edit post").performClick()
                title.performTextReplacement("Queued garden revision")
                online.set(false)
                compose.onNodeWithText("Save draft").performScrollTo().performClick()
                waitFor("Offline changes")
                compose.onNodeWithText("Edit post").performClick()
                compose.onNodeWithText("Draft · Public").performClick()
                compose.onNodeWithText("Private").performScrollTo().performClick()
                compose.onNodeWithText("Done").performClick()
                val privateVisibility = compose.onNodeWithText("Private · Private")
                privateVisibility.performScrollTo().performClick()
                waitFor("Post settings")

                remote.set(post("Garden notes", "server-password", "01"))
                online.set(true)
                scenario.onActivity { it.viewModelStore.clear() }
                scenario.recreate()

                val protectedDraft = compose.onNodeWithText("Draft · Password protected")
                waitFor("Draft · Password protected")
                compose.onNodeWithText("Post settings").assertDoesNotExist()
                protectedDraft.performClick()
                compose.onNodeWithText("Done").performClick()
                protectedDraft.assertIsDisplayed()
            } finally {
                edits.remove("https://example.org/wp-json/:user:1", 42)
            }
        }
    }

    @Test
    @SdkSuppress(minSdkVersion = 29)
    fun offlineFirstSaveAfterSnapshotDoesNotCreateAnotherPost() {
        val snapshot = AtomicReference<Bundle>()
        val firstSaveStarted = CountDownLatch(1)
        val releaseFirstSave = CountDownLatch(1)
        val attempts = AtomicInteger()
        val creates = AtomicInteger()
        val updates = AtomicInteger()
        val transport = customPostTransport(postRequest = { method, path ->
            when {
                method == "POST" && path.endsWith("/posts") -> {
                    if (attempts.incrementAndGet() == 1) {
                        firstSaveStarted.countDown()
                        check(releaseFirstSave.await(10, TimeUnit.SECONDS))
                        throw IOException("Offline")
                    }
                    creates.incrementAndGet()
                    bookResponse
                }
                method == "POST" && path.endsWith("/posts/42") -> {
                    updates.incrementAndGet()
                    bookResponse
                }
                path.endsWith("/posts/42") -> bookResponse
                else -> "[]"
            }
        })
        withRestoredSession(transport, snapshot) { scenario ->
            openNewArticle()
            lateinit var posting: PostingViewModel
            scenario.onActivity { posting = ViewModelProvider(it)[PostingViewModel::class] }
            compose.onNodeWithText("Save draft").performScrollTo().performClick()
            try {
                assertTrue(firstSaveStarted.await(10, TimeUnit.SECONDS))
                scenario.onActivity {
                    snapshot.set(Bundle().also { saved ->
                        InstrumentationRegistry.getInstrumentation().callActivityOnSaveInstanceState(it, saved)
                    })
                }
            } finally {
                releaseFirstSave.countDown()
            }
            compose.waitUntil(10_000) { posting.state.current?.hasOfflineChanges == true && !posting.state.busy }
            scenario.onActivity { it.viewModelStore.clear() }
            scenario.recreate()
            waitFor("Save draft")
            compose.onNode(hasText("Title") and hasSetTextAction()).performTextReplacement("Revised article")
            compose.onNodeWithText("Save draft").performScrollTo().performClick()
            compose.waitUntil(10_000) { creates.get() + updates.get() == 2 }
            assertEquals(1, creates.get())
            assertEquals(1, updates.get())
        }
    }

    @Test
    @SdkSuppress(minSdkVersion = 29)
    fun retryingCategoryCreationAfterReconnectingClearsTheError() {
        val offline = AtomicBoolean(true)
        val transport = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val response = when (val path = request.url.encodedPath) {
                "/wp-json/" -> "{}"
                "/wp-json/wp/v2/posts", "/wp-json/wp/v2/categories" -> {
                    if (request.method == "POST") {
                        if (offline.get()) throw IOException("Offline")
                        """{"id":42,"name":"Offline category","parent":0}"""
                    } else "[]"
                }
                "/wp-json/wp/v2/settings" -> """{"title":"Category site","timezone":"UTC"}"""
                "/wp-json/wp/v2/types" -> "{}"
                "/wp-json/wp/v2/users/me" -> """{"id":1,"capabilities":{}}"""
                else -> error("Unexpected route: $path")
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body(response.toResponseBody()).build()
        }.build()
        withRestoredSession(transport) {
            waitFor("My Site")
            compose.onNodeWithText("Posts").performClick()
            waitFor("New post")
            compose.onNodeWithText("New post").performClick()
            compose.onNodeWithText("Draft · Public").performClick()
            compose.onNodeWithText("Categories: None").performScrollTo().performClick()
            waitFor("Search categories")
            compose.onNode(hasText("Search categories") and hasSetTextAction())
                .performTextReplacement("Offline category")
            compose.onNodeWithText("Add category").performClick()
            waitFor("Couldn't add category.")

            offline.set(false)
            compose.onNodeWithText("Add category").performClick()
            waitFor("Offline category")
            compose.onNodeWithText("Offline category").assertIsDisplayed()
            compose.onNodeWithText("Couldn't add category.").assertDoesNotExist()
        }
    }

    @Test
    @SdkSuppress(minSdkVersion = 29)
    fun restoringWithoutAViewModelKeepsAnUnsavedCustomPost() {
        withRestoredSession(customPostTransport()) { scenario ->
            openNewBook()
            scenario.onActivity { it.viewModelStore.clear() }
            scenario.recreate()

            waitFor("New item in Books")
            compose.onNodeWithText("Unsaved manuscript").assertIsDisplayed()
            compose.onNodeWithText("Save draft").performScrollTo().assertIsDisplayed()
        }
    }

    @Test
    @SdkSuppress(minSdkVersion = 29)
    fun removingCustomPostTypeDoesNotMoveItsDraftIntoANewPost() {
        val hasBooks = AtomicBoolean(true)
        withRestoredSession(customPostTransport(hasBooks = hasBooks::get)) { scenario ->
            openNewBook()
            hasBooks.set(false)
            scenario.onActivity { it.viewModelStore.clear() }
            scenario.recreate()

            waitFor("My Site")
            compose.onNodeWithText("Posts").performClick()
            waitFor("New post")
            compose.onNodeWithText("New post").performClick()
            compose.onNode(hasText("Title") and hasSetTextAction()).assertIsDisplayed()
            compose.onNodeWithText("Unsaved manuscript").assertDoesNotExist()
        }
    }

    @Test
    @SdkSuppress(minSdkVersion = 29)
    fun customPostDraftRestoresWhenConnectivityReturns() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val connectivity = checkNotNull(instrumentation.targetContext.getSystemService(ConnectivityManager::class.java))
        val discoveryFailed = AtomicBoolean()
        withRestoredSession(customPostTransport {
            if (connectivity.activeNetwork == null) {
                discoveryFailed.set(true)
                throw IOException("Offline")
            }
            true
        }) { scenario ->
            openNewBook()
            compose.withNetworkDisabled { reconnect ->
                scenario.onActivity { it.viewModelStore.clear() }
                scenario.recreate()
                compose.waitUntil(10_000) { discoveryFailed.get() }
                reconnect()
                waitFor("New item in Books")
                compose.onNodeWithText("Unsaved manuscript").assertIsDisplayed()
            }
        }
    }

    @Test
    @SdkSuppress(minSdkVersion = 29)
    fun saveCompletingAfterSnapshotDoesNotCreateAnotherCustomPost() {
        val snapshot = AtomicReference<Bundle>()
        val releaseSave = CountDownLatch(1)
        val saveStarted = CountDownLatch(1)
        val creates = AtomicInteger()
        val updates = AtomicInteger()
        val transport = customPostTransport(bookRequest = { method, path ->
            when {
                method == "POST" && path.endsWith("/books") -> {
                    if (creates.incrementAndGet() == 1) {
                        saveStarted.countDown()
                        check(releaseSave.await(10, TimeUnit.SECONDS))
                    }
                    bookResponse
                }
                method == "POST" && path.endsWith("/books/42") -> {
                    updates.incrementAndGet()
                    bookResponse
                }
                path.endsWith("/books/42") -> bookResponse
                else -> "[]"
            }
        })
        withRestoredSession(transport, snapshot) { scenario ->
            openNewBook()
            lateinit var posting: PostingViewModel
            scenario.onActivity { posting = ViewModelProvider(it)[PostingViewModel::class] }
            compose.onNodeWithText("Save draft").performScrollTo().performClick()
            try {
                assertTrue(saveStarted.await(10, TimeUnit.SECONDS))
                scenario.onActivity {
                    snapshot.set(Bundle().also { saved ->
                        InstrumentationRegistry.getInstrumentation().callActivityOnSaveInstanceState(it, saved)
                    })
                }
            } finally {
                releaseSave.countDown()
            }
            compose.waitUntil(10_000) { posting.state.current?.id == 42L && !posting.state.busy }
            scenario.onActivity { it.viewModelStore.clear() }
            scenario.recreate()
            waitFor("Unsaved manuscript")
            compose.onNode(hasText("Title") and hasSetTextAction()).performTextReplacement("Revised manuscript")
            compose.onNodeWithText("Save draft").performScrollTo().performClick()
            compose.waitUntil(10_000) { creates.get() + updates.get() == 2 }
            assertEquals(1, creates.get())
            assertEquals(1, updates.get())
        }
    }

    @Test
    @SdkSuppress(minSdkVersion = 29)
    fun disconnectDoesNotRestorePendingDraftForAnotherAccountOnTheSameSite() {
        val failDiscovery = AtomicBoolean()
        val discoveryFailed = CountDownLatch(1)
        val transport = customPostTransport {
            if (failDiscovery.get()) {
                discoveryFailed.countDown()
                throw IOException("Offline")
            }
            true
        }
        withRestoredSession(transport) { scenario ->
            openNewBook()
            failDiscovery.set(true)
            scenario.onActivity { it.viewModelStore.clear() }
            scenario.recreate()
            assertTrue(discoveryFailed.await(10, TimeUnit.SECONDS))
            lateinit var posting: PostingViewModel
            scenario.onActivity { posting = ViewModelProvider(it)[PostingViewModel::class] }
            compose.waitUntil(10_000) { posting.state.screen == Screen.Dashboard && !posting.state.busy }
            scenario.onActivity { posting.disconnect() }
            waitFor("Connect your site")

            failDiscovery.set(false)
            scenario.onActivity { posting.connect("https://example.org", "second-user", "test-app-password") }
            compose.waitUntil(10_000) {
                posting.state.customPostTypes.any { it.slug == "book" } &&
                    !posting.state.busy && posting.state.screen != Screen.Posts
            }
            compose.onNodeWithText("Unsaved manuscript").assertDoesNotExist()
            compose.onNodeWithText("My Site").assertIsDisplayed()
        }
    }

    @Test
    @SdkSuppress(minSdkVersion = 29)
    fun signingBackInAsTheSameUserRecoversDraftAfterPasswordRejection() {
        val rejectPassword = AtomicBoolean()
        val transport = customPostTransport(rejectPassword = rejectPassword::get)
        withRestoredSession(transport) { scenario ->
            openNewBook()
            rejectPassword.set(true)
            scenario.onActivity { it.viewModelStore.clear() }
            scenario.recreate()
            waitFor("Reconnect your site")
            compose.onNodeWithText("Reconnect").performClick()
            waitFor("Connect your site")
            rejectPassword.set(false)
            scenario.onActivity {
                ViewModelProvider(it)[PostingViewModel::class]
                    .connect("https://example.org", "TEST-USER", "new-test-password")
            }
            waitFor("New item in Books")
            compose.onNodeWithText("Unsaved manuscript").assertIsDisplayed()
        }
    }

    private val bookResponse = """
        {"id":42,"status":"draft","title":{"raw":"Unsaved manuscript","rendered":"Unsaved manuscript"},
        "content":{"raw":"","rendered":""}}
    """.trimIndent()

    private fun customPostTransport(
        bookRequest: (String, String) -> String = { _, _ -> "[]" },
        rejectPassword: () -> Boolean = { false },
        hasBooks: () -> Boolean = { true },
        restrictPosts: () -> Boolean = { false },
        postRequest: (String, String) -> String = { _, _ -> "[]" },
        online: () -> Boolean = { true },
    ) =
        OkHttpClient.Builder().addInterceptor { chain ->
            if (!online()) throw IOException("No network")
            val request = chain.request()
            val status = when {
                request.url.encodedPath != "/wp-json/wp/v2/posts" -> 200
                rejectPassword() -> 401
                restrictPosts() && request.url.queryParameter("status") == "any" -> 403
                else -> 200
            }
            val body = when (request.url.encodedPath) {
                "/wp-json/wp/v2/posts", "/wp-json/wp/v2/posts/42" -> postRequest(request.method, request.url.encodedPath)
                "/wp-json/wp/v2/media" -> "[]"
                "/wp-json/wp/v2/books", "/wp-json/wp/v2/books/42" -> bookRequest(request.method, request.url.encodedPath)
                "/wp-json/wp/v2/users/me" -> """{"id":1}"""
                "/wp-json/wp/v2/settings" -> """{"title":"Bookstore","timezone":"UTC"}"""
                "/wp-json/wp/v2/users/me" -> """{"capabilities":{}}"""
                "/wp-json/wp/v2/types" -> if (hasBooks()) """
                    {"book":{"name":"Books","rest_base":"books","viewable":true,
                    "supports":{"title":true,"editor":true}}}
                """.trimIndent() else "{}"
                else -> error("Unexpected route: ${request.url.encodedPath}")
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .header("Allow", "GET, POST").code(status).message(if (status == 200) "OK" else "Unauthorized")
                .body(body.toResponseBody()).build()
        }.build()

    private fun openNewBook() {
        waitFor("Books")
        compose.onNodeWithText("Books").performClick()
        waitFor("Add new")
        compose.onNodeWithText("Add new").performClick()
        waitFor("New item in Books")
        compose.onNode(hasText("Title") and hasSetTextAction()).performTextReplacement("Unsaved manuscript")
    }

    private fun openNewArticle() {
        waitFor("My Site")
        compose.onNodeWithText("Posts").performClick()
        waitFor("New post")
        compose.onNodeWithText("New post").performClick()
        compose.onNode(hasText("Title") and hasSetTextAction()).performTextReplacement("Unsaved article")
    }

    @Test
    @SdkSuppress(minSdkVersion = 29)
    fun restoringDraftDoesNotOverwriteSiteTitleChangedOnTheServer() {
        val serverTitle = AtomicReference("Original title")
        val savedSettings = AtomicReference<String>()
        val transport = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val response = when (request.url.encodedPath) {
                "/wp-json/" -> """{"gmt_offset":"0","timezone_string":""}"""
                "/wp-json/wp/v2/posts" -> "[]"
                "/wp-json/wp/v2/types" -> "{}"
                "/wp-json/wp/v2/settings" -> {
                    val settings = JSONObject().put("title", serverTitle.get()).put("description", "Original tagline")
                    request.body?.let {
                        val buffer = Buffer()
                        it.writeTo(buffer)
                        val submitted = buffer.readUtf8()
                        savedSettings.set(submitted)
                        val patch = JSONObject(submitted)
                        for (key in patch.keys()) settings.put(key, patch.getString(key))
                    }
                    settings.toString()
                }
                else -> error("Unexpected route: ${request.url.encodedPath}")
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body(response.toResponseBody()).build()
        }.build()
        withRestoredSession(transport) { scenario ->
            waitFor("My Site")
            compose.onNodeWithText("Site settings").performClick()
            waitFor("Tagline")
            val tagline = compose.onNode(hasSetTextAction() and hasText("Tagline"))
            tagline.performScrollTo().performTextReplacement("Edited tagline")

            serverTitle.set("Renamed elsewhere")
            scenario.onActivity { it.viewModelStore.clear() }
            scenario.recreate()

            waitFor("Edited tagline")
            compose.onNodeWithText("Save changes").performScrollTo().performClick()
            waitFor("My Site")
            val submitted = JSONObject(checkNotNull(savedSettings.get()))
            assertEquals("Edited tagline", submitted.getString("description"))
            assertEquals(setOf("description"), submitted.keys().asSequence().toSet())
            compose.onAllNodesWithText("Renamed elsewhere")[0].assertIsDisplayed()
        }
    }

    @Test
    @SdkSuppress(minSdkVersion = 29)
    fun categoryLoadFailureIsAnnouncedAndCanBeRetried() {
        val offline = AtomicBoolean(true)
        val transport = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val response = when (val path = request.url.encodedPath) {
                "/wp-json/wp/v2/categories" -> {
                    if (offline.get()) throw IOException("Offline")
                    """[{"id":42,"name":"News","parent":0}]"""
                }
                "/wp-json/wp/v2/posts" -> "[]"
                "/wp-json/wp/v2/settings" -> """{"title":"Category site","timezone":"UTC"}"""
                "/wp-json/wp/v2/types" -> "{}"
                "/wp-json/wp/v2/users/me" -> """{"id":1,"capabilities":{}}"""
                else -> error("Unexpected route: $path")
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body(response.toResponseBody()).build()
        }.build()
        withRestoredSession(transport) {
            waitFor("My Site")
            compose.onNodeWithText("Posts").performScrollTo().performClick()
            waitFor("New post")
            compose.onNodeWithText("New post").performClick()
            compose.onNodeWithText("Draft · Public").performClick()
            compose.onNodeWithText("Categories: None").performScrollTo().performClick()
            waitFor("Couldn't load categories.")
            capturePostRegressionScreenshot("category-load-failure")
            compose.onNodeWithText("Couldn't load categories.")
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))

            offline.set(false)
            compose.onNodeWithText("Retry").performClick()
            waitFor("News")
            compose.onNodeWithText("News").assertIsDisplayed()
            compose.onNodeWithText("Couldn't load categories.").assertDoesNotExist()
        }
    }

    @Test
    @SdkSuppress(minSdkVersion = 29)
    fun offlineCategoryCreationErrorIsAnnouncedWithoutMovingFocus() {
        val transport = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val response = when (val path = request.url.encodedPath) {
                "/wp-json/wp/v2/categories" -> {
                    if (request.method == "POST") throw IOException("Offline")
                    "[]"
                }
                "/wp-json/wp/v2/posts" -> "[]"
                "/wp-json/wp/v2/settings" -> """{"title":"Category site","timezone":"UTC"}"""
                "/wp-json/wp/v2/types" -> "{}"
                "/wp-json/wp/v2/users/me" -> """{"id":1,"capabilities":{}}"""
                else -> error("Unexpected route: $path")
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body(response.toResponseBody()).build()
        }.build()
        withRestoredSession(transport) {
            waitFor("My Site")
            compose.onNodeWithText("Posts").performClick()
            waitFor("New post")
            compose.onNodeWithText("New post").performClick()
            compose.onNodeWithText("Draft · Public").performClick()
            compose.onNodeWithText("Categories: None").performScrollTo().performClick()
            waitFor("Search categories")
            compose.onNode(hasText("Search categories") and hasSetTextAction())
                .performTextReplacement("Offline category")
            compose.onNodeWithText("Add category").performClick()
            waitFor("Couldn't add category.")

            compose.onNodeWithText("Couldn't add category.")
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        }
    }

    private fun withRestoredSession(
        transport: OkHttpClient,
        snapshot: AtomicReference<Bundle>? = null,
        networkValidated: (ConnectivityManager) -> Boolean = ::defaultNetworkValidation,
        userId: Long? = 1L,
        test: (ActivityScenario<MainActivity>) -> Unit,
    ) {
        val application = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
        val store = SelfHostedSessionStore(application)
        val factory = viewModelFactory {
            initializer {
                PostingViewModel(application, WordPressComOAuth("", "", ""), restoreSite = {
                    WordPressPosts.restore(it, transport)
                }, defaultNetworkValidated = networkValidated, connectToSite = { _, username, password ->
                    val userId = if (username.equals("test-user", ignoreCase = true)) 1L else 2L
                    WordPressPosts.restore(SelfHostedCredentials("https://example.org/wp-json/", username, password, userId), transport)
                })
            }
        }
        val callbacks = object : Application.ActivityLifecycleCallbacks {
            override fun onActivityPreCreated(activity: Activity, savedInstanceState: Bundle?) {
                if (activity is MainActivity) {
                    snapshot?.getAndSet(null)?.let {
                        checkNotNull(savedInstanceState).clear()
                        savedInstanceState.putAll(it)
                    }
                    ViewModelProvider(activity, factory)[PostingViewModel::class]
                }
            }

            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
            override fun onActivityStarted(activity: Activity) = Unit
            override fun onActivityResumed(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivityStopped(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        }
        store.save(SelfHostedCredentials("https://example.org/wp-json/", "test-user", "test-app-password", userId))
        application.registerActivityLifecycleCallbacks(callbacks)
        try {
            ActivityScenario.launch(MainActivity::class.java).use(test)
        } finally {
            application.unregisterActivityLifecycleCallbacks(callbacks)
            store.clear()
        }
    }

    private fun assertConnected() {
        waitFor("My Site")
        compose.onAllNodesWithText("127.0.0.1")[0].assertIsDisplayed()
        compose.onNodeWithText("Posts").assertIsDisplayed()
        compose.onNodeWithText("Connect your site").assertDoesNotExist()
    }

    private fun waitFor(text: String) {
        compose.waitUntil(10_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    }
}
