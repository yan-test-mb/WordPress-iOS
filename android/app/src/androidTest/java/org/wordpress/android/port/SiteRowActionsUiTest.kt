package org.wordpress.android.port

import android.content.ClipboardManager
import android.content.ContextWrapper
import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.core.content.IntentCompat
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import java.io.File
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SiteRowActionsUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val url = "https://example.org/"
    private val site = "Test site"
    private val launched = mutableListOf<Intent>()

    @After
    fun clearConnection() {
        SelfHostedSessionStore(compose.activity.application).clear()
    }

    @Test
    fun swipesRevealViewAndShareWithoutSelectingSite() {
        openSitePicker()
        val row = compose.onNodeWithText(site)
        row.performTouchInput { swipeRight() }
        compose.onNodeWithText("My Sites").assertIsDisplayed()
        capture("site-swipe-view")
        compose.onNodeWithText("View").assertIsDisplayed().performClick()
        compose.onNodeWithText("My Sites").assertIsDisplayed()
        compose.runOnIdle {
            val intent = launched.single()
            assertEquals(Intent.ACTION_VIEW, intent.action)
            assertEquals(url, intent.dataString)
        }

        row.performTouchInput { swipeLeft() }
        compose.onNodeWithText("My Sites").assertIsDisplayed()
        capture("site-swipe-share")
        compose.onNodeWithText("Share").assertIsDisplayed().performClick()
        assertShare()
        compose.onNodeWithText("My Sites").assertIsDisplayed()

        row.performTouchInput { click(center) }
        compose.onNodeWithText("My Site").assertIsDisplayed()
        compose.onNodeWithText("My Sites").assertDoesNotExist()
    }

    @Test
    fun longPressCanViewTheSiteInTheBrowserWithoutSelectingSite() {
        openSitePicker()
        compose.onNodeWithText(site).performTouchInput { longClick() }
        compose.onNodeWithText("View").assertIsDisplayed().performClick()
        compose.onNodeWithText("View").assertDoesNotExist()
        compose.onNodeWithText("My Sites").assertIsDisplayed()
        compose.runOnIdle {
            val intent = launched.single()
            assertEquals(Intent.ACTION_VIEW, intent.action)
            assertEquals(url, intent.dataString)
        }
    }

    @Test
    fun longPressCanCopyAndShareTheSiteLinkWithoutSelectingSite() {
        openSitePicker()
        val row = compose.onNodeWithText(site)
        row.performTouchInput { longClick() }
        compose.onNodeWithText("My Sites").assertIsDisplayed()
        capture("site-context-menu")
        compose.onNodeWithText("Copy Link").assertIsDisplayed().performClick()
        compose.onNodeWithText("My Sites").assertIsDisplayed()
        compose.runOnIdle {
            val clipboard = compose.activity.getSystemService(ClipboardManager::class.java)
            assertEquals(url, clipboard.primaryClip?.getItemAt(0)?.text?.toString())
        }

        row.performTouchInput { longClick() }
        compose.onNodeWithText("Share").assertIsDisplayed().performClick()
        assertShare()
        compose.onNodeWithText("My Sites").assertIsDisplayed()
    }

    private fun openSitePicker() {
        val activity = compose.activity
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val body = when (request.url.encodedPath) {
                "/wp-json/wp/v2/settings" -> """{"title":"$site","timezone":"UTC"}"""
                "/wp-json/wp/v2/types" -> "{}"
                else -> error("Unexpected request: ${request.url}")
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body(body.toResponseBody()).build()
        }.build()
        val posting = compose.runOnUiThread {
            val factory = viewModelFactory {
                initializer {
                    PostingViewModel(
                        activity.application, WordPressComOAuth("", "", ""),
                        connectToSite = { _, _, _ ->
                            WordPressPosts.restore(SelfHostedCredentials("${url}wp-json/", "user", "app-password"), client)
                        },
                    )
                }
            }
            ViewModelProvider(activity, factory)[PostingViewModel::class].also {
                it.connect(url, "user", "app-password")
            }
        }
        val context = object : ContextWrapper(activity) {
            override fun startActivity(intent: Intent) {
                launched += intent
            }
        }
        val reader = ViewModelProvider(activity)[ReaderViewModel::class]
        val notifications = ViewModelProvider(activity)[NotificationsViewModel::class]
        compose.setContent {
            CompositionLocalProvider(LocalContext provides context) {
                WordPressApp(posting, reader, notifications) {}
            }
        }
        compose.waitUntil(5_000) { posting.state.screen == Screen.Dashboard }
        compose.onNodeWithText("Switch site").performClick()
        compose.onNodeWithText("My Sites").assertIsDisplayed()
    }

    private fun assertShare() {
        compose.runOnIdle {
            val chooser = launched.last()
            assertEquals(Intent.ACTION_CHOOSER, chooser.action)
            val share = IntentCompat.getParcelableExtra(chooser, Intent.EXTRA_INTENT, Intent::class.java)
            assertEquals(Intent.ACTION_SEND, share?.action)
            assertEquals("text/plain", share?.type)
            assertEquals(url, share?.getStringExtra(Intent.EXTRA_TEXT))
        }
    }

    private fun capture(name: String) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        if (InstrumentationRegistry.getArguments().getString("captureSiteRowScreenshots") != "true") return
        val directory = checkNotNull(instrumentation.targetContext.getExternalFilesDir(null))
        check(UiDevice.getInstance(instrumentation).takeScreenshot(File(directory, "$name.png")))
    }
}
