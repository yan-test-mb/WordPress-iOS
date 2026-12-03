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
    val query: String = "",
    val items: List<MediaItem> = emptyList(),
    val selected: MediaItem? = null,
    val detailDraft: MediaMetadata? = null,
    val nextOffset: Int? = null,
    val busy: Boolean = false,
    val refreshing: Boolean = false,
    val uploading: Boolean = false,
    val error: String? = null,
    val uploaded: String? = null,
    val uploads: List<MediaUploadRow> = emptyList(),
    val selecting: Boolean = false,
    val selection: Set<Long> = emptySet(),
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
    private var read: MediaRequest? = null
    private var activeUpload: ActiveUpload? = null
    private data class ActiveUpload(val id: Long, val input: MediaUploadInput, val request: MediaRequest = MediaRequest())
    var state by mutableStateOf(MediaLibraryState())
        private set

    val canLeaveGrid: Boolean get() = !state.busy || read != null

    fun open(repository: MediaRepository, detail: MediaDetailDraft? = null, query: String = "") {
        close()
        this.repository = repository
        state = if (detail == null) {
            MediaLibraryState(query = query)
        } else {
            MediaLibraryState(filter = detail.filter, query = detail.query, selected = detail.item, detailDraft = detail.metadata)
        }
        load()
    }

    fun close() {
        read?.cancel()
        read = null
        repository = null
        activeUpload?.let {
            it.request.cancel()
            uploadInputs.remove(it.id)
        }
        activeUpload = null
        uploadInputs.values.forEach { it.release?.invoke() }
        uploadInputs.clear()
        state = MediaLibraryState()
    }

    fun mediaAuthorization(url: HttpUrl): String? = repository?.mediaAuthorization(url)

    fun refresh() {
        if (!state.selecting) load(refreshing = true)
    }

    fun filter(kind: MediaKind?) {
        if (state.busy || kind == state.filter) return
        state = MediaLibraryState(filter = kind, query = state.query, uploads = state.uploads)
        load()
    }

    fun search(query: String) {
        val normalized = query.trim()
        if (state.busy || normalized == state.query) return
        state = MediaLibraryState(filter = state.filter, query = normalized, uploads = state.uploads)
        load()
    }

    fun loadMore() {
        state.nextOffset?.let { load(it) }
    }

    private fun load(offset: Int? = null, refreshing: Boolean = false) {
        if (state.busy || repository == null) return
        val query = state.query
        val kind = state.filter.takeIf { query.isEmpty() }
        val pendingRead = MediaRequest()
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
        if (!state.busy) state = state.copy(selected = item, detailDraft = item.metadata, error = null, uploaded = null)
    }

    fun editDetails(change: (MediaMetadata) -> MediaMetadata) {
        if (state.selected != null && !state.busy) {
            state.detailDraft?.let { state = state.copy(detailDraft = change(it)) }
        }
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
        if (state.selecting) {
            cancelSelection()
            return true
        }
        if (!canLeaveGrid) return true
        val item = state.selected ?: return false
        state = state.copy(
            selected = null,
            detailDraft = null,
            items = if (item.matchesSearch(state.query)) state.items else state.items.filterNot { it.id == item.id },
            error = null,
        )
        return true
    }

    fun save(metadata: MediaMetadata) {
        val item = state.selected ?: return
        work(
            action = { update(item, metadata) },
            onSuccess = { updated ->
                state = state.copy(
                    selected = updated,
                    detailDraft = updated.metadata,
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
                    detailDraft = null,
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

    fun cancelUpload(id: Long) {
        val upload = activeUpload?.takeIf { it.id == id } ?: return
        upload.request.cancel()
        uploadInputs.remove(id)
        state = state.copy(uploads = state.uploads.filterNot { it.id == id })
    }

    private fun updateUpload(id: Long, update: (MediaUploadRow) -> MediaUploadRow) {
        state = state.copy(uploads = state.uploads.map { if (it.id == id) update(it) else it })
    }

    private fun startNextUpload() {
        if (state.busy) return
        val row = state.uploads.firstOrNull { it.status == MediaUploadStatus.Queued } ?: return
        val input = uploadInputs[row.id] ?: return
        val pendingUpload = ActiveUpload(row.id, input)
        activeUpload = pendingUpload
        updateUpload(row.id) { it.copy(status = MediaUploadStatus.Uploading) }
        work(
            pendingUpload = pendingUpload,
            action = {
                pendingUpload.request.ensureActive()
                val file = input.load()
                scope.launch { updateUpload(row.id) { it.copy(name = file.fileName) } }
                var lastPercent = -1
                upload(file.copy(request = pendingUpload.request, onProgress = { bytes ->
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
                val kind = state.filter.takeIf { state.query.isEmpty() }
                val visible = (kind == null || kind == item.kind) && item.matchesSearch(state.query)
                val queryKind = kind.queryKind()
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
            onCancelled = { item -> delete(item.id) },
        )
    }

    private fun <T> work(
        refreshing: Boolean = false,
        pendingRead: MediaRequest? = null,
        pendingUpload: ActiveUpload? = null,
        action: MediaRepository.() -> T,
        onSuccess: (T) -> Unit,
        onFailure: ((String) -> Unit)? = null,
        onCancelled: (MediaRepository.(T) -> Unit)? = null,
    ) {
        val active = repository ?: return
        fun isCurrent() = repository === active && read === pendingRead && activeUpload === pendingUpload
        val uploading = pendingUpload != null
        if (state.busy) return
        state = state.copy(busy = true, uploading = uploading, refreshing = refreshing, error = null, uploaded = null)
        scope.launch {
            try {
                val result = withContext(io) { active.action() }
                if (pendingUpload?.request?.cancelled == true) {
                    if (onCancelled != null) withContext(io) { active.onCancelled(result) }
                } else if (isCurrent()) {
                    onSuccess(result)
                }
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
                if (isCurrent() && pendingUpload?.request?.cancelled != true) {
                    state = state.copy(error = message)
                    onFailure?.invoke(message)
                }
            } finally {
                if (pendingUpload?.request?.cancelled == true) pendingUpload.input.release?.invoke()
                if (isCurrent()) {
                    read = null
                    activeUpload = null
                    state = state.copy(busy = false, uploading = false, refreshing = false)
                    startNextUpload()
                }
            }
        }
    }
}
