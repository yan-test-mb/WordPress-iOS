package org.wordpress.android.port

import java.io.IOException
import java.time.OffsetDateTime
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup

internal sealed interface ReaderFeed {
    data object Discover : ReaderFeed
    data class DiscoverStream(val channel: ReaderDiscoverChannel) : ReaderFeed
    data object Following : ReaderFeed
    data object Liked : ReaderFeed
    data object Saved : ReaderFeed
    data object TagPicker : ReaderFeed
    data class Tag(val slug: String) : ReaderFeed
    data object SearchPicker : ReaderFeed
    data class Search(val query: String, val sites: Boolean) : ReaderFeed
    data class Site(val site: ReaderSite) : ReaderFeed
    data object Subscriptions : ReaderFeed
    data object Lists : ReaderFeed
    data object Interests : ReaderFeed
    data class ListStream(val list: ReaderList) : ReaderFeed

    val requiresAccount: Boolean get() = this == Following || this == Liked || this == Saved ||
        this == Subscriptions || this == Lists || this is ListStream || this == Interests

    val tagSlug: String? get() = when (this) {
        is Tag -> slug
        DiscoverStream(ReaderDiscoverChannel.DailyPrompts) -> "dailyprompt"
        else -> null
    }
}

internal enum class ReaderDiscoverChannel(val label: String) {
    FreshlyPressed("Freshly Pressed"),
    Latest("Latest"),
    FirstPosts("First Posts"),
    DailyPrompts("Daily Prompts"),
}

internal sealed interface ReaderSaveKey {
    data class Site(val siteId: Long, val postId: Long) : ReaderSaveKey
    data class Item(val id: Long) : ReaderSaveKey
    data class Url(val url: String) : ReaderSaveKey

    fun toJson(): JSONObject = when (this) {
        is Site -> JSONObject().put("blog_id", siteId).put("post_id", postId)
        is Item -> JSONObject().put("feed_item_id", id)
        is Url -> JSONObject().put("url", url)
    }

    companion object {
        fun fromJson(json: JSONObject): ReaderSaveKey? {
            val site = json.optLong("blog_id")
            val post = json.optLong("post_id")
            val item = json.optLong("feed_item_id")
            return when {
                item > 0 -> Item(item)
                site > 0 && post > 0 -> Site(site, post)
                else -> json.string("url").takeIf(String::isNotBlank)?.let(::Url)
            }
        }
    }
}

