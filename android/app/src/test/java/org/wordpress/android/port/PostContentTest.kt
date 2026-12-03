package org.wordpress.android.port

import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.LinkAnnotation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PostContentTest {
    @Test
    fun inlineFormattingKeepsStylesAndLinks() {
        val blocks = parsePostContent(
            "<!-- wp:paragraph --><p>A <strong>bold</strong>, <em>italic</em>, <code>x()</code> &amp; " +
                "<a href=\"https://wordpress.org\">link</a>.</p><!-- /wp:paragraph -->",
        )
        val text = (blocks.single() as ContentBlock.Paragraph).text
        assertEquals("A bold, italic, x() & link.", text.text)
        fun styleOf(word: String) = text.spanStyles.single { it.start == text.text.indexOf(word) }.item
        assertEquals(FontWeight.Bold, styleOf("bold").fontWeight)
        assertEquals(FontStyle.Italic, styleOf("italic").fontStyle)
        assertEquals(FontFamily.Monospace, styleOf("x()").fontFamily)
        val link = text.getLinkAnnotations(0, text.length).single()
        assertEquals("https://wordpress.org", (link.item as LinkAnnotation.Url).url)
        assertEquals("link", text.text.substring(link.start, link.end))
    }

    @Test
    fun blocksBecomeHeadingsQuotesListsCodeAndImages() {
        val blocks = parsePostContent(
            """
            <h2>Title</h2>
            <blockquote class="wp-block-quote"><p>Quoted <em>text</em></p><cite>Author</cite></blockquote>
            <ol><li>One</li><li>Two</li></ol>
            <pre class="wp-block-code"><code>val a = 1
            val b = 2</code></pre>
            <figure class="wp-block-image"><a href="https://example.com"><img src="https://example.com/a.png" alt="Alt"></a>
            <figcaption>Caption</figcaption></figure>
            <hr>
            """.trimIndent(),
        )
        assertEquals(ContentBlock.Paragraph(blocks[0].text(), TextRole.Heading(2)), blocks[0])
        val quote = blocks[1] as ContentBlock.Quote
        assertEquals(listOf("Quoted text", "Author"), quote.blocks.map { it.text().text })
        assertEquals(TextRole.Citation, (quote.blocks[1] as ContentBlock.Paragraph).role)
        val list = blocks[2] as ContentBlock.Bullets
        assertTrue(list.ordered)
        assertEquals(listOf("One", "Two"), list.items.map { it.single().text().text })
        assertEquals("val a = 1\nval b = 2", (blocks[3] as ContentBlock.Code).text)
        assertEquals(ContentBlock.Image("https://example.com/a.png", "Alt"), blocks[4])
        assertEquals(TextRole.Caption, (blocks[5] as ContentBlock.Paragraph).role)
        assertEquals(ContentBlock.Separator, blocks[6])
        assertEquals(7, blocks.size)
    }

    @Test
    fun noObjectReplacementCharactersOrEmptyBlocks() {
        val blocks = parsePostContent("<p> </p><p>Before<img src=\"https://example.com/i.png\">after<br>line</p><script>x</script>")
        assertEquals(3, blocks.size)
        assertEquals("Before", blocks[0].text().text)
        assertEquals("after\nline", blocks[2].text().text)
        assertFalse(blocks.any { it is ContentBlock.Paragraph && '\uFFFC' in it.text.text })
        assertTrue(parsePostContent("<!-- wp:paragraph --><p></p><!-- /wp:paragraph -->").isEmpty())
    }

    @Test
    fun preSkipsEmbeddedContentAndOrderedListsKeepTheirStart() {
        val blocks = parsePostContent(
            """<pre>Visible <iframe src="about:blank">HIDDEN</iframe><script>x()</script>end<br>next</pre>""" +
                """<ol start="8"><li>Eight</li><li>Nine</li></ol>""",
        )
        assertEquals("Visible end\nnext", (blocks[0] as ContentBlock.Code).text)
        assertEquals(8, (blocks[1] as ContentBlock.Bullets).start)
        assertEquals(1, (parsePostContent("<ol><li>One</li></ol>").single() as ContentBlock.Bullets).start)
    }

    private fun ContentBlock.text() = (this as ContentBlock.Paragraph).text
}
