package org.wordpress.android.port

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class StatsUiTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun restoringWithAFreshViewModelKeepsTheSelectedChartPoint() {
        compose.onNodeWithText("Try demo").performScrollTo().performClick()
        compose.onNodeWithText("Posts").performClick()
        val stats = hasText("Stats") and isEnabled()
        compose.waitUntil(5_000) { compose.onAllNodes(stats).fetchSemanticsNodes().size == 1 }
        compose.onNode(stats).performClick()
        compose.onNodeWithText("Month").performScrollTo().performClick()
        compose.onNodeWithText("Previous period").performScrollTo().performClick()

        val chartPoint = SemanticsMatcher.keyIsDefined(SemanticsActions.CustomActions)
        compose.waitUntil(5_000) { compose.onAllNodes(chartPoint).fetchSemanticsNodes().size == 1 }
        val point = compose.onNode(chartPoint)
        point.performScrollTo()
        val latest = point.fetchSemanticsNode().config[SemanticsProperties.Text]
        val previous = point.fetchSemanticsNode().config[SemanticsActions.CustomActions]
            .single { it.label == "Previous chart point" }
        compose.runOnIdle { assertTrue(previous.action()) }
        val selected = point.fetchSemanticsNode().config[SemanticsProperties.Text]
        assertNotEquals(latest, selected)

        val scenario = compose.activityRule.scenario
        scenario.onActivity { it.viewModelStore.clear() }
        scenario.recreate()

        compose.waitUntil(5_000) { compose.onAllNodes(chartPoint).fetchSemanticsNodes().size == 1 }
        assertEquals(selected, point.fetchSemanticsNode().config[SemanticsProperties.Text])
    }

    @Test
    fun trafficKeepsItsFiltersAndChartPointsCanBeSelectedWithAccessibilityActions() {
        compose.onNodeWithText("Try demo").performScrollTo().performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Posts").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Posts").performClick()
        compose.onNodeWithText("Stats").performClick()
        compose.onNodeWithText("Month").performScrollTo().performClick()
        compose.onNodeWithText("Previous period").performScrollTo().performClick()
        val likes = compose.onNode(hasText("Likes ", substring = true) and hasClickAction())
        likes.performScrollTo().performClick()
        compose.onNodeWithText("Insights").performScrollTo().performClick()
        compose.onNodeWithText("All-time stats").assertExists()
        compose.onNode(hasText("Traffic") and hasClickAction()).performClick()
        compose.onNodeWithText("Month").assertIsSelected()
        compose.onNodeWithText("Next period").assertIsEnabled()
        likes.assertIsSelected()

        val point = compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.CustomActions))
        point.performScrollTo()
        val latest = point.fetchSemanticsNode().config[SemanticsProperties.Text]
        fun selectPoint(label: String) {
            val action = point.fetchSemanticsNode().config[SemanticsActions.CustomActions].single { it.label == label }
            compose.runOnIdle { assertTrue(action.action()) }
        }
        selectPoint("Previous chart point")
        assertNotEquals(latest, point.fetchSemanticsNode().config[SemanticsProperties.Text])
        selectPoint("Next chart point")
        assertEquals(latest, point.fetchSemanticsNode().config[SemanticsProperties.Text])
    }
}
