package org.wordpress.android.port.editor

import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONException
import org.wordpress.android.port.MediaItem
import org.wordpress.android.port.MediaKind
import org.wordpress.android.port.MediaRepository
import org.wordpress.android.port.MediaThumbnails
import org.wordpress.android.port.videoFrameHeaders
import org.wordpress.android.port.WordPressRequestException
import org.wordpress.android.port.mediaUpload

@Composable
internal fun SiteMediaPickerDialog(
    mediaRepository: MediaRepository,
    title: String = "Choose from Site Media",
    onSelect: (MediaItem) -> Unit,
    onDismiss: () -> Unit,
) {
    var items by remember { mutableStateOf<List<MediaItem>>(emptyList()) }
    var nextOffset by remember { mutableStateOf<Int?>(null) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    fun load(offset: Int?) {
        loading = true
        error = null
        scope.launch {
            try {
                val page = withContext(Dispatchers.IO) { mediaRepository.list(offset ?: 0, MediaKind.Image) }
                items = if (offset == null) page.items else (items + page.items).distinctBy(MediaItem::id)
                nextOffset = page.nextOffset
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                error = mediaErrorMessage(failure)
            } finally {
                loading = false
            }
        }
    }

    LaunchedEffect(mediaRepository) {
        load(null)
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title, fontWeight = FontWeight.Bold) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 400.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (loading) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                }
                error?.let { message ->
                    Text(message, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    OutlinedButton(onClick = { load(null) }, enabled = !loading) {
                        Text("Retry")
                    }
                }
                if (!loading && error == null && items.isEmpty()) {
                    Text(
                        "No images in Site Media yet.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                items.forEach { item ->
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onSelect(item) },
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(10.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            MediaItemThumbnail(item, Modifier.size(56.dp), mediaRepository)
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    item.label,
                                    style = MaterialTheme.typography.titleSmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    buildString {
                                        append(item.fileName.ifBlank { "#${item.id}" })
                                        if (item.width != null && item.height != null) {
                                            append(" · ${item.width}×${item.height}")
                                        }
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
                if (nextOffset != null) {
                    OutlinedButton(
                        onClick = { load(nextOffset) },
                        enabled = !loading,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Load more")
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        },
    )
}

@Composable
internal fun FeaturedImageSection(
    featuredMediaId: Long,
    mediaRepository: MediaRepository?,
    enabled: Boolean = true,
    onFeaturedMediaChange: (Long) -> Unit,
) {
    val resolver = LocalContext.current.contentResolver
    val scope = rememberCoroutineScope()
    var showSitePicker by rememberSaveable { mutableStateOf(false) }
    var uploading by remember { mutableStateOf(false) }
    var uploadError by remember { mutableStateOf<String?>(null) }
    var loadedItem by remember(featuredMediaId) { mutableStateOf<MediaItem?>(null) }

    val devicePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val repo = mediaRepository ?: return@rememberLauncherForActivityResult
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            uploading = true
            uploadError = null
            try {
                val uploaded = withContext(Dispatchers.IO) { repo.upload(resolver.mediaUpload(uri)) }
                loadedItem = uploaded
                onFeaturedMediaChange(uploaded.id)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                uploadError = mediaErrorMessage(failure)
            } finally {
                uploading = false
            }
        }
    }

    LaunchedEffect(featuredMediaId, mediaRepository) {
        if (featuredMediaId <= 0L || mediaRepository == null) {
            loadedItem = null
        } else if (loadedItem?.id != featuredMediaId) {
            loadedItem = withContext(Dispatchers.IO) {
                runCatching { mediaRepository.get(featuredMediaId) }.getOrNull()
            }
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Featured image", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
        if (uploading) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
        }
        if (featuredMediaId > 0L) {
            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant,
                shape = MaterialTheme.shapes.small,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.padding(10.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val item = loadedItem
                    if (item != null) {
                        MediaItemThumbnail(item, Modifier.size(56.dp), mediaRepository)
                    }
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            item?.label ?: "Featured image #$featuredMediaId",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            item?.fileName?.ifBlank { "Media #$featuredMediaId" } ?: "Media #$featuredMediaId",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (mediaRepository != null) {
                    OutlinedButton(onClick = { showSitePicker = true }, enabled = enabled && !uploading) {
                        Text("Replace from Site Media")
                    }
                    OutlinedButton(
                        onClick = { devicePicker.launch(arrayOf("image/*")) },
                        enabled = enabled && !uploading,
                    ) {
                        Text("Replace from device")
                    }
                }
                TextButton(
                    onClick = {
                        loadedItem = null
                        uploadError = null
                        onFeaturedMediaChange(0L)
                    },
                    enabled = enabled && !uploading,
                ) {
                    Text("Remove", color = MaterialTheme.colorScheme.error)
                }
            }
        } else {
            Text(
                "No featured image set.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (mediaRepository != null) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    OutlinedButton(onClick = { showSitePicker = true }, enabled = enabled && !uploading) {
                        Text("Set from Site Media")
                    }
                    OutlinedButton(
                        onClick = { devicePicker.launch(arrayOf("image/*")) },
                        enabled = enabled && !uploading,
                    ) {
                        Text("Upload from device")
                    }
                }
            }
        }
        uploadError?.let { message ->
            Text(message, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        }
    }

    if (showSitePicker && mediaRepository != null) {
        SiteMediaPickerDialog(
            mediaRepository = mediaRepository,
            title = "Set featured image",
            onSelect = { item ->
                loadedItem = item
                uploadError = null
                onFeaturedMediaChange(item.id)
                showSitePicker = false
            },
            onDismiss = { showSitePicker = false },
        )
    }
}

@Composable
internal fun EditorImagePreview(
    url: String,
    alt: String,
    modifier: Modifier = Modifier,
) {
    val resolver = LocalContext.current.contentResolver
    val bitmap by produceState<Bitmap?>(null, url) {
        value = if (url.isBlank()) null else withContext(Dispatchers.IO) {
            MediaThumbnails.loadImageUrl(resolver, url)
        }
    }
    bitmap?.let { loaded ->
        Image(
            bitmap = loaded.asImageBitmap(),
            contentDescription = alt.ifBlank { "Image preview" },
            contentScale = ContentScale.Crop,
            modifier = modifier
                .fillMaxWidth()
                .height(160.dp),
        )
    }
}

@Composable
private fun MediaItemThumbnail(item: MediaItem, modifier: Modifier, mediaRepository: MediaRepository?) {
    val context = LocalContext.current
    val videoHeaders = videoFrameHeaders(item) { mediaRepository?.mediaAuthorization(it) }
    val bitmap by produceState<Bitmap?>(null, item, videoHeaders) {
        value = withContext(Dispatchers.IO) { MediaThumbnails.load(context, item, fullSize = false, videoHeaders) }
    }
    Surface(
        modifier = modifier,
        color = MaterialTheme.colorScheme.surface,
        shape = MaterialTheme.shapes.small,
    ) {
        if (bitmap != null) {
            Image(
                bitmap = checkNotNull(bitmap).asImageBitmap(),
                contentDescription = item.label,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxWidth(),
            )
        } else {
            Box(contentAlignment = Alignment.Center) {
                Text(
                    "IMG",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

internal fun mediaErrorMessage(error: Exception): String = when (error) {
    is WordPressRequestException -> error.message ?: "Could not load media from WordPress."
    is JSONException -> "The site returned an unexpected media response."
    is IOException -> "Couldn't reach the site. Check your connection and try again."
    else -> "Couldn't complete the media action."
}
