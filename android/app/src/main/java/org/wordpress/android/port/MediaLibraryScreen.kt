package org.wordpress.android.port

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ContentResolver
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.net.Uri
import android.provider.OpenableColumns
import android.text.format.DateUtils
import android.text.format.Formatter
import android.webkit.MimeTypeMap
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.result.PickVisualMediaRequest
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import java.io.File
import java.io.IOException
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl

@Composable
@OptIn(ExperimentalMaterial3Api::class)
internal fun MediaLibraryScreen(library: MediaLibraryViewModel, onBack: () -> Unit) {
    val state = library.state
    val selected = state.selected
    val saved = selected?.metadata
    var confirmDiscard by rememberSaveable(selected?.id) { mutableStateOf(false) }
    var viewing by rememberSaveable(selected?.id) { mutableStateOf(false) }
    var gridViewerId by rememberSaveable { mutableStateOf<Long?>(null) }
    val grid = key(state.filter) { rememberLazyGridState() }
    var search by rememberSaveable { mutableStateOf(state.query) }
    val pinSearch = LocalDensity.current.fontScale >= 1.5f &&
        LocalConfiguration.current.orientation == Configuration.ORIENTATION_PORTRAIT
    var originalAspect by rememberSaveable { mutableStateOf(false) }
    var confirmDelete by rememberSaveable(selected?.id) { mutableStateOf(false) }
    var confirmDiscardUploads by rememberSaveable { mutableStateOf(false) }
    var sharing by remember { mutableStateOf(false) }
    var shareFailed by rememberSaveable { mutableStateOf(false) }
    var confirmBulkDelete by rememberSaveable { mutableStateOf(false) }
    val draft = state.detailDraft ?: saved
    val canGoBack = !sharing && if (selected == null && !state.selecting) library.canLeaveGrid else !state.busy
    val back = {
        if (canGoBack) {
            when {
                gridViewerId != null -> gridViewerId = null
                viewing -> viewing = false
                saved != null && draft != saved -> confirmDiscard = true
                state.selecting -> {
                    shareFailed = false
                    library.cancelSelection()
                }
                selected == null && state.uploads.isNotEmpty() -> confirmDiscardUploads = true
                else -> onBack()
            }
        }
    }
    BackHandler(onBack = back)

    val context = LocalContext.current
    val resolver = context.contentResolver
    val scope = rememberCoroutineScope()
    var picking by rememberSaveable { mutableStateOf(false) }
    var chooseSource by rememberSaveable { mutableStateOf(false) }
    var showUploads by rememberSaveable { mutableStateOf(false) }
    var captureUri by rememberSaveable { mutableStateOf<Uri?>(null) }
    var sourceError by rememberSaveable { mutableStateOf<Int?>(null) }
    fun enqueue(uris: List<Uri>, captured: Boolean = false) {
        library.enqueueUploads(uris.distinct().map { uri ->
            MediaUploadInput(
                name = uri.lastPathSegment?.substringAfterLast('/')?.substringAfterLast(':'),
                release = if (captured) ({ resolver.delete(uri, null, null); Unit }) else null,
            ) {
                resolver.mediaUpload(uri).let { if (captured) it.copy(localPreview = null) else it }
            }
        })
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        picking = false
        enqueue(uris)
    }
    val photos = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) { uris ->
        picking = false
        enqueue(uris)
    }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { taken ->
        picking = false
        captureUri?.let { uri ->
            if (taken) enqueue(listOf(uri), captured = true) else resolver.delete(uri, null, null)
        }
        captureUri = null
    }
    val videoCamera = rememberLauncherForActivityResult(ActivityResultContracts.CaptureVideo()) { taken ->
        picking = false
        captureUri?.let { uri ->
            if (taken) enqueue(listOf(uri), captured = true) else resolver.delete(uri, null, null)
        }
        captureUri = null
    }
    fun startCapture(video: Boolean) {
        chooseSource = false
        if (picking) return
        sourceError = null
        try {
            val directory = File(context.cacheDir, "media-capture")
            directory.mkdirs()
            val file = File.createTempFile(if (video) "video-" else "photo-", if (video) ".mp4" else ".jpg", directory)
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.media-capture", file)
            captureUri = uri
            picking = true
            if (video) videoCamera.launch(uri) else camera.launch(uri)
        } catch (_: ActivityNotFoundException) {
            captureUri?.let { resolver.delete(it, null, null) }
            captureUri = null
            picking = false
            sourceError = R.string.media_picker_unavailable
        } catch (_: IOException) {
            sourceError = R.string.media_capture_unavailable
        }
    }
    val gridViewerItem = state.items.firstOrNull { it.id == gridViewerId }
    if (gridViewerItem != null) {
        MediaViewer(
            state.items, gridViewerItem, library::mediaAuthorization,
            onClose = { gridViewerId = null },
            onDetails = {
                gridViewerId = null
                library.select(it)
            },
        )
        return
    }
    if (selected != null && viewing) {
        MediaViewer(state.items, selected, library::mediaAuthorization, onClose = { viewing = false })
        return
    }
    Column(Modifier.fillMaxSize()) {
        FlowRow(
            Modifier.fillMaxWidth().padding(start = 12.dp, end = 16.dp, top = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(back, enabled = canGoBack) {
                Text(stringResource(when {
                    state.selecting -> R.string.media_cancel
                    selected == null -> R.string.media_back_posts
                    else -> R.string.media_back_library
                }))
            }
            if (selected == null && !state.selecting) {
                TextButton(onClick = {
                    shareFailed = false
                    library.startSelection()
                }, enabled = !state.busy && state.items.isNotEmpty()) {
                    Text(stringResource(R.string.media_select))
                }
                Box {
                    Button(onClick = { if (!picking) chooseSource = true }, enabled = !picking) {
                        Text(stringResource(R.string.media_add))
                    }
                    DropdownMenu(expanded = chooseSource, onDismissRequest = { chooseSource = false }) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.media_picker_photos)) },
                            onClick = {
                                chooseSource = false
                                if (!picking) {
                                    picking = true
                                    sourceError = null
                                    try {
                                        photos.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo))
                                    } catch (_: ActivityNotFoundException) {
                                        picking = false
                                        sourceError = R.string.media_picker_unavailable
                                    }
                                }
                            },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.media_picker_files)) },
                            onClick = {
                                chooseSource = false
                                if (!picking) {
                                    picking = true
                                    sourceError = null
                                    try {
                                        picker.launch(arrayOf("*/*"))
                                    } catch (_: ActivityNotFoundException) {
                                        picking = false
                                        sourceError = R.string.media_picker_unavailable
                                    }
                                }
                            },
                        )
                        if (context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.media_picker_camera)) },
                                onClick = { startCapture(video = false) },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.media_picker_video)) },
                                onClick = { startCapture(video = true) },
                            )
                        }
                    }
                }
            } else if (selected != null) {
                TextButton(onClick = { confirmDelete = true }, enabled = !state.busy) {
                    Text(stringResource(R.string.media_delete), color = MaterialTheme.colorScheme.error)
                }
                val url = selected.sourceUrl
                TextButton(onClick = {
                    val intent = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, url)
                    context.startActivity(Intent.createChooser(intent, null))
                }, enabled = !state.busy && !url.isNullOrBlank()) {
                    Text(stringResource(R.string.media_detail_share))
                }
            }
        }
        if (selected == null && !state.selecting && state.uploads.isNotEmpty()) {
            val failed = state.uploads.count { it.status == MediaUploadStatus.Failed }
            val active = state.uploads.size - failed
            TextButton(onClick = { showUploads = true }, modifier = Modifier.padding(horizontal = 12.dp)) {
                Text(when {
                    active == 0 -> pluralStringResource(R.plurals.media_upload_failed_count, failed, failed)
                    failed == 0 -> pluralStringResource(R.plurals.media_upload_active_count, active, active)
                    else -> stringResource(R.string.media_upload_mixed_count, active, failed)
                })
            }
        }
        if (sharing || (state.busy && !state.uploading && !state.refreshing)) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
        }
        val status = when {
            sharing -> stringResource(R.string.media_sharing)
            shareFailed && state.selecting -> stringResource(R.string.media_share_failed)
            sourceError != null -> stringResource(checkNotNull(sourceError))
            state.error != null && state.uploads.none { it.error == state.error } -> state.error
            state.uploaded != null -> stringResource(R.string.media_uploaded_status, state.uploaded)
            else -> null
        }
        if (selected == null) {
            LaunchedEffect(search, state.busy, state.selecting) {
                if (!state.busy && !state.selecting && search.trim() != state.query) {
                    delay(300)
                    if (pinSearch) grid.requestScrollToItem(0)
                    library.search(search)
                }
            }
            if (pinSearch && !state.selecting) {
                MediaSearchField(search, { search = it }, Modifier.padding(start = 20.dp, end = 20.dp, bottom = 10.dp))
            }
            Box(Modifier.weight(1f)) {
                MediaGrid(
                    state, grid, library, status, sharing, shareFailed, search, { search = it },
                    pinSearch, originalAspect, { originalAspect = !originalAspect },
                ) {
                    if (it.kind == MediaKind.Image) gridViewerId = it.id else library.select(it)
                }
            }
            if (state.selecting) {
                val items = state.items.filter { it.id in state.selection }
                val count = items.size
                val enabled = count > 0 && !state.busy && !sharing
                Column(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        if (count == 0) stringResource(R.string.media_select_items)
                        else pluralStringResource(
                            if (items.all { it.kind == MediaKind.Image }) R.plurals.media_selected_images
                            else R.plurals.media_selected_count,
                            count, count,
                        ),
                    )
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        TextButton(onClick = { confirmBulkDelete = true }, enabled = enabled) {
                            Text(stringResource(R.string.media_delete))
                        }
                        TextButton(onClick = {
                            sharing = true
                            shareFailed = false
                            scope.launch {
                                try {
                                    context.startActivity(Intent.createChooser(MediaShare.prepare(context, items, library::mediaAuthorization), null))
                                } catch (error: CancellationException) {
                                    throw error
                                } catch (_: Exception) {
                                    shareFailed = true
                                } finally {
                                    sharing = false
                                }
                            }
                        }, enabled = enabled) { Text(stringResource(R.string.media_share)) }
                    }
                }
            }
        } else {
            if (status != null) {
                MediaStatus(status, sourceError != null || state.error != null, Modifier.padding(horizontal = 20.dp))
            }
            key(selected.id) {
                MediaDetails(
                    selected, state.busy, checkNotNull(draft),
                    onTitleChange = { value -> library.editDetails { it.copy(title = value) } },
                    onCaptionChange = { value -> library.editDetails { it.copy(caption = value) } },
                    onAltTextChange = { value -> library.editDetails { it.copy(altText = value) } },
                    onDescriptionChange = { value -> library.editDetails { it.copy(description = value) } },
                    onOpenViewer = { viewing = true },
                    onSave = library::save,
                    authorization = library::mediaAuthorization,
                )
            }
        }
    }
    if (confirmBulkDelete) {
        val count = state.selection.size
        AlertDialog(
            onDismissRequest = { confirmBulkDelete = false },
            title = { Text(stringResource(R.string.media_delete_title)) },
            text = { Text(stringResource(if (count == 1) R.string.media_delete_confirmation else R.string.media_bulk_delete_confirmation)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmBulkDelete = false
                    shareFailed = false
                    library.deleteSelection()
                }) { Text(stringResource(R.string.media_delete), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { confirmBulkDelete = false }) { Text(stringResource(R.string.media_cancel)) }
            },
        )
    }
    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text(stringResource(R.string.media_delete_title)) },
            text = { Text(stringResource(R.string.media_delete_confirmation)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = false
                    library.delete()
                }) { Text(stringResource(R.string.media_delete), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = false }) { Text(stringResource(R.string.media_cancel)) }
            },
        )
    }
    if (showUploads) {
        ModalBottomSheet(onDismissRequest = { showUploads = false }) {
            Text(stringResource(R.string.media_upload_queue), Modifier.padding(horizontal = 20.dp))
            if (state.uploads.isEmpty()) {
                Text(
                    stringResource(if (state.uploaded != null) R.string.media_upload_complete else R.string.media_upload_none),
                    Modifier.padding(20.dp),
                )
            } else {
                LazyColumn(contentPadding = PaddingValues(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(state.uploads, key = MediaUploadRow::id) { row ->
                        MediaUploadCard(row, library::retryUpload, library::removeUpload, library::cancelUpload)
                    }
                }
            }
        }
    }
    if (confirmDiscardUploads) {
        AlertDialog(
            onDismissRequest = { confirmDiscardUploads = false },
            title = { Text(stringResource(R.string.media_discard_uploads_title)) },
            text = { Text(stringResource(R.string.media_discard_uploads_message)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmDiscardUploads = false
                    onBack()
                }) { Text(stringResource(R.string.media_discard)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmDiscardUploads = false }) { Text(stringResource(R.string.media_cancel)) }
            },
        )
    }
    if (confirmDiscard) {
        AlertDialog(
            onDismissRequest = { confirmDiscard = false },
            title = { Text(stringResource(R.string.media_discard_title)) },
            text = { Text(stringResource(R.string.media_discard_message)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmDiscard = false
                    onBack()
                }) {
                    Text(stringResource(R.string.media_discard), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmDiscard = false }) { Text(stringResource(R.string.media_keep_editing)) }
            },
        )
    }
}

