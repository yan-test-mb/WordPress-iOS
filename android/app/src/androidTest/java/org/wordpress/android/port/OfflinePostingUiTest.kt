package org.wordpress.android.port

import android.content.res.Configuration
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.printToString
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import java.io.File
import java.io.IOException
import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class OfflinePostingUiTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val posts = ReconnectingPosts()

    @Before
    fun connect() {
        check(instrumentation.targetContext.getSharedPreferences("offline-post-edits", 0).edit().clear().commit())
        connectToSite()
    }

    @Test
    fun savedDraftSurvivesViewModelReplacementAndUploadsOnRefresh() {
        saveOffline()
        screenshot("01-offline-save")
        click("Back to posts")
        node("Offline changes").assertIsDisplayed()
        screenshot("02-offline-list")
        click("My Site")
        click("Me")
        click("Disconnect site")
        click("Disconnect")
        compose.activityRule.scenario.onActivity { it.viewModelStore.clear() }
        compose.activityRule.scenario.recreate()
        connectToSite()
        node("Offline changes").assertIsDisplayed()
        posts.offline = false
        click("Refresh")
        compose.waitUntil(10_000) { posts.server.body == localBody }
        waitForPostsReady()
        node("Offline changes").assertDoesNotExist()
        click(localTitle)
        waitFor(localBody)
    }

    @Test
    fun returningConnectivityUploadsPendingChangesWithoutRefresh() = verifyReturningConnectivity(fromDashboard = false)

    @Test
    fun returningConnectivityUploadsPendingChangesFromMySite() = verifyReturningConnectivity(fromDashboard = true)

    private fun verifyReturningConnectivity(fromDashboard: Boolean) = withNetworkDisabled { reconnect ->
        saveOffline()
        click("Back to posts")
        node("Offline changes").assertIsDisplayed()
        if (fromDashboard) {
            click("My Site")
            node("Posts").assertIsDisplayed()
        }
        posts.offline = false
        reconnect()
        compose.waitUntil(25_000) { posts.server.body == localBody }
        if (fromDashboard) {
            node("Posts").assertIsDisplayed()
        } else {
            waitForPostsReady()
        }
        node("Offline changes").assertDoesNotExist()
    }

    @Test
    fun reconnectMarksConflictWithoutOpeningResolver() = withNetworkDisabled { reconnect ->
        saveOffline()
        click("Back to posts")
        reconnectWithRemoteChanges()
        reconnect()
        assertConflictInList()
        screenshot("10-reconnected-conflict-row")
    }

    @Test
    fun reconnectFromPreviewDoesNotOpenResolver() = withNetworkDisabled { reconnect ->
        saveOffline()
        val posting = compose.runOnIdle { ViewModelProvider(compose.activity)[PostingViewModel::class.java] }
        reconnectWithRemoteChanges()
        reconnect()
        compose.waitUntil(25_000) { posting.state.postConflicts.isNotEmpty() && !posting.state.busy }
        node("Back to posts").assertIsDisplayed()
        node("Resolve Conflict").assertDoesNotExist()
        click("Back to posts")
        assertConflictInList()
    }

    private fun withNetworkDisabled(block: (reconnect: () -> Unit) -> Unit) {
        val device = UiDevice.getInstance(instrumentation)
        val connectivity = checkNotNull(instrumentation.targetContext.getSystemService(ConnectivityManager::class.java))
        fun reconnect() {
            device.executeShellCommand("svc wifi enable")
            device.executeShellCommand("svc data enable")
            compose.waitUntil("default network is validated", 25_000) {
                connectivity.getNetworkCapabilities(connectivity.activeNetwork)
                    ?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
            }
        }
        try {
            device.executeShellCommand("svc data disable")
            device.executeShellCommand("svc wifi disable")
            compose.waitUntil(15_000) { connectivity.activeNetwork == null }
            block(::reconnect)
        } finally {
            reconnect()
        }
    }

    @Test
    fun conflictCanBeResolvedOnANarrowScreenWithLargeText() {
        openConflictFromRefresh()
        val device = UiDevice.getInstance(instrumentation)
        val previousConfig = Configuration(compose.activity.resources.configuration)
        val previousSize = device.executeShellCommand("wm size").lineSequence()
            .firstOrNull { it.startsWith("Override size: ") }
            ?.substringAfter(": ") ?: "reset"
        val previousFontScale = device.executeShellCommand("settings get system font_scale").trim()
        try {
            device.executeShellCommand("wm size 320dpx640dp")
            device.executeShellCommand("settings put system font_scale 2.0")
            compose.waitUntil(10_000) {
                val config = compose.activity.resources.configuration
                config.screenWidthDp <= 320 && config.fontScale == 2f
            }
            node("Cancel").assertIsDisplayed()
            node("Save").assertIsDisplayed().assertIsNotEnabled()
            node("Another device").performScrollTo().performTouchInput { click() }
            node("Save").assertIsDisplayed().assertIsEnabled().performTouchInput { click() }
            assertResolvedInList("Web edit")
        } finally {
            device.executeShellCommand("wm size $previousSize")
            if (previousFontScale == "null") {
                device.executeShellCommand("settings delete system font_scale")
            } else {
                device.executeShellCommand("settings put system font_scale $previousFontScale")
            }
            compose.waitUntil(10_000) {
                val config = compose.activity.resources.configuration
                config.screenWidthDp == previousConfig.screenWidthDp &&
                    config.screenHeightDp == previousConfig.screenHeightDp &&
                    config.fontScale == previousConfig.fontScale
            }
        }
    }

    @Test
    fun currentDeviceOverwritesServerAndClearsIndicator() {
        openConflictFromRefresh()
        screenshot("03-resolve-conflict")
        click("Current device")
        click("Save")
        assertResolvedInList(localTitle)
        assertEquals(localBody, posts.server.body)
        screenshot("04-kept-current-device")
        click(localTitle)
        waitFor(localBody)
    }

    @Test
    fun anotherDeviceDiscardsPendingChangesWithoutUploading() {
        saveOffline()
        click("Back to posts")
        reconnectWithRemoteChanges()
        click(localTitle)
        waitFor("Resolve Conflict")
        click("Another device")
        click("Save")
        assertResolvedInList("Web edit")
        assertEquals(0, posts.uploads)
        screenshot("05-kept-another-device")
        click("Web edit")
        waitFor(remoteBody)
    }

    @Test
    fun resolvingConflictFromSearchUpdatesTitleAndClearsOfflineBadge() {
        posts.paginatedSearch = true
        refreshConflict()
        click("Search")
        val searchField = compose.onNode(hasSetTextAction())
        searchField.performTextReplacement("edit")
        waitFor(localTitle)
        hideKeyboard()
        assertConflictInList()
        waitFor("Load more results")
        click("Load more results")
        waitFor("Second edit")
        click(localTitle)
        waitFor("Resolve Conflict")
        node("Another device").performScrollTo().performClick()
        click("Save")
        waitForNode("enabled New post", hasText("New post") and isEnabled())
        compose.onNode(hasSetTextAction() and hasText("edit")).assertExists()
        capturePostRegressionScreenshot("post-search-resolved-conflict")
        assertResolvedInList("Web edit")
        node(localTitle).assertDoesNotExist()
        compose.waitUntil(10_000) { posts.requestedSearchPages.size >= 4 }
        assertEquals(listOf(1, 2, 1, 2), posts.requestedSearchPages.toList())
        node("Second edit").assertIsDisplayed()
    }

    @Test
    fun cancelLeavesOfflineChangesAndCanResolveLater() {
        openConflictFromRefresh()
        click("Cancel")
        assertConflictInList()
        assertEquals(remoteBody, posts.server.body)
        screenshot("06-canceled-conflict")
        click(localTitle)
        waitFor("Resolve Conflict")
    }

    @Test
    fun failedCurrentDeviceUploadKeepsConflictPending() {
        openConflictFromRefresh()
        posts.offline = true
        click("Current device")
        click("Save")
        waitFor("Couldn't connect to the site. Check the address and connection.")
        node("Resolve Conflict").assertIsDisplayed()
        click("Cancel")
        assertConflictInList()
        assertEquals(remoteBody, posts.server.body)
    }

    @Test
    fun conflictIconAndRetryOpenConflictResolver() {
        refreshConflict()
        screenshot("07-conflict-row-icon")
        openPostMenu()
        node("The content was modified on another device").assertIsDisplayed()
        screenshot("08-conflict-retry-menu")
        val latestBody = "Latest server edit"
        posts.server = posts.server.copy(
            body = latestBody,
            preview = latestBody,
            modifiedGmt = posts.server.modifiedGmt?.plusSeconds(1),
        )
        click("Retry")
        waitFor("Resolve Conflict")
        click("Another device")
        click("Save")
        assertResolvedInList("Web edit")
        click("Web edit")
        waitFor(latestBody)
        assertEquals(0, posts.uploads)
    }

    @Test
    fun offlineRetryKeepsPendingEditUntilUploadSucceeds() {
        saveOffline()
        click("Back to posts")
        openPostMenu()
        node("The Internet connection appears to be offline.").assertIsDisplayed()
        screenshot("09-offline-retry-menu")
        click("Retry")
        waitForPostsReady()
        node("Offline changes").assertIsDisplayed()
        assertEquals(0, posts.uploads)

        posts.offline = false
        openPostMenu()
        click("Retry")
        compose.waitUntil(10_000) { posts.server.body == localBody }
        waitForPostsReady()
        node("Offline changes").assertDoesNotExist()
    }

    private fun openPostMenu() {
        compose.onNodeWithContentDescription("More options for $localTitle").performClick()
    }

    private fun connectToSite() {
        compose.activityRule.scenario.onActivity { activity ->
            ViewModelProvider(activity)[PostingViewModel::class.java].connect { posts to "Sample site" }
        }
        waitFor("My Site")
        click("Posts")
        waitForPostsReady()
    }

    private fun saveOffline() {
        click("Original title")
        waitFor("Edit post")
        click("Edit post")
        compose.onNode(hasSetTextAction() and hasText("Title")).performTextReplacement(localTitle)
        hideKeyboard()
        click("More")
        click("Code Editor")
        val content = compose.onNode(hasSetTextAction() and hasText("Content"))
        content.performScrollTo().performTextReplacement(localBody)
        content.assertTextContains(localBody)
        posts.offline = true
        hideKeyboard()
        node("Save draft").performScrollTo().assertIsDisplayed().assertIsEnabled().performClick()
        waitFor("Offline changes")
        node(localTitle).assertIsDisplayed()
        node(localBody).assertIsDisplayed()
        node("Discard").assertDoesNotExist()
    }

    private fun openConflictFromRefresh() {
        refreshConflict()
        click(localTitle)
        waitFor("Resolve Conflict")
        node("Save").assertIsNotEnabled()
    }

    private fun refreshConflict() {
        saveOffline()
        click("Back to posts")
        reconnectWithRemoteChanges()
        click("Refresh")
        assertConflictInList()
    }

    private fun assertConflictInList() {
        compose.waitUntil(25_000) {
            compose.onAllNodes(hasContentDescription("Post conflict")).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithContentDescription("Post conflict").assertIsDisplayed()
        node("Offline changes").assertDoesNotExist()
        node(localTitle).assertIsDisplayed()
        node("New post").assertIsDisplayed()
        node("Resolve Conflict").assertDoesNotExist()
        node("Back to posts").assertDoesNotExist()
    }

    private fun assertResolvedInList(title: String) {
        waitFor("New post")
        node(title).assertIsDisplayed()
        node("Back to posts").assertDoesNotExist()
        node("Resolve Conflict").assertDoesNotExist()
        node("Offline changes").assertDoesNotExist()
        compose.onNodeWithContentDescription("Post conflict").assertDoesNotExist()
    }

    private fun reconnectWithRemoteChanges() {
        posts.server = Post(7, "Web edit", remoteBody, modifiedGmt = Instant.parse("2025-06-02T09:00:00Z"))
        posts.offline = false
    }

    private fun node(text: String) = compose.onNodeWithText(text)

    private fun click(text: String) {
        node(text).performClick()
    }

    private fun hideKeyboard() {
        val ime = WindowInsetsCompat.Type.ime()
        compose.activityRule.scenario.onActivity { activity ->
            WindowCompat.getInsetsController(activity.window, activity.window.decorView).hide(ime)
        }
        compose.waitUntil(5_000) {
            ViewCompat.getRootWindowInsets(compose.activity.window.decorView)?.isVisible(ime) == false
        }
    }

    private fun waitFor(text: String) {
        waitForNode(text, hasText(text))
    }

    private fun waitForPostsReady() {
        waitForNode("enabled Refresh", hasText("Refresh") and hasClickAction() and isEnabled())
    }

    private fun waitForNode(description: String, matcher: SemanticsMatcher) {
        try {
            compose.waitUntil(10_000) { compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }
        } catch (failure: ComposeTimeoutException) {
            throw AssertionError("Timed out waiting for \"$description\".\n${compose.onRoot().printToString(maxDepth = 4)}", failure)
        }
    }

    private fun screenshot(name: String) {
        if (InstrumentationRegistry.getArguments().getString("offlineScreenshots") != "true") return
        compose.waitForIdle()
        val directory = checkNotNull(instrumentation.targetContext.getExternalFilesDir(null))
        assertTrue(UiDevice.getInstance(instrumentation).takeScreenshot(File(directory, "$name.png")))
    }

    private class ReconnectingPosts : Posts {
        override val offlineEditsKey = "offline-ui-test"
        @Volatile var offline = false
        @Volatile var uploads = 0
        @Volatile var server = Post(7, "Original title", "Original body", modifiedGmt = Instant.parse("2025-06-01T09:00:00Z"))
        @Volatile var paginatedSearch = false
        val requestedSearchPages = CopyOnWriteArrayList<Int>()

        override fun list(page: Int, search: String) = online {
            if (paginatedSearch && search.isNotBlank()) {
                requestedSearchPages += page
                val post = if (page == 1) server else Post(8, "Second edit", "")
                PostPage(listOf(post).filter { it.matchesSearch(search) }, hasMore = page == 1)
            } else {
                PostPage(listOf(server).filter { it.matchesSearch(search) })
            }
        }
        override fun open(id: Long) = online { server.also { check(it.id == id) } }
        override fun save(previous: Post?, title: String, body: String, status: String?) = online {
            uploads++
            Post(7, title, body, status ?: server.status, modifiedGmt = Instant.now()).also { server = it }
        }

        private fun <T> online(action: () -> T): T {
            if (offline) throw IOException("Test network is offline")
            return action()
        }
    }

    private companion object {
        const val localTitle = "Offline draft edit"
        const val localBody = "Changes written on the current device."
        const val remoteBody = "Changes written on another device."
    }
}
