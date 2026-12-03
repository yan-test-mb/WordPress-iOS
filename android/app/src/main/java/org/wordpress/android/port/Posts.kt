package org.wordpress.android.port

import android.content.SharedPreferences
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneOffset
import org.json.JSONArray
import org.json.JSONObject

data class Post(
    val id: Long,
    val title: String,
    val body: String,
    val status: String = "draft",
    val preview: String = body,
    val displayTitle: String = title,
    val isEditable: Boolean = true,
    val dateGmt: Instant? = null,
    val excerpt: String = "",
    val slug: String = "",
    val sticky: Boolean = false,
    val format: String = "standard",
    val commentStatus: String = "open",
    val pingStatus: String = "open",
    val password: String = "",
    val modifiedGmt: Instant? = null,
    val hasOfflineChanges: Boolean = false,
    val siteDate: LocalDateTime? = null,
    val categoryIds: List<Long> = emptyList(),
    val tagIds: List<Long> = emptyList(),
    val authorId: Long? = null,
    val link: String = "",
    val featuredMediaId: Long = 0L,
) {
    val isScheduled: Boolean get() = status == "future"

    internal val siteDateOffset: ZoneOffset?
        get() {
            val localAsUtc = siteDate?.toInstant(ZoneOffset.UTC) ?: return null
            val utc = dateGmt ?: return null
            return (localAsUtc.epochSecond - utc.epochSecond).takeIf { it in -64_800L..64_800L }
                ?.let { ZoneOffset.ofTotalSeconds(it.toInt()) }
        }
}

internal fun List<Post>.withScheduledPostsInOrder(): List<Post> {
    val scheduled = filter(Post::isScheduled)
        .sortedWith(compareBy(nullsLast<Instant>()) { it.dateGmt ?: it.siteDate?.toInstant(ZoneOffset.UTC) })
        .iterator()
    return map { if (it.isScheduled) scheduled.next() else it }
}

data class PostSaveOptions(
    val status: String? = null,
    val dateGmt: Instant? = null,
    val clearDateGmt: Boolean = false,
    val excerpt: String? = null,
    val slug: String? = null,
    val sticky: Boolean? = null,
    val format: String? = null,
    val commentStatus: String? = null,
    val pingStatus: String? = null,
    val password: String? = null,
    val categoryIds: List<Long>? = null,
    val tagIds: List<Long>? = null,
    val authorId: Long? = null,
    val explicitlySticksWithPassword: Boolean = false,
    val featuredMediaId: Long? = null,
)

data class PostPage(val posts: List<Post>, val hasMore: Boolean = false, val canCreatePost: Boolean? = null)

interface Posts {
    val offlineEditsKey: String? get() = null

    fun list(page: Int, search: String = ""): PostPage
    fun open(id: Long): Post
    fun save(previous: Post?, title: String, body: String, status: String?): Post
    fun save(previous: Post?, title: String, body: String, options: PostSaveOptions): Post =
        save(previous, title, body, options.status)
}

class DemoPosts(private val storage: SharedPreferences) : Posts {
    private fun all(): List<Post> {
        val saved = storage.getString("posts", null) ?: return listOf(
            Post(
                id = 2,
                title = "Your first draft",
                body = "<!-- wp:paragraph -->\n<p>This draft is ready to edit with Gutenberg blocks.</p>\n<!-- /wp:paragraph -->\n\n" +
                    "<!-- wp:heading -->\n<h2 class=\"wp-block-heading\">Try adding a block</h2>\n<!-- /wp:heading -->\n\n" +
                    "<!-- wp:list -->\n<ul class=\"wp-block-list\"><!-- wp:list-item -->\n<li>Reorder or transform blocks</li>\n<!-- /wp:list-item -->" +
                    "<!-- wp:list-item -->\n<li>Switch between Visual and Code Editor</li>\n<!-- /wp:list-item --></ul>\n<!-- /wp:list -->",
                excerpt = "A starter draft showcasing the Android block editor.",
                slug = "your-first-draft",
            ),
            Post(
                id = 1,
                title = "Hello, WordPress!",
                body = "<!-- wp:paragraph -->\n<p>This is a sample post. Open it, or create a draft of your own.</p>\n<!-- /wp:paragraph -->\n\n" +
                    "<!-- wp:quote -->\n<blockquote class=\"wp-block-quote\"><p>Code is poetry.</p><cite>WordPress</cite></blockquote>\n<!-- /wp:quote -->",
                status = "publish",
                excerpt = "Welcome to WordPress on Android.",
                slug = "hello-wordpress",
            ),
        )
        val posts = JSONArray(saved)
        return List(posts.length()) { index ->
            val post = posts.getJSONObject(index)
            val dateGmt = post.optString("date_gmt", "").takeIf { it.isNotBlank() }?.let {
                runCatching { Instant.parse(it) }.getOrNull()
            }
            Post(
                id = post.getLong("id"),
                title = post.getString("title"),
                body = post.getString("body"),
                status = post.getString("status"),
                dateGmt = dateGmt,
                excerpt = post.optString("excerpt", ""),
                slug = post.optString("slug", ""),
                sticky = post.optBoolean("sticky", false),
                format = post.optString("format", "standard"),
                commentStatus = post.optString("comment_status", "open"),
                pingStatus = post.optString("ping_status", "open"),
                password = post.optString("password", ""),
                categoryIds = post.optJSONArray("categories").ids(),
                tagIds = post.optJSONArray("tags").ids(),
                authorId = post.optLong("author").takeIf { it > 0 },
                featuredMediaId = post.optLong("featured_media", 0L).coerceAtLeast(0L),
            )
        }
    }

