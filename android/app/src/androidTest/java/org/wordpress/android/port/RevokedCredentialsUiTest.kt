package org.wordpress.android.port

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import java.util.concurrent.atomic.AtomicBoolean
import okhttp3.Credentials
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Rule
import org.junit.Test

class RevokedCredentialsUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val revoked = AtomicBoolean()
    private val transport = OkHttpClient.Builder().addInterceptor { chain ->
        val request = chain.request()
        val oldPassword = request.header("Authorization") == Credentials.basic("writer", "oldpassword")
        val rejected = revoked.get() && oldPassword
        val (status, body) = when (request.url.encodedPath) {
            "/wp-json/wp/v2/users/me" -> 200 to """{"id":1}"""
            "/wp-json/wp/v2/posts" -> if (rejected) {
                400 to """{"code":"rest_invalid_param","data":{"details":{"status":{"code":"rest_forbidden_status","data":{"status":401}}}}}"""
            } else {
                val title = if (oldPassword) "Cached post" else "Fresh post"
                200 to """[{"id":1,"status":"publish","title":{"rendered":"$title"},"content":{"rendered":"Hello"}}]"""
            }
            else -> error("Unexpected route: ${request.url}")
        }
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
            .code(status).message(status.toString()).body(body.toResponseBody()).build()
    }.build()

    @Test
    fun refreshAfterRevocationShowsReconnectAndAcceptsAReplacementPassword() {
        val activity = compose.activity
        val factory = viewModelFactory {
            initializer {
                PostingViewModel(activity.application) { site, username, password ->
                    WordPressPosts.connect(site, username, password, transport)
                }
            }
        }
        compose.setContent { WordPressApp(ViewModelProvider(activity, factory)[PostingViewModel::class]) }

        connect("oldpassword")
        waitFor("Cached post")
        revoked.set(true)
        compose.onNodeWithText("Refresh").performClick()

        waitFor("Reconnect your site")
        compose.onNodeWithText("WordPress no longer accepts your application password.", substring = true)
            .assertIsDisplayed()
        compose.onNodeWithText("Cached post").assertDoesNotExist()
        compose.onNodeWithText("Reconnect").assertIsDisplayed().performClick()

        compose.onNodeWithText("Connect your site").assertIsDisplayed()
        compose.onNodeWithText("Connect").performScrollTo().assertIsNotEnabled()
        connect("newpassword")
        waitFor("Fresh post")
        compose.onNodeWithText("Reconnect").assertDoesNotExist()
    }

    private fun connect(password: String) {
        field("Site address").performTextReplacement("https://example.org")
        field("Username").performTextReplacement("writer")
        field("Application password").performTextReplacement(password)
        compose.onNodeWithText("Connect").performScrollTo().performClick()
    }

    private fun field(label: String) = compose.onNode(hasSetTextAction() and hasText(label)).performScrollTo()

    private fun waitFor(text: String) {
        compose.waitUntil(5_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().size == 1 }
    }
}
