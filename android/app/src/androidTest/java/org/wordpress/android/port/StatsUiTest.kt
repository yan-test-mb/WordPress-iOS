package org.wordpress.android.port

import android.app.LocaleManager
import android.os.LocaleList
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
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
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
    @SdkSuppress(minSdkVersion = 33)
    fun arabicDatesStayTogetherInTheEnglishStatsRange() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val locales = checkNotNull(context.getSystemService(LocaleManager::class.java))
        val previous = locales.applicationLocales
        val arabic = LocaleList.forLanguageTags("ar")
        try {
            compose.onNodeWithText("Try demo").performScrollTo().performClick()
            compose.waitUntil(10_000) { compose.onAllNodes(hasText("Posts") and isEnabled()).fetchSemanticsNodes().size == 1 }
            compose.onNodeWithText("Posts").performClick()
            locales.applicationLocales = arabic
            compose.waitUntil(10_000) {
                var isArabic = false
                compose.activityRule.scenario.onActivity {
                    isArabic = it.resources.configuration.locales[0].language == "ar"
                }
                isArabic && compose.onAllNodes(hasText("Stats") and isEnabled()).fetchSemanticsNodes().size == 1
            }
            compose.onNodeWithText("Stats").performClick()
            val range = SemanticsMatcher("date range") { node ->
                node.config.contains(SemanticsProperties.Text) &&
                    node.config[SemanticsProperties.Text].any { it.text.count { char -> char == '/' } == 4 && " to " in it.text }
            }
            val layouts = mutableListOf<TextLayoutResult>()
            compose.onNode(range).performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
            val layout = layouts.single()
            val label = layout.layoutInput.text.text
            val separator = label.indexOf(" to ")
            val to = layout.getBoundingBox(separator + 1)
            val firstDate = label.indices.filter { it < separator && label[it].isDigit() }
            val lastDate = label.indices.filter { it > separator && label[it].isDigit() }
            assertTrue("Both dates should use Arabic-Indic digits: $label",
                (firstDate + lastDate).size >= 12 && (firstDate + lastDate).all { label[it] in '٠'..'٩' })
            assertTrue("Start date should stay together before 'to'", firstDate.all { layout.getBoundingBox(it).right <= to.left })
            assertTrue("End date should stay together after 'to'", lastDate.all { layout.getBoundingBox(it).left >= to.right })
        } finally {
            locales.applicationLocales = previous
        }
    }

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
