package org.wordpress.android.port.editor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GutenbergBlocksTest {
    @Test
    fun roundTripsAllCoreBlockTypes() {
        val blocks = listOf(
            EditorBlock.Heading(GutenbergCodec.nextId(), "Release Notes", level = 3),
            EditorBlock.Paragraph(GutenbergCodec.nextId(), "Hello <strong>world</strong>\nSecond line"),
            EditorBlock.ListBlock(GutenbergCodec.nextId(), listOf("Alpha", "Beta"), ordered = true),
            EditorBlock.Quote(GutenbergCodec.nextId(), "Code is poetry.", citation = "WordPress"),
            EditorBlock.Code(GutenbergCodec.nextId(), "if (a < b && c > 0) println(\"ok\")"),
            EditorBlock.Separator(GutenbergCodec.nextId()),
            EditorBlock.Image(
                id = GutenbergCodec.nextId(),
                mediaId = 42L,
                url = "https://example.com/a.jpg?x=1&y=2",
                alt = "A \"quoted\" photo",
                caption = "Caption text",
            ),
        )

        val html = GutenbergCodec.serialize(blocks)
        val parsed = GutenbergCodec.parse(html)

        assertEquals(7, parsed.size)
        val heading = parsed[0] as EditorBlock.Heading
        assertEquals(3, heading.level)
        assertEquals("Release Notes", heading.text)

        val paragraph = parsed[1] as EditorBlock.Paragraph
        assertEquals("Hello <strong>world</strong>\nSecond line", paragraph.text)

        val list = parsed[2] as EditorBlock.ListBlock
        assertTrue(list.ordered)
        assertEquals(listOf("Alpha", "Beta"), list.items)

        val quote = parsed[3] as EditorBlock.Quote
        assertEquals("Code is poetry.", quote.text)
        assertEquals("WordPress", quote.citation)

        val code = parsed[4] as EditorBlock.Code
        assertEquals("if (a < b && c > 0) println(\"ok\")", code.code)

        assertTrue(parsed[5] is EditorBlock.Separator)

        val image = parsed[6] as EditorBlock.Image
        assertEquals(42L, image.mediaId)
        assertEquals("https://example.com/a.jpg?x=1&y=2", image.url)
        assertEquals("A \"quoted\" photo", image.alt)
        assertEquals("Caption text", image.caption)
    }

    @Test
    fun preservesNestedSelfClosingAndUnknownBlocksVerbatimWhenEditingSibling() {
        val nestedGroup = """
            <!-- wp:group {"layout":{"type":"constrained"}} -->
            <div class="wp-block-group"><!-- wp:paragraph -->
            <p>Inside group</p>
            <!-- /wp:paragraph --></div>
            <!-- /wp:group -->
        """.trimIndent()
        val spacer = """<!-- wp:spacer {"height":"40px"} /-->"""
        val paragraph = "<!-- wp:paragraph -->\n<p>Editable</p>\n<!-- /wp:paragraph -->"
        val original = "$nestedGroup\n\n$spacer\n\n$paragraph"

        val parsed = GutenbergCodec.parse(original)
        assertEquals(3, parsed.size)
        assertEquals("core/group", (parsed[0] as EditorBlock.Unsupported).blockName)
        assertEquals("core/spacer", (parsed[1] as EditorBlock.Unsupported).blockName)
        assertTrue(parsed[2] is EditorBlock.Paragraph)

        // Untouched round-trip is byte-for-byte identical.
        assertEquals(original, GutenbergCodec.serialize(parsed))

        // Editing only the paragraph preserves nested group and spacer verbatim.
        val edited = parsed.toMutableList().apply {
            val p = this[2] as EditorBlock.Paragraph
            this[2] = p.copy(text = "Updated", originalRaw = null)
        }
        val serialized = GutenbergCodec.serialize(edited)
        assertTrue(serialized.startsWith(nestedGroup))
        assertTrue(serialized.contains(spacer))
        assertTrue(serialized.endsWith("<!-- wp:paragraph -->\n<p>Updated</p>\n<!-- /wp:paragraph -->"))
    }

    @Test
    fun transformsAndDuplicatesBlocksAndAppliesInlineFormatting() {
        val original = EditorBlock.Paragraph(GutenbergCodec.nextId(), "Line one\nLine two")
        val asList = GutenbergCodec.transform(original, BlockType.LIST) as EditorBlock.ListBlock
        assertEquals(original.id, asList.id)
        assertEquals(listOf("Line one", "Line two"), asList.items)

        val asHeading = GutenbergCodec.transform(asList, BlockType.HEADING) as EditorBlock.Heading
        assertEquals(2, asHeading.level)
        assertEquals("Line one\nLine two", asHeading.text)

        val copy = GutenbergCodec.duplicate(asHeading)
        assertNotEquals(asHeading.id, copy.id)
        assertEquals(asHeading.text, (copy as EditorBlock.Heading).text)

        assertEquals("<strong>Bold</strong>", GutenbergCodec.applyInlineFormat("Bold", "strong"))
        assertEquals(
            """<a href="https://example.com/?a=1&amp;b=2">Docs</a>""",
            GutenbergCodec.applyInlineFormat("Docs", "a", "https://example.com/?a=1&b=2"),
        )
    }

    @Test
    fun mediaAttachmentContractMatchesIosBlockHtml() {
        val imageBlock = MediaAttachment(
            id = 99L,
            url = "https://example.com/pic.png",
            alt = "Sunset",
            mimeType = "image/png",
        ).toEditorBlock()
        val imageHtml = GutenbergCodec.serialize(listOf(imageBlock))
        assertEquals(
            """<!-- wp:image {"id":99} -->""" + "\n" +
                """<figure class="wp-block-image"><img src="https://example.com/pic.png" alt="Sunset" class="wp-image-99"/></figure>""" + "\n" +
                """<!-- /wp:image -->""",
            imageHtml,
        )

        val videoBlock = MediaAttachment(
            id = 100L,
            url = "https://example.com/clip.mp4",
            mimeType = "video/mp4",
        ).toEditorBlock()
        assertTrue(GutenbergCodec.serialize(listOf(videoBlock)).contains("""<!-- wp:video {"id":100} -->"""))

        val fileBlock = MediaAttachment(
            id = 101L,
            url = "https://example.com/guide.pdf",
            mimeType = "application/pdf",
            filename = "guide.pdf",
        ).toEditorBlock()
        val fileHtml = GutenbergCodec.serialize(listOf(fileBlock))
        assertTrue(fileHtml.contains("<!-- wp:file"))
        assertTrue(fileHtml.contains(">guide.pdf</a>"))
    }

    @Test
    fun computesContentStructureStats() {
        val blocks = listOf(
            EditorBlock.Heading(GutenbergCodec.nextId(), "Hello world", level = 2),
            EditorBlock.Paragraph(GutenbergCodec.nextId(), "<strong>One</strong> two three"),
            EditorBlock.Separator(GutenbergCodec.nextId()),
        )
        val stats = GutenbergCodec.stats(blocks)
        assertEquals(3, stats.blockCount)
        assertEquals(5, stats.wordCount)
        assertEquals("Hello world".length + "One two three".length, stats.characterCount)
    }

    @Test
    fun keepsComplexImageNestedListAndRichQuoteAsUnsupportedBlocks() {
        val linkedImage = """
            <!-- wp:image {"id":1,"sizeSlug":"large"} -->
            <figure class="wp-block-image"><a href="https://example.com"><img src="https://example.com/a.jpg" alt=""/></a></figure>
            <!-- /wp:image -->
        """.trimIndent()
        val nestedList = """
            <!-- wp:list -->
            <ul><li>Parent<ul><li>Child</li></ul></li></ul>
            <!-- /wp:list -->
        """.trimIndent()
        val richQuote = """
            <!-- wp:quote -->
            <blockquote class="wp-block-quote"><!-- wp:heading --><h2>Title</h2><!-- /wp:heading --></blockquote>
            <!-- /wp:quote -->
        """.trimIndent()

        val parsed = GutenbergCodec.parse("$linkedImage\n\n$nestedList\n\n$richQuote")
        assertEquals(3, parsed.size)
        assertTrue(parsed[0] is EditorBlock.Unsupported)
        assertTrue(parsed[1] is EditorBlock.Unsupported)
        assertTrue(parsed[2] is EditorBlock.Unsupported)
        assertEquals("$linkedImage\n\n$nestedList\n\n$richQuote", GutenbergCodec.serialize(parsed))
    }

    @Test
    fun keepsUnlinkedImageWithSizeSlugEditableAndPreservesAttrs() {
        val imageWithMeta = """
            <!-- wp:image {"id":9,"sizeSlug":"large","linkDestination":"none"} -->
            <figure class="wp-block-image"><img src="https://example.com/photo.jpg" alt="Old alt" class="wp-image-9"/></figure>
            <!-- /wp:image -->
        """.trimIndent()

        val parsed = GutenbergCodec.parse(imageWithMeta)
        val image = parsed.single() as EditorBlock.Image
        val edited = image.copy(alt = "Updated alt", caption = "New caption", originalRaw = null)
        val serialized = GutenbergCodec.serialize(listOf(edited))
        assertTrue(serialized.contains("\"sizeSlug\":\"large\""))
        assertTrue(serialized.contains("\"linkDestination\":\"none\""))
        assertTrue(serialized.contains("\"id\":9"))
        assertTrue(serialized.contains("alt=\"Updated alt\""))
        assertTrue(serialized.contains("<figcaption class=\"wp-element-caption\">New caption</figcaption>"))
    }

    @Test
    fun keepsMultiParagraphClassicHtmlAsFreeformBlock() {
        val classic = "<p>First paragraph</p>\n<p>Second paragraph</p>"
        val parsed = GutenbergCodec.parse(classic)
        assertEquals(1, parsed.size)
        val block = parsed.single() as EditorBlock.Unsupported
        assertEquals("core/freeform", block.blockName)
        assertEquals(classic, GutenbergCodec.serialize(parsed))
    }

    @Test
    fun transformToCurrentBlockTypeIsNoOp() {
        val heading = EditorBlock.Heading("h1", "Subheading", level = 4)
        val orderedList = EditorBlock.ListBlock("l1", listOf("One", "Two"), ordered = true)
        val quote = EditorBlock.Quote("q1", "Body", citation = "Author")

        assertEquals(heading, GutenbergCodec.transform(heading, BlockType.HEADING))
        assertEquals(orderedList, GutenbergCodec.transform(orderedList, BlockType.LIST))
        assertEquals(quote, GutenbergCodec.transform(quote, BlockType.QUOTE))
    }

    @Test
    fun preservesSingleNewlineAndCustomBlockSeparatorsByteForByte() {
        val singleNewlineHtml =
            "<!-- wp:paragraph -->\n<p>First</p>\n<!-- /wp:paragraph -->\n" +
                "<!-- wp:heading -->\n<h2 class=\"wp-block-heading\">Second</h2>\n<!-- /wp:heading -->\n" +
                "<!-- wp:paragraph -->\n<p>Third</p>\n<!-- /wp:paragraph -->\n"

        val parsed = GutenbergCodec.parse(singleNewlineHtml)
        assertEquals(3, parsed.size)
        assertEquals(singleNewlineHtml, GutenbergCodec.serialize(parsed))

        // Editing the first block preserves the single-newline separator between untouched blocks
        val editedFirst = (parsed[0] as EditorBlock.Paragraph).copy(text = "Updated first", originalRaw = null)
        val reserialized = GutenbergCodec.serialize(listOf(editedFirst, parsed[1], parsed[2]))
        assertEquals(
            "<!-- wp:paragraph -->\n<p>Updated first</p>\n<!-- /wp:paragraph -->\n" +
                "<!-- wp:heading -->\n<h2 class=\"wp-block-heading\">Second</h2>\n<!-- /wp:heading -->\n" +
                "<!-- wp:paragraph -->\n<p>Third</p>\n<!-- /wp:paragraph -->\n",
            reserialized,
        )
    }

    @Test
    fun serializesPickedMediaImageBlockWithIdAltAndCaption() {
        val image = EditorBlock.Image(
            id = "img-1",
            mediaId = 77L,
            url = "https://example.com/wp-content/uploads/cat.jpg",
            alt = "Sleeping cat",
            caption = "Afternoon nap",
        )
        val html = GutenbergCodec.serialize(listOf(image))
        assertTrue(html.contains("<!-- wp:image {\"id\":77} -->"))
        assertTrue(html.contains("src=\"https://example.com/wp-content/uploads/cat.jpg\""))
        assertTrue(html.contains("alt=\"Sleeping cat\""))
        assertTrue(html.contains("class=\"wp-image-77\""))
        assertTrue(html.contains("<figcaption class=\"wp-element-caption\">Afternoon nap</figcaption>"))
    }
}
