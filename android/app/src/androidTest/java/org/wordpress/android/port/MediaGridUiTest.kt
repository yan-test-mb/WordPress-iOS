package org.wordpress.android.port

import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.FileObserver
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class MediaGridUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun findsMediaByAWordOnlyInItsTitle() {
        val library = MediaLibraryViewModel(compose.activity.lifecycleScope)
        compose.runOnUiThread { library.open(DemoMedia()) }
        compose.setContent { MediaLibraryScreen(library) {} }

        compose.waitUntil(5_000) { library.state.items.size == 4 && !library.state.busy }
        compose.onNode(hasSetTextAction() and hasText("Search media")).performTextReplacement("introduction")
        compose.waitUntil(5_000) { library.state.query == "introduction" && !library.state.busy }

        compose.onNodeWithText("Audio introduction").assertIsDisplayed()
        compose.onNodeWithText("Site photos").assertDoesNotExist()
        compose.onNodeWithText("No Results for “introduction”").assertDoesNotExist()
    }

    @Test
    fun scrollingAndPullingLoadMediaAndSearchUsesFilenames() {
        val media = DemoMedia()
        repeat(57) { media.upload(image("sample-$it.jpg")) }
        val library = MediaLibraryViewModel(compose.activity.lifecycleScope)
        compose.runOnUiThread { library.open(media) }
        compose.setContent { MediaLibraryScreen(library) {} }

        compose.waitUntil(5_000) { library.state.items.size == 30 && !library.state.busy }
        val grid = compose.onNode(hasScrollToIndexAction())
        grid.performScrollToIndex(32)
        compose.waitUntil(5_000) { library.state.items.size >= 60 && !library.state.busy }
        compose.onNodeWithText("Load more media").assertDoesNotExist()

        grid.performScrollToIndex(0)
        compose.runOnIdle { media.upload(image("new-refresh.jpg")) }
        compose.onNodeWithText("new-refresh").assertDoesNotExist()
        grid.performTouchInput { swipeDown(startY = height / 5f, endY = height * 0.9f) }
        compose.waitUntil(5_000) { library.state.items.firstOrNull()?.fileName == "new-refresh.jpg" && !library.state.busy }
        compose.onNodeWithText("new-refresh").assertIsDisplayed()

        compose.onNodeWithText("Filter: All").performClick()
        compose.onNodeWithText("Documents").performClick()
        compose.waitUntil(5_000) { library.state.filter == MediaKind.Document && !library.state.busy }
        compose.onNodeWithText("Site guide").assertIsDisplayed()
        val search = compose.onNode(hasSetTextAction() and hasText("Search media"))
        search.performTextReplacement("welcome.mp4")
        compose.waitUntil(5_000) { library.state.items.singleOrNull()?.fileName == "welcome.mp4" && !library.state.busy }
        compose.onNodeWithText("Welcome video").assertIsDisplayed()
        compose.onNodeWithText("0:08").assertIsDisplayed()
        compose.onNodeWithText("new-refresh").assertDoesNotExist()
        search.performTextReplacement("missing.jpg")
        compose.waitUntil(5_000) { library.state.query == "missing.jpg" && !library.state.busy }
        compose.onNodeWithText("No Results for “missing.jpg”").assertIsDisplayed()
        compose.onNodeWithText("Check the spelling or try a new search.").assertIsDisplayed()
    }

    private fun image(name: String) = MediaUpload(name, "image/jpeg", { byteArrayOf(1).inputStream() })

    @Test
    fun searchDoesNotOverlapAddMediaWhenScrollingAtLargeText() {
        val library = MediaLibraryViewModel(compose.activity.lifecycleScope)
        val media = DemoMedia().apply { repeat(12) { upload(image("photo-$it.jpg")) } }
        compose.runOnUiThread { library.open(media) }
        compose.setContent {
            CompositionLocalProvider(
                LocalDensity provides Density(LocalDensity.current.density, fontScale = 2f),
                LocalLayoutDirection provides LayoutDirection.Rtl,
            ) {
                MediaLibraryScreen(library) {}
            }
        }
        compose.waitUntil(5_000) { !library.state.busy && library.state.items.isNotEmpty() }
        val search = compose.onNode(hasSetTextAction() and hasText("Search media"))
        val addMedia = compose.onNodeWithText("Add media")
        val grid = compose.onNode(hasScrollToIndexAction())
        val searchBounds = search.getUnclippedBoundsInRoot()
        grid.performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, 35f) }
        compose.waitForIdle()

        capturePostRegressionScreenshot("round4-layout")
        search.assertIsDisplayed()
        assertEquals(searchBounds, search.getUnclippedBoundsInRoot())
        assertTrue(searchBounds.top >= addMedia.getUnclippedBoundsInRoot().bottom)
    }

    @Test
    fun closingAnImageViewerRestoresTheGridScrollPosition() {
        val photos = List(24) { index ->
            MediaItem(index.toLong(), MediaMetadata("Photo $index"), "photo-$index.jpg", "image/jpeg")
        }
        showFixture { photos }

        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(19)
        val tile = compose.onNodeWithText("Photo 16")
        tile.assertIsDisplayed()
        val tileBounds = tile.getUnclippedBoundsInRoot()
        tile.performClick()
        compose.onNodeWithText("Close viewer").performClick()

        tile.assertIsDisplayed()
        assertEquals(tileBounds, tile.getUnclippedBoundsInRoot())
    }

    @Test
    fun videoWithoutPosterUsesAnActualFrame() {
        withFixture("media-frame.mp4", write = { file ->
            InstrumentationRegistry.getInstrumentation().context.assets.open("media-frame.mp4").use { input ->
                file.outputStream().use { input.copyTo(it) }
            }
        }) { uri ->
            val video = MediaItem(1, MediaMetadata("Seed video"), "seed.mp4", "video/mp4", sourceUrl = uri, thumbnail = uri)
            showFixture { listOf(video) }
            compose.onNodeWithText("Seed video").assertIsDisplayed()
            waitForPreview("Videos")
        }
    }

    @Test
    @SdkSuppress(minSdkVersion = 29)
    fun aVisibleImageRetriesItsThumbnailAfterATransientReadFailure() {
        withImage { validImageUri ->
            val activity = compose.activity
            val directory = File(activity.cacheDir, "media-capture")
            val preview = File.createTempFile("preview-", ".jpg", directory)
            val read = CountDownLatch(1)
            val observer = object : FileObserver(preview, CLOSE_NOWRITE) {
                override fun onEvent(event: Int, path: String?) {
                    read.countDown()
                }
            }
            try {
                observer.startWatching()
                val uri = FileProvider.getUriForFile(activity, "${activity.packageName}.media-capture", preview)
                val photo = MediaItem(1, MediaMetadata("Gallery JPEG"), "gallery.jpg", "image/jpeg", thumbnail = uri.toString())
                showFixture { listOf(photo) }
                assertTrue("The initial thumbnail read did not complete", read.await(5, TimeUnit.SECONDS))
                compose.onNodeWithText("Images").assertIsDisplayed()
                capturePostRegressionScreenshot("round4-thumbnail-placeholder")
                checkNotNull(activity.contentResolver.openInputStream(Uri.parse(validImageUri))).use { input ->
                    preview.outputStream().use { input.copyTo(it) }
                }
                val tile = compose.onNode(hasClickAction() and hasText("Gallery JPEG"))
                tile.assertIsDisplayed()
                compose.waitUntil("the Gallery JPEG thumbnail is drawn", 5_000) {
                    val pixels = tile.captureToImage().toPixelMap()
                    val center = pixels[pixels.width / 2, pixels.width / 2]
                    center.red > 0.9f && center.green < 0.1f && center.blue < 0.1f
                }
                capturePostRegressionScreenshot("round4-thumbnail-recovered")
            } finally {
                observer.stopWatching()
                preview.delete()
            }
        }
    }

    @Test
    fun originalImageKeepsRenderingWhenALaterFilterReturnsAnInvalidThumbnail() {
        withImage { uri ->
            val photo = MediaItem(1, MediaMetadata("Seed image"), "seed.jpg", "image/jpeg", sourceUrl = uri, thumbnail = uri)
            showFixture { kind ->
                when (kind) {
                    MediaKind.Video -> emptyList()
                    MediaKind.Image -> listOf(photo.copy(thumbnail = "${uri}-missing"))
                    else -> listOf(photo)
                }
            }
            waitForPreview("Images")
            compose.onNodeWithText("Filter: All").performClick()
            compose.onNodeWithText("Videos").performClick()
            compose.onNodeWithText("No media matches this filter.").assertIsDisplayed()
            compose.onNodeWithText("Filter: Videos").performClick()
            compose.onNodeWithText("Images").performClick()
            compose.onNodeWithText("Seed image").assertIsDisplayed()
            waitForPreview("Images")
        }
    }

    @Test
    fun originalAspectToggleResizesLandscapeTilesAndCanRestoreSquares() {
        withImage { uri ->
            val photo = MediaItem(
                1, MediaMetadata("Seed image"), "seed.jpg", "image/jpeg",
                sourceUrl = uri, thumbnail = uri, width = 160, height = 80,
            )
            showFixture { listOf(photo) }
            val tile = compose.onNodeWithText("Seed image")
            fun tileHeight() = tile.getUnclippedBoundsInRoot().run { bottom - top }
            val squareHeight = tileHeight()
            compose.onNodeWithText("Original aspect").performClick()
            assertTrue(tileHeight() < squareHeight)
            compose.onNodeWithText("Square grid").performClick()
            assertEquals(squareHeight, tileHeight())
        }
    }

    private fun showFixture(items: (MediaKind?) -> List<MediaItem>) {
        val media = object : MediaRepository by DemoMedia() {
            override fun list(offset: Int, kind: MediaKind?) = MediaPage(items(kind))
        }
        val library = MediaLibraryViewModel(compose.activity.lifecycleScope)
        compose.runOnUiThread { library.open(media) }
        compose.setContent { MediaLibraryScreen(library) {} }
        compose.waitUntil(5_000) { !library.state.busy && library.state.items.isNotEmpty() }
    }

    private fun waitForPreview(placeholder: String) {
        compose.waitUntil(5_000) { compose.onAllNodesWithText(placeholder).fetchSemanticsNodes().isEmpty() }
    }

    private fun withImage(test: (String) -> Unit) = withFixture("image.jpg", write = { file ->
        val bitmap = Bitmap.createBitmap(160, 80, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.RED)
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) }
    }, test = test)

    private fun withFixture(name: String, write: (File) -> Unit, test: (String) -> Unit) {
        val activity = compose.activity
        val directory = File(activity.cacheDir, "media-capture").apply { mkdirs() }
        val file = File.createTempFile("fixture-", "-$name", directory)
        try {
            write(file)
            val uri = FileProvider.getUriForFile(activity, "${activity.packageName}.media-capture", file)
            test(uri.toString())
        } finally {
            file.delete()
        }
    }

    @Test
    fun backLeavesTheGridDuringASlowSearch() {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val media = object : MediaRepository by DemoMedia() {
            override fun search(offset: Int, kind: MediaKind?, query: String): MediaPage {
                started.countDown()
                check(release.await(10, TimeUnit.SECONDS))
                return MediaPage(emptyList())
            }
        }
        val library = MediaLibraryViewModel(compose.activity.lifecycleScope)
        compose.runOnUiThread { library.open(media) }
        compose.setContent {
            MediaLibraryScreen(library) {
                assertFalse(library.back())
                library.close()
            }
        }
        try {
            compose.waitUntil(5_000) { !library.state.busy }
            compose.onNode(hasSetTextAction() and hasText("Search media")).performTextReplacement("slow.jpg")
            compose.waitUntil(5_000) { started.count == 0L && library.state.busy }
            compose.onNodeWithText("Back to posts").performClick()
            compose.waitUntil(5_000) { !library.state.busy && library.state.query.isEmpty() }
        } finally {
            release.countDown()
        }
    }
}
