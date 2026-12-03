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
    val bodyRebasedOnRestore: Boolean = false,
    val visibilityResetOnRestore: Boolean = false,
)

internal data class SelfHostedDraftOwner(val siteId: String, val username: String, val userId: Long?) {
    fun matches(other: SelfHostedDraftOwner): Boolean =
        siteId == other.siteId && if (userId != null && other.userId != null) {
            userId == other.userId
        } else {
            username.equals(other.username, ignoreCase = true)
        }

    fun savedFields() = arrayListOf(siteId, username, userId?.toString().orEmpty())

    companion object {
        fun restore(fields: List<*>): SelfHostedDraftOwner? {
            val siteId = fields.getOrNull(0) as? String ?: return null
            val username = fields.getOrNull(1) as? String ?: return null
            val savedUserId = fields.getOrNull(2) as? String ?: return null
            val userId = if (savedUserId.isEmpty()) null else savedUserId.toLongOrNull() ?: return null
            return SelfHostedDraftOwner(siteId, username, userId)
        }
    }
}

internal fun postEditDraftSaver(
    postId: Long?,
    baseline: PostEditDraft? = null,
    owner: SelfHostedDraftOwner? = null,
) = listSaver<PostEditDraft, Any>(
    save = {
        val saved = listOfNotNull(owner?.savedFields()) + listOf(
            postId?.toString().orEmpty(),
            it.title,
            it.body,
            it.confirmDiscard,
            it.confirmPublish,
            it.codeMode,
        ) + it.settings.savedFields()
        if (baseline == null) saved else {
            val fields = it.editableFields()
            val originals = baseline.editableFields()
            saved + listOf(BooleanArray(fields.size) { index ->
                val field = fields[index]
                val original = originals[index]
                if (field is LongArray && original is LongArray) !field.contentEquals(original) else field != original
            })
        }
    },
    restore = restore@{ payload ->
        val ownerFields = payload.firstOrNull() as? List<*>
        if (owner == null && ownerFields != null) return@restore null
        if (owner != null && ownerFields?.let { SelfHostedDraftOwner.restore(it) }?.matches(owner) != true) return@restore null
        val saved = if (ownerFields == null) payload else payload.drop(1)
        if (saved.firstOrNull() == postId?.toString().orEmpty()) {
            val originals = baseline?.editableFields()
            val changed = saved.lastOrNull() as? BooleanArray
            val fields = listOf(saved[1], saved[2]) + saved.drop(6).let { settings ->
                if (changed == null) settings else settings.dropLast(1)
            }
            val restored = if (originals != null && changed?.size == originals.size) {
                originals.mapIndexed { index, original -> if (changed[index]) fields[index] else original }
            } else {
                fields
            }
            val settings = restoreSettings(restored.drop(2))
            val savedSettings = restoreSettings(fields.drop(2))
            val visibilityReset = baseline != null && settings.status == "private" && settings.password.isNotBlank() &&
                (savedSettings.status != "private" || savedSettings.password.isBlank())
            PostEditDraft(
                title = restored[0] as String,
                body = restored[1] as String,
                confirmDiscard = saved[3] as Boolean,
                confirmPublish = saved[4] as Boolean && !visibilityReset,
                codeMode = saved.getOrNull(5) as? Boolean ?: false,
                settings = if (visibilityReset && baseline != null) {
                    settings.copy(status = baseline.settings.status, password = baseline.settings.password)
                } else {
                    settings
                },
                bodyRebasedOnRestore = restored[1] != saved[2],
                visibilityResetOnRestore = visibilityReset,
            )
        } else {
            null
        }
    },
)

private fun PostEditDraft.editableFields(): List<Any> = listOf(title, body) + settings.savedFields()

internal val postSettingsDraftSaver = listSaver<PostSettingsDraft, Any>(
    save = { it.savedFields() },
    restore = ::restoreSettings,
)

private fun PostSettingsDraft.savedFields(): List<Any> =
    listOf(
        status, scheduledDateGmt, excerpt, slug, sticky, format, allowComments, allowPings, password, featuredMediaId,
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
    password = fields.getOrNull(8) as? String ?: "",
    featuredMediaId = (fields.getOrNull(9) as? Number)?.toLong() ?: 0L,
    categoryIds = (fields.getOrNull(10) as? LongArray)?.toList().orEmpty(),
    tagIds = (fields.getOrNull(11) as? LongArray)?.toList().orEmpty(),
    authorId = (fields.getOrNull(12) as? Long)?.takeIf { it > 0 },
)
