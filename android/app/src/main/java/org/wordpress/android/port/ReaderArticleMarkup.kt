package org.wordpress.android.port

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.jsoup.Jsoup
import org.jsoup.nodes.Element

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
