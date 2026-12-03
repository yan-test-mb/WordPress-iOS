package org.wordpress.android.port

import androidx.compose.runtime.saveable.listSaver

internal data class PostEditDraft(
    val title: String,
    val body: String,
    val confirmDiscard: Boolean = false,
    val confirmPublish: Boolean = false,
)

internal fun postEditDraftSaver(postId: Long?) = listSaver<PostEditDraft, Any>(
    save = { listOf(postId?.toString().orEmpty(), it.title, it.body, it.confirmDiscard, it.confirmPublish) },
    restore = {
        if (it[0] == postId?.toString().orEmpty()) {
            PostEditDraft(it[1] as String, it[2] as String, it[3] as Boolean, it[4] as Boolean)
        } else {
            null
        }
    },
)
