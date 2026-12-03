package org.wordpress.android.port.editor

import java.util.concurrent.atomic.AtomicLong
import org.json.JSONObject

enum class BlockType(val blockName: String, val label: String, val description: String) {
    PARAGRAPH("core/paragraph", "Paragraph", "Start with the basic building block of all narrative."),
    HEADING("core/heading", "Heading", "Introduce new sections and organize content."),
    LIST("core/list", "List", "Create a bulleted or numbered list."),
    QUOTE("core/quote", "Quote", "Give quoted text visual emphasis."),
    CODE("core/code", "Code", "Display code snippets that respect spacing and tabs."),
    SEPARATOR("core/separator", "Separator", "Create a break between ideas or sections."),
    IMAGE("core/image", "Image", "Insert an image from a URL or media attachment."),
}

/**
 * Shared media attachment contract between the Media and Editor tracks.
 * Matches iOS `PostEditorRouter.NewPostEditorContext.blockHTML(for:)`.
 */
data class MediaAttachment(
    val id: Long? = null,
    val url: String,
    val alt: String = "",
    val caption: String = "",
    val mimeType: String = "image/*",
    val filename: String? = null,
) {
    fun toEditorBlock(): EditorBlock {
        val kind = mimeType.lowercase()
        val idAttr = id?.takeIf { it > 0 }
        return when {
            kind.startsWith("image/") || kind.isBlank() -> EditorBlock.Image(
                id = GutenbergCodec.nextId(),
                mediaId = idAttr,
                url = url,
                alt = alt,
                caption = caption,
            )
            kind.startsWith("video/") -> {
                val escapedUrl = GutenbergCodec.escapeHtml(url)
                val attrs = idAttr?.let { """ {"id":$it}""" }.orEmpty()
                val raw = "<!-- wp:video$attrs -->\n" +
                    """<figure class="wp-block-video"><video controls src="$escapedUrl"></video></figure>""" +
                    "\n<!-- /wp:video -->"
                EditorBlock.Unsupported(GutenbergCodec.nextId(), "core/video", raw)
            }
            kind.startsWith("audio/") -> {
                val escapedUrl = GutenbergCodec.escapeHtml(url)
                val attrs = idAttr?.let { """ {"id":$it}""" }.orEmpty()
                val raw = "<!-- wp:audio$attrs -->\n" +
                    """<figure class="wp-block-audio"><audio controls src="$escapedUrl"></audio></figure>""" +
                    "\n<!-- /wp:audio -->"
                EditorBlock.Unsupported(GutenbergCodec.nextId(), "core/audio", raw)
            }
            else -> {
                val escapedUrl = GutenbergCodec.escapeHtml(url)
                val label = GutenbergCodec.escapeHtml(filename?.takeIf { it.isNotBlank() } ?: url)
                val attrsJson = JSONObject().apply {
                    idAttr?.let { put("id", it) }
                    put("href", url)
                }
                val raw = "<!-- wp:file $attrsJson -->\n" +
                    """<div class="wp-block-file"><a href="$escapedUrl">$label</a></div>""" +
                    "\n<!-- /wp:file -->"
                EditorBlock.Unsupported(GutenbergCodec.nextId(), "core/file", raw)
            }
        }
    }
}

sealed interface EditorBlock {
    val id: String
    val originalRaw: String?
    val trailingSeparator: String?

    data class Paragraph(
        override val id: String,
        val text: String,
        override val originalRaw: String? = null,
        override val trailingSeparator: String? = null,
    ) : EditorBlock

    data class Heading(
        override val id: String,
        val text: String,
        val level: Int = 2,
        override val originalRaw: String? = null,
        override val trailingSeparator: String? = null,
    ) : EditorBlock

    data class ListBlock(
        override val id: String,
        val items: List<String>,
        val ordered: Boolean = false,
        override val originalRaw: String? = null,
        override val trailingSeparator: String? = null,
    ) : EditorBlock

    data class Quote(
        override val id: String,
        val text: String,
        val citation: String = "",
        override val originalRaw: String? = null,
        override val trailingSeparator: String? = null,
    ) : EditorBlock

