package org.wordpress.android.port.editor

import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import org.wordpress.android.port.Post

enum class PostStatusOption(val apiValue: String, val label: String) {
    DRAFT("draft", "Draft"),
    PUBLISH("publish", "Published"),
    PENDING("pending", "Pending review"),
    FUTURE("future", "Scheduled"),
    PRIVATE("private", "Private");

    companion object {
        fun fromApi(value: String?): PostStatusOption =
            entries.firstOrNull { it.apiValue == value } ?: DRAFT
    }
}

enum class PostFormatOption(val apiValue: String, val label: String) {
    STANDARD("standard", "Standard"),
    ASIDE("aside", "Aside"),
    CHAT("chat", "Chat"),
    GALLERY("gallery", "Gallery"),
    LINK("link", "Link"),
    IMAGE("image", "Image"),
    QUOTE("quote", "Quote"),
    STATUS("status", "Status"),
    VIDEO("video", "Video"),
    AUDIO("audio", "Audio");

    companion object {
        fun fromApi(value: String?): PostFormatOption =
            entries.firstOrNull { it.apiValue == value } ?: STANDARD
    }
}

data class PostSettingsDraft(
    val status: String = "draft",
    val scheduledDateGmt: String = "",
    val excerpt: String = "",
    val slug: String = "",
    val sticky: Boolean = false,
    val format: String = "standard",
    val allowComments: Boolean = true,
    val allowPings: Boolean = true,
    val password: String = "",
    val categoryIds: List<Long> = emptyList(),
    val tagIds: List<Long> = emptyList(),
    val authorId: Long? = null,
    val featuredMediaId: Long = 0L,
    val passwordNeedsReentry: Boolean = false,
) {
    internal val hasPasswordProtection: Boolean get() = passwordNeedsReentry || password.isNotEmpty()
    internal val isPasswordMissing: Boolean get() = passwordNeedsReentry && password.isEmpty()

    internal fun withoutPassword() = copy(password = "", passwordNeedsReentry = false)

    internal fun stickyAfterPasswordChange(saved: PostSettingsDraft, initial: PostSettingsDraft): Boolean {
        val addingPassword = !saved.hasPasswordProtection && !initial.hasPasswordProtection && hasPasswordProtection
        return sticky && !(saved.sticky && addingPassword)
    }

    fun parsedScheduledInstant(): Instant? {
        val trimmed = scheduledDateGmt.trim()
        if (trimmed.isEmpty()) return null
        return try {
            Instant.parse(trimmed.removeSuffix("Z") + "Z")
        } catch (_: DateTimeParseException) {
            null
        }
    }

    fun isScheduled(): Boolean = status == "future" || scheduledDateGmt.isNotBlank()

    fun visibilityLabel(): String = when {
        status == "private" -> "Private"
        hasPasswordProtection -> "Password protected"
        else -> "Public"
    }

    fun validate(clock: Clock = Clock.systemUTC()): String? {
        if (isPasswordMissing) return "Re-enter the post password or remove password protection."
        val trimmedDate = scheduledDateGmt.trim()
        if (trimmedDate.isNotEmpty()) {
            val parsed = parsedScheduledInstant()
                ?: return "Choose a valid publish date and time."
            if (status == "future" && !isValidFutureSchedule(parsed, Instant.now(clock))) {
                return "Scheduled publish date must be more than 1 minute in the future."
            }
        } else if (status == "future") {
            return "Set a future publish date to schedule this post."
        }
        if (status == "private" && password.isNotEmpty()) {
            return "Private posts cannot also have a password."
        }
        return null
    }

    fun normalizedDateGmtForApi(): String? {
        val parsed = parsedScheduledInstant() ?: return null
        return WP_GMT_FORMATTER.format(parsed)
    }

    fun primaryActionLabel(existingStatus: String?): String = when {
        status == "future" -> if (existingStatus == "future") "Update schedule" else "Schedule…"
        status == "pending" -> if (existingStatus == "pending") "Update pending post" else "Submit for review…"
        status == "private" -> if (existingStatus == "private") "Update private post" else "Publish privately…"
        status == "publish" -> if (existingStatus == "publish") "Update" else "Publish…"
        else -> if (existingStatus == null || existingStatus == "draft") "Save draft" else "Save changes"
    }

    fun needsPrepublishingConfirmation(existingStatus: String?): Boolean =
        status in setOf("publish", "future", "pending", "private") && existingStatus != status

    companion object {
        private val WP_GMT_FORMATTER: DateTimeFormatter =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss").withZone(ZoneOffset.UTC)

        fun formatUtc(instant: Instant): String = WP_GMT_FORMATTER.format(instant)

        fun fromPost(post: Post?): PostSettingsDraft {
            if (post == null) return PostSettingsDraft()
            val showDate = post.status == "future" || (post.status == "publish" && post.dateGmt != null)
            return PostSettingsDraft(
                status = post.status,
                scheduledDateGmt = if (showDate && post.dateGmt != null) formatUtc(post.dateGmt) else "",
                excerpt = post.excerpt,
                slug = post.slug,
                sticky = post.sticky,
                format = post.format.ifBlank { "standard" },
                allowComments = post.commentStatus != "closed",
                allowPings = post.pingStatus != "closed",
                categoryIds = post.categoryIds,
                tagIds = post.tagIds,
                authorId = post.authorId,
                password = post.password,
                featuredMediaId = post.featuredMediaId,
            )
        }
    }
}