internal data class ReaderPost(
    val id: Long,
    val siteId: Long,
    val feedId: Long,
    val feedItemId: Long,
    val titleHtml: String,
    val siteNameHtml: String,
    val authorNameHtml: String,
    val publishedAt: OffsetDateTime?,
    val excerptHtml: String,
    val contentHtml: String,
    val image: String,
    val url: String,
    val feedUrl: String,
    val isExternal: Boolean,
    val isPrivate: Boolean,
    val useExcerpt: Boolean,
    val likesEnabled: Boolean,
    val liked: Boolean,
    val likeCount: Int,
    val following: Boolean,
    val commentCount: Int,
    val commentsOpen: Boolean,
    val siteIcon: String,
    val authorAvatar: String,
    val tags: List<ReaderTag> = emptyList(),
    val authorId: Long = 0,
    val isJetpack: Boolean = false,
) {
    val key: String get() = when (val save = saveKey) {
        is ReaderSaveKey.Site -> "site:${save.siteId}:${save.postId}"
        is ReaderSaveKey.Item -> "feed:${save.id}"
        is ReaderSaveKey.Url -> "url:${save.url}"
    }
    val saveKey: ReaderSaveKey get() = when {
        !isExternal -> ReaderSaveKey.Site(siteId, id)
        feedItemId > 0 -> ReaderSaveKey.Item(feedItemId)
        feedId > 0 -> ReaderSaveKey.Item(id)
        else -> ReaderSaveKey.Url(url)
    }
    val canLike: Boolean get() = !isExternal && siteId > 0 && likesEnabled
    val canFollow: Boolean get() = if (isExternal) feedUrl.isNotBlank() else siteId > 0
    val canReadComments: Boolean get() = !isExternal && siteId > 0 && (commentsOpen || commentCount > 0)
    val canBlockAuthor: Boolean get() = !isExternal && !isJetpack && authorId > 0
    val readerSite: ReaderSite? get() = when {
        isExternal && feedId > 0 -> ReaderSite(0, feedId, siteNameHtml)
        !isExternal && siteId > 0 -> ReaderSite(siteId, 0, siteNameHtml)
        else -> null
    }
    val articleHtml: String get() = if (useExcerpt) excerptHtml else contentHtml.ifBlank { excerptHtml }

    fun withDetail(detail: ReaderPost): ReaderPost = detail.copy(
        contentHtml = detail.contentHtml.ifBlank { contentHtml },
        excerptHtml = detail.excerptHtml.ifBlank { excerptHtml },
        publishedAt = detail.publishedAt ?: publishedAt,
        siteIcon = detail.siteIcon.ifBlank { siteIcon },
        authorAvatar = detail.authorAvatar.ifBlank { authorAvatar },
        authorId = detail.authorId.takeIf { it > 0 } ?: authorId,
        isJetpack = isJetpack || detail.isJetpack,
        tags = detail.tags.ifEmpty { tags },
        useExcerpt = useExcerpt || detail.useExcerpt,
    )

    fun toJson() = JSONObject()
        .put("ID", id)
        .put("site_ID", siteId)
        .put("feed_ID", feedId)
        .put("feed_item_ID", feedItemId)
        .put("title", titleHtml)
        .put("site_name", siteNameHtml)
        .put("author", JSONObject().put("ID", authorId).put("name", authorNameHtml).put("avatar_URL", authorAvatar))
        .put("site_icon", JSONObject().put("img", siteIcon))
        .put("date", publishedAt?.toString())
        .put("excerpt", excerptHtml)
        .put("content", contentHtml)
        .put("featured_image", image)
        .put("URL", url)
        .put("feed_URL", feedUrl)
        .put("is_external", isExternal)
        .put("is_jetpack", isJetpack)
        .put("site_is_private", isPrivate)
        .put("use_excerpt", useExcerpt)
        .put("likes_enabled", likesEnabled)
        .put("i_like", liked)
        .put("like_count", likeCount)
        .put("is_following", following)
        .put("tags", JSONObject().apply {
            tags.forEach { put(it.title, JSONObject().put("slug", it.slug)) }
        })
        .put("discussion", JSONObject().put("comment_count", commentCount).put("comments_open", commentsOpen))

    companion object {
        fun fromJson(post: JSONObject): ReaderPost? {
            val id = post.optLong("ID")
            val siteId = post.optLong("site_ID")
            val feedId = post.optLong("feed_ID")
            val feedItemId = post.optLong("feed_item_ID")
            val url = post.string("URL")
            if (id <= 0 || (siteId <= 0 && feedId <= 0 && feedItemId <= 0 && url.isBlank())) return null
            return ReaderPost(
                id = id,
                siteId = siteId,
                feedId = feedId,
                feedItemId = feedItemId,
                titleHtml = post.string("title"),
                siteNameHtml = post.string("site_name").ifBlank { url.toHttpUrlOrNull()?.host.orEmpty() },
                authorNameHtml = post.optJSONObject("author")?.string("name").orEmpty(),
                publishedAt = post.string("date").takeIf(String::isNotBlank)?.let {
                    runCatching { OffsetDateTime.parse(it) }.getOrNull()
                },
                excerptHtml = post.string("excerpt"),
                contentHtml = post.string("content"),
                image = post.string("featured_image").ifBlank {
                    post.optJSONObject("post_thumbnail")?.string("URL").orEmpty()
                },
                url = url,
                feedUrl = post.string("feed_URL").ifBlank { post.string("site_URL") },
                isExternal = post.flag("is_external") || siteId <= 0,
                isPrivate = post.flag("site_is_private") || post.flag("has_password"),
                useExcerpt = post.flag("use_excerpt"),
                likesEnabled = post.flag("likes_enabled"),
                liked = post.flag("i_like"),
                likeCount = post.optInt("like_count").coerceAtLeast(0),
                following = post.flag("is_following"),
                commentCount = post.optJSONObject("discussion")?.optInt("comment_count") ?: 0,
                commentsOpen = post.optJSONObject("discussion")?.flag("comments_open") == true,
                siteIcon = post.optJSONObject("site_icon")?.string("img").orEmpty().ifBlank {
                    post.optJSONObject("meta")?.optJSONObject("data")?.optJSONObject("site")
                        ?.optJSONObject("icon")?.string("img").orEmpty()
                },
                authorAvatar = post.optJSONObject("author")?.string("avatar_URL").orEmpty(),
                authorId = post.optJSONObject("author")?.optLong("ID") ?: 0,
                isJetpack = post.flag("is_jetpack"),
                tags = post.optJSONObject("tags")?.let { tags ->
                    tags.keys().asSequence().mapNotNull { name ->
                        tags.optJSONObject(name)?.string("slug")?.takeIf(String::isNotBlank)?.let { ReaderTag(it, name) }
                    }.distinctBy(ReaderTag::slug).toList()
                }.orEmpty(),
            )
        }
    }
}

