package org.wordpress.android.port

import java.io.IOException
import java.time.OffsetDateTime
import java.time.format.DateTimeParseException
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

internal class WordPressNotifications(
    private val accessToken: () -> String,
    private val root: HttpUrl = "https://public-api.wordpress.com/rest/v1.1/".toHttpUrl(),
    client: OkHttpClient = OkHttpClient(),
) : Notifications {
    private val http = client.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .build()

    override fun list(): List<InboxNotification> {
        val notes = request(
            "notifications/",
            "number" to "100",
            "fields" to "id,note_hash,type,unread,body,subject,timestamp,meta",
        ).getJSONArray("notes")
        return notes.objects().mapNotNull(::parseNotification).distinctBy(InboxNotification::id)
    }

    override fun refreshCommentStatus(comment: NotificationComment, previous: CommentModeration): NotificationComment {
        val status = try {
            request(comment.route, "context" to "edit").text("status")
        } catch (_: IOException) {
            null
        } catch (_: JSONException) {
            null
        }
        return comment.withServerStatus(status)
            ?: if (comment.moderation != null) comment
            else comment.copy(approved = comment.approved?.let { false }, moderation = previous)
    }

    override fun setRead(ids: List<String>, read: Boolean) {
        if (ids.isEmpty()) return
        val counts = JSONObject()
        ids.forEach { counts.put(it, if (read) 9999 else -9999) }
        if (request("notifications/read", body = JSONObject().put("counts", counts)).opt("success") != true) {
            throw IOException("WordPress.com did not acknowledge the read update.")
        }
    }

    override fun setLiked(comment: NotificationComment, liked: Boolean) {
        val action = if (liked) "likes/new" else "likes/mine/delete"
        request("${comment.route}/$action", body = JSONObject())
    }

    override fun setApproved(comment: NotificationComment, approved: Boolean) {
        setCommentStatus(comment, if (approved) "approved" else "unapproved")
    }

    override fun moderate(comment: NotificationComment, moderation: CommentModeration) {
        if (setCommentStatus(comment, moderation.status).optString("status") != moderation.status) {
            throw IOException("WordPress.com did not acknowledge the requested comment status.")
        }
    }

    private fun setCommentStatus(comment: NotificationComment, status: String): JSONObject {
        val body = JSONObject().put("status", status).put("context", "edit")
        return request(comment.route, body = body)
    }

    override fun reply(comment: NotificationComment, content: String) {
        val body = JSONObject().put("content", content).put("context", "edit")
        request("${comment.route}/replies/new", body = body).getLong("ID")
    }

    private val NotificationComment.route: String get() = "sites/$siteId/comments/$commentId"

    private fun request(path: String, vararg query: Pair<String, String>, body: JSONObject? = null): JSONObject {
        val url = checkNotNull(root.resolve(path)).newBuilder().apply {
            query.forEach { (key, value) -> addQueryParameter(key, value) }
        }.build()
        val request = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            .header("Authorization", "Bearer ${accessToken()}")
            .apply { body?.let { post(it.toString().toRequestBody(JSON)) } }
            .build()
        return http.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw WordPressRequestException(response.code)
            JSONObject(response.body?.string().orEmpty())
        }
    }

    private companion object {
        val JSON = "application/json; charset=utf-8".toMediaType()
    }
}

private fun parseNotification(note: JSONObject): InboxNotification? {
    val id = note.text("id")?.takeIf { it.all { char -> char in '0'..'9' } } ?: return null
    val type = note.text("type").orEmpty()
    val subject = note.optJSONArray("subject").objects().mapNotNull { it.text("text") }
    val body = note.optJSONArray("body").objects()
    val comment = if (type == "comment") {
        body.firstOrNull { it.text("type") == "comment" }?.let { parseComment(note, it) }
    } else {
        null
    }
    return InboxNotification(
        id = id,
        type = type,
        unread = note.flag("read")?.not() ?: note.flag("unread") ?: true,
        subject = subject.firstOrNull() ?: note.text("title") ?: body.firstNotNullOfOrNull { it.text("text") }.orEmpty(),
        preview = subject.drop(1).joinToString("\n").takeIf(String::isNotEmpty),
        title = note.text("title"),
        body = body.mapNotNull { it.text("text") },
        comment = comment,
        timestamp = note.text("timestamp")?.let {
            try {
                OffsetDateTime.parse(it).toInstant()
            } catch (_: DateTimeParseException) {
                null
            }
        },
    )
}

private fun parseComment(note: JSONObject, block: JSONObject): NotificationComment? {
    val blockIds = block.optJSONObject("meta")?.optJSONObject("ids")
    val noteIds = note.optJSONObject("meta")?.optJSONObject("ids")
    fun id(key: String) = (blockIds?.optLong(key) ?: 0).takeIf { it > 0 }
        ?: noteIds?.optLong(key)?.takeIf { it > 0 }
    val site = id("site") ?: return null
    val comment = id("comment") ?: return null
    val actions = block.optJSONObject("actions") ?: return null
    val parsed = NotificationComment(
        site, comment, actions.flag("like-comment"), actions.flag("approve-comment"),
        actions.flag("replyto-comment") == true,
        canTrash = actions.has("trash-comment"),
        canSpam = actions.has("spam-comment"),
    )
    return parsed.withServerStatus(block.text("status")) ?: parsed
}

private fun NotificationComment.withServerStatus(status: String?): NotificationComment? {
    val moderated = CommentModeration.entries.firstOrNull { it.status == status }
    return when {
        moderated != null -> copy(approved = approved?.let { false }, moderation = moderated)
        status == "approved" -> copy(approved = approved?.let { true }, moderation = null)
        status == "unapproved" || status == "pending" -> copy(approved = approved?.let { false }, moderation = null)
        else -> null
    }
}

private fun JSONArray?.objects(): List<JSONObject> =
    if (this == null) emptyList() else (0 until length()).mapNotNull(::optJSONObject)

private fun JSONObject.text(key: String): String? =
    if (isNull(key)) null else optString(key).trim().takeIf(String::isNotEmpty)

private fun JSONObject.flag(key: String): Boolean? = when (opt(key)?.toString()) {
    "1", "true" -> true
    "0", "false" -> false
    else -> null
}
