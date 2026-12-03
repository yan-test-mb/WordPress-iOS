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
import okhttp3.HttpUrl
import org.json.JSONException

internal data class MediaLibraryState(
    val filter: MediaKind? = null,
    val items: List<MediaItem> = emptyList(),
    val selected: MediaItem? = null,
    val nextOffset: Int? = null,
    val busy: Boolean = false,
    val uploading: Boolean = false,
    val error: String? = null,
    val uploaded: String? = null,
    val selecting: Boolean = false,
    val selection: Set<Long> = emptySet(),
) {
    val hasMore: Boolean get() = nextOffset != null
}

internal class MediaLibraryViewModel(
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    private var repository: MediaRepository? = null
    var state by mutableStateOf(MediaLibraryState())
        private set

    fun open(repository: MediaRepository) {
        this.repository = repository
        state = MediaLibraryState()
        refresh()
    }

    fun close() {
        repository = null
        state = MediaLibraryState()
    }

    fun mediaAuthorization(url: HttpUrl): String? = repository?.mediaAuthorization(url)

    fun refresh() = load(state.filter)

    fun filter(kind: MediaKind?) {
        if (state.busy || kind == state.filter) return
        state = MediaLibraryState(filter = kind)
        load(kind)
    }

    fun loadMore() {
        state.nextOffset?.let { load(state.filter, it) }
    }

    private fun load(kind: MediaKind?, offset: Int? = null) = work(
        action = { list(offset ?: 0, kind) },
        onSuccess = { result ->
            state = state.copy(
                items = if (offset == null) result.items else (state.items + result.items).distinctBy(MediaItem::id),
                nextOffset = result.nextOffset,
            )
        },
    )

    fun select(item: MediaItem) {
        if (!state.busy) state = state.copy(selected = item, error = null, uploaded = null)
    }

    fun startSelection() {
        if (!state.busy) state = state.copy(selecting = true, error = null, uploaded = null)
    }

    fun toggleSelection(item: MediaItem) {
        if (!state.busy && state.selecting) {
            val ids = state.selection
            state = state.copy(selection = if (item.id in ids) ids - item.id else ids + item.id, error = null)
        }
    }

    fun cancelSelection() {
        if (!state.busy) state = state.copy(selecting = false, selection = emptySet(), error = null)
    }

    fun back(): Boolean {
        if (state.busy) return true
        if (state.selecting) {
            cancelSelection()
            return true
        }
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

    fun deleteSelection() {
        val selectedIds = state.selection
        if (selectedIds.isEmpty()) return
        work(
            action = {
                selectedIds.filter { id ->
                    try {
                        delete(id)
                        true
                    } catch (error: CancellationException) {
                        throw error
                    } catch (_: Exception) {
                        false
                    }
                }.toSet()
            },
            onSuccess = { deleted ->
                val remaining = selectedIds - deleted
                state = state.copy(
                    selecting = remaining.isNotEmpty(),
                    selection = remaining,
                    items = state.items.filterNot { it.id in deleted },
                    nextOffset = state.nextOffset?.let { (it - deleted.size).coerceAtLeast(0) },
                    error = if (remaining.isNotEmpty()) "Some media could not be deleted. Try again." else null,
                )
            },
        )
    }

    fun upload(file: () -> MediaUpload) = work(
        uploading = true,
        action = { upload(file()) },
        onSuccess = { item ->
            val visible = state.filter == null || state.filter == item.kind
            val queryKind = state.filter.queryKind()
            state = state.copy(
                items = if (visible) (listOf(item) + state.items).distinctBy(MediaItem::id) else state.items,
                nextOffset = state.nextOffset?.let { if (queryKind == null || queryKind == item.kind) it + 1 else it },
                uploaded = item.label,
            )
        },
    )

    private fun <T> work(
        uploading: Boolean = false,
        action: MediaRepository.() -> T,
        onSuccess: (T) -> Unit,
    ) {
        val active = repository ?: return
        if (state.busy) return
        state = state.copy(busy = true, uploading = uploading, error = null, uploaded = null)
        scope.launch {
            try {
                onSuccess(withContext(io) { active.action() })
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                state = state.copy(error = when (error) {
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
                state = state.copy(busy = false, uploading = false)
            }
        }
    }
}