internal data class ReaderSite(val blogId: Long, val feedId: Long, val title: String) {
    val path: String get() = if (blogId > 0) "rest/v1.2/read/sites/$blogId/posts"
        else "rest/v1.2/read/feed/$feedId/posts"

    companion object {
        fun fromSearch(json: JSONObject): ReaderSite? {
            val data = json.optJSONObject("meta")?.optJSONObject("data")
            val site = data?.optJSONObject("site")
            val feed = data?.optJSONObject("feed")
            val blogId = site?.optLong("ID")?.takeIf { it > 0 }
                ?: feed?.optLong("blog_ID")?.takeIf { it > 0 } ?: json.optLong("blog_ID")
            val feedId = feed?.optLong("feed_ID")?.takeIf { it > 0 } ?: json.optLong("feed_ID")
            if (blogId <= 0 && feedId <= 0) return null
            val title = site?.string("name").orEmpty().ifBlank { feed?.string("name").orEmpty() }
                .ifBlank { json.string("name") }.ifBlank { feed?.string("title").orEmpty() }
                .ifBlank { json.string("title") }.ifBlank { feed?.string("URL").orEmpty() }.ifBlank { json.string("URL") }
            return ReaderSite(blogId, feedId, title)
        }
    }
}

internal data class ReaderList(val owner: String, val slug: String, val title: String)

internal data class ReaderPage(
    val posts: List<ReaderPost>,
    val next: String?,
    val sites: List<ReaderSite> = emptyList(),
    val lists: List<ReaderList> = emptyList(),
    val interests: List<ReaderTag> = emptyList(),
)

internal data class ReaderTag(val slug: String, val title: String)
internal data class ReaderComment(val author: String, val html: String, val id: Long = 0, val parentId: Long = 0)
internal data class ReaderComments(val items: List<ReaderComment>, val found: Int, val hasMore: Boolean = false)

internal fun List<ReaderComment>.threadDepths(): List<Int> {
    val parents = filter { it.id > 0 }.associate { it.id to it.parentId }
    return map { comment ->
        val seen = mutableSetOf(comment.id)
        var parent = comment.parentId
        var depth = 0
        while (parent > 0 && seen.add(parent)) {
            depth++
            parent = parents[parent] ?: break
        }
        depth
    }
}
internal data class ReaderRelatedPost(val post: ReaderPost, val kind: Kind) {
    enum class Kind { Local, Global, Unknown }
}

