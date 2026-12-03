package org.wordpress.android.port

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.BaselineShift
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import coil.compose.SubcomposeAsyncImage
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode

sealed interface ContentBlock {
    data class Paragraph(val text: AnnotatedString, val role: TextRole = TextRole.Body) : ContentBlock
    data class Quote(val blocks: List<ContentBlock>) : ContentBlock
    data class Code(val text: String) : ContentBlock
    data class Bullets(
        val ordered: Boolean,
        val items: List<List<ContentBlock>>,
        val start: Int = 1,
    ) : ContentBlock
    data class Image(val url: String, val alt: String) : ContentBlock
    data object Separator : ContentBlock
}

sealed interface TextRole {
    data object Body : TextRole
    data class Heading(val level: Int) : TextRole
    data object Caption : TextRole
    data object Citation : TextRole
}

class ContentStyles(
    val link: SpanStyle = SpanStyle(textDecoration = TextDecoration.Underline),
    val code: SpanStyle = SpanStyle(fontFamily = FontFamily.Monospace),
)

fun parsePostContent(html: String, styles: ContentStyles = ContentStyles()): List<ContentBlock> {
    val body = Jsoup.parseBodyFragment(html).body()
    return ContentParser(styles).blocks(body, TextRole.Body)
}

private val blockTags = setOf(
    "address", "article", "aside", "blockquote", "dd", "details", "div", "dl", "dt", "fieldset", "figcaption",
    "figure", "footer", "form", "h1", "h2", "h3", "h4", "h5", "h6", "header", "hr", "li", "main", "nav", "ol",
    "p", "pre", "section", "summary", "table", "tbody", "thead", "tfoot", "tr", "td", "th", "ul",
)
private val skippedTags = setOf("script", "style", "noscript", "template", "iframe", "video", "audio", "svg", "head")

private class ContentParser(private val styles: ContentStyles) {
    fun blocks(parent: Element, role: TextRole): List<ContentBlock> {
        val out = mutableListOf<ContentBlock>()
        var pending = AnnotatedString.Builder()
        fun flush() {
            val text = pending.toAnnotatedString().trimmed()
            if (text.isNotEmpty()) out += ContentBlock.Paragraph(text, role)
            pending = AnnotatedString.Builder()
        }
        for (node in parent.childNodes()) {
            if (node !is Element) {
                if (node is TextNode) pending.appendText(node)
                continue
            }
            val tag = node.normalName()
            when {
                tag in skippedTags -> Unit
                tag == "img" -> {
                    flush()
                    image(node)?.let(out::add)
                }
                tag == "cite" && parent.normalName() == "blockquote" -> {
                    flush()
                    out += blocks(node, TextRole.Citation)
                }
                tag !in blockTags && !node.hasBlockContent() -> inline(node, pending)
                else -> {
                    flush()
                    out += block(node, role)
                }
            }
        }
        flush()
        return out
    }

    private fun block(element: Element, role: TextRole): List<ContentBlock> = when (val tag = element.normalName()) {
        "h1", "h2", "h3", "h4", "h5", "h6" -> blocks(element, TextRole.Heading(tag[1].digitToInt()))
        "blockquote" -> listOf(ContentBlock.Quote(blocks(element, TextRole.Body))).filter { it.blocks.isNotEmpty() }
        "pre" -> listOf(ContentBlock.Code(preText(element).trimEnd('\n', '\r').trimStart('\n', '\r')))
            .filter { it.text.isNotBlank() }
        "ul", "ol" -> listOf(
            ContentBlock.Bullets(
                tag == "ol",
                element.children().filter { it.normalName() == "li" }.map { blocks(it, TextRole.Body) },
                element.attr("start").trim().toIntOrNull() ?: 1,
            ),
        ).filter { it.items.isNotEmpty() }
        "hr" -> listOf(ContentBlock.Separator)
        "figcaption" -> blocks(element, TextRole.Caption)
        else -> blocks(element, role)
    }

    private fun preText(element: Element): String = buildString {
        for (child in element.childNodes()) {
            when {
                child is TextNode -> append(child.wholeText)
                child is Element && child.normalName() == "br" -> append('\n')
                child is Element && child.normalName() !in skippedTags -> append(preText(child))
            }
        }
    }

    private fun image(element: Element): ContentBlock.Image? {
        val url = element.absUrl("src").ifEmpty { element.attr("src") }.trim()
        if (url.isEmpty()) return null
        return ContentBlock.Image(url, element.attr("alt").trim())
    }

    private fun inline(element: Element, builder: AnnotatedString.Builder) {
        val tag = element.normalName()
        if (tag in skippedTags) return
        if (tag == "br") {
            builder.append('\n')
            return
        }
        val style = when (tag) {
            "strong", "b" -> SpanStyle(fontWeight = FontWeight.Bold)
            "em", "i", "cite", "dfn", "var" -> SpanStyle(fontStyle = FontStyle.Italic)
            "code", "kbd", "samp", "tt" -> styles.code
            "s", "del", "strike" -> SpanStyle(textDecoration = TextDecoration.LineThrough)
            "u", "ins" -> SpanStyle(textDecoration = TextDecoration.Underline)
            "sup" -> SpanStyle(baselineShift = BaselineShift.Superscript, fontSize = 0.75.em)
            "sub" -> SpanStyle(baselineShift = BaselineShift.Subscript, fontSize = 0.75.em)
            "mark" -> SpanStyle(background = Color(0x66FFEB3B))
            else -> null
        }
        val href = if (tag == "a") element.absUrl("href").ifEmpty { element.attr("href") }.trim() else ""
        val linkStart = builder.length
        if (style != null) builder.pushStyle(style)
        element.childNodes().forEach { child ->
            when (child) {
                is TextNode -> builder.appendText(child)
                is Element -> inline(child, builder)
            }
        }
        if (style != null) builder.pop()
        if (href.isNotEmpty() && builder.length > linkStart) {
            builder.addLink(LinkAnnotation.Url(href, TextLinkStyles(styles.link)), linkStart, builder.length)
        }
    }

