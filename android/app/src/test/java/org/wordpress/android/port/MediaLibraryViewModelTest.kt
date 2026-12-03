package org.wordpress.android.port

import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaLibraryViewModelTest {
    @Test
    fun filtersEditsAndDeletesDemoMedia() {
        val repository = DemoMedia()
        val library = viewModel()
        library.open(repository)
        assertEquals(4, library.state.items.size)

        library.filter(MediaKind.Image)
        library.select(library.state.items.single())
        val metadata = MediaMetadata("New title", "New caption", "New alt")
        library.save(metadata)
        assertEquals(metadata, library.state.selected?.metadata)
        assertEquals(metadata, library.state.items.single().metadata)

        assertTrue(library.back())
        library.select(library.state.items.single())
        library.delete()
        assertNull(library.state.selected)
        assertTrue(library.state.items.isEmpty())

        library.close()
        library.open(repository)
        assertNull(library.state.filter)
        assertEquals(3, library.state.items.size)
    }

    @Test
    fun uploadsSelectedFileAndKeepsCurrentFilterOnAnUploadFailure() {
        val library = viewModel()
        library.open(DemoMedia())
        library.filter(MediaKind.Image)
        library.upload {
            MediaUpload("camera.png", "image/png", { "test".byteInputStream() }, localPreview = "content://test/photo")
        }
        assertEquals("camera", library.state.uploaded)
        assertEquals("content://test/photo", library.state.items.first().thumbnail)

        val existing = library.state.items
        library.upload { throw IOException("Cannot open selected file") }
        assertEquals(existing, library.state.items)
        assertEquals(MediaKind.Image, library.state.filter)
        assertNotNull(library.state.error)
        assertFalse(library.state.busy)
        assertFalse(library.state.uploading)
    }

    @Test
    fun loadsLaterPagesWhenTheFirstPageContainsNoMatchingDocuments() {
        val document = MediaItem(9, MediaMetadata("Guide"), "guide.txt", "text/plain")
        val repository = object : MediaRepository by DemoMedia() {
            override fun list(page: Int, kind: MediaKind?): MediaPage =
                if (page == 1) MediaPage(emptyList(), hasMore = true) else MediaPage(listOf(document))
        }
        val library = viewModel()
        library.open(repository)
        library.filter(MediaKind.Document)
        assertTrue(library.state.items.isEmpty())
        assertTrue(library.state.hasMore)

        library.loadMore()
        assertEquals(listOf(document), library.state.items)
        assertFalse(library.state.hasMore)
    }

    @Test
    fun deletingAnItemKeepsLoadedPagesAndTheNextPageCursor() {
        val items = (1L..3).map { id -> MediaItem(id, MediaMetadata("Item $id"), "image-$id.png", "image/png") }
        val requestedPages = mutableListOf<Int>()
        val deletedIds = mutableListOf<Long>()
        val repository = object : MediaRepository by DemoMedia() {
            override fun list(page: Int, kind: MediaKind?): MediaPage {
                requestedPages.add(page)
                return MediaPage(listOf(items[page - 1]), hasMore = page < items.size)
            }

            override fun delete(id: Long) {
                deletedIds.add(id)
            }
        }
        val library = viewModel()
        library.open(repository)
        library.loadMore()
        library.select(library.state.items.first())

        library.delete()

        assertEquals(listOf(1L), deletedIds)
        assertNull(library.state.selected)
        assertEquals(listOf(items[1]), library.state.items)
        assertEquals(2, library.state.page)
        assertTrue(library.state.hasMore)
        assertEquals(listOf(1, 2), requestedPages)

        library.loadMore()

        assertEquals(listOf(1, 2, 3), requestedPages)
        assertEquals(items.drop(1), library.state.items)
        assertFalse(library.state.hasMore)
    }

    private fun viewModel() = MediaLibraryViewModel(CoroutineScope(Dispatchers.Unconfined), Dispatchers.Unconfined)
}
