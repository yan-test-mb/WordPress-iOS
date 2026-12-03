package org.wordpress.android.port

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONException

internal data class MediaLibraryState(
    val filter: MediaKind? = null,
    val query: String = "",
    val items: List<MediaItem> = emptyList(),
    val selected: MediaItem? = null,
    val nextOffset: Int? = null,
    val busy: Boolean = false,
    val refreshing: Boolean = false,
    val uploading: Boolean = false,
    val error: String? = null,
    val uploaded: String? = null,
) {
    val hasMore: Boolean get() = nextOffset != null
}

internal class MediaLibraryViewModel(
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    private var repository: MediaRepository? = null
    private var read: MediaRead? = null
    var state by mutableStateOf(MediaLibraryState())
        private set

    fun open(repository: MediaRepository) {
        close()
        this.repository = repository
        load()
    }

    fun close() {
        read?.cancel()
        read = null
        repository = null
        state = MediaLibraryState()
    }

    fun refresh() = load(refreshing = true)

    fun filter(kind: MediaKind?) {
        if (state.busy || kind == state.filter) return
        state = MediaLibraryState(filter = kind, query = state.query)
        load()
    }

    fun search(query: String) {
        val normalized = query.trim()
        if (state.busy || normalized == state.query) return
        state = MediaLibraryState(filter = state.filter, query = normalized)
        load()
    }

    fun loadMore() {
        state.nextOffset?.let { load(it) }
    }

    private fun load(offset: Int? = null, refreshing: Boolean = false) {
        if (state.busy || repository == null) return
        val query = state.query
        val kind = state.filter.takeIf { query.isEmpty() }
        val pendingRead = MediaRead()
        read = pendingRead
        work(
            pendingRead = pendingRead,
            refreshing = refreshing,
            action = {
                val start = offset ?: 0
                when {
                    this is WordPressMedia -> read(start, kind, query, pendingRead)
                    query.isEmpty() -> list(start, kind)
                    else -> search(start, kind, query)
                }
            },
            onSuccess = { result ->
                state = state.copy(
                    items = if (offset == null) result.items else (state.items + result.items).distinctBy(MediaItem::id),
                    nextOffset = result.nextOffset,
                )
            },
        )
    }

    fun select(item: MediaItem) {
        if (!state.busy) state = state.copy(selected = item, error = null, uploaded = null)
    }

    fun back(): Boolean {
        if (state.busy && read == null) return true
        if (state.selected == null) return false
        state = state.copy(selected = null, error = null)
        return true
    }

    fun save(metadata: MediaMetadata) {
        val item = state.selected ?: return
        work(
            action = { update(item, metadata) },
            onSuccess = { updated ->
                state = state.copy(
                    selected = updated,
                    items = state.items.map { if (it.id == updated.id) updated else it },
                )
            },
        )
    }

    fun delete() {
        val item = state.selected ?: return
        work(
            action = { delete(item.id) },
            onSuccess = {
                state = state.copy(
                    selected = null,
                    items = state.items.filterNot { it.id == item.id },
                    nextOffset = state.nextOffset?.let { (it - 1).coerceAtLeast(0) },
                )
            },
        )
    }

    fun upload(file: () -> MediaUpload) = work(
        uploading = true,
        action = { upload(file()) },
        onSuccess = { item ->
            val kind = state.filter.takeIf { state.query.isEmpty() }
            val visible = (kind == null || kind == item.kind) &&
                item.fileName.contains(state.query, ignoreCase = true)
            val queryKind = kind.queryKind()
            state = state.copy(
                items = if (visible) (listOf(item) + state.items).distinctBy(MediaItem::id) else state.items,
                nextOffset = state.nextOffset?.let { if (queryKind == null || queryKind == item.kind) it + 1 else it },
                uploaded = item.label,
            )
        },
    )

    private fun <T> work(
        uploading: Boolean = false,
        refreshing: Boolean = false,
        pendingRead: MediaRead? = null,
        action: MediaRepository.() -> T,
        onSuccess: (T) -> Unit,
    ) {
        val active = repository ?: return
        fun isCurrent() = repository === active && read === pendingRead
        if (state.busy) return
        state = state.copy(busy = true, uploading = uploading, refreshing = refreshing, error = null, uploaded = null)
        scope.launch {
            try {
                val result = withContext(io) { active.action() }
                if (isCurrent()) onSuccess(result)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (isCurrent()) state = state.copy(error = when (error) {
                    is WordPressRequestException -> when (error.status) {
                        404 -> "WordPress couldn't find the media item or endpoint."
                        413 -> "The file is bigger than this site allows."
                        else -> error.message
                    }
                    is JSONException -> "The site returned an unexpected media response."
                    is IOException -> if (uploading) "Couldn't upload the file. Check the file and connection."
                        else "Couldn't connect to the site. Check your connection."
                    is SecurityException -> "Couldn't read the selected file."
                    else -> "Something went wrong. Try again."
                })
            } finally {
                if (isCurrent()) {
                    read = null
                    state = state.copy(busy = false, uploading = false, refreshing = false)
                }
            }
        }
    }
}