    data class Code(
        override val id: String,
        val code: String,
        override val originalRaw: String? = null,
        override val trailingSeparator: String? = null,
    ) : EditorBlock

    data class Separator(
        override val id: String,
        override val originalRaw: String? = null,
        override val trailingSeparator: String? = null,
    ) : EditorBlock

    data class Image(
        override val id: String,
        val mediaId: Long? = null,
        val url: String = "",
        val alt: String = "",
        val caption: String = "",
        val attrsJson: String? = null,
        override val originalRaw: String? = null,
        override val trailingSeparator: String? = null,
    ) : EditorBlock

    data class Unsupported(
        override val id: String,
        val blockName: String,
        val rawHtml: String,
        override val trailingSeparator: String? = null,
    ) : EditorBlock {
        override val originalRaw: String get() = rawHtml
    }
}

data class ContentStats(
    val blockCount: Int,
    val wordCount: Int,
    val characterCount: Int,
)

object GutenbergCodec {
    private val idCounter = AtomicLong(1L)

    fun nextId(): String = "blk-${idCounter.getAndIncrement()}"

    fun createEmpty(type: BlockType): EditorBlock = when (type) {
        BlockType.PARAGRAPH -> EditorBlock.Paragraph(nextId(), "")
        BlockType.HEADING -> EditorBlock.Heading(nextId(), "", level = 2)
        BlockType.LIST -> EditorBlock.ListBlock(nextId(), listOf(""), ordered = false)
        BlockType.QUOTE -> EditorBlock.Quote(nextId(), "", "")
        BlockType.CODE -> EditorBlock.Code(nextId(), "")
        BlockType.SEPARATOR -> EditorBlock.Separator(nextId())
        BlockType.IMAGE -> EditorBlock.Image(nextId())
    }

    fun duplicate(block: EditorBlock): EditorBlock = when (block) {
        is EditorBlock.Paragraph -> block.copy(id = nextId(), trailingSeparator = null)
        is EditorBlock.Heading -> block.copy(id = nextId(), trailingSeparator = null)
        is EditorBlock.ListBlock -> block.copy(id = nextId(), trailingSeparator = null)
        is EditorBlock.Quote -> block.copy(id = nextId(), trailingSeparator = null)
        is EditorBlock.Code -> block.copy(id = nextId(), trailingSeparator = null)
        is EditorBlock.Separator -> block.copy(id = nextId(), trailingSeparator = null)
        is EditorBlock.Image -> block.copy(id = nextId(), trailingSeparator = null)
        is EditorBlock.Unsupported -> block.copy(id = nextId(), trailingSeparator = null)
    }

    fun transform(block: EditorBlock, target: BlockType): EditorBlock {
        if (blockTypeOf(block) == target) return block
        val text = extractPlainText(block)
        val sep = block.trailingSeparator
        return when (target) {
            BlockType.PARAGRAPH -> EditorBlock.Paragraph(block.id, text, trailingSeparator = sep)
            BlockType.HEADING -> EditorBlock.Heading(block.id, text, level = 2, trailingSeparator = sep)
            BlockType.LIST -> {
                val lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
                EditorBlock.ListBlock(block.id, lines.ifEmpty { listOf("") }, ordered = false, trailingSeparator = sep)
            }
            BlockType.QUOTE -> EditorBlock.Quote(block.id, text, trailingSeparator = sep)
            BlockType.CODE -> EditorBlock.Code(block.id, text, trailingSeparator = sep)
            BlockType.SEPARATOR -> EditorBlock.Separator(block.id, trailingSeparator = sep)
            BlockType.IMAGE -> EditorBlock.Image(
                block.id,
                url = if (text.startsWith("http")) text.trim() else "",
                trailingSeparator = sep,
            )
        }
    }

