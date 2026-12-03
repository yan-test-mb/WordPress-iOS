package org.wordpress.android.port

import android.os.Bundle
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONException

internal data class NotificationsState(
    val available: Boolean = false,
    val notes: List<InboxNotification> = emptyList(),
    val filter: NotificationFilter = NotificationFilter.All,
    val selectedId: String? = null,
    val busy: Boolean = false,
    val error: Int? = null,
    val replySent: Boolean = false,
    val refreshing: Boolean = false,
    val recentlyReadIds: Set<String> = emptySet(),
) {
    val visibleNotes: List<InboxNotification> get() = notes.filter {
        filter.includes(it) || filter == NotificationFilter.Unread && it.id in recentlyReadIds
    }
    val selected: InboxNotification? get() = notes.firstOrNull { it.id == selectedId }
}

internal enum class NotificationInboxSource { Demo, WordPressCom, Gate }

internal class NotificationsViewModel(
    private val liveNotifications: (() -> String) -> WordPressNotifications = { WordPressNotifications(it) },
) : ViewModel() {
    private val demo = DemoNotifications()
    private var repository: Notifications? = null
    private var loadGeneration = 0
    private var resyncAfterModeration = false
    private var inboxRestored = false
    private var restoredFilter: NotificationFilter? = null

    var openInbox by mutableStateOf<NotificationInboxSource?>(null)

    var state by mutableStateOf(NotificationsState())
        private set

    fun saveInboxState(): Bundle = Bundle().apply {
        putString("source", openInbox?.name)
        putString("filter", (restoredFilter ?: state.filter).name)
        putBundle("demoReadOverrides", Bundle().apply {
            demo.readOverrides.forEach { (id, read) -> putBoolean(id, read) }
        })
    }

    fun restoreInboxState(saved: Bundle?) {
        if (inboxRestored) return
        inboxRestored = true
        if (saved == null) return
        openInbox = NotificationInboxSource.entries.firstOrNull { it.name == saved.getString("source") }
        restoredFilter = NotificationFilter.entries.firstOrNull { it.name == saved.getString("filter") }
        saved.getBundle("demoReadOverrides")?.let { overrides ->
            demo.readOverrides = overrides.keySet().associateWith { overrides.getBoolean(it) }
        }
    }

    fun enter(inbox: NotificationInboxSource, accessToken: () -> String, selectedId: String? = null) {
        if (inbox != openInbox) return
        val source = when (inbox) {
            NotificationInboxSource.Demo -> demo
            NotificationInboxSource.WordPressCom -> repository as? WordPressNotifications ?: liveNotifications(accessToken)
            NotificationInboxSource.Gate -> null
        }
        if (source !== repository) {
            loadGeneration++
            repository = source
            resyncAfterModeration = false
            state = NotificationsState(
                available = source != null,
                filter = restoredFilter ?: NotificationFilter.All,
                selectedId = selectedId,
            )
        }
        restoredFilter = null
        refresh()
    }

    fun close() {
        loadGeneration++
        repository = null
        resyncAfterModeration = false
        restoredFilter = null
        state = NotificationsState()
    }

    fun refresh() {
        work(
            if (state.refreshing) R.string.notifications_pull_error else R.string.notifications_load_error,
            { listWithCommentStatuses() },
            clearRecentlyRead = true,
        ) { notes ->
            state = state.copy(notes = notes, selectedId = state.selectedId?.takeIf { id -> notes.any { it.id == id } })
        }
    }

    private suspend fun Notifications.listWithCommentStatuses(): List<InboxNotification> = coroutineScope {
        val notes = list()
        val commentRequests = Semaphore(4)
        val statusByComment = notes.mapNotNull(InboxNotification::comment)
            .associateBy { it.siteId to it.commentId }
            .mapValues { (_, comment) -> async { commentRequests.withPermit { fetchCommentStatus(comment) } } }
        notes.map { note ->
            val comment = note.comment ?: return@map note
            val status = statusByComment[comment.siteId to comment.commentId]?.await() ?: return@map note
            note.copy(comment = comment.withServerStatus(status))
        }
    }

    fun pullToRefresh() {
        if (state.busy || repository == null) return
        state = state.copy(refreshing = true)
        refresh()
    }

    fun filter(filter: NotificationFilter) {
        if (state.filter != filter) state = state.copy(filter = filter, recentlyReadIds = emptySet())
    }

    fun open(note: InboxNotification) {
        if (state.busy) return
        state = state.copy(selectedId = note.id, error = null, replySent = false)
        if (note.unread) setRead(true)
    }

    fun back() {
        state = state.copy(selectedId = null, error = null, replySent = false)
        refreshModeratedInbox()
    }

    fun setRead(read: Boolean) {
        val note = state.selected ?: return
        updateRead(listOf(note.id), read)
    }

    fun toggleRead(noteId: String) {
        val note = state.notes.firstOrNull { it.id == noteId } ?: return
        updateRead(listOf(noteId), read = note.unread)
    }

    fun markAllRead() = updateRead(
        state.notes.filter(InboxNotification::unread).map(InboxNotification::id),
        true,
    )

    private fun updateRead(ids: List<String>, read: Boolean) {
        if (ids.isEmpty()) return
        val selected = ids.toSet()
        work(R.string.notifications_read_error, { setRead(ids, read) }) {
            state = state.copy(
                notes = state.notes.map { if (it.id in selected) it.copy(unread = !read) else it },
                recentlyReadIds = if (read && state.filter == NotificationFilter.Unread) {
                    state.recentlyReadIds + selected
                } else state.recentlyReadIds,
            )
        }
    }

    fun toggleLike() {
        val note = state.selected ?: return
        val comment = note.comment ?: return
        val liked = comment.liked ?: return
        work(R.string.notifications_action_error, { setLiked(comment, !liked) }) {
            replace(note.copy(comment = comment.copy(liked = !liked)))
        }
    }

    fun setApproval(approved: Boolean) {
        val comment = state.selected?.comment ?: return
        setApproval(comment, approved, resyncInbox = true)
    }

    fun toggleApproval(id: String) {
        val note = state.notes.firstOrNull { it.id == id && it.type == "comment" } ?: return
        val comment = note.comment ?: return
        val approved = comment.approved ?: return
        setApproval(comment, !approved, resyncInbox = false)
    }

    private fun setApproval(comment: NotificationComment, approved: Boolean, resyncInbox: Boolean) {
        if (comment.approved == null) return
        work(R.string.notifications_action_error, { setApproved(comment, approved) }) {
            updateModeratedComment(comment, approved, null)
            if (resyncInbox) resyncAfterModeration = true
        }
    }

    fun moderate(moderation: CommentModeration) {
        val note = state.selected ?: return
        val comment = note.comment ?: return
        if (!moderation.isAllowed(comment) || comment.moderation == moderation) return
        val error = when (moderation) {
            CommentModeration.Trash -> R.string.notifications_trash_error
            CommentModeration.Spam -> R.string.notifications_spam_error
        }
        work(error, { moderate(comment, moderation) }) {
            updateModeratedComment(comment, false, moderation)
            resyncAfterModeration = true
        }
    }

    private fun updateModeratedComment(target: NotificationComment, approved: Boolean, moderation: CommentModeration?) {
        state = state.copy(notes = state.notes.map { note ->
            val comment = note.comment
            if (comment?.siteId == target.siteId && comment.commentId == target.commentId) {
                note.copy(comment = comment.copy(approved = comment.approved?.let { approved }, moderation = moderation))
            } else note
        })
    }

    private fun refreshModeratedInbox() {
        if (resyncAfterModeration && state.selectedId == null && !state.busy) {
            resyncAfterModeration = false
            refresh()
        }
    }

    fun reply(content: String) {
        val note = state.selected ?: return
        val comment = note.comment ?: return
        if (!comment.canReply || content.isBlank()) return
        state = state.copy(replySent = false)
        work(R.string.notifications_action_error, { reply(comment, content.trim()) }) {
            if (state.selectedId == note.id) state = state.copy(replySent = true)
        }
    }

    fun clearReplyConfirmation() {
        if (state.replySent) state = state.copy(replySent = false)
    }

    private fun replace(note: InboxNotification) {
        state = state.copy(notes = state.notes.map { if (it.id == note.id) note else it })
    }

    private fun <T> work(
        error: Int,
        load: suspend Notifications.() -> T,
        clearRecentlyRead: Boolean = false,
        update: (T) -> Unit,
    ) {
        val source = repository ?: return
        if (state.busy) return
        val generation = loadGeneration
        val refreshDeadline = if (state.refreshing) SystemClock.elapsedRealtime() + 1_500 else null
        state = state.copy(busy = true, error = null)
        viewModelScope.launch {
            try {
                val result = withContext(Dispatchers.IO) { source.load() }
                if (loadGeneration == generation) update(result)
            } catch (_: IOException) {
                if (loadGeneration == generation) state = state.copy(error = error)
            } catch (_: JSONException) {
                if (loadGeneration == generation) state = state.copy(error = error)
            } finally {
                if (refreshDeadline != null && loadGeneration == generation) {
                    delay((refreshDeadline - SystemClock.elapsedRealtime()).coerceAtLeast(0))
                }
                if (loadGeneration == generation) {
                    state = state.copy(
                        busy = false,
                        refreshing = false,
                        recentlyReadIds = if (clearRecentlyRead) emptySet() else state.recentlyReadIds,
                    )
                    refreshModeratedInbox()
                }
            }
        }
    }
}
