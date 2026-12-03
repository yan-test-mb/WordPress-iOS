package org.wordpress.android.port

internal data class InboxNotification(
    val id: String,
    val type: String,
    val unread: Boolean,
    val subject: String,
    val preview: String?,
    val title: String?,
    val body: List<String>,
    val comment: NotificationComment? = null,
)

internal data class NotificationComment(
    val siteId: Long,
    val commentId: Long,
    val liked: Boolean?,
    val approved: Boolean?,
    val canReply: Boolean,
)

internal enum class NotificationFilter {
    All, Unread, Comments, Follows, Likes;

    fun includes(note: InboxNotification): Boolean = when (this) {
        All -> true
        Unread -> note.unread
        Comments -> note.type == "comment"
        Follows -> note.type == "follow"
        Likes -> note.type == "like" || note.type == "comment_like"
    }
}

internal interface Notifications {
    suspend fun list(): List<InboxNotification>
    suspend fun setRead(ids: List<String>, read: Boolean)
    suspend fun setLiked(comment: NotificationComment, liked: Boolean)
    suspend fun setApproved(comment: NotificationComment, approved: Boolean)
    suspend fun reply(comment: NotificationComment, content: String)
}
