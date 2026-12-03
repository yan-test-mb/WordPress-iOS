package org.wordpress.android.port

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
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
import androidx.compose.ui.test.swipeLeft
import androidx.lifecycle.lifecycleScope
import org.junit.Rule
import org.junit.Test

class MediaDetailsUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun opensAndSwipesViewerThenSavesDescription() {
        val library = MediaLibraryViewModel(compose.activity.lifecycleScope)
        compose.runOnUiThread { library.open(DemoMedia()) }
        compose.setContent { MediaLibraryScreen(library, onBack = { library.back() }) }
        compose.waitUntil(5_000) { !library.state.busy && library.state.items.isNotEmpty() }
        compose.onNodeWithText("Site photos").performClick()
        compose.onNodeWithText("1 of 2").assertIsDisplayed()
        compose.onNodeWithText("Delete").assertDoesNotExist()
        compose.onRoot().performTouchInput { swipeLeft() }
        compose.waitUntil(5_000) { compose.onAllNodesWithText("2 of 2").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Welcome video").assertIsDisplayed()
        compose.onNodeWithText("Close viewer").performClick()
        compose.onNodeWithText("Media library").assertIsDisplayed()
        compose.onNodeWithText("Site photos").performClick()
        compose.onNodeWithText("Details").performClick()
        compose.onNodeWithText("Delete").assertIsDisplayed()
        compose.onNodeWithText("Share").assertIsDisplayed()

        val description = compose.onNode(hasSetTextAction() and hasText("Description"))
        description.performScrollTo().performTextReplacement("Full media description")
        compose.onNodeWithText("File Name: site-photos.jpg").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Save").performScrollTo().performClick()
        compose.waitUntil(5_000) {
            !library.state.busy && library.state.selected?.metadata?.description == "Full media description"
        }
        compose.onNodeWithText("Back to library").performClick()
        compose.onNodeWithText("Site photos").performClick()
        compose.onNodeWithText("Details").performClick()
        description.performScrollTo().assertTextContains("Full media description")
    }
}
