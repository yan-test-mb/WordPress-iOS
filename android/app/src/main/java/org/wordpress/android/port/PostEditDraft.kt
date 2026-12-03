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
            it.settings.status,
            it.settings.scheduledDateGmt,
            it.settings.excerpt,
            it.settings.slug,
            it.settings.sticky,
            it.settings.format,
            it.settings.allowComments,
            it.settings.allowPings,
            it.settings.password,
        )
    },
    restore = {
        if (it[0] == postId?.toString().orEmpty()) {
            PostEditDraft(
                title = it[1] as String,
                body = it[2] as String,
                confirmDiscard = it[3] as Boolean,
                confirmPublish = it[4] as Boolean,
                codeMode = it.getOrNull(5) as? Boolean ?: false,
                settings = PostSettingsDraft(
                    status = it.getOrNull(6) as? String ?: "draft",
                    scheduledDateGmt = it.getOrNull(7) as? String ?: "",
                    excerpt = it.getOrNull(8) as? String ?: "",
                    slug = it.getOrNull(9) as? String ?: "",
                    sticky = it.getOrNull(10) as? Boolean ?: false,
                    format = it.getOrNull(11) as? String ?: "standard",
                    allowComments = it.getOrNull(12) as? Boolean ?: true,
                    allowPings = it.getOrNull(13) as? Boolean ?: true,
                    password = it.getOrNull(14) as? String ?: "",
                ),
            )
        } else {
            null
        }
    },
)