@Composable
private fun MediaStatus(status: String, isError: Boolean, modifier: Modifier = Modifier) {
    Text(
        status,
        modifier.padding(vertical = 8.dp).semantics { liveRegion = LiveRegionMode.Polite },
        color = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
    )
}

@Composable
@OptIn(ExperimentalMaterial3Api::class)
private fun MediaGrid(
    state: MediaLibraryState,
    grid: LazyGridState,
    library: MediaLibraryViewModel,
    status: String?,
    sharing: Boolean,
    shareFailed: Boolean,
    search: String,
    onSearchChange: (String) -> Unit,
    pinSearch: Boolean,
    originalAspect: Boolean,
    onToggleAspect: () -> Unit,
    onOpen: (MediaItem) -> Unit,
) {
    var showFilter by rememberSaveable { mutableStateOf(false) }
    val labels = MediaKind.entries.map { stringResource(it.labelRes()) }
    val labelStyle = MaterialTheme.typography.labelMedium
    val textMeasurer = rememberTextMeasurer()
    val minimumTileWidth = with(LocalDensity.current) {
        labels.maxOf { textMeasurer.measure(it, style = labelStyle, maxLines = 1).size.width.toDp() }
            .coerceAtLeast(105.dp)
    }
    key(state.filter) {
        LaunchedEffect(grid, state.nextOffset, state.busy, state.error, sharing) {
            if (!state.busy && !sharing && state.hasMore && state.error == null) {
                snapshotFlow {
                    val layout = grid.layoutInfo
                    val lastVisible = layout.visibleItemsInfo.lastOrNull()?.index ?: -1
                    lastVisible >= 0 && lastVisible >= layout.totalItemsCount - 3
                }.collect { nearEnd -> if (nearEnd) library.loadMore() }
            }
        }
        PullToRefreshBox(
            isRefreshing = state.refreshing,
            onRefresh = library::refresh,
            modifier = Modifier.fillMaxSize(),
        ) {
            LazyVerticalGrid(
                state = grid,
                columns = GridCells.Adaptive(minSize = minimumTileWidth),
                contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 20.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (status != null) {
                    item(span = { GridItemSpan(maxLineSpan) }) { MediaStatus(status, state.error != null || shareFailed) }
                }
                if (!pinSearch && !state.selecting) item(span = { GridItemSpan(maxLineSpan) }) {
                    MediaSearchField(search, onSearchChange)
                }
                item(span = { GridItemSpan(maxLineSpan) }) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            stringResource(R.string.media_library),
                            Modifier.weight(1f),
                            style = MaterialTheme.typography.headlineMedium,
                        )
                        if (!state.selecting) {
                            TextButton(library::refresh, enabled = !state.busy) { Text(stringResource(R.string.media_refresh)) }
                        }
                    }
                }
                if (search.isBlank() && !state.selecting) {
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Box {
                                TextButton(onClick = { showFilter = true }, enabled = !state.busy) {
                                    Text(stringResource(R.string.media_filter_menu, stringResource(state.filter.labelRes())))
                                }
                                DropdownMenu(expanded = showFilter, onDismissRequest = { showFilter = false }) {
                                    (listOf(null) + MediaKind.entries).forEach { kind ->
                                        DropdownMenuItem(
                                            text = { Text(stringResource(kind.labelRes())) },
                                            onClick = {
                                                showFilter = false
                                                library.filter(kind)
                                            },
                                        )
                                    }
                                }
                            }
                            TextButton(onToggleAspect) {
                                Text(stringResource(if (originalAspect) R.string.media_grid_square else R.string.media_grid_original))
                            }
                        }
                    }
                }
                if (state.items.isEmpty() && !state.busy && !state.hasMore && state.error == null && search.trim() == state.query) {
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        Column {
                            Text(
                                if (state.query.isNotEmpty()) stringResource(R.string.media_search_empty, state.query)
                                else stringResource(if (state.filter == null) R.string.media_empty else R.string.media_filter_empty),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            if (state.query.isNotEmpty()) Text(stringResource(R.string.media_search_suggestion))
                        }
                    }
                }
                items(state.items, key = MediaItem::id) { item ->
                    val isSelected = item.id in state.selection
                    Card(
                        modifier = Modifier.combinedClickable(
                            enabled = !state.busy && !sharing,
                            onClick = { if (state.selecting) library.toggleSelection(item) else onOpen(item) },
                            onLongClickLabel = stringResource(R.string.media_select),
                            onLongClick = {
                                if (!state.selecting) library.startSelection()
                                library.toggleSelection(item)
                            },
                        ).semantics { if (state.selecting) selected = isSelected },
                        colors = CardDefaults.cardColors(
                            containerColor = if (isSelected) MaterialTheme.colorScheme.primaryContainer
                            else MaterialTheme.colorScheme.surfaceVariant,
                        ),
                    ) {
                        Box {
                            MediaPreview(
                                item,
                                Modifier.fillMaxWidth().then(if (originalAspect) Modifier else Modifier.aspectRatio(1f)),
                                contentScale = if (originalAspect) ContentScale.Fit else ContentScale.Crop,
                                originalAspect = originalAspect,
                                authorization = library::mediaAuthorization,
                            )
                            if (item.kind == MediaKind.Video && item.durationSeconds != null) {
                                Surface(
                                    modifier = Modifier.align(Alignment.BottomEnd).padding(6.dp),
                                    shape = MaterialTheme.shapes.small,
                                    color = MaterialTheme.colorScheme.inverseSurface,
                                    contentColor = MaterialTheme.colorScheme.inverseOnSurface,
                                ) {
                                    Text(
                                        DateUtils.formatElapsedTime(item.durationSeconds.toLong()).let {
                                            if (item.durationSeconds < 3_600 && it.startsWith('0')) it.drop(1) else it
                                        },
                                        Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                        style = MaterialTheme.typography.labelSmall,
                                    )
                                }
                            }
                        }
                        Text(
                            item.label.ifBlank { stringResource(R.string.media_untitled) },
                            Modifier.padding(horizontal = 8.dp, vertical = 10.dp),
                            style = MaterialTheme.typography.labelMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun MediaSearchField(search: String, onSearchChange: (String) -> Unit, modifier: Modifier = Modifier) {
    OutlinedTextField(
        value = search,
        onValueChange = onSearchChange,
        label = { Text(stringResource(R.string.media_search_filename)) },
        modifier = modifier.fillMaxWidth(),
        singleLine = true,
        trailingIcon = if (search.isNotEmpty()) {
            { TextButton(onClick = { onSearchChange("") }) { Text(stringResource(R.string.media_clear_search)) } }
        } else null,
    )
}

@Composable
private fun MediaUploadCard(row: MediaUploadRow, retry: (Long) -> Unit, remove: (Long) -> Unit, cancel: (Long) -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(row.name ?: stringResource(R.string.media_upload_attachment), maxLines = 1, overflow = TextOverflow.Ellipsis)
            when (row.status) {
                MediaUploadStatus.Queued -> Text(stringResource(R.string.media_upload_queued))
                MediaUploadStatus.Uploading -> {
                    Text(stringResource(R.string.media_uploading))
                    val progress = row.progress
                    if (progress == null) LinearProgressIndicator(Modifier.fillMaxWidth())
                    else LinearProgressIndicator(progress = { progress / 100f }, modifier = Modifier.fillMaxWidth())
                    TextButton(onClick = { cancel(row.id) }) { Text(stringResource(R.string.media_cancel)) }
                }
                MediaUploadStatus.Failed -> {
                    row.error?.let { MediaStatus(it, true) }
                    FlowRow {
                        TextButton(onClick = { retry(row.id) }) { Text(stringResource(R.string.media_upload_retry)) }
                        TextButton(onClick = { remove(row.id) }) { Text(stringResource(R.string.media_upload_remove)) }
                    }
                }
            }
        }
    }
}

@Composable
private fun MediaDetails(
    item: MediaItem,
    busy: Boolean,
    draft: MediaMetadata,
    onTitleChange: (String) -> Unit,
    onCaptionChange: (String) -> Unit,
    onAltTextChange: (String) -> Unit,
    onDescriptionChange: (String) -> Unit,
    onOpenViewer: () -> Unit,
    onSave: (MediaMetadata) -> Unit,
    authorization: (HttpUrl) -> String?,
) {
    var copied by rememberSaveable(item.sourceUrl) { mutableStateOf(false) }
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val context = LocalContext.current

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(item.label.ifBlank { stringResource(R.string.media_untitled) }, style = MaterialTheme.typography.headlineSmall)
        val openViewer = stringResource(R.string.media_open_viewer)
        val preview = Modifier.fillMaxWidth().heightIn(min = 120.dp, max = 300.dp).aspectRatio(1.5f)
        MediaPreview(
            item,
            if (item.kind == MediaKind.Image || item.kind == MediaKind.Video) {
                preview.clickable(enabled = !busy, onClickLabel = openViewer, onClick = onOpenViewer)
            } else preview,
            authorization = authorization,
        )
        if (item.kind == MediaKind.Image || item.kind == MediaKind.Video) {
            TextButton(onClick = onOpenViewer, enabled = !busy) { Text(openViewer) }
        }
        OutlinedTextField(
            draft.title, onTitleChange, Modifier.fillMaxWidth(),
            enabled = !busy, singleLine = true, label = { Text(stringResource(R.string.media_title)) },
        )
        OutlinedTextField(
            draft.caption, onCaptionChange, Modifier.fillMaxWidth(),
            enabled = !busy, label = { Text(stringResource(R.string.media_caption)) },
        )
        OutlinedTextField(
            draft.description, onDescriptionChange, Modifier.fillMaxWidth(),
            enabled = !busy, label = { Text(stringResource(R.string.media_description)) },
        )
        if (item.kind == MediaKind.Image) {
            OutlinedTextField(
                draft.altText, onAltTextChange, Modifier.fillMaxWidth(),
                enabled = !busy, label = { Text(stringResource(R.string.media_alt_text)) },
            )
        }
        item.sourceUrl?.let { url ->
            val copyLabel = stringResource(R.string.media_copy_url)
            Column(Modifier.fillMaxWidth().clickable(onClickLabel = copyLabel) {
                scope.launch {
                    clipboard.setClipEntry(ClipEntry(ClipData.newPlainText(item.fileName, url)))
                    copied = true
                }
            }) {
                Text(stringResource(if (copied) R.string.media_url_copied else R.string.media_detail_url))
                Text(url, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        Text(stringResource(R.string.media_detail_name, item.fileName))
        val fileType = item.fileName.substringAfterLast('.', "").uppercase().ifBlank { item.mimeType }
        Text(stringResource(R.string.media_detail_type, fileType))
        item.sizeBytes?.let {
            Text(stringResource(R.string.media_file_size, Formatter.formatShortFileSize(context, it)))
        }
        if (item.kind == MediaKind.Image || item.kind == MediaKind.Video) {
            Text(stringResource(R.string.media_dimensions, item.width ?: 0, item.height ?: 0))
        }
        item.uploadedAt?.let {
            val formatter = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)
                .withDisplayLocale(LocalConfiguration.current.locales[0])
            Text(stringResource(R.string.media_detail_uploaded, it.format(formatter)))
        }
        Button(onClick = { onSave(draft) }, enabled = !busy && draft != item.metadata) {
            Text(stringResource(R.string.media_save))
        }
    }
}

@Composable
internal fun MediaPreview(
    item: MediaItem,
    modifier: Modifier,
    contentScale: ContentScale = ContentScale.Fit,
    fullSize: Boolean = false,
    originalAspect: Boolean = false,
    authorization: (HttpUrl) -> String? = { null },
) {
    val context = LocalContext.current
    val videoHeaders = videoFrameHeaders(item, authorization)
    var bitmap by remember(item.thumbnail, item.sourceUrl, item.kind, fullSize, videoHeaders) {
        mutableStateOf<Bitmap?>(MediaThumbnails.cached(item, fullSize, videoHeaders))
    }
    LaunchedEffect(item.thumbnail, item.sourceUrl, item.kind, fullSize, videoHeaders) {
        if (bitmap == null) {
            suspend fun load() = withContext(Dispatchers.IO) { MediaThumbnails.load(context, item, fullSize, videoHeaders) }
            bitmap = load()
            if (bitmap == null && !fullSize && item.kind == MediaKind.Image && (item.thumbnail != null || item.sourceUrl != null)) {
                delay(1_500)
                bitmap = load()
            }
        }
    }
    val aspect = if (originalAspect) {
        val width = item.width ?: bitmap?.width
        val height = item.height ?: bitmap?.height
        if (width != null && height != null && width > 0 && height > 0) width.toFloat() / height else 1f
    } else null
    Surface(aspect?.let { modifier.aspectRatio(it) } ?: modifier, color = MaterialTheme.colorScheme.secondaryContainer) {
        val image = bitmap
        if (image != null) {
            Image(image.asImageBitmap(), contentDescription = null, modifier = Modifier.fillMaxSize(), contentScale = contentScale)
        } else {
            Box(contentAlignment = Alignment.Center) {
                Text(
                    stringResource(item.kind.labelRes()),
                    style = MaterialTheme.typography.labelMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

private fun MediaKind?.labelRes(): Int = when (this) {
    null -> R.string.media_filter_all
    MediaKind.Image -> R.string.media_filter_images
    MediaKind.Video -> R.string.media_filter_videos
    MediaKind.Audio -> R.string.media_filter_audio
    MediaKind.Document -> R.string.media_filter_documents
}

internal fun ContentResolver.mediaUpload(uri: Uri): MediaUpload {
    val info = query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { cursor ->
        if (!cursor.moveToFirst()) return@use null
        val nameColumn = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
        val sizeColumn = cursor.getColumnIndex(OpenableColumns.SIZE)
        val name = if (nameColumn >= 0) cursor.getString(nameColumn) else null
        val size = if (sizeColumn >= 0 && !cursor.isNull(sizeColumn)) cursor.getLong(sizeColumn) else -1L
        name to size
    }
    val name = info?.first?.substringAfterLast('/')?.substringAfterLast('\\')?.takeIf(String::isNotBlank)
        ?: "attachment"
    val mimeType = getType(uri)?.takeUnless { it == "application/octet-stream" }
        ?: MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase())
        ?: "application/octet-stream"
    return MediaUpload(
        fileName = name,
        mimeType = mimeType,
        open = { openInputStream(uri) ?: throw IOException("The selected file could not be opened.") },
        size = info?.second?.takeIf { it >= 0 } ?: -1L,
        localPreview = uri.toString(),
    )
}
