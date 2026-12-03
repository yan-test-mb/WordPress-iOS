package org.wordpress.android.port

import java.time.LocalDate
import java.time.ZoneId

internal class DemoNotifications : Notifications {
    private val recipe = "My Top 10 Pastry Recipes"
    private val question = "Can you use almond or rice flour instead of the whole wheat to make the peach scone recipe gluten free?"
    private val zone = ZoneId.systemDefault()
    private val today = LocalDate.now(zone)
    @Volatile
    var readOverrides: Map<String, Boolean> = emptyMap()
    private var notes = listOf(
        InboxNotification(
            "4937363649", "like", true, "Amechie Ajimobi and 5 others liked your post $recipe", null,
            "6 Likes", listOf("Amechie Ajimobi", "Catrina Ciobanu", "Pamela Nguyen", "Madison Ruiz", "Theresa Ray", "Reyansh Pawar"),
        ),
        InboxNotification(
            "4937363362", "comment", false, "Reyansh Pawar commented on $recipe", question,
            "Comment", listOf("Reyansh Pawar", question),
            NotificationComment(
                siteId = 181977606, commentId = 2, liked = false, approved = true,
                canReply = true, canTrash = true, canSpam = true,
            ),
        ),
        InboxNotification(
            "4937354640", "new_post", true, "Kate Williams posted on Kate's Kitchen: French Toast Four Different Ways",
            "Depending what mood I'm in, I like to…", "New Post", listOf("French Toast Four Different Ways"),
        ),
        InboxNotification(
            "4937350334", "follow", true, "Pamela Nguyen and 4 others followed your blog Weekend Bakes", null,
            "5 Followers", listOf("Pamela Nguyen", "Catrina Ciobanu", "Theresa Ray", "Madison Ruiz", "appstorescreens"),
        ),
        InboxNotification(
            "4937367020", "best_liked_day_feat", false, "October 5: Your best day for likes on Weekend Bakes", null,
            "5 Likes", listOf("Most Likes in One Day", "Current Record: 5", "Old Record: 4"),
        ),
    ).mapIndexed { index, note ->
        val date = if (index == 4) today.minusDays(1) else today
        note.copy(timestamp = date.atTime(16 - index, 0).atZone(zone).toInstant())
    }

    override fun list(): List<InboxNotification> {
        val overrides = readOverrides
        return notes.map { note ->
            overrides[note.id]?.let { note.copy(unread = !it) } ?: note
        }
    }

    override fun setRead(ids: List<String>, read: Boolean) {
        readOverrides = readOverrides + ids.associateWith { read }
    }

    override fun setLiked(comment: NotificationComment, liked: Boolean) {
        updateComment(comment) { copy(liked = liked) }
    }

    override fun setApproved(comment: NotificationComment, approved: Boolean) {
        updateComment(comment) { copy(approved = approved, moderation = null) }
    }

    override fun moderate(comment: NotificationComment, moderation: CommentModeration) {
        updateComment(comment) { copy(approved = false, moderation = moderation) }
    }

    override fun reply(comment: NotificationComment, content: String) = Unit

    private fun updateComment(target: NotificationComment, update: NotificationComment.() -> NotificationComment) {
        notes = notes.map { note ->
            val comment = note.comment
            if (comment?.siteId == target.siteId && comment.commentId == target.commentId) {
                note.copy(comment = comment.update())
            } else {
                note
            }
        }
    }
}