internal class ReaderApi(
    client: OkHttpClient = OkHttpClient(),
    private val root: HttpUrl = "https://public-api.wordpress.com/".toHttpUrl(),
) {
    private val client = client.newBuilder().followRedirects(false).followSslRedirects(false).build()

    fun page(feed: ReaderFeed, token: String?, cursor: String? = null): ReaderPage {
        if (feed.requiresAccount && token.isNullOrBlank()) throw ReaderSignInRequired()
        if (feed == ReaderFeed.Interests) {
            val interests = call(root.newBuilder().addPathSegments("wpcom/v2/read/interests").build(), token)
                .getJSONArray("interests").readerObjects()
                .map { ReaderTag(it.string("slug"), it.string("title")) }
                .filter { it.slug.isNotBlank() }.distinctBy(ReaderTag::slug)
            return ReaderPage(emptyList(), null, interests = interests)
        }
        if (feed == ReaderFeed.Lists) {
            val subscribed = subscribedTopics(checkNotNull(token))
            val lists = subscribed.keys().asSequence().mapNotNull { subscribed.optJSONObject(it) }
                .filter { it.string("type") == "list" }
                .map { ReaderList(it.string("owner"), it.string("slug"), it.string("title")) }
                .filter { it.owner.isNotBlank() && it.slug.isNotBlank() }
                .sortedBy { it.title.lowercase() }.toList()
            return ReaderPage(emptyList(), null, lists = lists)
        }
        val channel = (feed as? ReaderFeed.DiscoverStream)?.channel
        val cardsFeed = feed == ReaderFeed.Discover || channel == ReaderDiscoverChannel.Latest ||
            channel == ReaderDiscoverChannel.FirstPosts
        val tagSlug = feed.tagSlug
        val (path, tag) = when (feed) {
            ReaderFeed.Discover -> "wpcom/v2/read/streams/discover" to null
            ReaderFeed.Following -> "rest/v1.2/read/following" to null
            ReaderFeed.Liked -> "rest/v1.2/read/liked" to null
            is ReaderFeed.Tag -> "rest/v1.2/read/tags" to tagSlug
            ReaderFeed.Saved -> "rest/v1.2/read/saved" to null
            is ReaderFeed.Search -> (if (feed.sites) "rest/v1.1/read/feed" else "rest/v1.2/read/search") to null
            is ReaderFeed.Site -> feed.site.path to null
            ReaderFeed.Subscriptions -> "rest/v1.2/read/following/mine" to null
            is ReaderFeed.ListStream -> "rest/v1.2/read/list" to null
            is ReaderFeed.DiscoverStream -> when (feed.channel) {
                ReaderDiscoverChannel.FreshlyPressed -> "rest/v1.2/freshly-pressed" to null
                ReaderDiscoverChannel.Latest -> "wpcom/v2/read/streams/discover" to null
                ReaderDiscoverChannel.FirstPosts -> "wpcom/v2/read/streams/first-posts" to null
                ReaderDiscoverChannel.DailyPrompts -> "rest/v1.2/read/tags" to tagSlug
            }
            ReaderFeed.TagPicker, ReaderFeed.SearchPicker, ReaderFeed.Lists, ReaderFeed.Interests ->
                error("No Reader stream selected.")
        }
        val url = root.newBuilder().addPathSegments(path).apply {
            if (tag != null) addPathSegment(tag).addPathSegment("posts")
            if (feed is ReaderFeed.ListStream) {
                addPathSegment(feed.list.owner).addPathSegment(feed.list.slug).addPathSegment("posts")
            }
            if (feed is ReaderFeed.Search) {
                addQueryParameter("q", feed.query)
                if (feed.sites) {
                    addQueryParameter("exclude_followed", "false")
                    addQueryParameter("sort", "relevance")
                    addQueryParameter("meta", "site,feed")
                }
            }
            if (cardsFeed) {
                addQueryParameter("count", PAGE_SIZE.toString())
                if (channel != null) addQueryParameter("sort", "date")
                if (cursor != null) addQueryParameter("page_handle", cursor)
            } else {
                addQueryParameter("number", PAGE_SIZE.toString())
                if (feed == ReaderFeed.Subscriptions) {
                    addQueryParameter("meta", "site,feed")
                    addQueryParameter("page", cursor ?: "1")
                } else if (tag != null) {
                    if (cursor != null) addQueryParameter("before", cursor)
                } else if (feed == ReaderFeed.Saved) {
                    if (cursor != null) addQueryParameter("page_handle", cursor)
                } else {
                    addQueryParameter("offset", cursor ?: "0")
                }
            }
        }.build()
        val response = call(url, token)
        if (feed == ReaderFeed.Subscriptions) {
            val sites = response.getJSONArray("subscriptions").readerObjects().mapNotNull(ReaderSite::fromSearch)
            val page = cursor?.toIntOrNull() ?: 1
            val more = page * PAGE_SIZE < response.optInt("total_subscriptions")
            return ReaderPage(emptyList(), (page + 1).toString().takeIf { more }, sites)
        }
        if (feed is ReaderFeed.Search && feed.sites) {
            val sites = response.getJSONArray("feeds").readerObjects().mapNotNull(ReaderSite::fromSearch)
            val nextOffset = (cursor?.toIntOrNull() ?: 0) + PAGE_SIZE
            return ReaderPage(emptyList(), nextOffset.toString().takeIf { nextOffset < response.optInt("total") }, sites)
        }
        if (cardsFeed) {
            val cards = response.getJSONArray("cards").readerObjects()
            val posts = cards.filter { it.string("type") == "post" }
                .mapNotNull { it.optJSONObject("data")?.let(ReaderPost::fromJson) }
            return ReaderPage(posts, response.string("next_page_handle").takeIf { it.isNotBlank() && it != cursor })
        }
        val raw = if (feed == ReaderFeed.Saved && response.isNull("posts")) emptyList()
            else response.getJSONArray("posts").readerObjects()
        val next = if (feed == ReaderFeed.Saved) {
            response.string("next_page_handle").takeIf { it.isNotBlank() && it != cursor }
        } else if (raw.size < PAGE_SIZE) null else if (tag != null) {
            raw.last().string("tagged_on").ifBlank { raw.last().string("date") }
                .takeIf { it.isNotBlank() && it != cursor }
        } else {
            ((cursor?.toIntOrNull() ?: 0) + raw.size).toString()
        }
        return ReaderPage(raw.mapNotNull(ReaderPost::fromJson), next)
    }

    fun detail(post: ReaderPost, token: String?): ReaderPost {
        val source = if (post.isExternal) "feed" else "sites"
        val id = if (post.isExternal) post.feedId else post.siteId
        val postId = if (post.isExternal && post.feedItemId > 0) post.feedItemId else post.id
        if (id <= 0) return post
        val url = root.newBuilder()
            .addPathSegments("rest/v1.2/read/$source/$id/posts/$postId/")
            .addQueryParameter("meta", "site")
            .build()
        return ReaderPost.fromJson(call(url, token)) ?: throw IOException("Invalid Reader article")
    }

    fun setLiked(post: ReaderPost, liked: Boolean, token: String) {
        require(post.canLike)
        val suffix = if (liked) "new" else "mine/delete"
        call(root.newBuilder().addPathSegments("rest/v1.1/sites/${post.siteId}/posts/${post.id}/likes/$suffix").build(), token, "")
    }

    fun comments(post: ReaderPost, token: String?, page: Int): ReaderComments {
        require(post.canReadComments)
        val url = commentUrl(post).addQueryParameter("order", "ASC").addQueryParameter("force", "wpcom")
            .addQueryParameter("hierarchical", "1")
            .addQueryParameter("page", page.toString()).addQueryParameter("number", PAGE_SIZE.toString()).build()
        val response = call(url, token)
        val comments = response.getJSONArray("comments").readerObjects().map {
            ReaderComment(it.optJSONObject("author")?.string("name").orEmpty(), it.string("content"),
                it.optLong("ID"), it.optJSONObject("parent")?.optLong("ID") ?: it.optLong("parent"))
        }
        return ReaderComments(comments, response.optInt("found"), hasMore = comments.count { it.parentId == 0L } >= PAGE_SIZE)
    }

    fun addComment(post: ReaderPost, token: String, content: String, parentId: Long? = null) {
        require(post.canReadComments && post.commentsOpen && content.isNotBlank())
        require(parentId == null || parentId > 0)
        val target = if (parentId == null) commentUrl(post) else root.newBuilder()
            .addPathSegments("rest/v1.1/sites/${post.siteId}/comments/$parentId/replies")
        val form = FormBody.Builder().add("content", content)
        if (parentId != null) form.add("context", "edit")
        call(target.addPathSegment("new").build(), token, form.build())
    }

    private fun commentUrl(post: ReaderPost) =
        root.newBuilder().addPathSegments("rest/v1.1/sites/${post.siteId}/posts/${post.id}/replies")

    fun relatedPosts(post: ReaderPost, token: String?): List<ReaderRelatedPost> {
        if (post.isExternal || post.siteId <= 0) return emptyList()
        val url = root.newBuilder().addPathSegments("rest/v1.2/read/site/${post.siteId}/post/${post.id}/related")
            .addQueryParameter("size_local", "2").addQueryParameter("size_global", "2").build()
        return call(url, token).getJSONArray("posts").readerObjects().mapNotNull { json ->
            val related = ReaderPost.fromJson(json) ?: return@mapNotNull null
            val media = json.optJSONObject("featured_media")
            val image = related.image.ifBlank { media?.takeIf { it.string("type") == "image" }?.string("uri").orEmpty() }
                .takeIf { it.toHttpUrlOrNull()?.isHttps == true }.orEmpty()
            if (related.key == post.key || image.isBlank() && Jsoup.parse(related.excerptHtml).text().isBlank()) return@mapNotNull null
            val algorithm = json.optJSONObject("railcar")?.string("fetch_algo").orEmpty()
            val kind = when {
                "local" in algorithm -> ReaderRelatedPost.Kind.Local
                "global" in algorithm -> ReaderRelatedPost.Kind.Global
                else -> ReaderRelatedPost.Kind.Unknown
            }
            ReaderRelatedPost(related.copy(image = image), kind)
        }.distinctBy { it.post.key }.sortedBy { it.kind }
    }

    fun setFollowing(post: ReaderPost, following: Boolean, token: String) {
        require(post.canFollow)
        val suffix = if (following) "new" else "mine/delete"
        if (post.isExternal) {
            val path = if (following) "new" else "delete"
            val response = call(root.newBuilder().addPathSegments("rest/v1.1/read/following/mine/$path").build(), token,
                FormBody.Builder().add("url", post.feedUrl).build())
            if (response.optBoolean("subscribed", !following) != following) throw IOException("Reader subscription failed")
        } else {
            call(root.newBuilder().addPathSegments("rest/v1.1/sites/${post.siteId}/follows/$suffix").build(), token, "")
        }
    }

    fun accountId(token: String): Long =
        call(root.newBuilder().addPathSegments("rest/v1.1/me").addQueryParameter("fields", "ID").build(), token)
            .getLong("ID").also { require(it > 0) }

    fun blockSite(siteId: Long, token: String) {
        require(siteId > 0)
        val url = root.newBuilder().addPathSegments("rest/v1.1/me/block/sites/$siteId/new").build()
        if (!call(url, token, "").flag("success")) throw IOException("Reader site block failed")
    }

    fun savedKeys(token: String): Set<ReaderSaveKey> =
        call(root.newBuilder().addPathSegments("wpcom/v2/read/saved/keys").build(), token)
            .getJSONArray("keys").readerObjects().mapNotNull(ReaderSaveKey::fromJson).toSet()

    fun followedTags(token: String): List<ReaderTag> {
        val subscribed = subscribedTopics(token)
        return subscribed.keys().asSequence().mapNotNull { subscribed.optJSONObject(it) }
            .filter { it.string("type") == "tag" }
            .map { ReaderTag(it.string("slug"), it.string("title")) }
            .filter { it.slug.isNotBlank() }.distinctBy(ReaderTag::slug).sortedBy { it.title.lowercase() }.toList()
    }

    private fun subscribedTopics(token: String): JSONObject =
        call(root.newBuilder().addPathSegments("rest/v1.3/read/menu").build(), token)
            .optJSONObject("subscribed") ?: JSONObject()

    fun setTagFollowed(slug: String, follow: Boolean, token: String) {
        val action = if (follow) "new" else "delete"
        val result = call(root.newBuilder().addPathSegments("rest/v1.1/read/tags").addPathSegment(slug)
            .addPathSegments("mine/$action").build(), token, "")
        if (result.optLong(if (follow) "added_tag" else "removed_tag") <= 0) {
            throw IOException("Reader tag update failed")
        }
    }

    fun setSaved(key: ReaderSaveKey, saved: Boolean, token: String): ReaderSaveKey {
        val action = if (saved) "new" else "delete"
        val body = key.toJson().put("source", "android").toString().toRequestBody(JSON)
        val result = call(root.newBuilder().addPathSegments("wpcom/v2/read/saved/$action").build(), token, body)
        if (result.optBoolean("saved", !saved) != saved) throw IOException("Reader save failed")
        return ReaderSaveKey.fromJson(result.getJSONObject("key")) ?: throw IOException("Invalid Reader save key")
    }

    private fun call(url: HttpUrl, token: String?, body: String): JSONObject = call(url, token, body.toRequestBody())

    private fun call(url: HttpUrl, token: String?, body: RequestBody? = null): JSONObject {
        val request = Request.Builder().url(url).header("Accept", "application/json").apply {
            if (!token.isNullOrBlank()) header("Authorization", "Bearer $token")
            if (body != null) post(body)
        }.build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                val error = if (response.code == 403 || response.code == 404) {
                    runCatching { JSONObject(response.peekBody(2048).string()).string("error") }.getOrNull()
                } else null
                if (response.code == 401 || response.code == 403 && error == "authorization_required") {
                    throw ReaderSignInRequired()
                }
                if (response.code == 404 && error == "invalid_tag") throw ReaderTagNotFound()
                throw ReaderHttpFailure(response.code)
            }
            return JSONObject(response.body?.string().orEmpty())
        }
    }

    companion object {
        private const val PAGE_SIZE = 20
        private val JSON = "application/json; charset=utf-8".toMediaType()
    }
}

internal class ReaderSignInRequired : IOException("Sign in to WordPress.com to use this feature.")
internal class ReaderTagNotFound : IOException("Tag not found. Try a different tag.")
internal class ReaderHttpFailure(code: Int) : IOException("Reader request failed ($code)")

private fun JSONObject.string(key: String): String = if (isNull(key)) "" else optString(key)

internal fun JSONArray.readerObjects(): List<JSONObject> = (0 until length()).mapNotNull(::optJSONObject)

private fun JSONObject.flag(key: String): Boolean = when (val value = opt(key)) {
    is Number -> value.toInt() != 0
    else -> optBoolean(key)
}