    override fun list(page: Int, search: String): PostPage = PostPage(all().filter { it.matchesSearch(search) })

    override fun open(id: Long): Post = all().first { it.id == id }

    override fun save(previous: Post?, title: String, body: String, status: String?): Post =
        save(previous, title, body, PostSaveOptions(status = status), creationToken = null)

    override fun save(previous: Post?, title: String, body: String, options: PostSaveOptions): Post =
        save(previous, title, body, options, creationToken = null)

    fun createdPostId(token: String): Long? = storage.getLong("created:$token", 0L).takeIf { it != 0L }

    fun create(token: String, title: String, body: String, status: String): Post =
        create(token, title, body, PostSaveOptions(status = status))

    fun create(token: String, title: String, body: String, options: PostSaveOptions): Post =
        save(createdPostId(token)?.let(::open), title, body, options, creationToken = token)

    private fun save(previous: Post?, title: String, body: String, options: PostSaveOptions, creationToken: String?): Post {
        val posts = all()
        val current = previous?.let { original -> posts.first { it.id == original.id } }
        val resolvedStatus = options.status ?: current?.status ?: "draft"
        val resolvedDateGmt = when {
            options.clearDateGmt -> null
            options.dateGmt != null -> options.dateGmt
            resolvedStatus == "publish" && current?.dateGmt?.isAfter(Instant.now()) == true -> null
            else -> current?.dateGmt
        }
        val post = Post(
            id = previous?.id ?: ((posts.maxOfOrNull { it.id } ?: 0) + 1),
            title = if (current != null && title == previous?.title) current.title else title,
            body = if (current != null && body == previous?.body) current.body else body,
            status = resolvedStatus,
            dateGmt = resolvedDateGmt,
            excerpt = options.excerpt ?: current?.excerpt ?: "",
            slug = options.slug ?: current?.slug ?: "",
            sticky = options.sticky ?: current?.sticky ?: false,
            format = options.format ?: current?.format ?: "standard",
            commentStatus = options.commentStatus ?: current?.commentStatus ?: "open",
            pingStatus = options.pingStatus ?: current?.pingStatus ?: "open",
            password = options.password ?: current?.password ?: "",
            categoryIds = options.categoryIds ?: current?.categoryIds.orEmpty(),
            tagIds = options.tagIds ?: current?.tagIds.orEmpty(),
            authorId = options.authorId ?: current?.authorId,
            featuredMediaId = options.featuredMediaId ?: current?.featuredMediaId ?: 0L,
        )
        val saved = JSONArray()
        (listOf(post) + posts.filterNot { it.id == post.id }).forEach {
            saved.put(
                JSONObject()
                    .put("id", it.id)
                    .put("title", it.title)
                    .put("body", it.body)
                    .put("status", it.status)
                    .put("date_gmt", it.dateGmt?.toString().orEmpty())
                    .put("excerpt", it.excerpt)
                    .put("slug", it.slug)
                    .put("sticky", it.sticky)
                    .put("format", it.format)
                    .put("comment_status", it.commentStatus)
                    .put("ping_status", it.pingStatus)
                    .put("password", it.password)
                    .put("categories", JSONArray(it.categoryIds))
                    .put("tags", JSONArray(it.tagIds))
                    .put("author", it.authorId)

                    .put("featured_media", it.featuredMediaId),
            )
        }
        val edit = storage.edit().putString("posts", saved.toString())
        creationToken?.let { edit.putLong("created:$it", post.id) }
        check(edit.commit()) { "Could not save the demo post." }
        return post
    }

    internal val organization: PostOrganization = object : PostOrganization {
        override fun canAssignAuthor(): Boolean = true

        override fun choices(kind: PostChoiceKind): List<PostChoice> {
            val defaults = when (kind) {
                PostChoiceKind.Categories -> listOf("Uncategorized", "News")
                PostChoiceKind.Tags -> listOf("Writing", "Updates")
                PostChoiceKind.Author -> listOf("Demo Author", "Demo Editor")
            }.mapIndexed { index, name -> PostChoice(index + 1L, name) }
            val saved = JSONArray(storage.getString(kind.route, "[]") ?: "[]")
            return defaults + List(saved.length()) { index -> PostChoice(index + 3L, saved.getString(index)) }
        }

        override fun add(kind: PostChoiceKind, name: String): PostChoice {
            require(kind != PostChoiceKind.Author)
            val choices = choices(kind)
            choices.firstOrNull { it.name.equals(name, ignoreCase = true) }?.let { return it }
            val saved = JSONArray(storage.getString(kind.route, "[]") ?: "[]").put(name)
            check(storage.edit().putString(kind.route, saved.toString()).commit())
            return PostChoice(choices.size + 1L, name)
        }
    }
}

private val HTML_TAG = Regex("<[^>]*>")

internal fun Post.matchesSearch(search: String): Boolean {
    val term = search.trim()
    return term.isEmpty() || listOf(title, body, excerpt).any { it.replace(HTML_TAG, " ").contains(term, ignoreCase = true) }
}
