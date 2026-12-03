package org.wordpress.android.port

import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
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
        val subject = "Reyansh Pawar commented on My Top 10 Pastry Recipes"
        openDemoNotification(subject)

        compose.onNodeWithText("Back").performClick()
        compose.onNodeWithText("Back to posts").assertIsDisplayed()
        compose.onNodeWithText(subject).assertIsDisplayed()
        compose.onNodeWithText("Back").performClick()
        compose.onNodeWithText("Posts").assertIsDisplayed()
        compose.onNodeWithText("Back to posts").assertDoesNotExist()
    }

    @Test
    fun typingAnotherReplyDismissesThePreviousConfirmation() {
        val subject = "Reyansh Pawar commented on My Top 10 Pastry Recipes"
        openDemoNotification(subject)

        val replyField = hasSetTextAction() and hasText("Write a reply")
        val composer = compose.onNode(replyField)
        composer.performScrollTo().assertIsEnabled().performTextReplacement("First reply")
        composer.assertTextContains("First reply")
        compose.onNodeWithText("Reply").performScrollTo().assertIsEnabled().performClick()

        compose.waitUntil("reply was sent and the composer reset", 5_000) {
            compose.onAllNodes(hasText("Reply sent.")).fetchSemanticsNodes().size == 1 &&
                compose.onAllNodes(replyField and isEnabled() and !hasText("First reply")).fetchSemanticsNodes().size == 1
        }
        compose.onNodeWithText("Reply sent.").performScrollTo().assertIsDisplayed()
        composer.performScrollTo().performTextReplacement("Second reply")

        compose.onNodeWithText("Reply sent.").assertDoesNotExist()
        compose.onNode(hasSetTextAction() and hasText("Second reply")).assertExists()
    }

    private fun openDemoNotification(subject: String) {
        compose.onNodeWithText("Try demo").performScrollTo().performClick()
        compose.waitUntil("demo dashboard is ready", 5_000) {
            compose.onAllNodes(hasText("Posts") and isEnabled()).fetchSemanticsNodes().size == 1
        }
        compose.onNodeWithText("Posts").performClick()
        compose.waitUntil("demo posts are ready", 5_000) {
            compose.onAllNodes(hasText("Notifications") and isEnabled()).fetchSemanticsNodes().size == 1
        }
        compose.onNodeWithText("Notifications").performScrollTo().assertIsDisplayed().performClick()
        compose.waitUntil("notification inbox has loaded", 5_000) {
            compose.onAllNodes(hasText("Refresh") and isEnabled()).fetchSemanticsNodes().size == 1 &&
                compose.onAllNodes(hasScrollToNodeAction()).fetchSemanticsNodes().size == 1
        }
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText(subject))
        compose.onNodeWithText(subject).assertIsDisplayed().performClick()
    }
}
