package org.wordpress.android.port

import android.app.Activity
import android.app.Application
import android.app.Instrumentation
import android.app.LocaleManager
import android.content.Intent
import android.net.Uri
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.icu.text.DateFormat
import android.icu.util.TimeZone
import android.os.Bundle
import android.os.LocaleList
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.style.ResolvedTextDirection
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.click
import androidx.compose.ui.test.filterToOne
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextInputSelection
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.swipeDown
import org.json.JSONArray
import org.json.JSONObject
import androidx.compose.ui.test.printToString
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.unit.dp
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsAnimationCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import java.io.ByteArrayInputStream
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.util.Date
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
        node("Enter your existing site address").assertIsDisplayed()
        node("Application password").assertDoesNotExist()
        field("Site address").assertDoesNotExist()
        click("Enter your existing site address")
        node("Add Self-Hosted Site").assertIsDisplayed()
        node("Continue").assertIsNotEnabled()
        node("Application password").assertDoesNotExist()
        captureSignInScreenshot("site-address")
        field("Site address").performTextReplacement("http://example.invalid")
        click("Continue", scroll = true)
        val addressError = "Enter an HTTPS site address without a username, password, or fragment."
        waitFor(addressError)
        compose.onNodeWithContentDescription("Clear site address").assertIsDisplayed().performClick()
        node(addressError).assertDoesNotExist()
        node("Continue").assertIsNotEnabled()

        field("Site address").performTextReplacement("http://example.invalid")
        click("Continue", scroll = true)
        waitFor(addressError)
        field("Site address").performTextReplacement("")
        node(addressError).assertDoesNotExist()
        node("Continue").assertIsNotEnabled()

        click("Cancel", scroll = true)
        node("Enter your existing site address").assertIsDisplayed()
        captureSignInScreenshot("prologue")
        openDemo()
        click("Back")
        click("Me")
        click("Exit demo")
        compose.onNode(hasText("Exit demo") and hasAnyAncestor(isDialog())).performClick()
        node("Connect your site").assertIsDisplayed()
    }

    @Test
    fun openingTagsClearsTheLikedGateAndClosingTagsSelectsDiscover() {
        click("Reader")
        node("Liked").performScrollTo().assertIsDisplayed().performClick()
        val signIn = "Sign in to WordPress.com to use this feature."
        node(signIn).assertIsDisplayed()

        node("Tags").performScrollTo().assertIsDisplayed().performClick()
        node("Tags").assertIsSelected()
        node(signIn).assertDoesNotExist()
        node("Enter a tag to browse articles.").assertIsDisplayed()

        node("Tags").performScrollTo().assertIsDisplayed().performClick()
        node("Discover").assertIsSelected()
        node("Enter a tag to browse articles.").assertDoesNotExist()
    }

    @Test
    fun scheduledPostLabelsFollowClockPreferenceWithoutMovingTheSchedule() {
        val instant = Instant.parse("2099-03-08T07:30:00Z")
        check(instrumentation.targetContext.getSharedPreferences("demo", 0).edit().putString(
            "posts",
            """[{"id":1,"title":"Scheduled post","body":"","status":"future","date_gmt":"$instant"}]""",
        ).commit())
        val previousClock = device.executeShellCommand("settings get system time_12_24").trim()
        val locale = compose.activity.resources.configuration.locales[0]
        fun assertScheduledTime(skeleton: String) {
            val expectedTime = DateFormat.getInstanceForSkeleton(skeleton, locale)
                .apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date.from(instant))
            val label = hasText("Scheduled ·", substring = true) and hasText(expectedTime, substring = true)
            compose.waitUntil(5_000) { compose.onAllNodes(label).fetchSemanticsNodes().isNotEmpty() }
            compose.onNode(label).assertIsDisplayed()
        }
        try {
            device.executeShellCommand("settings put system time_12_24 12")
            openDemo()
            assertScheduledTime("hm")
            device.executeShellCommand("settings put system time_12_24 24")
            assertScheduledTime("Hm")
            click("Scheduled post")
            waitFor("Back to posts")
            assertScheduledTime("Hm")
            device.executeShellCommand("settings put system time_12_24 12")
            assertScheduledTime("hm")
        } finally {
            if (previousClock == "null") {
                device.executeShellCommand("settings delete system time_12_24")
            } else {
                device.executeShellCommand("settings put system time_12_24 $previousClock")
            }
        }
    }

    @Test
    fun scheduledTabLabelIsReadableAtLargeFontOnANarrowScreen() {
        withNarrowLargeFontDisplay {
            check(instrumentation.targetContext.getSharedPreferences("demo", 0).edit().putString(
                "posts",
                """[{"id":1,"title":"Scheduled post","body":"","status":"future","date_gmt":"2099-03-08T07:30:00Z"}]""",
            ).commit())
            openDemo()
            click("Scheduled")
            assertSingleLine("Scheduled")
            compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Scheduled post"))
            node("Scheduled post").assertIsDisplayed()
        }
    }

    @Test
    fun inlineFormattingButtonsHaveSpokenNamesAndButtonRoles() {
        openDemo()
        click("New post")
        for (label in listOf("Bold", "Italic", "Strikethrough", "Inline code")) {
            compose.onNodeWithContentDescription(label)
                .assertIsDisplayed()
                .assert(hasClickAction() and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
        }
    }

    @Test
    fun scheduledPostsShowSoonestFirstWithDatesInListAndPreview() {
        val later = "2099-12-13T18:00:00Z"
        val sooner = "2099-12-10T18:00:00Z"
        val posts = """
            [
                {"id":1,"title":"Scheduled in 10 days","body":"<p>Later post.</p>","status":"future","date_gmt":"$later"},
                {"id":2,"title":"Regular draft","body":"","status":"draft"},
                {"id":3,"title":"Scheduled in 7 days","body":"<p>Sooner post.</p>","status":"future","date_gmt":"$sooner"}
            ]
        """.trimIndent()
        check(instrumentation.targetContext.getSharedPreferences("demo", 0).edit().putString("posts", posts).commit())
        openDemo()

        val soonerRow = node("Scheduled in 7 days").assertIsDisplayed()
        val draftRow = node("Regular draft").assertIsDisplayed()
        val laterRow = node("Scheduled in 10 days").assertIsDisplayed()
        assertTrue(soonerRow.fetchSemanticsNode().boundsInRoot.top < draftRow.fetchSemanticsNode().boundsInRoot.top)
        assertTrue(draftRow.fetchSemanticsNode().boundsInRoot.top < laterRow.fetchSemanticsNode().boundsInRoot.top)
        val formatter = DateFormat.getDateTimeInstance(
            DateFormat.MEDIUM, DateFormat.SHORT, instrumentation.targetContext.resources.configuration.locales[0],
        ).apply { timeZone = TimeZone.getTimeZone("UTC") }
        val soonerLabel = "Scheduled · ${formatter.format(Date.from(Instant.parse(sooner)))}"
        val laterLabel = "Scheduled · ${formatter.format(Date.from(Instant.parse(later)))}"
        assertEquals(soonerRow.fetchSemanticsNode().id, node(soonerLabel).assertIsDisplayed().fetchSemanticsNode().id)
        assertEquals(laterRow.fetchSemanticsNode().id, node(laterLabel).assertIsDisplayed().fetchSemanticsNode().id)

        click("Scheduled")
        node("Scheduled").assertIsSelected()
        draftRow.assertDoesNotExist()
        assertTrue(soonerRow.fetchSemanticsNode().boundsInRoot.top < laterRow.fetchSemanticsNode().boundsInRoot.top)
        captureScheduleScreenshot("android-scheduled-tab")
        soonerRow.performClick()
        waitFor("Back to posts")
        node(soonerLabel).assertIsDisplayed()
        node(laterLabel).assertDoesNotExist()
        click("Back to posts")
        node("Scheduled").assertIsSelected()
        click("All posts")
        draftRow.assertIsDisplayed()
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
            captureSignInScreenshot("A12-portrait-with-landscape-rotation")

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
    fun openingReaderFromSignInAllowsRotationUntilReturning() {
        assumeTrue(compose.activity.resources.configuration.smallestScreenWidthDp < 600)
        try {
            device.setOrientationLeft()
            click("Reader")
            compose.waitUntil(5_000) {
                compose.activity.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
            }
            node("Back").assertIsDisplayed()
            click("Back")
            compose.waitUntil(5_000) {
                compose.activity.resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT
            }
            node("Connect your site").assertIsDisplayed()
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
        click("Me")
        click("Exit demo")
        compose.onNode(hasText("Exit demo") and hasAnyAncestor(isDialog())).performClick()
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
        enterCodeEditor()
        field("Content").performScrollTo().performTextReplacement(body)
        compose.activityRule.scenario.recreate()
        compose.onNode(hasSetTextAction() and hasText(body)).assertExists()
        hideKeyboard()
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
        enterCodeEditor()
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
        val title = field("Title")
        editWithKeyboard(title, "Unsaved replacement")
        title.assertTextContains("Unsaved replacement")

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

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun mediaEditsCanBeKeptSavedOrDiscardedWithEitherBackAction() {
        openDemo()
        click("Media library")
        waitFor("Site photos")
        click("Site photos")
        click("Details")
        val title = field("Title")
        val caption = field("Caption")
        val alt = field("Alt text")
        node("Save").assertIsNotEnabled()
        title.performScrollTo().performTextReplacement("Site image")
        hideKeyboard()
        caption.performScrollTo().performTextReplacement("Site notes")
        caption.performTextInputSelection(TextRange(4))
        caption.performTextInput(" media")
        hideKeyboard()
        editWithKeyboard(alt, "Site logo")
        caption.assertTextContains("Site media notes")
        node("Save").assertIsEnabled()

        device.pressBack()
        waitFor("Discard changes?")
        click("Keep editing")
        caption.assertTextContains("Site media notes")
        click("Back")
        waitFor("Discard changes?")
        click("Keep editing")
        click("Back to library")
        waitFor("Discard changes?")
        click("Keep editing")
        title.assertTextContains("Site image")
        alt.assertTextContains("Site logo")

        click("Save", scroll = true)
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasText("Back to library") and isEnabled()).fetchSemanticsNodes().isNotEmpty()
        }
        node("Save").assertIsNotEnabled()
        click("Back to library")
        waitFor("Media library")
        click("Site image")
        click("Details")
        title.assertTextContains("Site image")
        caption.assertTextContains("Site media notes")
        alt.assertTextContains("Site logo")
        caption.performScrollTo().performTextReplacement("Discard this")
        hideKeyboard()
        click("Back to library")
        waitFor("Discard changes?")
        click("Discard")
        waitFor("Media library")
        click("Site image")
        click("Details")
        caption.assertTextContains("Site media notes")
        node("Save").assertIsNotEnabled()
    }

    @Test
    fun postPreviewActionsStayReadableAtLargeFontOnANarrowScreen() {
        withNarrowLargeFontDisplay {
            openDemo()
            compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Your first draft"))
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
            compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Your first draft"))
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
            click("Back")
            click("Me")
            node("Exit demo").performScrollTo()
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
    fun mediaToolbarKeepsAddMediaOnOneLineAtLargeFontOnANarrowScreen() {
        withNarrowLargeFontDisplay {
            openDemo()
            click("Media library")
            assertSingleLine("Add media")
        }
    }

    @Test
    fun mediaGridIsReachableAfterUploadingALongFilenameAtLargeFont() {
        withNarrowLargeFontDisplay {
            openDemo()
            click("Media library")
            val title = "東京_مرحبا_${"long_filename_".repeat(12)}photo"
            val activity = compose.activity
            val library = compose.runOnUiThread { ViewModelProvider(activity)[PostingViewModel::class.java].mediaLibrary }
            compose.waitUntil(5_000) { !library.state.busy }
            compose.runOnIdle {
                library.upload {
                    MediaUpload("$title.jpg", "image/jpeg", { ByteArrayInputStream(byteArrayOf(1)) })
                }
            }
            waitFor("Uploaded $title")
            compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText(title))
            node(title).assertIsDisplayed().performClick()
            click("Details")
            node("Back to library").assertIsDisplayed()
        }
    }

    @Test
    fun mediaPlaceholderTypeStaysReadableAfterRotationAtLargeFont() {
        withNarrowLargeFontDisplay {
            openDemo()
            click("Media library")
            try {
                device.setOrientationLeft()
                compose.waitUntil(10_000) {
                    compose.activity.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
                }
                compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Site guide"))
                val label = compose.onAllNodesWithText("Documents", useUnmergedTree = true)
                    .filterToOne(hasAnyAncestor(hasClickAction() and hasAnyDescendant(hasText("Site guide"))))
                assertSingleLine("Documents", label)
            } finally {
                device.setOrientationNatural()
                device.unfreezeRotation()
            }
        }
    }

    @Test
    fun restoringDemoWithNoRetainedViewModelKeepsTheMediaLibrary() {
        openDemo()
        click("Media library")
        waitFor("Site photos")

        val scenario = compose.activityRule.scenario
        scenario.onActivity { it.viewModelStore.clear() }
        scenario.recreate()

        waitFor("Site photos")
        node("Add media").assertIsDisplayed()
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
        assertSingleLine(label, action)
    }

    private fun assertSingleLine(label: String, action: SemanticsNodeInteraction) {
        val layout = mutableListOf<TextLayoutResult>()
        action.assertIsDisplayed().performSemanticsAction(SemanticsActions.GetTextLayoutResult) {
            it(layout)
        }
        assertEquals(label, 1, layout.single().lineCount)
        assertFalse(label, layout.single().isLineEllipsized(0))
    }

    private fun withNarrowLargeFontDisplay(test: () -> Unit) {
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
            test()
        } finally {
            device.executeShellCommand("wm size $previousSize")
            if (previousFontScale == "null") {
                device.executeShellCommand("settings delete system font_scale")
            } else {
                device.executeShellCommand("settings put system font_scale $previousFontScale")
            }
            compose.waitUntil("original display size and font scale restored", 10_000) {
                val config = compose.activity.resources.configuration
                config.screenWidthDp == previousConfig.screenWidthDp &&
                    config.screenHeightDp == previousConfig.screenHeightDp &&
                    config.fontScale == previousConfig.fontScale
            }
        }
    }

    @Test
    fun postSettingsCancelConfirmsOnlyUnappliedChanges() {
        openDemo()
        click("New post")
        val settingsCancel = compose.onNode(hasText("Cancel") and hasAnyAncestor(isDialog() and hasAnyDescendant(hasText("Post settings"))))
        val message = "You have unsaved changes. Are you sure you want to discard them?"
        val excerpt = field("Excerpt")

        click("Draft · Public")
        settingsCancel.performClick()
        node("Post settings").assertDoesNotExist()
        node(message).assertDoesNotExist()

        click("Draft · Public")
        excerpt.performScrollTo().performTextReplacement("Unapplied excerpt")
        settingsCancel.performClick()
        node(message).assertIsDisplayed()
        capturePostSettingsScreenshot("android-post-settings-discard")
        device.pressBack()
        node(message).assertDoesNotExist()
        excerpt.assertTextContains("Unapplied excerpt")

        settingsCancel.performClick()
        click("Discard Changes")
        node("Post settings").assertDoesNotExist()
        click("Draft · Public")
        field("Excerpt").performScrollTo()
        compose.onNode(hasSetTextAction() and hasText("Unapplied excerpt")).assertDoesNotExist()
    }

    @Test
    fun accessibleScheduleHourSelectionSetsExactlyTheRequestedHourAtMaximumFontSize() = withNarrowLargeFontDisplay {
        val previousClock = device.executeShellCommand("settings get system time_12_24").trim()
        try {
            device.executeShellCommand("settings put system time_12_24 24")
            openDemo()
            click("New post")
            click("Draft · Public")
            node("Choose date and time").performScrollTo().performClick()
            openTimePickerForTomorrow()

            val currentHour = compose.onNode(hasText("Hour:", substring = true))
            currentHour.performScrollTo().assertIsDisplayed().performClick()
            node("08").performScrollTo().assertIsDisplayed()
            assertSingleLine("08")
            capturePostRegressionScreenshot("schedule-hour-large-text")
            val root = checkNotNull(instrumentation.uiAutomation.rootInActiveWindow)
            val hour = root.accessibilitySubtree().single { it.text?.toString() == "08" }
            val option = generateSequence(hour) { it.parent }.first { it.isClickable }
            assertTrue("Accessibility click on hour 08", option.performAction(AccessibilityNodeInfo.ACTION_CLICK))

            waitFor("Hour: 08")
            assertSingleLine("Hour: 08")
            val minute = compose.onNode(hasText("Minute:", substring = true)).performScrollTo().assertIsDisplayed()
                .fetchSemanticsNode().config[SemanticsProperties.Text].single().text.substringAfter(": ")
            capturePostRegressionScreenshot("schedule-time-large-text")
            click("Set date and time")
            compose.onNode(hasText("08:$minute", substring = true)).performScrollTo().assertIsDisplayed()
        } finally {
            device.executeShellCommand(
                if (previousClock == "null") "settings delete system time_12_24"
                else "settings put system time_12_24 $previousClock",
            )
        }
    }

    @Test
    fun scheduleTimeCanBeEditedInLandscapeOnANarrowScreenWithLargeText() {
        val previousConfig = Configuration(compose.activity.resources.configuration)
        val previousSize = device.executeShellCommand("wm size").lineSequence()
            .firstOrNull { it.startsWith("Override size: ") }
            ?.substringAfter(": ") ?: "reset"
        val previousFontScale = device.executeShellCommand("settings get system font_scale").trim()
        val previousOrientation = device.executeShellCommand("wm user-rotation").trim()
        try {
            openDemo()
            click("New post")
            click("Draft · Public")
            node("Tomorrow 09:00").performScrollTo().performClick()
            node("Choose date and time").performScrollTo().performClick()
            click("Next")
            waitFor("Select time")

            device.executeShellCommand("wm user-rotation lock 1")
            device.executeShellCommand("wm size 320dpx569dp")
            device.executeShellCommand("settings put system font_scale 2.0")
            compose.waitUntil(10_000) {
                val config = compose.activity.resources.configuration
                config.orientation == Configuration.ORIENTATION_LANDSCAPE &&
                    config.screenHeightDp <= 320 && config.fontScale == 2f
            }
            val timeDialog = isDialog() and hasAnyDescendant(hasText("Select time"))
            val minute = compose.onNode(hasText("Minute:", substring = true) and hasAnyAncestor(timeDialog))
            minute.performScrollTo().assertIsDisplayed().performTouchInput { click() }
            node("05").performScrollTo().assertIsDisplayed().performTouchInput { click() }
            node("Minute: 05").performScrollTo().assertIsDisplayed()
            node("Set date and time").assertIsDisplayed()
        } finally {
            device.executeShellCommand("wm size $previousSize")
            device.executeShellCommand(
                if (previousFontScale == "null") "settings delete system font_scale"
                else "settings put system font_scale $previousFontScale",
            )
            device.executeShellCommand("wm user-rotation $previousOrientation")
            compose.waitUntil(10_000) {
                val config = compose.activity.resources.configuration
                config.screenWidthDp == previousConfig.screenWidthDp &&
                    config.screenHeightDp == previousConfig.screenHeightDp &&
                    config.fontScale == previousConfig.fontScale
            }
        }
    }

    @Test
    fun recreationKeepsUnappliedSchedulingSettings() {
        openDemo()
        click("New post")
        field("Title").performTextReplacement("Scheduling settings test")
        click("Publish…", scroll = true)
        click("Edit post settings")
        node("Choose date and time").performScrollTo().performClick()
        val dateLabel = chooseTomorrow(capture = true)
        compose.onNode(dateLabel).assertIsDisplayed()
        field("Excerpt").performTextReplacement("Unsaved excerpt")
        device.pressBack()
        node("Post settings").assertIsDisplayed()

        compose.activityRule.scenario.recreate()

        node("Post settings").assertIsDisplayed()
        compose.onNode(dateLabel).assertIsDisplayed()
        field("Excerpt").assertTextContains("Unsaved excerpt")
        click("Done")
        click("Schedule…", scroll = true)
        node("Schedule this post?").assertIsDisplayed()
        compose.onNode(dateLabel).assertIsDisplayed()
    }

    @Test
    fun cancelPrepublishAfterPickingFutureDateKeepsThePostADraft() {
        openDemo()
        click("New post")
        field("Title").performTextReplacement("Keep this draft")
        click("Publish…", scroll = true)
        click("Publish date: Immediately")
        chooseTomorrow()
        node("Schedule this post?").assertIsDisplayed()
        val cancelPublish = compose.onNode(hasText("Cancel") and hasAnyAncestor(isDialog()))
        cancelPublish.performClick()
        node("Draft · Public").assertIsDisplayed()
        click("Publish…", scroll = true)
        node("Publish date: Immediately").assertIsDisplayed()
        cancelPublish.performClick()
        click("Save draft", scroll = true)
        waitFor("Back to posts")
        click("Back to posts")
        node("Keep this draft").assertIsDisplayed()
        click("Scheduled")
        node("Keep this draft").assertDoesNotExist()
    }

    @Test
    fun editingSettingsFromPrepublishKeepsTheSelectedDateUntilSettingsAreCancelled() {
        openDemo()
        click("New post")
        field("Title").performTextReplacement("Schedule settings")
        click("Publish…", scroll = true)
        click("Publish date: Immediately")
        val selectedDate = chooseTomorrow()
        node("Edit post settings").performScrollTo().performClick()
        waitFor("Post settings")
        compose.onNode(selectedDate and hasAnyAncestor(isDialog())).performScrollTo().assertIsDisplayed()
        compose.onNode(hasText("Cancel") and hasAnyAncestor(isDialog())).performClick()
        click("Publish…", scroll = true)
        node("Publish date: Immediately").assertIsDisplayed()
    }

    private fun openTimePickerForTomorrow(capture: Boolean = false): String {
        waitFor("Next")
        val tomorrow = LocalDate.now().plusDays(1)
        val formatter = java.text.DateFormat.getDateInstance(
            java.text.DateFormat.MEDIUM, instrumentation.targetContext.resources.configuration.locales[0],
        )
        val date = formatter.format(java.sql.Date.valueOf(tomorrow.toString()))
        if (capture) captureScheduleScreenshot("android-schedule-date-picker")
        val calendarDay = java.text.DateFormat.getDateInstance(
            java.text.DateFormat.LONG, instrumentation.targetContext.resources.configuration.locales[0],
        ).format(java.sql.Date.valueOf(tomorrow.toString()))
        val day = hasText(calendarDay, substring = true)
        if (tomorrow.dayOfMonth == 1) compose.onNodeWithContentDescription("Next month").performClick()
        compose.onNode(hasClickAction() and day).performClick()
        click("Next")
        waitFor("Select time")
        return date
    }

    private fun chooseTomorrow(capture: Boolean = false): SemanticsMatcher {
        val date = openTimePickerForTomorrow(capture)
        if (capture) captureScheduleScreenshot("android-schedule-time-picker")
        click("Set date and time")
        return hasText(date, substring = true)
    }

    private fun captureScheduleScreenshot(name: String) {
        if (InstrumentationRegistry.getArguments().getString("captureScheduleScreenshots") != "true") return
        val directory = checkNotNull(instrumentation.targetContext.getExternalFilesDir(null))
        check(device.takeScreenshot(File(directory, "$name.png")))
    }

    @Test
    @SdkSuppress(minSdkVersion = 33)
    fun tomorrowScheduleShortcutUsesArabicDigits() {
        val locales = checkNotNull(instrumentation.targetContext.getSystemService(LocaleManager::class.java))
        val previous = locales.applicationLocales
        try {
            openDemo()
            click("New post")
            locales.applicationLocales = LocaleList.forLanguageTags("ar")
            waitFor("Draft · Public")
            click("Draft · Public")
            waitFor("+١ hour")
            node("Tomorrow ٠٩:٠٠").performScrollTo().assertIsDisplayed()
        } finally {
            locales.applicationLocales = previous
        }
    }

    @Test
    @SdkSuppress(minSdkVersion = 33)
    fun postSettingsStatusChoicesFollowArabicLayoutDirection() {
        val locales = checkNotNull(instrumentation.targetContext.getSystemService(LocaleManager::class.java))
        val previous = locales.applicationLocales
        try {
            openDemo()
            click("New post")
            locales.applicationLocales = LocaleList.forLanguageTags("ar")
            compose.waitUntil(10_000) {
                var isArabic = false
                compose.activityRule.scenario.onActivity {
                    isArabic = it.resources.configuration.locales[0].language == "ar"
                }
                isArabic
            }
            waitFor("Draft · Public")
            click("Draft · Public")

            val draft = node("Draft").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            val published = node("Published").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            assertTrue("The first status choice should start on the right in Arabic", draft.left > published.left)

            fun layoutFor(label: String): TextLayoutResult {
                val layouts = mutableListOf<TextLayoutResult>()
                node(label).assertIsDisplayed().performSemanticsAction(SemanticsActions.GetTextLayoutResult) {
                    it(layouts)
                }
                return layouts.single()
            }
            val featured = layoutFor("No featured image set.")
            val shortcut = layoutFor("+١ hour")
            assertEquals(TextDirection.Content, featured.layoutInput.style.textDirection)
            assertEquals(TextDirection.Content, shortcut.layoutInput.style.textDirection)
            assertEquals(ResolvedTextDirection.Ltr, featured.getParagraphDirection(0))
            assertEquals(ResolvedTextDirection.Ltr, shortcut.getParagraphDirection(0))
            val periodIndex = "No featured image set.".lastIndex
            val period = featured.getBoundingBox(periodIndex).left
            val plus = shortcut.getBoundingBox(0).left
            val digit = shortcut.getBoundingBox(1).left
            val hour = shortcut.getBoundingBox(3).left
            assertTrue("The period should follow the English sentence", period > featured.getBoundingBox(periodIndex - 1).left)
            assertTrue("The signed number should precede the English unit", plus < digit && digit < hour)
        } finally {
            locales.applicationLocales = previous
        }
    }

    @Test
    fun postOrganizationAppearsInSettingsAndPublishSummaryThenShowsViewAndShare() {
        openDemo()
        click("New post")
        field("Title").performTextReplacement("Organization example")
        click("Publish…", scroll = true)
        click("Edit post settings")
        compose.onNode(hasText("Cancel") and hasAnyAncestor(isDialog() and hasAnyDescendant(hasText("Post settings"))))
            .performClick()
        node("Draft · Public").assertIsDisplayed()

        click("Draft · Public")
        val settings = isDialog() and hasAnyDescendant(hasText("Post settings"))
        val pickerDone = compose.onNode(hasText("Done") and hasAnyAncestor(isDialog() and hasAnyDescendant(hasText("Categories"))))
        node("Categories: None").performScrollTo().performClick()
        waitFor("News")
        click("News")
        pickerDone.performClick()
        node("Tags: None").performScrollTo().performClick()
        waitFor("Writing")
        field("Search tags").performTextReplacement("Parity tag")
        click("Add tag")
        waitFor("Parity tag")
        compose.onNode(hasText("Done") and hasAnyAncestor(isDialog() and hasAnyDescendant(hasText("Tags")))).performClick()
        node("Author: Default").performScrollTo().performClick()
        waitFor("Demo Editor")
        click("Demo Editor")
        node("Categories: News").performScrollTo().assertIsDisplayed()
        node("Tags: Parity tag").performScrollTo().assertIsDisplayed()
        node("Author: Demo Editor").performScrollTo().assertIsDisplayed()
        capturePostOrganization("android-post-organization")
        compose.onNode(hasText("Done") and hasAnyAncestor(settings)).performClick()

        click("Publish…", scroll = true)
        node("Categories").assertIsDisplayed()
        node("News").assertIsDisplayed()
        node("Tags").assertIsDisplayed()
        node("Parity tag").assertIsDisplayed()
        capturePostOrganization("android-publish-summary")
        click("Publish")
        waitFor("Post published")
        capturePostOrganization("android-publish-notice")
        click("View")
        waitFor("Post published!")
        node("Share post").assertIsDisplayed()
        node("View post").assertIsDisplayed()
        capturePostOrganization("android-post-published")
        click("View post")
        waitFor("Back to posts")
        click("Edit post")
        click("Published · Public")
        node("Author: Demo Editor").performScrollTo().assertIsDisplayed()
    }

    private fun capturePostOrganization(name: String) {
        if (InstrumentationRegistry.getArguments().getString("capturePostOrganizationScreenshots") != "true") return
        val directory = checkNotNull(instrumentation.targetContext.getExternalFilesDir(null))
        check(device.takeScreenshot(File(directory, "$name.png")))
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
        compose.onNode(hasText("Cancel") and hasAnyAncestor(isDialog())).performClick()
        node("Publish this post?").assertDoesNotExist()
        click("Save draft", scroll = true)
        waitFor("Back to posts")
        node("Draft").assertIsDisplayed()
        click("Edit post")
        click("Publish…", scroll = true)
        waitFor("Publish this post?")
        click("Publish")
        waitFor("Post published")
        click("View")
        waitFor("Post published!")
        click("Done")
        waitFor("Published")
        node("Publish confirmation test").assertIsDisplayed()
    }

    @Test
    fun restoringDemoWithNoRetainedViewModelKeepsTheUnsavedEditor() {
        openDemo()
        click("New post")
        val title = field("Title")
        val content = field("Content")
        title.performTextReplacement("Unsaved demo title")
        enterCodeEditor()
        content.performScrollTo().performTextReplacement("Unsaved demo text")
        title.assertTextContains("Unsaved demo title")
        content.assertTextContains("Unsaved demo text")

        val scenario = compose.activityRule.scenario
        val store = SelfHostedSessionStore(instrumentation.targetContext)
        store.save(SelfHostedCredentials("https://127.0.0.1:1/wp-json/", "test-user", "test-password"))
        try {
            scenario.onActivity { it.viewModelStore.clear() }
            scenario.recreate()

            compose.waitUntil("the demo editor is restored", 10_000) {
                compose.onAllNodes(hasSetTextAction() and hasText("Title")).fetchSemanticsNodes().size == 1
            }
            compose.onNode(hasSetTextAction() and hasText("Unsaved demo title")).assertExists()
            compose.onNode(hasSetTextAction() and hasText("Unsaved demo text")).assertExists()
            click("Save draft", scroll = true)
            waitFor("Back to posts")
            node("Unsaved demo title").assertIsDisplayed()
        } finally {
            store.clear()
        }
    }

    @Test
    @SdkSuppress(minSdkVersion = 29)
    fun committedFirstSaveRestoresTheSavedPostInsteadOfANewEditor() {
        openDemo()
        click("New post")
        val title = "First save interrupted by process death"
        val body = "Saved content"
        field("Title").performTextReplacement(title)
        enterCodeEditor()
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
        enterCodeEditor()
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
    fun searchHighlightsMatchingTermsInTitleAndExcerpt() {
        check(instrumentation.targetContext.getSharedPreferences("demo", 0).edit().putString(
            "posts",
            """[{"id":1,"title":"Café &amp; bakery","body":"","status":"publish","excerpt":"<p>Visit the cafe bakery.</p>"}]""",
        ).commit())
        openDemo()
        click("Search")
        compose.onNode(hasSetTextAction()).performTextReplacement("CAFE BAKERY")
        waitFor("Café & bakery")
        hideKeyboard()
        capturePostRegressionScreenshot("post-search-highlights")

        fun highlightedWords(text: String): List<String> {
            val layouts = mutableListOf<TextLayoutResult>()
            compose.onNodeWithText(text, useUnmergedTree = true)
                .assertIsDisplayed()
                .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
            val rendered = layouts.single().layoutInput.text
            return rendered.spanStyles.filter { it.item.background != androidx.compose.ui.graphics.Color.Unspecified }
                .map { rendered.substring(it.start, it.end) }
        }
        assertEquals(listOf("Café", "bakery"), highlightedWords("Café & bakery"))
        assertEquals(listOf("cafe bakery"), highlightedWords("Visit the cafe bakery."))
    }

    @Test
    fun shortPostSearchQueryIsFullyVisibleAtMaximumFontSize() = withNarrowLargeFontDisplay {
        openDemo()
        node("Search").performScrollTo().performClick()
        val query = "search"
        val field = compose.onNode(hasSetTextAction())
        field.performTextReplacement(query)
        hideKeyboard()
        capturePostRegressionScreenshot("post-search-large-text")

        val layouts = mutableListOf<TextLayoutResult>()
        field.assertIsDisplayed().performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        val clear = compose.onNode(hasClickAction() and (hasText("Clear") or hasContentDescription("Clear post search")))
        val spaceForQuery = clear.getBoundsInRoot().left - field.getBoundsInRoot().left - 16.dp
        val queryWidth = with(compose.density) { layouts.single().getCursorRect(query.length).right.toDp() }
        assertTrue("'$query' needs $queryWidth but the field only has $spaceForQuery before Clear", queryWidth <= spaceForQuery)
        clear.performClick()
        field.assert(SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString("")))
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
    fun restoringDemoWithNoRetainedViewModelKeepsPostSearch() {
        openDemo()
        click("Search")
        compose.onNode(hasSetTextAction()).performTextReplacement("hello")
        waitUntilGone("Your first draft")
        waitFor("Hello, WordPress!")
        hideKeyboard()

        val scenario = compose.activityRule.scenario
        scenario.onActivity { it.viewModelStore.clear() }
        scenario.recreate()

        waitFor("Cancel")
        compose.onNode(hasSetTextAction() and hasText("hello")).assertExists()
        hideKeyboard()
        waitFor("Hello, WordPress!")
        waitUntilGone("Your first draft")
        node("Hello, WordPress!").assertIsDisplayed()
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
        field("Content").performTextReplacement("Nothing to see")
        click("Update", scroll = true)
        waitFor("Post updated.")
        click("Cancel", scroll = true)
        waitFor("Back to posts")
        click("Back to posts")
        waitFor("No posts match “hELLo”.")
        node("Orbit Preview").assertDoesNotExist()
        click("Cancel")
        node("Orbit Preview").assertIsDisplayed()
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

    @Test
    fun untouchedBlockPostCancelDoesNotPromptAndImageAndFeaturedMediaPickersWork() {
        openDemo()
        click("New post")
        field("Title").performScrollTo().performTextReplacement("Block Media Post")
        enterCodeEditor()
        val originalBlocks =
            "<!-- wp:paragraph -->\n<p>First block</p>\n<!-- /wp:paragraph -->\n" +
                "<!-- wp:paragraph -->\n<p>Second block</p>\n<!-- /wp:paragraph -->"
        field("Content").performScrollTo().performTextReplacement(originalBlocks)
        click("Save draft", scroll = true)
        waitFor("Back to posts")

        // Enter editor untouched and press Cancel: must close without discard dialog
        click("Edit post")
        waitFor("+ Add block")
        click("Cancel")
        waitFor("Back to posts")

        // Reopen, insert an Image block, and pick from Site Media
        click("Edit post")
        click("+ Add block", scroll = true)
        waitFor("Image")
        compose.onNode(hasText("Image") and hasAnyAncestor(isDialog())).performScrollTo().performClick()
        waitFor("Site Media")
        click("Site Media", scroll = true)
        waitFor("Site photos")
        compose.onNode(hasText("Site photos") and hasAnyAncestor(isDialog())).performScrollTo().performClick()
        waitFor("https://demo.wordpress.org/wp-content/uploads/site-photos.jpg")

        // Open Post Settings, set Featured Image from Site Media, apply, then open Pre-publish sheet
        click("More", scroll = true)
        waitFor("Post Settings")
        click("Post Settings")
        waitFor("Featured image")
        compose.onNode(hasText("Set from Site Media") and hasAnyAncestor(isDialog())).performScrollTo().performClick()
        waitFor("Site photos")
        compose.onNode(hasText("Site photos") and hasAnyAncestor(isDialog())).performScrollTo().performClick()
        compose.waitUntil(10_000) {
            compose.onAllNodes(hasText("Remove") and hasAnyAncestor(isDialog())).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNode(hasText("Done") and hasAnyAncestor(isDialog())).performClick()
        compose.waitUntil(5_000) { compose.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() }

        click("Publish…", scroll = true)
        waitFor("Publish this post?")
        waitFor("Featured image")
        compose.onNode(hasText("Remove") and hasAnyAncestor(isDialog())).performScrollTo().performClick()
        waitFor("No featured image set.")
        compose.onNode(hasText("Cancel") and hasAnyAncestor(isDialog())).performClick()
    }

    @Test
    fun siteMediaPickerStillFillsTheImageBlockAfterRecreation() {
        openDemo()
        click("New post")
        click("+ Add block", scroll = true)
        compose.onNode(hasText("Image") and hasAnyAncestor(isDialog())).performScrollTo().performClick()
        waitFor("Site Media")
        click("Site Media", scroll = true)
        waitFor("Site photos")

        compose.activityRule.scenario.recreate()

        waitFor("Choose image from Site Media")
        waitFor("Site photos")
        compose.onNode(hasText("Site photos") and hasAnyAncestor(isDialog())).performScrollTo().performClick()
        waitFor("https://demo.wordpress.org/wp-content/uploads/site-photos.jpg")
    }

    @Test
    fun siteMediaPickerKeepsTheImageTargetAfterClassicParagraphsMerge() {
        openDemo()
        click("New post")
        enterCodeEditor()
        field("Content").performScrollTo().performTextReplacement("<p>Classic paragraph</p>")
        click("More", scroll = true)
        click("Visual Editor")
        click("Copy", scroll = true)
        click("+ Add block", scroll = true)
        compose.onNode(hasText("Image") and hasAnyAncestor(isDialog())).performScrollTo().performClick()
        waitFor("Site Media")
        click("Site Media", scroll = true)
        waitFor("Site photos")

        compose.activityRule.scenario.recreate()

        waitFor("Choose image from Site Media")
        waitFor("Site photos")
        compose.onNode(hasText("Site photos") and hasAnyAncestor(isDialog())).performScrollTo().performClick()
        field("Image URL").assertTextContains("https://demo.wordpress.org/wp-content/uploads/site-photos.jpg")
    }

    @Test
    fun siteMediaPickerKeepsTheImageTargetAfterLeadingWhitespaceIsDropped() {
        openDemo()
        click("New post")
        enterCodeEditor()
        field("Content").performScrollTo().performTextReplacement(
            "<!-- wp:freeform -->\nleading content\n<!-- /wp:freeform -->\n" +
                "<!-- wp:image -->\n<figure class=\"wp-block-image\"><img src=\"\" alt=\"\"/></figure>\n<!-- /wp:image -->",
        )
        click("More", scroll = true)
        click("Visual Editor")
        click("Edit raw HTML", scroll = true)
        compose.onNode(hasSetTextAction() and hasText("leading content", substring = true))
            .performScrollTo().performTextReplacement("\n\n<p>Classic paragraph</p>")
        waitFor("Site Media")
        click("Site Media", scroll = true)
        waitFor("Site photos")

        compose.activityRule.scenario.recreate()

        waitFor("Choose image from Site Media")
        waitFor("Site photos")
        compose.onNode(hasText("Site photos") and hasAnyAncestor(isDialog())).performScrollTo().performClick()
        field("Image URL").assertTextContains("https://demo.wordpress.org/wp-content/uploads/site-photos.jpg")
    }

    @Test
    fun featuredImagePickerStaysOpenInPostSettingsAfterRecreation() {
        openDemo()
        click("New post")
        click("More", scroll = true)
        click("Post Settings")
        compose.onNode(hasText("Set from Site Media") and hasAnyAncestor(isDialog())).performScrollTo().performClick()
        waitFor("Site photos")

        compose.activityRule.scenario.recreate()

        node("Set featured image").assertIsDisplayed()
        waitFor("Site photos")
        compose.onNode(hasText("Site photos") and hasAnyAncestor(isDialog())).performScrollTo().performClick()
        waitFor("Replace from Site Media")
        compose.onNode(hasText("Done") and hasAnyAncestor(isDialog())).performClick()
        waitUntilGone("Post settings")
    }

    @Test
    fun updatingPublishedPostKeepsEditorOpenAndDisablesUpdateUntilEdited() {
        openDemo()
        click("Hello, WordPress!")
        waitFor("Edit post")
        click("Edit post")
        waitFor("Update")
        node("Update").performScrollTo().assertIsNotEnabled()

        field("Title").performScrollTo().performTextReplacement("Hello, WordPress! v2")
        click("+ Add block", scroll = true)
        waitFor("Paragraph")
        compose.onNode(hasText("Paragraph") and hasAnyAncestor(isDialog())).performScrollTo().performClick()
        compose.waitUntil(5_000) { compose.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() }

        node("Update").performScrollTo().assertIsEnabled().performClick()
        waitFor("Post updated.")
        node("Edit post").performScrollTo().assertIsDisplayed()
        node("Update").performScrollTo().assertIsNotEnabled()
        node("Undo").performScrollTo().assertIsEnabled()

        click("Cancel", scroll = true)
        waitFor("Back to posts")
        node("Hello, WordPress! v2").assertIsDisplayed()
    }

    @Test
    fun failedImageBlockUploadShowsErrorInTheBlockAndRetrySucceeds() {
        val photo = File(compose.activity.cacheDir, "retry-photo.jpg").apply { delete() }
        val picked = Intent().setData(Uri.fromFile(photo))
        val picker = object : Instrumentation.ActivityMonitor() {
            override fun onStartActivity(intent: Intent) =
                if (intent.action == Intent.ACTION_OPEN_DOCUMENT) {
                    Instrumentation.ActivityResult(Activity.RESULT_OK, picked)
                } else null
        }
        instrumentation.addMonitor(picker)
        try {
            openDemo()
            click("New post")
            field("Title").performTextReplacement("Retry upload post")
            click("+ Add block", scroll = true)
            waitFor("Image")
            compose.onNode(hasText("Image") and hasAnyAncestor(isDialog())).performScrollTo().performClick()
            compose.waitUntil(5_000) { compose.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() }

            node("From device").performScrollTo().performClick()
            waitFor("Image upload failed")
            node("Couldn't reach the site. Check your connection and try again.").performScrollTo().assertIsDisplayed()
            compose.onAllNodesWithText("Image upload failed").assertCountEquals(1)
            compose.onNode(hasSetTextAction() and hasText("Image URL")).assert(
                SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString("")),
            )

            compose.activityRule.scenario.recreate()
            waitFor("Image upload failed")

            photo.writeBytes(byteArrayOf(1, 2, 3))
            node("Retry upload").performScrollTo().assertIsEnabled().performClick()
            compose.waitUntil(10_000) { compose.onAllNodesWithText("Image upload failed").fetchSemanticsNodes().isEmpty() }
            node("Retry upload").assertDoesNotExist()
            compose.onNode(hasSetTextAction() and hasText(Uri.fromFile(photo).toString())).performScrollTo().assertIsDisplayed()
        } finally {
            instrumentation.removeMonitor(picker)
            photo.delete()
        }
    }

    private fun openDemo() {
        node("Try demo").performScrollTo().assertIsDisplayed().performClick()
        waitFor("My Site")
        click("Posts")
        waitFor("Posts")
    }

    private fun editWithKeyboard(field: SemanticsNodeInteraction, text: String) {
        val ime = WindowInsetsCompat.Type.ime()
        val running = mutableSetOf<WindowInsetsAnimationCompat>()
        val callback = object : WindowInsetsAnimationCompat.Callback(DISPATCH_MODE_CONTINUE_ON_SUBTREE) {
            override fun onPrepare(animation: WindowInsetsAnimationCompat) {
                if (animation.typeMask and ime != 0) running.add(animation)
            }

            override fun onProgress(
                insets: WindowInsetsCompat,
                runningAnimations: MutableList<WindowInsetsAnimationCompat>,
            ): WindowInsetsCompat = insets

            override fun onEnd(animation: WindowInsetsAnimationCompat) {
                running.remove(animation)
            }
        }
        val scenario = compose.activityRule.scenario
        scenario.onActivity { ViewCompat.setWindowInsetsAnimationCallback(it.window.decorView, callback) }
        try {
            field.performScrollTo().assertIsDisplayed().performTouchInput { click() }
            field.performTextReplacement(text)
            waitForKeyboard(visible = true) { running.isEmpty() }
            requestKeyboardHide()
            waitForKeyboard(visible = false) { running.isEmpty() }
        } finally {
            scenario.onActivity { ViewCompat.setWindowInsetsAnimationCallback(it.window.decorView, null) }
        }
    }

    private fun hideKeyboard() {
        compose.waitForIdle()
        requestKeyboardHide()
        waitForKeyboard(visible = false)
    }

    private fun requestKeyboardHide() {
        compose.activityRule.scenario.onActivity {
            WindowCompat.getInsetsController(it.window, it.window.decorView).hide(WindowInsetsCompat.Type.ime())
        }
    }

    private fun waitForKeyboard(visible: Boolean, animationFinished: () -> Boolean = { true }) {
        val expected = if (visible) "shown" else "hidden"
        compose.waitUntil("the activity window has focus and the keyboard is $expected", 5_000) {
            var ready = false
            compose.activityRule.scenario.onActivity { activity ->
                val decor = activity.window.decorView
                ready = decor.hasWindowFocus() && animationFinished() &&
                    ViewCompat.getRootWindowInsets(decor)?.isVisible(WindowInsetsCompat.Type.ime()) == visible
            }
            ready
        }
    }

    private fun enterCodeEditor() {
        click("More", scroll = true)
        waitFor("Code Editor")
        click("Code Editor")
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
            capturePostRegressionScreenshot("posting-wait-timeout")
            val roots = compose.onAllNodes(isRoot())
            val dump = roots.fetchSemanticsNodes().indices.joinToString("\n") { roots[it].printToString(maxDepth = 7) }
            throw AssertionError("Timed out waiting for \"$text\".\n$dump", failure)
        }
    }
}

private fun AccessibilityNodeInfo.accessibilitySubtree(): Sequence<AccessibilityNodeInfo> = sequence {
    yield(this@accessibilitySubtree)
    for (index in 0 until childCount) {
        getChild(index)?.let { yieldAll(it.accessibilitySubtree()) }
    }
}

internal fun capturePostRegressionScreenshot(name: String) {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    if (InstrumentationRegistry.getArguments().getString("capturePostRegressionScreenshots") != "true") return
    val directory = checkNotNull(instrumentation.targetContext.getExternalFilesDir(null))
    check(UiDevice.getInstance(instrumentation).takeScreenshot(File(directory, "$name.png")))
}

internal fun captureSignInScreenshot(name: String) {
    if (InstrumentationRegistry.getArguments().getString("captureSignInScreenshots") != "true") return
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    val directory = checkNotNull(instrumentation.targetContext.getExternalFilesDir(null))
    check(UiDevice.getInstance(instrumentation).takeScreenshot(File(directory, "$name.png")))
}

internal fun capturePostSettingsScreenshot(name: String) {
    if (InstrumentationRegistry.getArguments().getString("capturePostSettingsScreenshots") != "true") return
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    val directory = checkNotNull(instrumentation.targetContext.getExternalFilesDir(null))
    check(UiDevice.getInstance(instrumentation).takeScreenshot(File(directory, "$name.png")))
}
