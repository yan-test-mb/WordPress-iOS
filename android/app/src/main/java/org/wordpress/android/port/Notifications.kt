package org.wordpress.android.port

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

internal data class InboxNotification(
    val id: String,
    val type: String,
    val unread: Boolean,
    val subject: String,
    val preview: String?,
    val title: String?,
    val body: List<String>,
    val comment: NotificationComment? = null,
    val timestamp: Instant? = null,
)

internal data class NotificationComment(
    val siteId: Long,
    val commentId: Long,
    val liked: Boolean?,
    val approved: Boolean?,
    val canReply: Boolean,
    val canTrash: Boolean = false,
    val canSpam: Boolean = false,
    val moderation: CommentModeration? = null,
) {
    fun withServerStatus(status: CommentStatus): NotificationComment = copy(
        approved = approved?.let { status == CommentStatus.Approved },
        moderation = status.moderation,
    )
}

internal enum class CommentStatus(val moderation: CommentModeration? = null) {
    Approved, Pending, Trash(CommentModeration.Trash), Spam(CommentModeration.Spam);

    companion object {
        fun fromRest(value: String?): CommentStatus? = when (value) {
            "approved" -> Approved
            "pending", "unapproved" -> Pending
            "trash" -> Trash
            "spam" -> Spam
            else -> null
        }
    }
}

internal enum class CommentModeration(val status: String) {
    Trash("trash"), Spam("spam");

    fun isAllowed(comment: NotificationComment): Boolean = when (this) {
        Trash -> comment.canTrash
        Spam -> comment.canSpam
    }
}

internal enum class NotificationDateSection {
    Today, Yesterday, Days, Weeks, Months;

    companion object {
        fun group(
            notes: List<InboxNotification>,
            zone: ZoneId = ZoneId.systemDefault(),
            today: LocalDate = LocalDate.now(zone),
        ): Map<NotificationDateSection, List<InboxNotification>> {
            val groups = notes.groupBy { note ->
                val date = note.timestamp?.atZone(zone)?.toLocalDate() ?: today
                when {
                    date.plusMonths(1) <= today -> Months
                    date.plusWeeks(1) <= today -> Weeks
                    date.plusDays(1) < today -> Days
                    date < today -> Yesterday
                    else -> Today
                }
            }
            return groups.toSortedMap()
        }
    }
}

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
    fun list(): List<InboxNotification>
    fun fetchCommentStatus(comment: NotificationComment): CommentStatus? = null
    fun setRead(ids: List<String>, read: Boolean)
    fun setLiked(comment: NotificationComment, liked: Boolean)
    fun setApproved(comment: NotificationComment, approved: Boolean)
    fun moderate(comment: NotificationComment, moderation: CommentModeration)
    fun reply(comment: NotificationComment, content: String)
}
