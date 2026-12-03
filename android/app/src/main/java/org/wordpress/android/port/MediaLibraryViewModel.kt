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
    val items: List<MediaItem> = emptyList(),
    val selected: MediaItem? = null,
    val page: Int = 0,
    val hasMore: Boolean = false,
    val busy: Boolean = false,
    val uploading: Boolean = false,
    val error: String? = null,
    val uploaded: String? = null,
)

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

    fun refresh() = load(state.filter, 1)

    fun filter(kind: MediaKind?) {
        if (state.busy || kind == state.filter) return
        state = MediaLibraryState(filter = kind)
        load(kind, 1)
    }

    fun loadMore() {
        if (state.hasMore) load(state.filter, state.page + 1)
    }

    private fun load(kind: MediaKind?, page: Int) = work(
        action = { list(page, kind) },
        onSuccess = { result ->
            state = state.copy(
                page = page,
                items = if (page == 1) result.items else (state.items + result.items).distinctBy(MediaItem::id),
                hasMore = result.hasMore,
            )
        },
    )

    fun select(item: MediaItem) {
        if (!state.busy) state = state.copy(selected = item, error = null, uploaded = null)
    }

    fun back(): Boolean {
        if (state.busy) return true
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
                state = state.copy(selected = null, items = state.items.filterNot { it.id == item.id })
            },
            reload = state.hasMore,
        )
    }

    fun upload(file: () -> MediaUpload) = work(
        uploading = true,
        action = { upload(file()) },
        onSuccess = { item ->
            val visible = state.filter == null || state.filter == item.kind
            state = state.copy(
                items = if (visible) (listOf(item) + state.items).distinctBy(MediaItem::id) else state.items,
                uploaded = item.label,
            )
        },
    )

    private fun <T> work(
        uploading: Boolean = false,
        action: MediaRepository.() -> T,
        onSuccess: (T) -> Unit,
        reload: Boolean = false,
    ) {
        val active = repository ?: return
        if (state.busy) return
        state = state.copy(busy = true, uploading = uploading, error = null, uploaded = null)
        scope.launch {
            var succeeded = false
            try {
                onSuccess(withContext(io) { active.action() })
                succeeded = true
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
            if (succeeded && reload) refresh()
        }
    }
}
