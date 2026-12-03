package org.wordpress.android.port

import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SitesUiTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun closingSitePickerReturnsToThePostsItWasOpenedFrom() {
        compose.onNodeWithText("Try demo").performScrollTo().performClick()
        compose.onNodeWithText("Posts").performClick()
        compose.activityRule.scenario.onActivity { activity ->
            ViewModelProvider(activity)[PostingViewModel::class.java].showSites()
        }
        compose.onNodeWithText("My Sites").assertIsDisplayed()
        compose.onNodeWithText("Back").performClick()
        compose.onNodeWithText("New post").assertIsDisplayed()
    }

    @Test
    fun oneSitePickerShowsAndSearchesBothConnectionTypes() {
        compose.activityRule.scenario.onActivity { activity ->
            val posting = ViewModelProvider(activity)[PostingViewModel::class.java]
            val local = SiteSummary("https://local.example.org/", "Alpha", "https://local.example.org/")
            val hosted = SiteSummary.wordpressCom(123, "Beta", "https://hosted.example.org/", canEditPosts = false)
            activity.setContentView(ComposeView(activity).apply {
                setContent {
                    SitesScreen(
                        PostingState(screen = Screen.Sites, sites = listOf(local, hosted), signedInToWordPressCom = true),
                        posting,
                    ) {}
                }
            })
        }

        compose.onNodeWithText("Alpha").assertIsDisplayed()
        compose.onNodeWithText("Beta").assertIsDisplayed()
        val search = compose.onNode(hasSetTextAction() and hasText("Search sites"))
        search.performTextReplacement("alpha")
        compose.onNodeWithText("Alpha").assertIsDisplayed()
        compose.onNodeWithText("Beta").assertDoesNotExist()
        search.performTextReplacement("hosted.example.org")
        compose.onNodeWithText("Beta").assertIsDisplayed()
        compose.onNodeWithText("Alpha").assertDoesNotExist()
    }
}
