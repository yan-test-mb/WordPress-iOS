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
    val siteDate: LocalDateTime? = null,
) {
    val isScheduled: Boolean get() = status == "future"
}

internal fun List<Post>.withScheduledPostsInOrder(): List<Post> {
    val scheduled = filter(Post::isScheduled)
        .sortedWith(compareBy(nullsLast<Instant>()) { it.dateGmt ?: it.siteDate?.toInstant(ZoneOffset.UTC) })
        .iterator()
    return map { if (it.isScheduled) scheduled.next() else it }
}

data class PostPage(val posts: List<Post>, val hasMore: Boolean = false)

interface Posts {
    fun list(page: Int): PostPage
    fun open(id: Long): Post
    fun save(previous: Post?, title: String, body: String, status: String?): Post
}

class DemoPosts(private val storage: SharedPreferences) : Posts {
    private fun all(): List<Post> {
        val saved = storage.getString("posts", null) ?: return listOf(
            Post(2, "Your first draft", "<p>This draft is ready to edit.</p>"),
            Post(
                1,
                "Hello, WordPress!",
                "<p>This is a sample post. Open it, or create a draft of your own.</p>",
                "publish",
            ),
        )
        val posts = JSONArray(saved)
        return List(posts.length()) { index ->
            val post = posts.getJSONObject(index)
            Post(
                post.getLong("id"), post.getString("title"), post.getString("body"), post.getString("status"),
                dateGmt = if (post.isNull("date_gmt")) null else Instant.parse(post.getString("date_gmt")),
            )
        }
    }

    override fun list(page: Int): PostPage = PostPage(all())

    override fun open(id: Long): Post = all().first { it.id == id }

    override fun save(previous: Post?, title: String, body: String, status: String?): Post =
        save(previous, title, body, status, creationToken = null)

    fun createdPostId(token: String): Long? = storage.getLong("created:$token", 0L).takeIf { it != 0L }

    fun create(token: String, title: String, body: String, status: String): Post =
        save(createdPostId(token)?.let(::open), title, body, status, creationToken = token)

    private fun save(previous: Post?, title: String, body: String, status: String?, creationToken: String?): Post {
        val posts = all()
        val current = previous?.let { original -> posts.first { it.id == original.id } }
        val post = Post(
            id = previous?.id ?: ((posts.maxOfOrNull { it.id } ?: 0) + 1),
            title = if (current != null && title == previous?.title) current.title else title,
            body = if (current != null && body == previous?.body) current.body else body,
            status = status ?: current?.status ?: "draft",
            dateGmt = current?.dateGmt,
        )
        val saved = JSONArray()
        (listOf(post) + posts.filterNot { it.id == post.id }).forEach {
            saved.put(JSONObject().put("id", it.id).put("title", it.title).put("body", it.body).put("status", it.status)
                .put("date_gmt", it.dateGmt?.toString()))
        }
        val edit = storage.edit().putString("posts", saved.toString())
        creationToken?.let { edit.putLong("created:$it", post.id) }
        check(edit.commit()) { "Could not save the demo post." }
        return post
    }
}
