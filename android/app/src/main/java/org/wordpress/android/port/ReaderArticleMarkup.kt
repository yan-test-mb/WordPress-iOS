package org.wordpress.android.port

import java.util.UUID
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.jsoup.Jsoup
import org.jsoup.nodes.Element

internal class ReaderArticleExtras(post: ReaderPost, related: List<ReaderRelatedPost>) {
    private val linkRoot = "https://reader.invalid/${UUID.randomUUID()}/"
    val tags = post.tags.mapIndexed { index, tag -> "${linkRoot}tags/$index" to tag.slug }.toMap()
    val posts = related.mapIndexed { index, item -> "${linkRoot}posts/$index" to item.post }.toMap()
    val html = Element("footer").apply {
        if (post.tags.isNotEmpty()) {
            val tagSection = appendElement("section").attr("aria-label", "Article tags")
            val visibleCount = 3
            val overflow = if (post.tags.size > visibleCount) {
                Element("details").addClass("reader-tag-overflow").also {
                    val summary = it.appendElement("summary").addClass("reader-tag")
                    summary.appendElement("span").addClass("reader-tag-show").text("+${post.tags.size - visibleCount}")
                    summary.appendElement("span").addClass("reader-tag-hide").text("Hide")
                }
            } else null
            post.tags.forEachIndexed { index, tag ->
                val container = if (index >= visibleCount) checkNotNull(overflow) else tagSection
                container.appendElement("a").addClass("reader-tag").attr("href", "${linkRoot}tags/$index").text(tag.title)
            }
            overflow?.let(tagSection::appendChild)
        }
        val links = related.mapIndexed { index, item -> index to item }
        for ((kind, items) in links.groupBy { it.second.kind }) {
            val section = appendElement("section")
            when (kind) {
                ReaderRelatedPost.Kind.Local -> section.appendElement("h2").text(
                    "More from ${Jsoup.parse(post.siteNameHtml).text().ifBlank { "this site" }}",
                )
                ReaderRelatedPost.Kind.Global -> section.appendElement("h2").text("More on WordPress.com")
                ReaderRelatedPost.Kind.Unknown -> Unit
            }
            for ((index, item) in items) {
                val relatedPost = item.post
                val card = section.appendElement("a").addClass("reader-related").attr("href", "${linkRoot}posts/$index")
                val image = relatedPost.image.toHttpUrlOrNull()?.takeIf {
                    it.isHttps && it.username.isEmpty() && it.password.isEmpty()
                }
                if (image != null) card.appendElement("img").attr("src", image.toString()).attr("alt", "")
                card.appendElement("strong").text(Jsoup.parse(relatedPost.titleHtml).text().ifBlank { "Untitled article" })
                val excerpt = Jsoup.parse(relatedPost.excerptHtml).text()
                if (excerpt.isNotBlank()) card.appendElement("p").text(excerpt)
            }
        }
    }.outerHtml()
}

internal fun articleMarkupWithMediaLinks(html: String, original: String): String {
    val base = original.toHttpUrlOrNull()?.takeIf { it.username.isEmpty() && it.password.isEmpty() }
    val document = Jsoup.parseBodyFragment(html)
    for (media in document.select("iframe, video, embed, object")) {
        val attribute = if (media.normalName() == "object") "data" else "src"
        val sources = listOf(media.attr(attribute)) + media.select("source[src]").map { it.attr("src") }
        val target = sources.asSequence().map(String::trim).filter(String::isNotEmpty)
            .mapNotNull { source -> source.toHttpUrlOrNull() ?: base?.resolve(source) }
            .firstOrNull { it.username.isEmpty() && it.password.isEmpty() }
        val fallback = Element("p")
        when {
            target != null -> fallback.appendElement("a").attr("href", target.toString()).text("Open embedded media")
            base != null -> fallback.appendElement("a").attr("href", base.toString()).text("Open media on the original site")
            else -> fallback.text("Embedded media is unavailable.")
        }
        media.replaceWith(fallback)
    }
    return document.body().html()
}
