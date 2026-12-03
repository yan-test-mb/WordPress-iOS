package org.wordpress.android.port

import android.content.ClipboardManager
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.cancel
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class ReaderScreenTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private lateinit var reader: ReaderViewModel

    @After
    fun closeReader() {
        if (::reader.isInitialized) reader.viewModelScope.cancel()
    }

    @Test
    fun articleCanCopyItsLink() {
        val url = "https://example.org/article"
        launchReader {
            """{"cards":[{"type":"post","data":{"ID":1,"site_ID":2,"title":"Example article","URL":"$url","content":"Article"}}]}"""
        }
        waitFor("Example article")
        compose.onNodeWithText("Example article").performClick()
        compose.onNodeWithText("Share").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("More").performScrollTo().performClick()
        compose.onNodeWithText("Copy link").performClick()
        compose.runOnIdle {
            val clipboard = compose.activity.getSystemService(ClipboardManager::class.java)
            assertEquals(url, clipboard?.primaryClip?.getItemAt(0)?.text)
        }
    }

    @Test
    fun emptyFollowingLinksToDiscover() {
        launchReader("test") { path ->
            if (path.endsWith("/following")) """{"posts":[]}""" else """{"cards":[]}"""
        }
        waitFor("No articles found.")
        compose.onNodeWithText("Following").performClick()
        waitFor("Explore Discover")
        compose.onNodeWithText("Explore Discover").performClick()
        compose.onNodeWithText("Discover").assertIsSelected()
    }

    private fun launchReader(token: String? = null, response: (String) -> String) {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(response(request.url.encodedPath).toResponseBody()).build()
        }.build()
        reader = ReaderViewModel(compose.activity.application, ReaderApi(client))
        compose.setContent { ReaderScreen(reader, close = {}, accessToken = token?.let { { it } }) }
    }

    private fun waitFor(text: String) = compose.waitUntil(5_000) {
        runCatching { compose.onNodeWithText(text).fetchSemanticsNode() }.isSuccess
    }
}
