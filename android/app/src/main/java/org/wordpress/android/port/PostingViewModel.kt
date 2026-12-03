package org.wordpress.android.port

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONException

enum class Screen { Connect, Posts, Preview, Edit, Reconnect }

data class PostingState(
    val screen: Screen = Screen.Connect,
    val siteLabel: String = "",
    val isDemo: Boolean = false,
    val posts: List<Post> = emptyList(),
    val current: Post? = null,
    val demoCreationToken: String? = null,
    val page: Int = 1,
    val hasMore: Boolean = false,
    val busy: Boolean = false,
    val error: String? = null,
)

class PostingViewModel internal constructor(
    application: Application,
    private val connectToSite: (String, String, String) -> WordPressPosts,
) : AndroidViewModel(application) {
    constructor(application: Application) : this(application, { site, username, password ->
        WordPressPosts.connect(site, username, password)
    })

    private val demo = DemoPosts(application.getSharedPreferences("demo", 0))
    private var repository: Posts? = null

    var state by mutableStateOf(PostingState())
        private set

    fun connect(site: String, username: String, password: String) = work(
        load = {
            val posts = connectToSite(site, username, password)
            Triple(posts, posts.siteLabel, posts.list(1))
        },
        update = { (posts, label, firstPage) -> enter(posts, label, firstPage, false) },
    )

    fun openDemo() = work(
        load = { demo.list(1) },
        update = { enter(demo, "Demo site", it, true) },
    )

    fun restoreDemo(screen: Screen, postId: Long?, creationToken: String?) {
        if (repository != null || screen == Screen.Connect) return
        work(
            load = { demo.list(1) to creationToken?.let(demo::createdPostId) },
            update = { (page, committedId) ->
                enter(demo, "Demo site", page, true)
                val post = page.posts.firstOrNull { it.id == (committedId ?: postId) }
                if (post != null) {
                    state = state.copy(screen = if (committedId != null) Screen.Preview else screen, current = post)
                } else if (screen == Screen.Edit && postId == null) {
                    state = state.copy(
                        screen = Screen.Edit,
                        demoCreationToken = creationToken ?: UUID.randomUUID().toString(),
                    )
                }
            },
        )
    }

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
        state = PostingState()
    }

    fun loadPosts(more: Boolean = false) {
        val posts = repository ?: return
        val page = if (more) state.page + 1 else 1
        work(
            reconnectOnRejection = !more,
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
        if (!state.busy && state.screen == Screen.Posts) {
            state = state.copy(
                screen = Screen.Edit,
                current = null,
                demoCreationToken = if (state.isDemo) UUID.randomUUID().toString() else null,
                error = null,
            )
        }
    }

    fun edit() {
        if (!state.busy && state.current?.isEditable == true) {
            state = state.copy(screen = Screen.Edit, error = null)
        }
    }

    fun save(title: String, body: String, publish: Boolean = false) {
        val posts = repository ?: return
        if (state.busy) return
        val previous = state.current
        val creationToken = state.demoCreationToken
        val status = when {
            publish -> "publish"
            previous == null -> "draft"
            else -> null
        }
        work(
            load = {
                if (creationToken == null) {
                    posts.save(previous, title, body, status)
                } else {
                    demo.create(creationToken, title, body, checkNotNull(status))
                }
            },
            update = { saved ->
                val updated = if (state.posts.any { it.id == saved.id }) {
                    state.posts.map { if (it.id == saved.id) saved else it }
                } else {
                    listOf(saved) + state.posts
                }
                state = state.copy(screen = Screen.Preview, current = saved, posts = updated, demoCreationToken = null)
            },
        )
    }

    fun back() {
        if (state.busy) return
        state = when (state.screen) {
            Screen.Edit -> state.copy(
                screen = if (state.current == null) Screen.Posts else Screen.Preview,
                demoCreationToken = null,
                error = null,
            )
            Screen.Preview -> state.copy(screen = Screen.Posts, current = null, error = null)
            Screen.Posts -> {
                disconnect()
                state
            }
            Screen.Connect, Screen.Reconnect -> state
        }
    }

    private fun <T> work(reconnectOnRejection: Boolean = false, load: () -> T, update: (T) -> Unit) {
        if (state.busy) return
        state = state.copy(busy = true, error = null)
        viewModelScope.launch {
            try {
                update(withContext(Dispatchers.IO) { load() })
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (reconnectOnRejection && error is WordPressRequestException && error.credentialsRejected) {
                    repository = null
                    state = PostingState(screen = Screen.Reconnect, siteLabel = state.siteLabel)
                } else {
                    state = state.copy(error = when (error) {
                        is IllegalArgumentException, is WordPressRequestException -> error.message
                        is JSONException -> "The site returned an unexpected WordPress response."
                        is IOException -> "Couldn't connect to the site. Check the address and connection."
                        else -> "Something went wrong. Try again."
                    })
                }
            } finally {
                state = state.copy(busy = false)
            }
        }
    }
}
