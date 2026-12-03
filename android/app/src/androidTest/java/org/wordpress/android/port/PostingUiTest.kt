package org.wordpress.android.port

import android.app.Activity
import android.app.Application
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.os.Bundle
import android.os.SystemClock
import androidx.activity.compose.setContent
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.printToString
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import java.io.File
import java.net.UnknownHostException
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PostingUiTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val device = UiDevice.getInstance(instrumentation)

    @Before
    fun clearDemoPosts() {
        check(instrumentation.targetContext.getSharedPreferences("demo", 0).edit().clear().commit())
    }

    @Test
    fun blankSignInIsDisabledAndHttpIsRejectedWithoutBlockingDemo() {
        node("Connect").assertIsNotEnabled()
        field("Site address").performTextReplacement("http://example.invalid")
        field("Username").performTextReplacement("test-user")
        field("Application password").performTextReplacement("not-a-real-password")
        click("Connect", scroll = true)
        waitFor("Enter an HTTPS site address without a username, password, or fragment.")
        openDemo()
        click("Exit demo")
        node("Connect your site").assertIsDisplayed()
    }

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
        compose.activityRule.scenario.onActivity { activity ->
            val posting = PostingViewModel(activity.application, WordPressComOAuth("", "", "")) { site, username, password ->
                WordPressPosts.connect(site, username, password, client)
            }
            val notifications = ViewModelProvider(activity)[NotificationsViewModel::class.java]
            activity.setContent { WordPressApp(posting, notifications) {} }
        }
        field("Username").performTextReplacement("test-user")
        field("Application password").performTextReplacement("not-a-real-password")

        val disabled = "This site's WordPress REST API is disabled. Enable it to connect; XML-RPC-only sites aren't supported."
        field("Site address").performTextReplacement("https://rest-disabled.test")
        click("Connect", scroll = true)
        waitFor(disabled)
        node(disabled).assertIsDisplayed()
        screenshot("A7-rest-disabled")

        val nonWordPress = "This address didn't return a WordPress REST API. Check that it points to a WordPress site with REST enabled."
        field("Site address").performTextReplacement("https://not-wordpress.test")
        node(disabled).assertDoesNotExist()
        click("Connect", scroll = true)
        waitFor(nonWordPress)
        node(nonWordPress).assertIsDisplayed()
        screenshot("A8-not-wordpress")

        val unreachable = "The site's hostname could not be found. Check the site address."
        field("Site address").performTextReplacement("https://unreachable.test")
        click("Connect", scroll = true)
        waitFor(unreachable)
        node(unreachable).assertIsDisplayed()
        screenshot("A8-unreachable")

        val clear = compose.onNodeWithContentDescription("Clear site address")
        clear.assertIsDisplayed().performClick()
        node(unreachable).assertDoesNotExist()
        clear.assertDoesNotExist()
        node("Connect").assertIsNotEnabled()
        screenshot("A9-address-cleared")

        field("Site address").performTextReplacement("https://unreachable.test")
        click("Connect", scroll = true)
        waitFor(unreachable)
        field("Site address").performTextReplacement("")
        node(unreachable).assertDoesNotExist()
        node("Connect").assertIsNotEnabled()
    }

    @Test
    fun phoneSignInStaysPortraitWhenDeviceRotationChanges() {
        assumeTrue(compose.activity.resources.configuration.smallestScreenWidthDp < 600)
        try {
            device.setOrientationLeft()
            compose.activityRule.scenario.onActivity { activity ->
                assertEquals(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT, activity.requestedOrientation)
                assertEquals(Configuration.ORIENTATION_PORTRAIT, activity.resources.configuration.orientation)
            }
            node("Connect your site").assertIsDisplayed()
            screenshot("A12-portrait-with-landscape-rotation")

            openDemo()
            compose.waitUntil(5_000) {
                compose.activity.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
            }
            node("Posts").assertIsDisplayed()
            compose.activityRule.scenario.onActivity { activity ->
                assertEquals(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED, activity.requestedOrientation)
            }
        } finally {
            device.setOrientationNatural()
            device.unfreezeRotation()
        }
    }

    @Test
    fun unconfiguredWordPressComSignInLeavesDemoAvailable() {
        assumeTrue(BuildConfig.WPCOM_CLIENT_ID.isEmpty())
        node("Sign in to WordPress.com").assertIsDisplayed().assertIsNotEnabled()
        node("WordPress.com sign-in isn't configured in this build.").assertIsDisplayed()
        openDemo()
        device.pressBack()
        node("Sign in to WordPress.com").assertIsDisplayed().assertIsNotEnabled()
    }

    @Test
    fun rapidSaveCreatesOneDraftAndLongUnicodeContentSurvivesEditing() {
        openDemo()
        click("New post")
        node("Save draft").performScrollTo().assertIsNotEnabled()
        node("Publish…").performScrollTo().assertIsNotEnabled()
        field("Title").performScrollTo().performTextReplacement("   ")
        node("Save draft").performScrollTo().assertIsNotEnabled()

        val title = "東京 👩🏽‍💻 مرحبا"
        val body = "Línea 日本語 🦉\n".repeat(512)
        field("Title").performScrollTo().performTextReplacement(title)
        field("Content").performScrollTo().performTextReplacement(body)
        compose.activityRule.scenario.recreate()
        compose.onNode(hasSetTextAction() and hasText(body)).assertExists()
        node("Save draft").performScrollTo().performTouchInput {
            click()
            advanceEventTime(60)
            click()
        }
        waitFor("Back to posts")
        node(title).assertIsDisplayed()
        node("Draft").assertIsDisplayed()
        click("Back to posts")
        compose.onAllNodesWithText(title).assertCountEquals(1)
        click(title)
        waitFor("Edit post")
        click("Edit post")
        compose.onNode(hasSetTextAction() and hasText(body)).assertExists()
        field("Content").performScrollTo().performTextReplacement("Updated 🧪 content")
        click("Save draft", scroll = true)
        waitFor("Updated 🧪 content")
        node("Draft").assertIsDisplayed()
    }

    @Test
    fun systemBackAndCancelNeverSilentlyDiscardUnsavedEdits() {
        openDemo()
        click("Your first draft")
        waitFor("Edit post")
        click("Edit post")
        field("Title").performTextReplacement("Unsaved replacement")

        hideKeyboard()
        device.pressBack()
        waitFor("Discard unsaved changes?")
        click("Keep editing")
        compose.onNode(hasSetTextAction() and hasText("Unsaved replacement")).assertExists()
        click("Cancel")
        waitFor("Discard unsaved changes?")
        click("Discard")
        waitFor("Back to posts")
        node("Your first draft").assertIsDisplayed()
        device.pressBack()
        waitFor("Posts")
    }

    @Test
    fun postPreviewActionsStayReadableAtLargeFontOnANarrowScreen() {
        withNarrowLargeFontDisplay {
            openDemo()
            node("Your first draft").performScrollTo().performTouchInput { click() }
            waitFor("Edit post")

            assertSingleLine("Back to posts")
            assertSingleLine("Edit post")
            node("Edit post").performTouchInput { click() }
            node("Title").assertExists()
        }
    }

    @Test
    fun headerKeepsWordPressOnOneLineAtLargeFontOnANarrowScreen() {
        withNarrowLargeFontDisplay {
            node("Connect your site").assertIsDisplayed()
            assertSingleLine("WordPress")
            openDemo()
            assertSingleLine("WordPress")
            node("Your first draft").performScrollTo().performTouchInput { click() }
            waitFor("Edit post")
            assertSingleLine("WordPress")
            node("Edit post").performTouchInput { click() }
            node("Title").assertExists()
            assertSingleLine("WordPress")
        }
    }

    @Test
    fun postsActionsStayReadableAtLargeFontOnANarrowScreen() {
        withNarrowLargeFontDisplay {
            openDemo()
            assertSingleLine("Stats")
            assertSingleLine("Refresh")
            assertSingleLine("Exit demo")
        }
    }

    @Test
    fun statsKeepsPeriodNavigationAndMetricLabelsReadableAtLargeFont() {
        withNarrowLargeFontDisplay {
            openDemo()
            click("Stats")
            waitFor("Insights")
            assertSingleLine("WordPress")
            node("Previous period").performScrollTo()
            assertSingleLine("Previous period")
            node("Next period").performScrollTo()
            assertSingleLine("Next period")
            compose.waitUntil(10_000) { compose.onAllNodesWithText("Comments ", substring = true).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("Comments ", substring = true).performScrollTo()
            assertSingleLine("Comments ", substring = true)
        }
    }

    @Test
    fun blockEditorToolbarKeepsMoreAndHistoryControlsReadableAtLargeFont() {
        withNarrowLargeFontDisplay {
            openDemo()
            click("New post")
            node("Title").assertExists()
            for (label in listOf("Cancel", "Undo", "Redo", "More")) {
                assertSingleLine(label)
            }
            node("More").performTouchInput { click() }
            node("Post Settings").assertIsDisplayed()
        }
    }

    private fun assertSingleLine(label: String, substring: Boolean = false) {
        val action = compose.onNodeWithText(label, substring = substring, useUnmergedTree = true)
        val layout = mutableListOf<TextLayoutResult>()
        action.assertIsDisplayed().performSemanticsAction(SemanticsActions.GetTextLayoutResult) {
            it(layout)
        }
        assertEquals(label, 1, layout.single().lineCount)
        assertFalse(label, layout.single().isLineEllipsized(0))
    }

    private fun withNarrowLargeFontDisplay(test: () -> Unit) {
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
            test()
        } finally {
            device.executeShellCommand("wm size $previousSize")
            if (previousFontScale == "null") {
                device.executeShellCommand("settings delete system font_scale")
            } else {
                device.executeShellCommand("settings put system font_scale $previousFontScale")
            }
        }
    }

    @Test
    fun recreationKeepsPublishConfirmationAndNothingPublishesUntilConfirmed() {
        openDemo()
        click("New post")
        field("Title").performTextReplacement("Publish confirmation test")
        click("Publish…", scroll = true)
        waitFor("Publish this post?")
        compose.activityRule.scenario.recreate()
        node("Publish this post?").assertIsDisplayed()
        device.pressBack()
        node("Publish this post?").assertDoesNotExist()
        click("Save draft", scroll = true)
        waitFor("Back to posts")
        node("Draft").assertIsDisplayed()
        click("Edit post")
        click("Publish…", scroll = true)
        waitFor("Publish this post?")
        click("Publish")
        waitFor("Published")
        node("Publish confirmation test").assertIsDisplayed()
    }

    @Test
    fun restoringDemoWithNoRetainedViewModelKeepsTheUnsavedEditor() {
        openDemo()
        click("New post")
        field("Title").performTextReplacement("Unsaved demo title")
        field("Content").performTextReplacement("Unsaved demo text")

        val scenario = compose.activityRule.scenario
        scenario.onActivity { it.viewModelStore.clear() }
        scenario.recreate()

        waitFor("New post")
        compose.onNode(hasSetTextAction() and hasText("Unsaved demo title")).assertExists()
        compose.onNode(hasSetTextAction() and hasText("Unsaved demo text")).assertExists()
        click("Save draft", scroll = true)
        waitFor("Back to posts")
        node("Unsaved demo title").assertIsDisplayed()
    }

    @Test
    @SdkSuppress(minSdkVersion = 29)
    fun committedFirstSaveRestoresTheSavedPostInsteadOfANewEditor() {
        openDemo()
        click("New post")
        val title = "First save interrupted by process death"
        val body = "Saved content"
        field("Title").performTextReplacement(title)
        field("Content").performTextReplacement(body)

        val scenario = compose.activityRule.scenario
        val activity = compose.activity
        val application = activity.application
        val preferences = application.getSharedPreferences("demo", 0)
        val callbacks = object : Application.ActivityLifecycleCallbacks {
            override fun onActivityPreSaveInstanceState(activity: Activity, outState: Bundle) {
                if (activity === composeActivity) {
                    ViewModelProvider(composeActivity)[PostingViewModel::class.java].save(title, body)
                }
            }

            override fun onActivityPostSaveInstanceState(activity: Activity, outState: Bundle) {
                if (activity !== composeActivity) return
                val deadline = SystemClock.elapsedRealtime() + 5_000
                val posts = DemoPosts(preferences)
                while (posts.list(1).posts.none { it.title == title }) {
                    check(SystemClock.elapsedRealtime() < deadline) { "Demo save did not reach storage" }
                    SystemClock.sleep(10)
                }
                check(preferences.edit().commit())
                composeActivity.viewModelStore.clear()
            }

            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
            override fun onActivityStarted(activity: Activity) = Unit
            override fun onActivityResumed(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivityStopped(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
            private val composeActivity = activity
        }
        application.registerActivityLifecycleCallbacks(callbacks)
        try {
            scenario.recreate()
        } finally {
            application.unregisterActivityLifecycleCallbacks(callbacks)
        }

        waitFor("Back to posts")
        node(title).assertIsDisplayed()
        node(body).assertIsDisplayed()
        click("Back to posts")
        compose.onAllNodesWithText(title).assertCountEquals(1)
        click("New post")
        field("Title").assertExists()
        field("Content").assertExists()
        compose.onNode(hasSetTextAction() and hasText(title)).assertDoesNotExist()
        compose.onNode(hasSetTextAction() and hasText(body)).assertDoesNotExist()
    }

    @Test
    fun lightAppSurfaceKeepsReadableStatusBarIconsInSystemDarkMode() {
        val previousMode = device.executeShellCommand("cmd uimode night").trim().substringAfterLast(' ')
        try {
            device.executeShellCommand("cmd uimode night yes")
            compose.waitUntil(5_000) {
                compose.activity.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK ==
                    Configuration.UI_MODE_NIGHT_YES
            }
            compose.activityRule.scenario.onActivity { activity ->
                assertTrue(WindowCompat.getInsetsController(activity.window, activity.window.decorView).isAppearanceLightStatusBars)
            }
        } finally {
            device.executeShellCommand("cmd uimode night $previousMode")
        }
    }

    private fun openDemo() {
        click("Try demo", scroll = true)
        waitFor("Posts")
    }

    private fun screenshot(name: String) {
        if (InstrumentationRegistry.getArguments().getString("captureSignInScreenshots") != "true") return
        val directory = checkNotNull(instrumentation.targetContext.getExternalFilesDir(null))
        check(device.takeScreenshot(File(directory, "$name.png")))
    }

    private fun hideKeyboard() {
        compose.waitForIdle()
        val ime = WindowInsetsCompat.Type.ime()
        compose.activityRule.scenario.onActivity { activity ->
            WindowCompat.getInsetsController(activity.window, activity.window.decorView).hide(ime)
        }
        compose.waitUntil(5_000) {
            ViewCompat.getRootWindowInsets(compose.activity.window.decorView)?.isVisible(ime) == false
        }
    }

    private fun node(text: String) = compose.onNodeWithText(text)

    private fun field(label: String) = compose.onNode(hasSetTextAction() and hasText(label))

    private fun click(text: String, scroll: Boolean = false) {
        val target = node(text)
        if (scroll) {
            hideKeyboard()
            target.performScrollTo().assertIsDisplayed().performTouchInput { click() }
        } else {
            target.performClick()
        }
    }

    private fun waitFor(text: String) {
        try {
            compose.waitUntil(10_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
        } catch (failure: ComposeTimeoutException) {
            throw AssertionError("Timed out waiting for \"$text\".\n${compose.onRoot().printToString(maxDepth = 4)}", failure)
        }
    }
}
