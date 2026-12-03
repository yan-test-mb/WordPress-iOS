package org.wordpress.android.port

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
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
) {
    val visibleNotes: List<InboxNotification> get() = notes.filter(filter::includes)
    val selected: InboxNotification? get() = notes.firstOrNull { it.id == selectedId }
}

internal class NotificationsViewModel(
    private val scope: CoroutineScope? = null,
    private val wordPressNotifications: (String) -> Notifications = { WordPressNotifications(it) },
) : ViewModel() {
    private val demo = DemoNotifications()
    private var repository: Notifications? = null
    private var loadGeneration = 0
    private var activeWork: Job? = null

    var state by mutableStateOf(NotificationsState())
        private set

    suspend fun enter(isDemo: Boolean, accessToken: (() -> String)?) {
        close()
        val generation = loadGeneration
        val source = try {
            when {
                isDemo -> demo
                accessToken == null -> null
                else -> wordPressNotifications(withContext(Dispatchers.IO) { accessToken() })
            }
        } catch (_: IOException) {
            if (loadGeneration == generation) state = NotificationsState(error = R.string.notifications_load_error)
            return
        }
        if (loadGeneration != generation) return
        repository = source
        state = NotificationsState(available = source != null)
        refresh()
    }

    fun close() {
        loadGeneration++
        activeWork?.cancel()
        activeWork = null
        repository = null
        state = NotificationsState()
    }

    fun refresh() = work(R.string.notifications_load_error, { list() }) { notes ->
        state = state.copy(notes = notes)
    }

    fun filter(filter: NotificationFilter) {
        state = state.copy(filter = filter)
    }

    fun open(note: InboxNotification) {
        if (state.busy) return
        state = state.copy(selectedId = note.id, error = null, replySent = false)
        if (note.unread) setRead(true)
    }

    fun back() {
        state = state.copy(selectedId = null, error = null, replySent = false)
    }

    fun setRead(read: Boolean) {
        val note = state.selected ?: return
        updateRead(listOf(note.id), read)
    }

    fun markAllRead() = updateRead(state.notes.filter(InboxNotification::unread).map(InboxNotification::id), true)

    private fun updateRead(ids: List<String>, read: Boolean) {
        if (ids.isEmpty()) return
        val selected = ids.toSet()
        work(R.string.notifications_read_error, { setRead(ids, read) }) {
            state = state.copy(notes = state.notes.map { if (it.id in selected) it.copy(unread = !read) else it })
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

    fun toggleApproval() {
        val note = state.selected ?: return
        val comment = note.comment ?: return
        val approved = comment.approved ?: return
        work(R.string.notifications_action_error, { setApproved(comment, !approved) }) {
            replace(note.copy(comment = comment.copy(approved = !approved)))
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

    private fun <T> work(error: Int, load: suspend Notifications.() -> T, update: (T) -> Unit) {
        val source = repository ?: return
        if (state.busy) return
        val generation = loadGeneration
        state = state.copy(busy = true, error = null)
        activeWork = (scope ?: viewModelScope).launch {
            try {
                val result = source.load()
                if (loadGeneration == generation) update(result)
            } catch (_: IOException) {
                if (loadGeneration == generation) state = state.copy(error = error)
            } catch (_: JSONException) {
                if (loadGeneration == generation) state = state.copy(error = error)
            } finally {
                if (loadGeneration == generation) state = state.copy(busy = false)
            }
        }
    }
}
