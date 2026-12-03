package org.wordpress.android.port

import java.text.NumberFormat
import java.util.Locale
import java.util.UUID
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.jsoup.Jsoup
import org.jsoup.nodes.Element

internal class ReaderArticleExtras(
    post: ReaderPost,
    related: List<ReaderRelatedPost>,
    locale: Locale = Locale.getDefault(),
) {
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
                    val hiddenCount = NumberFormat.getIntegerInstance(locale).format(post.tags.size - visibleCount)
                    summary.appendElement("span").addClass("reader-tag-show").text("+$hiddenCount")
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

internal class ReaderArticleMarkup(html: String, original: String) {
    val html: String
    val photos: Map<String, ReaderPhotoSelection>

    init {
        val base = original.toHttpUrlOrNull()?.takeIf { it.username.isEmpty() && it.password.isEmpty() }
        val document = Jsoup.parseBodyFragment(html)
        replaceBlockedMedia(document.body(), base)
        val galleryBySource = mutableMapOf<HttpUrl, ReaderPhotoSelection>()
        val galleryByImage = mutableMapOf<Element, ReaderPhotoSelection>()
        val assetsBySource = mutableMapOf<HttpUrl, ReaderPhoto>()
        val galleries = document.select(
            "figure.wp-block-gallery, div.wp-block-gallery, figure.wp-block-jetpack-tiled-gallery, " +
                "div.wp-block-jetpack-tiled-gallery, div.tiled-gallery, div.gallery",
        ).toSet()
        for (gallery in galleries) {
            if (gallery.parents().any { it in galleries }) continue
            val images = gallery.select("img[src]").mapNotNull { image ->
                val photo = image.readerPhoto(base) ?: return@mapNotNull null
                val linkedFile = image.closest("a[href]")?.let { base.resolveWebUrl(it.attr("href")) }
                    ?.takeIf { it.isHttps && it != photo.source && it.isPhotoFile() }
                Triple(image, photo.source, linkedFile?.let { ReaderPhoto(it, photo.alt) } ?: photo)
            }
            val pages = images.map { it.third }
            images.forEachIndexed { index, (image, thumbnail, _) ->
                val selection = ReaderPhotoSelection(pages, index)
                galleryByImage[image] = selection
                galleryBySource.putIfAbsent(thumbnail, selection)
            }
        }
        for (image in document.select("img[src]:not(.wp-story-image)")) {
            val photo = image.readerPhoto(base) ?: continue
            assetsBySource.putIfAbsent(photo.source, photo)
            if (image.closest("a[href]") == null) {
                val anchor = Element("a").attr("href", photo.source.toString())
                val element = image.parent()?.takeIf { it.normalName() == "picture" } ?: image
                element.replaceWith(anchor)
                anchor.appendChild(element)
            }
        }
        val linkRoot = "https://reader.invalid/${UUID.randomUUID()}/photos/"
        photos = buildMap {
            for (anchor in document.select("a[href]")) {
                val target = base.resolveWebUrl(anchor.attr("href"))?.takeIf { it.isHttps } ?: continue
                val image = anchor.selectFirst("img")
                val gallery = image?.let(galleryByImage::get)?.takeIf {
                    target.isPhotoFile() || target == base.resolveWebUrl(image.attr("src"))
                }
                val photo = assetsBySource[target] ?: target.takeIf(HttpUrl::isPhotoFile)
                    ?.let { ReaderPhoto(it, image?.attr("alt").orEmpty()) }
                val selection = gallery ?: galleryBySource[target] ?: photo?.let { ReaderPhotoSelection(listOf(it), 0) }
                    ?: continue
                val url = linkRoot + size
                put(url, selection)
                anchor.attr("href", url).removeAttr("download")
            }
        }
        this.html = document.body().html()
    }
}

internal data class ReaderPhotoSelection(val photos: List<ReaderPhoto>, val index: Int)

internal data class ReaderPhoto(
    val source: HttpUrl,
    val alt: String,
    val original: HttpUrl? = null,
    val sizes: List<Pair<Int, HttpUrl>> = emptyList(),
    val aspectRatio: Double = 1.0,
) {
    fun bestSource(maxDimension: Int): HttpUrl {
        val requiredWidth = maxDimension * aspectRatio.coerceAtMost(1.0)
        return (sizes.firstOrNull { it.first >= requiredWidth } ?: sizes.lastOrNull())?.second ?: original ?: source
    }
}

private val photoExtensions = setOf("gif", "jpg", "jpeg", "png", "webp", "avif")

private fun HttpUrl.isPhotoFile(): Boolean = encodedPath.substringAfterLast('.').lowercase() in photoExtensions

private fun Element.readerPhoto(base: HttpUrl?): ReaderPhoto? {
    val source = base.resolveWebUrl(attr("src"))?.takeIf { it.isHttps } ?: return null
    val original = base.resolveWebUrl(attr("data-orig-file"))?.takeIf { it.isHttps }
    val sizes = attr("srcset").split(',').mapNotNull { entry ->
        val parts = entry.trim().split(Regex("\\s+"))
        if (parts.size != 2 || !parts[1].endsWith('w')) return@mapNotNull null
        val width = parts[1].dropLast(1).toIntOrNull()?.takeIf { it > 0 } ?: return@mapNotNull null
        val url = base.resolveWebUrl(parts[0])?.takeIf { it.isHttps } ?: return@mapNotNull null
        width to url
    }.sortedBy { it.first }
    val dimensions = attr("data-orig-size").split(',').mapNotNull { it.trim().toIntOrNull()?.takeIf { size -> size > 0 } }
    val ratio = if (dimensions.size == 2) dimensions[0].toDouble() / dimensions[1] else 1.0
    return ReaderPhoto(source, attr("alt"), original, sizes, ratio)
}

private fun HttpUrl?.resolveWebUrl(value: String): HttpUrl? {
    val url = value.trim().takeIf { it.isNotEmpty() } ?: return null
    return (url.toHttpUrlOrNull() ?: this?.resolve(url))?.takeIf { it.username.isEmpty() && it.password.isEmpty() }
}

private fun replaceBlockedMedia(body: Element, base: HttpUrl?) {
    for (media in body.select("iframe, video, embed, object")) {
        val attribute = if (media.normalName() == "object") "data" else "src"
        val sources = listOf(media.attr(attribute)) + media.select("source[src]").map { it.attr("src") }
        val target = sources.asSequence().map(String::trim).filter(String::isNotEmpty)
            .firstNotNullOfOrNull(base::resolveWebUrl)
        val fallback = Element("p")
        when {
            target != null -> fallback.appendElement("a").attr("href", target.toString()).text("Open embedded media")
            base != null -> fallback.appendElement("a").attr("href", base.toString()).text("Open media on the original site")
            else -> fallback.text("Embedded media is unavailable.")
        }
        media.replaceWith(fallback)
    }
}
