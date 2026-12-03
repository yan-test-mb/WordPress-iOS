package org.wordpress.android.port

import android.content.Intent
import android.content.res.Configuration
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.filterToOne
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class MediaBulkUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun selectionCountIsNotTruncatedOnANarrowScreenWithLargeText() {
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        val previousConfig = Configuration(compose.activity.resources.configuration)
        val previousSize = device.executeShellCommand("wm size").lineSequence()
            .firstOrNull { it.startsWith("Override size: ") }
            ?.substringAfter(": ") ?: "reset"
        val previousFontScale = device.executeShellCommand("settings get system font_scale").trim()
        try {
            device.executeShellCommand("wm size 320dpx569dp")
            device.executeShellCommand("settings put system font_scale 2.0")
            compose.waitUntil(10_000) {
                val config = compose.activity.resources.configuration
                config.screenWidthDp <= 320 && config.fontScale == 2f
            }
            val library = MediaLibraryViewModel(compose.activity.lifecycleScope)
            compose.runOnUiThread { library.open(DemoMedia()) }
            compose.setContent { MaterialTheme { MediaLibraryScreen(library) {} } }
            compose.waitUntil(5_000) { library.state.items.size == 4 && !library.state.busy }
            compose.onNodeWithText("Select").performClick()
            compose.onNodeWithText("Site photos").performClick()
            compose.onNodeWithText("Welcome video").performClick()

            val layouts = mutableListOf<TextLayoutResult>()
            compose.onNodeWithText("2 Items Selected").assertIsDisplayed()
                .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
            val layout = layouts.single()
            assertFalse("The selection count must not be clipped vertically", layout.didOverflowHeight)
            assertTrue((0 until layout.lineCount).none(layout::isLineEllipsized))
            assertEquals("The last character must be visible", layout.layoutInput.text.length,
                layout.getLineEnd(layout.lineCount - 1, visibleEnd = true))
            compose.onNodeWithText("Delete").assertIsDisplayed()
            compose.onNodeWithText("Share").assertIsDisplayed()
        } finally {
            device.executeShellCommand("wm size $previousSize")
            if (previousFontScale == "null") {
                device.executeShellCommand("settings delete system font_scale")
            } else {
                device.executeShellCommand("settings put system font_scale $previousFontScale")
            }
            compose.waitUntil(10_000) {
                val config = compose.activity.resources.configuration
                config.screenWidthDp == previousConfig.screenWidthDp &&
                    config.screenHeightDp == previousConfig.screenHeightDp &&
                    config.fontScale == previousConfig.fontScale
            }
        }
    }

    @Test
    fun longPressAndToolbarEnterSelectionAndDeletionRemovesBothItems() {
        val library = MediaLibraryViewModel(compose.activity.lifecycleScope)
        compose.runOnUiThread { library.open(DemoMedia()) }
        compose.setContent { MediaLibraryScreen(library) {} }
        compose.waitUntil(5_000) { library.state.items.size == 4 && !library.state.busy }

        compose.onNodeWithText("Site photos").performTouchInput { longClick() }
        compose.onNodeWithText("1 Image Selected").assertIsDisplayed()
        compose.onNodeWithText("Search media").assertDoesNotExist()
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithText("Search media").assertIsDisplayed()
        compose.onNodeWithText("Select").performClick()
        compose.onNodeWithText("Select Items").assertIsDisplayed()
        compose.onNodeWithText("Site photos").performClick()
        compose.onNodeWithText("Welcome video").performClick()
        compose.onNodeWithText("2 Items Selected").assertIsDisplayed()
        compose.onNodeWithText("Share").assertIsEnabled()
        compose.onNodeWithText("Delete").performClick()
        compose.onNodeWithText("Are you sure you want to permanently delete these items?").assertIsDisplayed()
        compose.onAllNodesWithText("Delete").filterToOne(hasAnyAncestor(isDialog())).performClick()
        compose.waitUntil(5_000) { !library.state.busy && library.state.items.size == 2 }
        compose.onNodeWithText("Site photos").assertDoesNotExist()
        compose.onNodeWithText("Welcome video").assertDoesNotExist()
        compose.onNodeWithText("Select").assertIsDisplayed()
    }

    @Test
    fun shareIntentGrantsReadAccessToBothSelectedFiles() = runBlocking {
        val context = compose.activity
        val directory = File(context.cacheDir, "media-share").apply { mkdirs() }
        val files = (1L..2L).map { index ->
            val file = File.createTempFile("original-", ".txt", directory).apply { writeText("file ${index}") }
            val source = FileProvider.getUriForFile(context, "${context.packageName}.media-share", file)
            MediaItem(index, MediaMetadata(file.name), file.name, "text/plain", thumbnail = source.toString())
        }
        val intent = MediaShare.prepare(context, files)
        assertEquals(Intent.ACTION_SEND_MULTIPLE, intent.action)
        assertEquals("text/plain", intent.type)
        assertTrue(intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        val clip = checkNotNull(intent.clipData)
        assertEquals(2, clip.itemCount)
        for (index in 0 until clip.itemCount) {
            val text = context.contentResolver.openInputStream(clip.getItemAt(index).uri)?.bufferedReader()?.use { it.readText() }
            assertEquals("file ${index + 1}", text)
        }

        val unavailable = MediaItem(
            3, MediaMetadata("Missing file"), "missing.mp4", "video/mp4",
            sourceUrl = "https://example.org/missing.mp4",
            thumbnail = files.first().thumbnail!!.replaceAfterLast('/', "nonexistent.mp4"),
        )
        val noUrl = MediaItem(4, MediaMetadata("No file"), "demo.jpg", "image/jpeg")
        val partial = MediaShare.prepare(context, listOf(unavailable, files.first(), noUrl))
        assertEquals(Intent.ACTION_SEND, partial.action)
        assertEquals("text/plain", partial.type)
        assertEquals(unavailable.sourceUrl, partial.getStringExtra(Intent.EXTRA_TEXT))
        assertEquals(1, checkNotNull(partial.clipData).itemCount)

        val secondUnavailable = unavailable.copy(id = 5, sourceUrl = "https://example.org/also-missing.mp4")
        val multiple = MediaShare.prepare(context, files + listOf(unavailable, secondUnavailable))
        assertEquals(Intent.ACTION_SEND_MULTIPLE, multiple.action)
        assertEquals(
            listOf(unavailable.sourceUrl, secondUnavailable.sourceUrl),
            multiple.getCharSequenceArrayListExtra(Intent.EXTRA_TEXT),
        )
    }
}
