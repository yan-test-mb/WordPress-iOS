package org.wordpress.android.port

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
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
        field("Content").performTextReplacement(
            """
            <!-- wp:heading --><h2 class="wp-block-heading">Formatting check</h2><!-- /wp:heading -->
            <!-- wp:paragraph --><p>This has <strong>bold</strong>, <em>italic</em>, <code>inline code</code> and a <a href="https://wordpress.org">link</a>.</p><!-- /wp:paragraph -->
            <!-- wp:quote --><blockquote class="wp-block-quote"><p>A quoted line.</p><cite>Someone</cite></blockquote><!-- /wp:quote -->
            <!-- wp:list --><ul><li>First item</li><li>Second item</li></ul><!-- /wp:list -->
            <!-- wp:image --><figure class="wp-block-image"><img src="https://s.w.org/style/images/about/WordPress-logotype-wmark.png" alt="Sample image"/><figcaption>Image caption</figcaption></figure><!-- /wp:image -->
            """.trimIndent(),
        )
        compose.onNodeWithText("Save draft").performScrollTo().performClick()
        waitFor("Back to posts")

        compose.onNodeWithText("Formatting check").performScrollTo().assertIsDisplayed()
        val paragraph = compose.onNodeWithText("This has bold, italic, inline code and a link.").performScrollTo().assertIsDisplayed()
        val text = paragraph.annotatedText()
        fun styleOf(word: String) = text.spanStyles.first { it.start == text.text.indexOf(word) }.item
        assertEquals(FontWeight.Bold, styleOf("bold").fontWeight)
        assertEquals(FontStyle.Italic, styleOf("italic").fontStyle)
        assertEquals(FontFamily.Monospace, styleOf("inline code").fontFamily)
        assertEquals("link", text.getLinkAnnotations(0, text.length).single().let { text.text.substring(it.start, it.end) })

        compose.onNodeWithText("A quoted line.").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Someone").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("First item").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Second item").performScrollTo().assertIsDisplayed()
        compose.onNodeWithContentDescription("Sample image").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Image caption").performScrollTo().assertIsDisplayed()
        assertTrue(compose.onAllNodesWithText("\uFFFC", substring = true).fetchSemanticsNodes().isEmpty())
        assertTrue(compose.onAllNodesWithText("<", substring = true).fetchSemanticsNodes().isEmpty())
    }

    private fun field(label: String) = compose.onNode(hasSetTextAction() and hasText(label))

    private fun SemanticsNodeInteraction.annotatedText(): AnnotatedString =
        fetchSemanticsNode().config.getOrNull(SemanticsProperties.Text).orEmpty().single()

    private fun waitFor(text: String) {
        compose.waitUntil(10_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    }
}
