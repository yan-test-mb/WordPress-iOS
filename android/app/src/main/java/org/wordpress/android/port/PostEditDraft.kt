package org.wordpress.android.port

import androidx.compose.runtime.saveable.listSaver
import org.wordpress.android.port.editor.PostSettingsDraft

internal data class PostEditDraft(
    val title: String,
    val body: String,
    val confirmDiscard: Boolean = false,
    val confirmPublish: Boolean = false,
    val codeMode: Boolean = false,
    val settings: PostSettingsDraft = PostSettingsDraft(),
)

internal fun postEditDraftSaver(postId: Long?) = listSaver<PostEditDraft, Any>(
    save = {
        listOf(
            postId?.toString().orEmpty(),
            it.title,
            it.body,
            it.confirmDiscard,
            it.confirmPublish,
            it.codeMode,
        ) + it.settings.savedFields()
    },
    restore = {
        if (it[0] == postId?.toString().orEmpty()) {
            PostEditDraft(
                title = it[1] as String,
                body = it[2] as String,
                confirmDiscard = it[3] as Boolean,
                confirmPublish = it[4] as Boolean,
                codeMode = it.getOrNull(5) as? Boolean ?: false,
                settings = restoreSettings(it.drop(6)),
            )
        } else {
            null
        }
    },
)

internal val postSettingsDraftSaver = listSaver<PostSettingsDraft, Any>(
    save = { it.savedFields() },
    restore = ::restoreSettings,
)

private fun PostSettingsDraft.savedFields(): List<Any> =
    listOf(
        status, scheduledDateGmt, excerpt, slug, sticky, format, allowComments, allowPings, hasPasswordProtection, featuredMediaId,
        categoryIds.toLongArray(), tagIds.toLongArray(), authorId ?: 0L,
    )

private fun restoreSettings(fields: List<Any>) = PostSettingsDraft(
    status = fields.getOrNull(0) as? String ?: "draft",
    scheduledDateGmt = fields.getOrNull(1) as? String ?: "",
    excerpt = fields.getOrNull(2) as? String ?: "",
    slug = fields.getOrNull(3) as? String ?: "",
    sticky = fields.getOrNull(4) as? Boolean ?: false,
    format = fields.getOrNull(5) as? String ?: "standard",
    allowComments = fields.getOrNull(6) as? Boolean ?: true,
    allowPings = fields.getOrNull(7) as? Boolean ?: true,
    passwordNeedsReentry = when (val passwordState = fields.getOrNull(8)) {
        is Boolean -> passwordState
        is String -> passwordState.isNotBlank()
        else -> false
    },
    featuredMediaId = (fields.getOrNull(9) as? Number)?.toLong() ?: 0L,
    categoryIds = (fields.getOrNull(10) as? LongArray)?.toList().orEmpty(),
    tagIds = (fields.getOrNull(11) as? LongArray)?.toList().orEmpty(),
    authorId = (fields.getOrNull(12) as? Long)?.takeIf { it > 0 },
)
