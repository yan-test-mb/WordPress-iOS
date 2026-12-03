package org.wordpress.android.port

import android.app.Application
import androidx.lifecycle.viewModelScope
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ReaderViewModelTest {
    @Test
    fun openingTheActiveStreamFromARelatedArticleSkipsTheArticleHistory() = runBlocking {
        val first = article(1)
        val related = article(2)
        val site = checkNotNull(first.readerSite)
        val client = readerClient { path ->
            when (path) {
                "/wpcom/v2/read/streams/discover" -> """{"cards":[]}"""
                else -> """{"posts":[${first.toJson()}]}"""
            }
        }
        withReader(client) {
            start(null)
            for (stream in listOf(ReaderFeed.Tag("news"), ReaderFeed.Site(site))) {
                openStream(stream)
                val loaded = awaitState { !it.loading }
                assertEquals(listOf(first.key), loaded.posts.map(ReaderPost::key))
                open(loaded.posts.single())
                openRelated(related)
                openStream(if (stream is ReaderFeed.Site) ReaderFeed.Site(site.copy(title = "Renamed")) else stream)
                assertEquals(stream, state.feed)
                assertEquals(loaded.posts, state.posts)
                assertEquals(null, state.article)
                assertTrue(state.articleParents.isEmpty())
            }
        }
    }

    @Test
    fun relatedArticleFromTheSameSiteInheritsTheUpdatedFollowStatus() = runBlocking {
        val first = article(1)
        val staleRelated = article(2)
        val lastFollowPath = AtomicReference<String>()
        val client = readerClient { path ->
            when {
                path == "/wpcom/v2/read/streams/discover" -> """{"cards":[]}"""
                path == "/wpcom/v2/read/saved/keys" -> """{"keys":[]}"""
                "/follows/" in path -> {
                    lastFollowPath.set(path)
                    "{}"
                }
                else -> "{}"
            }
        }
        withReader(client) {
            start("test")
            open(first)
            awaitState { !it.loadingArticle }
            toggleFollow(first)
            assertTrue(checkNotNull(awaitState { !it.updating }.article).following)
            assertEquals("/rest/v1.1/sites/2/follows/new", lastFollowPath.get())

            openRelated(staleRelated)
            val related = checkNotNull(state.article)
            assertTrue(related.following)
            toggleFollow(related)
            assertFalse(checkNotNull(awaitState { !it.updating }.article).following)
            assertEquals("/rest/v1.1/sites/2/follows/mine/delete", lastFollowPath.get())
        }
    }

    private fun article(id: Long) = checkNotNull(ReaderPost.fromJson(JSONObject(
        """{"ID":$id,"site_ID":2,"URL":"https://example.org/article/$id","content":"Article $id"}""",
    )))

    private fun readerClient(response: (String) -> String): OkHttpClient = OkHttpClient.Builder().addInterceptor { chain ->
        val request = chain.request()
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
            .body(response(request.url.encodedPath).toResponseBody()).build()
    }.build()

    private suspend fun withReader(client: OkHttpClient, test: suspend ReaderViewModel.() -> Unit) {
        val application = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
        withContext(Dispatchers.Main) {
            val reader = ReaderViewModel(application, ReaderApi(client))
            try {
                reader.test()
            } finally {
                reader.viewModelScope.cancel()
            }
        }
    }

    @Test
    fun openingAnArticleAfterSavedRefreshUsesTheSyncedBookmarkKey() = runBlocking {
        val synced = AtomicBoolean(false)
        val removed = AtomicBoolean(false)
        val post = """{"ID":1,"site_ID":2,"URL":"https://example.org/old","content":"Old article"}"""
        val syncedPost = """{"ID":3,"site_ID":2,"URL":"https://example.org/new","content":"Synced article"}"""
        val oldKey = """{"blog_id":2,"post_id":1}"""
        val syncedKey = """{"url":"https://example.org/new"}"""
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val body = when (request.url.encodedPath) {
                "/wpcom/v2/read/streams/discover" -> """{"cards":[]}"""
                "/rest/v1.3/read/menu" -> "{}"
                "/rest/v1.2/read/saved" -> if (synced.get()) """{"posts":[$syncedPost]}""" else """{"posts":[$post]}"""
                "/wpcom/v2/read/saved/keys" -> if (synced.get()) """{"keys":[$syncedKey]}""" else """{"keys":[$oldKey]}"""
                "/rest/v1.2/read/sites/2/posts/1/" -> post
                "/rest/v1.2/read/sites/2/posts/3/" -> syncedPost
                "/wpcom/v2/read/saved/delete" -> {
                    val body = Buffer().apply { checkNotNull(request.body).writeTo(this) }.readUtf8()
                    removed.set(ReaderSaveKey.fromJson(JSONObject(body)) == ReaderSaveKey.Url("https://example.org/new"))
                    """{"saved":false,"key":$syncedKey}"""
                }
                else -> error("Unexpected Reader request: ${request.url.encodedPath}")
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body(body.toResponseBody()).build()
        }.build()
        val application = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
        withContext(Dispatchers.Main) {
            val reader = ReaderViewModel(application, ReaderApi(client))
            try {
                reader.start("test")
                reader.select(ReaderFeed.Saved)
                reader.open(reader.awaitState { !it.loading }.posts.single())
                val initial = reader.awaitState { !it.loadingArticle }
                assertTrue(initial.isSaved(checkNotNull(initial.article)))
                reader.back()

                synced.set(true)
                reader.load()
                reader.open(reader.awaitState { !it.loading }.posts.single())
                val refreshed = reader.awaitState { !it.loadingArticle }
                val article = checkNotNull(refreshed.article)
                assertEquals(ReaderSaveKey.Url("https://example.org/new"), refreshed.accountSaveKey(article))
                assertTrue(refreshed.isSaved(article))

                reader.toggleSave(article)
                val updated = reader.awaitState { !it.updating }
                assertTrue(removed.get())
                assertFalse(updated.isSaved(article))
                assertTrue(updated.posts.isEmpty())
            } finally {
                reader.viewModelScope.cancel()
            }
        }
    }

    private suspend fun ReaderViewModel.awaitState(ready: (ReaderState) -> Boolean): ReaderState =
        withTimeout(5_000) {
            while (!ready(state)) delay(10)
            state
        }
}