    private fun blockTypeOf(block: EditorBlock): BlockType? = when (block) {
        is EditorBlock.Paragraph -> BlockType.PARAGRAPH
        is EditorBlock.Heading -> BlockType.HEADING
        is EditorBlock.ListBlock -> BlockType.LIST
        is EditorBlock.Quote -> BlockType.QUOTE
        is EditorBlock.Code -> BlockType.CODE
        is EditorBlock.Separator -> BlockType.SEPARATOR
        is EditorBlock.Image -> BlockType.IMAGE
        is EditorBlock.Unsupported -> null
    }

    fun applyInlineFormat(text: String, tag: String, href: String? = null): String {
        val trimmed = text.trim()
        val opening = if (tag == "a" && !href.isNullOrBlank()) {
            """<a href="${escapeHtml(href.trim())}">"""
        } else {
            "<$tag>"
        }
        val closing = "</$tag>"
        return if (trimmed.isEmpty()) {
            "$opening$closing"
        } else {
            "$opening$text$closing"
        }
    }

    fun parse(html: String, onBlockParsed: (EditorBlock, Int) -> Unit = { _, _ -> }): List<EditorBlock> {
        if (html.isBlank()) return emptyList()
        val blocks = mutableListOf<EditorBlock>()
        var lastBlockEnd = -1
        var cursor = 0
        val length = html.length

        fun appendBlock(block: EditorBlock, start: Int, end: Int) {
            if (blocks.isNotEmpty() && lastBlockEnd in 0..start) {
                val gap = html.substring(lastBlockEnd, start)
                if (gap.all(Char::isWhitespace)) {
                    blocks[blocks.lastIndex] = blocks.last().withTrailingSeparator(gap)
                }
            }
            blocks += block
            onBlockParsed(block, start)
            lastBlockEnd = end
        }

        while (cursor < length) {
            val openMatch = OPEN_COMMENT_REGEX.find(html, cursor)
            if (openMatch == null) {
                val tailSlice = html.substring(cursor)
                val trimmed = tailSlice.trim()
                if (trimmed.isNotEmpty()) {
                    val leadWs = tailSlice.indexOfFirst { !it.isWhitespace() }
                    val trailEnd = tailSlice.indexOfLast { !it.isWhitespace() } + 1
                    appendBlock(parseFreeform(trimmed), cursor + leadWs, cursor + trailEnd)
                }
                break
            }

            if (openMatch.range.first > cursor) {
                val leadingSlice = html.substring(cursor, openMatch.range.first)
                val trimmed = leadingSlice.trim()
                if (trimmed.isNotEmpty()) {
                    val leadWs = leadingSlice.indexOfFirst { !it.isWhitespace() }
                    val trailEnd = leadingSlice.indexOfLast { !it.isWhitespace() } + 1
                    appendBlock(parseFreeform(trimmed), cursor + leadWs, cursor + trailEnd)
                }
            }

            val rawName = openMatch.groupValues[1]
            val fullName = if ('/' in rawName) rawName else "core/$rawName"
            val attrsText = openMatch.groupValues[2].trim()
            val isSelfClosing = openMatch.groupValues[3] == "/"

            if (isSelfClosing) {
                val raw = html.substring(openMatch.range.first, openMatch.range.last + 1)
                appendBlock(parseSingleBlock(fullName, attrsText, "", raw), openMatch.range.first, openMatch.range.last + 1)
                cursor = openMatch.range.last + 1
            } else {
                val closeMatch = findMatchingClose(html, rawName, openMatch.range.last + 1)
                if (closeMatch == null) {
                    val remainingSlice = html.substring(openMatch.range.first)
                    val remaining = remainingSlice.trim()
                    val trailEnd = remainingSlice.indexOfLast { !it.isWhitespace() } + 1
                    appendBlock(
                        EditorBlock.Unsupported(nextId(), fullName, remaining),
                        openMatch.range.first,
                        openMatch.range.first + trailEnd,
                    )
                    break
                }
                val inner = html.substring(openMatch.range.last + 1, closeMatch.range.first).trim()
                val raw = html.substring(openMatch.range.first, closeMatch.range.last + 1)
                appendBlock(parseSingleBlock(fullName, attrsText, inner, raw), openMatch.range.first, closeMatch.range.last + 1)
                cursor = closeMatch.range.last + 1
            }
        }

        if (blocks.isNotEmpty() && lastBlockEnd in 0 until length) {
            val tail = html.substring(lastBlockEnd)
            if (tail.isNotEmpty() && tail.all(Char::isWhitespace)) {
                blocks[blocks.lastIndex] = blocks.last().withTrailingSeparator(tail)
            }
        }

        return blocks
    }

