package org.wordpress.android.port

import android.app.Activity
import android.content.Intent
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.core.app.ActivityOptionsCompat
import androidx.lifecycle.lifecycleScope
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.Rule
import org.junit.Test

class MediaPickerUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun pickerResultIsNotLostWhileTheLibraryLoads() {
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
        val owner = object : ActivityResultRegistryOwner {
            override val activityResultRegistry = object : ActivityResultRegistry() {
                override fun <I, O> onLaunch(
                    requestCode: Int,
                    contract: ActivityResultContract<I, O>,
                    input: I,
                    options: ActivityOptionsCompat?,
                ) {
                    pickerRequest = requestCode
                }
            }
        }
        val file = File.createTempFile("picker", ".txt", compose.activity.cacheDir)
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
            compose.runOnIdle {
                blockRefresh.set(true)
                library.refresh()
                owner.activityResultRegistry.dispatchResult(
                    checkNotNull(pickerRequest), Activity.RESULT_OK, Intent().setData(Uri.fromFile(file)),
                )
            }
            compose.waitForIdle()
            release.countDown()

            compose.waitUntil(5_000) { library.state.uploaded == "attachment" }
            compose.onNodeWithText("Uploaded attachment").assertIsDisplayed()
        } finally {
            release.countDown()
            file.delete()
        }
    }
}
