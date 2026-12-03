package org.wordpress.android.port

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.SubcomposeAsyncImage

@Composable
internal fun ReaderPhotoViewer(selection: ReaderPhotoSelection, close: () -> Unit) {
    val pager = rememberPagerState(initialPage = selection.index) { selection.photos.size }
    val configuration = LocalConfiguration.current
    val maxDimension = with(LocalDensity.current) {
        maxOf(configuration.screenWidthDp, configuration.screenHeightDp).dp.roundToPx()
    }
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = Color.Black, contentColor = Color.White) {
            Column {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(onClick = close, colors = ButtonDefaults.textButtonColors(contentColor = Color.White)) {
                        Text(stringResource(R.string.media_viewer_close))
                    }
                    if (pager.pageCount > 1) {
                        Text(stringResource(R.string.media_viewer_position, pager.currentPage + 1, pager.pageCount))
                    }
                }
                HorizontalPager(state = pager, modifier = Modifier.fillMaxSize()) { index ->
                    val photo = selection.photos[index]
                    val source = photo.bestSource(maxDimension)
                    ZoomableImage(onTap = close) { modifier ->
                        SubcomposeAsyncImage(
                            model = source.toString(),
                            contentDescription = photo.alt.ifBlank { null },
                            modifier = modifier,
                            loading = { CircularProgressIndicator(Modifier.align(Alignment.Center)) },
                            error = {
                                if (source != photo.source) {
                                    SubcomposeAsyncImage(
                                        model = photo.source.toString(),
                                        contentDescription = photo.alt.ifBlank { null },
                                        modifier = Modifier.fillMaxSize(),
                                        loading = { CircularProgressIndicator(Modifier.align(Alignment.Center)) },
                                        error = { PhotoUnavailable(Modifier.align(Alignment.Center)) },
                                    )
                                } else {
                                    PhotoUnavailable(Modifier.align(Alignment.Center))
                                }
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PhotoUnavailable(modifier: Modifier) {
    Text(stringResource(R.string.reader_photo_unavailable), modifier)
}