    fun serialize(blocks: List<EditorBlock>, onBlockStart: (EditorBlock, Int) -> Unit = { _, _ -> }): String {
        if (blocks.isEmpty()) return ""
        return buildString {
            blocks.forEachIndexed { index, block ->
                onBlockStart(block, length)
                append(serializeBlock(block))
                if (index < blocks.lastIndex) {
                    append(block.trailingSeparator ?: "\n\n")
                } else {
                    block.trailingSeparator?.let(::append)
                }
            }
        }
    }

    private fun EditorBlock.withTrailingSeparator(separator: String?): EditorBlock = when (this) {
        is EditorBlock.Paragraph -> copy(trailingSeparator = separator)
        is EditorBlock.Heading -> copy(trailingSeparator = separator)
        is EditorBlock.ListBlock -> copy(trailingSeparator = separator)
        is EditorBlock.Quote -> copy(trailingSeparator = separator)
        is EditorBlock.Code -> copy(trailingSeparator = separator)
        is EditorBlock.Separator -> copy(trailingSeparator = separator)
        is EditorBlock.Image -> copy(trailingSeparator = separator)
        is EditorBlock.Unsupported -> copy(trailingSeparator = separator)
    }

    fun stats(blocks: List<EditorBlock>): ContentStats {
        val plainSegments = blocks.mapNotNull { block ->
            val plain = stripHtml(extractPlainText(block)).trim()
            plain.takeIf { it.isNotEmpty() }
        }
        val joined = plainSegments.joinToString(" ")
        val words = if (joined.isBlank()) 0 else joined.split(WHITESPACE_REGEX).count { it.isNotBlank() }
        val chars = plainSegments.sumOf { it.length }
        return ContentStats(
            blockCount = blocks.size,
            wordCount = words,
            characterCount = chars,
        )
    }

