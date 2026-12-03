package org.wordpress.android.port

import android.content.ContentResolver
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.io.IOException
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun MediaLibraryScreen(library: MediaLibraryViewModel, onBack: () -> Unit) {
    val state = library.state
    val selected = state.selected
    val saved = selected?.metadata
    var title by rememberSaveable(selected?.id, saved?.title) { mutableStateOf(saved?.title.orEmpty()) }
    var caption by rememberSaveable(selected?.id, saved?.caption) { mutableStateOf(saved?.caption.orEmpty()) }
    var altText by rememberSaveable(selected?.id, saved?.altText) { mutableStateOf(saved?.altText.orEmpty()) }
    var confirmDiscard by rememberSaveable(selected?.id) { mutableStateOf(false) }
    var sharing by remember { mutableStateOf(false) }
    var shareFailed by rememberSaveable { mutableStateOf(false) }
    var confirmBulkDelete by rememberSaveable { mutableStateOf(false) }
    val draft = MediaMetadata(title, caption, altText)
    val back = {
        if (!state.busy && !sharing) {
            if (saved != null && draft != saved) confirmDiscard = true else onBack()
        }
    }
    BackHandler(onBack = back)

    val context = LocalContext.current
    val resolver = context.contentResolver
    val scope = rememberCoroutineScope()
    var picking by rememberSaveable { mutableStateOf(false) }
    var pendingUpload by rememberSaveable { mutableStateOf<Uri?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        picking = false
        pendingUpload = uri
    }
    LaunchedEffect(pendingUpload, state.busy) {
        if (!state.busy) {
            pendingUpload?.let { uri ->
                pendingUpload = null
                library.upload { resolver.mediaUpload(uri) }
            }
        }
    }
    Column(Modifier.fillMaxSize()) {
        FlowRow(
            Modifier.fillMaxWidth().padding(start = 12.dp, end = 16.dp, top = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            if (state.selecting) {
                TextButton(onClick = {
                    shareFailed = false
                    library.cancelSelection()
                }, enabled = !state.busy && !sharing) { Text(stringResource(R.string.media_cancel)) }
            } else {
                TextButton(back, enabled = !state.busy) {
                    Text(stringResource(if (selected == null) R.string.media_back_posts else R.string.media_back_library))
                }
            }
            if (selected == null && !state.selecting) {
                TextButton(onClick = {
                    shareFailed = false
                    library.startSelection()
                }, enabled = !state.busy && state.items.isNotEmpty()) { Text(stringResource(R.string.media_select)) }
                Button(
                    onClick = {
                        if (!picking) {
                            picking = true
                            picker.launch(arrayOf("*/*"))
                        }
                    },
                    enabled = !state.busy && !picking,
                ) {
                    Text(stringResource(R.string.media_add))
                }
            }
        }
        if (state.busy || sharing) LinearProgressIndicator(Modifier.fillMaxWidth())
        val status = when {
            sharing -> stringResource(R.string.media_sharing)
            shareFailed && state.selecting -> stringResource(R.string.media_share_failed)
            state.uploading -> stringResource(R.string.media_uploading)
            state.error != null -> state.error
            state.uploaded != null -> stringResource(R.string.media_uploaded_status, state.uploaded)
            else -> null
        }
        if (selected == null) {
            Box(Modifier.weight(1f)) { MediaGrid(state, library, status, sharing) }
            if (state.selecting) {
                val items = state.items.filter { it.id in state.selection }
                val count = items.size
                val enabled = count > 0 && !state.busy && !sharing
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(onClick = { confirmBulkDelete = true }, enabled = enabled) {
                        Text(stringResource(R.string.media_delete))
                    }
                    Text(
                        if (count == 0) stringResource(R.string.media_select_items)
                        else pluralStringResource(
                            if (items.all { it.kind == MediaKind.Image }) R.plurals.media_selected_images
                            else R.plurals.media_selected_count,
                        count, count,
                    ),
                        modifier = Modifier.weight(1f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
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
        } else {
            if (status != null) {
                MediaStatus(status, state.error != null, Modifier.padding(horizontal = 20.dp))
            }
            key(selected.id) {
                MediaDetails(
                    selected, state.busy, draft,
                    onTitleChange = { title = it },
                    onCaptionChange = { caption = it },
                    onAltTextChange = { altText = it },
                    onSave = library::save,
                    onDelete = library::delete,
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
private fun MediaGrid(state: MediaLibraryState, library: MediaLibraryViewModel, status: String?, sharing: Boolean) {
    val filterScroll = rememberScrollState()
    val labels = MediaKind.entries.map { stringResource(it.labelRes()) }
    val labelStyle = MaterialTheme.typography.labelMedium
    val textMeasurer = rememberTextMeasurer()
    val minimumTileWidth = with(LocalDensity.current) {
        labels.maxOf { textMeasurer.measure(it, style = labelStyle, maxLines = 1).size.width.toDp() }
            .coerceAtLeast(105.dp)
    }
    key(state.filter) {
        LazyVerticalGrid(
            columns = GridCells.Adaptive(minSize = minimumTileWidth),
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 20.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (status != null) {
                item(span = { GridItemSpan(maxLineSpan) }) { MediaStatus(status, state.error != null) }
            }
            item(span = { GridItemSpan(maxLineSpan) }) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        stringResource(R.string.media_library),
                        Modifier.weight(1f),
                        style = MaterialTheme.typography.headlineMedium,
                    )
                    if (!state.selecting) {
                        TextButton(library::refresh, enabled = !state.busy) {
                            Text(stringResource(R.string.media_refresh))
                        }
                    }
                }
            }
            if (!state.selecting) item(span = { GridItemSpan(maxLineSpan) }) {
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(filterScroll),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    (listOf(null) + MediaKind.entries).forEach { kind ->
                        FilterChip(
                            selected = state.filter == kind,
                            onClick = { library.filter(kind) },
                            label = { Text(stringResource(kind.labelRes())) },
                            enabled = !state.busy,
                        )
                    }
                }
            }
            if (state.items.isEmpty() && !state.busy && !state.hasMore && state.error == null) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    Text(
                        stringResource(if (state.filter == null) R.string.media_empty else R.string.media_filter_empty),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            items(state.items, key = MediaItem::id) { item ->
                val isSelected = item.id in state.selection
                val selectLabel = stringResource(R.string.media_select)
                Card(
                    modifier = Modifier.combinedClickable(
                        enabled = !state.busy && !sharing,
                        onClick = { if (state.selecting) library.toggleSelection(item) else library.select(item) },
                        onLongClickLabel = selectLabel,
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
                    MediaPreview(item, Modifier.fillMaxWidth().aspectRatio(1f), contentScale = ContentScale.Crop)
                    Text(
                        item.label.ifBlank { stringResource(R.string.media_untitled) },
                        Modifier.padding(horizontal = 8.dp, vertical = 10.dp),
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (state.hasMore) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    TextButton(library::loadMore, enabled = !state.busy && !sharing) {
                        Text(stringResource(R.string.media_load_more))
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
    onSave: (MediaMetadata) -> Unit,
    onDelete: () -> Unit,
) {
    var confirmDelete by rememberSaveable { mutableStateOf(false) }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(item.label.ifBlank { stringResource(R.string.media_untitled) }, style = MaterialTheme.typography.headlineSmall)
        MediaPreview(item, Modifier.fillMaxWidth().heightIn(min = 120.dp, max = 300.dp).aspectRatio(1.5f))
        val metadata = listOfNotNull(
            item.fileName.takeIf(String::isNotBlank),
            item.mimeType.takeIf(String::isNotBlank),
            if (item.width != null && item.height != null) {
                stringResource(R.string.media_dimensions, item.width, item.height)
            } else null,
            item.uploadedAt?.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)),
        )
        if (metadata.isNotEmpty()) {
            Text(metadata.joinToString(" · "), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        OutlinedTextField(
            draft.title, onTitleChange, Modifier.fillMaxWidth(),
            enabled = !busy, singleLine = true, label = { Text(stringResource(R.string.media_title)) },
        )
        OutlinedTextField(
            draft.caption, onCaptionChange, Modifier.fillMaxWidth(),
            enabled = !busy, label = { Text(stringResource(R.string.media_caption)) },
        )
        if (item.kind == MediaKind.Image) {
            OutlinedTextField(
                draft.altText, onAltTextChange, Modifier.fillMaxWidth(),
                enabled = !busy, label = { Text(stringResource(R.string.media_alt_text)) },
            )
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            TextButton(onClick = { confirmDelete = true }, enabled = !busy) {
                Text(stringResource(R.string.media_delete), color = MaterialTheme.colorScheme.error)
            }
            Button(onClick = { onSave(draft) }, enabled = !busy && draft != item.metadata) {
                Text(stringResource(R.string.media_save))
            }
        }
    }
    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text(stringResource(R.string.media_delete_title)) },
            text = { Text(stringResource(R.string.media_delete_confirmation)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = false
                    onDelete()
                }) {
                    Text(stringResource(R.string.media_delete), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = false }) { Text(stringResource(R.string.media_cancel)) }
            },
        )
    }
}

@Composable
private fun MediaPreview(item: MediaItem, modifier: Modifier, contentScale: ContentScale = ContentScale.Fit) {
    val resolver = LocalContext.current.contentResolver
    val bitmap by produceState<Bitmap?>(null, item.thumbnail, item.kind) {
        value = null
        if (item.thumbnail != null) {
            value = withContext(Dispatchers.IO) { MediaThumbnails.load(resolver, item) }
        }
    }
    Surface(modifier, color = MaterialTheme.colorScheme.secondaryContainer) {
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
