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
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import org.json.JSONException

enum class Screen { Connect, WordPressComSites, Posts, Preview, Edit }

const val SEARCH_MIN_LENGTH = 2
private const val SEARCH_DELAY_MS = 400L

data class PostSearch(
    val query: String = "",
    val results: List<Post> = emptyList(),
    val page: Int = 1,
    val hasMore: Boolean = false,
    val loading: Boolean = false,
    val searched: Boolean = false,
    val error: String? = null,
) {
    val term: String get() = query.trim()
    val active: Boolean get() = term.length >= SEARCH_MIN_LENGTH
}

data class PostingState(
    val screen: Screen = Screen.Connect,
    val siteLabel: String = "",
    val isDemo: Boolean = false,
    val isWordPressCom: Boolean = false,
    val canCreatePost: Boolean = true,
    val wordPressComSites: List<WordPressComSite> = emptyList(),
    val waitingForWordPressCom: Boolean = false,
    val posts: List<Post> = emptyList(),
    val current: Post? = null,
    val demoCreationToken: String? = null,
    val page: Int = 1,
    val hasMore: Boolean = false,
    val busy: Boolean = false,
    val refreshing: Boolean = false,
    val search: PostSearch? = null,
    val error: String? = null,
)

class PostingViewModel(application: Application) : AndroidViewModel(application) {
    private val demo = DemoPosts(application.getSharedPreferences("demo", 0))
    private val wordPressCom = WordPressComOAuth(
        BuildConfig.WPCOM_CLIENT_ID, BuildConfig.WPCOM_CLIENT_SECRET, BuildConfig.WPCOM_REDIRECT_URI,
    )
    private val session = WordPressComSessionStore(application)
    private var repository: Posts? = null
    private var searchJob: Job? = null

    val wordPressComConfigured: Boolean get() = wordPressCom.isConfigured

    var state by mutableStateOf(PostingState(
        waitingForWordPressCom = wordPressComConfigured && session.pendingState() != null,
    ))
        private set

    init {
        if (wordPressComConfigured && session.hasToken()) {
            state = PostingState(screen = Screen.WordPressComSites, isWordPressCom = true)
            refreshWordPressComSites()
        }
    }

    fun startWordPressCom(): HttpUrl? {
        if (!wordPressComConfigured || state.busy || state.screen != Screen.Connect) return null
        val requestState = WordPressComOAuth.newState()
        session.startSignIn(requestState)
        state = state.copy(waitingForWordPressCom = true, error = null)
        return wordPressCom.authorizationUrl(requestState)
    }

    fun cancelWordPressCom(error: String? = null) {
        session.clearPending()
        state = state.copy(waitingForWordPressCom = false, error = error)
    }

    fun finishWordPressCom(uri: String) {
        if (!wordPressComConfigured || state.busy || state.screen != Screen.Connect) return
        val pending = session.pendingState() ?: return
        val callback = wordPressCom.callback(uri, pending) ?: return
        when (callback) {
            WordPressComOAuth.Callback.Denied -> cancelWordPressCom("WordPress.com sign-in was declined.")
            WordPressComOAuth.Callback.Invalid -> cancelWordPressCom("WordPress.com returned an invalid sign-in response.")
            is WordPressComOAuth.Callback.Code -> {
                cancelWordPressCom()
                state = PostingState(screen = Screen.WordPressComSites, isWordPressCom = true)
                loadWordPressComSites {
                    wordPressCom.exchange(callback.value).also(session::saveToken)
                }
            }
        }
    }

    fun refreshWordPressComSites() = loadWordPressComSites(::readWordPressComToken)

    private fun loadWordPressComSites(token: () -> String) = work(
        load = {
            try {
                wordPressCom.sites(token())
            } catch (error: WordPressComAuthException) {
                if (error.status == 401) session.clearToken()
                throw error
            }
        },
        update = { state = state.copy(wordPressComSites = it) },
        onFailure = ::resetIfSignedOut,
    )

    fun openWordPressComSite(site: WordPressComSite) = work(
        load = {
            val posts = wordPressCom.posts(site, readWordPressComToken())
            posts to posts.list(1)
        },
        update = { (posts, firstPage) ->
            enter(posts, site.name, firstPage, demo = false, wordpressComSite = site)
        },
        onFailure = ::resetIfSignedOut,
    )

    private fun readWordPressComToken(): String = session.readToken()
        ?: throw WordPressComAuthException(401)

    private fun resetIfSignedOut() {
        if (!session.hasToken()) state = PostingState()
    }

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

    private fun enter(
        posts: Posts,
        label: String,
        firstPage: PostPage,
        demo: Boolean,
        wordpressComSite: WordPressComSite? = null,
    ) {
        repository = posts
        state = PostingState(
            screen = Screen.Posts,
            siteLabel = label,
            isDemo = demo,
            isWordPressCom = wordpressComSite != null,
            canCreatePost = wordpressComSite?.canEditPosts != false,
            wordPressComSites = if (wordpressComSite != null) state.wordPressComSites else emptyList(),
            posts = firstPage.posts,
            hasMore = firstPage.hasMore,
        )
    }

