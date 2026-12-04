package org.wordpress.android.port

import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class CustomPostTypesUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val session get() = SelfHostedSessionStore(compose.activity.application)

    @After
    fun clearSession() = session.clear()

    @Test
    fun restoresSavedMineOnFirstBooksRequestAfterWordPressComRelaunch() {
        val activity = compose.activity
        val wpComSession = WordPressComSessionStore(activity)
        val authorPreferences = activity.getSharedPreferences("custom-post-authors", 0)
        val authorKey = "wordpress.com:7:user:99"
        val requests = mutableListOf<String?>()
        val transport = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val response = when (request.url.encodedPath) {
                "/rest/v1.1/me/sites" -> """{"sites":[{"ID":7,"name":"Bookstore","URL":"https://books.example","capabilities":{"edit_posts":true}}]}"""
                "/rest/v1.1/me" -> """{"ID":99}"""
                "/wp/v2/sites/7/types" -> """
                    {"book":{"name":"Books","rest_base":"books","viewable":true,
                    "visibility":{"show_ui":true},"supports":{"title":true,"editor":true,"author":true}}}
                """.trimIndent()
                "/wp/v2/sites/7/books" -> {
                    val author = request.url.queryParameter("author")
                    synchronized(requests) { requests += author }
                    val mine = post(2, "My novel", "publish").put("author", 99)
                    val other = post(3, "Another author's novel", "publish").put("author", 100)
                    if (author == "99") "[$mine]" else "[$mine,$other]"
                }
                else -> error("Unexpected request: ${request.url}")
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body(response.toResponseBody()).build()
        }.build()
        session.clear()
        wpComSession.saveToken("test-token")
        check(authorPreferences.edit().putBoolean(authorKey, true).commit())
        try {
            val factory = viewModelFactory {
                initializer {
                    PostingViewModel(activity.application, WordPressComOAuth("id", "secret", "https://books.example/callback", transport))
                }
            }
            val posting = compose.runOnUiThread {
                ViewModelProvider(activity, factory)[PostingViewModel::class].also { it.restoreSavedConnections() }
            }
            val reader = ViewModelProvider(activity)[ReaderViewModel::class]
            val notifications = ViewModelProvider(activity)[NotificationsViewModel::class]
            compose.setContent { WordPressApp(posting, reader, notifications) {} }

            waitFor("Bookstore")
            node("Bookstore").performClick()
            waitFor("Books")
            node("Books").performClick()
            waitFor("My novel")
            assertEquals(listOf("99"), synchronized(requests) { requests.toList() })
            node("Author filter: Mine").assertIsDisplayed()
            node("Another author's novel").assertDoesNotExist()
        } finally {
            wpComSession.clearToken()
            authorPreferences.edit().remove(authorKey).apply()
        }
    }

    @Test
    fun listsFiltersCreatesAndPublishesBooksWithoutChangingPosts() {
        session.clear()
        check(compose.activity.getSharedPreferences("offline-post-edits", 0).edit().clear().commit())
        check(compose.activity.getSharedPreferences("custom-post-authors", 0).edit().clear().commit())
        val created = AtomicReference<JSONObject?>()
        val offline = AtomicBoolean()
        val draft = post(2, "Unfinished manuscript", "draft").put("author", 1)
        val published = post(3, "Published novel", "publish").put("author", 2)
        val transport = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val status = request.url.queryParameter("status")
            if (offline.get() && request.url.encodedPath == "/wp-json/wp/v2/books") throw IOException("Offline")
            val response = when (request.url.encodedPath) {
                "/wp-json/wp/v2/users/me" -> """{"id":1}"""
                "/wp-json/wp/v2/settings" -> """{"title":"Bookstore"}"""
                "/wp-json/" -> """{"name":"Bookstore","gmt_offset":"0","timezone_string":""}"""
                "/wp-json/wp/v2/types" -> """
                    {"book":{"name":"Books","slug":"book","rest_base":"books","rest_namespace":"wp/v2",
                    "labels":{"singular_name":"Book"},
                    "viewable":true,"visibility":{"show_ui":true},"supports":{"title":true,"editor":true,"author":true}},
                    "archive":{"name":"Archives","rest_base":"archives","viewable":true,
                    "visibility":{"show_ui":true},"supports":{"title":true,"editor":true}},
                    "note":{"name":"Notes","rest_base":"notes","viewable":true,
                    "visibility":{"show_ui":true},"supports":{"excerpt":true,"editor":true}}}
                """.trimIndent()
                "/wp-json/wp/v2/posts" -> if (status == "future") "[]" else "[${post(1, "Regular post", "publish")}]"
                "/wp-json/wp/v2/posts/1" -> post(1, "Regular post", "publish").toString()
                "/wp-json/wp/v2/archives" -> "[${post(5, "An archived book", "publish")}]"
                "/wp-json/wp/v2/notes" -> if (request.method == "POST") {
                    val body = JSONObject(Buffer().also { request.body!!.writeTo(it) }.readUtf8())
                    assertEquals("draft", body.getString("status"))
                    assertEquals("Only an excerpt", body.getString("excerpt"))
                    post(6, "", "draft").apply {
                        remove("title")
                        put("excerpt", JSONObject().put("raw", body.getString("excerpt")))
                    }.toString()
                } else "[]"
                "/wp-json/wp/v2/books" -> if (request.method == "POST") {
                    val body = JSONObject(Buffer().also { request.body!!.writeTo(it) }.readUtf8())
                    assertEquals("draft", body.getString("status"))
                    post(4, body.getString("title"), "draft").apply {
                        getJSONObject("content").put("raw", body.getString("content"))
                    }.also(created::set).toString()
                } else {
                    val books = listOfNotNull(draft, published, created.get())
                    val search = request.url.queryParameter("search")
                    val author = request.url.queryParameter("author")?.toInt()
                    JSONArray(books.filter {
                        (status == "any" || it.getString("status") in status.orEmpty().split(',')) &&
                            (author == null || it.optInt("author") == author) &&
                            (search == null || it.getJSONObject("title").getString("raw").contains(search, ignoreCase = true))
                    }).toString()
                }
                "/wp-json/wp/v2/books/3" -> published.toString()
                "/wp-json/wp/v2/books/4" -> if (request.method == "POST") {
                    val body = JSONObject(Buffer().also { request.body!!.writeTo(it) }.readUtf8())
                    assertEquals("publish", body.getString("status"))
                    JSONObject(checkNotNull(created.get()).toString()).apply {
                        put("status", "publish")
                        body.optString("title").takeIf { it.isNotBlank() }?.let {
                            getJSONObject("title").put("raw", it).put("rendered", it)
                        }
                    }.also(created::set).toString()
                } else {
                    checkNotNull(created.get()).toString()
                }
                else -> error("Unexpected request: ${request.url}")
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .header("Allow", if (request.url.encodedPath.endsWith("/archives")) "GET" else "GET, POST")
                .code(200).message("OK").body(response.toResponseBody()).build()
        }.build()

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
        compose.runOnIdle { viewModel.connect("books.example", "writer", "test-app-password") }

        waitFor("Books")
        node("Posts").performClick()
        waitFor("Regular post")
        node("Books").assertDoesNotExist()
        node("Regular post").assertIsDisplayed().performClick()
        waitFor("Back to posts")
        node("Back to posts").performClick()
        node("My Site").performClick()
        waitFor("Books")
        node("Archives").performClick()
        waitFor("An archived book")
        node("Add new").assertDoesNotExist()
        node("My Site").performClick()
        waitFor("Books")
        node("Books").performClick()
        waitFor("Published novel")
        node("All").assertIsSelected()
        node("Unfinished manuscript").assertIsDisplayed()
        node("Regular post").assertDoesNotExist()
        capture("books-list")

        node("Drafts").performClick()
        waitFor("Unfinished manuscript")
        node("Drafts").assertIsSelected()
        node("Published novel").assertDoesNotExist()

        node("Author filter: Everyone").performClick()
        node("Mine").performClick()
        waitFor("Unfinished manuscript")
        node("Author filter: Mine").assertIsDisplayed()
        node("Published").performClick()
        waitFor("No items in this filter.")
        node("Drafts").performClick()
        waitFor("Unfinished manuscript")
        node("Search").performClick()
        val search = compose.onNode(hasSetTextAction())
        search.performTextReplacement("novel")
        search.performImeAction()
        waitFor("No posts match “novel”.")
        node("Published novel").assertDoesNotExist()
        search.performTextReplacement("manuscript")
        waitFor("Unfinished manuscript")
        node("Cancel").performClick()
        waitFor("Unfinished manuscript")
        node("Drafts").assertIsSelected()
        node("Author filter: Mine").performClick()
        node("Everyone").performClick()
        waitFor("Unfinished manuscript")

        node("Search").performClick()
        search.performTextReplacement("n")
        search.performImeAction()
        waitFor("Published novel")
        search.performTextReplacement("no matching book")
        waitFor("No posts match “no matching book”.")
        search.performTextReplacement("novel")
        waitFor("Published novel")
        node("Published novel").performClick()
        node("Back to Books").performClick()
        waitFor("Published novel")
        node("Cancel").performClick()
        waitFor("Unfinished manuscript")
        node("Drafts").assertIsSelected()
        node("Author filter: Everyone").assertIsDisplayed()

        node("Published").performClick()
        waitFor("Published novel")
        node("Unfinished manuscript").assertDoesNotExist()
        node("Trash").performClick()
        waitFor("No items in this filter.")
        node("Drafts").performClick()
        waitFor("Unfinished manuscript")

        node("Add new").performClick()
        waitFor("New item in Books")
        capture("books-editor")
        node("More").performClick()
        waitFor("Post Settings")
        node("Post Settings").performClick()
        waitFor("Post settings")
        node("URL slug").assertIsDisplayed()
        node("Excerpt").assertDoesNotExist()
        node("Post format").assertDoesNotExist()
        node("Allow comments").assertDoesNotExist()
        node("Done").performClick()
        compose.onNode(hasText("Title") and hasSetTextAction()).performTextReplacement("A new book")
        node("+ Add block").performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
        node("Heading").performClick()
        node("Save draft").performScrollTo().performClick()
        waitFor("Draft saved.")
        node("Edit item in Books").performScrollTo().assertIsDisplayed()
        assertEquals("draft", created.get()?.getString("status"))
        node("Undo").performScrollTo().assertIsEnabled().performClick()
        node("Redo").assertIsEnabled().performClick()
        node("Cancel").performClick()
        waitFor("A new book")
        node("Drafts").assertIsSelected()
        node("A new book").performClick()
        waitFor("Edit item")
        node("Edit item").performClick()
        node("Publish…").performScrollTo().performClick()
        waitFor("Publish this book?")
        node("Publish").performClick()
        waitFor("Post published.")
        assertEquals("publish", created.get()?.getString("status"))
        node("Drafts").assertIsSelected()
        node("A new book").assertDoesNotExist()
        node("Published").performClick()
        waitFor("A new book")
        node("A new book").performClick()
        waitFor("Edit item")
        node("Edit item").performClick()
        node("Update").performScrollTo().assertIsNotEnabled()
        compose.onNode(hasText("Title") and hasSetTextAction()).performScrollTo().performTextReplacement("An updated book")
        node("Update").performScrollTo().assertIsEnabled().performClick()
        waitFor("Post updated.")
        node("Edit item in Books").performScrollTo().assertIsDisplayed()
        node("Update").performScrollTo().assertIsNotEnabled()
        node("Cancel").performScrollTo().performClick()
        waitFor("Back to Books")
        node("An updated book").assertIsDisplayed()
        node("Back to Books").performClick()
        compose.onNode(hasText("Published") and isSelected()).assertIsDisplayed()
        node("My Site").performClick()
        waitFor("Books")
        node("Posts").performClick()
        waitFor("Regular post")
        node("A new book").assertDoesNotExist()
        node("An updated book").assertDoesNotExist()

        node("My Site").performClick()
        node("Notes").performClick()
        waitFor("No items in this filter.")
        node("Add new").performClick()
        waitFor("New item in Notes")
        node("Title").assertDoesNotExist()
        node("More").performClick()
        node("Post Settings").performClick()
        compose.onNode(hasText("Excerpt") and hasSetTextAction()).performTextReplacement("Only an excerpt")
        node("Done").performClick()
        node("Save draft").performScrollTo().performClick()
        waitFor("Draft saved.")
        node("Edit item in Notes").assertIsDisplayed()
        node("Cancel").performClick()
        node("My Site").performClick()
        offline.set(true)
        node("Books").performClick()
        waitFor("Couldn't connect to the site. Check the address and connection.")
        node("Add new").performClick()
        compose.onNode(hasText("Title") and hasSetTextAction()).performTextReplacement("Offline book")
        node("Save draft").performScrollTo().performClick()
        waitFor("Offline changes")
        node("Back to Books").performClick()
        waitFor("Offline book")
    }

    private fun post(id: Int, title: String, status: String) = JSONObject()
        .put("id", id).put("status", status)
        .put("title", JSONObject().put("raw", title).put("rendered", title))
        .put("content", JSONObject().put("raw", "").put("rendered", ""))

    private fun node(text: String) = compose.onNodeWithText(text)

    private fun waitFor(text: String) {
        compose.waitUntil(10_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun capture(name: String) {
        if (InstrumentationRegistry.getArguments().getString("captureCustomPostScreenshots") != "true") return
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val directory = checkNotNull(instrumentation.targetContext.getExternalFilesDir(null))
        check(UiDevice.getInstance(instrumentation).takeScreenshot(File(directory, "$name.png")))
    }
}