    private fun Element.hasBlockContent(): Boolean =
        children().any { it.normalName() in blockTags || it.normalName() == "img" || it.hasBlockContent() }

    private fun AnnotatedString.Builder.appendText(node: TextNode) {
        val text = node.wholeText.replace(whitespace, " ")
        if (text.isEmpty()) return
        if (text.startsWith(' ') && (length == 0 || toAnnotatedString().text.last().isWhitespace())) {
            append(text.trimStart())
        } else {
            append(text)
        }
    }

    private fun AnnotatedString.trimmed(): AnnotatedString {
        val start = text.indexOfFirst { !it.isWhitespace() }
        if (start < 0) return AnnotatedString("")
        val end = text.indexOfLast { !it.isWhitespace() } + 1
        return subSequence(start, end)
    }

    private companion object {
        val whitespace = Regex("[ \\t\\n\\r\\u000C]+")
    }
}

@Composable
fun PostContent(html: String, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    val styles = remember(colors) {
        ContentStyles(
            link = SpanStyle(color = colors.primary, textDecoration = TextDecoration.Underline),
            code = SpanStyle(fontFamily = FontFamily.Monospace, background = colors.surfaceVariant),
        )
    }
    val blocks = remember(html, styles) { parsePostContent(html, styles) }
    if (blocks.isEmpty()) {
        Text("This post has no content.", modifier, style = MaterialTheme.typography.bodyLarge)
    } else {
        ContentBlocks(blocks, modifier)
    }
}

@Composable
private fun ContentBlocks(blocks: List<ContentBlock>, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        blocks.forEach { ContentBlockView(it) }
    }
}

@Composable
private fun ContentBlockView(block: ContentBlock) {
    when (block) {
        is ContentBlock.Paragraph -> Text(block.text, Modifier.fillMaxWidth(), style = block.role.textStyle(), textAlign = block.role.align())
        is ContentBlock.Quote -> {
            val bar = MaterialTheme.colorScheme.outline
            ContentBlocks(
                block.blocks,
                Modifier
                    .fillMaxWidth()
                    .drawBehind { drawRect(bar, size = Size(4.dp.toPx(), size.height)) }
                    .padding(start = 16.dp),
            )
        }
        is ContentBlock.Code -> Surface(
            Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(8.dp),
            color = MaterialTheme.colorScheme.surfaceVariant,
        ) {
            Text(
                block.text,
                Modifier.horizontalScroll(rememberScrollState()).padding(12.dp),
                style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                softWrap = false,
            )
        }
        is ContentBlock.Bullets -> Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            block.items.forEachIndexed { index, item ->
                Row {
                    Text(
                        if (block.ordered) "${block.start + index}." else "\u2022",
                        Modifier.widthIn(min = 24.dp).padding(end = 8.dp),
                        style = MaterialTheme.typography.bodyLarge,
                    )
                    ContentBlocks(item)
                }
            }
        }
        is ContentBlock.Image -> SubcomposeAsyncImage(
            model = block.url,
            contentDescription = null,
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(4.dp))
                .clearAndSetSemantics {
                    contentDescription = block.alt.ifEmpty { "Image" }
                    role = Role.Image
                },
            contentScale = ContentScale.FillWidth,
            loading = { ImagePlaceholder(null) },
            error = { ImagePlaceholder(block.alt.ifEmpty { "Image couldn't be loaded" }) },
        )
        ContentBlock.Separator -> HorizontalDivider(Modifier.padding(vertical = 8.dp))
    }
}

@Composable
private fun ImagePlaceholder(label: String?) {
    Box(
        Modifier.fillMaxWidth().heightIn(min = 160.dp).background(MaterialTheme.colorScheme.surfaceVariant),
    ) {
        if (label != null) {
            Text(
                label,
                Modifier.padding(16.dp),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun TextRole.textStyle(): TextStyle {
    val type = MaterialTheme.typography
    return when (this) {
        TextRole.Body -> type.bodyLarge
        TextRole.Caption -> type.bodySmall.copy(color = MaterialTheme.colorScheme.onSurfaceVariant)
        TextRole.Citation -> type.bodyMedium.copy(color = MaterialTheme.colorScheme.onSurfaceVariant)
        is TextRole.Heading -> when (level) {
            1 -> type.headlineSmall
            2 -> type.titleLarge
            3 -> type.titleMedium
            else -> type.titleSmall
        }.copy(fontWeight = FontWeight.Bold)
    }
}

private fun TextRole.align(): TextAlign = if (this == TextRole.Caption) TextAlign.Center else TextAlign.Start
