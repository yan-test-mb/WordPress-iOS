package org.wordpress.android.port

import android.content.ClipData
import android.content.ContentResolver
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.provider.OpenableColumns
import android.text.format.Formatter
import android.webkit.MimeTypeMap
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.io.IOException
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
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
    var description by rememberSaveable(selected?.id, saved?.description) { mutableStateOf(saved?.description.orEmpty()) }
    var confirmDiscard by rememberSaveable(selected?.id) { mutableStateOf(false) }
    var viewing by rememberSaveable(selected?.id) { mutableStateOf(false) }
    var confirmDelete by rememberSaveable(selected?.id) { mutableStateOf(false) }
    val draft = MediaMetadata(title, caption, altText, description)
    val back = {
        if (!state.busy) {
            when {
                viewing -> viewing = false
                saved != null && draft != saved -> confirmDiscard = true
                else -> onBack()
            }
        }
    }
    BackHandler(onBack = back)

    val resolver = LocalContext.current.contentResolver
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
            TextButton(back, enabled = !state.busy) {
                Text(stringResource(if (selected == null) R.string.media_back_posts else R.string.media_back_library))
            }
            if (selected == null) {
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
            } else {
                val context = LocalContext.current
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
        if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        val status = when {
            state.uploading -> stringResource(R.string.media_uploading)
            state.error != null -> state.error
            state.uploaded != null -> stringResource(R.string.media_uploaded_status, state.uploaded)
            else -> null
        }
        if (selected == null) {
            MediaGrid(state, library, status)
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
                    onDescriptionChange = { description = it },
                    onOpenViewer = { viewing = true },
                    onSave = library::save,
                )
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
                    library.delete()
                }) { Text(stringResource(R.string.media_delete), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = false }) { Text(stringResource(R.string.media_cancel)) }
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
private fun MediaGrid(state: MediaLibraryState, library: MediaLibraryViewModel, status: String?) {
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
                    TextButton(library::refresh, enabled = !state.busy) { Text(stringResource(R.string.media_refresh)) }
                }
            }
            item(span = { GridItemSpan(maxLineSpan) }) {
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
                Card(onClick = { library.select(item) }, enabled = !state.busy) {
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
                    TextButton(library::loadMore, enabled = !state.busy) {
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
    onDescriptionChange: (String) -> Unit,
    onOpenViewer: () -> Unit,
    onSave: (MediaMetadata) -> Unit,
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
            Text(stringResource(R.string.media_detail_uploaded, it.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM))))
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
) {
    val resolver = LocalContext.current.contentResolver
    val bitmap by produceState<Bitmap?>(null, item.thumbnail, item.sourceUrl, item.kind, fullSize) {
        value = null
        if (item.thumbnail != null || fullSize) {
            value = withContext(Dispatchers.IO) { MediaThumbnails.load(resolver, item, fullSize) }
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
