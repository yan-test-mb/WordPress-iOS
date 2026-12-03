package org.wordpress.android.port

import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasClickAction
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

    private fun verifyReturningConnectivity(fromDashboard: Boolean) {
        val device = UiDevice.getInstance(instrumentation)
        val connectivity = checkNotNull(instrumentation.targetContext.getSystemService(ConnectivityManager::class.java))
        try {
            device.executeShellCommand("svc data disable")
            device.executeShellCommand("svc wifi disable")
            compose.waitUntil(15_000) { connectivity.activeNetwork == null }
            saveOffline()
            click("Back to posts")
            node("Offline changes").assertIsDisplayed()
            if (fromDashboard) {
                click("My Site")
                node("Posts").assertIsDisplayed()
            }
            posts.offline = false
            device.executeShellCommand("svc wifi enable")
            compose.waitUntil(25_000) { posts.server.body == localBody }
            if (fromDashboard) {
                node("Posts").assertIsDisplayed()
            } else {
                waitForPostsReady()
            }
            node("Offline changes").assertDoesNotExist()
        } finally {
            device.executeShellCommand("svc wifi enable")
            device.executeShellCommand("svc data enable")
            compose.waitUntil(25_000) {
                connectivity.getNetworkCapabilities(connectivity.activeNetwork)
                    ?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
            }
        }
    }

    @Test
    fun currentDeviceOverwritesServerAndClearsIndicator() {
        openConflictFromRefresh()
        screenshot("03-resolve-conflict")
        click("Current device")
        click("Save")
        waitFor(localBody)
        assertEquals(localBody, posts.server.body)
        screenshot("04-kept-current-device")
        click("Back to posts")
        node("Offline changes").assertDoesNotExist()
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
        waitFor(remoteBody)
        assertEquals(0, posts.uploads)
        screenshot("05-kept-another-device")
        click("Back to posts")
        node("Offline changes").assertDoesNotExist()
    }

    @Test
    fun cancelLeavesOfflineChangesAndCanResolveLater() {
        openConflictFromRefresh()
        click("Cancel")
        compose.onNodeWithContentDescription("Post conflict").assertIsDisplayed()
        node("Offline changes").assertDoesNotExist()
        node(localTitle).assertIsDisplayed()
        assertEquals(remoteBody, posts.server.body)
        screenshot("06-canceled-conflict")
        click(localTitle)
        waitFor("Resolve Conflict")
    }

    @Test
    fun conflictIconAndRetryOpenConflictResolver() {
        openConflictFromRefresh()
        click("Cancel")
        compose.onNodeWithContentDescription("Post conflict").assertIsDisplayed()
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
        saveOffline()
        click("Back to posts")
        reconnectWithRemoteChanges()
        click("Refresh")
        waitFor("Resolve Conflict")
        node("Save").assertIsNotEnabled()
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

        override fun list(page: Int) = PostPage(listOf(online { server }))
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
