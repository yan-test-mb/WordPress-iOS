package org.wordpress.android.port

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NotificationsUiTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun typingAnotherReplyDismissesThePreviousConfirmation() {
        compose.onNodeWithText("Try demo").performScrollTo().performClick()
        waitFor("Notifications")
        compose.onNodeWithText("Notifications").performClick()
        val subject = "Reyansh Pawar commented on My Top 10 Pastry Recipes"
        waitFor(subject)
        compose.onNodeWithText(subject).performClick()

        val composer = compose.onNode(hasSetTextAction() and hasText("Write a reply"))
        composer.performScrollTo().performTextReplacement("First reply")
        compose.onNodeWithText("Reply").performScrollTo().performClick()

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