    fun disconnect() {
        if (state.busy) return
        if (state.isWordPressCom) {
            work(load = session::clearToken, update = { leaveSession() })
        } else {
            leaveSession()
        }
    }

    private fun leaveSession() {
        searchJob?.cancel()
        repository = null
        state = PostingState()
    }

    fun refresh() {
        if (state.busy || state.screen != Screen.Posts) return
        val search = state.search
        if (search != null) {
            if (search.active) runSearch(search.term, page = 1, delayMs = 0, pulled = true)
        } else {
            loadPosts(pulled = true)
        }
    }

    fun loadPosts(more: Boolean = false, pulled: Boolean = false) {
        val posts = repository ?: return
        if (state.busy) return
        val page = if (more) state.page + 1 else 1
        state = state.copy(refreshing = pulled)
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

    fun startSearch() {
        if (state.screen == Screen.Posts && repository != null && state.search == null) {
            state = state.copy(search = PostSearch())
        }
    }

    fun updateSearch(query: String) {
        val search = state.search ?: return
        if (query == search.query) return
        val term = query.trim()
        if (term == search.term) {
            state = state.copy(search = search.copy(query = query))
            return
        }
        searchJob?.cancel()
        state = state.copy(search = PostSearch(query = query))
        if (term.length >= SEARCH_MIN_LENGTH) runSearch(term, page = 1, delayMs = SEARCH_DELAY_MS)
    }

    fun loadMoreSearchResults() {
        val search = state.search ?: return
        if (search.active && search.hasMore && !search.loading) runSearch(search.term, search.page + 1, delayMs = 0)
    }

    fun cancelSearch() {
        searchJob?.cancel()
        searchJob = null
        state = state.copy(search = null, refreshing = false)
    }

    private fun runSearch(term: String, page: Int, delayMs: Long, pulled: Boolean = false) {
        val posts = repository ?: return
        searchJob?.cancel()
        searchJob = viewModelScope.launch {
            delay(delayMs)
            state.search?.let { state = state.copy(search = it.copy(loading = true, error = null), refreshing = pulled) }
            try {
                val result = withContext(Dispatchers.IO) { posts.list(page, term) }
                val search = state.search?.takeIf { it.term == term } ?: return@launch
                state = state.copy(search = search.copy(
                    results = if (page > 1) (search.results + result.posts).distinctBy(Post::id) else result.posts,
                    page = page,
                    hasMore = result.hasMore,
                    loading = false,
                    searched = true,
                ))
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                state.search?.takeIf { it.term == term }?.let {
                    state = state.copy(search = it.copy(loading = false, error = errorMessage(error)))
                }
            } finally {
                if (state.search?.term == term) state = state.copy(refreshing = false)
            }
        }
    }

    fun open(id: Long) {
        val posts = repository ?: return
        work(
            load = { posts.open(id) },
            update = { state = state.copy(screen = Screen.Preview, current = it) },
        )
    }

    fun create() {
        if (!state.busy && state.screen == Screen.Posts && state.canCreatePost) {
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
        if (previous == null && !state.canCreatePost) return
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
                val search = state.search?.let { search ->
                    search.copy(results = search.results.map { if (it.id == saved.id) saved else it })
                }
                state = state.copy(
                    screen = Screen.Preview, current = saved, posts = updated, search = search, demoCreationToken = null,
                )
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
                if (state.search != null) cancelSearch() else leavePosts()
                state
            }
            Screen.Connect, Screen.WordPressComSites -> state
        }
    }

    fun leavePosts() {
        if (state.busy) return
        searchJob?.cancel()
        repository = null
        state = if (state.isWordPressCom) PostingState(
            screen = Screen.WordPressComSites,
            isWordPressCom = true,
            wordPressComSites = state.wordPressComSites,
        ) else PostingState()
    }

    private fun <T> work(load: () -> T, update: (T) -> Unit, onFailure: () -> Unit = {}) {
        if (state.busy) return
        state = state.copy(busy = true, error = null)
        viewModelScope.launch {
            try {
                update(withContext(Dispatchers.IO) { load() })
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                onFailure()
                state = state.copy(error = errorMessage(error))
            } finally {
                state = state.copy(busy = false, refreshing = false)
            }
        }
    }

    private fun errorMessage(error: Exception): String? = when (error) {
        is IllegalArgumentException, is WordPressRequestException, is WordPressComAuthException -> error.message
        is JSONException -> "The site returned an unexpected WordPress response."
        is IOException -> "Couldn't connect to the site. Check the address and connection."
        else -> "Something went wrong. Try again."
    }
}
