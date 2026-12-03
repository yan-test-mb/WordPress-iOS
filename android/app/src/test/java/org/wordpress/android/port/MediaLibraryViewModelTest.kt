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
    fun searchesDemoMetadataAndRemovesRenamedItemsWhenReturningToResults() {
        val repository = DemoMedia()
        val document = checkNotNull(repository.get(4))
        repository.update(document, MediaMetadata("Orchard plan", "Planting schedule", description = "Pruning instructions"))
        assertEquals(listOf(document.id), repository.search(0, MediaKind.Document, "SCHEDULE").items.map(MediaItem::id))
        assertEquals(listOf(document.id), repository.search(0, MediaKind.Document, "pruning").items.map(MediaItem::id))

        val library = viewModel()
        library.open(repository)
        library.search("ORCHARD")
        library.select(library.state.items.single())
        library.save(checkNotNull(library.state.selected).metadata.copy(title = "Garden plan"))

        assertEquals("Garden plan", library.state.selected?.label)
        assertTrue(library.back())
        assertTrue(library.state.items.isEmpty())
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
    fun retriesOrRemovesOnlyTheFailedUploadsFromABatch() {
        val demo = DemoMedia()
        val completed = mutableListOf<String>()
        var offline = true
        val media = object : MediaRepository by demo {
            override fun upload(file: MediaUpload): MediaItem {
                if (offline && file.fileName != "first.jpg") throw IOException("offline")
                return demo.upload(file).also { completed.add(it.fileName) }
            }
        }
        val library = viewModel()
        library.open(media)
        val released = mutableListOf<String>()
        fun input(name: String) = MediaUploadInput(name, release = { released.add(name) }) {
            MediaUpload(name, "image/jpeg", { byteArrayOf(1).inputStream() }, size = 1)
        }

        library.enqueueUploads(listOf(input("first.jpg"), input("retry.jpg"), input("remove.jpg")))
        assertEquals(listOf("first.jpg"), completed)
        assertEquals(listOf("first.jpg"), released)
        val (retry, remove) = library.state.uploads
        assertEquals(listOf(MediaUploadStatus.Failed, MediaUploadStatus.Failed), library.state.uploads.map { it.status })

        library.filter(MediaKind.Document)
        library.search("retry.jpg")
        assertEquals(listOf(retry, remove), library.state.uploads)
        assertTrue(library.state.items.isEmpty())

        offline = false
        library.retryUpload(retry.id)
        library.removeUpload(remove.id)
        assertEquals(listOf("first.jpg", "retry.jpg"), completed)
        assertEquals(listOf("first.jpg", "retry.jpg", "remove.jpg"), released)
        assertEquals(listOf("retry.jpg"), library.state.items.map(MediaItem::fileName))
        assertTrue(library.state.uploads.isEmpty())
    }

    @Test
    fun loadsLaterPagesWhenTheFirstPageContainsNoMatchingDocuments() {
        val document = MediaItem(9, MediaMetadata("Guide"), "guide.txt", "text/plain")
        val repository = object : MediaRepository by DemoMedia() {
            override fun list(offset: Int, kind: MediaKind?): MediaPage =
                if (offset == 0) MediaPage(emptyList(), nextOffset = 30) else MediaPage(listOf(document))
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
        val repository = DemoMedia()
        repeat(57) { index ->
            repository.upload(MediaUpload("image-$index.png", "image/png", { byteArrayOf(1).inputStream() }))
        }
        val library = viewModel()
        library.open(repository)
        library.loadMore()
        val loaded = library.state.items
        assertEquals(60, loaded.size)
        assertEquals(60, library.state.nextOffset)
        val audio = loaded.last()
        assertEquals("Audio introduction", audio.label)
        library.select(audio)

        library.delete()

        assertNull(library.state.selected)
        assertEquals(loaded.dropLast(1), library.state.items)
        assertEquals(59, library.state.nextOffset)
        assertTrue(library.state.hasMore)

        library.loadMore()

        val guide = library.state.items.last()
        assertEquals("Site guide", guide.label)
        assertEquals(loaded.dropLast(1) + guide, library.state.items)
        assertFalse(library.state.hasMore)
    }

    @Test
    fun bulkDeletionKeepsFailedItemsSelectedAndAdjustsOffsetForSuccessesOnly() {
        val demo = DemoMedia()
        repeat(57) { demo.upload(MediaUpload("item-$it.jpg", "image/jpeg", { byteArrayOf(1).inputStream() })) }
        val added = mutableListOf<Long>()
        val media = object : MediaRepository by demo {
            override fun delete(id: Long) {
                if (added.isNotEmpty()) throw IOException("offline")
                demo.delete(id)
                added.add(id)
            }
        }
        val library = viewModel()
        library.open(media)
        library.loadMore()
        val (first, second) = library.state.items
        library.startSelection()
        library.toggleSelection(first)
        library.toggleSelection(second)

        library.deleteSelection()

        assertEquals(listOf(first.id), added)
        assertEquals(setOf(second.id), library.state.selection)
        assertTrue(library.state.selecting)
        assertEquals(59, library.state.nextOffset)
        library.loadMore()
        assertEquals("Site guide", library.state.items.last().label)
        assertEquals(60, library.state.items.map(MediaItem::id).distinct().size)
        assertTrue(library.back())
        assertFalse(library.state.selecting)
    }

    private fun viewModel() = MediaLibraryViewModel(CoroutineScope(Dispatchers.Unconfined), Dispatchers.Unconfined)
}
