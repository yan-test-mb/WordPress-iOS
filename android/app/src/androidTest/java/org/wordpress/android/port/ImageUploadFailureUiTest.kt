package org.wordpress.android.port

import android.app.Activity
import android.app.Instrumentation
import android.content.ContentValues
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.text.AnnotatedString
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

@SdkSuppress(minSdkVersion = 29)
class ImageUploadFailureUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val session get() = SelfHostedSessionStore(compose.activity.application)
    private var photo: Uri? = null

    @After
    fun cleanUp() {
        session.clear()
        photo?.let { compose.activity.contentResolver.delete(it, null, null) }
    }

    @Test
    fun failedOfflineUploadShowsDimmedPhotoWithRetryAndStopUpload() {
        session.clear()
        val picked = insertPhoto().also { photo = it }
        val offline = AtomicBoolean(true)
        val hold = AtomicReference<CountDownLatch?>()
        val uploads = AtomicInteger()
        val stopped = AtomicInteger()
        val delivered = AtomicInteger()
        val transport = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val path = request.url.encodedPath
            if (path == "/wp-json/wp/v2/media" && request.method == "POST") {
                uploads.incrementAndGet()
                try {
                    hold.get()?.await(20, TimeUnit.SECONDS)
                } catch (interrupted: InterruptedException) {
                    stopped.incrementAndGet()
                    throw interrupted
                }
                if (offline.get()) throw IOException("Offline")
                delivered.incrementAndGet()
            }
            val response = when (path) {
                "/wp-json/wp/v2/users/me" -> """{"id":1}"""
                "/wp-json/wp/v2/settings" -> """{"title":"Photo blog"}"""
                "/wp-json/" -> """{"name":"Photo blog","gmt_offset":"0","timezone_string":""}"""
                "/wp-json/wp/v2/types" -> "{}"
                "/wp-json/wp/v2/media" -> if (request.method == "POST") {
                    """{"id":42,"source_url":"$uploadedImageUrl","mime_type":"image/png",
                    "alt_text":"","title":{"raw":"flowers"},"caption":{"raw":""}}"""
                } else "[]"
                else -> "[]"
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .header("Allow", "GET, POST")
                .code(200).message("OK").body(response.toResponseBody()).build()
        }.build()
        val monitor = object : Instrumentation.ActivityMonitor() {
            override fun onStartActivity(intent: Intent) =
                if (intent.action == Intent.ACTION_OPEN_DOCUMENT) {
                    Instrumentation.ActivityResult(Activity.RESULT_OK, Intent().setData(picked))
                } else null
        }
        instrumentation.addMonitor(monitor)
        try {
            val activity = compose.activity
            val factory = viewModelFactory {
                initializer {
                    PostingViewModel(activity.application, WordPressComOAuth("", "", "")) { site, user, password ->
                        WordPressPosts.connect(site, user, password, transport)
                    }
                }
            }
            val viewModel = ViewModelProvider(activity, factory)[PostingViewModel::class]
            val reader = ViewModelProvider(activity)[ReaderViewModel::class]
            val notifications = ViewModelProvider(activity)[NotificationsViewModel::class]
            compose.setContent { WordPressApp(viewModel, reader, notifications) {} }
            compose.runOnIdle { viewModel.connect("photos.example", "writer", "test-app-password") }

            waitFor("Posts")
            node("Posts").performClick()
            waitFor("New post")
            node("New post").performClick()
            node("+ Add block").performScrollTo().assertIsDisplayed().performClick()
            val addImageBlock = hasText("Image") and hasAnyAncestor(isDialog())
            compose.waitUntil("the block inserter offers Image", 10_000) {
                compose.onAllNodes(addImageBlock).fetchSemanticsNodes().size == 1
            }
            compose.onNode(addImageBlock).performScrollTo().performClick()
            compose.waitUntil(5_000) { compose.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() }

            // Offline: the picked photo stays in the block, dimmed, with Retry and Stop upload.
            node("From device").performScrollTo().performClick()
            waitFor("Image upload failed")
            waitForDescription("Image that failed to upload")
            compose.onNodeWithContentDescription("Image that failed to upload").performScrollTo().assertIsDisplayed()
            node("Retry upload").performScrollTo().assertIsDisplayed()
            node("Stop upload").performScrollTo().assertIsDisplayed()
            assertImageUrl("")

            // Stop upload drops the failed photo and leaves an empty, usable Image block.
            node("Stop upload").performScrollTo().performClick()
            compose.waitUntil(5_000) { compose.onAllNodesWithText("Image upload failed").fetchSemanticsNodes().isEmpty() }
            compose.onAllNodesWithContentDescription("Image that failed to upload").assertCountIsZero()
            node("Retry upload").assertDoesNotExist()
            node("From device").performScrollTo().assertIsDisplayed()
            assertImageUrl("")

            // Stop upload while the upload is still running aborts the request and keeps the block empty.
            offline.set(false)
            val gate = CountDownLatch(1).also(hold::set)
            node("From device").performScrollTo().performClick()
            waitFor("Uploading image…")
            compose.onNodeWithContentDescription("Image being uploaded").performScrollTo().assertIsDisplayed()
            compose.waitUntil("the cancellable upload reaches the transport", 5_000) { uploads.get() == 2 }
            node("Stop upload").performScrollTo().performClick()
            compose.waitUntil(5_000) { compose.onAllNodesWithText("Uploading image…").fetchSemanticsNodes().isEmpty() }
            compose.waitUntil(5_000) { stopped.get() == 1 }
            hold.set(null)
            gate.countDown()
            compose.waitForIdle()
            assertEquals(2, uploads.get())
            assertEquals(0, delivered.get())
            node("Image upload failed").assertDoesNotExist()
            assertImageUrl("")

            // Offline again, then back online: Retry fills the block with the uploaded image.
            offline.set(true)
            node("From device").performScrollTo().performClick()
            waitFor("Image upload failed")
            offline.set(false)
            val retryGate = CountDownLatch(1).also(hold::set)
            node("Retry upload").performScrollTo().performClick()
            waitFor("Uploading image…")
            hold.set(null)
            retryGate.countDown()
            val completed = SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString(uploadedImageUrl))
            compose.waitUntil("the enabled Image URL field contains the uploaded URL", 10_000) {
                compose.onAllNodes(imageUrlField and isEnabled() and completed).fetchSemanticsNodes().size == 1
            }
            node("Image upload failed").assertDoesNotExist()
            compose.onAllNodesWithContentDescription("Image that failed to upload").assertCountIsZero()
            assertImageUrl(uploadedImageUrl)
            assertEquals(4, uploads.get())
            assertEquals(1, delivered.get())
        } finally {
            instrumentation.removeMonitor(monitor)
            hold.getAndSet(null)?.countDown()
        }
    }

    private fun insertPhoto(): Uri {
        val resolver = compose.activity.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "flowers-${System.nanoTime()}.png")
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
        }
        val uri = checkNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values))
        val bitmap = Bitmap.createBitmap(64, 48, Bitmap.Config.ARGB_8888).apply { eraseColor(0xFFE91E63.toInt()) }
        checkNotNull(resolver.openOutputStream(uri)).use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        return uri
    }

    private fun assertImageUrl(expected: String) {
        compose.onNode(imageUrlField).performScrollTo().assert(
            SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString(expected)),
        )
    }

    private fun androidx.compose.ui.test.SemanticsNodeInteractionCollection.assertCountIsZero() {
        assertEquals(0, fetchSemanticsNodes().size)
    }

    private fun node(text: String) = compose.onNodeWithText(text)

    private fun waitFor(text: String) {
        compose.waitUntil("\"$text\" is present", 10_000) {
            compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun waitForDescription(description: String) {
        compose.waitUntil("content description \"$description\" is present", 10_000) {
            compose.onAllNodesWithContentDescription(description).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private val imageUrlField = hasSetTextAction() and hasText("Image URL")
    private val uploadedImageUrl = "https://photos.example/wp-content/uploads/flowers.png"
}
