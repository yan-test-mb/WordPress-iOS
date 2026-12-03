package org.wordpress.android.port

import android.net.Uri
import android.widget.MediaController
import android.widget.VideoView
import androidx.compose.foundation.gestures.awaitDragOrCancellation
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitVerticalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import kotlin.math.abs
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

@Composable
internal fun MediaViewer(
    items: List<MediaItem>,
    selected: MediaItem,
    authorization: (HttpUrl) -> String?,
    onClose: () -> Unit,
    onDetails: ((MediaItem) -> Unit)? = null,
) {
    val available = items.filter { it.kind == MediaKind.Image || it.kind == MediaKind.Video }
    val pages = if (available.any { it.id == selected.id }) available else available + selected
    val pager = rememberPagerState(initialPage = pages.indexOfFirst { it.id == selected.id }) { pages.size }
    Surface(Modifier.fillMaxSize()) {
        Column {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(onClick = onClose) { Text(stringResource(R.string.media_viewer_close)) }
                Text(stringResource(R.string.media_viewer_position, pager.currentPage + 1, pages.size))
                if (onDetails != null) {
                    TextButton(onClick = { onDetails(pages[pager.currentPage]) }) {
                        Text(stringResource(R.string.media_viewer_details))
                    }
                }
            }
            Text(pages[pager.currentPage].label, Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.titleLarge)
            HorizontalPager(state = pager, key = { pages[it].id }, modifier = Modifier.fillMaxSize()) { index ->
                val item = pages[index]
                if (item.kind == MediaKind.Video) {
                    VideoPage(item, active = pager.settledPage == index, authorization)
                } else {
                    ZoomableImage(item)
                }
            }
        }
    }
}

@Composable
private fun ZoomableImage(item: MediaItem) {
    ZoomableImage { modifier -> MediaPreview(item, modifier, fullSize = true) }
}

@Composable
internal fun ZoomableImage(
    onTap: (() -> Unit)? = null,
    onSwipeDown: (() -> Unit)? = null,
    content: @Composable (Modifier) -> Unit,
) {
    var zoom by remember { mutableStateOf(1f) }
    var pan by remember { mutableStateOf(Offset.Zero) }
    val tap by rememberUpdatedState(onTap)
    val swipeDown by rememberUpdatedState(onSwipeDown)
    val dismissGesture = if (onSwipeDown != null && zoom == 1f) {
        Modifier.pointerInput(Unit) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                val dragStart = awaitVerticalTouchSlopOrCancellation(down.id) { change, _ ->
                    if (change.id == down.id) change.consume()
                } ?: return@awaitEachGesture
                val tracker = VelocityTracker()
                tracker.addPosition(down.uptimeMillis, down.position)
                tracker.addPosition(dragStart.uptimeMillis, dragStart.position)
                while (true) {
                    val change = awaitDragOrCancellation(down.id) ?: break
                    if (change.id != down.id) break
                    if (change.changedToUpIgnoreConsumed()) {
                        val travel = change.position - down.position
                        if (travel.y >= 72.dp.toPx() && travel.y > abs(travel.x) &&
                            tracker.calculateVelocity().y >= 500.dp.toPx()
                        ) swipeDown?.invoke()
                        break
                    }
                    tracker.addPosition(change.uptimeMillis, change.position)
                    change.consume()
                }
            }
        }
    } else Modifier
    BoxWithConstraints(Modifier.fillMaxSize().clipToBounds()) {
        val transform = rememberTransformableState { zoomChange, panChange, _ ->
            val nextZoom = (zoom * zoomChange).coerceIn(1f, 3f)
            val maxX = constraints.maxWidth * (nextZoom - 1) / 2
            val maxY = constraints.maxHeight * (nextZoom - 1) / 2
            pan = Offset((pan.x + panChange.x).coerceIn(-maxX, maxX), (pan.y + panChange.y).coerceIn(-maxY, maxY))
            zoom = nextZoom
        }
        content(
            Modifier.fillMaxSize().then(dismissGesture).pointerInput(onTap != null) {
                detectTapGestures(onTap = if (tap != null) ({ tap?.invoke() }) else null, onDoubleTap = { point ->
                    if (zoom > 1f) {
                        zoom = 1f
                        pan = Offset.Zero
                    } else {
                        zoom = 3f
                        pan = Offset(size.width / 2f - point.x, size.height / 2f - point.y) * 2f
                    }
                })
            }.transformable(transform, canPan = { zoom > 1f }).graphicsLayer {
                scaleX = zoom
                scaleY = zoom
                translationX = pan.x
                translationY = pan.y
            },
        )
    }
}

@Composable
private fun VideoPage(item: MediaItem, active: Boolean, authorization: (HttpUrl) -> String?) {
    val remote = item.sourceUrl?.toHttpUrlOrNull()?.takeIf {
        it.isHttps && it.username.isEmpty() && it.password.isEmpty()
    }
    val uri = remote?.let { Uri.parse(it.toString()) }
        ?: item.thumbnail?.let(Uri::parse)?.takeIf { it.scheme == "content" }
    var playing by remember { mutableStateOf(false) }
    var error by rememberSaveable { mutableStateOf(false) }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        if (playing && active && uri != null && !error) {
            AndroidView(
                factory = { context ->
                    VideoView(context).apply {
                        val controller = MediaController(context)
                        setMediaController(controller)
                        setOnErrorListener { _, _, _ ->
                            controller.hide()
                            error = true
                            true
                        }
                        setOnPreparedListener { start() }
                        val auth = remote?.let(authorization)
                        if (auth == null) setVideoURI(uri)
                        else setVideoURI(uri, mapOf("Authorization" to auth, "android-allow-cross-domain-redirect" to "0"))
                    }
                },
                modifier = Modifier.fillMaxSize(),
                onReset = null,
                onRelease = { it.stopPlayback() },
            )
        } else {
            MediaPreview(item, Modifier.fillMaxSize(), authorization = authorization)
            if (uri == null || error) {
                Surface { Text(stringResource(R.string.media_playback_unavailable), Modifier.padding(12.dp)) }
            } else if (active) {
                Button(onClick = { playing = true }) { Text(stringResource(R.string.media_play_video)) }
            }
        }
    }
}
