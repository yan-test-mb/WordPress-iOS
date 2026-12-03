package org.wordpress.android.port

import android.app.Activity
import android.app.Application
import android.content.res.Configuration
import android.os.Bundle
import android.os.SystemClock
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.swipeDown
import org.json.JSONArray
import org.json.JSONObject
import androidx.compose.ui.test.printToString
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import org.junit.Assert.assertTrue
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

    @Test
    fun pullingDownThePostsListLoadsPostsAddedElsewhere() {
        openDemo()
        node("Hello, WordPress!").assertIsDisplayed()
        addDemoPostBehindTheApp("Written on another device")
        node("Written on another device").assertDoesNotExist()
        compose.onNode(hasScrollToIndexAction()).performTouchInput {
            swipeDown(startY = top + 10f, endY = bottom, durationMillis = 400)
        }
        waitFor("Written on another device")
        compose.onAllNodesWithText("Hello, WordPress!").assertCountEquals(1)

        addDemoPostBehindTheApp("Second remote post")
        click("Search")
        compose.onNode(hasSetTextAction()).performTextReplacement("remote")
        waitFor("Second remote post")
        addDemoPostBehindTheApp("Third remote post")
        compose.onNode(hasScrollToIndexAction()).performTouchInput {
            swipeDown(startY = top + 10f, endY = bottom, durationMillis = 400)
        }
        waitFor("Third remote post")
        node("Hello, WordPress!").assertDoesNotExist()
    }

    @Test
    fun searchFiltersPostsSurvivesOpeningAResultAndCancelRestoresTheList() {
        openDemo()
        click("Search")
        val search = compose.onNode(hasSetTextAction())
        search.performTextReplacement("h")
        compose.waitForIdle()
        node("Your first draft").assertIsDisplayed()
        node("Hello, WordPress!").assertIsDisplayed()

        search.performTextReplacement("  HELLO ")
        waitUntilGone("Your first draft")
        waitFor("Hello, WordPress!")
        node("Hello, WordPress!").assertIsDisplayed()

        search.performTextReplacement("ready to edit")
        waitFor("Your first draft")
        waitUntilGone("Hello, WordPress!")

        search.performTextReplacement("<p>")
        waitFor("No posts match “<p>”.")
        search.performTextReplacement("zz no such post 🦉")
        waitFor("No posts match “zz no such post 🦉”.")

        search.performTextReplacement("hello")
        waitFor("Hello, WordPress!")
        click("Hello, WordPress!")
        waitFor("Back to posts")
        click("Back to posts")
        waitFor("Cancel")
        compose.onNode(hasSetTextAction() and hasText("hello")).assertExists()
        node("Your first draft").assertDoesNotExist()

        compose.activityRule.scenario.recreate()
        waitFor("Posts")
        hideKeyboard()
        device.pressBack()
        waitFor("Search")
        node("Your first draft").assertIsDisplayed()
        node("Hello, WordPress!").assertIsDisplayed()
        click("Search")
        compose.onNode(hasSetTextAction()).performTextReplacement("draft")
        waitUntilGone("Hello, WordPress!")
        click("Cancel")
        node("Hello, WordPress!").assertIsDisplayed()
        node("Your first draft").assertIsDisplayed()
    }

    @Test
    fun savingASearchResultThatNoLongerMatchesRemovesItFromTheResults() {
        openDemo()
        click("Search")
        compose.onNode(hasSetTextAction()).performTextReplacement("  hELLo  ")
        waitFor("Hello, WordPress!")
        click("Hello, WordPress!")
        waitFor("Edit post")
        click("Edit post")
        field("Title").performTextReplacement("Orbit Preview")
        field("Content").performTextReplacement("<p>Nothing to see</p>")
        click("Update published post", scroll = true)
        waitFor("Back to posts")
        click("Back to posts")
        waitFor("No posts match “hELLo”.")
        node("Orbit Preview").assertDoesNotExist()
        click("Cancel")
        node("Orbit Preview").assertIsDisplayed()
    }

    @Test
    fun editorPreviewShowsUnsavedEditsAndClosingReturnsToTheEditor() {
        openDemo()
        click("Your first draft")
        waitFor("Edit post")
        click("Edit post")
        field("Title").performTextReplacement("Previewed title")
        field("Content").performTextReplacement("<p>Previewed <b>body</b></p>")
        click("Preview")
        waitFor("Dismiss")
        node("Previewed title").assertIsDisplayed()
        node("Previewed body").assertIsDisplayed()
        field("Title").assertDoesNotExist()

        compose.activityRule.scenario.recreate()
        waitFor("Dismiss")
        node("Previewed title").assertIsDisplayed()
        click("Dismiss")
        compose.onNode(hasSetTextAction() and hasText("Previewed title")).assertExists()

        click("Preview")
        waitFor("Dismiss")
        hideKeyboard()
        device.pressBack()
        compose.onNode(hasSetTextAction() and hasText("Previewed title")).assertExists()
        node("Discard unsaved changes?").assertDoesNotExist()

        field("Title").performTextReplacement("")
        field("Content").performTextReplacement("")
        click("Preview")
        waitFor("(Untitled)")
        node("This post has no content.").assertIsDisplayed()
        click("Dismiss")
        click("Cancel")
        waitFor("Discard unsaved changes?")
        click("Discard")
        waitFor("Back to posts")
        node("Your first draft").assertIsDisplayed()
    }

    private fun addDemoPostBehindTheApp(title: String) {
        val preferences = instrumentation.targetContext.getSharedPreferences("demo", 0)
        val posts = JSONArray(checkNotNull(preferences.getString("posts", null) ?: seedDemoPosts()))
        val id = (0 until posts.length()).maxOf { posts.getJSONObject(it).getLong("id") } + 1
        val updated = JSONArray().put(JSONObject().put("id", id).put("title", title).put("body", "<p>$title</p>").put("status", "draft"))
        for (index in 0 until posts.length()) updated.put(posts.getJSONObject(index))
        check(preferences.edit().putString("posts", updated.toString()).commit())
    }

    private fun seedDemoPosts(): String {
        val preferences = instrumentation.targetContext.getSharedPreferences("demo", 0)
        val posts = DemoPosts(preferences)
        posts.list(1).posts.firstOrNull()?.let { posts.save(it, it.title, it.body, null) }
        return checkNotNull(preferences.getString("posts", null))
    }

    private fun waitUntilGone(text: String) {
        compose.waitUntil(10_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isEmpty() }
    }

    private fun openDemo() {
        click("Try demo", scroll = true)
        waitFor("Posts")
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
