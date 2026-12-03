package org.wordpress.android.port

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONException

enum class Screen { Connect, Posts, Preview, Edit, Stats }

data class PostingState(
    val screen: Screen = Screen.Connect,
    val siteLabel: String = "",
    val isDemo: Boolean = false,
    val posts: List<Post> = emptyList(),
    val current: Post? = null,
    val page: Int = 1,
    val hasMore: Boolean = false,
    val busy: Boolean = false,
    val error: String? = null,
)

class PostingViewModel(application: Application) : AndroidViewModel(application) {
    private val demo = DemoPosts(application.getSharedPreferences("demo", 0))
    private var repository: Posts? = null
    internal var statsSource: StatsSource? = null
        private set

    var state by mutableStateOf(PostingState())
        private set

    fun connect(site: String, username: String, password: String) = work(
        load = {
            val posts = WordPressPosts.connect(site, username, password)
            Triple(posts, posts.siteLabel, posts.list(1))
        },
        update = { (posts, label, firstPage) -> enter(posts, label, firstPage, false) },
    )

    fun openDemo() = work(
        load = { demo.list(1) },
        update = { enter(demo, "Demo site", it, true) },
    )

    private fun enter(posts: Posts, label: String, firstPage: PostPage, demo: Boolean) {
        repository = posts
        state = PostingState(
            screen = Screen.Posts,
            siteLabel = label,
            isDemo = demo,
            posts = firstPage.posts,
            hasMore = firstPage.hasMore,
        )
    }

    fun disconnect() {
        if (state.busy) return
        repository = null
        statsSource = null
        state = PostingState()
    }

    internal fun openStats(source: StatsSource? = if (state.isDemo) DemoStats else null) {
        if (state.busy || state.screen != Screen.Posts) return
        statsSource = source
        state = state.copy(screen = Screen.Stats, error = null)
    }

    fun loadPosts(more: Boolean = false) {
        val posts = repository ?: return
        val page = if (more) state.page + 1 else 1
        work(
            load = { posts.list(page) },
            update = { result ->
                state = state.copy(
                    page = page,
                    posts = if (more) (state.posts + result.posts).distinctBy(Post::id) else result.posts,
                    hasMore = result.hasMore,
                )
            },
        )
    }

    fun open(id: Long) {
        val posts = repository ?: return
        work(
            load = { posts.open(id) },
            update = { state = state.copy(screen = Screen.Preview, current = it) },
        )
    }

    fun create() {
        if (!state.busy) state = state.copy(screen = Screen.Edit, current = null, error = null)
    }

    fun edit() {
        if (!state.busy && state.current?.isEditable == true) {
            state = state.copy(screen = Screen.Edit, error = null)
        }
    }

    fun save(title: String, body: String, publish: Boolean = false) {
        val posts = repository ?: return
        val previous = state.current
        val status = when {
            publish -> "publish"
            previous == null -> "draft"
            else -> null
        }
        work(
            load = { posts.save(previous, title, body, status) },
            update = { saved ->
                val updated = if (state.posts.any { it.id == saved.id }) {
                    state.posts.map { if (it.id == saved.id) saved else it }
                } else {
                    listOf(saved) + state.posts
                }
                state = state.copy(screen = Screen.Preview, current = saved, posts = updated)
            },
        )
    }

    fun back() {
        if (state.busy) return
        state = when (state.screen) {
            Screen.Edit -> state.copy(screen = if (state.current == null) Screen.Posts else Screen.Preview, error = null)
            Screen.Preview -> state.copy(screen = Screen.Posts, current = null, error = null)
            Screen.Stats -> {
                statsSource = null
                state.copy(screen = Screen.Posts)
            }
            Screen.Posts -> {
                disconnect()
                state
            }
            Screen.Connect -> state
        }
    }

    private fun <T> work(load: () -> T, update: (T) -> Unit) {
        if (state.busy) return
        state = state.copy(busy = true, error = null)
        viewModelScope.launch {
            try {
                update(withContext(Dispatchers.IO) { load() })
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                state = state.copy(error = when (error) {
                    is IllegalArgumentException, is WordPressRequestException -> error.message
                    is JSONException -> "The site returned an unexpected WordPress response."
                    is IOException -> "Couldn't connect to the site. Check the address and connection."
                    else -> "Something went wrong. Try again."
                })
            } finally {
                state = state.copy(busy = false)
            }
        }
    }
}
