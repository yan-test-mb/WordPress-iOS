package org.wordpress.android.port

import android.content.res.Configuration
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.click
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PostPreviewUiTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Before
    fun clearDemoPosts() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        check(context.getSharedPreferences("demo", 0).edit().clear().commit())
    }

    @Test
    fun previewRendersInlineFormattingQuotesListsAndImagesInsteadOfPlainText() {
        compose.onNodeWithText("Try demo").performScrollTo().performClick()
        compose.onNodeWithText("Posts").performScrollTo().performClick()
        waitFor("New post")
        compose.onNodeWithText("New post").performClick()
        field("Title").performTextReplacement("Formatting preview")
        field("Content").performTextReplacement(SAMPLE)
        compose.onNodeWithText("Save draft").performScrollTo().performClick()
        waitFor("Back to posts")

        assertRichContent()
    }

    @Test
    fun editorPreviewRendersRichContentAndSwitchesDeviceWidths() {
        compose.onNodeWithText("Try demo").performScrollTo().performClick()
        compose.onNodeWithText("Posts").performScrollTo().performClick()
        waitFor("New post")
        compose.onNodeWithText("New post").performClick()
        field("Title").performTextReplacement("Editor preview")
        field("Content").performTextReplacement(SAMPLE)
        openPreview()
        compose.waitUntil(10_000) { compose.onAllNodesWithContentDescription("Mobile preview").fetchSemanticsNodes().isNotEmpty() }

        val preview = hasTestTag("editorPreview")
        val heading = compose.onNode(hasText("Formatting check") and hasAnyAncestor(preview))
        compose.onNodeWithContentDescription("Mobile preview").assertIsDisplayed()
        assertRichContent(preview)
        heading.performScrollTo()
        for (device in listOf("Tablet", "Desktop", "Mobile")) {
            compose.onNodeWithText(device).performClick()
            compose.onNodeWithContentDescription("$device preview").assertIsDisplayed()
            heading.assertIsDisplayed()
        }
        compose.onNodeWithText("Desktop").performClick()
        val desktopHeight = heading.fetchSemanticsNode().boundsInRoot.height
        compose.onNodeWithText("Mobile").performClick()
        val mobileHeight = heading.fetchSemanticsNode().boundsInRoot.height
        assertTrue("desktop scales the page down", desktopHeight < mobileHeight)

        compose.onNodeWithText("Desktop").performClick()
        compose.activityRule.scenario.recreate()
        waitForDescription("Desktop preview")
        heading.assertIsDisplayed()

        compose.onNodeWithText("Dismiss").performClick()
        waitFor("More")
        assertTrue(compose.onAllNodesWithContentDescription("Desktop preview").fetchSemanticsNodes().isEmpty())

        openPreview()
        waitForDescription("Mobile preview")
        UiDevice.getInstance(InstrumentationRegistry.getInstrumentation()).pressBack()
        compose.waitUntil(5_000) {
            compose.onAllNodesWithContentDescription("Mobile preview").fetchSemanticsNodes().isEmpty()
        }
        compose.waitForIdle()
        assertTrue(compose.onAllNodesWithText("Discard unsaved changes?").fetchSemanticsNodes().isEmpty())
        compose.onNode(hasSetTextAction() and hasText("Editor preview")).assertIsDisplayed()
    }

    @Test
    fun desktopPreviewKeepsBodyTextReadableAtMaximumFontSize() {
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        val previousFontScale = device.executeShellCommand("settings get system font_scale").trim()
        try {
            device.executeShellCommand("settings put system font_scale 2.0")
            compose.waitUntil(10_000) { compose.activity.resources.configuration.fontScale == 2f }
            compose.onNodeWithText("Try demo").performScrollTo().performClick()
            compose.onNodeWithText("Posts").performScrollTo().performClick()
            waitFor("New post")
            compose.onNodeWithText("New post").performClick()
            field("Title").performTextReplacement("Post preview")
            val description = "A description of the unavailable image. ".repeat(8).trim()
            field("Content").performTextReplacement(
                """<p>Readable preview text.</p><img src="data:image/png;base64,AA==" alt="$description"/>""",
            )
            openPreview()
            waitForDescription("Mobile preview")

            val paragraph = compose.onNodeWithText("Readable preview text.")
            fun displayedLineHeight(): Float {
                paragraph.assertIsDisplayed()
                val layouts = mutableListOf<TextLayoutResult>()
                paragraph.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
                return paragraph.fetchSemanticsNode().boundsInRoot.height / layouts.single().lineCount
            }

            val mobileLineHeight = displayedLineHeight()
            compose.onNodeWithText("Desktop").performClick()
            waitForDescription("Desktop preview")
            capturePostRegressionScreenshot("desktop-preview-large-text")
            val desktopLineHeight = displayedLineHeight()
            assertTrue("Desktop line height $desktopLineHeight vs mobile $mobileLineHeight", desktopLineHeight >= mobileLineHeight * .85f)

            val placeholder = compose.onNodeWithContentDescription(description)
            val loadingHeight = with(compose.density) { 160.dp.roundToPx() }
            compose.waitUntil("Broken image expands beyond its loading height", 10_000) {
                placeholder.fetchSemanticsNode().size.height > loadingHeight
            }
        } finally {
            device.executeShellCommand(
                if (previousFontScale == "null") "settings delete system font_scale"
                else "settings put system font_scale $previousFontScale",
            )
        }
    }

    @Test
    fun deviceLabelsStayOnOneLineOnANarrowScreenWithLargeText() {
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        val previousConfig = Configuration(compose.activity.resources.configuration)
        val previousSize = device.executeShellCommand("wm size").lineSequence()
            .firstOrNull { it.startsWith("Override size: ") }
            ?.substringAfter(": ") ?: "reset"
        val previousFontScale = device.executeShellCommand("settings get system font_scale").trim()
        try {
            device.executeShellCommand("wm size 320dpx569dp")
            device.executeShellCommand("settings put system font_scale 2.0")
            compose.waitUntil(10_000) {
                val config = compose.activity.resources.configuration
                config.screenWidthDp <= 320 && config.fontScale == 2f
            }
            compose.onNodeWithText("Try demo").performScrollTo().performClick()
            compose.onNodeWithText("Posts").performScrollTo().performClick()
            waitFor("New post")
            compose.onNodeWithText("New post").performClick()
            openPreview()
            for (label in listOf("Mobile", "Tablet", "Desktop")) {
                val option = compose.onNodeWithText(label).assertIsDisplayed()
                val layouts = mutableListOf<TextLayoutResult>()
                compose.onNodeWithText(label, useUnmergedTree = true)
                    .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
                val layout = layouts.single()
                assertEquals("$label should not wrap", 1, layout.lineCount)
                assertTrue("$label should not clip vertically", !layout.didOverflowHeight)
                assertTrue("$label should not be ellipsized", !layout.isLineEllipsized(0))
                assertEquals("The entire $label label should render", label.length, layout.getLineEnd(0, visibleEnd = true))
                option.performClick().assertIsSelected()
                compose.onNodeWithContentDescription("$label preview").assertIsDisplayed()
            }
        } finally {
            device.executeShellCommand("wm size $previousSize")
            device.executeShellCommand(
                if (previousFontScale == "null") "settings delete system font_scale"
                else "settings put system font_scale $previousFontScale",
            )
            compose.waitUntil(10_000) {
                val config = compose.activity.resources.configuration
                config.screenWidthDp == previousConfig.screenWidthDp &&
                    config.screenHeightDp == previousConfig.screenHeightDp &&
                    config.fontScale == previousConfig.fontScale
            }
        }
    }

    private fun openPreview() {
        hideKeyboard()
        compose.onNodeWithText("More").performScrollTo().assertIsDisplayed().performTouchInput { click() }
        waitFor("Preview")
        compose.onNodeWithText("Preview").performClick()
    }

    @Test
    fun previewContentStaysVisibleInAShortNarrowWindowWithLargeText() {
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        val previousConfig = Configuration(compose.activity.resources.configuration)
        val previousSize = device.executeShellCommand("wm size").lineSequence()
            .firstOrNull { it.startsWith("Override size: ") }
            ?.substringAfter(": ") ?: "reset"
        val previousFontScale = device.executeShellCommand("settings get system font_scale").trim()
        try {
            compose.onNodeWithText("Try demo").performScrollTo().performClick()
            compose.onNodeWithText("Posts").performScrollTo().performClick()
            waitFor("New post")
            compose.onNodeWithText("New post").performClick()
            field("Title").performTextReplacement("Long post title for the short preview")
            field("Content").performTextReplacement("<p>First paragraph</p><p>Second paragraph</p>")
            openPreview()
            waitForDescription("Mobile preview")

            device.executeShellCommand("wm size 320dpx300dp")
            device.executeShellCommand("settings put system font_scale 2.0")
            compose.waitUntil(10_000) {
                val config = compose.activity.resources.configuration
                config.screenWidthDp <= 320 && config.screenHeightDp <= 300 && config.fontScale == 2f
            }
            waitForDescription("Mobile preview")
            val viewport = compose.onNodeWithContentDescription("Mobile preview")
            val bounds = viewport.getBoundsInRoot()
            val height = (bounds.bottom - bounds.top).value
            assertTrue("Preview should have room to read a paragraph; height was ${height}dp", height >= 80f)
            compose.onNodeWithText("First paragraph").assertIsDisplayed()
            compose.onNodeWithText("Mobile").performClick()
            compose.onNodeWithText("Tablet").assertIsDisplayed().performClick()
            compose.onNodeWithContentDescription("Tablet preview").assertIsDisplayed()
            compose.onNodeWithText("First paragraph").assertIsDisplayed()
            compose.onNodeWithText("Dismiss").assertIsDisplayed()
        } finally {
            device.executeShellCommand("wm size $previousSize")
            device.executeShellCommand(
                if (previousFontScale == "null") "settings delete system font_scale"
                else "settings put system font_scale $previousFontScale",
            )
            compose.waitUntil(10_000) {
                val config = compose.activity.resources.configuration
                config.screenWidthDp == previousConfig.screenWidthDp &&
                    config.screenHeightDp == previousConfig.screenHeightDp &&
                    config.fontScale == previousConfig.fontScale
            }
        }
    }

    private fun waitForDescription(description: String) {
        compose.waitUntil(10_000) {
            compose.onAllNodesWithContentDescription(description).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun hideKeyboard() {
        compose.waitForIdle()
        val ime = WindowInsetsCompat.Type.ime()
        compose.activityRule.scenario.onActivity { activity ->
            WindowCompat.getInsetsController(activity.window, activity.window.decorView).hide(ime)
        }
        compose.waitUntil(5_000) {
            compose.runOnUiThread {
                val decor = compose.activity.window.decorView
                decor.hasWindowFocus() && ViewCompat.getRootWindowInsets(decor)?.isVisible(ime) == false
            }
        }
    }

    @Test
    fun editorPreviewShowsImagesInsideQuotes() {
        compose.onNodeWithText("Try demo").performScrollTo().performClick()
        compose.onNodeWithText("Posts").performScrollTo().performClick()
        waitFor("New post")
        compose.onNodeWithText("New post").performClick()
        field("Title").performTextReplacement("Quoted image")
        field("Content").performTextReplacement(
            """<!-- wp:quote --><blockquote class="wp-block-quote"><p>Look:</p><img src="https://s.w.org/style/images/about/WordPress-logotype-wmark.png" alt="Quoted image"/></blockquote><!-- /wp:quote -->""",
        )
        openPreview()
        compose.waitUntil(10_000) { compose.onAllNodesWithContentDescription("Mobile preview").fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(hasText("Look:") and hasAnyAncestor(hasTestTag("editorPreview"))).assertIsDisplayed()
        compose.onNodeWithContentDescription("Quoted image").assertIsDisplayed()
    }

    private fun assertRichContent(scope: SemanticsMatcher? = null) {
        fun node(matcher: SemanticsMatcher) = compose.onNode(scope?.let { matcher and hasAnyAncestor(it) } ?: matcher)
        fun nodes(matcher: SemanticsMatcher) =
            compose.onAllNodes(scope?.let { matcher and hasAnyAncestor(it) } ?: matcher).fetchSemanticsNodes()
        node(hasText("Formatting check")).performScrollTo().assertIsDisplayed()
        val paragraph = node(hasText("This has bold, italic, inline code and a link.")).performScrollTo().assertIsDisplayed()
        val text = paragraph.annotatedText()
        fun styleOf(word: String) = text.spanStyles.first { it.start == text.text.indexOf(word) }.item
        assertEquals(FontWeight.Bold, styleOf("bold").fontWeight)
        assertEquals(FontStyle.Italic, styleOf("italic").fontStyle)
        assertEquals(FontFamily.Monospace, styleOf("inline code").fontFamily)
        assertEquals("link", text.getLinkAnnotations(0, text.length).single().let { text.text.substring(it.start, it.end) })

        for (label in listOf("A quoted line.", "Someone", "First item", "Second item")) {
            node(hasText(label)).performScrollTo().assertIsDisplayed()
        }
        node(hasContentDescription("Sample image")).performScrollTo().assertIsDisplayed()
        node(hasText("Image caption")).performScrollTo().assertIsDisplayed()
        assertTrue(nodes(hasText("\uFFFC", substring = true)).isEmpty())
        assertTrue(nodes(hasText("<", substring = true)).isEmpty())
    }

    private fun field(label: String) = compose.onNode(hasSetTextAction() and hasText(label))

    private fun SemanticsNodeInteraction.annotatedText(): AnnotatedString =
        fetchSemanticsNode().config.getOrNull(SemanticsProperties.Text).orEmpty().single()

    private fun waitFor(text: String) {
        compose.waitUntil(10_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    }

    private companion object {
        val SAMPLE = """
            <!-- wp:heading --><h2 class="wp-block-heading">Formatting check</h2><!-- /wp:heading -->
            <!-- wp:paragraph --><p>This has <strong>bold</strong>, <em>italic</em>, <code>inline code</code> and a <a href="https://wordpress.org">link</a>.</p><!-- /wp:paragraph -->
            <!-- wp:quote --><blockquote class="wp-block-quote"><p>A quoted line.</p><cite>Someone</cite></blockquote><!-- /wp:quote -->
            <!-- wp:list --><ul><li>First item</li><li>Second item</li></ul><!-- /wp:list -->
            <!-- wp:image --><figure class="wp-block-image"><img src="https://s.w.org/style/images/about/WordPress-logotype-wmark.png" alt="Sample image"/><figcaption>Image caption</figcaption></figure><!-- /wp:image -->
            """.trimIndent()
    }
}
