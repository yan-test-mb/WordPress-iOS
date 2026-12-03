package org.wordpress.android.port

import android.os.Bundle
import java.time.LocalDateTime

internal data class MediaDetailDraft(
    val item: MediaItem,
    val metadata: MediaMetadata,
    val query: String,
    val filter: MediaKind?,
)

internal data class MediaDetailLocation(
    val siteId: String,
    val username: String,
    val userId: Long?,
    val draft: MediaDetailDraft,
) {
    fun belongsTo(posts: WordPressPosts): Boolean =
        siteId == posts.siteAddress && posts.selfHostedUsername != null &&
            if (userId != null && posts.userId != null) userId == posts.userId
            else username.equals(posts.selfHostedUsername, ignoreCase = true)

    fun toBundle() = Bundle().apply {
        val item = draft.item
        putString("site", siteId)
        putString("username", username)
        userId?.let { putLong("user", it) }
        putLong("item", item.id)
        putStringArray("original", item.metadata.fields())
        putStringArray("draft", draft.metadata.fields())
        putString("filename", item.fileName)
        putString("mime", item.mimeType)
        putString("source", item.sourceUrl)
        putString("thumbnail", item.thumbnail)
        putString("uploaded", item.uploadedAt?.toString())
        item.width?.let { putInt("width", it) }
        item.height?.let { putInt("height", it) }
        item.sizeBytes?.let { putLong("bytes", it) }
        item.durationSeconds?.let { putInt("duration", it) }
        putString("query", draft.query)
        putString("filter", draft.filter?.name)
    }

    companion object {
        fun fromBundle(bundle: Bundle): MediaDetailLocation? {
            val site = bundle.getString("site") ?: return null
            val username = bundle.getString("username") ?: return null
            val original = bundle.metadata("original") ?: return null
            val draft = bundle.metadata("draft") ?: return null
            val item = MediaItem(
                id = bundle.getLong("item"),
                metadata = original,
                fileName = bundle.getString("filename").orEmpty(),
                mimeType = bundle.getString("mime").orEmpty(),
                sourceUrl = bundle.getString("source"),
                thumbnail = bundle.getString("thumbnail"),
                uploadedAt = bundle.getString("uploaded")?.let(LocalDateTime::parse),
                width = bundle.getInt("width").takeIf { bundle.containsKey("width") },
                height = bundle.getInt("height").takeIf { bundle.containsKey("height") },
                sizeBytes = bundle.getLong("bytes").takeIf { bundle.containsKey("bytes") },
                durationSeconds = bundle.getInt("duration").takeIf { bundle.containsKey("duration") },
            )
            return MediaDetailLocation(
                site, username, bundle.getLong("user").takeIf { bundle.containsKey("user") },
                MediaDetailDraft(item, draft, bundle.getString("query").orEmpty(),
                    MediaKind.entries.firstOrNull { it.name == bundle.getString("filter") }),
            )
        }

        private fun MediaMetadata.fields() = arrayOf(title, caption, altText, description)

        private fun Bundle.metadata(key: String): MediaMetadata? =
            getStringArray(key)?.takeIf { it.size == 4 }?.let { (title, caption, altText, description) ->
                MediaMetadata(title, caption, altText, description)
            }
    }
}