    internal fun escapeHtml(text: String): String = buildString(text.length) {
        for (ch in text) {
            when (ch) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '"' -> append("&quot;")
                else -> append(ch)
            }
        }
    }

    internal fun unescapeHtml(text: String): String = text
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .replace("&apos;", "'")
        .replace("&gt;", ">")
        .replace("&lt;", "<")
        .replace("&amp;", "&")

    private fun serializeBlock(block: EditorBlock): String {
        block.originalRaw?.let { return it }
        return when (block) {
            is EditorBlock.Paragraph -> {
                val body = block.text.replace("\n", "<br>")
                "<!-- wp:paragraph -->\n<p>$body</p>\n<!-- /wp:paragraph -->"
            }
            is EditorBlock.Heading -> {
                val level = block.level.coerceIn(1, 6)
                val attrs = if (level == 2) "" else """ {"level":$level}"""
                "<!-- wp:heading$attrs -->\n<h$level class=\"wp-block-heading\">${block.text}</h$level>\n<!-- /wp:heading -->"
            }
            is EditorBlock.ListBlock -> {
                val attrs = if (block.ordered) """ {"ordered":true}""" else ""
                val tag = if (block.ordered) "ol" else "ul"
                val itemsHtml = block.items
                    .ifEmpty { listOf("") }
                    .joinToString("") { item ->
                        "<!-- wp:list-item -->\n<li>$item</li>\n<!-- /wp:list-item -->"
                    }
                "<!-- wp:list$attrs -->\n<$tag class=\"wp-block-list\">$itemsHtml</$tag>\n<!-- /wp:list -->"
            }
            is EditorBlock.Quote -> {
                val paragraphs = block.text.split("\n\n").joinToString("") { para ->
                    "<p>${para.replace("\n", "<br>")}</p>"
                }
                val cite = if (block.citation.isNotBlank()) "<cite>${block.citation}</cite>" else ""
                "<!-- wp:quote -->\n<blockquote class=\"wp-block-quote\">$paragraphs$cite</blockquote>\n<!-- /wp:quote -->"
            }
            is EditorBlock.Code -> {
                val escaped = escapeHtml(block.code)
                "<!-- wp:code -->\n<pre class=\"wp-block-code\"><code>$escaped</code></pre>\n<!-- /wp:code -->"
            }
            is EditorBlock.Separator -> {
                "<!-- wp:separator -->\n<hr class=\"wp-block-separator has-alpha-channel-opacity\"/>\n<!-- /wp:separator -->"
            }
            is EditorBlock.Image -> {
                val attrsObj = (block.attrsJson?.let(::parseAttrs) ?: JSONObject()).apply {
                    block.mediaId?.takeIf { it > 0 }?.let { put("id", it) }
                }
                val attrs = if (attrsObj.length() > 0) " $attrsObj" else ""
                val imgClass = block.mediaId?.takeIf { it > 0 }?.let { """ class="wp-image-$it"""" }.orEmpty()
                val img = """<img src="${escapeHtml(block.url)}" alt="${escapeHtml(block.alt)}"$imgClass/>"""
                val caption = if (block.caption.isNotBlank()) {
                    """<figcaption class="wp-element-caption">${block.caption}</figcaption>"""
                } else {
                    ""
                }
                "<!-- wp:image$attrs -->\n<figure class=\"wp-block-image\">$img$caption</figure>\n<!-- /wp:image -->"
            }
            is EditorBlock.Unsupported -> block.rawHtml
        }
    }

    private fun parseFreeform(raw: String): EditorBlock {
        val simpleParagraph = SIMPLE_PARAGRAPH_REGEX.matchEntire(raw)
        if (simpleParagraph != null) {
            val captured = simpleParagraph.groupValues[1]
            if (!PARAGRAPH_TAG_REGEX.containsMatchIn(captured)) {
                val inner = captured.replace(BR_REGEX, "\n")
                return EditorBlock.Paragraph(nextId(), inner, originalRaw = raw)
            }
        }
        if ('<' !in raw && '>' !in raw) {
            return EditorBlock.Paragraph(nextId(), raw, originalRaw = raw)
        }
        return EditorBlock.Unsupported(nextId(), "core/freeform", raw)
    }

    private fun parseSingleBlock(fullName: String, attrsText: String, inner: String, raw: String): EditorBlock {
        val attrs = parseAttrs(attrsText)
        return when (fullName) {
            "core/paragraph" -> {
                val match = PARAGRAPH_INNER_REGEX.find(inner)
                val text = (match?.groupValues?.get(1) ?: inner).replace(BR_REGEX, "\n")
                EditorBlock.Paragraph(nextId(), text, originalRaw = raw)
            }
            "core/heading" -> {
                val match = HEADING_INNER_REGEX.find(inner)
                val tagLevel = match?.groupValues?.get(1)?.toIntOrNull()
                val attrLevel = attrs?.optInt("level", 0)?.takeIf { it in 1..6 }
                val level = attrLevel ?: tagLevel ?: 2
                val text = match?.groupValues?.get(2) ?: stripHtml(inner)
                EditorBlock.Heading(nextId(), text, level = level.coerceIn(1, 6), originalRaw = raw)
            }
            "core/list" -> {
                val listTagCount = LIST_CONTAINER_TAG_REGEX.findAll(inner).count()
                if (listTagCount > 1) {
                    return EditorBlock.Unsupported(nextId(), fullName, raw)
                }
                val ordered = attrs?.optBoolean("ordered", false) == true || inner.trimStart().startsWith("<ol", ignoreCase = true)
                val items = LIST_ITEM_REGEX.findAll(inner).map { it.groupValues[1].trim() }.toList()
                EditorBlock.ListBlock(
                    id = nextId(),
                    items = items.ifEmpty { listOf("") },
                    ordered = ordered,
                    originalRaw = raw,
                )
            }
            "core/quote" -> {
                if (hasUnsupportedQuoteChildren(inner)) {
                    return EditorBlock.Unsupported(nextId(), fullName, raw)
                }
                val cite = CITE_REGEX.find(inner)?.groupValues?.get(1).orEmpty()
                val withoutCite = CITE_REGEX.replace(inner, "")
                val paragraphs = PARAGRAPH_INNER_REGEX.findAll(withoutCite)
                    .map { it.groupValues[1].replace(BR_REGEX, "\n") }
                    .toList()
                val text = if (paragraphs.isNotEmpty()) {
                    paragraphs.joinToString("\n\n")
                } else {
                    stripHtml(withoutCite).trim()
                }
                EditorBlock.Quote(nextId(), text, citation = cite, originalRaw = raw)
            }
            "core/code" -> {
                val codeMatch = CODE_INNER_REGEX.find(inner)
                val code = unescapeHtml(codeMatch?.groupValues?.get(1) ?: inner)
                EditorBlock.Code(nextId(), code, originalRaw = raw)
            }
            "core/separator" -> EditorBlock.Separator(nextId(), originalRaw = raw)
            "core/image" -> {
                if (LINK_TAG_REGEX.containsMatchIn(inner)) {
                    return EditorBlock.Unsupported(nextId(), fullName, raw)
                }
                val mediaId = attrs?.optLong("id", 0L)?.takeIf { it > 0L }
                val src = IMG_SRC_REGEX.find(inner)?.groupValues?.get(1)?.let(::unescapeHtml).orEmpty()
                val alt = IMG_ALT_REGEX.find(inner)?.groupValues?.get(1)?.let(::unescapeHtml).orEmpty()
                val caption = FIGCAPTION_REGEX.find(inner)?.groupValues?.get(1).orEmpty()
                EditorBlock.Image(
                    id = nextId(),
                    mediaId = mediaId,
                    url = src,
                    alt = alt,
                    caption = caption,
                    attrsJson = attrsText.ifBlank { null },
                    originalRaw = raw,
                )
            }
            else -> EditorBlock.Unsupported(nextId(), fullName, raw)
        }
    }

    private fun parseAttrs(attrsText: String): JSONObject? {
        if (attrsText.isBlank()) return null
        return try {
            JSONObject(attrsText)
        } catch (_: Exception) {
            null
        }
    }

    private fun findMatchingClose(html: String, rawName: String, startIndex: Int): MatchResult? {
        val escapedName = Regex.escape(rawName)
        val tokenRegex = Regex("""<!--\s*(/?)wp:$escapedName(?:\s+(\{[\s\S]*?\}))?\s*(/?)-->""")
        var depth = 1
        var searchFrom = startIndex
        while (searchFrom < html.length) {
            val match = tokenRegex.find(html, searchFrom) ?: return null
            val isClosing = match.groupValues[1] == "/"
            val isSelfClosing = match.groupValues[3] == "/"
            if (isClosing) {
                depth--
                if (depth == 0) return match
            } else if (!isSelfClosing) {
                depth++
            }
            searchFrom = match.range.last + 1
        }
        return null
    }

    private fun extractPlainText(block: EditorBlock): String = when (block) {
        is EditorBlock.Paragraph -> block.text
        is EditorBlock.Heading -> block.text
        is EditorBlock.ListBlock -> block.items.joinToString("\n")
        is EditorBlock.Quote -> listOf(block.text, block.citation).filter { it.isNotBlank() }.joinToString("\n")
        is EditorBlock.Code -> block.code
        is EditorBlock.Separator -> ""
        is EditorBlock.Image -> listOf(block.alt, block.caption).filter { it.isNotBlank() }.joinToString(" ")
        is EditorBlock.Unsupported -> stripHtml(block.rawHtml)
    }

    private fun stripHtml(html: String): String {
        val withoutComments = HTML_COMMENT_REGEX.replace(html, " ")
        val withBlockSpaces = BLOCK_TAG_REGEX.replace(withoutComments, " ")
        val withoutTags = HTML_TAG_REGEX.replace(withBlockSpaces, "")
        return WHITESPACE_REGEX.replace(unescapeHtml(withoutTags), " ").trim()
    }

    private fun hasUnsupportedQuoteChildren(inner: String): Boolean {
        val nestedBlocks = OPEN_COMMENT_REGEX.findAll(inner).map { it.groupValues[1] }.toList()
        if (nestedBlocks.any { it != "paragraph" && it != "core/paragraph" }) return true
        val withoutKnown = CITE_REGEX.replace(PARAGRAPH_INNER_REGEX.replace(inner, ""), "")
        val withoutWrapper = BLOCKQUOTE_TAG_REGEX.replace(HTML_COMMENT_REGEX.replace(withoutKnown, ""), "")
        return HTML_TAG_REGEX.containsMatchIn(withoutWrapper)
    }

    private val OPEN_COMMENT_REGEX = Regex("""<!--\s*wp:([a-z0-9-]+(?:/[a-z0-9-]+)?)(?:\s+(\{[\s\S]*?\}))?\s*(/?)-->""")
    private val SIMPLE_PARAGRAPH_REGEX = Regex("""^<p>([\s\S]*?)</p>$""", RegexOption.IGNORE_CASE)
    private val PARAGRAPH_TAG_REGEX = Regex("""</?p(?:\s[^>]*)?>""", RegexOption.IGNORE_CASE)
    private val PARAGRAPH_INNER_REGEX = Regex("""<p(?:\s[^>]*)?>([\s\S]*?)</p>""", RegexOption.IGNORE_CASE)
    private val HEADING_INNER_REGEX = Regex("""<h([1-6])(?:\s[^>]*)?>([\s\S]*?)</h\1>""", RegexOption.IGNORE_CASE)
    private val LIST_CONTAINER_TAG_REGEX = Regex("""<(?:ul|ol)(?:\s[^>]*)?>""", RegexOption.IGNORE_CASE)
    private val LIST_ITEM_REGEX = Regex("""<li(?:\s[^>]*)?>([\s\S]*?)</li>""", RegexOption.IGNORE_CASE)
    private val CITE_REGEX = Regex("""<cite(?:\s[^>]*)?>([\s\S]*?)</cite>""", RegexOption.IGNORE_CASE)
    private val BLOCKQUOTE_TAG_REGEX = Regex("""</?blockquote(?:\s[^>]*)?>""", RegexOption.IGNORE_CASE)
    private val LINK_TAG_REGEX = Regex("""<a(?:\s[^>]*)?>""", RegexOption.IGNORE_CASE)
    private val CODE_INNER_REGEX = Regex("""<code(?:\s[^>]*)?>([\s\S]*?)</code>""", RegexOption.IGNORE_CASE)
    private val IMG_SRC_REGEX = Regex("""<img\b[^>]*\bsrc="([^"]*)"[^>]*>""", RegexOption.IGNORE_CASE)
    private val IMG_ALT_REGEX = Regex("""<img\b[^>]*\balt="([^"]*)"[^>]*>""", RegexOption.IGNORE_CASE)
    private val FIGCAPTION_REGEX = Regex("""<figcaption(?:\s[^>]*)?>([\s\S]*?)</figcaption>""", RegexOption.IGNORE_CASE)
    private val BR_REGEX = Regex("""<br\s*/?>""", RegexOption.IGNORE_CASE)
    private val HTML_COMMENT_REGEX = Regex("""<!--[\s\S]*?-->""")
    private val BLOCK_TAG_REGEX = Regex("""</?(?:p|div|li|br|h[1-6]|blockquote|pre|figure|figcaption|tr|td|th)\b[^>]*>""", RegexOption.IGNORE_CASE)
    private val HTML_TAG_REGEX = Regex("""<[^>]+>""")
    private val WHITESPACE_REGEX = Regex("""\s+""")
}
