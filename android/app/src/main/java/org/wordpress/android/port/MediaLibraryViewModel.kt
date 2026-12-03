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
    val nextOffset: Int? = null,
    val busy: Boolean = false,
    val uploading: Boolean = false,
    val error: String? = null,
    val uploaded: String? = null,
    val uploads: List<MediaUploadRow> = emptyList(),
) {
    val hasMore: Boolean get() = nextOffset != null
}

internal enum class MediaUploadStatus { Queued, Uploading, Failed }

internal data class MediaUploadInput(
    val name: String? = null,
    val release: (() -> Unit)? = null,
    val load: () -> MediaUpload,
)

internal data class MediaUploadRow(
    val id: Long,
    val name: String?,
    val status: MediaUploadStatus = MediaUploadStatus.Queued,
    val progress: Int? = null,
    val error: String? = null,
)

internal class MediaLibraryViewModel(
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    private var repository: MediaRepository? = null
    private var nextUploadId = 0L
    private val uploadInputs = mutableMapOf<Long, MediaUploadInput>()
    var state by mutableStateOf(MediaLibraryState())
        private set

    fun open(repository: MediaRepository) {
        close()
        this.repository = repository
        refresh()
    }

    fun close() {
        repository = null
        uploadInputs.values.forEach { it.release?.invoke() }
        uploadInputs.clear()
        state = MediaLibraryState()
    }

    fun refresh() = load(state.filter)

    fun filter(kind: MediaKind?) {
        if (state.busy || kind == state.filter) return
        state = MediaLibraryState(filter = kind, uploads = state.uploads)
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
                state = state.copy(
                    selected = null,
                    items = state.items.filterNot { it.id == item.id },
                    nextOffset = state.nextOffset?.let { (it - 1).coerceAtLeast(0) },
                )
            },
        )
    }

    fun upload(file: () -> MediaUpload) = enqueueUploads(listOf(MediaUploadInput(load = file)))

    fun enqueueUploads(inputs: List<MediaUploadInput>) {
        if (repository == null) {
            inputs.forEach { it.release?.invoke() }
            return
        }
        val rows = inputs.map { input ->
            val id = nextUploadId++
            uploadInputs[id] = input
            MediaUploadRow(id, input.name)
        }
        state = state.copy(uploads = state.uploads + rows)
        startNextUpload()
    }

    fun retryUpload(id: Long) {
        val row = state.uploads.firstOrNull { it.id == id && it.status == MediaUploadStatus.Failed } ?: return
        updateUpload(id) { row.copy(status = MediaUploadStatus.Queued, error = null, progress = null) }
        state = state.copy(error = null)
        startNextUpload()
    }

    fun removeUpload(id: Long) {
        if (state.uploads.none { it.id == id && it.status == MediaUploadStatus.Failed }) return
        uploadInputs.remove(id)?.release?.invoke()
        state = state.copy(uploads = state.uploads.filterNot { it.id == id }, error = null)
    }

    private fun updateUpload(id: Long, update: (MediaUploadRow) -> MediaUploadRow) {
        state = state.copy(uploads = state.uploads.map { if (it.id == id) update(it) else it })
    }

    private fun startNextUpload() {
        if (state.busy) return
        val row = state.uploads.firstOrNull { it.status == MediaUploadStatus.Queued } ?: return
        val input = uploadInputs[row.id] ?: return
        updateUpload(row.id) { it.copy(status = MediaUploadStatus.Uploading) }
        work(
            uploading = true,
            action = {
                val file = input.load()
                scope.launch { updateUpload(row.id) { it.copy(name = file.fileName) } }
                var lastPercent = -1
                upload(file.copy(onProgress = { bytes ->
                    if (file.size > 0) {
                        val percent = (100 * bytes.toDouble() / file.size).toInt().coerceIn(0, 100)
                        if (percent != lastPercent) {
                            lastPercent = percent
                            scope.launch {
                                updateUpload(row.id) {
                                    if (it.status == MediaUploadStatus.Uploading) it.copy(progress = percent) else it
                                }
                            }
                        }
                    }
                }))
            },
            onSuccess = { item ->
                val visible = state.filter == null || state.filter == item.kind
                val queryKind = state.filter.queryKind()
                state = state.copy(
                    items = if (visible) (listOf(item) + state.items).distinctBy(MediaItem::id) else state.items,
                    nextOffset = state.nextOffset?.let { if (queryKind == null || queryKind == item.kind) it + 1 else it },
                    uploaded = item.label,
                    uploads = state.uploads.filterNot { it.id == row.id },
                )
                uploadInputs.remove(row.id)?.release?.invoke()
            },
            onFailure = { error ->
                updateUpload(row.id) { it.copy(status = MediaUploadStatus.Failed, error = error) }
            },
        )
    }

    private fun <T> work(
        uploading: Boolean = false,
        action: MediaRepository.() -> T,
        onSuccess: (T) -> Unit,
        onFailure: ((String) -> Unit)? = null,
    ) {
        val active = repository ?: return
        if (state.busy) return
        state = state.copy(busy = true, uploading = uploading, error = null, uploaded = null)
        scope.launch {
            try {
                val result = withContext(io) { active.action() }
                if (repository === active) onSuccess(result)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                val message = when (error) {
                    is WordPressRequestException -> when (error.status) {
                        404 -> "WordPress couldn't find the media item or endpoint."
                        413 -> "The file is bigger than this site allows."
                        else -> error.message ?: "Something went wrong. Try again."
                    }
                    is JSONException -> "The site returned an unexpected media response."
                    is IOException -> if (uploading) "Couldn't upload the file. Check the file and connection."
                        else "Couldn't connect to the site. Check your connection."
                    is SecurityException -> "Couldn't read the selected file."
                    else -> "Something went wrong. Try again."
                }
                if (repository === active) {
                    state = state.copy(error = message)
                    onFailure?.invoke(message)
                }
            } finally {
                if (repository === active) {
                    state = state.copy(busy = false, uploading = false)
                    startNextUpload()
                }
            }
        }
    }
}
