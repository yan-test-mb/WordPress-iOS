package org.wordpress.android.port

import android.app.Activity
import android.content.ClipData
import android.content.Intent
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.core.app.ActivityOptionsCompat
import androidx.lifecycle.lifecycleScope
import java.io.File
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class MediaPickerUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun rapidTapsLaunchOnePickerAndItsResultSurvivesARefresh() {
        val library = MediaLibraryViewModel(compose.activity.lifecycleScope)
        val demo = DemoMedia()
        val blockRefresh = AtomicBoolean()
        val release = CountDownLatch(1)
        val repository = object : MediaRepository by demo {
            override fun list(offset: Int, kind: MediaKind?): MediaPage {
                if (blockRefresh.get()) check(release.await(10, TimeUnit.SECONDS))
                return demo.list(offset, kind)
            }
        }
        var pickerRequest: Int? = null
        var pickerLaunches = 0
        val owner = object : ActivityResultRegistryOwner {
            override val activityResultRegistry = object : ActivityResultRegistry() {
                override fun <I, O> onLaunch(
                    requestCode: Int,
                    contract: ActivityResultContract<I, O>,
                    input: I,
                    options: ActivityOptionsCompat?,
                ) {
                    pickerRequest = requestCode
                    pickerLaunches++
                }
            }
        }
        val file = File.createTempFile("picker", ".txt", compose.activity.cacheDir)
        val second = File.createTempFile("picker", ".txt", compose.activity.cacheDir)
        try {
            file.writeText("Picked file")
            compose.runOnUiThread { library.open(repository) }
            compose.setContent {
                CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner) {
                    MediaLibraryScreen(library) {}
                }
            }
            compose.waitUntil(5_000) { !library.state.busy }
            compose.onNodeWithText("Add media").performClick()
            compose.onNodeWithText("Photo Library").assertIsDisplayed()
            compose.onNodeWithText("Choose File").performTouchInput {
                click()
                advanceEventTime(30)
                click()
            }
            compose.runOnIdle {
                assertEquals("Rapid taps launch one picker", 1, pickerLaunches)
                blockRefresh.set(true)
                library.refresh()
                owner.activityResultRegistry.dispatchResult(
                    checkNotNull(pickerRequest), Activity.RESULT_OK, Intent().apply {
                        clipData = ClipData.newRawUri("Media files", Uri.fromFile(file)).apply {
                            addItem(ClipData.Item(Uri.fromFile(second)))
                        }
                    },
                )
            }
            compose.waitForIdle()
            release.countDown()

            compose.waitUntil(5_000) { library.state.uploaded == "attachment" && library.state.items.size == 6 }
            compose.onNodeWithText("Uploaded attachment").assertIsDisplayed()
            compose.onNodeWithText("Add media").performClick()
            compose.onNodeWithText("Choose File").performClick()
            compose.runOnIdle {
                assertEquals(2, pickerLaunches)
                owner.activityResultRegistry.dispatchResult(checkNotNull(pickerRequest), Activity.RESULT_CANCELED, null)
            }
            compose.onNodeWithText("Add media").assertIsEnabled()
        } finally {
            release.countDown()
            file.delete()
            second.delete()
        }
    }

    @Test
    fun cancellingAnActiveUploadAbortsItsCallAndContinuesTheQueue() {
        val started = CountDownLatch(1)
        val cancelled = CountDownLatch(1)
        val expectFirst = AtomicBoolean(true)
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val body = if (request.method == "GET") "[]" else {
                if (expectFirst.getAndSet(false)) {
                    started.countDown()
                    val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
                    while (!chain.call().isCanceled() && System.nanoTime() < deadline) Thread.sleep(10)
                    if (chain.call().isCanceled()) cancelled.countDown()
                    throw IOException("Upload stopped")
                }
                """{"id":2,"title":{"raw":"Second upload"},"mime_type":"image/jpeg","media_details":{"file":"second.jpg"}}"""
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body(body.toResponseBody()).build()
        }.build()
        val media = WordPressMedia(client, "test", false) { "https://example.com/$it".toHttpUrl() }
        val library = MediaLibraryViewModel(compose.activity.lifecycleScope)
        compose.runOnUiThread { library.open(media) }
        compose.setContent { MediaLibraryScreen(library) {} }
        compose.waitUntil(5_000) { !library.state.busy }
        val uploads = listOf("first.jpg", "second.jpg").map { name ->
            MediaUploadInput(name) { MediaUpload(name, "image/jpeg", { byteArrayOf(1).inputStream() }, size = 1) }
        }
        compose.runOnIdle { library.enqueueUploads(uploads) }
        compose.waitUntil(5_000) { started.count == 0L }
        compose.onNodeWithText("Uploading 2 items").performClick()
        compose.onNodeWithText("Uploading media…").assertIsDisplayed()
        compose.onNodeWithText("Cancel").performClick()
        compose.waitUntil(5_000) { cancelled.count == 0L && !library.state.busy }
        compose.onNodeWithText("first.jpg").assertDoesNotExist()
        compose.onNodeWithText("All uploaded").assertIsDisplayed()
        assertEquals(listOf("second.jpg"), library.state.items.map { it.fileName })
    }

    @Test
    fun cancellingAnUploadDeletesAnAttachmentThatWasAlreadySaved() {
        val demo = DemoMedia()
        val saved = CountDownLatch(1)
        val finish = CountDownLatch(1)
        val media = object : MediaRepository by demo {
            override fun upload(file: MediaUpload): MediaItem {
                val item = demo.upload(file)
                saved.countDown()
                check(finish.await(10, TimeUnit.SECONDS))
                return item
            }
        }
        val library = MediaLibraryViewModel(compose.activity.lifecycleScope)
        compose.runOnUiThread { library.open(media) }
        compose.setContent { MediaLibraryScreen(library) {} }
        compose.waitUntil(5_000) { !library.state.busy }
        try {
            compose.runOnIdle {
                library.upload { MediaUpload("late.jpg", "image/jpeg", { byteArrayOf(1).inputStream() }, size = 1) }
            }
            compose.waitUntil(5_000) { saved.count == 0L }
            compose.onNodeWithText("Uploading 1 item").performClick()
            compose.onNodeWithText("Cancel").performClick()
            finish.countDown()
            compose.waitUntil(5_000) { !library.state.busy }
            assertEquals(false, demo.list(0, null).items.any { it.fileName == "late.jpg" })
        } finally {
            finish.countDown()
        }
    }

    @Test
    fun failedUploadShowsProgressWhenRetriedAndCanBeRemoved() {
        val demo = DemoMedia()
        val offline = AtomicBoolean(true)
        val release = CountDownLatch(1)
        val media = object : MediaRepository by demo {
            override fun upload(file: MediaUpload): MediaItem {
                if (offline.get()) throw IOException("offline")
                file.onProgress(1)
                check(release.await(10, TimeUnit.SECONDS))
                return demo.upload(file)
            }
        }
        val library = MediaLibraryViewModel(compose.activity.lifecycleScope)
        compose.runOnUiThread { library.open(media) }
        compose.setContent { MediaLibraryScreen(library) {} }
        val uploads = listOf("retry.jpg", "remove.jpg").map { name ->
            MediaUploadInput(name) { MediaUpload(name, "image/jpeg", { byteArrayOf(1, 2).inputStream() }, size = 2) }
        }
        try {
            compose.runOnIdle { library.enqueueUploads(uploads) }
            compose.waitUntil(5_000) {
                library.state.uploads.count { it.status == MediaUploadStatus.Failed } == 2 && !library.state.busy
            }
            compose.onNodeWithText("Back to posts").performClick()
            compose.onNodeWithText("Discard pending uploads?").assertIsDisplayed()
            compose.onNodeWithText("Cancel").performClick()
            compose.onNodeWithText("2 uploads failed").performClick()
            compose.onAllNodesWithText("Remove")[1].performClick()
            offline.set(false)
            compose.onNodeWithText("Retry").performClick()
            compose.waitUntil(5_000) { library.state.uploads.singleOrNull()?.progress == 50 }
            compose.onNodeWithText("Uploading media…").assertIsDisplayed()
            release.countDown()
            compose.waitUntil(5_000) { library.state.uploads.isEmpty() && library.state.uploaded == "retry" }
            compose.onNodeWithText("All uploaded").assertIsDisplayed()
        } finally {
            release.countDown()
        }
    }
}
