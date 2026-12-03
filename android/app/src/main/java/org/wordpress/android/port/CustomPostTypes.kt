package org.wordpress.android.port

import org.json.JSONObject

data class CustomPostType internal constructor(
    val slug: String,
    val name: String,
    internal val restBase: String,
    internal val restNamespace: String,
    internal val features: Set<String>,
    internal val singularName: String? = null,
)

internal fun CustomPostType?.supports(feature: String): Boolean = this == null || feature in features

internal fun Post.matchesCustomAuthor(authorId: Long?): Boolean =
    authorId == null || this.authorId == authorId || (id < 0 && this.authorId == null)

enum class CustomPostFilter(internal val label: Int, internal val statuses: String) {
    All(R.string.custom_posts_filter_all, "any"),
    Published(R.string.custom_posts_filter_published, "publish,private"),
    Drafts(R.string.custom_posts_filter_drafts, "draft,pending"),
    Scheduled(R.string.custom_posts_filter_scheduled, "future"),
    Trash(R.string.custom_posts_filter_trash, "trash");

    internal fun matches(post: Post): Boolean = this == All || post.status in statuses.split(',')
}

private val coreTypes = setOf(
    "post", "page", "attachment", "revision", "nav_menu_item", "custom_css", "customize_changeset",
    "oembed_cache", "user_request", "wp_block", "wp_template", "wp_template_part", "wp_global_styles",
    "wp_navigation", "wp_font_family", "wp_font_face",
)
private val routeSegment = Regex("[a-zA-Z0-9_-]+")

internal fun JSONObject.customPostTypes(): List<CustomPostType> =
    keys().asSequence().mapNotNull { key ->
        val details = optJSONObject(key) ?: return@mapNotNull null
        val slug = details.optString("slug", key)
        val supports = details.optJSONObject("supports") ?: return@mapNotNull null
        val features = supports.keys().asSequence().filter { supports.opt(it) != false && !supports.isNull(it) }.toSet()
        val showUi = !details.has("visibility") || details.optJSONObject("visibility")?.optBoolean("show_ui") == true
        if (slug.isBlank() || slug in coreTypes || !details.optBoolean("viewable") ||
            !showUi || "editor" !in features
        ) return@mapNotNull null

        val restBase = details.optString("rest_base").ifBlank { slug }
        val restNamespace = details.optString("rest_namespace").ifBlank { "wp/v2" }
        if (!routeSegment.matches(restBase) || !restNamespace.split('/').all(routeSegment::matches)) {
            return@mapNotNull null
        }
        val singularName = details.optJSONObject("labels")?.optString("singular_name")?.takeIf(String::isNotBlank)
        CustomPostType(slug, details.optString("name").ifBlank { slug }, restBase, restNamespace, features, singularName)
    }.distinctBy(CustomPostType::slug).sortedBy(CustomPostType::name).toList()
