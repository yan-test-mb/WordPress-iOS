package org.wordpress.android.port

import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NotificationsUiTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun emptyWordPressComSitePickerCanOpenNotifications() {
        var opened = false
        compose.activityRule.scenario.onActivity { activity ->
            val posting = ViewModelProvider(activity)[PostingViewModel::class.java]
            activity.setContentView(ComposeView(activity).apply {
                setContent {
                    SitesScreen(
                        PostingState(screen = Screen.Sites, signedInToWordPressCom = true),
                        posting,
                    ) { opened = true }
                }
            })
        }

        compose.onNodeWithText("No sites were found for this account.").assertIsDisplayed()
        compose.onNodeWithText("Notifications").assertIsDisplayed().performClick()
        compose.runOnIdle { assertTrue(opened) }
    }

    @Test
    fun appHeaderBackReturnsFromDetailToInboxThenPosts() {
        compose.onNodeWithText("Try demo").performScrollTo().performClick()
        waitFor("Posts")
        compose.onNodeWithText("Posts").performClick()
        waitFor("Notifications")
        compose.onNodeWithText("Notifications").performClick()
        val subject = "Reyansh Pawar commented on My Top 10 Pastry Recipes"
        waitFor(subject)
        compose.onNodeWithText(subject).performClick()

        compose.onNodeWithText("Back").performClick()
        compose.onNodeWithText("Back to posts").assertIsDisplayed()
        compose.onNodeWithText(subject).assertIsDisplayed()
        compose.onNodeWithText("Back").performClick()
        compose.onNodeWithText("Posts").assertIsDisplayed()
        compose.onNodeWithText("Back to posts").assertDoesNotExist()
    }

    @Test
    fun typingAnotherReplyDismissesThePreviousConfirmation() {
        compose.onNodeWithText("Try demo").performScrollTo().performClick()
        waitFor("Posts")
        compose.onNodeWithText("Posts").performClick()
        waitFor("Notifications")
        compose.onNodeWithText("Notifications").performClick()
        val subject = "Reyansh Pawar commented on My Top 10 Pastry Recipes"
        waitFor(subject)
        compose.onNodeWithText(subject).performClick()

        val composer = compose.onNode(hasSetTextAction() and hasText("Write a reply"))
        composer.performScrollTo().performTextReplacement("First reply")
        waitFor("First reply")
        compose.onNodeWithText("Reply").performScrollTo().assertIsEnabled().performClick()

        waitFor("Reply sent.")
        compose.onNodeWithText("Reply sent.").performScrollTo().assertIsDisplayed()
        composer.performScrollTo().performTextReplacement("Second reply")

        compose.onNodeWithText("Reply sent.").assertDoesNotExist()
        compose.onNode(hasSetTextAction() and hasText("Second reply")).assertExists()
    }

    private fun waitFor(text: String) {
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
        }
    }
}
